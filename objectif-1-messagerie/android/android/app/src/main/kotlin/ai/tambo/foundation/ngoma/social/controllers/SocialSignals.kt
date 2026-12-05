package ai.tambo.foundation.ngoma.social.controllers

/**
 * Signaux envoyés à Flutter après une écriture dans le module social.
 * Même principe que MessagingSignals : le signal dit « quelque chose a changé »,
 * l'écran relit ensuite les données locales.
 */
object SocialSignals {
    const val FEED = "feed"

    fun post(postId: Long) = "post:$postId"
    fun comments(postId: Long) = "comments:$postId"
    fun profile(userId: Long) = "profile:$userId"

    @Volatile
    var listener: ((String) -> Unit)? = null

    fun emit(signal: String) {
        listener?.invoke(signal)
    }
}
