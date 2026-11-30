package ai.tambo.foundation.ngoma.flutterBridge

import ai.tambo.foundation.ngoma.messaging.flutterBridge.MessagingMethodChannel
import ai.tambo.foundation.ngoma.users.flutterBridge.UserMethodChannel
import io.flutter.embedding.engine.FlutterEngine

object NGomaMethodChannel {
    fun register(engine: FlutterEngine) {
        UserMethodChannel.register(engine)
        // Module 2 · Conversations et messages : com.ngoma/messaging
        MessagingMethodChannel.register(engine)
    }
}
