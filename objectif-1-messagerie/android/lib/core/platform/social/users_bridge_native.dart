import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

import 'social_bridge.dart';

/// Implémentation native de [UsersBridge] sur le canal `com.ngoma/users`.
///
/// Même principe que [VideoBridgeNative] : le contrat Dart est synchrone alors
/// que le canal est asynchrone, donc l'annuaire est mis en cache en mémoire.
///
/// - [sessionUser] fournit l'identité de la session (canal `com.ngoma/account`)
///   utilisée tant que le canal utilisateurs n'a pas répondu : l'écran ne voit
///   jamais un identifiant provisoire.
/// - les lectures renvoient le cache et déclenchent un chargement ;
/// - les écritures sont optimistes puis réconciliées ;
/// - le canal `com.ngoma/users/events` provoque un rechargement après une
///   modification faite ailleurs.
class UsersBridgeNative extends ChangeNotifier implements UsersBridge {
  UsersBridgeNative({required this.sessionUser}) {
    _signals = _events
        .receiveBroadcastStream()
        .cast<String>()
        .listen((_) => _refresh(), onError: (Object e) => _fail('events', e));
    _ensureLoaded();
  }

  /// Identité de secours issue de la session d'authentification.
  final SocialUser Function() sessionUser;

  static const _methods = MethodChannel('com.ngoma/users');
  static const _events = EventChannel('com.ngoma/users/events');
  static const _directoryLimit = 100;

  StreamSubscription<String>? _signals;
  bool _disposed = false;

  SocialUser? _me;
  final Map<int, SocialUser> _known = {};
  List<int> _order = const [];

  /// Libellés des auteurs sans profil public (comptes supprimés) : le natif
  /// fournit le nom affichable, « Compte supprimé » pour un compte effacé.
  final Map<int, String> _labels = {};
  final Set<int> _labelsAsked = {};
  final Set<int> _labelsPending = {};
  bool _labelsLoading = false;

  bool _started = false;
  bool _loading = false;
  bool _dirty = false;

  /// Dernière erreur du canal, pour le diagnostic (`null` si tout va bien).
  String? lastError;

  // ─── Lectures ────────────────────────────────────────────────────────────

  @override
  SocialUser get me {
    _ensureLoaded();
    return _me ?? sessionUser();
  }

  @override
  List<SocialUser> users([String query = '']) {
    _ensureLoaded();
    final me = this.me;
    final all = <SocialUser>[me];
    for (final id in _order) {
      final user = _known[id];
      if (user != null && user.id != me.id) all.add(user);
    }
    final q = query.trim().toLowerCase();
    if (q.isEmpty) return all;
    return all
        .where(
          (u) =>
              u.name.toLowerCase().contains(q) ||
              u.bio.toLowerCase().contains(q),
        )
        .toList();
  }

  @override
  SocialUser? user(int id) {
    _ensureLoaded();
    if (id == me.id) return me;
    return _known[id];
  }

  /// Le nom vient de l'annuaire ; pour un auteur absent (compte supprimé) il
  /// est demandé au natif, sinon l'écran garde son libellé par défaut.
  @override
  String displayName(int id) {
    final known = user(id);
    if (known != null) return known.name;
    _askLabel(id);
    return _labels[id] ?? 'Utilisateur';
  }

  // ─── Écriture ────────────────────────────────────────────────────────────

  @override
  void updateMyProfile({String? name, String? bio}) {
    final current = me;
    final updated = SocialUser(
      id: current.id,
      name: name?.trim().isNotEmpty == true ? name!.trim() : current.name,
      bio: bio?.trim() ?? current.bio,
      joinedAt: current.joinedAt,
    );
    _me = updated;
    _known[updated.id] = updated;
    _notify();
    unawaited(_updateProfile(updated, name, bio));
  }

  @override
  Future<void> deleteAccount() async {
    // L'écran a déjà supprimé le compte via le canal `com.ngoma/account`.
    // On vide seulement le cache local ; l'échec éventuel est sans conséquence.
    try {
      await _methods.invokeMethod<void>('deleteAccount');
    } catch (e) {
      _fail('deleteAccount', e);
    }
    _reset();
  }

