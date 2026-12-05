package ai.tambo.foundation.ngoma.users.models

import ai.tambo.tmodeler.field.advanced.ModelField
import ai.tambo.tmodeler.field.advanced.TimeField
import ai.tambo.tmodeler.field.common.TextField
import ai.tambo.tmodeler.model.TMignore
import ai.tambo.tmodeler.model.TModel
import ai.tambo.tmodeler.ms.Tms

// Un changement d'état d'un compte : changeStatus ajoute une ligne à chaque changement et ne la modifie jamais
class UserStatusChange : TModel<UserStatusChange>() {

    var user      = ModelField(User::class)
    var status    = TextField().default("")   // le nouvel état (nom d'un User.Status)
    var changedAt = TimeField()

    @TMignore var user_      by user
    @TMignore var status_    by status
    @TMignore var changedAt_ by changedAt

    companion object {
        val tms by lazy { Tms(UserStatusChange::class) }
    }
}
