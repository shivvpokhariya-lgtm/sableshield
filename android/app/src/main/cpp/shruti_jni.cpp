// JNI glue between SableShield (Kotlin) and the Cactus engine (cactus.h 4.1.0).
//
// The Cactus engine is a plain C library with GLOBAL state: there is no model
// handle and no stream handle. cactus_load() installs the weights, and the
// stream functions keep their session in the engine itself. That has two
// consequences, both enforced on the Kotlin side (CactusBridge):
//   1. Only one stream may run at a time, and only one thread may call into
//      the engine at all. CactusBridge serialises every call with a lock.
//   2. There is no unload. Once loaded, the model stays in memory until the
//      process dies; ShrutiRecognizer.close() therefore only ends the stream.
//
// Audio contract (from the engine's own Python wrapper and verified against
// the real 4.1.0 engine on this machine): PCM is float32 in [-1, 1], 16 kHz
// mono. Chunks are about a second each (16,000 samples). Every process call
// writes one JSON object into the out buffer:
//   {"text": "<words committed by this chunk>", "words": [...],
//    "pending": "<unconfirmed tail>", "language": "hi"|"en"|"",
//    "received": <seconds received>, "pass_ms": <decode time>}
// "text" fields join with a single space to make the full transcript.
// Return value is the bytes written, or negative on error; the human-readable
// reason is then in cactus_last_error().
//
// Keywords are one term per line ("\n"-joined), language is "en"/"hi" or
// NULL for auto-detect. Both match the engine's Python wrapper exactly.

#include <jni.h>

#include <cstdio>
#include <cstdlib>
#include <string>
#include <vector>

#include "cactus.h"

// 256 KiB: the engine's own wrapper budgets 4 KiB per second of audio;
// a one-second chunk can never come close to this. The vector is one byte
// longer so the JSON can always be NUL-terminated, even if the engine
// fills the buffer exactly.
static constexpr int kOutCapacity = 256 * 1024;

static std::string g_lastError;

static std::string takeLastError() {
    const char* err = cactus_last_error();
    g_lastError = (err != nullptr && err[0] != '\0') ? err : "unknown engine error";
    return g_lastError;
}

// Reads the whole file into memory. Returns false (with g_lastError set)
// when the file cannot be opened or read.
static bool readWholeFile(const char* path, std::vector<unsigned char>& out) {
    FILE* f = std::fopen(path, "rb");
    if (f == nullptr) {
        g_lastError = std::string("cannot open model file: ") + path;
        return false;
    }
    std::fseek(f, 0, SEEK_END);
    long size = std::ftell(f);
    std::fseek(f, 0, SEEK_SET);
    if (size <= 0) {
        std::fclose(f);
        g_lastError = std::string("model file is empty: ") + path;
        return false;
    }
    out.resize(static_cast<size_t>(size));
    size_t read = std::fread(out.data(), 1, out.size(), f);
    std::fclose(f);
    if (read != out.size()) {
        g_lastError = std::string("short read on model file: ") + path;
        return false;
    }
    return true;
}

// Converts the engine's out buffer (bytes written) into a Java String,
// or null on error (g_lastError set). The buffer is treated as UTF-8 JSON.
static jstring resultToString(JNIEnv* env, int code, char* out) {
    if (code < 0) {
        takeLastError();
        return nullptr;
    }
    if (code > kOutCapacity) code = kOutCapacity;
    out[code] = '\0';
    return env->NewStringUTF(out);
}

static const char* utfCharsOrNull(JNIEnv* env, jstring s, const char** out) {
    if (s == nullptr) {
        *out = nullptr;
        return nullptr;
    }
    *out = env->GetStringUTFChars(s, nullptr);
    return *out;
}

extern "C" {

JNIEXPORT jint JNICALL
Java_com_sableshield_app_CactusBridge_nativeLoad(JNIEnv* env, jclass, jstring modelPath) {
    const char* path = env->GetStringUTFChars(modelPath, nullptr);
    if (path == nullptr) return -1;
    std::vector<unsigned char> bytes;
    if (!readWholeFile(path, bytes)) {
        env->ReleaseStringUTFChars(modelPath, path);
        return -1;
    }
    // cactus_load copies/parses the weights into the engine's own storage,
    // so `bytes` can be freed as soon as this returns.
    int code = cactus_load(bytes.data(), static_cast<unsigned long long>(bytes.size()));
    if (code < 0) takeLastError();
    env->ReleaseStringUTFChars(modelPath, path);
    return code;
}

JNIEXPORT void JNICALL
Java_com_sableshield_app_CactusBridge_nativeSetThreads(JNIEnv*, jclass, jint threads) {
    cactus_set_threads(static_cast<int>(threads));
}

JNIEXPORT jstring JNICALL
Java_com_sableshield_app_CactusBridge_nativeStreamProcess(
        JNIEnv* env, jclass, jfloatArray pcm, jstring language, jstring keywords) {
    jfloat* samples = env->GetFloatArrayElements(pcm, nullptr);
    if (samples == nullptr) {
        g_lastError = "could not access audio buffer";
        return nullptr;
    }
    jsize count = env->GetArrayLength(pcm);
    const char* lang = nullptr;
    const char* kw = nullptr;
    utfCharsOrNull(env, language, &lang);
    utfCharsOrNull(env, keywords, &kw);
    std::vector<char> out(static_cast<size_t>(kOutCapacity) + 1);
    int code = cactus_stream_transcribe_process(
            samples, static_cast<int>(count), lang, kw, out.data(), kOutCapacity);
    if (lang != nullptr) env->ReleaseStringUTFChars(language, lang);
    if (kw != nullptr) env->ReleaseStringUTFChars(keywords, kw);
    env->ReleaseFloatArrayElements(pcm, samples, JNI_ABORT);
    return resultToString(env, code, out.data());
}

JNIEXPORT jstring JNICALL
Java_com_sableshield_app_CactusBridge_nativeStreamStop(JNIEnv* env, jclass) {
    std::vector<char> out(static_cast<size_t>(kOutCapacity) + 1);
    int code = cactus_stream_transcribe_stop(out.data(), kOutCapacity);
    return resultToString(env, code, out.data());
}

JNIEXPORT jstring JNICALL
Java_com_sableshield_app_CactusBridge_nativeTranscribe(
        JNIEnv* env, jclass, jfloatArray pcm, jstring language, jstring keywords,
        jboolean wordTimestamps) {
    jfloat* samples = env->GetFloatArrayElements(pcm, nullptr);
    if (samples == nullptr) {
        g_lastError = "could not access audio buffer";
        return nullptr;
    }
    jsize count = env->GetArrayLength(pcm);
    const char* lang = nullptr;
    const char* kw = nullptr;
    utfCharsOrNull(env, language, &lang);
    utfCharsOrNull(env, keywords, &kw);
    std::vector<char> out(static_cast<size_t>(kOutCapacity) + 1);
    int code = cactus_transcribe(
            samples, static_cast<int>(count), lang, kw,
            wordTimestamps ? 1 : 0, out.data(), kOutCapacity);
    if (lang != nullptr) env->ReleaseStringUTFChars(language, lang);
    if (kw != nullptr) env->ReleaseStringUTFChars(keywords, kw);
    env->ReleaseFloatArrayElements(pcm, samples, JNI_ABORT);
    return resultToString(env, code, out.data());
}

JNIEXPORT jstring JNICALL
Java_com_sableshield_app_CactusBridge_nativeLastError(JNIEnv* env, jclass) {
    return env->NewStringUTF(g_lastError.c_str());
}

}  // extern "C"
