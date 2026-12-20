/* ClassicVoices Flite bridge: CMU Flite (the small portable C speech synthesizer) with its built-in kal16
 * diphone voice (Engine/flite, BSD-like licence), behind the same shape as cvo_bridge.h:
 *   - the same text sanitizer (cv_sanitize_alloc), reduced to plain ASCII for the English front end;
 *   - the same streaming silence trim (cv_trimmer);
 *   - rate and pitch on the same scales as cv_voice_speak: speed factor 3^(rate/10) on the voice's own
 *     duration_stretch (1.1), and 2^(semitones/12) on its own pitch target (95 Hz);
 *   - output always 22050 Hz: kal16 is 16 kHz, so it is resampled.
 * The voice data is compiled in, so there is no data folder. Nothing here logs or stores the text it is given. */
#ifndef CVF_BRIDGE_H
#define CVF_BRIDGE_H

#include "cv_bridge.h"

#ifdef __cplusplus
extern "C" {
#endif

typedef struct cvf_voice cvf_voice;

/* voice: "kal16" (the only voice linked in). NULL and err filled on failure. */
cvf_voice *cvf_voice_open(const char *voice, char *err, size_t errlen);
void cvf_voice_close(cvf_voice *v);
int cvf_voice_sample_rate(const cvf_voice *v); /* 22050 */

/* Same contract as cv4_voice_speak: sapi_rate -10..18, semitones -12..12, trim. Returns 0 done, 1 stopped by the
 * callback, -1 on error. Not reentrant per voice; the engine is serialised by one lock. */
int cvf_voice_speak(cvf_voice *v, const char *utf8, double sapi_rate, double semitones, int trim, cv_pcm_fn fn,
                    void *user);

#ifdef __cplusplus
}
#endif
#endif
