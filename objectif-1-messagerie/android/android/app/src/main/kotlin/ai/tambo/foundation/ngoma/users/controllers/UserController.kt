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
import ai.tambo.tmodeler.ms.ext.update
import ai.tambo.tmodeler.scheduler.TmsScope

/**
 * Contrôleur pour la consultation et la mise à jour des profils utilisateurs,
 * ainsi que la recherche dans l'annuaire.
 */
object UserController {

    /** Libellé générique affiché pour les comptes d'utilisateurs supprimés. */
    private const val DELETED_NAME = "Compte supprimé"

    /**
     * Récupère le profil privé et complet de l'utilisateur actuellement connecté.
     *
     * @return Le [Profile] de l'utilisateur connecté ou `null` si non connecté.
     */
    context(_: TmsScope)
    fun getProfile(): Profile? {
        val user = AuthSession.currentUser() ?: return null
        val login = AuthSession.loginOf(user) ?: return null
        return Profile(user._id_, user.name_, login.email_, user.phone_, user.bio_, user.joinedAt_.toString())
    }

    /**
     * Obtenir le résumé public de l'utilisateur connecté pour l'annuaire.
     *
     * @return [UserSummary] de l'utilisateur connecté ou `null` si invité.
     */
    context(_: TmsScope)
    fun me(): UserSummary? = AuthSession.currentUser()?.let { summary(it) }

    /**
     * Récupère le profil résumé d'un utilisateur par son ID.
     *
     * @param userId Identifiant unique de l'utilisateur.
     * @return [UserSummary] public de l'utilisateur ou `null` s'il n'existe pas.
     */
    context(_: TmsScope)
    fun publicProfile(userId: Long): UserSummary? {
        val u = User.tms.lambda
        val user = User.tms.with(u).lazy().filter(u._id eq userId).sub(1, 0).build().toList().firstOrNull()
        return user?.let { summary(it) }
    }

    /**
     * Valide et normalise le numéro de téléphone pour la mise à jour du profil.
     *
     * @param phone Le numéro saisi ou `null` s'il ne change pas.
     * @param currentUserId L'ID de l'utilisateur connecté pour exclure son propre numéro du contrôle d'unicité.
     * @return Un [Pair] avec l'erreur [ActionResult] si invalide/pris, et la version normalisée de `phone`.
     */
    context(_: TmsScope)
    private fun validatePhoneForUpdate(phone: String?, currentUserId: Long): Pair<ActionResult?, String?> {
        val tel = when {
            phone == null -> return null to null
            phone.isBlank() -> ""
            isValidPhone(phone) -> normalizePhone(phone)
            else -> return ActionResult.InvalidPhone to null
        }
        if (tel.isNotEmpty() && usersWithPhone(tel, 3).any { it._id_ != currentUserId }) {
            return ActionResult.PhoneAlreadyUsed to null
        }
        return null to tel
    }

    /**
     * Met à jour les informations du profil de l'utilisateur actuellement connecté.
     *
     * @param name Nouveau nom d'affichage (facultatif).
     * @param bio Nouvelle biographie (facultatif).
     * @param phone Nouveau numéro de téléphone (facultatif).
     * @return [ActionResult.Success] si modifié avec succès, sinon le motif de rejet.
     */
    context(_: TmsScope)
    fun updateProfile(name: String? = null, bio: String? = null, phone: String? = null): ActionResult {
        val user = AuthSession.currentUser() ?: return ActionResult.NotSignedIn
        if (name != null && name.isBlank()) return ActionResult.InvalidInput

        val (phoneError, tel) = validatePhoneForUpdate(phone, user._id_)
        if (phoneError != null) return phoneError

        if (name != null) user.name_ = name.trim()
        if (bio != null) user.bio_ = bio.trim()
        if (tel != null) user.phone_ = tel

        user.updatedAt_ = now()
        User.tms.update(user)
        UsersSignals.emit(UsersSignals.profile(user._id_))
        return ActionResult.Success
    }

    /**
     * Effectue une recherche d'utilisateurs actifs par nom ou par biographie.
     *
     * @param query Termes recherchés.
     * @param limit Limite d'éléments retournés (par défaut 20).
     * @param offset Offset de pagination (par défaut 0).
     * @param excludeUserId Optionnel : identifiant utilisateur à masquer de la liste de recherche.
     * @return Liste de résumés d'utilisateurs [UserSummary].
     */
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

    /**
     * Recherche les comptes enregistrés correspondant à un numéro de téléphone ou l'une de ses variantes.
     *
     * @param tel Numéro de téléphone brut ou normalisé.
     * @param max Nombre maximal de résultats (par défaut 2).
     * @return Liste des [User] correspondants.
     */
    context(_: TmsScope)
    fun usersWithPhone(tel: String, max: Int = 2): List<User> {
        val variants = phoneVariants(tel)
        val u = User.tms.lambda
        val conditions = variants.exact.map { u.phone eq it } + variants.patterns.map { u.phone like it }
        if (conditions.isEmpty()) return emptyList()
        return User.tms.with(u).lazy().filter(conditions.reduce { a, b -> a or b }).sub(max, 0).build().toList()
    }

    /**
     * Construit une représentation [UserSummary] à partir d'un objet [User].
     *
     * @param user L'entité utilisateur.
     * @return Le résumé correspondant (avec masque d'anonymisation si supprimé).
     */
    private fun summary(user: User): UserSummary =
        if (user.isDeleted()) UserSummary(user._id_, DELETED_NAME, "")
        else UserSummary(user._id_, user.name_, user.bio_, user.joinedAt_)
}
