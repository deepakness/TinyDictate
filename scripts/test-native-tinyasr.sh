#!/usr/bin/env bash
# Runs the engine's own tests, then real speech through the same C API the app uses.
# Needs espeak-ng to synthesize the test sentences.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TINYASR_DIR="${ROOT_DIR}/third_party/tinyasr"
ASSETS_DIR="${ROOT_DIR}/assets/tinyasr_models"
WORK_DIR="/tmp/tinydictate-native-test"

mkdir -p "${WORK_DIR}"

if [ ! -f "${TINYASR_DIR}/Cargo.toml" ]; then
  echo "Run 'npm run build:native' first: it fetches the TinyASR source." >&2
  exit 1
fi
bash "${ROOT_DIR}/scripts/download-test-models.sh"

echo "=== 1. Running Rust unit tests for tinyasr ==="
(cd "${TINYASR_DIR}" && cargo test --release --features c-api)

echo "=== 2. Building host static library libtinyasr.a ==="
(cd "${TINYASR_DIR}" && cargo build --release --features c-api)

echo "=== 3. Decompressing models for integration test ==="
gunzip -c "${ASSETS_DIR}/en-ru-uk.tzf.gz" > "${WORK_DIR}/en-ru-uk.tzf"
gunzip -c "${ASSETS_DIR}/silero_vad.onnx.gz" > "${WORK_DIR}/silero_vad.onnx"
gunzip -c "${ASSETS_DIR}/tinypar.tpar.gz" > "${WORK_DIR}/tinypar.tpar"
gunzip -c "${ASSETS_DIR}/tinylid.bin.gz" > "${WORK_DIR}/tinylid.bin"

echo "=== 4. Preparing 16 kHz mono English & Hindi speech WAVs ==="
SPEECH_WAV="${WORK_DIR}/speech_16k.wav"
HINDI_WAV="${WORK_DIR}/hindi_16k.wav"
resample_16k() {
  python3 - "$1" "$2" <<'PY'
import wave, struct, sys
src, dst = sys.argv[1], sys.argv[2]
with wave.open(src, 'rb') as r:
    rate = r.getframerate()
    ch = r.getnchannels()
    sw = r.getsampwidth()
    raw = r.readframes(r.getnframes())
assert sw == 2, f"Expected 16-bit PCM, got {sw}"
samples = struct.unpack(f"<{len(raw)//2}h", raw)
if ch > 1:
    samples = samples[::ch]
target_rate = 16000
out_len = int(len(samples) * target_rate / rate)
out = [0] * int(target_rate * 0.3)
for i in range(out_len):
    pos = i * rate / target_rate
    idx = int(pos)
    frac = pos - idx
    a = samples[idx]
    b = samples[idx + 1] if idx + 1 < len(samples) else a
    out.append(int(a + (b - a) * frac))
out.extend([0] * (target_rate * 1))
with wave.open(dst, 'wb') as w:
    w.setnchannels(1)
    w.setsampwidth(2)
    w.setframerate(target_rate)
    w.writeframes(struct.pack(f"<{len(out)}h", *out))
print(f"Resampled {rate}Hz -> 16000Hz ({len(out)/16000:.2f}s) -> {dst}")
PY
}

if command -v espeak-ng >/dev/null 2>&1; then
  espeak-ng -s 145 -w "${WORK_DIR}/raw.wav" "Hello world. This is an offline speech recognition test running locally on device."
  resample_16k "${WORK_DIR}/raw.wav" "${SPEECH_WAV}"
  espeak-ng -v hi -s 130 -w "${WORK_DIR}/raw_hi.wav" "मैं आज बाज़ार जा रहा हूँ और मुझे बहुत अच्छा लग रहा है।"
  resample_16k "${WORK_DIR}/raw_hi.wav" "${HINDI_WAV}"
else
  echo "espeak-ng is required, e.g. sudo apt install espeak-ng" >&2
  exit 1
fi

echo "=== 5. Compiling & running C API integration test harness (TinyASR + TinyLID) ==="
cat > "${WORK_DIR}/test_harness.c" <<'EOF'
#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "tinyasr.h"
#include "tinylid.h"

static uint8_t *read_file_bytes(const char *path, size_t *out_len) {
    FILE *f = fopen(path, "rb");
    assert(f != NULL);
    fseek(f, 0, SEEK_END);
    long sz = ftell(f);
    assert(sz > 0);
    rewind(f);
    uint8_t *buf = (uint8_t *)malloc((size_t)sz);
    assert(buf != NULL);
    assert(fread(buf, 1, (size_t)sz, f) == (size_t)sz);
    fclose(f);
    *out_len = (size_t)sz;
    return buf;
}

static float *read_wav_16k(const char *path, size_t *out_n) {
    FILE *f = fopen(path, "rb");
    assert(f != NULL);
    fseek(f, 0, SEEK_END);
    long sz = ftell(f);
    assert(sz > 44);
    fseek(f, 44, SEEK_SET);
    size_t n = (size_t)(sz - 44) / 2;
    int16_t *raw = (int16_t *)malloc(n * sizeof(int16_t));
    assert(raw != NULL);
    size_t got = fread(raw, sizeof(int16_t), n, f);
    fclose(f);
    float *pcm = (float *)malloc(got * sizeof(float));
    assert(pcm != NULL);
    for (size_t i = 0; i < got; i++) pcm[i] = (float)raw[i] / 32768.0f;
    free(raw);
    *out_n = got;
    return pcm;
}

