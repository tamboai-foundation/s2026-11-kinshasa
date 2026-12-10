import 'package:flutter/foundation.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:ngoma/core/providers/user_provider.dart';

import 'social_bridge_native.dart';
import 'social_models.dart';
import 'users_bridge_native.dart';

export 'social_models.dart';

/// Limites d'écriture, alignées sur `SocialController` côté natif : une légende
/// de plus de 2200 caractères ou un commentaire de plus de 1000 caractères est
/// refusé. L'interface prévient avant l'enregistrement.
const int maxCaptionLength = 2200;
const int maxCommentLength = 1000;

/// Interface UI <-> TModeler : gestion des utilisateurs (M1 SI, module 1).
/// Lectures synchrones + `Listenable` : l'écran se reconstruit quand les données changent.
/// Remplacer le mock par une implémentation qui s'appuie sur vos modèles TModeler.
abstract class UsersBridge implements Listenable {
  /// Utilisateur connecté.
  SocialUser get me;

  /// Tous les utilisateurs (moi en premier), filtrés par la recherche (nom ou description).
  List<SocialUser> users([String query = '']);
  SocialUser? user(int id);

  /// Nom affichable d'un auteur. Un compte supprimé n'a plus de profil public :
  /// il s'affiche « Compte supprimé », comme dans la messagerie.
  String displayName(int id) => user(id)?.name ?? 'Utilisateur';
  void updateMyProfile({String? name, String? bio});
  Future<void> deleteAccount();
}

/// Interface UI <-> TModeler : publications vidéo, likes, commentaires et réponses (M1 SI, module 3).
abstract class VideoBridge implements Listenable {
  /// Fil « Pour vous » : les publications des autres utilisateurs, la plus récente en premier.
  /// L'exclusion de l'utilisateur connecté est faite par la requête native (règle TModeler
  /// §23.2 : filtre, tri et page dans la requête, jamais après chargement) ; ses publications
  /// se lisent avec [userPosts].
  List<VideoPost> feed();
  List<VideoPost> userPosts(int userId);
  VideoPost publish({required String caption, String? mediaPath});
  void editPost(int postId, String caption);
  void removePost(int postId);

  /// Aime ou n'aime plus (bascule) pour l'utilisateur connecté.
  void toggleLike(int postId);
  List<PostComment> comments(int postId);
  void addComment(int postId, String text, {int? parentId});
  void editComment(int commentId, String text);
  void removeComment(int commentId);
  void toggleCommentLike(int commentId);
}

// Point de bascule mock -> TModeler : remplacer ces deux providers par des implémentations TModeler.
final usersBridgeProvider = Provider<UsersBridge>((ref) {
  final bridge = UsersBridgeNative(
    sessionUser: () {
      final user = ref.read(userProvider);
      return SocialUser(
        id: int.tryParse(user.id) ?? 0,
        name: user.fullName,
      );
    },
  );
  // Connexion / déconnexion : l'annuaire en cache appartient à l'ancienne session.
  ref.listen(userProvider.select((user) => user.id), (previous, next) {
    if (previous != next) bridge.reset();
  });
  ref.onDispose(bridge.dispose);
  return bridge;
});

final videoBridgeProvider = Provider<VideoBridge>((ref) {
  final bridge = VideoBridgeNative(
    meId: () => ref.read(usersBridgeProvider).me.id,
  );
  // Connexion / déconnexion : « Pour vous » et « Mes vidéos » sont propres à
  // une session, le cache du compte précédent ne doit jamais être réaffiché.
  ref.listen(userProvider.select((user) => user.id), (previous, next) {
    if (previous != next) bridge.reset();
  });
  ref.onDispose(bridge.dispose);
  return bridge;
});
