package ai.tambo.foundation.ngoma.users.controllers

import ai.tambo.foundation.ngoma.users.models.Credential
import ai.tambo.foundation.ngoma.users.models.User
import ai.tambo.foundation.ngoma.users.models.UserStatus
import ai.tambo.foundation.ngoma.users.utils.AuthSession
import ai.tambo.foundation.ngoma.users.utils.PasswordHasher
import ai.tambo.foundation.ngoma.users.utils.UserStatusHelper
import ai.tambo.foundation.ngoma.users.utils.normalizeEmail
import ai.tambo.foundation.ngoma.users.utils.now
import ai.tambo.tmodeler.field.operation.eq
import ai.tambo.tmodeler.ms.ext.filter
import ai.tambo.tmodeler.ms.ext.lazy
import ai.tambo.tmodeler.scheduler.TmsScope
import android.util.Patterns


object AuthController {
    const val MIN_PASSWORD_LENGTH = 8

    /**
     * Étape 1 de l'inscription (méthode `requestOtp` du pont) : l'email est-il valide et libre ?
     * L'appli est locale, aucun email n'est envoyé (comme le mock de Foundation) ; null = on peut créer le compte.
     */
    context(_: TmsScope)
    fun checkNewEmail(mail: String): SignUpResult? {
        val email = normalizeEmail(mail)
        if (!Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
            return SignUpResult.InvalidInput("Adresse email invalide.")
        }
        val l = Credential.tms.lambda
        if (Credential.tms.with(l).lazy().filter(l.email eq email).build().isNotEmpty()) {
            return SignUpResult.EmailAlreadyUsed(mail)
        }
        return null
    }

    context(_: TmsScope)
    fun signUp(last: String, first: String, mail: String, phone: String, password: String): SignUpResult {
        // 1) les règles sont vérifiées ici, pas dans l'écran
        if (last.isBlank() && first.isBlank()) return SignUpResult.InvalidInput("Entrez votre nom complet.")
        checkNewEmail(mail)?.let { return it }
        if (password.length < MIN_PASSWORD_LENGTH) {
            return SignUpResult.InvalidInput("Le mot de passe doit contenir au moins $MIN_PASSWORD_LENGTH caractères.")
        }

        // 2) création de l'utilisateur
        val user = User().also {
            it.lastName_     = last.trim()
            it.firstName_    = first.trim()
            it.phone_        = phone.trim()
            it.createdAt_    = now()
            it.save()
        }
        UserStatusHelper.setStatus(user, UserStatus.ACTIVE)

        val passwordHash = PasswordHasher.hash(password)
        // 3) création du login
        val credential = Credential().also {
            it.email_        = normalizeEmail(mail)
            it.passwordHash_ = passwordHash
            it.user_         = user
            it.save()
        }
        return SignUpResult.Success(user._id_, mail)
    }

    context(_: TmsScope)
    fun signIn(mail: String, password: String): SignInResult {
        val l = Credential.tms.lambda
        val credential = Credential.tms.with(l).lazy()
            .filter(l.email eq normalizeEmail(mail)).build().firstOrNull()
            ?: return SignInResult.InvalidCredentials

        // Même réponse pour « email inconnu » et « mauvais mot de passe »
        if (!PasswordHasher.verify(password, credential.passwordHash_)) return SignInResult.InvalidCredentials
        if (!credential.user.available()) return SignInResult.InvalidCredentials

        val user = credential.user_
        when (UserStatusHelper.getStatus(user)) {
            UserStatus.DELETED -> return SignInResult.AccountDeleted
            UserStatus.BLOCKED -> return SignInResult.AccountBlocked
            UserStatus.SUSPENDED -> return SignInResult.AccountSuspended
            UserStatus.ACTIVE -> { /* Compte actif */ }
            else -> return SignInResult.AccountDisabled
        }

        AuthSession.signIn(user)
        return SignInResult.Success(user._id_)
    }

    context(_: TmsScope)
    fun signOut() = AuthSession.signOut()

}