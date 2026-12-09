# SPDX-License-Identifier: Apache-2.0
# SPAKE2 pairing bridge ported from RikkaApps/Shizuku (manager/src/main/jni/adb_pairing.cpp),
# Apache-2.0. Only the JNI shim is built here; BoringSSL provides SPAKE2, HKDF and AES-GCM.
cmake_minimum_required(VERSION 3.22.1)
project(oas_native C CXX)

find_package(boringssl REQUIRED CONFIG)

# Privileged bridge launcher, launched by adb shell via execve from nativeLibraryDir.
# It MUST be an executable: add_library(SHARED) produces e_entry=0 and no PT_INTERP,
# which execve rejects. The .so name is only so AGP packages it alongside the other
# native libraries; no JNI entry point is involved.
add_executable(oas_launcher launcher/oas_launcher.c)
set_target_properties(oas_launcher PROPERTIES OUTPUT_NAME "oas_launcher" PREFIX "lib" SUFFIX ".so")
target_compile_options(oas_launcher PRIVATE -Wall -Wextra)
target_link_libraries(oas_launcher android log)

add_library(oas_pairing SHARED pairing/adb_pairing.cpp)
target_include_directories(oas_pairing PRIVATE pairing)

target_compile_options(oas_pairing PRIVATE -fvisibility=hidden -fvisibility-inlines-hidden)

# Only expose JNI_OnLoad; keep BoringSSL and the rest of the surface internal.
target_link_options(oas_pairing PRIVATE
    -Wl,--exclude-libs,ALL
    -Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/exports.map)

target_link_libraries(oas_pairing
    boringssl::crypto_static
    android
    log)
