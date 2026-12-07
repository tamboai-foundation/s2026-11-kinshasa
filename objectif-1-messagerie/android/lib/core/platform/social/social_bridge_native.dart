import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

import 'social_bridge.dart';

/// Implémentation native de [VideoBridge] sur le canal `com.ngoma/social`.
///
/// Le contrat Dart est synchrone (les écrans lisent `feed()` et `comments()`
/// directement dans `build`), alors que le canal est asynchrone. Le bridge
/// garde donc un cache local :
///
/// - les lectures renvoient le cache et déclenchent un chargement si besoin ;
/// - les écritures sont appliquées de façon optimiste, puis réconciliées avec
///   le résultat du canal ;
/// - le canal d'événements `com.ngoma/social/events` signale les changements
///   faits ailleurs (like, commentaire, suppression) et provoque un rechargement.
class VideoBridgeNative extends ChangeNotifier implements VideoBridge {
  VideoBridgeNative({required this.meId}) {
    _signals = _events
        .receiveBroadcastStream()
        .cast<String>()
        .listen(_onSignal, onError: (Object e) => _fail('events', e));
    _ensureFeed();
  }

  /// Identifiant de l'utilisateur connecté, pour les mises à jour optimistes.
  final int Function() meId;

  static const _methods = MethodChannel('com.ngoma/social');
  static const _events = EventChannel('com.ngoma/social/events');
  static const _pageSize = 50;
  static const _maxFeed = 200;

  /// Taille d'une tranche de commentaires (bornée nativement à 50).
  static const _commentPage = 50;

  /// Nombre maximal de tranches rechargées d'un coup après une écriture.
  static const _maxCommentsWindow = 200;

  StreamSubscription<String>? _signals;
  bool _disposed = false;

  /// Fil « Pour vous » : chargé sans les publications de l'utilisateur connecté.
  final List<VideoPost> _feed = [];

  /// Mes publications (« Mes vidéos », profil), chargées à part de « Pour vous ».
  final List<VideoPost> _mine = [];
  final Map<int, List<PostComment>> _comments = {};
  final Set<int> _loadingComments = {};

  /// Première page reçue pour la publication (distinguer « chargement » de « vide »).
  final Set<int> _loadedComments = {};

  /// Il reste des commentaires au-delà de ceux déjà chargés.
  final Set<int> _moreComments = {};

  /// Rafraîchissement demandé pendant un chargement : relancé à la fin.
  final Set<int> _commentsRefreshPending = {};

  bool _feedStarted = false;
  bool _feedLoading = false;
  bool _feedDirty = false;
  bool _mineLoading = false;
  bool _mineDirty = false;

  /// Incrémenté à chaque [reset] : les réponses d'un chargement lancé pour
  /// l'ancienne session sont ignorées au lieu de repeupler le cache.
  int _generation = 0;

  /// Identifiants temporaires (négatifs) en attente de confirmation native.
  int _tempId = 0;
  final Set<int> _pendingPosts = {};

  /// Dernière erreur du canal, pour le diagnostic (`null` si tout va bien).
  String? lastError;

  // ─── Lectures ────────────────────────────────────────────────────────────

  @override
  List<VideoPost> feed() {
    _ensureFeed();
    return List<VideoPost>.unmodifiable(_sorted(_feed));
  }

  @override
  List<VideoPost> userPosts(int userId) {
    _ensureFeed();
    final posts = userId == meId()
        ? _mine
        : _feed.where((p) => p.authorId == userId);
    return List<VideoPost>.unmodifiable(_sorted(posts));
  }

  @override
  List<PostComment> comments(int postId) {
    // Publication encore en attente (id temporaire négatif) : elle n'existe pas
    // côté natif, la question n'a pas de sens et le natif répondrait
    // POST_NOT_FOUND. La liste se remplira après l'envoi.
    if (postId < 0 || _pendingPosts.contains(postId)) return const [];
    _ensureComments(postId);
    return List<PostComment>.unmodifiable(_comments[postId] ?? const []);
  }

  @override
  int commentCount(int postId) {
    if (postId < 0 || _pendingPosts.contains(postId)) return 0;
    _ensureComments(postId);
    return (_comments[postId] ?? const <PostComment>[])
        .where((c) => !c.deleted)
        .length;
  }

  @override
  bool commentsLoaded(int postId) => _loadedComments.contains(postId);

  @override
  bool commentsLoading(int postId) => _loadingComments.contains(postId);

  @override
  bool hasMoreComments(int postId) => _moreComments.contains(postId);

