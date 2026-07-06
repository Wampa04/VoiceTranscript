#include <jni.h>
#include <string>
#include <vector>
#include <fstream>
#include <android/log.h>
#include <thread>
#include <algorithm>
#include <cstdio>
#include <cstdint>
#include <mutex>
#include "whisper.h"
#include "ggml.h"
#include "ggml-backend.h"

#define TAG "WhisperJNI"
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

// Liest die maximale Taktrate eines CPU-Kerns (in kHz) aus sysfs, -1 bei Fehler.
static int read_cpu_max_freq(int cpu) {
    char path[128];
    snprintf(path, sizeof(path),
             "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", cpu);
    FILE * f = fopen(path, "r");
    if (!f) return -1;
    int freq = -1;
    if (fscanf(f, "%d", &freq) != 1) freq = -1;
    fclose(f);
    return freq;
}

// Ermittelt die optimale Thread-Anzahl: nur das schnelle CPU-Cluster (Prime+Big),
// damit langsame little-Cores nicht die Barrier-Synchronisation pro Layer ausbremsen.
// Fällt bei nicht lesbarem cpufreq konservativ auf min(4, Kerne) zurück.
static int get_optimal_threads() {
    const int n_cpu = (int) std::thread::hardware_concurrency();
    if (n_cpu <= 1) return std::max(1, n_cpu);

    std::vector<int> freqs;
    freqs.reserve(n_cpu);
    int max_freq = 0;
    int min_freq = INT32_MAX;
    for (int i = 0; i < n_cpu; ++i) {
        int fr = read_cpu_max_freq(i);
        freqs.push_back(fr);
        if (fr > 0) {
            if (fr > max_freq) max_freq = fr;
            if (fr < min_freq) min_freq = fr;
        }
    }

    // cpufreq nicht lesbar (z.B. eingeschränkte Rechte) -> konservativer Fallback.
    if (max_freq <= 0) {
        return std::min(4, std::max(1, n_cpu));
    }

    // Schwelle in der Mitte zwischen langsamstem und schnellstem Kern trennt das
    // little-Cluster sauber ab (bi-/trimodale Taktverteilung auf big.LITTLE-SoCs).
    const int threshold = min_freq + (max_freq - min_freq) / 2;
    int fast = 0;
    for (int fr : freqs) {
        if (fr > 0 && fr >= threshold) fast++;
    }

    // Auf mindestens 1 und ein sinnvolles Maximum begrenzen.
    return std::min(std::max(fast, 1), 8);
}

bool read_wav(const std::string & filename, std::vector<float> & pcmf) {
    std::ifstream file(filename, std::ios::binary);
    if (!file.is_open()) {
        LOGE("Konnte Audio-Datei nicht öffnen: %s", filename.c_str());
        return false;
    }

    char header[44];
    file.read(header, 44);
    if (file.gcount() < 44) return false;

    file.seekg(0, std::ios::end);
    size_t file_size = file.tellg();
    file.seekg(44, std::ios::beg);

    size_t n_samples = (file_size - 44) / 2;
    std::vector<int16_t> pcm16(n_samples);
    file.read((char*)pcm16.data(), n_samples * 2);

    pcmf.resize(n_samples);
    for (size_t i = 0; i < n_samples; ++i) {
        pcmf[i] = (float)pcm16[i] / 32768.0f;
    }

    return true;
}

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_voicetranscript_ndk_WhisperLib_init(JNIEnv *env, jobject thiz, jstring model_path, jstring lib_dir) {
    const char *path = env->GetStringUTFChars(model_path, nullptr);
    const char *libs = env->GetStringUTFChars(lib_dir, nullptr);

    // Backend-Varianten (libggml-cpu-*.so) einmalig aus dem nativeLibraryDir laden.
    // ggml wählt anhand der zur Laufzeit erkannten CPU-Features die beste Variante.
    // whisper.cpp selbst ruft ggml_backend_load_all() nicht auf -> wir müssen das tun.
    static std::once_flag g_backends_once;
    std::call_once(g_backends_once, [&]{
        LOGD("Lade ggml Backends aus: %s", libs);
        ggml_backend_load_all_from_path(libs);

        // Verifizieren, dass tatsächlich ein Backend registriert wurde. Mit
        // GGML_BACKEND_DL ist der CPU-Kernel nur über den Laufzeit-Load verfügbar;
        // findet der Scan nichts, gibt es 0 Devices und jede Transkription schlägt fehl.
        const size_t n_dev = ggml_backend_dev_count();
        if (n_dev == 0) {
            LOGE("Kein ggml-Backend geladen (0 Devices)! Suchpfad: %s - "
                 "Transkription wird fehlschlagen.", libs);
        } else {
            for (size_t i = 0; i < n_dev; ++i) {
                LOGD("ggml Backend[%zu]: %s", i,
                     ggml_backend_dev_name(ggml_backend_dev_get(i)));
            }
        }
    });

    LOGD("Initialisiere Whisper-Kontext mit Model: %s", path);
    LOGD("System Info: %s", whisper_print_system_info());

    struct whisper_context_params params = whisper_context_default_params();
    struct whisper_context * ctx = whisper_init_from_file_with_params(path, params);

    env->ReleaseStringUTFChars(model_path, path);
    env->ReleaseStringUTFChars(lib_dir, libs);

    if (ctx == nullptr) {
        LOGE("Fehler beim Initialisieren des Whisper-Kontexts!");
        return 0;
    }

    return (jlong) ctx;
}

