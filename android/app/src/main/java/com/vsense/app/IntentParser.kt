package com.vsense.app

/**
 * Deterministic rule-based voice intent parser. Deliberately NOT AI-based, so safety-critical commands
 * (guardian message, SOS) work even when every AI model is unavailable.
 */
sealed class VoiceIntent
data class NotifyGuardianIntent(val message: String) : VoiceIntent()
object DictateGuardianIntent : VoiceIntent()
data class WhatsAppIntent(val contact: String, val message: String) : VoiceIntent()
data class MapGoToIntent(val place: String) : VoiceIntent()
data class MapZoomIntent(val zoomIn: Boolean) : VoiceIntent()
data class WhereIntent(val obj: String) : VoiceIntent()
object SosIntent : VoiceIntent()
object DescribeIntent : VoiceIntent()
object RecognizeFaceIntent : VoiceIntent()
object FaceSettingsIntent : VoiceIntent()
object ReplaySceneIntent : VoiceIntent()
object ReadIntent : VoiceIntent()
object FlipCameraIntent : VoiceIntent()
object SettingsIntent : VoiceIntent()
object RadioSettingsIntent : VoiceIntent()
object PairIntent : VoiceIntent()
object StopSharingIntent : VoiceIntent()
data class AskIntent(val question: String) : VoiceIntent()
data class UnknownIntent(val text: String) : VoiceIntent()

class IntentParser(private val wakeWords: List<String>) {

    constructor(csv: String) : this(csv.split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() })

    /** Returns text after the wake word, or null when [requireWake] and no wake word present. */
    fun stripWake(input: String, requireWake: Boolean = false): String? {
        val t = input.trim().lowercase()
        val aliases = WakeAliases.expand(wakeWords).flatMap { listOf(it.lowercase(), WakeAliases.normalize(it)) }.distinct()
        for (alias in aliases.sortedByDescending { it.length }) {
            if (t == alias || (t.startsWith(alias) && t.getOrNull(alias.length)?.let { !it.isLetterOrDigit() } == true))
                return t.substring(alias.length).replace(Regex("^[\\s,.:!-]+"), "")
        }
        return if (requireWake) null else t
    }

    fun hasWakeOnly(input: String): Boolean {
        if (input.length > 512) return false
        var remaining = input
        repeat(16) {
            remaining = stripWake(remaining, true) ?: return false
            if (remaining.isBlank()) return true
        }
        return false
    }

    fun parse(input: String, requireWake: Boolean = false): VoiceIntent {
        val t = stripWake(input, requireWake) ?: return UnknownIntent(input)
        if (t in listOf("flip camera", "switch camera", "change camera")) return FlipCameraIntent
        if (t in listOf("settings", "open settings")) return SettingsIntent
        if (t.trimEnd('?', '.', '!') in listOf("who is in front of me", "who is this", "who is here", "recognize a face", "recognize face")) return RecognizeFaceIntent
        if (t.trimEnd('?', '.', '!') in listOf("known faces", "open known faces", "face settings")) return FaceSettingsIntent
        if (t in listOf("radio files", "open radio files", "set up radio", "set up my relay")) return RadioSettingsIntent
        if (t in listOf("pair", "pair guardian", "pair my guardian", "link guardian")) return PairIntent
        if (t in listOf("stop sharing", "stop location sharing", "stop automatic sharing")) return StopSharingIntent
        if (t in listOf("read", "read text", "read this", "read the text")) return ReadIntent
        if (t in listOf("replay", "replay description", "replay scene description", "repeat the description")) return ReplaySceneIntent
        if ((t.length < 25 && Regex("\\b(sos|emergency|help me)\\b").containsMatchIn(t)) ||
            t.trimEnd('.', '!') in setOf("i fell", "i have fallen", "i've fallen")) return SosIntent

        guardianRx.find(t)?.let { m ->
            val msg = clean(m.groupValues[1])
            if (msg.isNotEmpty()) return NotifyGuardianIntent(msg)
            return DictateGuardianIntent
        }
        whatsappA.find(t)?.let { m -> return WhatsAppIntent(clean(m.groupValues[1]), clean(m.groupValues[2])) }
        whatsappB.find(t)?.let { m -> return WhatsAppIntent(clean(m.groupValues[1]), clean(m.groupValues[2])) }
        whereRx.find(t)?.let { m -> return WhereIntent(clean(m.groupValues[1])) }
        goTo.find(t)?.let { m -> return MapGoToIntent(clean(m.groupValues[1])) }
        if (t.startsWith("zoom in")) return MapZoomIntent(true)
        if (t.startsWith("zoom out")) return MapZoomIntent(false)
        if (Regex("\\b(describe|what is in front|what's in front|surroundings|what do you see)\\b").containsMatchIn(t)) return DescribeIntent
        if (t.startsWith("ask ") && t.length > 4) return AskIntent(t.removePrefix("ask ").trim())
        if (!requireWake && (t.endsWith("?") ||
                Regex("^(what|why|when|who|how|which|can you|could you|tell me about)\\b").containsMatchIn(t))) {
            return AskIntent(t)
        }
        return UnknownIntent(input)
    }

    private fun clean(s: String) = s.trim().replace(Regex("\\s+"), " ")

    companion object {
        private val pre = "(?:please\\s+|can you\\s+|could you\\s+|kindly\\s+)*"
        private val guardianRx = Regex("^$pre(?:notify|alert|tell|inform|message|text|send\\s+(?:a\\s+)?message\\s+to)\\s+(?:my\\s+)?guardians?\\b[\\s,.:!?-]*(?:(?:with|saying|that|says)\\b)?[\\s,:-]*(?:this message\\b)?[\\s,:-]*(.*)$")
        private val whatsappA = Regex("^$pre(?:send|message|text|whatsapp)\\s+(?:a\\s+)?(?:message\\s+)?(?:to\\s+)?(.*?)\\s+(?:on|via|using|through)\\s+whatsapp[\\s,:-]*(?:(?:saying|that|with|says)\\b)?[\\s,:-]*(?:this message\\b)?[\\s,:-]*(.*)$")
        private val whatsappB = Regex("^${pre}whatsapp\\s+(.+?)\\s+(?:saying|that|with|says)\\s+(.*)$")
        private val whereRx = Regex("^(?:(?:where (?:is|are|was|were)|where['’]s) (?:the |a |my )?|did you see (?:a |the |any )?|find (?:the |a |my )?)(.+?)\\??$")
        private val goTo = Regex("^(?:please\\s+)?(?:go|move|pan|fly|zoom|take me|show me|navigate)\\s+(?:over\\s+)?(?:to|towards)\\s+(.+)$")
    }
}
