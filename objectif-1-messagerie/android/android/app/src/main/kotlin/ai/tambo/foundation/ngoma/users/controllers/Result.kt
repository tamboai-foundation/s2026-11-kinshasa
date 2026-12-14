package ai.tambo.foundation.ngoma.users.controllers

import kotlinx.datetime.LocalDateTime

// Résultat d'une tentative d'inscription
sealed class SignUpResult {
    data class Success(val userId: Long, val email: String) : SignUpResult()
    data class EmailAlreadyUsed(val email: String) : SignUpResult()
    object PhoneAlreadyUsed : SignUpResult()
    data class InvalidInput(val reason: String) : SignUpResult()
}

// Résultat d'une tentative de connexion
sealed class SignInResult {
    data class Success(val userId: Long) : SignInResult()
    object InvalidCredentials : SignInResult()
    object AccountBlocked : SignInResult()
    object AccountDeleted : SignInResult()
}

// Résultat générique d'une action sur un compte
sealed class ActionResult {
    object Success : ActionResult()
    object NotSignedIn : ActionResult()
    object WrongPassword : ActionResult()
    object EmailAlreadyUsed : ActionResult()
    object PhoneAlreadyUsed : ActionResult()
    object InvalidPhone : ActionResult()
    object InvalidInput : ActionResult()
}

data class Profile(
    val userId: Long,
    val name: String,
    val email: String,
    val phone: String,
    val bio: String,
    val joinedAt: String
)

data class UserSummary(
    val userId: Long,
    val name: String,
    val bio: String,
    val joinedAt: LocalDateTime? = null
)
