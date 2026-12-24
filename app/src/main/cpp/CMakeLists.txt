cmake_minimum_required(VERSION 3.22.1)
project("metronomo" LANGUAGES CXX)

add_library(
    metronomo
    SHARED
    jni_bridge.cpp
    MetronomeEngine.cpp
    SynthEngine.cpp
)

target_compile_options(
    metronomo
    PRIVATE
    -std=c++20
    -O3
    -march=armv8.2-a
    -fno-math-errno
    -fno-exceptions
    -fno-rtti
    -ffunction-sections
    -fdata-sections
    -fvisibility=hidden
    -Wall
    -Wextra
)

target_link_options(
    metronomo
    PRIVATE
    -Wl,-z,max-page-size=16384
    -Wl,--gc-sections
    -Wl,--exclude-libs,ALL
)

target_link_libraries(
    metronomo
    PRIVATE
    aaudio
    log
)
