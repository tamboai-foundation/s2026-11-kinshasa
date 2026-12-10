package ai.tambo.foundation.ngoma.users.controllers

import kotlinx.datetime.LocalDateTime

sealed class SignUpResult {
    data class Success(val userId: Long, val email: String) : SignUpResult()
    data class EmailAlreadyUsed(val email: String) : SignUpResult()
    object PhoneAlreadyUsed : SignUpResult()
    data class InvalidInput(val reason: String) : SignUpResult()
}

sealed class SignInResult {
    data class Success(val userId: Long) : SignInResult()
    object InvalidCredentials : SignInResult()
    object AccountBlocked : SignInResult()
    object AccountDeleted : SignInResult()
}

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

// Ce qu'il faut pour un SocialUser côté Flutter (id, name, bio, joinedAt)
data class UserSummary(val userId: Long, val name: String, val bio: String, val joinedAt: LocalDateTime? = null)
