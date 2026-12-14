package ai.tambo.foundation.ngoma.users.controllers

import ai.tambo.foundation.ngoma.users.models.Credential
import ai.tambo.foundation.ngoma.users.models.User
import ai.tambo.foundation.ngoma.users.utils.AuthSession
import ai.tambo.foundation.ngoma.users.utils.PasswordHasher
import ai.tambo.foundation.ngoma.users.utils.accountStatus
import ai.tambo.foundation.ngoma.users.utils.isValidPhone
import ai.tambo.foundation.ngoma.users.utils.normalizeEmail
import ai.tambo.foundation.ngoma.users.utils.normalizePhone
import ai.tambo.foundation.ngoma.users.utils.now
import ai.tambo.tmodeler.field.operation.*
import ai.tambo.tmodeler.ms.ext.*
import ai.tambo.tmodeler.ms.ext.save
import ai.tambo.tmodeler.scheduler.TmsScope
import android.util.Patterns

// Contrôleur d'authentification
object AuthController {
    const val MIN_PASSWORD_LENGTH = 8

    // Étape 1 de l'inscription : l'email est-il valide et libre ?
    context(_: TmsScope)
    fun checkNewEmail(mail: String): SignUpResult? {
        val email = normalizeEmail(mail)
        if (!Patterns.EMAIL_ADDRESS.matcher(email).matches()) return SignUpResult.InvalidInput("Adresse email invalide.")
        val l = Credential.tms.lambda
        if (Credential.tms.with(l).lazy().filter(l.email eq email).build().isNotEmpty()) {
            return SignUpResult.EmailAlreadyUsed(mail)
        }
        return null
    }

    // Inscription avec le « Nom complet » de l'écran ; le compte n'est pas connecté, car l'écran demande ensuite de se connecter
    context(_: TmsScope)
    fun signUp(name: String, mail: String, phone: String, password: String): SignUpResult {
        // 1) les règles sont vérifiées ici, pas dans l'écran
        if (name.isBlank()) return SignUpResult.InvalidInput("Entrez votre nom complet.")
        checkNewEmail(mail)?.let { return it }
        if (password.length < MIN_PASSWORD_LENGTH) {
            return SignUpResult.InvalidInput("Le mot de passe doit contenir au moins $MIN_PASSWORD_LENGTH caractères.")
        }
        // Même message que l'écran de Foundation, qui ne compte que les chiffres
        if (!isValidPhone(phone)) return SignUpResult.InvalidInput("Entrez un numéro valide.")
        val tel = normalizePhone(phone)
        if (UserController.usersWithPhone(tel).isNotEmpty()) return SignUpResult.PhoneAlreadyUsed

        // 2) création de l'utilisateur
        val user = User().also {
            it.name_     = name.trim()
            it.phone_    = tel
            it.joinedAt_ = now()
            User.tms.save(it)
        }

        // 3) création de ses identifiants
        Credential().also {
            it.email_        = normalizeEmail(mail)
            it.passwordHash_ = PasswordHasher.hash(password)
            it.user_         = user
            Credential.tms.save(it)
        }

        return SignUpResult.Success(user._id_, mail)
    }

    // L'identifiant est l'email ou le téléphone (champ « Email ou téléphone » de l'écran)
    context(_: TmsScope)
    fun signIn(identifier: String, password: String): SignInResult {
        val credential = credentialOf(identifier) ?: return SignInResult.InvalidCredentials

        // Même réponse pour « identifiant inconnu » et « mauvais mot de passe »
        if (!PasswordHasher.verify(password, credential.passwordHash_)) return SignInResult.InvalidCredentials
        if (!credential.user.available()) return SignInResult.InvalidCredentials

        val user = credential.user_
        // Chaque état a sa réponse : un nouvel état oblige à compléter ce when
        when (user.accountStatus) {
            User.Status.ACTIVE -> Unit
            User.Status.BLOCKED -> return SignInResult.AccountBlocked
            User.Status.DELETED -> return SignInResult.AccountDeleted
        }

        AuthSession.signIn(user)
        return SignInResult.Success(user._id_)
    }

    context(_: TmsScope)
    fun signOut() = AuthSession.signOut()

    context(_: TmsScope)
    private fun credentialOf(identifier: String): Credential? {
        val id = identifier.trim()
        if (id.contains('@')) {
            val l = Credential.tms.lambda
            return Credential.tms.with(l).lazy().filter(l.email eq normalizeEmail(id))
                .sub(1, 0).build().toList().firstOrNull()
        }
        // Ni email ni numéro valide (ex. « abc690000001 ») : aucun compte
        if (!isValidPhone(id)) return null
        // Le même numéro peut être écrit autrement (indicatif, 0 du début) : un seul compte doit correspondre
        val user = UserController.usersWithPhone(normalizePhone(id)).singleOrNull() ?: return null
        return AuthSession.loginOf(user)
    }
}
