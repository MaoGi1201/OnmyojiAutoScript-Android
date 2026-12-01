# SPDX-License-Identifier: Apache-2.0
# SPAKE2 pairing bridge ported from RikkaApps/Shizuku (manager/src/main/jni/adb_pairing.cpp),
# Apache-2.0. Only the JNI shim is built here; BoringSSL provides SPAKE2, HKDF and AES-GCM.
cmake_minimum_required(VERSION 3.22.1)
project(oas_pairing CXX)

find_package(boringssl REQUIRED CONFIG)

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
