// SPDX-License-Identifier: AGPL-3.0-only
// ADB wireless pairing client. Wire format mirrors AOSP's pairing_connection.cpp on top of TLS,
// as Shizuku's AdbPairingClient does:
//   1. TLSv1.3 handshake with a self-signed client certificate (adbd pairs by key, not by CA)
//   2. SPAKE2 password = 6-digit code + 64 bytes of TLS exporter material ("adb-label\0")
//   3. two SPAKE2 messages, then mutually AES-GCM-encrypted PeerInfo
// PeerInfo is a fixed 8192-byte record (1 type byte + 8191 data), not protobuf.
package com.oas.android.adb

import android.util.Log
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket

class PairingConnection(
    private val host: String,
    private val port: Int,
    private val pairingCode: String,
    private val key: AdbKey
) {

    /**
     * Runs the full pairing exchange.
     *
     * @return null once the device accepted the key, otherwise a user-facing reason.
     */
    fun pair(timeoutMs: Int = 25000): String? {
        var raw: Socket? = null
        var tls: SSLSocket? = null
        var context: PairingContext? = null
        try {
            raw = Socket()
            raw.connect(InetSocketAddress(host, port), 8000)
            raw.tcpNoDelay = true
            raw.soTimeout = timeoutMs

            // adbd's pairing port speaks TLS; a plain socket gets an alert back (type 0x15),
            // which surfaces as "unsupported protocol version 21" when read as a packet header.
            tls = key.sslContext.socketFactory
                .createSocket(raw, host, port, true) as SSLSocket
            tls.soTimeout = timeoutMs
            tls.startHandshake()
            Log.i(TAG, "tls handshake ok")

            val keyMaterial = AdbTls.exportKeyMaterial(tls)
                ?: return "无法导出 TLS 密钥材料，配对无法继续"
            val password = pairingCode.toByteArray(Charsets.UTF_8) + keyMaterial
            Log.i(TAG, "password ${password.size} bytes (code ${pairingCode.length} + tls ${keyMaterial.size})")

            val input = DataInputStream(tls.inputStream)
            val output = DataOutputStream(tls.outputStream)

            context = PairingContext(true, password)
            writePacket(output, TYPE_SPAKE2, context.msg())

            val serverMessage = readPacket(input, TYPE_SPAKE2) ?: return "配对服务未返回密钥交换消息"
            if (!context.initCipher(serverMessage)) return "配对码不正确，密钥协商失败"

            val sealed = context.encrypt(peerInfo()) ?: return "加密本机信息失败"
            writePacket(output, TYPE_PEER_INFO, sealed)

            val incoming = readPacket(input, TYPE_PEER_INFO) ?: return "配对服务未返回设备确认"
            val plain = context.decrypt(incoming) ?: return "配对码不正确或设备拒绝配对"
            if (plain.size != PEER_INFO_SIZE) return "设备确认长度异常：${plain.size}"
            Log.i(TAG, "pairing accepted")
            return null
        } catch (error: Throwable) {
            Log.w(TAG, "pairing failed", error)
            return "${error.javaClass.simpleName}: ${error.message}"
        } finally {
            context?.destroy()
            runCatching { tls?.close() }
            runCatching { raw?.close() }
        }
    }

    /**
     * PeerInfo: one type byte followed by the ADB public key blob, zero-padded to 8192 bytes.
     * adbd rejects anything whose decrypted length differs from that constant.
     */
    private fun peerInfo(): ByteArray {
        val record = ByteArray(PEER_INFO_SIZE)
        record[0] = PEER_TYPE_ADB
        // Must include the trailing NUL, exactly like Shizuku's " $name\u0000". Dropping it
        // makes adbd accept the pairing yet store nothing usable, so the key never shows up in
        // adbd's fingerprint list and every wireless connect dies with CERTIFICATE_VERIFY_FAILED.
        key.publicKeyBlob().copyInto(record, 1)
        return record
    }

    private fun writePacket(output: DataOutputStream, type: Int, payload: ByteArray) {
        output.writeByte(VERSION)
        output.writeByte(type)
        output.writeInt(payload.size)
        output.write(payload)
        output.flush()
    }

    private fun readPacket(input: DataInputStream, expectedType: Int): ByteArray? {
        val version = input.readUnsignedByte()
        if (version != VERSION) throw IllegalStateException("不支持的配对协议版本：$version")
        val type = input.readUnsignedByte()
        val size = input.readInt()
        if (size <= 0 || size > MAX_PAYLOAD) throw IllegalStateException("配对数据长度异常：$size")
        val payload = ByteArray(size)
        input.readFully(payload)
        if (type != expectedType) throw IllegalStateException("配对消息类型异常：$type")
        return payload
    }

    private companion object {
        const val TAG = "OAS-Pairing"
        const val VERSION = 1
        const val TYPE_SPAKE2 = 0
        const val TYPE_PEER_INFO = 1
        const val PEER_TYPE_ADB: Byte = 0
        const val PEER_INFO_SIZE = 8192
        const val MAX_PAYLOAD = PEER_INFO_SIZE * 2
    }
}
