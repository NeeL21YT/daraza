package com.daraza.app.data.local

/**
 * Minimal, deterministic JSON for a flat map of strings (ledger metadata). Keys are written in sorted
 * order so the same data always produces the same text. No external library: org.json is not available in JVM unit tests.
 */
object MetadataCodec {

    fun encode(map: Map<String, String>): String {
        if (map.isEmpty()) return "{}"
        val sb = StringBuilder("{")
        map.toSortedMap().entries.forEachIndexed { i, (k, v) ->
            if (i > 0) sb.append(',')
            appendString(sb, k); sb.append(':'); appendString(sb, v)
        }
        return sb.append('}').toString()
    }

    fun decode(json: String): Map<String, String> {
        val p = Parser(json)
        p.skipWs()
        p.expect('{')
        val result = LinkedHashMap<String, String>()
        p.skipWs()
        if (p.peek() == '}') { p.next(); p.expectEnd(); return result }
        while (true) {
            p.skipWs()
            val key = p.readString()
            p.skipWs(); p.expect(':'); p.skipWs()
            result[key] = p.readString()
            p.skipWs()
            when (p.next()) {
                ',' -> continue
                '}' -> break
                else -> throw IllegalArgumentException("expected ',' or '}' at ${p.pos - 1}")
            }
        }
        p.expectEnd()
        return result
    }

    private fun appendString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) when {
            c == '"' -> sb.append("\\\"")
            c == '\\' -> sb.append("\\\\")
            c == '\n' -> sb.append("\\n")
            c == '\r' -> sb.append("\\r")
            c == '\t' -> sb.append("\\t")
            c < ' ' -> sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
            else -> sb.append(c)
        }
        sb.append('"')
    }

    private class Parser(private val s: String) {
        var pos = 0
        fun peek(): Char = if (pos < s.length) s[pos] else throw IllegalArgumentException("unexpected end")
        fun next(): Char = peek().also { pos++ }
        fun skipWs() { while (pos < s.length && s[pos].isWhitespace()) pos++ }
        fun expect(c: Char) { if (next() != c) throw IllegalArgumentException("expected '$c' at ${pos - 1}") }
        fun expectEnd() { skipWs(); if (pos != s.length) throw IllegalArgumentException("trailing data at $pos") }
        fun readString(): String {
            expect('"')
            val sb = StringBuilder()
            while (true) {
                when (val c = next()) {
                    '"' -> return sb.toString()
                    '\\' -> when (val e = next()) {
                        '"' -> sb.append('"'); '\\' -> sb.append('\\'); '/' -> sb.append('/')
                        'n' -> sb.append('\n'); 'r' -> sb.append('\r'); 't' -> sb.append('\t')
                        'b' -> sb.append('\b'); 'f' -> sb.append('\u000C')
                        'u' -> { sb.append(s.substring(pos, pos + 4).toInt(16).toChar()); pos += 4 }
                        else -> throw IllegalArgumentException("bad escape \\$e")
                    }
                    else -> sb.append(c)
                }
            }
        }
    }
}