  // ─── Cycle de vie ────────────────────────────────────────────────────────

  /// La session a changé (connexion / déconnexion) : le cache n'est plus valable.
  void reset() {
    _reset();
    _notify();
  }

  void _reset() {
    _me = null;
    _known.clear();
    _order = const [];
    _started = false;
    _ensureLoaded();
  }

  @override
  void dispose() {
    _disposed = true;
    _signals?.cancel();
    _signals = null;
    super.dispose();
  }

  // ─── Chargements ─────────────────────────────────────────────────────────

  void _ensureLoaded() {
    if (_started) return;
    _started = true;
    unawaited(_refresh());
  }

  Future<void> _refresh() async {
    if (_loading) {
      _dirty = true;
      return;
    }
    _loading = true;
    try {
      final results = await Future.wait<Object?>([
        _methods.invokeMethod<dynamic>('me'),
        _methods.invokeMethod<List<dynamic>>('list', {
          'query': '',
          'limit': _directoryLimit,
        }),
      ]);

      final meRaw = results[0];
      if (meRaw is Map) _me = _user(Map<String, dynamic>.from(meRaw));

      final listRaw = results[1] as List<dynamic>?;
      final users = (listRaw ?? const [])
          .map((e) => _user(Map<String, dynamic>.from(e as Map)))
          .toList();
      _known
        ..clear()
        ..addEntries(users.map((u) => MapEntry(u.id, u)));
      _order = users.map((u) => u.id).toList();
      _notify();
    } catch (e) {
      _fail('refresh', e);
    } finally {
      _loading = false;
    }
    if (_dirty) {
      _dirty = false;
      unawaited(_refresh());
    }
  }

  /// Demande les libellés manquants par lots : un seul aller-retour, même
  /// quand l'écran affiche plusieurs auteurs.
  void _askLabel(int id) {
    if (_labels.containsKey(id) || _labelsAsked.contains(id)) return;
    _labelsAsked.add(id);
    _labelsPending.add(id);
    if (_labelsLoading) return;
    _labelsLoading = true;
    unawaited(_loadLabels());
  }

  Future<void> _loadLabels() async {
    try {
      while (_labelsPending.isNotEmpty) {
        final ids = _labelsPending.toList();
        _labelsPending.clear();
        final raw = await _methods.invokeMethod<Map<dynamic, dynamic>>('names', {
          'userIds': ids,
        });
        if (raw == null) continue;
        var changed = false;
        raw.forEach((key, value) {
          final id = key is int ? key : int.tryParse('$key');
          if (id == null || value is! String) return;
          _labels[id] = value;
          changed = true;
        });
        if (changed) _notify();
      }
    } catch (e) {
      // Réessai possible au prochain affichage.
      _labelsAsked.removeAll(_labelsPending);
      _fail('names', e);
    } finally {
      _labelsLoading = false;
    }
  }

  Future<void> _updateProfile(SocialUser optimistic, String? name, String? bio) async {
    try {
      final raw = await _methods.invokeMethod<dynamic>('updateProfile', {
        'name': name ?? optimistic.name,
        'bio': bio ?? optimistic.bio,
      });
      if (raw is Map) {
        final saved = _user(Map<String, dynamic>.from(raw));
        _me = saved;
        _known[saved.id] = saved;
        _notify();
      }
    } catch (e) {
      _fail('updateProfile', e);
      _me = null;
      unawaited(_refresh());
    }
  }

  // ─── Outils ──────────────────────────────────────────────────────────────

  void _notify() {
    if (!_disposed) notifyListeners();
  }

  void _fail(String operation, Object error) {
    lastError = error is PlatformException
        ? '${error.code}: ${error.message}'
        : error.toString();
    debugPrint('[users] $operation -> $lastError');
    _notify();
  }

  SocialUser _user(Map<String, dynamic> map) => SocialUser(
    id: (map['id'] as num?)?.toInt() ?? 0,
    name: map['name'] as String? ?? '',
    bio: map['bio'] as String? ?? '',
    joinedAt: DateTime.tryParse(map['joinedAt'] as String? ?? ''),
  );
}
