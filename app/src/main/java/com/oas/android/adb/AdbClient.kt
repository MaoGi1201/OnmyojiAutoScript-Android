// SPDX-License-Identifier: AGPL-3.0-only
// Minimal ADB client: just enough of the wire protocol to authenticate with the local
// adbd and run a shell command. Deliberately not a general ADB implementation.
package com.oas.android.adb

import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.zip.CRC32

/** One 24-byte ADB packet header plus its payload. */
private class AdbMessage(
    val command: Int,
    val arg0: Int,
    val arg1: Int,
    val data: ByteArray
)

private object Cmd {
    const val CNXN = 0x4e584e43
    /** adbd asks the peer to start TLS transport (wireless debugging only). */
    const val STLS = 0x534c5453
    const val AUTH = 0x48545541
    const val OPEN = 0x4e45504f
    const val OKAY = 0x59414b4f
    const val CLSE = 0x45534c43
    const val WRTE = 0x45545257
    const val SYNC = 0x434e5953

    const val AUTH_TOKEN = 1
    const val AUTH_SIGNATURE = 2
    const val AUTH_PUBLIC_KEY = 3

    const val VERSION = 0x01000001
    const val MAX_PAYLOAD = 256 * 1024

    /** STLS acknowledgement version. adbd blocks in plaintext until it receives this. */
    const val STLS_VERSION = 0x01000000
}

/**
 * Loopback ADB client.
 *
 * The embedded flow is: authenticate once (the user approves a single system prompt),
 * then every launch just re-authenticates with the stored key before starting the
 * privileged bridge process. No Shizuku manager involved.
 */
/**
 * Notified right before the client publishes its public key, i.e. exactly when adbd has
 * rejected our signature and a system "allow debugging" dialog is about to appear.
 *
 * A plain `fun interface` so Java callers can pass a lambda (DeviceSession uses it to put
 * the event into the [连接] diagnostics; without it "waiting for the user to tap allow" is
 * indistinguishable from "port unreachable" in a bug report).
 */
fun interface AuthPromptListener {
    fun onAuthPrompt()
}

