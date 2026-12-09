package ai.tambo.foundation.ngoma.users.controllers

import ai.tambo.foundation.ngoma.users.models.User
import ai.tambo.foundation.ngoma.users.utils.AuthSession
import ai.tambo.foundation.ngoma.users.utils.isDeleted
import ai.tambo.foundation.ngoma.users.utils.isValidPhone
import ai.tambo.foundation.ngoma.users.utils.normalizePhone
import ai.tambo.foundation.ngoma.users.utils.now
import ai.tambo.foundation.ngoma.users.utils.phoneVariants
import ai.tambo.tmodeler.field.operation.*
import ai.tambo.tmodeler.ms.ext.*
import ai.tambo.tmodeler.scheduler.TmsScope

object UserController {

    // Nom affiché pour un compte supprimé, comme dans la messagerie
    private const val DELETED_NAME = "Compte supprimé"

    context(_: TmsScope)
    fun getProfile(): Profile? {
        val user = AuthSession.currentUser() ?: return null
        val login = AuthSession.loginOf(user) ?: return null
        return Profile(user._id_, user.name_, login.email_, user.phone_, user.bio_, user.joinedAt_.toString())
    }

    // Le compte connecté pour l'annuaire ; null pour un invité
    context(_: TmsScope)
    fun me(): UserSummary? = AuthSession.currentUser()?.let { summary(it) }

    // Profil public d'un utilisateur, même supprimé (ses publications gardent leur auteur) ; null s'il n'existe pas
    context(_: TmsScope)
    fun publicProfile(userId: Long): UserSummary? {
        val u = User.tms.lambda
        val user = User.tms.with(u).lazy().filter(u._id eq userId).sub(1, 0).build().toList().firstOrNull()
        return user?.let { summary(it) }
    }

    // Comme UsersBridge.updateMyProfile({name, bio}) : null = inchangé ; le téléphone vient du contrat du compte
    context(_: TmsScope)
    fun updateProfile(name: String? = null, bio: String? = null, phone: String? = null): ActionResult {
        val user = AuthSession.currentUser() ?: return ActionResult.NotSignedIn
        if (name != null && name.isBlank()) return ActionResult.InvalidInput
        val tel = when {
            phone == null -> null
            phone.isBlank() -> ""
            isValidPhone(phone) -> normalizePhone(phone)
            else -> return ActionResult.InvalidPhone
        }
        if (!tel.isNullOrEmpty() && usersWithPhone(tel, 3).any { it._id_ != user._id_ }) return ActionResult.PhoneAlreadyUsed

        if (name != null) user.name_ = name.trim()
        if (bio != null) user.bio_ = bio.trim()
        if (tel != null) user.phone_ = tel
        user.updatedAt_ = now()
        user.update()
        UsersSignals.emit(UsersSignals.profile(user._id_))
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
            .map { summary(it) }
    }

    // Les comptes qui ont déjà ce numéro, même écrit autrement (voir phoneVariants) ; filtre dans la requête
    context(_: TmsScope)
    fun usersWithPhone(tel: String, max: Int = 2): List<User> {
        val variants = phoneVariants(tel)
        val u = User.tms.lambda
        val conditions = variants.exact.map { u.phone eq it } + variants.patterns.map { u.phone like it }
        if (conditions.isEmpty()) return emptyList()
        return User.tms.with(u).lazy().filter(conditions.reduce { a, b -> a or b }).sub(max, 0).build().toList()
    }

    private fun summary(user: User): UserSummary =
        if (user.isDeleted()) UserSummary(user._id_, DELETED_NAME, "")
        else UserSummary(user._id_, user.name_, user.bio_, user.joinedAt_)
}
