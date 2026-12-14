package ai.tambo.foundation.ngoma.social.controllers

import ai.tambo.foundation.ngoma.media.MediaStorage
import ai.tambo.foundation.ngoma.media.models.Media
import ai.tambo.foundation.ngoma.social.models.Comment
import ai.tambo.foundation.ngoma.social.models.CommentLike
import ai.tambo.foundation.ngoma.social.models.Post
import ai.tambo.foundation.ngoma.social.models.PostLike
import ai.tambo.foundation.ngoma.users.models.User
import ai.tambo.foundation.ngoma.users.utils.AuthSession
import ai.tambo.foundation.ngoma.users.utils.isDeleted
import ai.tambo.tmodeler.field.media.utils.TFile
import ai.tambo.tmodeler.field.operation.*
import ai.tambo.tmodeler.model.TModel
import ai.tambo.tmodeler.ms.ext.*
import ai.tambo.tmodeler.ms.ext.save
import ai.tambo.tmodeler.scheduler.TmsScope
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.datetime.Clock
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import java.util.UUID

/**
 * Logique métier du module 3 : publications, réactions (likes) et commentaires.
 *
 * Toutes les fonctions qui touchent la base sont déclarées avec `context(TmsScope)` :
 * elles doivent être appelées depuis `TGate.data { ... }` (voir SocialMethodChannel).
 *
 * Règles principales :
 * - un invité peut lire, mais pas écrire ;
 * - seul l'auteur modifie/supprime sa publication ou son commentaire ;
 * - une publication supprimée est soft-deleted et masquée du fil ;
 * - un commentaire supprimé reste en base (placeholder « Commentaire supprimé »
 *   quand il a encore des réponses visibles) ;
 * - un like est unique par (publication, utilisateur) et par (commentaire, utilisateur) :
 *   TModeler 1.0.1 ne propose pas d'unicité composite, on la garantit ici.
 */
object SocialController {

    const val FEED_PAGE = 20
    const val MAX_PAGE = 50

    /**
     * Taille d'une lecture de commentaires. Ce n'est pas une pagination d'écran :
     * [comments] renvoie toujours la liste complète, mais par tranches, pour ne
     * jamais envoyer une requête géante (règle TModeler §23.2).
     */
    const val COMMENT_PAGE = 50
    const val MAX_CAPTION = 2200
    const val MAX_COMMENT = 1000

    /** 100 Mo : une vidéo de galerie dépasse souvent les 25 Mo d'origine. */
    private const val MAX_MEDIA_BYTES = 100L * 1024L * 1024L

    // Plus grand côté d'une photo HEIF décodée : 50 Mpx en entier prendraient ~200 Mo, on réduit dès le décodage
    private const val MAX_DECODE_SIDE = 2048

    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif")
    private val HEIF_EXTENSIONS = setOf("heic", "heif")
    private val VIDEO_EXTENSIONS = setOf("mp4", "mov", "m4v", "mkv", "webm", "avi", "3gp", "3g2")

    // ─── Fil d'actualité ────────────────────────────────────────────────────

    /**
     * Fil « Pour vous » : publications non supprimées, la plus récente d'abord.
     * [excludeAuthorId] (l'utilisateur connecté) est exclu par la requête elle-même :
     * règle TModeler §23.2, tout filtre et toute page sont faits par TModeler, jamais
     * après chargement. Les publications de l'auteur concerné se lisent via [userPosts].
     */
    context(_: TmsScope)
    fun feed(
        offset: Int = 0,
        limit: Int = FEED_PAGE,
        excludeAuthorId: Long? = null,
    ): List<Map<String, Any?>> {
        val p = Post.tms.lambda
        val excluded = excludeAuthorId?.let { userById(it) }
        var visible = Post.tms.with(p).lazy().filter(p.deletedAt eq null)
        if (excluded != null) visible = visible.filter(p.author ne excluded)
        // Compte supprimé : ses publications quittent le fil. On les retire au
        // lieu de les laisser visibles avec des réactions seulement bloquées.
        // Une condition `ne` par compte supprimé, dans UNE seule requête. La
        // liste ne contient que les comptes supprimés (pas toute la table) :
        // c'est elle qui rend le coût indépendant du nombre d'utilisateurs.
        // `filter(p.author into deleted)` a été essayé : TModeler 1.0.1 ne
        // l'applique pas sur cette relation, le fil montrait encore Amina.
        for (author in deletedAuthors()) visible = visible.filter(p.author ne author)
        val posts = visible
            .order(-p._id)
            .sub(limit.coerceIn(1, MAX_PAGE), offset.coerceAtLeast(0))
            .build()
            .toList()
        val likes = likesByPost(posts)
        val counts = commentCounts(posts)
        return posts.map { postDto(it, likes[localId(it)].orEmpty(), counts[localId(it)] ?: 0) }
    }

