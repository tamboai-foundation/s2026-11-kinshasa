package ai.tambo.foundation.ngoma.media

import java.io.File

/**
 * Dossier local des médias (photos, vidéos) de l'application.
 *
 * TModeler 1.0.1 expose `TModeler.mediaAbsolute()`, mais cette méthode dépend
 * d'un `TModelerListener` interne qui n'est jamais branché : elle lève une
 * NullPointerException. On fournit donc le dossier nous-mêmes et on le
 * transmet à `FileField.localDir(...)` pour que le chemin stocké en base
 * soit relatif au dossier média et redevienne absolu à la lecture.
 */
object MediaStorage {
    /** Chemin absolu, renseigné au démarrage avant toute création de modèle. */
    @Volatile
    var directory: String = ""

    /** Crée le dossier si nécessaire et le renvoie. */
    fun ensureDirectory(): File? {
        val path = directory
        if (path.isBlank()) return null
        val dir = File(path)
        if (!dir.exists() && !dir.mkdirs()) return null
        return dir
    }
}
