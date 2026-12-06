package com.ulysses.controletcl

import java.io.IOException
import java.text.Normalizer
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/** Conexão de controle com a Google TV (porta 6466). */
class RemoteClient(
    private val certs: () -> CertStore,
    val host: String,
    private val listener: Listener
) {
    interface Listener {
        fun onReady(client: RemoteClient)
        fun onClosed(client: RemoteClient, error: Exception?, wasReady: Boolean)
        fun onVolume(client: RemoteClient, level: Int, max: Int, muted: Boolean)
    }

    @Volatile private var socket: SSLSocket? = null
    @Volatile var ready = false
        private set
    @Volatile private var closedByUser = false
    @Volatile private var imeCounter = -1
    @Volatile private var fieldCounter = -1
    private val writeLock = Any()

    fun start() {
        thread(name = "tv-remote", isDaemon = true) { loop() }
    }

    private fun loop() {
        var error: Exception? = null
        try {
            val s = certs().connectTls(host, 6466)
            socket = s
            if (closedByUser) { s.close(); return }
            s.soTimeout = 25_000 // a TV manda "ping" a cada poucos segundos
            val inp = s.inputStream
            while (true) handle(ProtoMsg(Frame.read(inp)))
        } catch (e: Exception) {
            error = e
        }
        val was = ready
        ready = false
        try { socket?.close() } catch (_: Exception) {}
        if (!closedByUser) listener.onClosed(this, error, was)
    }

    private fun handle(m: ProtoMsg) {
        when {
            m.has(1) -> send {
                msg(1) {
                    int(1, 622)
                    msg(2) {
                        string(1, "Controle TCL"); string(2, "Ulysses"); int(3, 1)
                        string(4, "1"); string(5, "atvremote"); string(6, "1.0.0")
                    }
                }
            }
            m.has(2) -> {
                send { msg(2) { int(1, 622) } }
                if (!ready) {
                    ready = true
                    listener.onReady(this)
                }
            }
            m.has(8) -> {
                val v = m.msg(8)?.int(1) ?: 0
                send { msg(9) { int(1, v) } }
            }
            m.has(21) -> m.msg(21)?.let {
                imeCounter = it.int(1)
                fieldCounter = it.int(2)
            }
            m.has(50) -> m.msg(50)?.let {
                listener.onVolume(this, it.int(7), it.int(6), it.long(8) != 0L)
            }
        }
    }

    private fun send(body: ProtoWriter.() -> Unit) {
        val s = socket ?: throw IOException("Sem conexão")
        val w = ProtoWriter()
        w.body()
        synchronized(writeLock) { Frame.write(s.outputStream, w.toByteArray()) }
    }

    /** direction: 1 = começa a segurar, 2 = solta, 3 = toque normal */
    fun key(code: Int, direction: Int = 3) = send { msg(10) { int(1, code); int(2, direction) } }

    fun launch(link: String) = send { msg(90) { string(1, link) } }

    fun text(t: String) {
        if (imeCounter >= 0 && fieldCounter >= 0) {
            send {
                msg(21) {
                    int(1, imeCounter); int(2, fieldCounter)
                    msg(3) {
                        int(1, 1)
                        msg(2) { int(1, t.length - 1); int(2, t.length - 1); string(3, t) }
                    }
                }
            }
        } else {
            // sem teclado aberto na TV: digita letra por letra
            val plain = Normalizer.normalize(t, Normalizer.Form.NFD).replace(Regex("\\p{M}"), "").lowercase()
            for (ch in plain) {
                val code = when (ch) {
                    in 'a'..'z' -> Keys.A + (ch - 'a')
                    in '0'..'9' -> Keys.N0 + (ch - '0')
                    ' ' -> 62
                    '.' -> 56
                    ',' -> 55
                    '-' -> 69
                    '@' -> 77
                    '/' -> 76
                    else -> -1
                }
                if (code > 0) key(code)
            }
        }
    }

    fun close() {
        closedByUser = true
        ready = false
        try { socket?.close() } catch (_: Exception) {}
    }
}

object Keys {
    const val HOME = 3
    const val BACK = 4
    const val N0 = 7
    const val UP = 19
    const val DOWN = 20
    const val LEFT = 21
    const val RIGHT = 22
    const val CENTER = 23
    const val VOL_UP = 24
    const val VOL_DOWN = 25
    const val POWER = 26
    const val A = 29
    const val ENTER = 66
    const val DEL = 67
    const val MENU = 82
    const val PLAY_PAUSE = 85
    const val NEXT = 87
    const val PREV = 88
    const val REWIND = 89
    const val FORWARD = 90
    const val MUTE = 164
    const val INFO = 165
    const val CH_UP = 166
    const val CH_DOWN = 167
    const val SETTINGS = 176
    const val TV = 170
    const val TV_INPUT = 178
    const val HDMI1 = 243
    const val HDMI2 = 244
    const val HDMI3 = 245
    const val HDMI4 = 246
}
