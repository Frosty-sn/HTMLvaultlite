package com.htmlvaultlite

import java.io.FilterInputStream
import java.io.InputStream

/**
 * Parses a "Range: bytes=a-b" header against a file of [size] bytes.
 * Returns null if there's no usable single range (serve the whole file), the byte range to
 * serve, or LongRange.EMPTY if it can't be satisfied (answer 416).
 * shortcut: multi-range requests ("bytes=0-1,5-6") are treated as no range; browsers don't send them for media.
 */
fun parseRange(header: String?, size: Long): LongRange? {
    val m = Regex("""bytes=(\d*)-(\d*)""").matchEntire(header?.trim() ?: "") ?: return null
    val a = m.groupValues[1].toLongOrNull()
    val b = m.groupValues[2].toLongOrNull()
    val r = when {
        a != null -> a..minOf(b ?: Long.MAX_VALUE, size - 1)
        b != null -> maxOf(0L, size - b) until size        // "bytes=-n": the last n bytes
        else -> LongRange.EMPTY
    }
    return if (r.isEmpty()) LongRange.EMPTY else r
}

/** Passes through at most [left] bytes, so a 206 answer never runs past its range. */
class LimitedStream(s: InputStream, private var left: Long) : FilterInputStream(s) {
    override fun read(): Int = if (left <= 0) -1 else super.read().also { if (it >= 0) left-- }
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (left <= 0) return -1
        val n = super.read(b, off, minOf(len.toLong(), left).toInt())
        if (n > 0) left -= n
        return n
    }
}
