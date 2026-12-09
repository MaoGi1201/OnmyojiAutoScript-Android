// SPDX-License-Identifier: AGPL-3.0-only
// ADB authentication key handling. The public-key wire format follows AOSP
// system/core/libcrypto_utils + adb_auth: an RSAPublicKey struct serialised as
// big-endian uint32 words, then base64'd with a trailing identity.
package com.oas.android.adb

import android.content.Context
import android.util.Base64
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

/**
 * Persistent RSA identity for the embedded ADB connection.
 *
 * adbd only trusts a key that the user approved once, so this must stay stable across
 * launches — otherwise every start would raise a fresh "Allow USB debugging?" dialog.
 */
class AdbKey(context: Context) {

    private val prefs = context.getSharedPreferences("embedded_adb", Context.MODE_PRIVATE)

    val keyPair: KeyPair = loadOrCreate()

    /** TLSv1.3 context presenting this key as the client certificate, for adbd pairing. */
    val sslContext by lazy { AdbTls.context(keyPair) }

    /**
     * The wireless connect port is mutual TLS: a client that offers no certificate completes
     * the handshake and is then torn down with `TLSV13_ALERT_CERTIFICATE_REQUIRED`. Use the
     * same certificate-bearing context as pairing, exactly as Shizuku does.
     */
    val connectTlsContext by lazy { AdbTls.context(keyPair) }

    private fun loadOrCreate(): KeyPair {
        val privateText = prefs.getString("key_private", null)
        val publicText = prefs.getString("key_public", null)
        if (privateText != null && publicText != null) {
            try {
                val factory = KeyFactory.getInstance("RSA")
                val pub = factory.generatePublic(X509EncodedKeySpec(Base64.decode(publicText, Base64.NO_WRAP)))
                val priv = factory.generatePrivate(PKCS8EncodedKeySpec(Base64.decode(privateText, Base64.NO_WRAP)))
                return KeyPair(pub, priv)
            } catch (_: Throwable) {
                // Corrupted entry: fall through and mint a new identity.
            }
        }
        val generator = KeyPairGenerator.getInstance("RSA")
        generator.initialize(2048, SecureRandom())
        val pair = generator.generateKeyPair()
        prefs.edit()
            .putString("key_private", Base64.encodeToString(pair.private.encoded, Base64.NO_WRAP))
            .putString("key_public", Base64.encodeToString(pair.public.encoded, Base64.NO_WRAP))
            .apply()
        return pair
    }

    /** SHA1-with-RSA (PKCS#1 v1.5) over the 20-byte auth token; adbd expects 256 bytes. */
    fun sign(token: ByteArray): ByteArray {
        val signature = Signature.getInstance("SHA1withRSA")
        signature.initSign(keyPair.private as RSAPrivateKey)
        signature.update(token)
        return signature.sign()
    }

    /**
     * Raw base64 of the AndroidPubkey struct, without the trailing identity.
     *
     * Pairing carries this form inside PeerInfo; AUTH wants the full "[base64] user@host\0" blob.
     */
    fun publicKeyBase64(): String {
        val publicKey = keyPair.public as RSAPublicKey
        val modulus = publicKey.modulus
        val exponent = publicKey.publicExponent.toInt()
        val limbs = 64 // 2048 / 32
        val shift = BigInteger.ONE.shiftLeft(32)

        val n0 = modulus.mod(shift)
        val n0inv = shift.subtract(n0.modInverse(shift)).toLong() and 0xFFFFFFFFL
        val rr = BigInteger.ONE.shiftLeft(2048).pow(2).mod(modulus)

        val out = ArrayList<Byte>(4 + 4 + limbs * 8 + 4)
        // AndroidPubkey is serialised little-endian. Writing these big-endian still produces a
        // fingerprint the system dialog can show, but adbd then fails to re-parse the key it
        // saved ("Invalid base64 key") and asks for authorisation on every single connect.
        fun putWord(value: Long) {
            out.add((value and 0xFF).toByte())
            out.add(((value ushr 8) and 0xFF).toByte())
            out.add(((value ushr 16) and 0xFF).toByte())
            out.add(((value ushr 24) and 0xFF).toByte())
        }

        putWord(limbs.toLong())
        putWord(n0inv)
        for (index in 0 until limbs) putWord(limb(modulus, index))
        for (index in 0 until limbs) putWord(limb(rr, index))
        putWord(exponent.toLong() and 0xFFFFFFFFL)

        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    /** `base64(RSAPublicKey) user@host\0`, the form the AUTH handshake expects. */
    fun publicKeyBlob(): ByteArray = "${publicKeyBase64()} $IDENTITY\u0000".toByteArray(Charsets.UTF_8)

    /**
     * `base64(RSAPublicKey) user@host` — no trailing NUL.
     *
     * This is the form adb_keys stores per line and what pairing must carry inside PeerInfo.
     * Sending the AUTH-style blob (with `\0`) makes adbd write a line that fails to parse on the
     * next load, logging `Invalid base64 key` and prompting for authorisation again.
     */
    fun publicKeyLine(): String = "${publicKeyBase64()} $IDENTITY"

    /** Friendly name advertised during pairing. */
    val identity: String get() = IDENTITY

    private companion object {
        const val IDENTITY = "oasa@android"
    }

    /** Extracts 32-bit limb [index] (least significant first) from a BigInteger. */
    private fun limb(value: BigInteger, index: Int): Long {
        val word = value.shiftRight(index * 32).and(BigInteger("FFFFFFFF", 16))
        return word.toLong() and 0xFFFFFFFFL
    }
}
