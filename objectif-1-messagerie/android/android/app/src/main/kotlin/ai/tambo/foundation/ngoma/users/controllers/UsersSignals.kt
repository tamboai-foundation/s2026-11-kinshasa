package ai.tambo.foundation.ngoma.users.controllers

/**
 * Signaux envoyés à Flutter après une écriture dans l'annuaire utilisateurs.
 * Même principe que SocialSignals : le signal dit « quelque chose a changé »,
 * l'interface relit ensuite les données locales.
 */
object UsersSignals {
    const val DIRECTORY = "users"

    fun profile(userId: Long) = "profile:$userId"

    @Volatile
    var listener: ((String) -> Unit)? = null

    fun emit(signal: String) {
        listener?.invoke(signal)
    }
}
