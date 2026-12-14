package ai.tambo.foundation.ngoma.social.controllers

/**
 * Erreurs métier du module 3 (publications, réactions, commentaires).
 * Le bridge Flutter les renvoie telles quelles via result.error(code, message, null).
 */
class SocialException(val code: String, message: String) : Exception(message) {
    companion object {
        /** Personne n'est connecté, ou le compte n'est pas actif. */
        const val NOT_AUTHENTICATED = "SOCIAL_NOT_AUTHENTICATED"

        const val POST_NOT_FOUND = "SOCIAL_POST_NOT_FOUND"
        const val COMMENT_NOT_FOUND = "SOCIAL_COMMENT_NOT_FOUND"

        /** Légende vide sans média, texte vide, contenu trop long, réponse invalide… */
        const val INVALID_INPUT = "SOCIAL_INVALID_INPUT"

        /** Modification / suppression par quelqu'un d'autre que l'auteur. */
        const val ACTION_NOT_ALLOWED = "SOCIAL_ACTION_NOT_ALLOWED"

        const val MEDIA_NOT_FOUND = "SOCIAL_MEDIA_NOT_FOUND"
        const val INVALID_MEDIA = "SOCIAL_INVALID_MEDIA"

        /** Argument obligatoire manquant dans l'appel du canal. */
        const val INVALID_ARGS = "SOCIAL_INVALID_ARGS"
    }
}
