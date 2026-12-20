package com.quinton.sandroid

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** A newer release from GitHub, with the APK for this device and its SHA-256 hash. */
internal data class AvailableUpdate(
    val version: String,
    val assetName: String,
    val downloadUrl: String,
    val sha256: String,
    val size: Long
)

internal object Updater {
    private const val RELEASES_URL = "https://api.github.com/repos/averlice/sandroid/releases/latest"
    private val HASH = Regex("[0-9a-fA-F]{64}")

    /** Returns the newest release when it is newer than this build, or null when up to date. */
    fun checkForUpdate(context: Context): AvailableUpdate? {
        val body = get(RELEASES_URL, "application/vnd.github+json")
        val release = JSONObject(body)
        if (release.optBoolean("draft") || release.optBoolean("prerelease")) return null
        val version = normalizeVersion(release.optString("tag_name"))
        if (version.isEmpty() || compareVersions(version, BuildConfig.VERSION_NAME) <= 0) return null
        val assets = release.optJSONArray("assets")
            ?: throw IOException("The release has no files.")
        val all = (0 until assets.length()).map { assets.getJSONObject(it) }
        val apks = all.filter { it.optString("name").endsWith(".apk", ignoreCase = true) }
        if (apks.isEmpty()) throw IOException("The release has no APK.")
        val abis = Build.SUPPORTED_ABIS.toList()
        val apk = apks.maxByOrNull { assetScore(it.optString("name"), abis) }!!
        val name = apk.optString("name")
        val url = apk.optString("browser_download_url")
        if (name.isEmpty() || url.isEmpty()) throw IOException("The release APK has no download link.")
        val sha256 = digestFor(apk, name, all)
            ?: throw IOException("The release has no SHA-256 hash for the APK.")
        return AvailableUpdate(version, name, url, sha256, apk.optLong("size"))
    }

    /** Downloads the APK and returns the file only when its SHA-256 hash matches the release. */
    fun download(context: Context, update: AvailableUpdate, onProgress: (Int) -> Unit): File {
        val directory = File(context.cacheDir, "updates")
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create the update folder." }
        val apk = File(directory, update.assetName)
        val part = File(directory, update.assetName + ".part")
        part.delete()
        val connection = open(update.downloadUrl, null)
        try {
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("Download failed: HTTP $code.")
            val total = if (update.size > 0) update.size else connection.contentLengthLong
            val digest = MessageDigest.getInstance("SHA-256")
            var count = 0L
            var lastPercent = -1
            connection.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        count += read
                        if (total > 0) {
                            val percent = (count * 100 / total).toInt().coerceIn(0, 100)
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress(percent)
                            }
                        }
                    }
                }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            val matches = hash == update.sha256 && (update.size <= 0 || count == update.size)
            if (matches) {
                apk.delete()
                if (part.renameTo(apk)) return apk
            }
            part.delete()
            apk.delete()
            throw IOException("The downloaded update failed its SHA-256 check.")
        } catch (error: Exception) {
            part.delete()
            throw error
        } finally {
            connection.disconnect()
        }
    }

    /** Hands the verified APK to Android's package installer. */
    fun install(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setSize(apk.length())
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                session.openWrite("base.apk", 0, apk.length()).use { output ->
                    apk.inputStream().use { input -> input.copyTo(output) }
                    session.fsync(output)
                }
                val intent = Intent(context, UpdateInstallReceiver::class.java)
                    .setAction(UpdateInstallReceiver.ACTION_INSTALL_RESULT)
                    .setPackage(context.packageName)
                var flags = PendingIntent.FLAG_UPDATE_CURRENT
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) flags = flags or PendingIntent.FLAG_MUTABLE
                val pending = PendingIntent.getBroadcast(context, sessionId, intent, flags)
                session.commit(pending.intentSender)
            }
        } catch (error: Exception) {
            runCatching { installer.abandonSession(sessionId) }
            throw error
        }
    }

    private fun digestFor(apk: JSONObject, name: String, all: List<JSONObject>): String? {
        val digest = apk.optString("digest")
        if (digest.startsWith("sha256:", ignoreCase = true)) {
            val hex = digest.substring(7).trim().lowercase()
            if (HASH.matches(hex)) return hex
        }
        val sums = all.firstOrNull { asset ->
            val other = asset.optString("name").lowercase()
            other == "$name.sha256".lowercase() || other == "sha256sums" || other == "sha256sums.txt"
        } ?: return null
        val url = sums.optString("browser_download_url")
        if (url.isEmpty()) return null
        for (line in get(url, null).lineSequence()) {
            val parts = line.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            val hex = parts.firstOrNull { HASH.matches(it) } ?: continue
            if (parts.size == 1) return hex.lowercase()
            val file = parts.last().trimStart('*').substringAfterLast('/').lowercase()
            if (file == name.lowercase()) return hex.lowercase()
        }
        return null
    }

    /** Prefers the APK built for the device's main ABI, then one for another supported ABI. */
    private fun assetScore(name: String, abis: List<String>): Int {
        val lower = name.lowercase()
        if (lower.contains("universal")) return 2
        abis.forEachIndexed { index, abi ->
            val keys = when (abi) {
                "arm64-v8a" -> listOf("arm64", "aarch64")
                "armeabi-v7a" -> listOf("arm32", "armeabi")
                "x86_64" -> listOf("x86_64", "x64")
                else -> listOf(abi)
            }
            if (keys.any { lower.contains(it) }) return if (index == 0) 4 else 3
        }
        return 1
    }

    private fun normalizeVersion(value: String): String =
        value.trim().removePrefix("v").removePrefix("V").trim()

    private fun compareVersions(left: String, right: String): Int {
        val a = left.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val b = right.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val l = a.getOrElse(i) { 0 }
            val r = b.getOrElse(i) { 0 }
            if (l != r) return l.compareTo(r)
        }
        return 0
    }

    private fun get(url: String, accept: String?): String {
        val connection = open(url, accept)
        try {
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("Server returned HTTP $code.")
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun open(url: String, accept: String?): HttpURLConnection {
        var current = URL(url)
        repeat(6) {
            val connection = current.openConnection() as HttpURLConnection
            connection.connectTimeout = 15000
            connection.readTimeout = 30000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", "Sandroid/${BuildConfig.VERSION_NAME}")
            connection.setRequestProperty("Accept", accept ?: "*/*")
            val code = connection.responseCode
            if (code == HttpURLConnection.HTTP_MOVED_PERM || code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == HttpURLConnection.HTTP_SEE_OTHER || code == 307 || code == 308) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (location.isNullOrBlank()) throw IOException("Redirect without a location.")
                current = URL(current, location)
            } else {
                return connection
            }
        }
        throw IOException("Too many redirects.")
    }
}
