package ai.tambo.foundation.ngoma.flutterBridge

import ai.tambo.foundation.ngoma.messaging.flutterBridge.MessagingMethodChannel
import ai.tambo.foundation.ngoma.social.flutterBridge.SocialMethodChannel
import ai.tambo.foundation.ngoma.users.flutterBridge.UserMethodChannel
import ai.tambo.foundation.ngoma.users.flutterBridge.UsersMethodChannel
import io.flutter.embedding.engine.FlutterEngine

object NGomaMethodChannel {
    fun register(engine: FlutterEngine) {
        UserMethodChannel.register(engine)
        // Annuaire des profils publics (nom, description) : com.ngoma/users
        UsersMethodChannel.register(engine)
        // Module 2 · Conversations et messages : com.ngoma/messaging
        MessagingMethodChannel.register(engine)
        // Module 3 · Publications, réactions et commentaires : com.ngoma/social
        SocialMethodChannel.register(engine)
    }
}
