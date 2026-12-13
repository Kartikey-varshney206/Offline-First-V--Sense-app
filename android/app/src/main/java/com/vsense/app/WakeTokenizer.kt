package com.vsense.app

import java.text.Normalizer
import java.util.Locale

/** Viterbi encoding from the packaged SentencePiece UNIGRAM model, verified against its encoder. */
class WakeTokenizer(private val scores: Map<String, Double>) {
    private val maxPiece = scores.keys.maxOf { it.length }
    fun encodePhrase(input: String): List<String> {
        val text = Normalizer.normalize(input, Normalizer.Form.NFKC).trim().uppercase(Locale.ROOT).replace('-', ' ').replace(Regex("\\s+"), " ")
        require(text.length in 2..64 && Regex("[A-Z0-9 ']+").matches(text)) { "Wake phrases must use 2–64 English letters/numbers and spaces." }
        val normalized = "▁" + text.replace(' ', '▁')
        val best = DoubleArray(normalized.length + 1) { Double.NEGATIVE_INFINITY }
        val previous = IntArray(normalized.length + 1) { -1 }
        best[0] = 0.0
        for (start in normalized.indices) {
            if (!best[start].isFinite()) continue
            for (end in start + 1..minOf(normalized.length, start + maxPiece)) {
                val score = scores[normalized.substring(start, end)] ?: continue
                val candidate = best[start] + score
                if (candidate > best[end]) { best[end] = candidate; previous[end] = start }
            }
        }
        require(previous[normalized.length] >= 0) { "Wake phrase contains a token unavailable in this model." }
        val pieces = mutableListOf<String>()
        var end = normalized.length
        while (end > 0) { val start = previous[end]; require(start >= 0); pieces.add(normalized.substring(start, end)); end = start }
        return pieces.asReversed()
    }
    fun keywords(csv: String): String {
        val phrases = csv.split(',').map { it.trim() }.filter { it.isNotBlank() }.distinct()
        require(phrases.size in 1..16) { "Configure between one and sixteen wake phrases." }
        val expanded = WakeAliases.expand(phrases)
        val active = expanded.map(WakeAliases::normalize).toSet()
        // KWS can match the active base inside "Hey <base>". Keeping both adds
        // competing native hypotheses and lost V-Sense in speech-bounded tests.
        // A profile that ONLY enables "Hey Jarvis" must still require that prefix.
        val nonRedundant = expanded.filterNot {
            val p = WakeAliases.normalize(it)
            p.startsWith("hey ") && p.removePrefix("hey ") in active
        }
        return nonRedundant.joinToString("\n") { encodePhrase(it).joinToString(" ") + " :2.0 #0.20 @WAKE" }
    }
    companion object {
        fun fromLines(lines: List<String>) = WakeTokenizer(lines.filter { it.isNotBlank() }.associate {
            val parts = it.split('\t', limit = 2); parts[0] to parts[1].toDouble()
        })
    }
}
