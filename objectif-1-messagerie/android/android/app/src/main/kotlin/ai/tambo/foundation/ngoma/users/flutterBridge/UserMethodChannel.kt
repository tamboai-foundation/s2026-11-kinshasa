package ai.tambo.foundation.ngoma.users.flutterBridge

import ai.tambo.foundation.ngoma.users.controllers.AccountController
import ai.tambo.foundation.ngoma.users.controllers.ActionResult
import ai.tambo.foundation.ngoma.users.controllers.AuthController
import ai.tambo.foundation.ngoma.users.controllers.Profile
import ai.tambo.foundation.ngoma.users.controllers.SignInResult
import ai.tambo.foundation.ngoma.users.controllers.SignUpResult
import ai.tambo.foundation.ngoma.users.controllers.UserController
import ai.tambo.tmodeler.scheduler.TGate
import ai.tambo.tmodeler.scheduler.TmsScope
import android.util.Log
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel

object UserMethodChannel {
    private const val CHANNEL = "com.ngoma/account"
    private const val TAG = "NGomaAccount"

    // Codes communs à tous les modules (NgomaErrorCode côté Dart)
    private const val AUTH_REQUIRED = "AUTH_REQUIRED"
    private const val VALIDATION_FAILED = "VALIDATION_FAILED"

    // La réponse préparée sur le fil des données, envoyée une seule fois sur le fil principal
    private sealed class Reply {
        class Success(val value: Any?) : Reply()
        class Error(val code: String, val message: String) : Reply()
        object NotImplemented : Reply()
    }

    fun register(engine: FlutterEngine) {
        MethodChannel(engine.dartExecutor.binaryMessenger, CHANNEL).setMethodCallHandler { call, result ->
            TGate.data {
                val reply = try {
                    handle(call)
                } catch (e: Exception) {
                    Log.e(TAG, "${call.method} -> ACCOUNT_ERROR", e)
                    Reply.Error("ACCOUNT_ERROR", e.message ?: e.javaClass.simpleName)
                }
                // Réponse sur le fil principal, une seule fois par appel
                TGate.main {
                    when (reply) {
                        is Reply.Success -> result.success(reply.value)
                        is Reply.Error -> result.error(reply.code, reply.message, null)
                        Reply.NotImplemented -> result.notImplemented()
                    }
                }
            }
        }
    }

    context(_: TmsScope)
    private fun handle(call: MethodCall): Reply = when (call.method) {
        "restoreSession", "getSessionSnapshot" -> session()
        "login" -> {
            val identifier = call.argument<String>("identifier") ?: ""   // email ou téléphone
            val password = call.argument<String>("password") ?: ""
            when (AuthController.signIn(identifier, password)) {
                is SignInResult.Success -> session()
                SignInResult.InvalidCredentials -> Reply.Error("INVALID_CREDENTIALS", "Identifiant ou mot de passe incorrect.")
                SignInResult.AccountBlocked -> Reply.Error("ACCOUNT_BLOCKED", "Votre compte a été bloqué.")
                SignInResult.AccountDeleted -> Reply.Error("ACCOUNT_DELETED", "Ce compte a été supprimé.")
            }
        }
        // Étape 1 de l'inscription : pas d'envoi d'email (appli locale), comme le mock de Foundation
        "requestOtp" -> signUpError(AuthController.checkNewEmail(call.argument<String>("email") ?: ""))
            ?: Reply.Success(null)
        "register" -> {
            val fullName = call.argument<String>("fullName") ?: ""
            val email = call.argument<String>("email") ?: ""
            val phone = call.argument<String>("phone") ?: ""
            val password = call.argument<String>("password") ?: ""
            val res = AuthController.signUp(fullName, email, phone, password)
            signUpError(res) ?: session()
        }
        "logout" -> {
            AuthController.signOut()
            session()
        }
        "updateProfile" -> {
            // Contrat du compte : prénom et nom séparés, rassemblés dans User.name
            val fields = call.argument<Map<String, Any?>>("fields") ?: emptyMap()
            val hasName = fields.containsKey("firstName") || fields.containsKey("lastName")
            val name = if (hasName) "${fields["firstName"] as? String ?: ""} ${fields["lastName"] as? String ?: ""}".trim() else null
            when (UserController.updateProfile(name = name, phone = fields["phone"] as? String)) {
                ActionResult.Success -> session()
                ActionResult.NotSignedIn -> Reply.Error(AUTH_REQUIRED, "Connectez-vous pour modifier votre profil.")
                ActionResult.InvalidPhone -> Reply.Error(VALIDATION_FAILED, "Entrez un numéro valide.")
                ActionResult.PhoneAlreadyUsed -> Reply.Error("PHONE_ALREADY_USED", "Ce numéro est déjà utilisé par un autre compte.")
                else -> Reply.Error(VALIDATION_FAILED, "Entrez votre nom.")
            }
        }
        "deleteAccount" -> when (AccountController.deleteAccount()) {
            ActionResult.Success -> session()
            else -> Reply.Error(AUTH_REQUIRED, "Connectez-vous pour supprimer votre compte.")
        }
        else -> Reply.NotImplemented
    }

    context(_: TmsScope)
    private fun session(): Reply = Reply.Success(buildSessionResponse(UserController.getProfile()))

    private fun signUpError(res: SignUpResult?): Reply? = when (res) {
        null, is SignUpResult.Success -> null
        is SignUpResult.EmailAlreadyUsed -> Reply.Error("EMAIL_ALREADY_USED", "Cet email est déjà utilisé par un autre compte.")
        SignUpResult.PhoneAlreadyUsed -> Reply.Error("PHONE_ALREADY_USED", "Ce numéro est déjà utilisé par un autre compte.")
        is SignUpResult.InvalidInput -> Reply.Error(VALIDATION_FAILED, res.reason)
    }

    // Mêmes clés que le mock de Foundation : le nom complet est coupé au premier espace en prénom / nom
    private fun buildSessionResponse(profile: Profile?): Map<String, Any?> {
        val isAuthenticated = profile != null
        val actions = listOf("explore", "message", "save", "pay", "manageAccount", "manageService")

        val accessList = actions.map { action ->
            val allowed = action == "explore" || isAuthenticated
            mapOf(
                "action" to action,
                "allowed" to allowed,
                "blocker" to if (allowed) "none" else "authentication",
                "resolutionRoute" to if (allowed) null else "/auth"
            )
        }

        val userMap = if (profile != null) {
            val parts = profile.name.trim().split(Regex("\\s+"), limit = 2)
            mapOf(
                "id" to profile.userId,
                "firstName" to parts.first(),
                "lastName" to parts.getOrElse(1) { "" },
                "email" to profile.email,
                "phone" to profile.phone,
                "kycStatus" to "verified",
                "preferredLanguage" to "fr",
                "activeServices" to listOf("hub", "activity")
            )
        } else {
            null
        }

        return mapOf(
            "status" to if (isAuthenticated) "authenticated" else "guest",
            "destination" to if (isAuthenticated) "/hub" else "/auth",
            "user" to userMap,
            "access" to accessList
        )
    }
}
