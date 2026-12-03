package ai.tambo.foundation.ngoma.users.controllers

import ai.tambo.foundation.ngoma.users.models.Credential
import ai.tambo.foundation.ngoma.users.models.User
import ai.tambo.foundation.ngoma.users.utils.AuthSession
import ai.tambo.foundation.ngoma.users.utils.PasswordHasher
import ai.tambo.foundation.ngoma.users.utils.changeStatus
import ai.tambo.foundation.ngoma.users.utils.normalizeEmail
import ai.tambo.foundation.ngoma.users.utils.now
import ai.tambo.tmodeler.field.operation.eq
import ai.tambo.tmodeler.ms.ext.filter
import ai.tambo.tmodeler.ms.ext.lazy
import ai.tambo.tmodeler.scheduler.TmsScope

object AccountController {

    context(_: TmsScope)
    fun changePassword(oldPassword: String, newPassword: String): ActionResult {
        val user  = AuthSession.currentUser() ?: return ActionResult.NotSignedIn
        val login = AuthSession.loginOf(user) ?: return ActionResult.NotSignedIn
        if (!PasswordHasher.verify(oldPassword, login.passwordHash_)) return ActionResult.WrongPassword
        if (newPassword.length < AuthController.MIN_PASSWORD_LENGTH) return ActionResult.InvalidInput
        login.passwordHash_ = PasswordHasher.hash(newPassword)
        login.update()
        user.updatedAt_ = now(); user.update()
        return ActionResult.Success
    }

    context(_: TmsScope)
    fun changeEmail(newEmail: String, password: String): ActionResult {
        val user  = AuthSession.currentUser() ?: return ActionResult.NotSignedIn
        val login = AuthSession.loginOf(user) ?: return ActionResult.NotSignedIn
        if (!PasswordHasher.verify(password, login.passwordHash_)) return ActionResult.WrongPassword

        val mail = normalizeEmail(newEmail)
        if (!android.util.Patterns.EMAIL_ADDRESS.matcher(mail).matches()) return ActionResult.InvalidInput
        if (mail == login.email_) return ActionResult.Success

        val l = Credential.tms.lambda
        if (Credential.tms.with(l).lazy().filter(l.email eq mail).build().isNotEmpty())
            return ActionResult.EmailAlreadyUsed

        login.email_ = mail
        login.update()
        user.updatedAt_ = now(); user.update()
        return ActionResult.Success
    }

    // Supprimer le compte : la ligne User reste (ses messages gardent leur auteur), l'email et le téléphone sont libérés
    context(_: TmsScope)
    fun deleteAccount(): ActionResult {
        val user = AuthSession.currentUser() ?: return ActionResult.NotSignedIn
        if (!user.changeStatus(User.Status.DELETED)) return ActionResult.InvalidInput
        user.phone_ = ""   // le numéro peut resservir pour une nouvelle inscription
        user.update()
        AuthSession.loginOf(user)?.delete()   // l'email se libère et le mot de passe est effacé
        AuthSession.signOut()
        return ActionResult.Success
    }
}
