// File-mode TinyASR baseline for compare.py, using its canonical mono 16 kHz PCM16 fixtures.
#include "tinyasr.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static void drain(tinyasr_file *file) {
    const char *part;
    while ((part = tinyasr_file_next(file)) != NULL) {
        printf(",%s", part);
    }
}

static int recognize(tinyasr_models *model, const char *path, int pad) {
    FILE *input = fopen(path, "rb");
    unsigned char header[44];
    if (!input || fread(header, 1, 44, input) != 44 ||
        memcmp(header, "RIFF", 4) || memcmp(header + 8, "WAVEfmt ", 8) ||
        memcmp(header + 20, "\1\0\1\0\200\76\0\0", 8) || memcmp(header + 34, "\20\0data", 6)) {
        if (input) fclose(input);
        return 1;
    }
    char err[512] = {0};
    tinyasr_file *file = tinyasr_file_new(model, "ru", 4, err, sizeof(err));
    if (!file) {
        fprintf(stderr, "%s\n", err);
        fclose(input);
        return 1;
    }
    float pcm[16000] = {0};
    int16_t samples[16000];
    size_t n;
    printf("[[]");
    if (pad) tinyasr_file_push(file, pcm, 8000);
    while ((n = fread(samples, sizeof(*samples), 16000, input)) > 0) {
        for (size_t i = 0; i < n; ++i) pcm[i] = samples[i] / 32768.f;
        tinyasr_file_push(file, pcm, n);
        drain(file);
    }
    tinyasr_file_finish(file);
    drain(file);
    puts("]");
    fflush(stdout);
    tinyasr_file_free(file);
    int failed = ferror(input);
    fclose(input);
    return failed;
}

int main(int argc, char **argv) {
    if (argc != 4 && !(argc == 5 && strcmp(argv[4], "--pad") == 0)) {
        fprintf(stderr, "usage: tiny-batch model.tzf silero_vad.onnx paths.txt [--pad]\n");
        return 2;
    }
    char err[512] = {0}, path[4096];
    tinyasr_models *model = tinyasr_load_file(argv[1], argv[2], err, sizeof(err));
    if (!model) {
        fprintf(stderr, "%s\n", err);
        return 1;
    }
    tinyasr_set_threads(model, 4);
    FILE *paths = fopen(argv[3], "r");
    if (!paths) {
        tinyasr_free(model);
        return 1;
    }
    int failed = 0;
    while (fgets(path, sizeof(path), paths)) {
        path[strcspn(path, "\r\n")] = 0;
        if (recognize(model, path, argc == 5)) {
            fprintf(stderr, "Cannot decode %s\n", path);
            failed = 1;
            break;
        }
    }
    failed |= ferror(paths);
    fclose(paths);
    tinyasr_free(model);
    return failed;
}
