package ai.tambo.foundation.ngoma.users.controllers

sealed class SignUpResult {
    data class Success(val userId: Long, val email: String) : SignUpResult()
    data class EmailAlreadyUsed(val email: String) : SignUpResult()

    /** Règle d'écran non respectée (nom vide, email invalide, mot de passe trop court). */
    data class InvalidInput(val reason: String) : SignUpResult()
}

sealed class SignInResult {
    data class Success(val userId: Long) : SignInResult()
    object InvalidCredentials : SignInResult()
    object AccountBlocked : SignInResult()
    object AccountSuspended : SignInResult()
    object AccountDeleted : SignInResult()
    object AccountDisabled : SignInResult()
}

sealed class ActionResult {
    object Success : ActionResult()
    object NotSignedIn : ActionResult()
    object WrongPassword : ActionResult()
    object EmailAlreadyUsed : ActionResult()
    object InvalidInput : ActionResult()
}

data class Profile(
    val userId: Long,
    val lastName: String,
    val firstName: String,
    val email: String,
    val phone: String,
    val bio: String,
    val createdAt: String
)

data class UserSummary(val userId: Long, val fullName: String, val bio: String)
