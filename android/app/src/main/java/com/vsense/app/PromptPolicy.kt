package com.vsense.app

object PromptPolicy {
    const val SYSTEM = "Assist a blind person. Be concise and factual. No greeting, filler or repeated question. Never invent distances, safety, identity or movement. State uncertainty only when material."
    const val SCENE_WORD_LIMIT = 100
    const val SCENE = "Describe the current camera view for a blind listener in three to five short sentences, up to 90 words. Lead with what appears to be happening and the likely type of place if the image supports it. Mention any clearly visible obstacle early. Describe important objects and people from the camera holder's perspective using left, ahead, and right where useful. Include distinctive colors, patterns, textures, and the appearance of the surroundings when visible. Use phrases like 'it looks like' for uncertain setting or activity. Skip details you cannot see. Never guess an exact location, identity, distance, or whether a route is safe."
    const val OCR = "Read the useful visible text accurately. No introduction. Say if unreadable; do not guess."
    const val ACTIVITY = "Summarize only the supplied observed activity data in at most 30 words. Do not infer health, falls, destinations or unobserved activity. Mention missing coverage."
    fun concise(text: String, words: Int = 45): String {
        val split = text.trim().split(Regex("\\s+"))
        if (split.size <= words) return text.trim()
        val cut = split.take(words).joinToString(" ")
        val sentence = cut.lastIndexOfAny(charArrayOf('.', '!', '?'))
        return if (sentence >= cut.length / 2) cut.take(sentence + 1) else "$cut…"
    }
}
