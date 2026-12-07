package ai.tambo.foundation.ngoma.social.flutterBridge

import ai.tambo.foundation.ngoma.flutterBridge.argLong
import ai.tambo.foundation.ngoma.flutterBridge.argString
import ai.tambo.foundation.ngoma.social.controllers.SocialController
import ai.tambo.foundation.ngoma.social.controllers.SocialException
import ai.tambo.foundation.ngoma.social.controllers.SocialSignals
import ai.tambo.tmodeler.scheduler.TGate
import ai.tambo.tmodeler.scheduler.TmsScope
import android.util.Log
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

/**
 * Pont Flutter du module 3 (publications, réactions, commentaires).
 *
 * Les noms de méthodes reprennent ceux de l'interface Dart VideoBridge :
 * feed, userPosts, publish, editPost, removePost, toggleLike, comments,
 * addComment, editComment, removeComment, toggleCommentLike.
 *
 * Les lectures renvoient des listes/maps prêts pour les modèles Dart
 * (VideoPost / PostComment), les écritures renvoient l'objet à jour.
 * `comments` renvoie une page `{items, hasMore}` : offset et limit sont
 * demandés par l'écran, comme pour le fil.
 */
object SocialMethodChannel {

    private const val METHODS = "com.ngoma/social"
    private const val EVENTS = "com.ngoma/social/events"
    private const val TAG = "NGomaSocial"

    private var sink: EventChannel.EventSink? = null

    fun register(engine: FlutterEngine) {
        val messenger = engine.dartExecutor.binaryMessenger

        MethodChannel(messenger, METHODS).setMethodCallHandler { call, result ->
            handle(call, result)
        }

        EventChannel(messenger, EVENTS).setStreamHandler(object : EventChannel.StreamHandler {
            override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
                sink = events
                SocialSignals.listener = { signal -> TGate.main { sink?.success(signal) } }
            }

            override fun onCancel(arguments: Any?) {
                sink = null
                SocialSignals.listener = null
            }
        })
    }

    private fun handle(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            // ─── Fil ────────────────────────────────────────────────────────
            "feed" -> data(call, result) {
                SocialController.feed(
                    offset = intArg(call, "offset", 0),
                    limit = intArg(call, "limit", SocialController.FEED_PAGE),
                    excludeAuthorId = call.argLong("excludeAuthorId"),
                )
            }

            "userPosts" -> data(call, result) {
                SocialController.userPosts(
                    userId = required(call, "userId"),
                    offset = intArg(call, "offset", 0),
                    limit = intArg(call, "limit", SocialController.FEED_PAGE),
                )
            }

            // ─── Publications ───────────────────────────────────────────────
            "publish" -> data(call, result) {
                SocialController.publish(
                    caption = call.argString("caption") ?: "",
                    mediaPath = call.argString("mediaPath"),
                )
            }

            "editPost" -> data(call, result) {
                SocialController.editPost(
                    postId = required(call, "postId"),
                    caption = call.argString("caption") ?: "",
                )
            }

            "removePost" -> data(call, result) {
                SocialController.removePost(required(call, "postId"))
                null
            }

            // ─── Réactions ──────────────────────────────────────────────────
            "toggleLike" -> data(call, result) {
                SocialController.toggleLike(required(call, "postId"))
            }

            // ─── Commentaires ───────────────────────────────────────────────
            "comments" -> data(call, result) {
                SocialController.comments(
                    postId = required(call, "postId"),
                    offset = intArg(call, "offset", 0),
                    limit = intArg(call, "limit", SocialController.COMMENT_PAGE),
                )
            }

            "addComment" -> data(call, result) {
                SocialController.addComment(
                    postId = required(call, "postId"),
                    text = call.argString("text") ?: "",
                    parentId = call.argLong("parentId"),
                )
            }

            "editComment" -> data(call, result) {
                SocialController.editComment(
                    commentId = required(call, "commentId"),
                    text = call.argString("text") ?: "",
                )
            }

            "removeComment" -> data(call, result) {
                SocialController.removeComment(required(call, "commentId"))
                null
            }

            "toggleCommentLike" -> data(call, result) {
                SocialController.toggleCommentLike(required(call, "commentId"))
            }

            else -> result.notImplemented()
        }
    }

    private fun intArg(call: MethodCall, key: String, default: Int): Int =
        call.argLong(key)?.toInt() ?: default

    private fun required(call: MethodCall, key: String): Long =
        call.argLong(key) ?: throw SocialException(SocialException.INVALID_ARGS, "$key manquant")

    private fun data(call: MethodCall, result: MethodChannel.Result, block: context(TmsScope) () -> Any?) {
        TGate.data {
            val outcome = runCatching { block() }
            TGate.main {
                outcome.fold(
                    onSuccess = { value -> result.success(value) },
                    onFailure = { e ->
                        if (e is SocialException) {
                            Log.w(TAG, "${call.method} -> ${e.code} : ${e.message}")
                            result.error(e.code, e.message, null)
                        } else {
                            Log.e(TAG, "${call.method} -> SOCIAL_ERROR", e)
                            result.error("SOCIAL_ERROR", e.message ?: e.javaClass.simpleName, null)
                        }
                    },
                )
            }
        }
    }
}
