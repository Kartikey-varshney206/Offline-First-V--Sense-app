package com.vsense.app

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Device-only demo accounts. Not a substitute for backend authentication or invitation consent. */
object LocalAccounts {
    private const val ITERATIONS = 210_000
    fun encode(password: String): String {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val derived = derive(password, salt, ITERATIONS)
        return "pbkdf2:${ITERATIONS}:${Base64.getEncoder().encodeToString(salt)}:${Base64.getEncoder().encodeToString(derived)}"
    }
    fun verify(user: User, password: String): Boolean = try {
        if (!user.passHash.startsWith("pbkdf2:")) {
            user.id in Store.demoIds && MessageDigest.isEqual(user.passHash.toByteArray(), Store.hash(user.id, password).toByteArray())
        } else {
            val p = user.passHash.split(':')
            val count = p[1].toInt().also { require(it in 100_000..600_000) }
            MessageDigest.isEqual(Base64.getDecoder().decode(p[3]), derive(password, Base64.getDecoder().decode(p[2]), count))
        }
    } catch (_: Exception) { false }
    private fun derive(password: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, 256)
        return try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
        finally { spec.clearPassword() }
    }
}
