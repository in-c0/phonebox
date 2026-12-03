# Native side of Ambient: whisper.cpp (wake confirmer, dictation, Silero VAD) behind a small JNI bridge.
# Rebuilt 2026-12-03: the original file was never committed (.gitignore had "*.txt"), so main could not be
# built from a clean clone. Library layout matches the shipped 0.2.9 APK: shared whisper/ggml, one ggml CPU
# library per ARM generation picked at start (Whisper.nBackends).
cmake_minimum_required(VERSION 3.22.1)
project(ambientwhisper C CXX)

include(FetchContent)
# v1.9.6 (0.2.9 shipped a 1.9.6-dev checkout of master). Pinned by commit.
FetchContent_Declare(whisper
    GIT_REPOSITORY https://github.com/ggml-org/whisper.cpp
    GIT_TAG 96ec4d9823e9d0211944172da35f9f29134af990)

set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)        # CPU backend as loadable libraries …
set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)  # … one per ARM generation (dotprod, fp16, i8mm, SVE2, SME)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
FetchContent_MakeAvailable(whisper)

add_library(ambientwhisper SHARED whisper_jni.c)
target_link_libraries(ambientwhisper PRIVATE whisper ggml ggml-base log)
