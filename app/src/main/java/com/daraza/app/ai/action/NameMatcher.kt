package com.daraza.app.ai.action

/** Finds borrowers from a spoken or typed name. It never decides between several people: it only reports who matches and how well. */
object NameMatcher {
    enum class Quality { EXACT, PARTIAL, FUZZY, NONE }
    class Match(val quality: Quality, val ids: List<String>, val crossScript: Boolean = false)

    fun normalize(s: String): String =
        s.lowercase().replace(Regex("[^\\p{L}\\p{M}\\p{N}\\s]"), " ").replace(Regex("\\s+"), " ").trim()

    fun mentionsBorrower(text: String, borrowerName: String): Boolean {
        val normText = normalize(text)
        val normTokens = normalize(borrowerName).split(' ').filter { it.length >= 2 }
        if (normTokens.any { tok -> Regex("""(?<![\p{L}\p{M}])${Regex.escape(tok)}(?![\p{L}\p{M}])""").containsMatchIn(normText) }) return true
        if (!hasDevanagari(text) && !hasDevanagari(borrowerName)) return false
        val latinText = phoneticFold(toLatinSearchForm(text))
        val latinTextWords = latinText.split(' ').filter { it.length >= 2 }
        val latinTokens = toLatinSearchForm(borrowerName).split(' ').map(::phoneticFold).filter { it.length >= 2 }
        return latinTokens.any { tok -> latinTextWords.any { w -> w == tok || close(w, tok) } }
    }

    fun phoneticKey(s: String): String = phoneticFold(toLatinSearchForm(s))

    /**
     * When the speech recognizer returns N-best hypotheses (e.g. ["Lakshmi ...", "Laxmi ..."]), picks an alternative
     * only if [primary] lacks any exact active borrower word while the alternative contains one that is phonetically
     * equivalent to a word actually present in [primary].
     */
    fun pickSpeechAlternative(primary: String, alternatives: List<String>, activeNames: List<String>): String {
        if (alternatives.isEmpty() || primary.isBlank() || activeNames.isEmpty()) return primary
        val activeTokens = activeNames
            .asSequence()
            .flatMap { normalize(it).split(' ').asSequence() }
            .filter { it.length >= 3 }
            .toSet()
        if (activeTokens.isEmpty()) return primary
        val primaryWords = normalize(primary).split(' ').filter { it.isNotEmpty() }.toSet()
        if (activeTokens.any { it in primaryWords }) return primary
        val primaryPhoneticWords = primaryWords
            .asSequence()
            .filter { it.length >= 3 }
            .map(::phoneticKey)
            .toSet()
        return alternatives.firstOrNull { alt ->
            if (alt.isBlank()) return@firstOrNull false
            val matchedTokens = normalize(alt).split(' ').filter { it.length >= 3 && it in activeTokens }
            matchedTokens.isNotEmpty() && matchedTokens.all { tok -> phoneticKey(tok) in primaryPhoneticWords }
        } ?: primary
    }

    fun find(query: String, candidates: List<Pair<String, String>>): Match {
        val q = normalize(query)
        if (q.isEmpty()) return Match(Quality.NONE, emptyList())
        val normalized = candidates.map { (id, name) ->
            val n = normalize(name)
            Triple(id, n, n.split(' '))
        }
        matchNormalized(q, normalized)?.let { return it }

        // Fall back to Devanagari <-> Latin transliteration and phonetic folding (e.g. "Lakshmi" <-> "Laxmi").
        val hasDevanagariInput = hasDevanagari(q) || candidates.any { hasDevanagari(it.second) }
        val qLatin = toLatinSearchForm(q)
        if (qLatin.isEmpty()) return Match(Quality.NONE, emptyList())
        val latinCandidates = candidates.map { (id, name) ->
            val l = toLatinSearchForm(name)
            Triple(id, l, l.split(' '))
        }
        if (hasDevanagariInput) {
            matchNormalized(qLatin, latinCandidates)?.let { return Match(it.quality, it.ids, crossScript = true) }
        }

        val qPhonetic = phoneticFold(qLatin)
        val phoneticCandidates = latinCandidates.map { (id, l, tokens) ->
            Triple(id, phoneticFold(l), tokens.map(::phoneticFold))
        }
        return matchNormalized(qPhonetic, phoneticCandidates)
            ?.let { m ->
                val quality = if (hasDevanagariInput) m.quality else Quality.FUZZY
                Match(quality, m.ids, crossScript = hasDevanagariInput)
            }
            ?: Match(Quality.NONE, emptyList())
    }

