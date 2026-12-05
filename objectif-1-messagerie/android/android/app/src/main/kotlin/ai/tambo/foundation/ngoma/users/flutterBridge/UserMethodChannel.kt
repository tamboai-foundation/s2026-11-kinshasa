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

    // Codes partagés avec les autres modules (NgomaErrorCode côté Dart).
    private const val AUTH_REQUIRED = "AUTH_REQUIRED"
    private const val VALIDATION_FAILED = "VALIDATION_FAILED"

    private val METHODS = setOf(
        "restoreSession", "getSessionSnapshot", "requestOtp",
        "login", "register", "logout", "updateProfile", "deleteAccount",
    )

    /** Règle d'écran non respectée : message lisible, contrairement à une panne inattendue. */
    private class AccountException(val code: String, message: String) : Exception(message)

    fun register(engine: FlutterEngine) {
        MethodChannel(engine.dartExecutor.binaryMessenger, CHANNEL).setMethodCallHandler { call, result ->
            if (call.method !in METHODS) {
                result.notImplemented()
                return@setMethodCallHandler
            }
            data(call, result) { handle(call) }
        }
    }

    /** Lit sur le fil des données, répond une seule fois sur le fil principal (Flutter l'exige). */
    private fun data(call: MethodCall, result: MethodChannel.Result, block: context(TmsScope) () -> Any?) {
        TGate.data {
            val outcome = runCatching { block() }
            TGate.main {
                outcome.fold(
                    onSuccess = { value -> result.success(value) },
                    onFailure = { e ->
                        if (e is AccountException) {
                            Log.w(TAG, "${call.method} -> ${e.code} : ${e.message}")
                            result.error(e.code, e.message, null)
                        } else {
                            Log.e(TAG, "${call.method} -> ACCOUNT_ERROR", e)
                            result.error("ACCOUNT_ERROR", e.message ?: e.javaClass.simpleName, null)
                        }
                    },
                )
            }
        }
    }

    context(_: TmsScope)
    private fun handle(call: MethodCall): Any? = when (call.method) {
        "restoreSession", "getSessionSnapshot" -> session()

        // Étape 1 de l'inscription : l'appli n'envoie pas d'email (comme le mock de
        // Foundation), elle vérifie seulement que l'adresse est valide et libre.
        "requestOtp" -> {
            checkNewEmail(call.argument<String>("email").orEmpty())
            null
        }

        "login" -> {
            val identifier = call.argument<String>("identifier").orEmpty()
            val password = call.argument<String>("password").orEmpty()
            when (AuthController.signIn(identifier, password)) {
                is SignInResult.Success -> session()
                SignInResult.InvalidCredentials ->
                    throw AccountException("INVALID_CREDENTIALS", "Email ou mot de passe incorrect.")
                SignInResult.AccountBlocked ->
                    throw AccountException("ACCOUNT_BLOCKED", "Votre compte a été bloqué.")
                SignInResult.AccountSuspended ->
                    throw AccountException("ACCOUNT_SUSPENDED", "Votre compte est temporairement suspendu.")
                SignInResult.AccountDeleted ->
                    throw AccountException("ACCOUNT_DELETED", "Ce compte a été supprimé.")
                SignInResult.AccountDisabled ->
                    throw AccountException("ACCOUNT_DISABLED", "Ce compte est désactivé.")
            }
        }

        "register" -> {
            val fullName = call.argument<String>("fullName").orEmpty()
            val email = call.argument<String>("email").orEmpty()
            val phone = call.argument<String>("phone").orEmpty()
            val password = call.argument<String>("password").orEmpty()
            val parts = fullName.split(" ", limit = 2)
            val last = parts.getOrNull(1).orEmpty()
            val first = parts.firstOrNull().orEmpty()

            when (val res = AuthController.signUp(last, first, email, phone, password)) {
                is SignUpResult.Success -> session()
                is SignUpResult.EmailAlreadyUsed ->
                    throw AccountException("EMAIL_ALREADY_USED", "Cet email est déjà utilisé par un autre compte.")
                is SignUpResult.InvalidInput -> throw AccountException(VALIDATION_FAILED, res.reason)
            }
        }

        "logout" -> {
            AuthController.signOut()
            session()
        }

        // Contrat du compte : prénom et nom séparés ; un champ absent reste inchangé.
        "updateProfile" -> {
            val fields = call.argument<Map<String, Any?>>("fields").orEmpty()
            val result = UserController.updateProfile(
                last = fields["lastName"] as? String,
                first = fields["firstName"] as? String,
                phone = fields["phone"] as? String,
                bio = fields["bio"] as? String,
            )
            when (result) {
                ActionResult.Success -> session()
                ActionResult.NotSignedIn ->
                    throw AccountException(AUTH_REQUIRED, "Connectez-vous pour modifier votre profil.")
                ActionResult.WrongPassword ->
                    throw AccountException(AUTH_REQUIRED, "Mot de passe incorrect.")
                ActionResult.EmailAlreadyUsed ->
                    throw AccountException("EMAIL_ALREADY_USED", "Cet email est déjà utilisé par un autre compte.")
                ActionResult.InvalidInput -> throw AccountException(VALIDATION_FAILED, "Entrez votre nom.")
            }
        }

        "deleteAccount" -> when (AccountController.deleteAccount()) {
            ActionResult.Success -> session()
            ActionResult.NotSignedIn ->
                throw AccountException(AUTH_REQUIRED, "Connectez-vous pour supprimer votre compte.")
            ActionResult.WrongPassword ->
                throw AccountException(AUTH_REQUIRED, "Mot de passe incorrect.")
            ActionResult.EmailAlreadyUsed ->
                throw AccountException("EMAIL_ALREADY_USED", "Cet email est déjà utilisé par un autre compte.")
            ActionResult.InvalidInput -> throw AccountException(VALIDATION_FAILED, "Suppression impossible.")
        }

        else -> null
    }

    context(_: TmsScope)
    private fun checkNewEmail(mail: String) {
        when (val res = AuthController.checkNewEmail(mail)) {
            null -> Unit
            is SignUpResult.EmailAlreadyUsed ->
                throw AccountException("EMAIL_ALREADY_USED", "Cet email est déjà utilisé par un autre compte.")
            is SignUpResult.InvalidInput -> throw AccountException(VALIDATION_FAILED, res.reason)
            is SignUpResult.Success -> Unit
        }
    }

    context(_: TmsScope)
    private fun session(): Map<String, Any?> = buildSessionResponse(UserController.getProfile())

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
            mapOf(
                "id" to profile.userId.toInt(),
                "firstName" to profile.firstName,
                "lastName" to profile.lastName,
                "email" to profile.email,
                "bio" to profile.bio,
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
