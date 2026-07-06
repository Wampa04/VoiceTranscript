#include <jni.h>
#include <string>
#include <vector>
#include <fstream>
#include <android/log.h>
#include <thread>
#include <algorithm>
#include <cstdio>
#include <cstdint>
#include <cstring>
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

// Liest ein 16-bit-PCM-WAV in normalisierte float-Mono-Samples.
// Statt einen festen 44-Byte-Header anzunehmen, wird die RIFF/WAVE-Struktur
// geparst: der 'fmt '-Chunk kann länger als 16 Byte sein, vor 'data' können
// weitere Chunks (LIST/fact/bext/...) stehen, und die 'data'-Größe bestimmt die
// tatsächliche Sample-Anzahl (nicht "Dateiende - 44").
bool read_wav(const std::string & filename, std::vector<float> & pcmf) {
    std::ifstream file(filename, std::ios::binary);
    if (!file.is_open()) {
        LOGE("Konnte Audio-Datei nicht öffnen: %s", filename.c_str());
        return false;
    }

    auto read_u16 = [&](uint16_t & out) -> bool {
        unsigned char b[2];
        file.read(reinterpret_cast<char *>(b), 2);
        if (file.gcount() != 2) return false;
        out = (uint16_t) (b[0] | (b[1] << 8));
        return true;
    };
    auto read_u32 = [&](uint32_t & out) -> bool {
        unsigned char b[4];
        file.read(reinterpret_cast<char *>(b), 4);
        if (file.gcount() != 4) return false;
        out = (uint32_t) b[0] | ((uint32_t) b[1] << 8) |
              ((uint32_t) b[2] << 16) | ((uint32_t) b[3] << 24);
        return true;
    };
    auto read_tag = [&](char tag[4]) -> bool {
        file.read(tag, 4);
        return file.gcount() == 4;
    };

    // RIFF-Container-Header: "RIFF" <size> "WAVE"
    char tag[4];
    uint32_t riff_size;
    if (!read_tag(tag) || std::memcmp(tag, "RIFF", 4) != 0) {
        LOGE("Keine RIFF-Datei: %s", filename.c_str());
        return false;
    }
    if (!read_u32(riff_size) || !read_tag(tag) || std::memcmp(tag, "WAVE", 4) != 0) {
        LOGE("Kein WAVE-Format: %s", filename.c_str());
        return false;
    }
    (void) riff_size;  // Chunk-Walk nutzt die einzelnen Chunk-Größen, nicht die RIFF-Größe.

    uint16_t num_channels    = 1;
    uint16_t bits_per_sample = 16;
    uint32_t sample_rate     = 0;
    bool     fmt_seen        = false;
    uint32_t data_size       = 0;
    bool     data_found      = false;

    // Chunks durchlaufen, bis der 'data'-Chunk erreicht ist.
    while (read_tag(tag)) {
        uint32_t chunk_size;
        if (!read_u32(chunk_size)) break;

        if (std::memcmp(tag, "fmt ", 4) == 0) {
            if (chunk_size < 16) {
                LOGE("fmt-Chunk zu klein (%u Byte): %s", chunk_size, filename.c_str());
                return false;
            }
            uint16_t audio_format, block_align;
            uint32_t byte_rate;
            if (!read_u16(audio_format) || !read_u16(num_channels) ||
                !read_u32(sample_rate)  || !read_u32(byte_rate) ||
                !read_u16(block_align)  || !read_u16(bits_per_sample)) {
                LOGE("Unvollständiger fmt-Chunk: %s", filename.c_str());
                return false;
            }
            (void) byte_rate;
            (void) block_align;
            fmt_seen = true;
            // Nur PCM (1) bzw. EXTENSIBLE (0xFFFE, hier als PCM-Subformat angenommen)
            // akzeptieren. A-law/µ-law/IEEE-float würden sonst als roher s16 fehlgedeutet.
            if (audio_format != 1 && audio_format != 0xFFFE) {
                LOGE("Nicht unterstütztes WAV-Format (audio_format=%u): %s",
                     audio_format, filename.c_str());
                return false;
            }
            // fmt-Chunk kann länger sein (18/40 Byte); Rest + Word-Padding überspringen.
            std::streamoff skip = (std::streamoff) chunk_size - 16 + (chunk_size & 1);
            if (skip > 0) file.seekg(skip, std::ios::cur);
        } else if (std::memcmp(tag, "data", 4) == 0) {
            data_size   = chunk_size;
            data_found  = true;
            break;  // Position steht jetzt am ersten Sample-Byte.
        } else {
            // Unbekannter Chunk (LIST/fact/bext/...) inkl. Word-Padding überspringen.
            file.seekg((std::streamoff) chunk_size + (chunk_size & 1), std::ios::cur);
        }
    }

    if (!data_found) {
        LOGE("Kein 'data'-Chunk gefunden: %s", filename.c_str());
        return false;
    }
    if (fmt_seen && bits_per_sample != 16) {
        LOGE("Nur 16-bit PCM unterstützt (bits_per_sample=%u): %s",
             bits_per_sample, filename.c_str());
        return false;
    }
    if (fmt_seen && sample_rate != WHISPER_SAMPLE_RATE) {
        LOGE("Warnung: Sample-Rate %u != %d Hz - Transkription evtl. ungenau.",
             sample_rate, WHISPER_SAMPLE_RATE);
    }

    // data_size gegen die tatsächlich vorhandene Restlänge kappen (fehlerhafte oder
    // streaming-Header mit 0xFFFFFFFF).
    const std::streampos data_start = file.tellg();
    file.seekg(0, std::ios::end);
    const std::streamoff remaining = file.tellg() - data_start;
    file.seekg(data_start, std::ios::beg);

    uint64_t bytes = data_size;
    if (remaining >= 0 && (uint64_t) remaining < bytes) bytes = (uint64_t) remaining;

    size_t n_int16 = (size_t) (bytes / sizeof(int16_t));
    if (n_int16 == 0) {
        LOGE("WAV enthält keine Samples: %s", filename.c_str());
        return false;
    }

    std::vector<int16_t> pcm16(n_int16);
    file.read(reinterpret_cast<char *>(pcm16.data()),
              (std::streamsize) (n_int16 * sizeof(int16_t)));
    n_int16 = (size_t) (file.gcount() / (std::streamsize) sizeof(int16_t));

    if (num_channels > 1) {
        // Mehrkanalig -> zu Mono downmixen (Kanal-Mittelwert pro Frame).
        const size_t frames = n_int16 / num_channels;
        pcmf.resize(frames);
        for (size_t i = 0; i < frames; ++i) {
            int32_t acc = 0;
            for (uint16_t c = 0; c < num_channels; ++c) {
                acc += pcm16[i * num_channels + c];
            }
            pcmf[i] = (float) acc / num_channels / 32768.0f;
        }
    } else {
        pcmf.resize(n_int16);
        for (size_t i = 0; i < n_int16; ++i) {
            pcmf[i] = (float) pcm16[i] / 32768.0f;
        }
    }

    // Kurzer/leerer data-Chunk oder frames==0 beim Downmix -> nicht als Erfolg
    // durchwinken, sonst liefert whisper_full(..., 0) eine leere „erfolgreiche"
    // Transkription statt eines Fehlers.
    if (pcmf.empty()) {
        LOGE("WAV lieferte keine Samples (leerer/zu kurzer data-Chunk): %s", filename.c_str());
        return false;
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
