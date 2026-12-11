package ai.tambo.foundation.ngoma.users.controllers

import ai.tambo.foundation.ngoma.users.models.Credential
import ai.tambo.foundation.ngoma.users.models.User
import ai.tambo.foundation.ngoma.users.utils.AuthSession
import ai.tambo.foundation.ngoma.users.utils.PasswordHasher
import ai.tambo.foundation.ngoma.users.utils.changeStatus
import ai.tambo.foundation.ngoma.users.utils.normalizeEmail
import ai.tambo.foundation.ngoma.users.utils.now
import ai.tambo.tmodeler.field.operation.eq
import ai.tambo.tmodeler.ms.ext.delete
import ai.tambo.tmodeler.ms.ext.filter
import ai.tambo.tmodeler.ms.ext.lazy
import ai.tambo.tmodeler.ms.ext.update
import ai.tambo.tmodeler.scheduler.TmsScope

/**
 * Contrôleur de gestion de compte pour les utilisateurs connectés.
 * Permet la modification du mot de passe, du courriel et la suppression de compte.
 */
object AccountController {

    /**
     * Modifie le mot de passe de l'utilisateur actuellement connecté.
     *
     * @param oldPassword Ancien mot de passe pour confirmation.
     * @param newPassword Nouveau mot de passe souhaité.
     * @return [ActionResult.Success] si mis à jour, [ActionResult.NotSignedIn] si non connecté,
     *         [ActionResult.WrongPassword] si l'ancien mot de passe ne correspond pas,
     *         ou [ActionResult.InvalidInput] si le nouveau mot de passe est trop court.
     */
    context(_: TmsScope)
    fun changePassword(oldPassword: String, newPassword: String): ActionResult {
        val user  = AuthSession.currentUser() ?: return ActionResult.NotSignedIn
        val login = AuthSession.loginOf(user) ?: return ActionResult.NotSignedIn
        if (!PasswordHasher.verify(oldPassword, login.passwordHash_)) return ActionResult.WrongPassword
        if (newPassword.length < AuthController.MIN_PASSWORD_LENGTH) return ActionResult.InvalidInput

        login.passwordHash_ = PasswordHasher.hash(newPassword)
        Credential.tms.update(login)

        user.updatedAt_ = now()
        User.tms.update(user)
        return ActionResult.Success
    }

    /**
     * Modifie l'adresse email rattachée au compte après vérification du mot de passe.
     *
     * @param newEmail Nouvelle adresse email souhaitée.
     * @param password Mot de passe actuel pour sécuriser l'opération.
     * @return [ActionResult.Success] si mis à jour, [ActionResult.NotSignedIn] si non connecté,
     *         [ActionResult.WrongPassword] si mot de passe erroné,
     *         [ActionResult.InvalidInput] si le format email est invalide,
     *         ou [ActionResult.EmailAlreadyUsed] si cet email appartient à un autre compte.
     */
    context(_: TmsScope)
    fun changeEmail(newEmail: String, password: String): ActionResult {
        val user  = AuthSession.currentUser() ?: return ActionResult.NotSignedIn
        val login = AuthSession.loginOf(user) ?: return ActionResult.NotSignedIn
        if (!PasswordHasher.verify(password, login.passwordHash_)) return ActionResult.WrongPassword

        val mail = normalizeEmail(newEmail)
        if (!android.util.Patterns.EMAIL_ADDRESS.matcher(mail).matches()) return ActionResult.InvalidInput
        if (mail == login.email_) return ActionResult.Success

        val l = Credential.tms.lambda
        if (Credential.tms.with(l).lazy().filter(l.email eq mail).build().isNotEmpty()) {
            return ActionResult.EmailAlreadyUsed
        }

        login.email_ = mail
        Credential.tms.update(login)

        user.updatedAt_ = now()
        User.tms.update(user)
        return ActionResult.Success
    }

    /**
     * Supprime le compte de l'utilisateur connecté.
     * Marque l'utilisateur comme supprimé, libère son téléphone et détruit ses identifiants
     * tout en conservant l'enregistrement [User] pour l'intégrité de l'historique des messages.
     *
     * @return [ActionResult.Success] si supprimé avec succès, sinon [ActionResult.NotSignedIn] / [ActionResult.InvalidInput].
     */
    context(_: TmsScope)
    fun deleteAccount(): ActionResult {
        val user = AuthSession.currentUser() ?: return ActionResult.NotSignedIn
        if (!user.changeStatus(User.Status.DELETED)) return ActionResult.InvalidInput

        user.phone_ = ""
        User.tms.update(user)

        AuthSession.loginOf(user)?.let { Credential.tms.delete(it) }
        AuthSession.signOut()
        return ActionResult.Success
    }
}
