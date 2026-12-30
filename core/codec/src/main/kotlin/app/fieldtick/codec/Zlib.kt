package app.fieldtick.codec

import java.io.ByteArrayOutputStream
import java.util.zip.Inflater

/** The one zlib/deflate inflate loop; every caller states its own output limit. Corrupt data throws [java.util.zip.DataFormatException]. */
object Zlib {
    /**
     * Inflates [input] into [out] (at most `out.size` bytes) and returns how many bytes were written. Fewer than `out.size` means the
     * stream was shorter than expected or truncated; the caller decides what that means. [nowrap] selects raw deflate (no zlib header).
     */
    fun inflateInto(input: ByteArray, out: ByteArray, nowrap: Boolean = false): Int {
        val inf = Inflater(nowrap)
        try {
            inf.setInput(input)
            var got = 0
            while (got < out.size && !inf.finished()) {
                val k = inf.inflate(out, got, out.size - got)
                if (k == 0 && (inf.needsInput() || inf.needsDictionary())) break
                got += k
            }
            return got
        } finally {
            inf.end()
        }
    }

    /**
     * Inflates the whole stream, or returns null when it expands beyond [maxOutput] bytes (zip bomb) or is cut short
     * (unless [allowPartial], which returns what was produced so far).
     */
    fun inflate(input: ByteArray, maxOutput: Int, nowrap: Boolean = false, allowPartial: Boolean = false): ByteArray? {
        val inf = Inflater(nowrap)
        try {
            inf.setInput(input)
            val out = ByteArrayOutputStream(minOf(maxOutput, maxOf(input.size * 3, 64)))
            val buf = ByteArray(4096)
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) {
                    if (allowPartial) break
                    return null
                }
                out.write(buf, 0, n)
                if (out.size() > maxOutput) return null
            }
            return out.toByteArray()
        } finally {
            inf.end()
        }
    }
}
