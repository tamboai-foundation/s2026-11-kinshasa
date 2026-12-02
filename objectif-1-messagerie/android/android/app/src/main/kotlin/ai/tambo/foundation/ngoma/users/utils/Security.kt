package ai.tambo.foundation.ngoma.users.utils

import ai.tambo.foundation.ngoma.users.models.Credential
import ai.tambo.foundation.ngoma.users.models.Session
import ai.tambo.foundation.ngoma.users.models.User
import ai.tambo.tmodeler.field.operation.*
import ai.tambo.tmodeler.ms.ext.*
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

// Garde les chiffres et le « + » : « +237 6 99 » et « +237699 » donnent le même numéro
internal fun normalizePhone(phone: String) = phone.trim().filter { it.isDigit() || it == '+' }

// Un compte supprimé garde sa ligne (ses messages gardent leur auteur), avec deletedAt rempli
fun User.isDeleted(): Boolean = deletedAt.exists()

fun User.isActive(): Boolean = !isDeleted()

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

    // null = invité : personne n'est connecté, ou le compte n'est plus actif
    context(_: TmsScope)
    fun currentUser(): User? {
        val session = currentSession() ?: return null
        if (!session.currentUser.available()) return null
        val user = session.currentUser_
        return if (user.isActive()) user else null
    }

    context(_: TmsScope)
    fun signIn(user: User) {
        val session = currentSession() ?: Session()
        session.currentUser_ = user
        session.save()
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