  @override
  Future<void> loadMoreComments(int postId) async {
    if (postId < 0 || !_moreComments.contains(postId)) return;
    if (!_loadingComments.add(postId)) return;
    final generation = _generation;
    _notify();
    try {
      final page = await _fetchComments(
        postId,
        _remoteCommentCount(postId),
        _commentPage,
      );
      if (generation != _generation) return;
      final list = _comments.putIfAbsent(postId, () => []);
      for (final comment in page.items) {
        _insertComment(list, comment);
      }
      if (page.hasMore) {
        _moreComments.add(postId);
      } else {
        _moreComments.remove(postId);
      }
      _notify();
    } catch (e) {
      _fail('comments', e);
    } finally {
      _loadingComments.remove(postId);
      _notify();
    }
  }

  // ─── Publications ────────────────────────────────────────────────────────

  @override
  VideoPost publish({required String caption, String? mediaPath}) {
    final optimistic = VideoPost(
      id: -(++_tempId),
      authorId: meId(),
      caption: caption.trim(),
      mediaPath: mediaPath ?? '',
      time: DateTime.now(),
    );
    _pendingPosts.add(optimistic.id);
    _mine.add(optimistic);
    _notify();
    unawaited(_publish(optimistic, caption.trim(), mediaPath));
    return optimistic;
  }

  @override
  void editPost(int postId, String caption) {
    _patchPost(
      postId,
      (p) => p.copyWith(caption: caption.trim(), edited: true),
    );
    unawaited(
      _write('editPost', {'postId': postId, 'caption': caption}, _replacePost),
    );
  }

  @override
  void removePost(int postId) {
    _feed.removeWhere((p) => p.id == postId);
    _mine.removeWhere((p) => p.id == postId);
    _comments.remove(postId);
    _notify();
    unawaited(_removePost(postId));
  }

  @override
  void toggleLike(int postId) {
    final me = meId();
    _patchPost(postId, (p) {
      final likes = {...p.likes};
      if (!likes.remove(me)) likes.add(me);
      return p.copyWith(likes: likes);
    });
    unawaited(
      _write('toggleLike', {'postId': postId}, _replacePost),
    );
  }

  // ─── Commentaires ────────────────────────────────────────────────────────

  @override
  void addComment(int postId, String text, {int? parentId}) {
    final optimistic = PostComment(
      id: -(++_tempId),
      postId: postId,
      authorId: meId(),
      text: text.trim(),
      time: DateTime.now(),
      parentId: parentId,
    );
    _comments.putIfAbsent(postId, () => []).add(optimistic);
    _notify();
    unawaited(_addComment(postId, optimistic, text.trim(), parentId));
  }

  @override
  void editComment(int commentId, String text) {
    final current = _findComment(commentId);
    if (current == null) return;
    _patchComment(
      commentId,
      (c) => c.copyWith(text: text.trim(), edited: true),
    );
    unawaited(
      _write(
        'editComment',
        {'commentId': commentId, 'text': text},
        (raw) => _replaceComment(current.postId, raw),
      ),
    );
  }

  @override
  void removeComment(int commentId) {
    final current = _findComment(commentId);
    if (current == null) return;
    _patchComment(
      commentId,
      (c) => c.copyWith(text: '', deleted: true, likes: const {}),
    );
    unawaited(
      _write(
        'removeComment',
        {'commentId': commentId},
        (_) => _reloadComments(current.postId),
      ),
    );
  }

  @override
  void toggleCommentLike(int commentId) {
    final current = _findComment(commentId);
    if (current == null) return;
    final me = meId();
    _patchComment(commentId, (c) {
      final likes = {...c.likes};
      if (!likes.remove(me)) likes.add(me);
      return c.copyWith(likes: likes);
    });
    unawaited(
      _write(
        'toggleCommentLike',
        {'commentId': commentId},
        (raw) => _replaceComment(current.postId, raw),
      ),
    );
  }

  // ─── Cycle de vie ────────────────────────────────────────────────────────

  /// La session a changé (connexion / déconnexion) : « Pour vous » et
  /// « Mes vidéos » étaient calculés pour l'utilisateur précédent, on repart
  /// d'un cache vide et on recharge pour le nouveau.
  void reset() {
    _generation++;
    _feed.clear();
    _mine.clear();
    _comments.clear();
    _loadingComments.clear();
    _loadedComments.clear();
    _moreComments.clear();
    _commentsRefreshPending.clear();
    _pendingPosts.clear();
    _tempId = 0;
    _feedStarted = false;
    _feedLoading = false;
    _mineLoading = false;
    _feedDirty = false;
    _mineDirty = false;
    lastError = null;
    _ensureFeed();
    _notify();
  }

