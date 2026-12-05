package ai.tambo.foundation.ngoma.users.controllers

import ai.tambo.foundation.ngoma.users.models.User
import ai.tambo.foundation.ngoma.users.models.UserStatus
import ai.tambo.foundation.ngoma.users.utils.AuthSession
import ai.tambo.foundation.ngoma.users.utils.UserStatusHelper
import ai.tambo.foundation.ngoma.users.utils.now
import ai.tambo.tmodeler.field.operation.*
import ai.tambo.tmodeler.ms.ext.*
import ai.tambo.tmodeler.scheduler.TmsScope
import kotlinx.datetime.LocalDateTime

/**
 * Annuaire des utilisateurs exposé à l'interface sociale (module 1 côté Dart).
 *
 * `UserController` sert à l'authentification et à la recherche ; ce contrôleur
 * fournit la vue « profil public » dont les écrans Fil / Personnes / Profil ont
 * besoin : nom affichable, description et date d'inscription. Il est en lecture
 * seule, sauf [updateMyProfile] qui modifie le compte connecté.
 */
data class SocialProfile(
    val userId: Long,
    val name: String,
    val bio: String,
    val joinedAt: LocalDateTime?,
)

object ProfileDirectoryController {

    private const val MAX_LIMIT = 100

    /** Profil du compte connecté, ou null pour un invité. */
    context(_: TmsScope)
    fun me(): SocialProfile? = AuthSession.currentUser()?.let { dto(it) }

    /** Profil public d'un utilisateur actif. */
    context(_: TmsScope)
    fun profile(userId: Long): SocialProfile? {
        val user = userById(userId) ?: return null
        if (!UserStatusHelper.isUserActive(user)) return null
        return dto(user)
    }

    /**
     * Utilisateurs actifs, triés par nom. [query] filtre sur le nom et la
     * description (recherche insensible à la casse via `like`).
     *
     * Le filtre de statut reste dans la requête : on exclut les utilisateurs
     * dont le statut est explicitement différent d'ACTIVE. Un utilisateur sans
     * ligne de statut est actif (même règle que [UserStatusHelper]).
     */
    context(_: TmsScope)
    fun list(query: String = "", limit: Int = 50): List<SocialProfile> {
        val q = query.trim()
        val p = if (q.isEmpty()) "%" else "%$q%"

        val s = UserStatus.tms.lambda
        val inactive = UserStatus.tms.with(s).lazy()
            .filter(s.status ne UserStatus.ACTIVE)
            .build()
            .mapNotNull { if (it.user.available()) localId(it.user_) else null }

        val u = User.tms.lambda
        var condition = (u.lastName like p) or (u.firstName like p) or (u.bio like p)
        if (inactive.isNotEmpty()) condition = condition and (u._id outOf inactive)

        return User.tms.with(u).lazy()
            .filter(condition)
            .order(+u.firstName)
            .sub(limit.coerceIn(1, MAX_LIMIT), 0)
            .build()
            .map { dto(it) }
    }

    /**
     * Met à jour le nom affiché et la description du compte connecté.
     * [name] est un nom complet : le premier mot devient le prénom, le reste
     * le nom de famille (un nom d'un seul mot est accepté).
     */
    context(_: TmsScope)
    fun updateMyProfile(name: String, bio: String?): SocialProfile? {
        val user = AuthSession.currentUser() ?: return null
        val parts = name.trim().split(WHITESPACE, limit = 2)
        val first = parts.firstOrNull().orEmpty().trim()
        if (first.isEmpty()) return null
        val last = parts.getOrNull(1).orEmpty().trim()

        user.firstName_ = first
        user.lastName_ = last
        if (bio != null) user.bio_ = bio.trim()
        user.updatedAt_ = now()
        user.update()

        UsersSignals.emit(UsersSignals.profile(localId(user)))
        return dto(user)
    }

    // ─── Outils ─────────────────────────────────────────────────────────────

    context(_: TmsScope)
    private fun userById(id: Long): User? {
        val u = User.tms.lambda
        return User.tms.with(u).lazy()
            .filter(u._id eq id)
            .sub(1, 0)
            .build()
            .toList()
            .firstOrNull()
    }

    private fun dto(user: User): SocialProfile = SocialProfile(
        userId = localId(user),
        name = "${user.firstName_} ${user.lastName_}".trim(),
        bio = user.bio_,
        joinedAt = orNull { user.createdAt_ },
    )

    private fun localId(user: User): Long = (user._id_ as Number?)?.toLong() ?: 0L

    /** Lecture d'un champ nullable TModeler : une valeur absente lève une NPE. */
    private inline fun <T> orNull(read: () -> T?): T? =
        try {
            read()
        } catch (e: NullPointerException) {
            null
        }

    private val WHITESPACE = Regex("\\s+")
}
