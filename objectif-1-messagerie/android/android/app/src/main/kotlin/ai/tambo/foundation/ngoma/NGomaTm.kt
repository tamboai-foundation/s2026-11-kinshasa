package ai.tambo.foundation.ngoma

import ai.tambo.foundation.ngoma.media.MediaStorage
import ai.tambo.foundation.ngoma.media.models.Media
import ai.tambo.foundation.ngoma.messaging.models.Conversation
import ai.tambo.foundation.ngoma.messaging.models.Message
import ai.tambo.foundation.ngoma.messaging.models.Participant
import ai.tambo.foundation.ngoma.users.models.Credential
import ai.tambo.foundation.ngoma.users.models.Session
import ai.tambo.foundation.ngoma.users.models.User
import ai.tambo.foundation.ngoma.users.models.UserStatusChange
import ai.tambo.foundation.ngoma.social.models.Comment
import ai.tambo.foundation.ngoma.social.models.CommentLike
import ai.tambo.foundation.ngoma.social.models.Post
import ai.tambo.foundation.ngoma.social.models.PostLike
import ai.tambo.tmodeler.db.Tcontext
import ai.tambo.tmodeler.db.Tdb
import ai.tambo.tmodeler.modeler.TModeler
import android.app.Application

/**
 * TModeler initialisation (Maven Central: co.tamboai:TModeler).
 * Local SQLite only: the UI currently talks to mocks (see README.md).
 */
object NGomaTm {
    /** Increment to restart every device from an empty database. */
    const val DB_VERSION = 9

    private var started = false

    @Synchronized
    fun start(app: Application) {
        if (started) return
        started = true

        // Doit précéder toute création de modèle : Media.file y fait référence.
        MediaStorage.directory = java.io.File(app.filesDir, "media").absolutePath

        TModeler
            .start()
            .connect(
                Tdb.Builder()
                    .type(Tdb.Type.SQLITE)
                    .context(Tcontext(app))
                    .dbDir("db/")
                    .dbName("ngoma-$DB_VERSION")
                    .mediaDir("media/")
                    // Module 1 · Gestion des utilisateurs
                    .accept(User().clazz().getPackage())
                    // Socle commun · Médias
                    .accept(Media().clazz().getPackage())
                    // Module 2 · Conversations et messages
                    .accept(Conversation().clazz().getPackage())
                    // Module 3 · Publications et interactions
                    .accept(Post().clazz().getPackage())
                    .start()!!
            )

        // Module 1 · Gestion des utilisateurs
        User.tms.commit()
        Credential.tms.commit()
        Session.tms.commit()
        UserStatusChange.tms.commit()
        // Socle commun · Médias
        Media.tms.commit()
        // Module 2 · Conversations et messages (Participant pointe vers Message : Message d'abord)
        Conversation.tms.commit()
        Message.tms.commit()
        Participant.tms.commit()
        // Module 3 · Publications et interactions (les j'aime pointent vers Post et Comment : eux d'abord)
        Post.tms.commit()
        Comment.tms.commit()
        PostLike.tms.commit()
        CommentLike.tms.commit()
    }
}