  @override
  void dispose() {
    _disposed = true;
    _signals?.cancel();
    _signals = null;
    super.dispose();
  }

  // ─── Chargements ─────────────────────────────────────────────────────────

  void _ensureFeed() {
    if (_feedStarted) return;
    _feedStarted = true;
    unawaited(_refreshFeed());
    unawaited(_refreshMine());
  }

  Future<void> _refreshFeed() async {
    if (_feedLoading) {
      _feedDirty = true;
      return;
    }
    _feedLoading = true;
    final generation = _generation;
    try {
      final all = <VideoPost>[];
      var page = await _loadFeedPage(0);
      all.addAll(page);
      while (page.length == _pageSize && all.length < _maxFeed) {
        page = await _loadFeedPage(all.length);
        all.addAll(page);
      }
      // Session changée pendant le chargement : la réponse ne nous concerne plus.
      if (generation != _generation) return;
      _feed
        ..clear()
        ..addAll(all);
      _notify();
    } catch (e) {
      if (generation == _generation) _fail('feed', e);
    } finally {
      _feedLoading = false;
    }
    if (_feedDirty) {
      _feedDirty = false;
      unawaited(_refreshFeed());
    }
  }

  Future<List<VideoPost>> _loadFeedPage(int offset) async {
    final raw = await _methods.invokeMethod<List<dynamic>>('feed', {
      'offset': offset,
      'limit': _pageSize,
      // Le filtre est fait par la requête native, pas après chargement.
      'excludeAuthorId': meId(),
    });
    return (raw ?? const [])
        .map((e) => _post(Map<String, dynamic>.from(e as Map)))
        .toList();
  }

  /// Mes publications : chargées séparément, « Pour vous » ne les contient pas.
  Future<void> _refreshMine() async {
    if (_mineLoading) {
      _mineDirty = true;
      return;
    }
    _mineLoading = true;
    final generation = _generation;
    try {
      final all = <VideoPost>[];
      var page = await _loadUserPostsPage(meId(), 0);
      all.addAll(page);
      while (page.length == _pageSize && all.length < _maxFeed) {
        page = await _loadUserPostsPage(meId(), all.length);
        all.addAll(page);
      }
      // Session changée pendant le chargement : ces publications ne sont plus
      // celles de l'utilisateur connecté.
      if (generation != _generation) return;
      // Conserve les publications optimistes pas encore confirmées.
      final optimistic = _mine.where(
        (p) => p.id < 0 && _pendingPosts.contains(p.id),
      );
      _mine
        ..clear()
        ..addAll(all)
        ..addAll(optimistic);
      _notify();
    } catch (e) {
      if (generation == _generation) _fail('userPosts', e);
    } finally {
      _mineLoading = false;
    }
    if (_mineDirty) {
      _mineDirty = false;
      unawaited(_refreshMine());
    }
  }

  Future<List<VideoPost>> _loadUserPostsPage(int userId, int offset) async {
    final raw = await _methods.invokeMethod<List<dynamic>>('userPosts', {
      'userId': userId,
      'offset': offset,
      'limit': _pageSize,
    });
    return (raw ?? const [])
        .map((e) => _post(Map<String, dynamic>.from(e as Map)))
        .toList();
  }

  void _ensureComments(int postId) {
    if (_loadedComments.contains(postId)) return;
    if (_loadingComments.contains(postId)) return;
    unawaited(_reloadComments(postId));
  }

  /// Recharge la fenêtre déjà affichée : la première page, ou davantage si
  /// l'écran en a demandé plusieurs. Après une écriture, les tranches lues
  /// restent cohérentes sans relire toute la table.
  Future<void> _reloadComments(int postId) async {
    if (!_loadingComments.add(postId)) {
      _commentsRefreshPending.add(postId);
      return;
    }
    final generation = _generation;
    try {
      final wanted = _remoteCommentCount(postId)
          .clamp(_commentPage, _maxCommentsWindow)
          .toInt();
      final collected = <PostComment>[];
      var offset = 0;
      var hasMore = false;
      while (collected.length < wanted) {
        final size = (wanted - collected.length).clamp(1, _commentPage).toInt();
        final page = await _fetchComments(postId, offset, size);
        collected.addAll(page.items);
        hasMore = page.hasMore;
        if (!page.hasMore || page.items.isEmpty) break;
        offset += page.items.length;
      }
      if (generation != _generation) return;
      final list = <PostComment>[];
      for (final comment in collected) {
        _insertComment(list, comment);
      }
      // Ce qui est connu au-delà de la fenêtre (un commentaire tout juste
      // publié) et les envois en attente restent affichés.
      final newest = collected.isEmpty ? -1 : collected.last.id;
      for (final comment in _comments[postId] ?? const <PostComment>[]) {
        if (comment.id < 0 || comment.id > newest) _insertComment(list, comment);
      }
      _comments[postId] = list;
      _loadedComments.add(postId);
      if (hasMore) {
        _moreComments.add(postId);
      } else {
        _moreComments.remove(postId);
      }
      _notify();
    } catch (e) {
      _fail('comments', e);
    } finally {
      _loadingComments.remove(postId);
    }
    if (_commentsRefreshPending.remove(postId)) {
      unawaited(_reloadComments(postId));
    }
  }

