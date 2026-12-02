package ai.tambo.foundation.ngoma.users.models

import ai.tambo.tmodeler.field.advanced.TimeField
import ai.tambo.tmodeler.field.common.TextField
import ai.tambo.tmodeler.model.TMignore
import ai.tambo.tmodeler.model.TModel
import ai.tambo.tmodeler.ms.Tms

// Champs de SocialUser (id, name, bio, joinedAt) et de l'inscription (fullName, phone) côté Flutter
class User : TModel<User>() {

    // État du compte, rangé en texte (son nom) : TModeler 1.0.1 ne met pas de guillemets à une énumération dans un filtre
    enum class Status {
        ACTIVE,
        BLOCKED,   // prévu pour plus tard : aucun écran ne bloque encore un compte
        DELETED;   // définitif : la ligne reste pour que ses messages gardent leur auteur

        // Un compte supprimé ne change plus d'état
        fun canChangeTo(next: Status): Boolean = this != DELETED && next != this

        companion object {
            // Un texte inconnu compte comme bloqué, pour ne jamais ouvrir l'accès par erreur
            fun fromText(text: String): Status = entries.firstOrNull { it.name == text } ?: BLOCKED
        }
    }

    var name      = TextField().default("")   // « Nom complet » saisi à l'inscription
    var bio       = TextField().default("")
    var phone     = TextField().default("")   // sert aussi d'identifiant de connexion
    var status    = TextField().default(Status.ACTIVE.name)   // à lire avec user.accountStatus
    var statusAt  = TimeField().nullable()    // date du dernier changement d'état (ex. date de suppression)
    var joinedAt  = TimeField()
    var updatedAt = TimeField().nullable()

    @TMignore var name_      by name
    @TMignore var bio_       by bio
    @TMignore var phone_     by phone
    @TMignore var status_    by status
    @TMignore var statusAt_  by statusAt
    @TMignore var joinedAt_  by joinedAt
    @TMignore var updatedAt_ by updatedAt

    companion object {
        val tms by lazy { Tms(User::class) }
    }
}