    /** Publications d'un utilisateur, la plus récente d'abord. */
    context(_: TmsScope)
    fun userPosts(userId: Long, offset: Int = 0, limit: Int = FEED_PAGE): List<Map<String, Any?>> {
        val author = userById(userId) ?: return emptyList()
        // Profil d'un compte supprimé : plus aucune publication à montrer.
        if (author.isDeleted()) return emptyList()
        val p = Post.tms.lambda
        val posts = Post.tms.with(p).lazy()
            .filter((p.author eq author) and (p.deletedAt eq null))
            .order(-p._id)
            .sub(limit.coerceIn(1, MAX_PAGE), offset.coerceAtLeast(0))
            .build()
            .toList()
        val likes = likesByPost(posts)
        val counts = commentCounts(posts)
        return posts.map { postDto(it, likes[localId(it)].orEmpty(), counts[localId(it)] ?: 0) }
    }

    // ─── Publications ───────────────────────────────────────────────────────

    /**
     * Publie une légende et/ou un média.
     * Le média est copié dans le dossier média de l'application puis sauvegardé
     * AVANT la publication (règle TModeler : un média non sauvegardé ne part jamais).
     */
    context(_: TmsScope)
    fun publish(caption: String, mediaPath: String?): Map<String, Any?> {
        val me = me()
        val text = caption.trim()
        val path = mediaPath?.trim().orEmpty()
        if (text.isEmpty() && path.isEmpty()) {
            throw SocialException(SocialException.INVALID_INPUT, "Légende ou média requis")
        }
        if (text.length > MAX_CAPTION) {
            throw SocialException(SocialException.INVALID_INPUT, "Légende trop longue")
        }

        val media = if (path.isNotEmpty()) saveMedia(path, me) else null
        val post = Post().apply {
            author_ = me
            caption_ = text
            createdAt_ = now()
        }
        if (media != null) post.media_ = media
        Post.tms.save(post)

        SocialSignals.emit(SocialSignals.FEED)
        SocialSignals.emit(SocialSignals.profile(localId(me)))
        return postDto(post, emptyList(), 0)
    }

    /** Seul l'auteur modifie sa publication. Une publication vide sans média est refusée. */
    context(_: TmsScope)
    fun editPost(postId: Long, caption: String): Map<String, Any?> {
        val me = me()
        val post = livePost(postId)
        if (authorId(post) != localId(me)) {
            throw SocialException(SocialException.ACTION_NOT_ALLOWED, "Seul l'auteur modifie sa publication")
        }
        val text = caption.trim()
        if (text.length > MAX_CAPTION) {
            throw SocialException(SocialException.INVALID_INPUT, "Légende trop longue")
        }
        if (text.isEmpty() && !post.media.available()) {
            throw SocialException(SocialException.INVALID_INPUT, "Légende ou média requis")
        }

        post.caption_ = text
        post.updatedAt_ = now()
        Post.tms.update(post)

        SocialSignals.emit(SocialSignals.post(postId))
        SocialSignals.emit(SocialSignals.FEED)
        SocialSignals.emit(SocialSignals.profile(localId(me)))
        return postDto(post, likerIds(post), commentCount(post))
    }

