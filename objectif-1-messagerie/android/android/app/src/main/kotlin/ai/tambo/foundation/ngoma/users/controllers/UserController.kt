package ai.tambo.foundation.ngoma.users.controllers

import ai.tambo.foundation.ngoma.users.models.User
import ai.tambo.foundation.ngoma.users.models.UserStatus
import ai.tambo.foundation.ngoma.users.utils.AuthSession
import ai.tambo.foundation.ngoma.users.utils.now
import ai.tambo.tmodeler.field.operation.*
import ai.tambo.tmodeler.ms.ext.*
import ai.tambo.tmodeler.scheduler.TmsScope

object UserController {

    context(_: TmsScope)
    fun getProfile(): Profile? {
        val user = AuthSession.currentUser() ?: return null
        val login = AuthSession.loginOf(user) ?: return null
        return Profile(user._id_, user.lastName_, user.firstName_, login.email_, user.phone_, user.bio_, user.createdAt_.toString())
    }

    /** Un champ nul reste inchangé : l'écran n'envoie que ce qu'il modifie. */
    context(_: TmsScope)
    fun updateProfile(last: String? = null, first: String? = null, phone: String? = null, bio: String? = null): ActionResult {
        val user = AuthSession.currentUser() ?: return ActionResult.NotSignedIn
        if (last != null && last.isBlank()) return ActionResult.InvalidInput
        if (first != null && first.isBlank()) return ActionResult.InvalidInput
        if (last != null) user.lastName_ = last.trim()
        if (first != null) user.firstName_ = first.trim()
        if (phone != null) user.phone_ = phone.trim()
        if (bio != null) user.bio_ = bio.trim()
        user.updatedAt_ = now()
        user.update()
        return ActionResult.Success
    }

    context(_: TmsScope)
    fun searchUsers(query: String, limit: Int = 20, offset: Int = 0): List<UserSummary> {
        val q = query.trim()
        if (q.isNotEmpty() && q.length < 2) return emptyList()
        val p = if (q.isEmpty()) "%" else "%$q%"

        // Filtre de statut dans la requête (pas après chargement) : on exclut les
        // comptes dont une ligne de statut n'est pas ACTIVE. Sans ligne = actif.
        val s = UserStatus.tms.lambda
        val inactive = UserStatus.tms.with(s).lazy()
            .filter(s.status ne UserStatus.ACTIVE)
            .build()
            .mapNotNull { if (it.user.available()) localId(it.user_) else null }

        val u = User.tms.lambda
        var condition = (u.lastName like p) or (u.firstName like p)
        if (inactive.isNotEmpty()) condition = condition and (u._id outOf inactive)

        return User.tms.with(u).lazy()
            .filter(condition)
            .order(+u.lastName)
            .sub(limit, offset)
            .build()
            .map { UserSummary(it._id_, "${it.firstName_} ${it.lastName_}", it.bio_) }
    }

    private fun localId(user: User): Long = (user._id_ as Number?)?.toLong() ?: 0L
}
