package com.ulysses.controletcl

import android.content.Context
import android.util.Base64
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayInputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Certificado do celular. A TV lembra dele depois do pareamento,
 * por isso é gerado uma vez só e guardado.
 */
class CertStore(context: Context) {
    private val prefs = context.getSharedPreferences("cert", Context.MODE_PRIVATE)
    val privateKey: PrivateKey
    val certificate: X509Certificate
    private val sslContext: SSLContext

    init {
        if (prefs.getString("key", null) == null || prefs.getString("cert", null) == null) generate()
        val keyBytes = Base64.decode(prefs.getString("key", null)!!, Base64.NO_WRAP)
        val certBytes = Base64.decode(prefs.getString("cert", null)!!, Base64.NO_WRAP)
        privateKey = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyBytes))
        certificate = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(certBytes)) as X509Certificate

        val ks = KeyStore.getInstance(KeyStore.getDefaultType())
        ks.load(null, null)
        ks.setKeyEntry("client", privateKey, PASS, arrayOf<Certificate>(certificate))
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(ks, PASS)
        sslContext = SSLContext.getInstance("TLS")
        sslContext.init(kmf.keyManagers, arrayOf<TrustManager>(TrustAll), SecureRandom())
    }

    private fun generate() {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val kp = kpg.generateKeyPair()
        val name = X500Name("CN=atvremote, O=Controle TCL")
        val now = System.currentTimeMillis()
        val day = 86_400_000L
        val builder = JcaX509v3CertificateBuilder(
            name, BigInteger.valueOf(now), Date(now - day), Date(now + 3650L * day), name, kp.public
        )
        val signer = JcaContentSignerBuilder("SHA256withRSA").build(kp.private)
        val der = builder.build(signer).encoded
        prefs.edit()
            .putString("key", Base64.encodeToString(kp.private.encoded, Base64.NO_WRAP))
            .putString("cert", Base64.encodeToString(der, Base64.NO_WRAP))
            .commit()
    }

    fun connectTls(host: String, port: Int): SSLSocket {
        val raw = Socket()
        raw.connect(InetSocketAddress(host, port), 5000)
        raw.tcpNoDelay = true
        val s = sslContext.socketFactory.createSocket(raw, host, port, true) as SSLSocket
        s.soTimeout = 10_000
        s.startHandshake()
        return s
    }

    private object TrustAll : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
    }

    companion object {
        private val PASS = "controle".toCharArray()
    }
}