    /**
     * Soft delete de la publication et de ses commentaires, puis suppression
     * physique des likes. Le média n'est pas supprimé : il peut être partagé.
     */
    context(_: TmsScope)
    fun removePost(postId: Long) {
        val me = me()
        val post = livePost(postId)
        if (authorId(post) != localId(me)) {
            throw SocialException(SocialException.ACTION_NOT_ALLOWED, "Seul l'auteur supprime sa publication")
        }

        val now = now()
        post.deletedAt_ = now
        post.caption_ = ""
        Post.tms.update(post)

        val c = Comment.tms.lambda
        val comments = Comment.tms.with(c).lazy()
            .filter((c.post eq post) and (c.deletedAt eq null))
            .build()
            .toList()
        for (comment in comments) {
            comment.deletedAt_ = now
            comment.text_ = ""
            Comment.tms.update(comment)
        }
        // Une seule requête pour les likes de tous les commentaires, au lieu
        // d'une requête par commentaire.
        deleteCommentLikes(comments)
        deletePostLikes(post)

        SocialSignals.emit(SocialSignals.FEED)
        SocialSignals.emit(SocialSignals.post(postId))
        SocialSignals.emit(SocialSignals.comments(postId))
        SocialSignals.emit(SocialSignals.profile(localId(me)))
    }

    // ─── Réactions aux publications ─────────────────────────────────────────

    /** Bascule le like de l'utilisateur connecté sur une publication. */
    context(_: TmsScope)
    fun toggleLike(postId: Long): Map<String, Any?> {
        val me = me()
        val post = livePost(postId)
        ensureAuthorActive(post, "réaction")
        val l = PostLike.tms.lambda
        val existing = PostLike.tms.with(l).lazy()
            .filter((l.post eq post) and (l.user eq me))
            .sub(1, 0)
            .build()
            .toList()
            .firstOrNull()

        if (existing != null) {
            PostLike.tms.delete(existing)
        } else {
            PostLike().apply {
                post_ = post
                user_ = me
                createdAt_ = now()
            }.also { PostLike.tms.save(it) }
        }

        // Pas de signal FEED : la réponse renvoie déjà la publication à jour et
        // un rechargement du fil (200 lignes + leurs likes) pour un j'aime est
        // disproportionné. Les autres écrans du fil sont prévenus par `post:X`.
        SocialSignals.emit(SocialSignals.post(postId))
        return postDto(post, likerIds(post), commentCount(post))
    }

    // ─── Commentaires ───────────────────────────────────────────────────────

    /**
     * Commentaires d'une publication, du plus ancien au plus récent.
     *
     * Le contrat ne change pas : l'écran reçoit la liste complète. La lecture
     * se fait par tranches de [COMMENT_PAGE] pour ne jamais demander toute la
     * table d'un coup (règle TModeler §23.2), et les likes ne sont chargés que
     * pour les commentaires réellement lus.
     */
    context(_: TmsScope)
    fun comments(postId: Long): List<Map<String, Any?>> {
        val post = postOrNull(postId)
            ?: throw SocialException(SocialException.POST_NOT_FOUND, "Publication introuvable")
        if (post.deletedAt.exists()) return emptyList()

        val c = Comment.tms.lambda
        val rows = ArrayList<Comment>()
        var offset = 0
        while (true) {
            val page = Comment.tms.with(c).lazy()
                .filter(c.post eq post)
                .order(+c._id)
                .sub(COMMENT_PAGE, offset)
                .build()
                .toList()
            rows += page
            if (page.size < COMMENT_PAGE) break
            offset += page.size
        }

        val likes = likesByComment(rows)
        return rows.map { commentDto(it, likes[localId(it)].orEmpty()) }
    }

    /**
     * Ajoute un commentaire ou une réponse.
     * Une réponse à une réponse est rattachée à la racine : l'interface ne gère
     * qu'un seul niveau de réponse.
     */
    context(_: TmsScope)
    fun addComment(postId: Long, text: String, parentId: Long?): Map<String, Any?> {
        val me = me()
        val post = livePost(postId)
        ensureAuthorActive(post, "commentaire")
        val body = validComment(text)

        val parent = parentId?.let { id ->
            val candidate = commentOf(id)
            if (postIdOf(candidate) != postId || candidate.deletedAt.exists()) {
                throw SocialException(SocialException.INVALID_INPUT, "Réponse invalide")
            }
            if (candidate.parent.available()) candidate.parent_ else candidate
        }

        val comment = Comment().apply {
            post_ = post
            author_ = me
            text_ = body
            createdAt_ = now()
        }
        if (parent != null) comment.parent_ = parent
        Comment.tms.save(comment)

        SocialSignals.emit(SocialSignals.comments(postId))
        SocialSignals.emit(SocialSignals.post(postId))
        return commentDto(comment, emptyList())
    }

