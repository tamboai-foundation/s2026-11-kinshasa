package ai.tambo.foundation.ngoma.users.models

import ai.tambo.tmodeler.field.advanced.ModelField
import ai.tambo.tmodeler.field.common.TextField
import ai.tambo.tmodeler.model.TMignore
import ai.tambo.tmodeler.model.TModel
import ai.tambo.tmodeler.ms.Tms

class Credential : TModel<Credential>() {

    var email        = TextField().default("").unique().notNull()
    var passwordHash = TextField().default("").notNull()
    var user         = ModelField(User::class).unique()   // un seul identifiant par utilisateur

    @TMignore
    var email_        by email
    @TMignore
    var passwordHash_ by passwordHash
    @TMignore
    var user_         by user

    companion object{
        val tms by lazy { Tms(Credential::class) }
    }

}
