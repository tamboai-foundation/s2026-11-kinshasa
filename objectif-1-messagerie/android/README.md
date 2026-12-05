# NGoma — Android (Flutter + TModeler)

Projet de départ Foundation. UI = chat NGoma complet (auth, splash, inbox, conversation, etc.), charte rouge.

## Lancer
```
flutter pub get
flutter run
```
Build vérifié : `flutter build apk --debug`.

## Écrans (de quoi réaliser le Module 1 SI)
Barre d'onglets en bas : **Messages**, **Vidéos**, **Personnes**, **Profil**.
1. **Gestion des utilisateurs** : inscription / connexion, **Personnes** (liste, recherche, profil d'une personne, écrire un message), **Profil** (modifier son nom et sa description, voir ses vidéos, se déconnecter, supprimer son compte).
2. **Conversations et messages** : la messagerie complète déjà présente (inbox, conversation, envoi, réponse, modification, suppression, réactions).
3. **Publications vidéo et interactions**, façon TikTok : **Vidéos** (fil à défilement vertical, affichage de la photo ou lecture de la vidéo publiée), publier (photo ou vidéo de la galerie, facultatives, + légende ; une légende seule est acceptée), modifier la légende, supprimer, j'aime, commentaires et réponses (aimer, modifier, supprimer les siens), publications des autres, onglet « Mes vidéos ».

Code des nouveaux écrans : `lib/features/social/` ; modèles et ponts : `lib/core/platform/social/` (`UsersBridge`, `VideoBridge` et leurs mocks).

## Ponts natifs et mocks
- Compte : `accountBridgeProvider` utilise `AccountBridgeNative` et le canal `com.ngoma/account`, géré côté Kotlin par `users/flutterBridge/UserMethodChannel.kt`. `account_bridge_mock.dart` reste disponible.
- Messagerie : branchée sur TModeler. `messaging_bridge_provider.dart` renvoie `MessagingBridgeNative` (canal `com.ngoma/messaging`, code Kotlin dans `android/app/src/main/kotlin/ai/tambo/foundation/ngoma/messaging/`). Le mock `messaging_bridge_mock.dart` reste disponible.
- Personnes et vidéos : `lib/core/platform/social/social_bridge.dart` (`UsersBridge`, `VideoBridge`), actuellement avec les mocks de `social_bridge_mock.dart`.

Le code Kotlin du module utilisateur est regroupé dans `android/app/src/main/kotlin/ai/tambo/foundation/ngoma/users/` (`models/`, `controllers/`, `flutterBridge/`, `utils/`). La recherche des destinataires dans la messagerie réutilise `UserController.searchUsers`.

## TModeler
- Dépendance Maven Central : `co.tamboai:TModeler:1.0.1` (`android/app/build.gradle.kts`).
- Init : `android/app/src/main/kotlin/ai/tambo/foundation/ngoma/NGomaTm.kt` (`DB_VERSION` : l'incrémenter repart d'une base vide).
- Exemple de modèle : `models/Note.kt`.

## Charte
Rouge principal `#E0262D` : `packages/ngoma_design/lib/src/foundations/ngoma_colors.dart`.
`NgomaMvpMode` doit rester à `false`.

- Test Git : Kpoviessi Chérias