    /** Seul l'auteur modifie son commentaire, s'il n'est pas supprimé. */
    context(_: TmsScope)
    fun editComment(commentId: Long, text: String): Map<String, Any?> {
        val me = me()
        val comment = commentOf(commentId)
        if (comment.deletedAt.exists()) {
            throw SocialException(SocialException.ACTION_NOT_ALLOWED, "Commentaire supprimé")
        }
        if (authorId(comment) != localId(me)) {
            throw SocialException(SocialException.ACTION_NOT_ALLOWED, "Seul l'auteur modifie son commentaire")
        }

        comment.text_ = validComment(text)
        comment.updatedAt_ = now()
        Comment.tms.update(comment)

        val postId = postIdOf(comment)
        SocialSignals.emit(SocialSignals.comments(postId))
        return commentDto(comment, likerIds(comment))
    }

    /**
     * Soft delete : le texte est vidé, la ligne reste pour conserver les réponses.
     * Les likes du commentaire sont supprimés.
     */
    context(_: TmsScope)
    fun removeComment(commentId: Long) {
        val me = me()
        val comment = commentOf(commentId)
        if (comment.deletedAt.exists()) {
            throw SocialException(SocialException.ACTION_NOT_ALLOWED, "Commentaire déjà supprimé")
        }
        if (authorId(comment) != localId(me)) {
            throw SocialException(SocialException.ACTION_NOT_ALLOWED, "Seul l'auteur supprime son commentaire")
        }

        comment.deletedAt_ = now()
        comment.text_ = ""
        Comment.tms.update(comment)
        deleteCommentLikes(comment)

        val postId = postIdOf(comment)
        SocialSignals.emit(SocialSignals.comments(postId))
        SocialSignals.emit(SocialSignals.post(postId))
    }

    // ─── Réactions aux commentaires ─────────────────────────────────────────

    /** Bascule le like de l'utilisateur connecté sur un commentaire. */
    context(_: TmsScope)
    fun toggleCommentLike(commentId: Long): Map<String, Any?> {
        val me = me()
        val comment = commentOf(commentId)
        if (comment.deletedAt.exists()) {
            throw SocialException(SocialException.ACTION_NOT_ALLOWED, "Commentaire supprimé")
        }
        postOrNull(postIdOf(comment))?.let { ensureAuthorActive(it, "réaction") }

        val l = CommentLike.tms.lambda
        val existing = CommentLike.tms.with(l).lazy()
            .filter((l.comment eq comment) and (l.user eq me))
            .sub(1, 0)
            .build()
            .toList()
            .firstOrNull()

        if (existing != null) {
            CommentLike.tms.delete(existing)
        } else {
            CommentLike().apply {
                comment_ = comment
                user_ = me
                createdAt_ = now()
            }.also { CommentLike.tms.save(it) }
        }

        val postId = postIdOf(comment)
        SocialSignals.emit(SocialSignals.comments(postId))
        return commentDto(comment, likerIds(comment))
    }

    // ─── Lectures internes ─────────────────────────────────────────────────

    /** null = invité, ou compte non actif (AuthSession vérifie déjà le statut). */
    context(_: TmsScope)
    private fun meOrNull(): User? = AuthSession.currentUser()

    context(_: TmsScope)
    private fun me(): User =
        meOrNull() ?: throw SocialException(SocialException.NOT_AUTHENTICATED, "Aucun utilisateur connecté")

    context(_: TmsScope)
    private fun userById(id: Long): User? {
        val u = User.tms.lambda
        return User.tms.with(u).lazy()
            .filter(u._id eq id)
            .sub(1, 0)
            .build()
            .toList()
            .firstOrNull()
    }

    context(_: TmsScope)
    private fun postOrNull(id: Long): Post? {
        val p = Post.tms.lambda
        return Post.tms.with(p).lazy()
            .filter(p._id eq id)
            .sub(1, 0)
            .build()
            .toList()
            .firstOrNull()
    }

    /** Publication existante et non supprimée, sinon POST_NOT_FOUND. */
    context(_: TmsScope)
    private fun livePost(id: Long): Post {
        val post = postOrNull(id)
            ?: throw SocialException(SocialException.POST_NOT_FOUND, "Publication introuvable")
        if (post.deletedAt.exists()) {
            throw SocialException(SocialException.POST_NOT_FOUND, "Publication supprimée")
        }
        return post
    }

