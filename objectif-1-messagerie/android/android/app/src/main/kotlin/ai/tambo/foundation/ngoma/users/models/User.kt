package ai.tambo.foundation.ngoma.users.models

import ai.tambo.tmodeler.field.advanced.TimeField
import ai.tambo.tmodeler.field.common.TextField
import ai.tambo.tmodeler.model.TMignore
import ai.tambo.tmodeler.model.TModel
import ai.tambo.tmodeler.ms.Tms

// Champs de SocialUser (id, name, bio, joinedAt) et de l'inscription (fullName, phone) côté Flutter
class User : TModel<User>() {

    var name      = TextField().default("")   // « Nom complet » saisi à l'inscription
    var bio       = TextField().default("")
    var phone     = TextField().default("")   // sert aussi d'identifiant de connexion
    var joinedAt  = TimeField()
    var updatedAt = TimeField().nullable()
    var deletedAt = TimeField().nullable()    // rempli = compte supprimé

    @TMignore var name_      by name
    @TMignore var bio_       by bio
    @TMignore var phone_     by phone
    @TMignore var joinedAt_  by joinedAt
    @TMignore var updatedAt_ by updatedAt
    @TMignore var deletedAt_ by deletedAt

    companion object {
        val tms by lazy { Tms(User::class) }
    }
}
