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

/**
 * Contrôleur d'authentification gérant la validation des inscriptions,
 * la création des comptes utilisateurs/identifiants, la connexion et la déconnexion.
 */
object AuthController {
    /** Longueur minimale requise pour un mot de passe. */
    const val MIN_PASSWORD_LENGTH = 8

    /**
     * Étape 1 de l'inscription : Vérifie la validité et la disponibilité d'une adresse email.
     *
     * @param mail L'adresse email saisie par l'utilisateur.
     * @return [SignUpResult.InvalidInput] si le format est incorrect,
     *         [SignUpResult.EmailAlreadyUsed] si l'email existe déjà dans la base,
     *         ou `null` si l'email est valide et disponible.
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

    /**
     * Effectue la validation des champs d'inscription (nom, email, mot de passe, téléphone).
     *
     * @param name Nom complet.
     * @param mail Adresse email.
     * @param phone Numéro de téléphone brut.
     * @param password Mot de passe.
     * @return `Pair(erreur, telNormalise)`. Si `erreur` n'est pas `null`, la validation a échoué.
     */
    context(_: TmsScope)
    private fun validateSignUpInputs(
        name: String,
        mail: String,
        phone: String,
        password: String
    ): Pair<SignUpResult?, String?> {
        if (name.isBlank()) {
            return SignUpResult.InvalidInput("Entrez votre nom complet.") to null
        }
        checkNewEmail(mail)?.let { return it to null }

        if (password.length < MIN_PASSWORD_LENGTH) {
            return SignUpResult.InvalidInput(
                "Le mot de passe doit contenir au moins $MIN_PASSWORD_LENGTH caractères."
            ) to null
        }

        if (!isValidPhone(phone)) {
            return SignUpResult.InvalidInput("Entrez un numéro valide.") to null
        }

        val tel = normalizePhone(phone)
        if (UserController.usersWithPhone(tel).isNotEmpty()) {
            return SignUpResult.PhoneAlreadyUsed to null
        }

        return null to tel
    }

    /**
     * Instancie et persiste une nouvelle entité [User] en base de données.
     *
     * @param name Nom complet de l'utilisateur.
     * @param tel Numéro de téléphone normalisé.
     * @return L'instance [User] enregistrée.
     */
    context(_: TmsScope)
    private fun createUser(name: String, tel: String): User {
        return User().also {
            it.name_     = name.trim()
            it.phone_    = tel
            it.joinedAt_ = now()
            User.tms.save(it)
        }
    }

    /**
     * Instancie et persiste les identifiants [Credential] associés à un [User].
     *
     * @param mail Adresse email.
     * @param password Mot de passe brut à hacher.
     * @param user L'utilisateur auquel associer ces identifiants.
     * @return L'instance [Credential] enregistrée.
     */
    context(_: TmsScope)
    private fun createCredential(mail: String, password: String, user: User): Credential {
        return Credential().also {
            it.email_        = normalizeEmail(mail)
            it.passwordHash_ = PasswordHasher.hash(password)
            it.user_         = user
            Credential.tms.save(it)
        }
    }

    /**
     * Inscription complète d'un nouvel utilisateur.
     * Valide les données saisies, crée l'utilisateur puis enregistre ses identifiants.
     *
     * @param name Nom complet affiché sur le profil.
     * @param mail Adresse email du compte.
     * @param phone Numéro de téléphone.
     * @param password Mot de passe de connexion.
     * @return [SignUpResult.Success] si réussi, sinon le motif du refus.
     */
    context(_: TmsScope)
    fun signUp(name: String, mail: String, phone: String, password: String): SignUpResult {
        val (error, tel) = validateSignUpInputs(name, mail, phone, password)
        if (error != null) return error
        checkNotNull(tel)

        val user = createUser(name, tel)
        createCredential(mail, password, user)

        return SignUpResult.Success(user._id_, mail)
    }

    /**
     * Connexion d'un utilisateur à l'aide de son identifiant (email ou téléphone) et son mot de passe.
     *
     * @param identifier Adresse email ou numéro de téléphone.
     * @param password Mot de passe saisi.
     * @return [SignInResult.Success] en cas de succès, sinon la cause du rejet (identifiants invalides, bloqué, supprimé).
     */
    context(_: TmsScope)
    fun signIn(identifier: String, password: String): SignInResult {
        val credential = credentialOf(identifier) ?: return SignInResult.InvalidCredentials

        if (!PasswordHasher.verify(password, credential.passwordHash_)) return SignInResult.InvalidCredentials
        if (!credential.user.available()) return SignInResult.InvalidCredentials

        val user = credential.user_
        when (user.accountStatus) {
            User.Status.ACTIVE -> Unit
            User.Status.BLOCKED -> return SignInResult.AccountBlocked
            User.Status.DELETED -> return SignInResult.AccountDeleted
        }

        AuthSession.signIn(user)
        return SignInResult.Success(user._id_)
    }

    /**
     * Déconnecte l'utilisateur actif en détruisant sa session locale.
     */
    context(_: TmsScope)
    fun signOut() = AuthSession.signOut()

    /**
     * Recherche les identifiants [Credential] correspondant à une adresse email ou un numéro de téléphone.
     *
     * @param identifier Identifiant saisi (email avec `@` ou numéro de téléphone).
     * @return L'instance [Credential] correspondante, ou `null`.
     */
    context(_: TmsScope)
    private fun credentialOf(identifier: String): Credential? {
        val id = identifier.trim()
        if (id.contains('@')) {
            val l = Credential.tms.lambda
            return Credential.tms.with(l).lazy().filter(l.email eq normalizeEmail(id))
                .sub(1, 0).build().toList().firstOrNull()
        }
        if (!isValidPhone(id)) return null
        val user = UserController.usersWithPhone(normalizePhone(id)).singleOrNull() ?: return null
        return AuthSession.loginOf(user)
    }
}