    context(_: TmsScope)
    private fun commentOf(id: Long): Comment {
        val c = Comment.tms.lambda
        return Comment.tms.with(c).lazy()
            .filter(c._id eq id)
            .sub(1, 0)
            .build()
            .toList()
            .firstOrNull()
            ?: throw SocialException(SocialException.COMMENT_NOT_FOUND, "Commentaire introuvable")
    }

    context(_: TmsScope)
    private fun deletePostLikes(post: Post) {
        val l = PostLike.tms.lambda
        val likes = PostLike.tms.with(l).lazy()
            .filter(l.post eq post)
            .build()
            .toList()
        for (like in likes) PostLike.tms.delete(like)
    }

    context(_: TmsScope)
    private fun deleteCommentLikes(comment: Comment) {
        deleteCommentLikes(listOf(comment))
    }

    context(_: TmsScope)
    private fun deleteCommentLikes(comments: List<Comment>) {
        if (comments.isEmpty()) return
        val l = CommentLike.tms.lambda
        val likes = CommentLike.tms.with(l).lazy()
            .filter(l.comment into comments)
            .build()
            .toList()
        for (like in likes) CommentLike.tms.delete(like)
    }

    context(_: TmsScope)
    private fun likerIds(post: Post): List<Long> {
        val l = PostLike.tms.lambda
        return PostLike.tms.with(l).lazy()
            .filter(l.post eq post)
            .build()
            .toList()
            .mapNotNull { if (it.user.available()) localId(it.user_) else null }
    }

    context(_: TmsScope)
    private fun likerIds(comment: Comment): List<Long> {
        val l = CommentLike.tms.lambda
        return CommentLike.tms.with(l).lazy()
            .filter(l.comment eq comment)
            .build()
            .toList()
            .mapNotNull { if (it.user.available()) localId(it.user_) else null }
    }

    /** Une seule requête de likes pour toute une page de publications. */
    context(_: TmsScope)
    private fun likesByPost(posts: List<Post>): Map<Long, List<Long>> {
        if (posts.isEmpty()) return emptyMap()
        val l = PostLike.tms.lambda
        return PostLike.tms.with(l).lazy()
            .filter(l.post into posts)
            .build()
            .toList()
            .mapNotNull { like ->
                if (like.post.available() && like.user.available())
                    localId(like.post_) to localId(like.user_) else null
            }
            .groupBy({ it.first }, { it.second })
    }

    /** Nombre de commentaires visibles, une seule requête pour toute une page. */
    context(_: TmsScope)
    private fun commentCounts(posts: List<Post>): Map<Long, Int> {
        if (posts.isEmpty()) return emptyMap()
        val c = Comment.tms.lambda
        return Comment.tms.with(c).lazy()
            .filter((c.post into posts) and (c.deletedAt eq null))
            .build()
            .toList()
            .mapNotNull { if (it.post.available()) localId(it.post_) else null }
            .groupingBy { it }
            .eachCount()
    }

    /** Nombre de commentaires visibles d'une publication seule (réponse d'une écriture). */
    context(_: TmsScope)
    private fun commentCount(post: Post): Int = commentCounts(listOf(post))[localId(post)] ?: 0

    context(_: TmsScope)
    private fun likesByComment(comments: List<Comment>): Map<Long, List<Long>> {
        if (comments.isEmpty()) return emptyMap()
        val l = CommentLike.tms.lambda
        return CommentLike.tms.with(l).lazy()
            .filter(l.comment into comments)
            .build()
            .toList()
            .mapNotNull { like ->
                if (like.comment.available() && like.user.available())
                    localId(like.comment_) to localId(like.user_) else null
            }
            .groupBy({ it.first }, { it.second })
    }

    // ─── Médias ─────────────────────────────────────────────────────────────

