package com.ulysses.controletcl

import java.io.IOException
import java.math.BigInteger
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import javax.net.ssl.SSLSocket

class WrongCodeException : Exception("Código errado")

/**
 * Pareamento com a Google TV (porta 6467).
 * start() faz a TV mostrar o código; finish(código) conclui.
 */
class PairingSession(private val certs: CertStore, private val host: String) {
    private var socket: SSLSocket? = null
    private var serverKey: RSAPublicKey? = null

    fun start() {
        val s = certs.connectTls(host, 6467)
        socket = s
        serverKey = (s.session.peerCertificates[0] as X509Certificate).publicKey as RSAPublicKey

        // pedido de pareamento
        send { msg(10) { string(1, "atvremote"); string(2, "Controle TCL") } }
        expect(11)
        // opções: código hexadecimal de 6 caracteres, celular digita
        send { msg(20) { msg(1) { int(1, 3); int(2, 6) }; int(3, 1) } }
        expect(20)
        // configuração
        send { msg(30) { msg(1) { int(1, 3); int(2, 6) }; int(2, 1) } }
        expect(31)
        // agora o código aparece na TV
        s.soTimeout = 0
    }

    fun finish(code: String) {
        val c = code.trim().uppercase()
        if (c.length != 6 || !c.all { it in "0123456789ABCDEF" }) throw WrongCodeException()
        val client = certs.certificate.publicKey as RSAPublicKey
        val server = serverKey ?: throw IOException("Sem conexão com a TV")
        val md = MessageDigest.getInstance("SHA-256")
        md.update(unsigned(client.modulus))
        md.update(unsigned(client.publicExponent))
        md.update(unsigned(server.modulus))
        md.update(unsigned(server.publicExponent))
        md.update(hex(c.substring(2)))
        val hash = md.digest()
        if ((hash[0].toInt() and 0xFF) != c.substring(0, 2).toInt(16)) throw WrongCodeException()
        socket?.soTimeout = 10_000
        send { msg(40) { bytes(1, hash) } }
        expect(41)
    }

    fun close() {
        try { socket?.close() } catch (_: Exception) {}
        socket = null
    }

    private fun send(body: ProtoWriter.() -> Unit) {
        val s = socket ?: throw IOException("Sem conexão com a TV")
        val w = ProtoWriter().int(1, 2).int(2, 200)
        w.body()
        Frame.write(s.outputStream, w.toByteArray())
    }

    private fun expect(field: Int): ProtoMsg {
        val s = socket ?: throw IOException("Sem conexão com a TV")
        val m = ProtoMsg(Frame.read(s.inputStream))
        val status = m.int(2)
        if (status == 402) throw WrongCodeException()
        if (status != 200) throw IOException("A TV recusou (status $status)")
        if (!m.has(field)) throw IOException("Resposta inesperada da TV")
        return m
    }

    private fun unsigned(n: BigInteger): ByteArray {
        val a = n.toByteArray()
        return if (a.size > 1 && a[0] == 0.toByte()) a.copyOfRange(1, a.size) else a
    }

    private fun hex(s: String): ByteArray =
        ByteArray(s.length / 2) { i -> s.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
}
