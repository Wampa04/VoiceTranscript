package com.voicetranscript

enum class WhisperModel(val modelName: String, val displayName: String, val size: String) {
    BASE("base-q8_0", "Base", "78 MiB"),
    SMALL_5BIT("small-q5_1", "Small (5-bit)", "181 MiB"),
    SMALL_8BIT("small-q8_0", "Small (8-bit)", "252 MiB"),
    // NVIDIA Parakeet über sherpa-onnx (CC-BY-4.0); erkennt die Sprache selbst.
    PARAKEET_V3("parakeet-tdt-0.6b-v3-int8", "Parakeet TDT v3 (NVIDIA)", "~640 MiB");
}