    /**
     * Copie le fichier choisi dans le dossier média de l'application et crée
     * la ligne Media. Le chemin d'origine (cache de image_picker) n'est jamais
     * conservé comme source de vérité.
     */
    context(_: TmsScope)
    private fun saveMedia(pickedPath: String, me: User): Media {
        val source = TFile(pickedPath)
        if (!source.exists()) {
            throw SocialException(SocialException.MEDIA_NOT_FOUND, "Fichier introuvable")
        }
        val size = runCatching { source.length() }.getOrDefault(0L)
        if (size <= 0L) {
            throw SocialException(SocialException.INVALID_MEDIA, "Fichier vide")
        }
        if (size > MAX_MEDIA_BYTES) {
            throw SocialException(SocialException.INVALID_MEDIA, "Média trop volumineux")
        }

        val mime = runCatching { source.mimeType() }.getOrNull().orEmpty()
        val ext = runCatching { source.extension() }.getOrNull().orEmpty()
            .removePrefix(".").lowercase()
        val isVideo = mime.startsWith("video/") || ext in VIDEO_EXTENSIONS
        val isImage = mime.startsWith("image/") || ext in IMAGE_EXTENSIONS
        if (!isVideo && !isImage) {
            throw SocialException(SocialException.INVALID_MEDIA, "Format de média non pris en charge")
        }

        val mediaDir = MediaStorage.directory
        if (mediaDir.isBlank()) {
            throw SocialException(SocialException.INVALID_MEDIA, "Dossier média indisponible")
        }
        val dir = TFile(mediaDir)
        if (!dir.exists() && !dir.mkdirs()) {
            throw SocialException(SocialException.INVALID_MEDIA, "Impossible de créer le dossier média")
        }

        // Flutter ne décode pas le HEIF : une photo HEIC/HEIF est enregistrée en
        // JPEG, sinon elle reste invisible dans le fil après publication.
        val isHeif = !isVideo && (ext in HEIF_EXTENSIONS || mime == "image/heic" || mime == "image/heif")
        val extension = when {
            isHeif -> "jpg"
            ext.isNotBlank() -> ext
            isVideo -> "mp4"
            else -> "jpg"
        }
        // TFile(dir, name).path() renvoie "" tant que le fichier n'existe pas,
        // or copyTo() utilise dest.path() : on construit par chemin absolu.
        val targetPath = mediaDir.trimEnd('/') + "/" + UUID.randomUUID() + "." + extension
        val target = TFile(targetPath)
        if (isHeif) {
            convertHeifToJpeg(pickedPath, targetPath)
        } else if (!source.copyTo(target, true)) {
            throw SocialException(SocialException.INVALID_MEDIA, "Impossible de copier le média")
        }

        val media = Media().apply {
            file_ = target
            type_ = if (isVideo) Media.Type.VIDEO else Media.Type.IMAGE
            mimeType_ = when {
                isHeif -> "image/jpeg"
                else -> mime.ifBlank { if (isVideo) "video/*" else "image/*" }
            }
            sizeBytes_ = runCatching { target.length() }.getOrDefault(size)
            uploadedBy_ = me
            createdAt_ = now()
        }
        Media.tms.save(media)
        return media
    }

