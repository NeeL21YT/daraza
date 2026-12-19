package com.daraza.app.ai.action

/** Finds borrowers from a spoken or typed name. It never decides between several people: it only reports who matches and how well. */
object NameMatcher {
    enum class Quality { EXACT, PARTIAL, FUZZY, NONE }
    class Match(val quality: Quality, val ids: List<String>)

    fun normalize(s: String): String =
        s.lowercase().replace(Regex("[^\\p{L}\\p{N}\\s]"), " ").replace(Regex("\\s+"), " ").trim()

    fun find(query: String, candidates: List<Pair<String, String>>): Match {
        val q = normalize(query)
        if (q.isEmpty()) return Match(Quality.NONE, emptyList())
        val normalized = candidates.map { (id, name) -> Triple(id, normalize(name), normalize(name).split(' ')) }

        normalized.filter { it.second == q }.takeIf { it.isNotEmpty() }?.let { return Match(Quality.EXACT, it.map { c -> c.first }) }

        val qTokens = q.split(' ')
        val partial = normalized.filter { (_, _, tokens) ->
            qTokens.all { qt -> tokens.any { it.startsWith(qt) } } || tokens.all { t -> t in qTokens }
        }
        if (partial.isNotEmpty()) return Match(Quality.PARTIAL, partial.map { it.first })

        val fuzzy = normalized.filter { (_, full, tokens) ->
            close(q, full) || (qTokens.size == 1 && tokens.any { close(q, it) })
        }
        return if (fuzzy.isEmpty()) Match(Quality.NONE, emptyList()) else Match(Quality.FUZZY, fuzzy.map { it.first })
    }

    private fun close(a: String, b: String): Boolean {
        if (minOf(a.length, b.length) < 4) return false
        val allowed = if (maxOf(a.length, b.length) >= 8) 2 else 1
        return distance(a, b) <= allowed
    }

    /** Levenshtein distance. */
    fun distance(a: String, b: String): Int {
        if (a == b) return 0
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }
}
