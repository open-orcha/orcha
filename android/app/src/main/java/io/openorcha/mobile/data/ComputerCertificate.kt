package io.openorcha.mobile.data

import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSession
import javax.net.ssl.X509TrustManager

/** SHA-256 of the certificate of a TLS connection, as base64url text: the F of the pairing protocol. */
internal fun fingerprintOf(certificate: X509Certificate): String =
    PairingCrypto.b64u(MessageDigest.getInstance("SHA-256").digest(certificate.encoded))

internal class OtherCertificateException : CertificateException("The computer has a different certificate.")

/**
 * The one rule for a paired computer: its certificate has the known fingerprint. The certificate is
 * self-signed, so its name, issuer and dates say nothing.
 *
 * The rule is asked two times. As a trust manager it stops a new handshake. TLS does not ask a trust
 * manager when it resumes an earlier session, so OkHttp asks it again as a host name verifier: that
 * happens on every connection, also for WebSockets, after the handshake and before the first byte of
 * the request.
 *
 * With no known fingerprint (a typed code) the first certificate becomes the known one: the code then
 * proves that it is the right one.
 */
internal class ComputerCertificate(known: String?) : X509TrustManager, HostnameVerifier {
    @Volatile var fingerprint: String? = known
        private set

    @Synchronized private fun fits(certificate: X509Certificate): Boolean {
        val found = fingerprintOf(certificate)
        if (fingerprint == null) fingerprint = found
        return fingerprint == found
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        if (chain.isNullOrEmpty() || !fits(chain[0])) throw OtherCertificateException()
    }

    override fun verify(hostname: String?, session: SSLSession): Boolean =
        runCatching { fits(session.peerCertificates[0] as X509Certificate) }.getOrDefault(false)

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw CertificateException("Not a server.")
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    /**
     * A client that talks only to this computer: own TLS sessions, TLS 1.2 or later, no `http://` or
     * `ws://`, no redirects. Never share it between a pairing and normal calls.
     */
    fun client(): OkHttpClient {
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(this@ComputerCertificate), null) }
        return OkHttpClient.Builder()
            .sslSocketFactory(tls.socketFactory, this)
            .hostnameVerifier(this)
            .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
