# Builds libshruti_jni.so: the thin JNI glue in shruti_jni.cpp, statically
# linked against the prebuilt Cactus engine (libcactus.a, release 4.1.0,
# Apache-2.0) vendored under prebuilt/<abi>/.
#
# The engine ships ONLY as a static archive for Android (there is no
# libcactus.so in the 4.1.0 release), so there is no .so to drop into
# jniLibs — the archive is linked into our own .so here instead.
#
# ABIs: arm64-v8a (every modern phone) and armeabi-v7a (older 32-bit phones);
# both archives are in the 4.1.0 release. riscv64 exists in the release too
# but the NDK supports it only experimentally, so it is not built.
#
# Needs: Android NDK (r25 or newer) + CMake 3.22.1 or newer. Android Studio
# offers to install both on first sync; on the command line they come from
# the SDK manager (ndk + cmake packages).
cmake_minimum_required(VERSION 3.22.1)
project("shruti_jni")

add_library(shruti_jni SHARED shruti_jni.cpp)

add_library(cactus STATIC IMPORTED)
set_target_properties(cactus PROPERTIES
    IMPORTED_LOCATION ${CMAKE_SOURCE_DIR}/prebuilt/${ANDROID_ABI}/libcactus.a)

target_link_libraries(shruti_jni cactus log)