    private fun matchNormalized(q: String, candidates: List<Triple<String, String, List<String>>>): Match? {
        candidates.filter { it.second == q }.takeIf { it.isNotEmpty() }?.let {
            return Match(Quality.EXACT, it.map { c -> c.first })
        }

        val qTokens = q.split(' ').filter { it.isNotEmpty() }
        val partial = candidates.filter { (_, _, tokens) ->
            qTokens.all { qt -> tokens.any { it.startsWith(qt) } } || tokens.all { t -> t in qTokens }
        }
        if (partial.isNotEmpty()) return Match(Quality.PARTIAL, partial.map { it.first })

        val fuzzy = candidates.filter { (_, full, tokens) ->
            close(q, full) || (qTokens.size == 1 && tokens.any { close(q, it) })
        }.let { hits ->
            if (hits.size > 1 && q.isNotEmpty()) {
                hits.filter { (_, full, tokens) ->
                    full.firstOrNull() == q[0] || (qTokens.size == 1 && tokens.any { it.firstOrNull() == q[0] })
                }.ifEmpty { hits }
            } else {
                hits
            }
        }
        return if (fuzzy.isEmpty()) null else Match(Quality.FUZZY, fuzzy.map { it.first })
    }

    private fun hasDevanagari(s: String): Boolean = s.any { it in '\u0900'..'\u097F' }

    internal fun toLatinSearchForm(s: String): String {
        val norm = normalize(s)
        if (norm.isEmpty()) return ""
        val out = StringBuilder(norm.length)
        for (word in norm.split(' ')) {
            if (word.isEmpty()) continue
            if (out.isNotEmpty()) out.append(' ')
            if (hasDevanagari(word)) transliterateDevanagariWord(word, out) else out.append(word)
        }
        return out.toString()
    }

    private fun transliterateDevanagariWord(word: String, out: StringBuilder) {
        var i = 0
        while (i < word.length) {
            val c = word[i]
            // Special conjunct ज्ञ -> gy (e.g., ज्ञान -> gyan)
            if (c == '\u091C' && i + 2 < word.length && word[i + 1] == '\u094D' && word[i + 2] == '\u091E') {
                out.append("gy")
                i += 3
                i = appendVowelAfterConsonant(word, i, out)
                continue
            }
            val nukta = i + 1 < word.length && word[i + 1] == '\u093C'
            val consonant = if (nukta) DEV_NUKTA_CONSONANTS[c] ?: DEV_CONSONANTS[c] else DEV_CONSONANTS[c]
            if (consonant != null) {
                out.append(consonant)
                i += if (nukta) 2 else 1
                i = appendVowelAfterConsonant(word, i, out)
                continue
            }
            val vowel = DEV_VOWELS[c]
            if (vowel != null) {
                out.append(vowel)
                i++
                continue
            }
            if (c in '\u0966'..'\u096F') {
                out.append(('0'.code + (c.code - '\u0966'.code)).toChar())
            } else if (c == '\u0902' || c == '\u0901') {
                out.append(nasalForNext(word, i + 1))
            } else if (c == '\u0903') {
                out.append('h')
            } else if (c !in '\u0900'..'\u097F') {
                out.append(c)
            }
            i++
        }
    }

    private fun appendVowelAfterConsonant(word: String, startIndex: Int, out: StringBuilder): Int {
        var i = startIndex
        if (i < word.length && word[i] == '\u094D') { // halant deletes inherent schwa
            return i + 1
        }
        val matra = if (i < word.length) DEV_MATRAS[word[i]] else null
        if (matra != null) {
            out.append(matra)
            i++
        } else if (i < word.length) {
            // Retain inherent 'a' before a following non-final letter, nasal, or visarga (dropped at end of word).
            out.append('a')
        }
        if (i < word.length && (word[i] == '\u0902' || word[i] == '\u0901')) {
            out.append(nasalForNext(word, i + 1))
            i++
        }
        return i
    }

    private fun nasalForNext(word: String, nextIndex: Int): Char =
        if (nextIndex < word.length && word[nextIndex] in LABIAL_CONSONANTS) 'm' else 'n'