    /**
     * Convertit une photo HEIF/HEIC en JPEG, orientation EXIF comprise.
     *
     * Le moteur d'images de Flutter ne décode pas le HEIF : sans conversion la
     * photo publiée ne s'affiche pas. Le décodage HEIF natif existe depuis
     * Android 9 (API 28).
     */
    private fun convertHeifToJpeg(sourcePath: String, targetPath: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            throw SocialException(
                SocialException.INVALID_MEDIA,
                "Photo HEIF non prise en charge sur cet appareil",
            )
        }
        val bitmap = runCatching { decodeHeif(sourcePath) }.getOrNull()
            ?: throw SocialException(SocialException.INVALID_MEDIA, "Photo HEIF illisible")
        val written = runCatching {
            java.io.File(targetPath).outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
            }
        }.getOrDefault(false)
        runCatching { bitmap.recycle() }
        if (!written) {
            throw SocialException(SocialException.INVALID_MEDIA, "Impossible de convertir la photo")
        }
    }

    // Décode le HEIF réduit à MAX_DECODE_SIDE px au plus ; ImageDecoder tourne lui-même la photo d'après l'EXIF
    @RequiresApi(Build.VERSION_CODES.P)
    private fun decodeHeif(path: String): Bitmap {
        val source = ImageDecoder.createSource(java.io.File(path))
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSampleSize(sampleSize(info.size.width, info.size.height))
        }
    }

    // Plus petite puissance de 2 qui ramène le plus grand côté à MAX_DECODE_SIDE px au plus (8160 px → 2040 px)
    private fun sampleSize(width: Int, height: Int): Int {
        val longest = maxOf(width, height)
        var sample = 1
        while (longest / sample > MAX_DECODE_SIDE) {
            sample *= 2
        }
        return sample
    }

    /**
     * Chemin absolu du média à afficher, ou "" si la publication n'en a pas.
     * Aucune I/O : on recompose depuis le nom stocké (règle TModeler : ne pas
     * résoudre les médias dans les listes). `TFile.path()` appellerait
     * `exists()`, donc un accès disque par ligne du fil.
     */
    private fun mediaPath(post: Post): String {
        if (!post.media.available()) return ""
        val media = post.media_
        if (!media.file.exists()) return ""
        val name = media.file_.name()
        if (name.isEmpty()) return ""
        val dir = MediaStorage.directory.trimEnd('/')
        return if (dir.isEmpty()) name else "$dir/$name"
    }

    // ─── Données envoyées à l'écran ─────────────────────────────────────────

    private fun postDto(post: Post, likes: List<Long>, commentCount: Int): Map<String, Any?> = mapOf(
        "id" to localId(post),
        "authorId" to authorId(post),
        "caption" to post.caption_,
        "mediaPath" to mediaPath(post),
        "time" to iso(post.createdAt_),
        "edited" to post.updatedAt.exists(),
        "likes" to likes,
        // Compteur prêt : l'écran n'a pas besoin de charger les commentaires d'une page pour l'afficher.
        "commentCount" to commentCount,
    )

    private fun commentDto(comment: Comment, likes: List<Long>): Map<String, Any?> {
        val deleted = comment.deletedAt.exists()
        val parentId = if (comment.parent.available()) localId(comment.parent_) else null
        return mapOf(
            "id" to localId(comment),
            "postId" to postIdOf(comment),
            "authorId" to authorId(comment),
            "text" to if (deleted) "" else comment.text_,
            "time" to iso(comment.createdAt_),
            "parentId" to parentId,
            "edited" to comment.updatedAt.exists(),
            "deleted" to deleted,
            "likes" to likes,
        )
    }

    // ─── Outils ─────────────────────────────────────────────────────────────

    private fun validComment(text: String): String {
        val body = text.trim()
        if (body.isEmpty() || body.length > MAX_COMMENT) {
            throw SocialException(SocialException.INVALID_INPUT, "Commentaire vide ou trop long")
        }
        return body
    }

    /**
     * Comptes supprimés : [feed] et [userPosts] écartent leurs publications.
     * Le filtre est appliqué dans la requête (avant la page), pas après. Seuls
     * les comptes supprimés sont lus, jamais toute la table des utilisateurs.
     */
    context(_: TmsScope)
    private fun deletedAuthors(): List<User> {
        val u = User.tms.lambda
        return User.tms.with(u).lazy()
            .filter(u.status eq User.Status.DELETED.name)
            .build()
            .toList()
    }

    /**
     * Dernier filet : une écriture sur une publication d'un compte supprimé
     * reste refusée, même si le filtre du fil a laissé passer la ligne.
     */
    private fun ensureAuthorActive(post: Post, action: String) {
        val author = if (post.author.available()) post.author_ else null
        if (author != null && author.isDeleted()) {
            throw SocialException(
                SocialException.ACTION_NOT_ALLOWED,
                "Publication d'un compte supprimé : $action impossible",
            )
        }
    }

    /** Auteur d'une publication, 0 si la relation est absente (règle : la tolérer). */
    private fun authorId(post: Post): Long =
        if (post.author.available()) localId(post.author_) else 0L

    private fun authorId(comment: Comment): Long =
        if (comment.author.available()) localId(comment.author_) else 0L

    /** Publication d'un commentaire, 0 si la relation est absente. */
    private fun postIdOf(comment: Comment): Long =
        if (comment.post.available()) localId(comment.post_) else 0L

    /** Identifiant local TModeler (`_id`). */
    private fun localId(model: TModel<*>): Long = (model._id_ as Number?)?.toLong() ?: 0L

    private fun now(): LocalDateTime = Clock.System.now().toLocalDateTime(TimeZone.UTC)

    private fun iso(time: LocalDateTime?): String? = time?.toInstant(TimeZone.UTC)?.toString()
}