  /// Lit une tranche de commentaires par le canal.
  Future<_CommentsPage> _fetchComments(int postId, int offset, int limit) async {
    final raw = await _methods.invokeMethod<Map<dynamic, dynamic>>('comments', {
      'postId': postId,
      'offset': offset,
      'limit': limit,
    });
    final items = ((raw?['items'] as List<dynamic>?) ?? const <dynamic>[])
        .map((e) => _comment(Map<String, dynamic>.from(e as Map)))
        .toList();
    return _CommentsPage(items, raw?['hasMore'] as bool? ?? false);
  }

  /// Nombre de commentaires venus du natif : les envois en attente, d'identifiant
  /// négatif, ne décalent pas la tranche suivante.
  int _remoteCommentCount(int postId) =>
      (_comments[postId] ?? const <PostComment>[]).where((c) => c.id > 0).length;

  /// Insère en gardant l'ordre natif (identifiant croissant, envois en attente
  /// — identifiants négatifs — à la fin).
  void _insertComment(List<PostComment> list, PostComment comment) {
    final index = list.indexWhere((c) => c.id == comment.id);
    if (index >= 0) {
      list[index] = comment;
      return;
    }
    var at = list.length;
    if (comment.id >= 0) {
      for (var i = 0; i < list.length; i++) {
        if (list[i].id < 0 || list[i].id > comment.id) {
          at = i;
          break;
        }
      }
    }
    list.insert(at, comment);
  }

  // ─── Écritures ───────────────────────────────────────────────────────────

  Future<void> _publish(
    VideoPost optimistic,
    String caption,
    String? mediaPath,
  ) async {
    try {
      final raw = await _methods.invokeMethod<dynamic>('publish', {
        'caption': caption,
        'mediaPath': mediaPath,
      });
      final real = _post(Map<String, dynamic>.from(raw as Map));
      _pendingPosts.remove(optimistic.id);
      _mine.removeWhere((p) => p.id == optimistic.id);
      _upsertMine(real);
      _notify();
      unawaited(_refreshFeed());
      unawaited(_refreshMine());
    } catch (e) {
      _pendingPosts.remove(optimistic.id);
      _mine.removeWhere((p) => p.id == optimistic.id);
      _notify();
      _fail('publish', e);
    }
  }

  Future<void> _addComment(
    int postId,
    PostComment optimistic,
    String text,
    int? parentId,
  ) async {
    try {
      final raw = await _methods.invokeMethod<dynamic>('addComment', {
        'postId': postId,
        'text': text,
        'parentId': parentId,
      });
      final real = _comment(Map<String, dynamic>.from(raw as Map));
      final list = _comments.putIfAbsent(postId, () => []);
      final index = list.indexWhere((c) => c.id == optimistic.id);
      if (index >= 0) {
        list[index] = real;
      } else {
        list.add(real);
      }
      _notify();
      unawaited(_reloadComments(postId));
    } catch (e) {
      _comments[postId]?.removeWhere((c) => c.id == optimistic.id);
      _notify();
      _fail('addComment', e);
      unawaited(_reloadComments(postId));
    }
  }

  Future<void> _removePost(int postId) async {
    try {
      await _methods.invokeMethod<void>('removePost', {'postId': postId});
      unawaited(_refreshFeed());
    } catch (e) {
      _fail('removePost', e);
      unawaited(_refreshFeed());
    }
  }

  /// Appelle une méthode et applique la réponse avec [apply].
  Future<void> _write(
    String method,
    Map<String, Object?> args,
    void Function(Object? raw) apply,
  ) async {
    try {
      final raw = await _methods.invokeMethod<dynamic>(method, args);
      apply(raw);
      _notify();
    } catch (e) {
      _fail(method, e);
      unawaited(_refreshFeed());
    }
  }

