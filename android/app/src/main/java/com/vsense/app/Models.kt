package com.vsense.app

/** The three roles. Every screen and action is checked against [Rbac]. */
enum class Role { BLIND, GUARDIAN, ADMIN }

enum class Perm {
    USE_VOICE_ASSISTANT,
    SEND_GUARDIAN_MESSAGE,
    TRIGGER_SOS,
    USE_VISION,
    MANAGE_OWN_GUARDIANS,
    OPEN_WHATSAPP_CONTACTS,
    VIEW_LINKED_LOCATION,
    VIEW_LINKED_MESSAGES,
    VIEW_SOS_FRAME,
    CONTROL_MAP,
    MANAGE_HUB,
    MANAGE_PROXIMITY_POLICY,
    VIEW_AUDIT_LOG,
}

object Rbac {
    private val matrix: Map<Role, Set<Perm>> = mapOf(
        Role.BLIND to setOf(
            Perm.USE_VOICE_ASSISTANT, Perm.SEND_GUARDIAN_MESSAGE, Perm.TRIGGER_SOS,
            Perm.USE_VISION, Perm.MANAGE_OWN_GUARDIANS, Perm.OPEN_WHATSAPP_CONTACTS,
        ),
        Role.GUARDIAN to setOf(
            Perm.VIEW_LINKED_LOCATION, Perm.VIEW_LINKED_MESSAGES, Perm.VIEW_SOS_FRAME, Perm.CONTROL_MAP,
        ),
        // Admin manages the system but does NOT see user messages, locations or frames.
        Role.ADMIN to setOf(
            Perm.MANAGE_HUB, Perm.MANAGE_PROXIMITY_POLICY, Perm.VIEW_AUDIT_LOG,
        ),
    )

    fun can(role: Role?, perm: Perm): Boolean = role != null && matrix[role]?.contains(perm) == true
    fun permsOf(role: Role): Set<Perm> = matrix[role] ?: emptySet()
}

data class User(val id: String, val name: String, val role: Role, val passHash: String)

/**
 * Many-to-many guardian relationship. A guardian can have many links, a blind person can have many links.
 * The BLIND person controls the per-link switches.
 */
data class Link(
    val blindId: String,
    val guardianId: String,
    val active: Boolean = true,
    val canLocation: Boolean = true,
    val canMessages: Boolean = true,
    val canFrame: Boolean = true,
    val canActivity: Boolean = false,
)

data class Alert(
    val id: String,
    val blindId: String,
    val kind: String, // "MESSAGE" or "SOS"
    val text: String,
    val time: Long,
    val lat: Double?,
    val lng: Double?,
    val locTime: Long?,
    val frameB64: String?,
    val frameTime: Long?,
    val status: String, // sender side: QUEUED, SENT_NEARBY, SENT_SERVER, LOCAL_ONLY
    val via: String, // how this device obtained it: LOCAL, NEARBY, SERVER
)

data class Contact(val name: String, val phone: String)

/** A model slot entry on the Hub or on a Cloud fallback. */
data class ModelEntry(
    val id: String,
    val slot: String, // scene_description, vqa, ocr, general_chat, object_detection ...
    val location: String, // HUB or CLOUD
    val baseUrl: String,
    val modelName: String,
    val status: String, // UNTESTED, READY, FAILED
    val detail: String,
    val active: Boolean,
    val version: Int,
    val lastTestMs: Long = 0,
    val credentialId: String = id,
    val acceptsImages: Boolean = false,
)

data class Policy(
    val enabled: Boolean = true,
    val profile: String = "MEDIUM", // SHORT, MEDIUM, LONG
    val timeoutS: Int = 60,
    val retryS: Int = 30,
    val maxRetries: Int = 10,
    val ttl: Int = 1,
) {
    /** Short range uses Nearby low-power (BLE only) discovery. Honest: this is approximate, not metres. */
    val lowPower: Boolean get() = profile == "SHORT"
    val approxRange: String
        get() = when (profile) {
            "SHORT" -> "about 5-15 m (BLE only)"
            "LONG" -> "about 30-100 m open air (Wi-Fi + BLE)"
            else -> "about 10-30 m (BLE + Bluetooth + Wi-Fi)"
        }
}

val SLOTS = listOf(
    "scene_description" to "Scene description",
    "vqa" to "Visual question answering",
    "ocr" to "Text reading (OCR)",
    "general_chat" to "General assistant",
    "object_detection" to "Object detection",
    "asr" to "Speech to text",
    "tts" to "Text to speech",
)
