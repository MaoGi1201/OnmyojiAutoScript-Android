// SPDX-License-Identifier: Apache-2.0
#ifndef OAS_PAIRING_LOGGING_H
#define OAS_PAIRING_LOGGING_H
#include <android/log.h>
#define LOG_TAG "OAS-Pairing"
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#endif
