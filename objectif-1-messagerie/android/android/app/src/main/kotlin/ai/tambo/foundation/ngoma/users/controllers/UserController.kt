package ai.tambo.foundation.ngoma.users.controllers

import ai.tambo.foundation.ngoma.users.models.User
import ai.tambo.foundation.ngoma.users.utils.AuthSession
import ai.tambo.foundation.ngoma.users.utils.UserStatusHelper
import ai.tambo.foundation.ngoma.users.utils.now
import ai.tambo.tmodeler.field.operation.like
import ai.tambo.tmodeler.field.operation.unaryPlus
import ai.tambo.tmodeler.ms.ext.filter
import ai.tambo.tmodeler.ms.ext.lazy
import ai.tambo.tmodeler.scheduler.TmsScope

object UserController {

    context(_: TmsScope)
    fun getProfile(): Profile? {
        val user = AuthSession.currentUser() ?: return null
        val login = AuthSession.loginOf(user) ?: return null
        return Profile(user._id_, user.lastName_, user.firstName_, login.email_, user.phone_, user.bio_, user.createdAt_.toString())
    }

    context(_: TmsScope)
    fun updateProfile(last: String, first: String, phone: String? = null, bio: String? = null): ActionResult {
        val user = AuthSession.currentUser() ?: return ActionResult.NotSignedIn
        if (last.isBlank() || first.isBlank()) return ActionResult.InvalidInput
        user.lastName_  = last.trim()
        user.firstName_ = first.trim()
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
        val u = User.tms.lambda
        return User.tms.with(u).lazy()
            .filter((u.lastName like p) or (u.firstName like p))
            .order(+u.lastName)
            .sub(limit, offset)
            .build()
            .filter { UserStatusHelper.isUserActive(it) }
            .map { UserSummary(it._id_, "${it.firstName_} ${it.lastName_}", it.bio_) }
    }
}
