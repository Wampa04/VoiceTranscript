# VoiceTranscript

VoiceTranscript ist eine Android-Anwendung, die mithilfe von `whisper.cpp` (OpenAI Whisper) Audioaufnahmen lokal auf dem Gerät transkribiert. Die App legt besonderen Wert auf Datenschutz, da die Verarbeitung offline erfolgt.

## Features

- **Lokale Transkription:** Nutzt die Whisper-Modelle direkt auf dem Smartphone via JNI/NDK.
- **Modell-Management:** Verschiedene Whisper-Modelle (Base, Small) können innerhalb der App heruntergeladen (SHA-256-geprüft) und ausgewählt werden. Alle Modelle stehen in `app/src/main/assets/models.json`; ein weiteres Modell für eine vorhandene Engine braucht nur einen Eintrag dort.
- **NVIDIA Parakeet:** Alternativ zu Whisper steht `parakeet-tdt-0.6b-v3` (int8, ~640 MiB) über [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) zur Verfügung. Es erkennt die Sprache selbst (25 europäische Sprachen, darunter Deutsch und Englisch); die Sprachauswahl wird dabei ignoriert. Modell: © NVIDIA, Lizenz [CC-BY-4.0](https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3).
- **Sprachauswahl:** Unterstützung für verschiedene Audiosprachen.
- **Share Intent:** Audio-Dateien können direkt aus anderen Apps an VoiceTranscript geteilt werden.
- **Material 3 Design:** Moderne Benutzeroberfläche mit Jetpack Compose.

## Tech Stack

- **Sprache:** Kotlin
- **UI:** Jetpack Compose
- **Architektur:** MVVM mit Dagger Hilt (Dependency Injection)
- **Audio-Engine:** `whisper.cpp` via C++ JNI
- **Zweite Engine:** sherpa-onnx (ONNX Runtime) für Parakeet; das AAR lädt Gradle beim ersten Build vom GitHub-Release (SHA-256-geprüft) nach `app/libs/`
- **Netzwerk:** OkHttp für den Modell-Download
- **Hintergrund:** FFmpeg-Kit für die Audio-Konvertierung (WAV 16kHz)

## Projektstruktur

- `app/`: Die Android-Anwendung (Compose UI, ViewModels, Hilt-Module).
- `whisper-jni/`: NDK-Modul, das die C++-Anbindung an `whisper.cpp` bereitstellt.
- `external/whisper.cpp`: Git-Submodul mit der originalen Whisper-Implementierung.
