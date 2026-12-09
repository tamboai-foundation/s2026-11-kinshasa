package ai.tambo.foundation.ngoma.users.flutterBridge

import ai.tambo.foundation.ngoma.flutterBridge.argLong
import ai.tambo.foundation.ngoma.flutterBridge.argString
import ai.tambo.foundation.ngoma.users.controllers.AccountController
import ai.tambo.foundation.ngoma.users.controllers.ProfileDirectoryController
import ai.tambo.foundation.ngoma.users.controllers.SocialProfile
import ai.tambo.foundation.ngoma.users.controllers.UsersSignals
import ai.tambo.tmodeler.scheduler.TGate
import ai.tambo.tmodeler.scheduler.TmsScope
import android.util.Log
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

/**
 * Pont Flutter de l'annuaire utilisateurs (module 1 côté Dart).
 *
 * Les noms de méthodes reprennent l'interface Dart UsersBridge :
 * me, list, user, updateProfile, deleteAccount.
 *
 * Le canal `com.ngoma/account` reste la source d'authentification ; ce canal-ci
 * ne fournit que la vue « profil public » (nom, description, date d'inscription)
 * et la mise à jour du profil du compte connecté.
 */
object UsersMethodChannel {

    private const val METHODS = "com.ngoma/users"
    private const val EVENTS = "com.ngoma/users/events"
    private const val TAG = "NGomaUsers"

    private var sink: EventChannel.EventSink? = null

    fun register(engine: FlutterEngine) {
        val messenger = engine.dartExecutor.binaryMessenger

        MethodChannel(messenger, METHODS).setMethodCallHandler { call, result ->
            handle(call, result)
        }

        EventChannel(messenger, EVENTS).setStreamHandler(object : EventChannel.StreamHandler {
            override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
                sink = events
                UsersSignals.listener = { signal -> TGate.main { sink?.success(signal) } }
            }

            override fun onCancel(arguments: Any?) {
                sink = null
                UsersSignals.listener = null
            }
        })
    }

    private fun handle(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "me" -> data(call, result) {
                ProfileDirectoryController.me()?.let { dto(it) }
            }

            "list" -> data(call, result) {
                ProfileDirectoryController.list(
                    query = call.argString("query") ?: "",
                    limit = call.argLong("limit")?.toInt() ?: 50,
                ).map { dto(it) }
            }

            "user" -> data(call, result) {
                val id = call.argLong("userId")
                if (id == null) null else ProfileDirectoryController.profile(id)?.let { dto(it) }
            }

            // Libellés d'auteurs : un compte supprimé n'a plus de profil public,
            // mais son nom reste affichable (« Compte supprimé »), comme dans
            // la messagerie.
            "names" -> data(call, result) {
                val ids = call.argument<List<Any?>>("userIds") ?: emptyList()
                val labels = mutableMapOf<Long, String>()
                for (raw in ids) {
                    val id = (raw as? Number)?.toLong() ?: continue
                    val name = ProfileDirectoryController.displayName(id) ?: continue
                    labels[id] = name
                }
                labels
            }

            "updateProfile" -> data(call, result) {
                ProfileDirectoryController.updateMyProfile(
                    name = call.argString("name") ?: "",
                    bio = call.argString("bio"),
                )?.let { dto(it) }
            }

            // Idempotent : l'écran appelle d'abord le canal compte, qui a déjà
            // supprimé le compte et fermé la session.
            "deleteAccount" -> data(call, result) {
                AccountController.deleteAccount()
                UsersSignals.emit(UsersSignals.DIRECTORY)
                null
            }

            else -> result.notImplemented()
        }
    }

    private fun dto(profile: SocialProfile): Map<String, Any?> = mapOf(
        "id" to profile.userId,
        "name" to profile.name,
        "bio" to profile.bio,
        "joinedAt" to profile.joinedAt?.toString(),
    )

    private fun data(call: MethodCall, result: MethodChannel.Result, block: context(TmsScope) () -> Any?) {
        TGate.data {
            val outcome = runCatching { block() }
            TGate.main {
                outcome.fold(
                    onSuccess = { value -> result.success(value) },
                    onFailure = { e ->
                        Log.e(TAG, "${call.method} -> USERS_ERROR", e)
                        result.error("USERS_ERROR", e.message ?: e.javaClass.simpleName, null)
                    },
                )
            }
        }
    }
}
