package ai.tambo.foundation.ngoma.users.controllers

import ai.tambo.foundation.ngoma.users.models.User
import ai.tambo.foundation.ngoma.users.utils.AuthSession
import ai.tambo.foundation.ngoma.users.utils.isActive
import ai.tambo.foundation.ngoma.users.utils.isDeleted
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

    /** Nom affiché à la place du nom d'un compte supprimé, comme en messagerie. */
    const val DELETED_NAME = "Compte supprimé"

    /** Profil du compte connecté, ou null pour un invité. */
    context(_: TmsScope)
    fun me(): SocialProfile? = AuthSession.currentUser()?.let { dto(it) }

    /** Profil public d'un utilisateur actif. */
    context(_: TmsScope)
    fun profile(userId: Long): SocialProfile? {
        val user = userById(userId) ?: return null
        if (!user.isActive()) return null
        return dto(user)
    }

    /**
     * Nom affichable d'un auteur, même supprimé : un compte effacé garde une
     * trace lisible (« Compte supprimé ») au lieu d'un profil introuvable.
     * Null si l'utilisateur n'existe pas du tout.
     */
    context(_: TmsScope)
    fun displayName(userId: Long): String? {
        val user = userById(userId) ?: return null
        return if (user.isDeleted()) DELETED_NAME else user.name_
    }

    /**
     * Utilisateurs actifs, triés par nom. [query] filtre sur le nom et la
     * description (recherche insensible à la casse via `like`).
     *
     * Le statut est comparé dans la requête : `User.status` porte le nom de
     * l'état (`User.Status.ACTIVE.name`).
     */
    context(_: TmsScope)
    fun list(query: String = "", limit: Int = 50): List<SocialProfile> {
        val q = query.trim()
        val p = "%$q%"
        val u = User.tms.lambda
        val condition = ((u.name like p) or (u.bio like p)) and (u.status eq User.Status.ACTIVE.name)
        return User.tms.with(u).lazy()
            .filter(condition)
            .order(+u.name)
            .sub(limit.coerceIn(1, MAX_LIMIT), 0)
            .build()
            .map { dto(it) }
    }

    /**
     * Met à jour le nom affiché et la description du compte connecté.
     * Le nom complet est écrit tel quel dans `User.name`.
     */
    context(_: TmsScope)
    fun updateMyProfile(name: String, bio: String?): SocialProfile? {
        val user = AuthSession.currentUser() ?: return null
        if (name.isBlank()) return null

        user.name_ = name.trim()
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
        name = user.name_,
        bio = user.bio_,
        joinedAt = user.joinedAt_,
    )

    private fun localId(user: User): Long = (user._id_ as Number?)?.toLong() ?: 0L
}
