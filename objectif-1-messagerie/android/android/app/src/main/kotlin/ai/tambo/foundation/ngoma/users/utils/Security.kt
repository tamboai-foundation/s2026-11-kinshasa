package ai.tambo.foundation.ngoma.users.utils

import ai.tambo.foundation.ngoma.users.models.Credential
import ai.tambo.foundation.ngoma.users.models.Session
import ai.tambo.foundation.ngoma.users.models.User
import ai.tambo.foundation.ngoma.users.models.UserStatusChange
import ai.tambo.tmodeler.field.operation.*
import ai.tambo.tmodeler.ms.ext.*
import ai.tambo.tmodeler.ms.ext.save
import ai.tambo.tmodeler.ms.ext.update
import ai.tambo.tmodeler.scheduler.TmsScope
import android.util.Base64
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Retourne la date et l'heure actuelles au format UTC.
 */
internal fun now() =
    Clock.System.now().toLocalDateTime(TimeZone.UTC)

/**
 * Normalise une adresse email en minuscules et sans espaces superflus.
 */
internal fun normalizeEmail(mail: String) = mail.trim().lowercase()

/**
 * Vérifie si une chaîne représente un numéro de téléphone valide au format E.164.
 *
 * Exige 8 à 15 chiffres, autorise les séparateurs usuels (+, -, ., spaces, parenthèses)
 * et rejette les séquences évidentes (ex: 11111111, 12345678).
 */
internal fun isValidPhone(phone: String): Boolean {
    val text = phone.trim()
    if (text.isEmpty() || !text.all { it in '0'..'9' || it.isWhitespace() || it in "+-.()" }) return false
    if (text.count { it == '+' } > 1 || (text.contains('+') && !text.trimStart('(').trimStart().startsWith('+'))) return false
    val tel = normalizePhone(text)
    val digits = tel.removePrefix("+")
    if (digits.length !in 8..15 || (tel.startsWith("+") && digits.startsWith("0"))) return false
    val steps = digits.zipWithNext { a, b -> b - a }.toSet()
    return steps != setOf(0) && steps != setOf(1) && steps != setOf(-1)
}

/**
 * Normalise un numéro de téléphone pour une sauvegarde unique en base de données.
 * Convertit "00" initial en "+" et ne conserve que les chiffres et le "+".
 */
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

/**
 * Calcule l'ensemble des formes possibles d'un numéro de téléphone pour les requêtes de recherche/unicité.
 */
internal fun phoneVariants(tel: String): PhoneVariants {
    if (tel.startsWith("+")) {
        val national = (1..3).map { tel.drop(1 + it) }.filter { it.length >= MIN_NATIONAL_DIGITS }
        return PhoneVariants(setOf(tel) + national + national.map { "0$it" }, emptySet())
    }
    val national = tel.trimStart('0')
    if (national.length < MIN_NATIONAL_DIGITS) return PhoneVariants(setOfNotNull(tel.ifEmpty { null }), emptySet())
    return PhoneVariants(setOf(tel, national, "0$national"), (1..3).map { "+" + "_".repeat(it) + national }.toSet())
}

/**
 * Structure contenant les variantes exactes et les motifs SQL (like) pour la recherche d'un numéro de téléphone.
 */
internal data class PhoneVariants(val exact: Set<String>, val patterns: Set<String>)

private const val MIN_NATIONAL_DIGITS = 8

/** Propriété d'extension donnant le [User.Status] d'un [User]. */
val User.accountStatus: User.Status get() = User.Status.fromText(status_)

/** Indique si le compte est actif. */
fun User.isActive(): Boolean = accountStatus == User.Status.ACTIVE

/** Indique si le compte est bloqué. */
fun User.isBlocked(): Boolean = accountStatus == User.Status.BLOCKED

/** Indique si le compte a été supprimé. */
fun User.isDeleted(): Boolean = accountStatus == User.Status.DELETED

/**
 * Modifie le statut d'un compte utilisateur en enregistrant l'historique dans [UserStatusChange].
 *
 * @param next Le nouveau statut souhaité.
 * @return `true` si le statut a été modifié, `false` si le changement était interdit.
 */
context(_: TmsScope)
fun User.changeStatus(next: User.Status): Boolean {
    if (!accountStatus.canChangeTo(next)) return false
    val time = now()
    status_ = next.name
    updatedAt_ = time
    User.tms.update(this)
    UserStatusChange().also {
        it.user_      = this@changeStatus
        it.status_    = next.name
        it.changedAt_ = time
        UserStatusChange.tms.save(it)
    }
    return true
}

/**
 * Utilitaire de hachage et de vérification des mots de passe sécurisés avec PBKDF2WithHmacSHA256.
 */
object PasswordHasher {
    /** Hache un mot de passe avec un grain de sel aléatoire de 16 octets. */
    fun hash(password: String): String {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return enc(salt) + ":" + enc(derive(password, salt))
    }

    /** Vérifie la correspondance entre un mot de passe brut et le hachage stocké. */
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

/**
 * Gestionnaire de la session utilisateur active sur le terminal.
 */
object AuthSession {
    /** Lecture de la session courante. */
    context(_: TmsScope)
    private fun currentSession(): Session? {
        val s = Session.tms.lambda
        return Session.tms.with(s).lazy().order(-s._id).sub(1, 0).build().toList().firstOrNull()
    }

    /**
     * Retourne l'utilisateur actuellement connecté s'il est actif.
     * Déconnecte automatiquement si le compte n'est plus actif.
     */
    context(_: TmsScope)
    fun currentUser(): User? {
        val session = currentSession() ?: return null
        if (!session.currentUser.available()) return null
        val user = session.currentUser_
        if (user.isActive()) return user
        signOut()
        return null
    }

    /** Enregistre un utilisateur comme étant connecté sur ce terminal. */
    context(_: TmsScope)
    fun signIn(user: User) {
        val session = currentSession() ?: Session()
        session.currentUser_ = user
        Session.tms.save(session)
    }

    /** Supprime la session locale active. */
    context(_: TmsScope)
    fun signOut() { Session.tms.all().forEach { Session.tms.delete(it) } }

    /** Retrouve les identifiants d'accès d'un [User]. */
    context(_: TmsScope)
    fun loginOf(user: User): Credential? {
        val l = Credential.tms.lambda
        return Credential.tms.with(l).lazy().filter(l.user eq user).sub(1, 0).build().toList().firstOrNull()
    }
}
