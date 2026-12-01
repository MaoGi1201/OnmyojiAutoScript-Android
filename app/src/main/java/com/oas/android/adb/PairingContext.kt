// SPDX-License-Identifier: AGPL-3.0-only
// JNI bridge to app/src/main/cpp/pairing/adb_pairing.cpp (ported from RikkaApps/Shizuku,
// Apache-2.0). The native side registers natives for exactly this class name:
// com/oas/android/adb/PairingContext.
package com.oas.android.adb

/**
 * SPAKE2 pairing context.
 *
 * Wire order: [msg] → peer's msg → [initCipher] → [encrypt]/[decrypt] from then on.
 * The password is the six-digit code the system shows in wireless debugging.
 */
class PairingContext(isClient: Boolean, password: ByteArray) {

    private var pointer: Long = 0

    init {
        pointer = nativeConstructor(isClient, password)
        if (pointer == 0L) throw IllegalStateException("无法创建配对上下文")
    }

    private external fun nativeConstructor(isClient: Boolean, password: ByteArray): Long
    private external fun nativeMsg(pointer: Long): ByteArray
    private external fun nativeInitCipher(pointer: Long, theirMessage: ByteArray): Boolean
    private external fun nativeEncrypt(pointer: Long, input: ByteArray): ByteArray?
    private external fun nativeDecrypt(pointer: Long, input: ByteArray): ByteArray?
    private external fun nativeDestroy(pointer: Long)

    /** Our SPAKE2 public message, to be sent to the peer. */
    fun msg(): ByteArray = nativeMsg(pointer)

    /** Folds in the peer's SPAKE2 message and derives the AES-GCM key. */
    fun initCipher(theirMessage: ByteArray): Boolean = nativeInitCipher(pointer, theirMessage)

    fun encrypt(input: ByteArray): ByteArray? = nativeEncrypt(pointer, input)

    fun decrypt(input: ByteArray): ByteArray? = nativeDecrypt(pointer, input)

    fun destroy() {
        val current = pointer
        if (current != 0L) {
            pointer = 0
            nativeDestroy(current)
        }
    }

    companion object {
        init { System.loadLibrary("oas_pairing") }
    }
}