class AdbClient(
    private val host: String = "127.0.0.1",
    private val port: Int = 5555,
    private val onAuthPrompt: AuthPromptListener? = null
) {
    private var socket: Socket? = null
    private var input: DataInputStream? = null
    private var output: OutputStream? = null
    private var nextLocalId = 1
    /** Packet consumed while probing for STLS; replayed by the handshake loop. */
    private var pending: AdbMessage? = null

    val isConnected: Boolean get() = socket?.isConnected == true

    /**
     * Opens the loopback connection and completes the CNXN/AUTH handshake.
     *
     * @return null on success, or a short reason the caller can surface to the user.
     */
    fun connect(key: AdbKey, timeoutMs: Int = 6000): String? {
        // Set when adbd rejected our signature and we published the public key instead.
        // A timeout after that point means "the dialog was never accepted", which is a very
        // different problem from "nothing is listening".
        var authPrompted = false
        try {
            val sock = Socket()
            sock.connect(InetSocketAddress(host, port), timeoutMs)
            sock.soTimeout = timeoutMs
            socket = sock
            input = DataInputStream(sock.getInputStream().buffered())
            output = sock.getOutputStream()

            send(Cmd.CNXN, Cmd.VERSION, Cmd.MAX_PAYLOAD, "host::\u0000".toByteArray())

            // Wireless-debugging ports are TLS endpoints: adbd replies to a plain CNXN with
            // STLS and refuses to parse anything after it. Upgrade the socket and restart the
            // handshake over TLS. 5555 (tcpip mode) stays plaintext, hence the branch.
            pending = read()
            if (pending?.command == Cmd.STLS) {
                Log.i(TAG, "adbd requested STLS; upgrading to TLS")
                pending = null
                // adbd stays in plaintext until the client acknowledges STLS; only then does it
                // start its TLS handshake. Skipping this acknowledgement makes every attempt die
                // as a bare EOF (`SSLHandshakeException: connection closed`) because adbd is
                // still reading plaintext while we already speak TLS. shizuku-m sends it too.
                send(Cmd.STLS, Cmd.STLS_VERSION, 0, ByteArray(0))
                val tls = key.connectTlsContext.socketFactory
                    .createSocket(sock, host, port, true) as javax.net.ssl.SSLSocket
                tls.soTimeout = timeoutMs
                tls.startHandshake()
                socket = tls
                input = DataInputStream(tls.inputStream.buffered())
                output = tls.getOutputStream()
                // Do NOT send our own CNXN here. Over TLS it is adbd that opens the ADB
                // handshake; a client-sent CNXN is treated as protocol desync and the session is
                // dropped right after "Handshake succeeded" (adbd logs "ADB wifi device
                // disconnected"), so tcpip never runs and wireless activation always fails.
                // The plaintext branch above still sends CNXN first — that part is correct.
            }

            var signatureSent = false
            while (true) {
                val message = pending ?: read()
                pending = null
                if (message == null) {
                    close()
                    return "adbd 在握手阶段断开了连接"
                }
                when (message.command) {
                    Cmd.CNXN -> {
                        socket?.soTimeout = 0
                        return null
                    }
                    Cmd.AUTH -> {
                        if (message.arg0 != Cmd.AUTH_TOKEN) {
                            close()
                            return "adbd 发来不支持的身份验证请求（${message.arg0}）"
                        }
                        if (!signatureSent) {
                            // First offer: prove we already hold a trusted key.
                            send(Cmd.AUTH, Cmd.AUTH_SIGNATURE, 0, key.sign(message.data))
                            signatureSent = true
                        } else {
                            // adbd does not know this key; ask the user to authorise it.
                            // The system dialog blocks the handshake, so stop using the short
                            // connect timeout while we wait for the tap.
                            Log.i(TAG, "adbd requested a new key; publishing public key")
                            authPrompted = true
                            onAuthPrompt?.onAuthPrompt()
                            socket?.soTimeout = AUTH_PROMPT_TIMEOUT_MS
                            send(Cmd.AUTH, Cmd.AUTH_PUBLIC_KEY, 0, key.publicKeyBlob())
                        }
                    }
                    else -> {
                        close()
                        return "握手阶段收到意外数据包 0x${Integer.toHexString(message.command)}"
                    }
                }
            }
        } catch (error: Throwable) {
            close()
            if (authPrompted && error is java.net.SocketTimeoutException) {
                return "公钥已提交，但系统授权弹窗没有确认——未点「允许」，或该 ROM 根本没有弹窗"
            }
            return "${error.javaClass.simpleName}: ${error.message}"
        }
    }

    /**
     * Switches adbd to TCP mode on [port] via the `host:tcpip:<port>` service.
     *
     * This is an ADB service request rather than a shell command, so it works even though the
     * shell may be restricted. adbd restarts itself to honour it, so the current session dies
     * right after the OKAY - callers should reconnect instead of reusing this client.
     */
    fun requestTcpip(port: Int): Boolean {
        val streamIn = input ?: return false
        val localId = nextLocalId++
        // adbd's service name is the bare "tcpip:<port>". The "host:" prefix belongs to the
        // host-side adb server, and adbd answers "host:tcpip:..." with CLSE — which is why the
        // pin silently never happened and every activation depended on a PC running
        // `adb tcpip 5555`.
        send(Cmd.OPEN, localId, 0, "tcpip:$port\u0000".toByteArray())
        return try {
            socket?.soTimeout = 8000
            val reply = read() ?: return false
            reply.command == Cmd.OKAY
        } catch (error: Throwable) {
            // adbd often drops the socket mid-request; the command still took effect.
            Log.w(TAG, "tcpip reply unreadable: ${error.javaClass.simpleName}")
            true
        }
    }

    /**
     * Runs [command] through the shell service and returns combined stdout/stderr.
     *
     * Blocks until the stream closes; callers that start a daemon must hand it a command
     * that detaches (setsid) so the shell exits immediately.
     */
    fun shell(command: String, timeoutMs: Int = 20000): String {
        val streamIn = input ?: throw IllegalStateException("ADB 未连接")
        val localId = nextLocalId++
        send(Cmd.OPEN, localId, 0, "shell:$command\u0000".toByteArray())

        var remoteId = -1
        val collected = ByteArrayOutputStream()
        socket?.soTimeout = timeoutMs
        while (true) {
            val message = read() ?: throw IllegalStateException("adbd 断开连接")
            when (message.command) {
                Cmd.OKAY -> {
                    if (remoteId < 0) remoteId = message.arg0
                    if (collected.size() == 0 && remoteId > 0) {
                        // Stream is open: push the command body.
                        send(Cmd.WRTE, remoteId, localId, "$command\n".toByteArray())
                    }
                }
                Cmd.WRTE -> {
                    collected.write(message.data)
                    send(Cmd.OKAY, message.arg0, localId, ByteArray(0))
                }
                Cmd.CLSE -> {
                    send(Cmd.CLSE, message.arg0, localId, ByteArray(0))
                    return collected.toString("UTF-8")
                }
                Cmd.SYNC -> { /* ignore keep-alives */ }
                else -> { }
            }
        }
    }

    fun close() {
        runCatching { socket?.close() }
        socket = null
        input = null
        output = null
    }

    private fun read(): AdbMessage? {
        val stream: DataInputStream = input ?: return null
        val header = ByteArray(24)
        try {
            stream.readFully(header)
        } catch (_: Exception) {
            return null
        }
        val command = leInt(header, 0)
        val arg0 = leInt(header, 4)
        val arg1 = leInt(header, 8)
        val length = leInt(header, 12)
        // Header layout: command, arg0, arg1, data_length, data_crc32, magic.
        if (length < 0 || length > 16 * 1024 * 1024) return null
        val data = ByteArray(length)
        if (length > 0) {
            try {
                stream.readFully(data)
            } catch (_: Exception) {
                return null
            }
        }
        return AdbMessage(command, arg0, arg1, data)
    }

    private fun send(command: Int, arg0: Int, arg1: Int, data: ByteArray) {
        val out: OutputStream = output ?: throw IllegalStateException("ADB 未连接")
        val crc = CRC32().apply { update(data) }.value.toInt()
        val packet = ByteArray(24 + data.size)
        putLeInt(packet, 0, command)
        putLeInt(packet, 4, arg0)
        putLeInt(packet, 8, arg1)
        putLeInt(packet, 12, data.size)
        putLeInt(packet, 16, crc)
        putLeInt(packet, 20, command.inv())
        System.arraycopy(data, 0, packet, 24, data.size)
        out.write(packet)
        out.flush()
    }

    private fun leInt(buffer: ByteArray, offset: Int): Int =
        (buffer[offset].toInt() and 0xFF) or
            ((buffer[offset + 1].toInt() and 0xFF) shl 8) or
            ((buffer[offset + 2].toInt() and 0xFF) shl 16) or
            ((buffer[offset + 3].toInt() and 0xFF) shl 24)

    private fun putLeInt(buffer: ByteArray, offset: Int, value: Int) {
        buffer[offset] = (value and 0xFF).toByte()
        buffer[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        buffer[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        buffer[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private companion object {
        const val TAG = "OAS-Adb"

        /**
         * How long to wait for the user to confirm the system dialog.
         *
         * 45s is enough to read and tap, while a dialog that never appears (a known flake on
         * some ROMs) only stalls the connect for 45s instead of 90s before surfacing an error.
         */
        /**
         * How long to wait for the user to confirm the system dialog.
         *
         * Must comfortably exceed human reaction time: closing the socket before the user taps
         * 「允许」 kills the connection the approval was meant to authorise, which looks exactly
         * like "authorised but still can't connect". 60s also stays clear of the earlier reports
         * that a shorter value made connects hang.
         */
        const val AUTH_PROMPT_TIMEOUT_MS = 60_000
    }
}
