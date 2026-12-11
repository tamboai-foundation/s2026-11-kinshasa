package ai.tambo.foundation.ngoma.users.controllers

import kotlinx.datetime.LocalDateTime

/**
 * Résultat d'une tentative d'inscription ([AuthController.signUp]).
 */
sealed class SignUpResult {
    /** Inscription réussie. */
    data class Success(val userId: Long, val email: String) : SignUpResult()

    /** L'adresse email est déjà associée à un compte. */
    data class EmailAlreadyUsed(val email: String) : SignUpResult()

    /** Le numéro de téléphone est déjà associé à un compte. */
    object PhoneAlreadyUsed : SignUpResult()

    /** Les informations saisies sont invalides. */
    data class InvalidInput(val reason: String) : SignUpResult()
}

/**
 * Résultat d'une tentative de connexion ([AuthController.signIn]).
 */
sealed class SignInResult {
    /** Connexion réussie. */
    data class Success(val userId: Long) : SignInResult()

    /** Identifiant ou mot de passe incorrect. */
    object InvalidCredentials : SignInResult()

    /** Le compte est temporairement ou définitivement bloqué. */
    object AccountBlocked : SignInResult()

    /** Le compte a été supprimé. */
    object AccountDeleted : SignInResult()
}

/**
 * Résultat générique d'une action sur un compte utilisateur ([AccountController] ou [UserController]).
 */
sealed class ActionResult {
    /** L'action a été exécutée avec succès. */
    object Success : ActionResult()

    /** L'utilisateur doit être connecté pour effectuer cette action. */
    object NotSignedIn : ActionResult()

    /** Le mot de passe fourni est incorrect. */
    object WrongPassword : ActionResult()

    /** L'adresse email est déjà attribuée à un autre compte. */
    object EmailAlreadyUsed : ActionResult()

    /** Le numéro de téléphone est déjà attribué à un autre compte. */
    object PhoneAlreadyUsed : ActionResult()

    /** Le format du numéro de téléphone est invalide. */
    object InvalidPhone : ActionResult()

    /** Données saisies invalides (champ obligatoire vide, mot de passe trop court, etc.). */
    object InvalidInput : ActionResult()
}

/**
 * Représentation complète du profil d'un utilisateur connecté (privé).
 */
data class Profile(
    val userId: Long,
    val name: String,
    val email: String,
    val phone: String,
    val bio: String,
    val joinedAt: String
)

/**
 * Résumé d'un profil utilisateur destiné à l'annuaire ou à l'affichage public.
 */
data class UserSummary(
    val userId: Long,
    val name: String,
    val bio: String,
    val joinedAt: LocalDateTime? = null
)