    private fun phoneticFold(s: String): String = s
        .replace("ksh", "x")
        .replace("ks", "x")
        .replace("chh", "ch")
        .replace("sh", "s")
        .replace("ph", "f")
        .replace("bh", "b")
        .replace("dh", "d")
        .replace("gh", "g")
        .replace("kh", "k")
        .replace("th", "t")
        .replace("jh", "j")
        .replace("ck", "k")
        .replace("bh", "b")
        .replace("dh", "d")
        .replace("gh", "g")
        .replace("kh", "k")
        .replace("th", "t")
        .replace("jh", "j")
        .replace("ck", "k")
        .replace("aa", "a")
        .replace("ee", "i")
        .replace("oo", "u")
        .replace("au", "o")
        .replace("ou", "o")
        .replace("ay", "ai")
        .replace("iy", "i")
        .replace("au", "o")
        .replace("ay", "ai")
        .replace("iy", "i")
        .replace('w', 'v')
        .replace('z', 'j')
        .replace('q', 'k')
        .replace(SOFT_C, "s")
        .replace(HARD_C, "k")
        .replace(COLLAPSE_REPEAT, "$1")

    private val SOFT_C = Regex("c(?=[eiy])")
    private val HARD_C = Regex("c(?![heiy])")
    private val COLLAPSE_REPEAT = Regex("([a-z])\\1+")
    private val LABIAL_CONSONANTS = setOf('प', 'फ', 'ब', 'भ', 'म')

    private val DEV_VOWELS = mapOf(
        'अ' to "a", 'आ' to "aa", 'इ' to "i", 'ई' to "ee", 'उ' to "u", 'ऊ' to "oo",
        'ऋ' to "ri", 'ए' to "e", 'ऐ' to "ai", 'ओ' to "o", 'औ' to "au", 'ऑ' to "o", 'ऍ' to "e",
    )

    private val DEV_MATRAS = mapOf(
        '\u093E' to "a", '\u093F' to "i", '\u0940' to "ee", '\u0941' to "u", '\u0942' to "oo",
        '\u0943' to "ri", '\u0947' to "e", '\u0948' to "ai", '\u094B' to "o", '\u094C' to "au",
        '\u0949' to "o", '\u0945' to "e",
    )

    private val DEV_CONSONANTS = mapOf(
        'क' to "k", 'ख' to "kh", 'ग' to "g", 'घ' to "gh", 'ङ' to "ng",
        'च' to "ch", 'छ' to "chh", 'ज' to "j", 'झ' to "jh", 'ञ' to "ny",
        'ट' to "t", 'ठ' to "th", 'ड' to "d", 'ढ' to "dh", 'ण' to "n",
        'त' to "t", 'थ' to "th", 'द' to "d", 'ध' to "dh", 'न' to "n", 'ऩ' to "n",
        'प' to "p", 'फ' to "ph", 'ब' to "b", 'भ' to "bh", 'म' to "m",
        'य' to "y", 'र' to "r", 'ऱ' to "r", 'ल' to "l", 'ळ' to "l", 'ऴ' to "l", 'व' to "v",
        'श' to "sh", 'ष' to "sh", 'स' to "s", 'ह' to "h",
        '\u0958' to "q", '\u0959' to "kh", '\u095A' to "gh", '\u095B' to "z",
        '\u095C' to "d", '\u095D' to "dh", '\u095E' to "f", '\u095F' to "y",
    )

    private val DEV_NUKTA_CONSONANTS = mapOf(
        'क' to "q", 'ख' to "kh", 'ग' to "gh", 'ज' to "z", 'ड' to "d", 'ढ' to "dh", 'फ' to "f", 'य' to "y",
    )

    private fun sameInitialSound(a: Char, b: Char): Boolean =
        (a in "vbw" && b in "vbw") ||
            (a in "ckq" && b in "ckq") ||
            (a in "sc" && b in "sc") ||
            (a in "jz" && b in "jz")

    private fun close(a: String, b: String): Boolean {
        if (minOf(a.length, b.length) < 4) return false
        // Distinct short names with different opening sounds (e.g. "Riya" vs "Priya") must not collide fuzzily.
        if (maxOf(a.length, b.length) <= 6 && a[0] != b[0] && !sameInitialSound(a[0], b[0])) return false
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