JNIEXPORT jstring JNICALL
Java_com_voicetranscript_ndk_WhisperLib_transcribeFile(JNIEnv *env, jobject thiz, jlong context_handle, jstring audio_path, jstring language) {
    const char *a_path = env->GetStringUTFChars(audio_path, nullptr);
    const char *lang = env->GetStringUTFChars(language, nullptr);
    struct whisper_context * ctx = (struct whisper_context *) context_handle;

    if (ctx == nullptr) {
        LOGE("Transkription abgebrochen: Kontext ist null!");
        env->ReleaseStringUTFChars(audio_path, a_path);
        env->ReleaseStringUTFChars(language, lang);
        return env->NewStringUTF("Fehler: Kontext nicht initialisiert.");
    }

    LOGD("Starte Inferenz für: %s (Sprache: %s)", a_path, lang);

    std::vector<float> pcmf;
    if (!read_wav(a_path, pcmf)) {
        env->ReleaseStringUTFChars(audio_path, a_path);
        env->ReleaseStringUTFChars(language, lang);
        return env->NewStringUTF("Fehler: Audio-Datei konnte nicht gelesen werden.");
    }

    whisper_full_params wparams = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);

    // Thread-Anzahl einmalig ermitteln und cachen (thread-safe durch static init).
    static const int optimal_threads = get_optimal_threads();
    wparams.n_threads = optimal_threads;

    LOGD("Nutze %d Threads für Inferenz (Hardware meldet %u)",
         wparams.n_threads, std::thread::hardware_concurrency());

    wparams.translate = false;
    wparams.language = lang;
    wparams.print_progress = false;

    long long t_start = ggml_time_ms();
    if (whisper_full(ctx, wparams, pcmf.data(), pcmf.size()) != 0) {
        env->ReleaseStringUTFChars(audio_path, a_path);
        env->ReleaseStringUTFChars(language, lang);
        return env->NewStringUTF("Fehler während der Transkription.");
    }
    long long t_end = ggml_time_ms();
    LOGD("Inferenz dauerte: %lld ms", (t_end - t_start));

    std::string result = "";
    int n_segments = whisper_full_n_segments(ctx);
    for (int i = 0; i < n_segments; ++i) {
        result += whisper_full_get_segment_text(ctx, i);
    }

    LOGD("Transkription abgeschlossen.");
    env->ReleaseStringUTFChars(audio_path, a_path);
    env->ReleaseStringUTFChars(language, lang);

    return env->NewStringUTF(result.c_str());
}

JNIEXPORT void JNICALL
Java_com_voicetranscript_ndk_WhisperLib_freeContext(JNIEnv *env, jobject thiz, jlong context_handle) {
    struct whisper_context * ctx = (struct whisper_context *) context_handle;
    if (ctx != nullptr) {
        whisper_free(ctx);
        LOGD("Whisper-Kontext freigegeben.");
    }
}

}