  void _replacePost(Object? raw) {
    if (raw is! Map) return;
    _upsert(_post(Map<String, dynamic>.from(raw)));
  }

  void _replaceComment(int postId, Object? raw) {
    if (raw is! Map) return;
    _insertComment(
      _comments.putIfAbsent(postId, () => []),
      _comment(Map<String, dynamic>.from(raw)),
    );
  }

  // ─── Signaux ─────────────────────────────────────────────────────────────

  void _onSignal(String signal) {
    if (signal == 'feed' || signal.startsWith('post:') ||
        signal.startsWith('profile:')) {
      unawaited(_refreshFeed());
      unawaited(_refreshMine());
      return;
    }
    if (signal.startsWith('comments:')) {
      final postId = int.tryParse(signal.substring('comments:'.length));
      if (postId != null && _comments.containsKey(postId)) {
        unawaited(_reloadComments(postId));
      }
    }
  }

  // ─── Cache ───────────────────────────────────────────────────────────────

  List<VideoPost> _sorted(Iterable<VideoPost> posts) =>
      posts.toList()..sort((a, b) => b.time.compareTo(a.time));

  /// Range la publication dans la liste qui la concerne : la mienne ou « Pour vous ».
  void _upsert(VideoPost post) {
    if (post.authorId == meId()) {
      _feed.removeWhere((p) => p.id == post.id);
      _upsertMine(post);
      return;
    }
    _mine.removeWhere((p) => p.id == post.id);
    final index = _feed.indexWhere((p) => p.id == post.id);
    if (index >= 0) {
      _feed[index] = post;
    } else {
      _feed.add(post);
    }
  }

  void _upsertMine(VideoPost post) {
    final index = _mine.indexWhere((p) => p.id == post.id);
    if (index >= 0) {
      _mine[index] = post;
    } else {
      _mine.add(post);
    }
  }

  void _patchPost(int postId, VideoPost Function(VideoPost) change) {
    var changed = false;
    for (final list in [_feed, _mine]) {
      final index = list.indexWhere((p) => p.id == postId);
      if (index < 0) continue;
      list[index] = change(list[index]);
      changed = true;
    }
    if (changed) _notify();
  }

  PostComment? _findComment(int commentId) {
    for (final list in _comments.values) {
      for (final comment in list) {
        if (comment.id == commentId) return comment;
      }
    }
    return null;
  }

  void _patchComment(
    int commentId,
    PostComment Function(PostComment) change,
  ) {
    for (final list in _comments.values) {
      final index = list.indexWhere((c) => c.id == commentId);
      if (index >= 0) {
        list[index] = change(list[index]);
        _notify();
        return;
      }
    }
  }

  void _notify() {
    if (!_disposed) notifyListeners();
  }

  void _fail(String operation, Object error) {
    lastError = error is PlatformException
        ? '${error.code}: ${error.message}'
        : error.toString();
    debugPrint('[social] $operation -> $lastError');
    _notify();
  }

  // ─── DTO ─────────────────────────────────────────────────────────────────

  VideoPost _post(Map<String, dynamic> map) => VideoPost(
    id: (map['id'] as num?)?.toInt() ?? 0,
    authorId: (map['authorId'] as num?)?.toInt() ?? 0,
    caption: map['caption'] as String? ?? '',
    mediaPath: map['mediaPath'] as String? ?? '',
    time: DateTime.tryParse(map['time'] as String? ?? '') ?? DateTime.now(),
    edited: map['edited'] as bool? ?? false,
    likes: _ids(map['likes']),
  );

  PostComment _comment(Map<String, dynamic> map) => PostComment(
    id: (map['id'] as num?)?.toInt() ?? 0,
    postId: (map['postId'] as num?)?.toInt() ?? 0,
    authorId: (map['authorId'] as num?)?.toInt() ?? 0,
    text: map['text'] as String? ?? '',
    time: DateTime.tryParse(map['time'] as String? ?? '') ?? DateTime.now(),
    parentId: (map['parentId'] as num?)?.toInt(),
    edited: map['edited'] as bool? ?? false,
    deleted: map['deleted'] as bool? ?? false,
    likes: _ids(map['likes']),
  );

  Set<int> _ids(Object? raw) => raw is List
      ? raw.map((e) => (e as num).toInt()).toSet()
      : <int>{};
}

/// Une tranche de commentaires : les éléments lus et l'indication qu'une autre existe.
class _CommentsPage {
  const _CommentsPage(this.items, this.hasMore);

  final List<PostComment> items;
  final bool hasMore;
}
