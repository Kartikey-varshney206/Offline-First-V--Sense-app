package com.vsense.app

import java.util.Locale

/** Pronunciation spellings only; never fuzzy-match arbitrary speech or execute an action. */
object WakeAliases {
    private val vSense = Regex("\\b(?:v[- ]?sense|vee sense)\\b", RegexOption.IGNORE_CASE)
    private val rubix = Regex("\\b(?:rubix|rubiks|rubik's|robix)\\b", RegexOption.IGNORE_CASE)
    fun normalize(text: String) = text.trim().lowercase(Locale.ROOT).replace('-', ' ').replace(Regex("\\s+"), " ")
    fun expand(phrases: List<String>): List<String> = phrases.flatMap { raw ->
        val p = raw.trim()
        when {
            vSense.containsMatchIn(p) -> listOf(p) + listOf("v sense", "vee sense", "vsense").map { vSense.replace(p, it) }.filter { it.length <= 64 }
            rubix.containsMatchIn(p) -> listOf(p) + listOf("rubix", "rubiks", "rubik's", "robix").map { rubix.replace(p, it) }.filter { it.length <= 64 }
            else -> listOf(p)
        }
    }.filter { it.isNotBlank() }.distinctBy(::normalize)
}
