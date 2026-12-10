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

  // Utilisateurs lus un par un (absents des 100 premiers, ou supprimés) et ceux déjà demandés
  final Map<int, SocialUser> _others = {};
  final Set<int> _asked = {};

  // Recherche faite par le téléphone quand l'annuaire chargé est plein
  String? _searchQuery;
  List<SocialUser>? _searchResults;

  /// Libellés des auteurs sans profil public (comptes supprimés) : le natif
  /// fournit le nom affichable, « Compte supprimé » pour un compte effacé.
  final Map<int, String> _labels = {};
  final Set<int> _labelsAsked = {};
  final Set<int> _labelsPending = {};
  bool _labelsLoading = false;

  bool _started = false;
  bool _loading = false;
  bool _dirty = false;
  int _saving = 0;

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
    final found = all
        .where(
          (u) =>
              u.name.toLowerCase().contains(q) ||
              u.bio.toLowerCase().contains(q),
        )
        .toList();
    // Au-delà des 100 comptes chargés, la recherche du téléphone ajoute ceux qui manquent
    if (_order.length >= _directoryLimit) {
      if (q != _searchQuery) unawaited(_search(q));
      for (final user in _searchResults ?? const <SocialUser>[]) {
        if (!found.any((u) => u.id == user.id)) found.add(user);
      }
    }
    return found;
  }

  @override
  SocialUser? user(int id) {
    _ensureLoaded();
    if (id == me.id) return me;
    final known = _known[id] ?? _others[id];
    // Un auteur absent de l'annuaire (compte supprimé, ou au-delà des 100) est lu à part
    if (known == null && id > 0 && _asked.add(id)) unawaited(_loadUser(id));
    return known;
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
    // Un invité n'a pas de profil : rien ne change à l'écran
    if (current.id <= 0) {
      _fail('updateProfile', 'Connectez-vous pour modifier votre profil.');
      return;
    }
    final previous = _me;
    final updated = SocialUser(
      id: current.id,
      name: name?.trim().isNotEmpty == true ? name!.trim() : current.name,
      bio: bio?.trim() ?? current.bio,
      joinedAt: current.joinedAt,
    );
    _me = updated;
    _known[updated.id] = updated;
    _notify();
    unawaited(_updateProfile(previous, updated));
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
    _clearExtras();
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

      // Pendant un enregistrement, on garde le profil affiché : la réponse de l'enregistrement le remplacera
      final meRaw = results[0];
      if (_saving == 0) {
        _me = meRaw is Map ? _user(Map<String, dynamic>.from(meRaw)) : null;
      }

      final listRaw = results[1] as List<dynamic>?;
      final users = (listRaw ?? const [])
          .map((e) => _user(Map<String, dynamic>.from(e as Map)))
          .toList();
      _known
        ..clear()
        ..addEntries(users.map((u) => MapEntry(u.id, u)));
      _order = users.map((u) => u.id).toList();
      _clearExtras();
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

  Future<void> _loadUser(int id) async {
    try {
      final raw = await _methods.invokeMethod<dynamic>('user', {'userId': id});
      if (raw is Map) {
        _others[id] = _user(Map<String, dynamic>.from(raw));
        _notify();
      }
    } catch (e) {
      _fail('user', e);
    }
  }

  Future<void> _search(String query) async {
    _searchQuery = query;
    _searchResults = null;
    try {
      final raw = await _methods.invokeMethod<List<dynamic>>('list', {
        'query': query,
        'limit': _directoryLimit,
      });
      if (query != _searchQuery) return;
      _searchResults = (raw ?? const [])
          .map((e) => _user(Map<String, dynamic>.from(e as Map)))
          .toList();
      _notify();
    } catch (e) {
      _fail('search', e);
    }
  }

  // On envoie les valeurs gardées à l'écran : un nom vide garde l'ancien nom, comme le mock de Foundation
  Future<void> _updateProfile(SocialUser? previous, SocialUser updated) async {
    _saving++;
    try {
      final raw = await _methods.invokeMethod<dynamic>('updateProfile', {
        'name': updated.name,
        'bio': updated.bio,
      });
      if (raw is! Map) {
        throw PlatformException(code: 'USERS_ERROR', message: 'Profil non enregistré.');
      }
      final saved = _user(Map<String, dynamic>.from(raw));
      _saving--;
      _me = saved;
      _known[saved.id] = saved;
      _notify();
    } catch (e) {
      // Refusé : on remet le profil d'avant, puis on relit celui du téléphone
      _saving--;
      _me = previous;
      _fail('updateProfile', e);
      unawaited(_refresh());
    }
  }

  // ─── Outils ──────────────────────────────────────────────────────────────

  void _clearExtras() {
    _others.clear();
    _asked.clear();
    _searchQuery = null;
    _searchResults = null;
  }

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

  // La date arrive en heure universelle (« Z ») : on l'affiche à l'heure du téléphone
  SocialUser _user(Map<String, dynamic> map) => SocialUser(
    id: (map['id'] as num?)?.toInt() ?? 0,
    name: map['name'] as String? ?? '',
    bio: map['bio'] as String? ?? '',
    joinedAt: DateTime.tryParse(map['joinedAt'] as String? ?? '')?.toLocal(),
  );
}
