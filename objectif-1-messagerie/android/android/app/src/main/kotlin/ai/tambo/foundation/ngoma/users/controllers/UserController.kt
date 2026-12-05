package ai.tambo.foundation.ngoma.users.controllers

import ai.tambo.foundation.ngoma.users.models.User
import ai.tambo.foundation.ngoma.users.utils.AuthSession
import ai.tambo.foundation.ngoma.users.utils.normalizePhone
import ai.tambo.foundation.ngoma.users.utils.now
import ai.tambo.tmodeler.field.operation.*
import ai.tambo.tmodeler.ms.ext.*
import ai.tambo.tmodeler.scheduler.TmsScope

object UserController {

    context(_: TmsScope)
    fun getProfile(): Profile? {
        val user = AuthSession.currentUser() ?: return null
        val login = AuthSession.loginOf(user) ?: return null
        return Profile(user._id_, user.name_, login.email_, user.phone_, user.bio_, user.joinedAt_.toString())
    }

    // Comme UsersBridge.updateMyProfile({name, bio}) : null = inchangé
    context(_: TmsScope)
    fun updateProfile(name: String? = null, bio: String? = null, phone: String? = null): ActionResult {
        val user = AuthSession.currentUser() ?: return ActionResult.NotSignedIn
        if (name != null && name.isBlank()) return ActionResult.InvalidInput
        if (name != null) user.name_ = name.trim()
        if (bio != null) user.bio_ = bio.trim()
        if (phone != null) user.phone_ = normalizePhone(phone)
        user.updatedAt_ = now()
        user.update()
        return ActionResult.Success
    }

    // Comme le mock de Foundation : le nom ou la bio contient la recherche ; filtre, tri et page dans la requête
    context(_: TmsScope)
    fun searchUsers(query: String, limit: Int = 20, offset: Int = 0, excludeUserId: Long? = null): List<UserSummary> {
        val q = query.trim()
        val p = "%$q%"
        val u = User.tms.lambda
        var condition = ((u.name like p) or (u.bio like p)) and (u.status eq User.Status.ACTIVE.name)
        if (excludeUserId != null) condition = condition and (u._id ne excludeUserId)
        return User.tms.with(u).lazy()
            .filter(condition)
            .order(+u.name)
            .sub(limit, offset)
            .build()
            .map { UserSummary(it._id_, it.name_, it.bio_) }
    }
}
