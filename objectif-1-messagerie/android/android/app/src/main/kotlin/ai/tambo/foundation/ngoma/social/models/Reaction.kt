package ai.tambo.foundation.ngoma.social.models

import ai.tambo.foundation.ngoma.users.models.User
import ai.tambo.tmodeler.field.advanced.ModelField
import ai.tambo.tmodeler.field.advanced.TimeField
import ai.tambo.tmodeler.model.TMignore
import ai.tambo.tmodeler.model.TModel
import ai.tambo.tmodeler.ms.Tms

// Un j'aime sur une publication ou sur un commentaire : un seul des deux liens est rempli, et un seul j'aime par personne (vérifié dans le code)
class Reaction : TModel<Reaction>() {

    var user = ModelField(User::class)
    var post = ModelField(Post::class).nullable()         // rempli pour un j'aime sur une publication
    var comment = ModelField(Comment::class).nullable()   // rempli pour un j'aime sur un commentaire
    var createdAt = TimeField()

    @TMignore var user_ by user
    @TMignore var post_ by post
    @TMignore var comment_ by comment
    @TMignore var createdAt_ by createdAt

    /** Vérifie qu'exactement l'un des deux liens (post ou comment) est renseigné. */
    fun isValid(): Boolean {
        val hasPost = post.available()
        val hasComment = comment.available()
        return hasPost xor hasComment
    }

    companion object {
        val tms by lazy { Tms(Reaction::class) }
    }
}
