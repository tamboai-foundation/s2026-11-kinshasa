package ai.tambo.foundation.ngoma.users.utils

import ai.tambo.foundation.ngoma.users.models.Credential
import ai.tambo.foundation.ngoma.users.models.Session
import ai.tambo.foundation.ngoma.users.models.User
import ai.tambo.foundation.ngoma.users.models.UserStatusChange
import ai.tambo.tmodeler.field.operation.*
import ai.tambo.tmodeler.ms.ext.*
import ai.tambo.tmodeler.ms.ext.save
import ai.tambo.tmodeler.scheduler.TmsScope
import android.util.Base64
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec


// date et heure actuelles
internal fun now() =
    Clock.System.now().toLocalDateTime(TimeZone.UTC)

internal fun normalizeEmail(mail: String) = mail.trim().lowercase()

// Numéro valide : chiffres, « + » au début, espaces, tirets, points, parenthèses ; 8 à 15 chiffres (norme E.164) ; indicatif facultatif
internal fun isValidPhone(phone: String): Boolean {
    val text = phone.trim()
    if (text.isEmpty() || !text.all { it in '0'..'9' || it.isWhitespace() || it in "+-.()" }) return false
    if (text.count { it == '+' } > 1 || (text.contains('+') && !text.trimStart('(').trimStart().startsWith('+'))) return false
    val tel = normalizePhone(text)
    val digits = tel.removePrefix("+")
    if (digits.length !in 8..15 || (tel.startsWith("+") && digits.startsWith("0"))) return false
    // Refuse les suites évidentes : un seul chiffre répété (« 11111111 ») ou des chiffres qui se suivent (« 12345678 »)
    val steps = digits.zipWithNext { a, b -> b - a }.toSet()
    return steps != setOf(0) && steps != setOf(1) && steps != setOf(-1)
}

// Une seule écriture par numéro : ses chiffres, avec « + » devant l'indicatif (« 00 » devient « + »)
internal fun normalizePhone(phone: String): String {
    val digits = phone.filter { it in '0'..'9' }
    val international = phone.firstOrNull { it == '+' || it in '0'..'9' } == '+'
    return when {
        digits.isEmpty() -> ""
        international -> "+$digits"
        digits.startsWith("00") -> "+" + digits.drop(2)
        else -> digits
    }
}

// Écritures déjà enregistrées d'un même numéro : avec ou sans indicatif (1 à 3 chiffres), avec ou sans 0 au début
internal fun phoneVariants(tel: String): PhoneVariants {
    if (tel.startsWith("+")) {
        val national = (1..3).map { tel.drop(1 + it) }.filter { it.length >= MIN_NATIONAL_DIGITS }
        return PhoneVariants(setOf(tel) + national + national.map { "0$it" }, emptySet())
    }
    val national = tel.trimStart('0')
    if (national.length < MIN_NATIONAL_DIGITS) return PhoneVariants(setOfNotNull(tel.ifEmpty { null }), emptySet())
    return PhoneVariants(setOf(tel, national, "0$national"), (1..3).map { "+" + "_".repeat(it) + national }.toSet())
}

// Valeurs exactes (eq) et motifs (like : chaque « _ » remplace un chiffre de l'indicatif)
internal data class PhoneVariants(val exact: Set<String>, val patterns: Set<String>)

private const val MIN_NATIONAL_DIGITS = 8   // comme l'écran d'inscription de Foundation (8 chiffres au moins)

// État du compte, lu dans User.status
val User.accountStatus: User.Status get() = User.Status.fromText(status_)

fun User.isActive(): Boolean = accountStatus == User.Status.ACTIVE
fun User.isBlocked(): Boolean = accountStatus == User.Status.BLOCKED
fun User.isDeleted(): Boolean = accountStatus == User.Status.DELETED

// Seul moyen de changer l'état : enregistre le compte et ajoute une ligne d'historique ; false si ce changement est interdit
context(_: TmsScope)
fun User.changeStatus(next: User.Status): Boolean {
    if (!accountStatus.canChangeTo(next)) return false
    val time = now()
    status_ = next.name
    updatedAt_ = time
    update()
    UserStatusChange().also {
        it.user_      = this@changeStatus
        it.status_    = next.name
        it.changedAt_ = time
        UserStatusChange.tms.save(it)
    }
    return true
}

object PasswordHasher {
    fun hash(password: String): String {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return enc(salt) + ":" + enc(derive(password, salt))
    }

    fun verify(password: String, stored: String): Boolean {
        val parts = stored.split(":")
        if (parts.size != 2) return false
        return MessageDigest.isEqual(dec(parts[1]), derive(password, dec(parts[0])))
    }

    private fun derive(password: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(password.toCharArray(), salt, 120_000, 256)).encoded

    private fun enc(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun dec(s: String) = Base64.decode(s, Base64.NO_WRAP)
}

object AuthSession {
    // La session de l'appareil (une seule ligne) ; la lire ne la crée pas.
    context(_: TmsScope)
    private fun currentSession(): Session? {
        val s = Session.tms.lambda
        return Session.tms.with(s).lazy().order(-s._id).sub(1, 0).build().toList().firstOrNull()
    }

    // null = invité : personne n'est connecté, ou le compte n'est plus actif (sa session est alors fermée)
    context(_: TmsScope)
    fun currentUser(): User? {
        val session = currentSession() ?: return null
        if (!session.currentUser.available()) return null
        val user = session.currentUser_
        if (user.isActive()) return user
        signOut()
        return null
    }

    context(_: TmsScope)
    fun signIn(user: User) {
        val session = currentSession() ?: Session()
        session.currentUser_ = user
        Session.tms.save(session)
    }

    context(_: TmsScope)
    fun signOut() { Session.tms.all().forEach { it.delete() } }

    // Les identifiants (email, mot de passe) d'un utilisateur
    context(_: TmsScope)
    fun loginOf(user: User): Credential? {
        val l = Credential.tms.lambda
        return Credential.tms.with(l).lazy().filter(l.user eq user).sub(1, 0).build().toList().firstOrNull()
    }
}
