cmake_minimum_required(VERSION 3.22.1)
project(whisper-jni)

set(WHISPER_ROOT_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../external/whisper.cpp")

# Erzwinge Release-Optimierungen für maximale Geschwindigkeit
if(NOT CMAKE_BUILD_TYPE)
    set(CMAKE_BUILD_TYPE Release)
endif()

set(CMAKE_C_FLAGS_RELEASE "${CMAKE_C_FLAGS_RELEASE} -O3 -fomit-frame-pointer")
set(CMAKE_CXX_FLAGS_RELEASE "${CMAKE_CXX_FLAGS_RELEASE} -O3 -fomit-frame-pointer")

# Dynamisches Backend-Loading: ggml wird als Satz von Shared-Libs gebaut
# (libggml-base.so + libggml-cpu-<variante>.so). Zur Laufzeit lädt unser JNI-Wrapper
# via ggml_backend_load_all_from_path() die zur CPU passende Variante mit dem besten
# Feature-Set (dotprod / i8mm / fp16 / sve...). Erfordert BUILD_SHARED_LIBS=ON.
set(BUILD_SHARED_LIBS ON CACHE BOOL "Build shared libraries for backend DL" FORCE)

set(GGML_BACKEND_DL ON CACHE BOOL "Load ggml backends dynamically" FORCE)
set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "Build all CPU feature variants" FORCE)
# GGML_NATIVE ist mit GGML_BACKEND_DL inkompatibel (Feature-Erkennung läuft zur Laufzeit).
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)

set(GGML_OPENMP ON CACHE BOOL "Enable OpenMP" FORCE)
set(GGML_NO_ACCELERATE ON CACHE BOOL "" FORCE)

# Auf Android libomp STATISCH in die .so linken, damit kein separates libomp.so
# ins APK muss (sonst dlopen-Crash zur Laufzeit). CMakes FindOpenMP würde sonst
# den absoluten Pfad zu libomp.so linken (-> NEEDED libomp.so). Wir lenken die
# aufzulösende Bibliothek deshalb auf das statische libomp.a des NDK um.
if(ANDROID)
    if(ANDROID_ABI STREQUAL "arm64-v8a")
        set(_omp_arch "aarch64")
    elseif(ANDROID_ABI STREQUAL "armeabi-v7a")
        set(_omp_arch "arm")
    elseif(ANDROID_ABI STREQUAL "x86_64")
        set(_omp_arch "x86_64")
    elseif(ANDROID_ABI STREQUAL "x86")
        set(_omp_arch "i386")
    endif()

    # LLVM-Toolchain-Wurzel aus dem Compiler-Pfad ableiten (.../bin/clang -> .../prebuilt/<host>)
    get_filename_component(_llvm_bin "${CMAKE_C_COMPILER}" DIRECTORY)
    get_filename_component(_llvm_root "${_llvm_bin}" DIRECTORY)

    file(GLOB _omp_static "${_llvm_root}/lib/clang/*/lib/linux/${_omp_arch}/libomp.a")
    if(_omp_static)
        list(GET _omp_static 0 _omp_static)
        set(OpenMP_omp_LIBRARY "${_omp_static}" CACHE FILEPATH "Static libomp for Android" FORCE)
        message(STATUS "Using static libomp: ${_omp_static}")
    else()
        message(WARNING "Static libomp.a not found for ${ANDROID_ABI} - falling back to shared libomp.so")
    endif()

    set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -static-openmp")
    set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -static-openmp")
endif()

# Keine manuellen -march/NEON-Flags: GGML_CPU_ALL_VARIANTS setzt pro CPU-Variante
# eigene -march-Flags (armv8.0 bis armv9.2). Feste Flags hier würden damit kollidieren.

add_subdirectory("${WHISPER_ROOT_DIR}/ggml" ggml_build)

# Die Whisper-Core-Library
add_library(whisper_core STATIC "${WHISPER_ROOT_DIR}/src/whisper.cpp")
target_include_directories(whisper_core PUBLIC
    "${WHISPER_ROOT_DIR}/include"
    "${WHISPER_ROOT_DIR}/src"
)

target_link_libraries(whisper_core PUBLIC ggml)
target_compile_definitions(whisper_core PRIVATE WHISPER_VERSION="1.7.4")

# JNI Wrapper
add_library(whisper-jni SHARED whisper_jni.cpp)

target_link_libraries(whisper-jni
    whisper_core
    log
)

target_include_directories(whisper-jni PRIVATE
    "${WHISPER_ROOT_DIR}/include"
    "${WHISPER_ROOT_DIR}/ggml/include"
)

target_compile_definitions(whisper-jni PRIVATE
    WHISPER_VERSION="1.7.4"
    _GNU_SOURCE
)
