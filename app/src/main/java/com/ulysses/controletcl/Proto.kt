package com.ulysses.controletcl

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/** Escritor mínimo de Protocol Buffers (só o que o protocolo da TV usa). */
class ProtoWriter {
    private val out = ByteArrayOutputStream()

    private fun varint(value: Long) {
        var v = value
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) {
                out.write(v.toInt())
                return
            }
            out.write(((v and 0x7FL) or 0x80L).toInt())
            v = v ushr 7
        }
    }

    private fun tag(field: Int, wire: Int) = varint(((field shl 3) or wire).toLong())

    fun int(field: Int, value: Long): ProtoWriter {
        tag(field, 0); varint(value); return this
    }

    fun int(field: Int, value: Int): ProtoWriter = int(field, value.toLong())

    fun bytes(field: Int, value: ByteArray): ProtoWriter {
        tag(field, 2); varint(value.size.toLong()); out.write(value); return this
    }

    fun string(field: Int, value: String): ProtoWriter = bytes(field, value.toByteArray(Charsets.UTF_8))

    fun msg(field: Int, block: ProtoWriter.() -> Unit): ProtoWriter {
        val w = ProtoWriter()
        w.block()
        return bytes(field, w.toByteArray())
    }

    fun toByteArray(): ByteArray = out.toByteArray()
}

/** Leitor mínimo de Protocol Buffers. */
class ProtoMsg(private val data: ByteArray) {
    private val fields = HashMap<Int, MutableList<Any>>()
    private var pos = 0

    init {
        while (pos < data.size) {
            val key = readVarint()
            val field = (key ushr 3).toInt()
            val value: Any = when ((key and 7L).toInt()) {
                0 -> readVarint()
                1 -> { pos += 8; 0L }
                2 -> {
                    val len = readVarint().toInt()
                    val b = data.copyOfRange(pos, pos + len)
                    pos += len
                    b
                }
                5 -> { pos += 4; 0L }
                else -> throw IllegalStateException("Mensagem inválida da TV")
            }
            fields.getOrPut(field) { mutableListOf() }.add(value)
        }
    }

    private fun readVarint(): Long {
        var shift = 0
        var result = 0L
        while (true) {
            val b = data[pos++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return result
            shift += 7
        }
    }

    fun has(f: Int): Boolean = fields.containsKey(f)
    fun long(f: Int, def: Long = 0L): Long = (fields[f]?.firstOrNull() as? Long) ?: def
    fun int(f: Int, def: Int = 0): Int = long(f, def.toLong()).toInt()
    fun bytes(f: Int): ByteArray? = fields[f]?.firstOrNull() as? ByteArray
    fun msg(f: Int): ProtoMsg? = bytes(f)?.let { ProtoMsg(it) }
}

/** Cada mensagem vai precedida do tamanho (varint). */
object Frame {
    fun write(out: OutputStream, payload: ByteArray) {
        val buf = ByteArrayOutputStream()
        var v = payload.size
        while (v >= 0x80) {
            buf.write((v and 0x7F) or 0x80)
            v = v ushr 7
        }
        buf.write(v)
        buf.write(payload)
        out.write(buf.toByteArray())
        out.flush()
    }

    fun read(inp: InputStream): ByteArray {
        var shift = 0
        var len = 0
        while (true) {
            val b = inp.read()
            if (b < 0) throw EOFException("A TV fechou a conexão")
            len = len or ((b and 0x7F) shl shift)
            if ((b and 0x80) == 0) break
            shift += 7
        }
        val buf = ByteArray(len)
        var off = 0
        while (off < len) {
            val n = inp.read(buf, off, len - off)
            if (n < 0) throw EOFException("A TV fechou a conexão")
            off += n
        }
        return buf
    }
}