int main(int argc, char **argv) {
    assert(argc == 7);
    const char *asr_path = argv[1];
    const char *vad_path = argv[2];
    const char *para_path = argv[3];
    const char *lid_path = argv[4];
    const char *wav_path = argv[5];
    const char *hindi_wav_path = argv[6];

    uint32_t ver = tinyasr_version();
    printf("tinyasr_version() = %u\n", ver);
    assert(ver >= 10);

    // Test 0: TinyLID auto language identification on English & Hindi
    size_t lid_len = 0, vad_len = 0;
    uint8_t *lid_bytes = read_file_bytes(lid_path, &lid_len);
    uint8_t *vad_bytes = read_file_bytes(vad_path, &vad_len);
    TinylidModel *lid = tinylid_load(lid_bytes, lid_len);
    free(lid_bytes);
    assert(lid != NULL);
    assert(tinylid_set_vad(lid, vad_bytes, vad_len) == 0);
    free(vad_bytes);
    tinylid_set_threads(lid, 2);
    printf("Loaded TinyLID with %u languages\n", tinylid_num_languages(lid));

    size_t n = 0, n_hi = 0;
    float *pcm = read_wav_16k(wav_path, &n);
    float *pcm_hi = read_wav_16k(hindi_wav_path, &n_hi);

    char detected[32] = {0};
    float prob = 0.0f;
    // Detect from first 2.0s of English speech among en,hi,fr,de
    size_t first_2s = n < 32000 ? n : 32000;
    int32_t rc_en = tinylid_detect(lid, pcm, first_2s, "en,hi,fr,de", detected, sizeof(detected), &prob);
    printf("[lid-en] rc=%d lang=%s p=%.3f\n", rc_en, detected, prob);
    assert(rc_en == 1 && strcmp(detected, "en") == 0);

    char detected_hi[32] = {0};
    float prob_hi = 0.0f;
    int32_t rc_hi = tinylid_detect(lid, pcm_hi, n_hi, "en,hi,fr,de", detected_hi, sizeof(detected_hi), &prob_hi);
    printf("[lid-hi] rc=%d lang=%s p=%.3f\n", rc_hi, detected_hi, prob_hi);
    assert(rc_hi == 1 && strcmp(detected_hi, "hi") == 0);

    free(pcm_hi);
    tinylid_free(lid);

    char err[512] = {0};
    tinyasr_models *m = tinyasr_load_file(asr_path, vad_path, err, sizeof(err));
    if (!m) {
        fprintf(stderr, "tinyasr_load_file failed: %s\n", err);
        return 1;
    }

    uint32_t lc = tinyasr_lang_count(m);
    printf("Loaded model with %u languages:", lc);
    for (uint32_t i = 0; i < lc; i++) printf(" %s", tinyasr_lang(m, i));
    printf(" (chunk_ms=%u)\n", tinyasr_chunk_ms(m));
    assert(lc >= 3);

    int para_ok = tinyasr_set_para_file(m, para_path, err, sizeof(err));
    assert(para_ok == 1);
    tinyasr_set_threads(m, 2);

    printf("Loaded WAV: %zu samples (%.2f s)\n", n, (double)n / 16000.0);

    // Test 1: Live streaming session in 100 ms chunks (exact same cadence as Android AudioCapture)
    tinyasr_session *s = tinyasr_session_new(m, "en", NULL, 4, 0, err, sizeof(err));
    if (!s) {
        fprintf(stderr, "tinyasr_session_new failed: %s\n", err);
        return 2;
    }
    int events_seen = 0;
    int stream_matched = 0;
    for (size_t off = 0; off < n; off += 1600) {
        size_t chunk = (n - off < 1600) ? (n - off) : 1600;
        const char *ev = tinyasr_session_push(s, pcm + off, chunk);
        if (ev && strcmp(ev, "[]") != 0) {
            events_seen++;
            if (strstr(ev, "offline") != NULL && strstr(ev, "recognition") != NULL) {
                stream_matched = 1;
            }
            printf("[stream] %s\n", ev);
        }
    }
    const char *fin = tinyasr_session_finish(s);
    printf("[finish] %s\n", fin ? fin : "NULL");
    if (fin && strcmp(fin, "[]") != 0) {
        events_seen++;
        if (strstr(fin, "offline") != NULL && strstr(fin, "recognition") != NULL) {
            stream_matched = 1;
        }
    }
    tinyasr_session_free(s);

    // Test 2: Full-context file API
    tinyasr_file *tf = tinyasr_file_new(m, "en", 4, err, sizeof(err));
    assert(tf != NULL);
    tinyasr_file_push(tf, pcm, n);
    tinyasr_file_finish(tf);
    const char *piece;
    int pieces = 0;
    int file_matched = 0;
    while ((piece = tinyasr_file_next(tf)) != NULL) {
        pieces++;
        if (strstr(piece, "offline") != NULL && strstr(piece, "recognition") != NULL) {
            file_matched = 1;
        }
        printf("[file] %s\n", piece);
    }
    tinyasr_file_free(tf);

    free(pcm);
    tinyasr_free(m);
    assert(events_seen > 0);
    assert(stream_matched == 1);
    assert(pieces > 0);
    assert(file_matched == 1);
    printf("PASS: TinyLID (en+hi) + TinyASR native streaming & file C API verified (stream_events=%d, file_pieces=%d).\n", events_seen, pieces);
    return 0;
}
EOF

gcc -O2 -I "${TINYASR_DIR}/include" "${WORK_DIR}/test_harness.c" \
    "${TINYASR_DIR}/target/release/libtinyasr.a" -lm -lpthread -ldl \
    -o "${WORK_DIR}/test_harness"

"${WORK_DIR}/test_harness" \
    "${WORK_DIR}/en-ru-uk.tzf" \
    "${WORK_DIR}/silero_vad.onnx" \
    "${WORK_DIR}/tinypar.tpar" \
    "${WORK_DIR}/tinylid.bin" \
    "${SPEECH_WAV}" \
    "${HINDI_WAV}"
