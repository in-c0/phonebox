// Desktop stand-in for Whisper.nVadProbs: same library call, prints one probability per VAD frame.
#include <stdio.h>
#include <stdlib.h>
#include "whisper.h"
int main(int argc, char **argv) {
    FILE *f = fopen(argv[2], "rb"); fseek(f, 0, SEEK_END); long n = (ftell(f) - 44) / 2; fseek(f, 44, SEEK_SET);
    short *s = malloc(n * 2); if (fread(s, 2, n, f) != (size_t) n) return 2; fclose(f);
    float *a = malloc(n * sizeof(float)); for (long i = 0; i < n; i++) a[i] = s[i] / 32768.0f;
    struct whisper_vad_context_params cp = whisper_vad_default_context_params(); cp.n_threads = 2; cp.use_gpu = false;
    struct whisper_vad_context *v = whisper_vad_init_from_file_with_params(argv[1], cp);
    if (!v) return 1;
    if (n < 512 || !whisper_vad_detect_speech(v, a, n)) return 0; // too short for one VAD frame: no probabilities
    int np = whisper_vad_n_probs(v); float *p = whisper_vad_probs(v);
    for (int i = 0; i < np; i++) printf("%.3f\n", p[i]);
    return 0;
}
