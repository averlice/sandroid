package com.quinton.sandroid

import android.app.Instrumentation

/** On-device smoke test for the built-in Flite voice: real JNI and streamed PCM. No model files needed. */
internal class FliteChecks(private val instrumentation: Instrumentation) {
    private val context = instrumentation.targetContext.createDeviceProtectedStorageContext()

    fun run() {
        if (!BuildConfig.INCLUDE_FLITE) return
        val voices = VoiceCatalog.voices.filter { it.engine == Engine.FLITE }
        check(voices.size == 1) { "Expected one Flite voice, found ${voices.size}" }
        val voice = voices.single()
        check(VoiceAssets.isAvailable(context, voice.engine)) { "Flite data is built in" }
        val root = VoiceAssets.install(context)
        val handle = NativeEngine.open(context, root, voice)
        check(handle != 0L) { "Cannot open ${voice.name}" }
        try {
            fun speak(text: String, rate: Double = 0.0, cancel: Boolean = false): Int {
                var frames = 0
                var nonzero = false
                val rc = NativeEngine.speak(handle, text, rate, sink = object : PcmSink {
                    override fun onNativePcm(samples: ShortArray): Boolean {
                        frames += samples.size
                        nonzero = nonzero || samples.any { it.toInt() != 0 }
                        return !cancel || frames < 4410
                    }
                })
                check(rc == if (cancel) 1 else 0) { "${voice.name}: synthesis returned $rc" }
                check(frames > 0 && nonzero) { "${voice.name}: silent output ($frames frames)" }
                return frames
            }
            val normal = speak("Hello, this is the Flite voice.")
            val fast = speak("Hello, this is the Flite voice.", rate = 10.0)
            check(fast < normal) { "Flite rate did not shorten speech: $fast >= $normal" }
            speak("This sentence should be stopped immediately.", cancel = true)
            speak("Ready again.")
        } finally { NativeEngine.close(handle) }
    }
}
