// SPDX-License-Identifier: AGPL-3.0-only
// TLS plumbing for adbd wireless pairing.
//
// adbd's pairing port is a TLS server: sending the SPAKE2 packets over a plain socket gets a
// TLS alert back (record type 0x15, which surfaces as "unsupported protocol version 21").
// The client must present a certificate signed by the very key it registers, and afterwards
// mix TLS keying material into the SPAKE2 password. Mirrors Shizuku's AdbKey:
//   - self-signed cert, subject CN=00
//   - TLSv1.3, RSA client auth, trust-all (the code is the actual authentication factor)
//   - password = pairingCode + exportKeyingMaterial("adb-label\0", 64)
package com.oas.android.adb

import org.lsposed.hiddenapibypass.HiddenApiBypass
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.cert.X509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayInputStream
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPrivateKey
import java.util.Date
import java.util.Locale
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager
import java.net.Socket

internal object AdbTls {

    private const val EXPORT_LABEL = "adb-label\u0000"
    private const val EXPORT_SIZE = 64

    /** TLSv1.3 context carrying [keyPair] as the client certificate, trusting any server. */
    fun context(keyPair: KeyPair): SSLContext = build(keyPair, withClientCert = true)

    /**
     * Context for the connect port.
     *
     * The pairing port authenticates by client certificate, but the connect port does not: adbd
     * closes the handshake when a certificate is volunteered. Authentication there happens later,
     * over the ADB protocol with the same RSA key.
     */
    fun connectContext(keyPair: KeyPair): SSLContext = build(keyPair, withClientCert = false)

    private fun build(keyPair: KeyPair, withClientCert: Boolean): SSLContext {
        val certificate = selfSigned(keyPair)
        val manager = object : X509ExtendedKeyManager() {
            private val alias = "adb"

            override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out java.security.Principal>?, socket: Socket?): String =
                alias

            override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
                if (alias == this.alias) arrayOf(certificate) else null

            override fun getPrivateKey(alias: String?): PrivateKey? =
                if (alias == this.alias) keyPair.private else null

            override fun getClientAliases(keyType: String?, issuers: Array<out java.security.Principal>?): Array<String>? = null
            override fun getServerAliases(keyType: String?, issuers: Array<out java.security.Principal>?): Array<String>? = null
            override fun chooseServerAlias(keyType: String?, issuers: Array<out java.security.Principal>?, socket: Socket?): String? = null
        }
        val trustAll = object : X509ExtendedTrustManager() {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) { }
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) { }
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) { }
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) { }
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) { }
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) { }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        return SSLContext.getInstance("TLSv1.3").apply {
            val keyManagers = if (withClientCert) arrayOf(manager) else emptyArray()
            init(keyManagers, arrayOf<TrustManager>(trustAll), SecureRandom())
        }
    }

    private fun selfSigned(keyPair: KeyPair): X509Certificate {
        val signer = JcaContentSignerBuilder("SHA256withRSA").build(keyPair.private as RSAPrivateKey)
        val builder = X509v3CertificateBuilder(
            X500Name("CN=00"),
            BigInteger.ONE,
            Date(0),
            Date(2461449600L * 1000), // 2048-01-01, matches adbd's own test cert
            Locale.ROOT,
            X500Name("CN=00"),
            SubjectPublicKeyInfo.getInstance(keyPair.public.encoded)
        )
        return CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(builder.build(signer).encoded)) as X509Certificate
    }

    /**
     * Conscrypt's keying-material export, reached reflectively because the class lives in a
     * non-SDK package (`com.android.org.conscrypt`) that android.jar does not expose.
     *
     * That package is on the hidden-API blocklist, so the exemption has to be lifted first —
     * otherwise reflection throws and the SPAKE2 password is missing the 64 bytes adbd expects.
     */
    fun exportKeyMaterial(socket: SSLSocket): ByteArray? {
        return try {
            HiddenApiBypass.addHiddenApiExemptions("Lcom/android/org/conscrypt/Conscrypt;")
            val conscrypt = Class.forName("com.android.org.conscrypt.Conscrypt")
            val method = conscrypt.getMethod(
                "exportKeyingMaterial", SSLSocket::class.java, String::class.java,
                ByteArray::class.java, Int::class.javaPrimitiveType
            )
            method.invoke(null, socket, EXPORT_LABEL, null, EXPORT_SIZE) as? ByteArray
        } catch (error: Throwable) {
            android.util.Log.w("OAS-Pairing", "exportKeyMaterial failed", error)
            null
        }
    }
}
