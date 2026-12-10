package ai.tambo.foundation.ngoma.users.flutterBridge

import ai.tambo.foundation.ngoma.flutterBridge.argLong
import ai.tambo.foundation.ngoma.flutterBridge.argString
import ai.tambo.foundation.ngoma.users.controllers.AccountController
import ai.tambo.foundation.ngoma.users.controllers.ActionResult
import ai.tambo.foundation.ngoma.users.controllers.UserController
import ai.tambo.foundation.ngoma.users.controllers.UserSummary
import ai.tambo.foundation.ngoma.users.controllers.UsersSignals
import ai.tambo.tmodeler.scheduler.TGate
import ai.tambo.tmodeler.scheduler.TmsScope
import android.util.Log
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant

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
    private const val MAX_LIMIT = 100

    // Codes communs à tous les modules (NgomaErrorCode côté Dart)
    private const val AUTH_REQUIRED = "AUTH_REQUIRED"
    private const val VALIDATION_FAILED = "VALIDATION_FAILED"

    // Erreur renvoyée telle quelle à Flutter (code + message)
    private class UsersError(val code: String, message: String) : Exception(message)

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
                UserController.me()?.let { dto(it) }
            }

            // Comptes actifs, filtrés par la recherche dans la requête
            "list" -> data(call, result) {
                UserController.searchUsers(
                    query = call.argString("query") ?: "",
                    limit = (call.argLong("limit")?.toInt() ?: 50).coerceIn(1, MAX_LIMIT),
                ).map { dto(it) }
            }

            "user" -> data(call, result) {
                val id = call.argLong("userId")
                if (id == null) null else UserController.publicProfile(id)?.let { dto(it) }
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
                when (UserController.updateProfile(name = call.argString("name") ?: "", bio = call.argString("bio"))) {
                    ActionResult.Success -> UserController.me()?.let { dto(it) }
                    ActionResult.NotSignedIn -> throw UsersError(AUTH_REQUIRED, "Connectez-vous pour modifier votre profil.")
                    else -> throw UsersError(VALIDATION_FAILED, "Entrez votre nom.")
                }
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

    // La date part avec son fuseau (« Z ») : Flutter l'affiche à l'heure du téléphone
    private fun dto(user: UserSummary): Map<String, Any?> = mapOf(
        "id" to user.userId,
        "name" to user.name,
        "bio" to user.bio,
        "joinedAt" to user.joinedAt?.toInstant(TimeZone.UTC)?.toString(),
    )

    private fun data(call: MethodCall, result: MethodChannel.Result, block: context(TmsScope) () -> Any?) {
        TGate.data {
            val outcome = runCatching { block() }
            TGate.main {
                outcome.fold(
                    onSuccess = { value -> result.success(value) },
                    onFailure = { e ->
                        if (e is UsersError) {
                            Log.w(TAG, "${call.method} -> ${e.code} : ${e.message}")
                            result.error(e.code, e.message, null)
                        } else {
                            Log.e(TAG, "${call.method} -> USERS_ERROR", e)
                            result.error("USERS_ERROR", e.message ?: e.javaClass.simpleName, null)
                        }
                    },
                )
            }
        }
    }
}
