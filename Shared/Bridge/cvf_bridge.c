/* ClassicVoices Flite bridge - see cvf_bridge.h. */
#include "cvf_bridge.h"
#include "cv_resample.h"
#include "cst_features.h"
#include "cst_wave.h"
#include "flite.h"

#include <math.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

extern cst_voice *register_cmu_us_kal16(const char *voxdir);

#define CVF_SAMPLE_RATE 16000
#define CVF_BASE_STRETCH 1.1
#define CVF_BASE_F0 95.0
#define CVF_CHUNK 2048

static pthread_once_t flite_once = PTHREAD_ONCE_INIT;
static pthread_mutex_t flite_lock = PTHREAD_MUTEX_INITIALIZER;
static cst_voice *flite_kal16;

static void flite_start(void)
{
    flite_init();
    flite_kal16 = register_cmu_us_kal16(NULL);
}

struct cvf_voice {
    cv_resampler rs; /* 16000 -> 22050 */
};

cvf_voice *cvf_voice_open(const char *voice, char *err, size_t errlen)
{
    cvf_voice *v;
    if (!voice || strcmp(voice, "kal16")) {
        if (err && errlen) snprintf(err, errlen, "unknown Flite voice");
        return NULL;
    }
    pthread_once(&flite_once, flite_start);
    if (!flite_kal16) {
        if (err && errlen) snprintf(err, errlen, "cannot set up the Flite voice");
        return NULL;
    }
    v = calloc(1, sizeof *v);
    if (!v) return NULL;
    if (cv_rs_init(&v->rs, CVF_SAMPLE_RATE)) {
        if (err && errlen) snprintf(err, errlen, "cannot set up the resampler");
        free(v);
        return NULL;
    }
    return v;
}

void cvf_voice_close(cvf_voice *v)
{
    if (!v) return;
    cv_rs_free(&v->rs);
    free(v);
}

int cvf_voice_sample_rate(const cvf_voice *v)
{
    (void)v;
    return CV_RS_OUT_RATE;
}

static double clamp(double x, double lo, double hi, double fallback)
{
    if (!(x == x)) return fallback;
    return x < lo ? lo : x > hi ? hi : x;
}

typedef struct {
    cvf_voice *v;
    cv_trimmer *t;
    int failed, stopped;
} speak_ctx;

/* 16 kHz from the engine -> resampler -> trimmer -> caller; nonzero stops within one chunk */
static int on_engine_pcm(const int16_t *pcm, size_t n, void *user)
{
    speak_ctx *x = user;
    size_t no;
    if (x->stopped) return 1;
    if (cv_rs_feed(&x->v->rs, pcm, n)) {
        x->failed = x->stopped = 1;
        return 1;
    }
    no = cv_rs_run(&x->v->rs, 0);
    if (no && cv_trimmer_feed(x->t, x->v->rs.out, no)) x->stopped = 1;
    return x->stopped;
}

int cvf_voice_speak(cvf_voice *v, const char *utf8, double sapi_rate, double semitones, int trim, cv_pcm_fn fn,
                    void *user)
{
    char *clean;
    cst_wave *w = NULL;
    speak_ctx x;
    size_t i, n;
    int rc = 0;
    if (!v || !utf8 || !fn) return -1;
    clean = cv_sanitize_alloc(utf8);
    if (!clean) return -1;
    for (i = 0; clean[i]; i++)
        if ((unsigned char)clean[i] >= 0x80) clean[i] = ' ';
    if (!*clean) { /* nothing speakable: no audio, and never any stand-in text */
        free(clean);
        return 0;
    }
    sapi_rate = clamp(sapi_rate, -10, 18, 0);
    semitones = clamp(semitones, -12, 12, 0);
    memset(&x, 0, sizeof x);
    x.v = v;
    x.t = cv_trimmer_new(trim, fn, user);
    if (!x.t) {
        free(clean);
        return -1;
    }
    cv_rs_reset(&v->rs);
    pthread_mutex_lock(&flite_lock);
    feat_set_float(flite_kal16->features, "duration_stretch", CVF_BASE_STRETCH / pow(3.0, sapi_rate / 10.0));
    feat_set_float(flite_kal16->features, "int_f0_target_mean", CVF_BASE_F0 * pow(2.0, semitones / 12.0));
    w = flite_text_to_wave(clean, flite_kal16); /* plain text: no markup is obeyed */
    pthread_mutex_unlock(&flite_lock);
    free(clean);
    if (!w) {
        cv_trimmer_free(x.t);
        return -1;
    }
    if (w->sample_rate != CVF_SAMPLE_RATE || w->num_channels != 1 || !w->samples) {
        delete_wave(w);
        cv_trimmer_free(x.t);
        return -1;
    }
    n = (size_t)w->num_samples;
    for (i = 0; i < n && !x.failed && !x.stopped; i += CVF_CHUNK) {
        size_t len = n - i < CVF_CHUNK ? n - i : CVF_CHUNK;
        on_engine_pcm((const int16_t *)w->samples + i, len, &x);
    }
    delete_wave(w);
    if (!x.failed && !x.stopped) {
        size_t no = cv_rs_run(&v->rs, 1);
        if (no && cv_trimmer_feed(x.t, v->rs.out, no)) x.stopped = 1;
    }
    if (x.failed) rc = -1;
    else if (x.stopped) rc = 1;
    else if (cv_trimmer_finish(x.t)) rc = 1;
    if (x.failed) rc = -1;
    cv_trimmer_free(x.t);
    return rc;
}
