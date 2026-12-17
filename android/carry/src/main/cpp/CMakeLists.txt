cmake_minimum_required(VERSION 3.22.1)
project(carry C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)   # dotprod / i8mm / SVE2 / SME picked at start
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)

# GPU: Vulkan. The Flip7's Xclipse 950 has no OpenCL or Hexagon path in llama.cpp; both of those target Qualcomm.
option(CARRY_VULKAN "Build the Vulkan backend" ON)
if (CARRY_VULKAN)
    include(FetchContent)
    FetchContent_Declare(vkheaders GIT_REPOSITORY https://github.com/KhronosGroup/Vulkan-Headers GIT_TAG v1.4.321 GIT_SHALLOW ON)
    FetchContent_MakeAvailable(vkheaders)        # the NDK has vulkan.h but not vulkan.hpp
    set(Vulkan_INCLUDE_DIR ${vkheaders_SOURCE_DIR}/include CACHE PATH "" FORCE)
    set(GGML_VULKAN ON CACHE BOOL "" FORCE)
endif()

include(llama.cmake)

# whisper.cpp on llama.cpp's ggml: one copy of ggml in the process.
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
FetchContent_Declare(whisper GIT_REPOSITORY https://github.com/ggml-org/whisper.cpp GIT_TAG 96ec4d9823e9d0211944172da35f9f29134af990)
FetchContent_MakeAvailable(whisper)
# Lets a reading stop in the middle of the encoder (speech_drop.cpp).
target_sources(whisper PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/speech_drop.cpp)
target_compile_definitions(whisper PRIVATE ggml_backend_sched_graph_compute=carry_sched_compute)

add_library(carry SHARED carry_jni.cpp engine.cpp)
target_include_directories(carry PRIVATE ${llama_SOURCE_DIR}/tools/mtmd)
target_link_libraries(carry PRIVATE mtmd llama whisper ggml ggml-base log)
# The backends are loaded by name at run time, so nothing links them; build them with the app anyway.
get_property(_all DIRECTORY ${llama_SOURCE_DIR}/ggml/src PROPERTY BUILDSYSTEM_TARGETS)
foreach(t IN LISTS _all)
    if (t MATCHES "^ggml-(cpu|vulkan)")
        add_dependencies(carry ${t})
    endif()
endforeach()
if (TARGET ggml-vulkan)
    add_dependencies(carry ggml-vulkan)
endif()
