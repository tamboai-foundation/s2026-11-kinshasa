import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:image_picker/image_picker.dart';
import 'package:ngoma/core/platform/social/social_bridge.dart';
import 'package:ngoma/core/platform/social/social_bridge_native.dart';
import 'package:ngoma/core/route_observer.dart';
import 'package:video_player/video_player.dart';
import 'package:ngoma_design/ngoma_design.dart';

import 'social_widgets.dart';

/// Fil de vidéos façon TikTok (M1 SI, module 3) : défilement vertical page par page, publier, aimer, commenter,
/// modifier et supprimer ses vidéos. Une vidéo publiée depuis la galerie est lue ; sans fichier, carte colorée.
/// Règle de vue : « Pour vous » ne montre que les publications des autres ; les publications de l'utilisateur
/// concerné figurent uniquement dans « Mes vidéos ».
class VideosScreen extends ConsumerStatefulWidget {
  const VideosScreen({super.key});

  @override
  ConsumerState<VideosScreen> createState() => _VideosScreenState();
}

class _VideosScreenState extends ConsumerState<VideosScreen> with RouteAware {
  bool _mineOnly = false;
  int _page = 0;
  final PageController _controller = PageController();

  VideoBridge? _bridge;
  String? _shownError;

  /// Faux quand une autre page couvre l'écran (publication, profil…) : le son
  /// de la vidéo doit s'arrêter, pas continuer derrière.
  bool _covered = false;
  ModalRoute<dynamic>? _route;

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    final route = ModalRoute.of(context);
    if (route != _route) {
      if (_route is PageRoute) appRouteObserver.unsubscribe(this);
      _route = route;
      if (route is PageRoute) appRouteObserver.subscribe(this, route);
    }
    final bridge = ref.read(videoBridgeProvider);
    if (identical(bridge, _bridge)) return;
    _bridge?.removeListener(_reportError);
    _bridge = bridge..addListener(_reportError);
  }

  @override
  void didPushNext() {
    if (mounted) setState(() => _covered = true);
  }

  @override
  void didPopNext() {
    if (mounted) setState(() => _covered = false);
  }

  /// Une écriture refusée par le natif (média trop volumineux, commentaire
  /// supprimé entre-temps, session fermée…) ne doit pas passer inaperçue : le
  /// bridge publie son dernier message, affiché une seule fois par erreur.
  void _reportError() {
    final bridge = _bridge;
    // L'erreur est consommée : un ancien refus (média trop volumineux…) ne se
    // réaffiche pas au prochain j'aime ni sur un écran reconstruit.
    final error = bridge is VideoBridgeNative ? bridge.takeLastError() : null;
    if (error == null) {
      // Message déjà montré : le même refus doit pouvoir s'afficher encore.
      _shownError = null;
      return;
    }
    if (error == _shownError) return;
    _shownError = error;
    final separator = error.indexOf(': ');
    final message = separator < 0 ? error : error.substring(separator + 2);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      ScaffoldMessenger.maybeOf(context)?.showSnackBar(
        SnackBar(content: Text(message)),
      );
    });
  }

  @override
  void dispose() {
    if (_route is PageRoute) appRouteObserver.unsubscribe(this);
    _bridge?.removeListener(_reportError);
    _controller.dispose();
    super.dispose();
  }

  /// Changement d'onglet : la liste change de nature (les autres / les miennes).
  /// On revient sur la première page, sinon le `PageView` garde l'index de
  /// l'ancienne liste et continue d'afficher une publication qui n'appartient
  /// pas à l'onglet choisi.
  void _selectTab(bool mine) {
    if (_mineOnly == mine) return;
    setState(() {
      _mineOnly = mine;
      _page = 0;
    });
    if (_controller.hasClients) _controller.jumpToPage(0);
  }

  Future<void> _openProfile(int userId) async {
    setState(() => _covered = true);
    await context.push('/people/$userId');
    if (mounted) setState(() => _covered = false);
  }

  Future<void> _openComments(int postId) async {
    await showCommentsSheet(context, postId, onOpenProfile: _openProfile);
  }

  Future<void> _publish() async {
    setState(() => _covered = true);
    final published = await Navigator.of(context).push<bool>(
      MaterialPageRoute(fullscreenDialog: true, builder: (_) => const PublishScreen()),
    );
    if (mounted) setState(() => _covered = false);
    if (published == true && mounted) {
      // La publication est la sienne : elle n'apparaît que dans « Mes vidéos ».
      setState(() {
        _mineOnly = true;
        _page = 0;
      });
      if (_controller.hasClients) _controller.jumpToPage(0);
    }
  }

  @override
  Widget build(BuildContext context) {
    final bridge = ref.watch(videoBridgeProvider);
    final users = ref.watch(usersBridgeProvider);
    return Scaffold(
      backgroundColor: Colors.black,
      body: ListenableBuilder(
        listenable: Listenable.merge([bridge, users]),
        builder: (context, _) {
          final posts = _mineOnly ? bridge.userPosts(users.me.id) : bridge.feed();
          return Stack(
            children: [
              if (posts.isEmpty)
                Center(
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Text(
                        _mineOnly ? "Vous n'avez rien publié pour l'instant." : 'Aucune vidéo pour le moment.',
                        style: const TextStyle(color: Colors.white70),
                      ),
                      const SizedBox(height: 12),
                      FilledButton(onPressed: _publish, child: const Text('Publier une vidéo')),
                    ],
                  ),
                )
              else
                PageView.builder(
                  controller: _controller,
                  scrollDirection: Axis.vertical,
                  itemCount: posts.length,
                  onPageChanged: (i) => setState(() => _page = i),
                  // Clé explicite : une publication d'un onglet ne réutilise
                  // jamais l'élément (et l'état de lecture) de l'autre onglet.
                  itemBuilder: (context, i) => _VideoPage(
                    key: ValueKey('${_mineOnly ? 'mine' : 'feed'}-${posts[i].id}'),
                    post: posts[i],
                    active: i == _page && !_covered,
                    bridge: bridge,
                    users: users,
                    onOpenProfile: _openProfile,
                    onOpenComments: _openComments,
                  ),
                ),
              SafeArea(
                child: Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
                  child: Row(
                    children: [
                      const SizedBox(width: 90),
                      Expanded(
                        child: Row(
                          mainAxisAlignment: MainAxisAlignment.center,
                          children: [
                            _TopTab(label: 'Pour vous', on: !_mineOnly, onTap: () => _selectTab(false)),
                            const SizedBox(width: 18),
                            _TopTab(label: 'Mes vidéos', on: _mineOnly, onTap: () => _selectTab(true)),
                          ],
                        ),
                      ),
                      FilledButton(
                        style: FilledButton.styleFrom(
                          backgroundColor: NgomaColors.brand,
                          padding: const EdgeInsets.symmetric(horizontal: 14),
                          minimumSize: const Size(0, 34),
                        ),
                        onPressed: _publish,
                        child: const Text('+ Publier', style: TextStyle(fontSize: 13)),
                      ),
                    ],
                  ),
                ),
              ),
            ],
          );
        },
      ),
    );
  }
}

class _TopTab extends StatelessWidget {
  final String label;
  final bool on;
  final VoidCallback onTap;

  const _TopTab({required this.label, required this.on, required this.onTap});

  @override
  Widget build(BuildContext context) => GestureDetector(
    onTap: onTap,
    child: Text(
      label,
      style: TextStyle(
        color: Colors.white.withValues(alpha: on ? 1 : 0.6),
        fontWeight: FontWeight.w700,
        fontSize: 15,
        decoration: on ? TextDecoration.underline : null,
        decorationColor: Colors.white,
      ),
    ),
  );
}

/// Dialogue de modification de la légende.
/// Le contrôleur appartient au dialogue : il est libéré quand le champ est
/// réellement démonté, pas quand le `showDialog` rend la main (le champ reste
/// monté pendant l'animation de fermeture, le libérer avant le fait planter).
class _CaptionDialog extends StatefulWidget {
  final String initial;

  /// Vrai quand la publication a un média : une légende vide reste alors
  /// valide. Sans média, la légende vide ne s'enregistre pas.
  final bool allowEmpty;

  const _CaptionDialog({required this.initial, required this.allowEmpty});

  @override
  State<_CaptionDialog> createState() => _CaptionDialogState();
}

class _CaptionDialogState extends State<_CaptionDialog> {
  late final TextEditingController _controller = TextEditingController(
    text: widget.initial,
  );
  String? _error;

  @override
  void dispose() {
    _controller.dispose();
    super.dispose();
  }

  /// Contrôles locaux avant l'écriture : l'utilisateur voit pourquoi, le
  /// dialogue reste ouvert et l'ancienne légende est conservée.
  void _save() {
    final text = _controller.text.trim();
    if (text.isEmpty && !widget.allowEmpty) {
      setState(() => _error = 'La légende ne doit pas être vide sans média.');
      return;
    }
    if (text.length > maxCaptionLength) {
      setState(
        () => _error =
            'La légende ne doit pas dépasser $maxCaptionLength caractères.',
      );
      return;
    }
    Navigator.pop(context, text);
  }

  @override
  Widget build(BuildContext context) => AlertDialog(
    title: const Text('Modifier la légende'),
    content: TextField(
      controller: _controller,
      autofocus: true,
      maxLength: maxCaptionLength,
      maxLengthEnforcement: MaxLengthEnforcement.none,
      onChanged: (_) {
        if (_error != null) setState(() => _error = null);
      },
      // 3 lignes : le message entier s'affiche, sans « … » à la fin.
      decoration: InputDecoration(errorText: _error, errorMaxLines: 3),
    ),
    actions: [
      TextButton(
        onPressed: () => Navigator.pop(context),
        child: const Text('Annuler'),
      ),
      TextButton(onPressed: _save, child: const Text('Enregistrer')),
    ],
  );
}

class _VideoPage extends StatelessWidget {
  final VideoPost post;
  final bool active;
  final VideoBridge bridge;
  final UsersBridge users;
  final ValueChanged<int> onOpenProfile;
  final ValueChanged<int> onOpenComments;

  const _VideoPage({
    super.key,
    required this.post,
    required this.active,
    required this.bridge,
    required this.users,
    required this.onOpenProfile,
    required this.onOpenComments,
  });

  Future<void> _edit(BuildContext context) async {
    final caption = await showDialog<String>(
      context: context,
      builder: (context) =>
          _CaptionDialog(initial: post.caption, allowEmpty: post.hasMedia),
    );
    if (caption != null) bridge.editPost(post.id, caption);
  }

  Future<void> _remove(BuildContext context) async {
    final ok = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('Supprimer cette vidéo ?'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(context, false), child: const Text('Annuler')),
          TextButton(onPressed: () => Navigator.pop(context, true), child: const Text('Supprimer')),
        ],
      ),
    );
    if (ok == true) bridge.removePost(post.id);
  }

  @override
  Widget build(BuildContext context) {
    final me = users.me.id;
    final author = users.displayName(post.authorId);
    final liked = post.likes.contains(me);
    // Compteur fourni avec la publication : la page n'ouvre plus la liste des
    // commentaires pour l'afficher (un appel natif par page du fil).
    final count = post.commentCount;
    return Stack(
      fit: StackFit.expand,
      children: [
        if (post.hasMedia && post.isImage)
          ColoredBox(
            color: Colors.black,
            // Décodage à la taille de l'écran : une photo de 4000 px ne prend
            // pas ~48 Mo de mémoire pour un cadre de 1080 px.
            child: Image.file(
              File(post.mediaPath),
              fit: BoxFit.contain,
              cacheWidth:
                  (MediaQuery.sizeOf(context).width * MediaQuery.devicePixelRatioOf(context)).round(),
            ),
          )
        else if (post.hasMedia)
          _PostVideo(path: post.mediaPath, active: active)
        else
          Container(
            decoration: BoxDecoration(gradient: postGradient(post.id)),
            alignment: Alignment.center,
            padding: const EdgeInsets.symmetric(horizontal: 40),
            child: Text(
              post.caption,
              textAlign: TextAlign.center,
              style: const TextStyle(color: Colors.white, fontSize: 26, fontWeight: FontWeight.w800),
            ),
          ),
        Positioned(
          left: 0,
          right: 0,
          bottom: 0,
          child: Container(
            padding: const EdgeInsets.fromLTRB(16, 30, 80, 20),
            decoration: const BoxDecoration(
              gradient: LinearGradient(
                begin: Alignment.topCenter,
                end: Alignment.bottomCenter,
                colors: [Colors.transparent, Color(0x99000000)],
              ),
            ),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                GestureDetector(
                  onTap: () => onOpenProfile(post.authorId),
                  child: Row(
                    children: [
                      SocialAvatar(name: author, size: 32),
                      const SizedBox(width: 8),
                      Text(author, style: const TextStyle(color: Colors.white, fontWeight: FontWeight.w700)),
                      const SizedBox(width: 8),
                      Text(
                        timeAgo(post.time) + (post.edited ? ' · modifié' : ''),
                        style: const TextStyle(color: Colors.white70, fontSize: 12),
                      ),
                    ],
                  ),
                ),
                if (post.hasMedia && post.caption.isNotEmpty)
                  Padding(
                    padding: const EdgeInsets.only(top: 6),
                    child: Text(post.caption, style: const TextStyle(color: Colors.white)),
                  ),
              ],
            ),
          ),
        ),
        Positioned(
          right: 12,
          bottom: 90,
          child: Column(
            children: [
              _Action(
                icon: liked ? '❤️' : '🤍',
                label: '${post.likes.length}',
                onTap: () => bridge.toggleLike(post.id),
              ),
              const SizedBox(height: 18),
              _Action(
                icon: '💬',
                label: '$count',
                onTap: () => onOpenComments(post.id),
              ),
              if (post.authorId == me) ...[
                const SizedBox(height: 18),
                PopupMenuButton<String>(
                  icon: const Icon(Icons.more_vert, color: Colors.white, size: 30),
                  onSelected: (v) => v == 'edit' ? _edit(context) : _remove(context),
                  itemBuilder: (_) => const [
                    PopupMenuItem(value: 'edit', child: Text('Modifier la légende')),
                    PopupMenuItem(value: 'delete', child: Text('Supprimer la vidéo')),
                  ],
                ),
              ],
            ],
          ),
        ),
      ],
    );
  }
}

class _Action extends StatelessWidget {
  final String icon;
  final String label;
  final VoidCallback onTap;

  const _Action({required this.icon, required this.label, required this.onTap});

  @override
  Widget build(BuildContext context) => GestureDetector(
    onTap: onTap,
    behavior: HitTestBehavior.opaque,
    child: Column(
      children: [
        Text(icon, style: const TextStyle(fontSize: 30)),
        Text(label, style: const TextStyle(color: Colors.white, fontWeight: FontWeight.w700, fontSize: 12)),
      ],
    ),
  );
}

/// Lecture de la vidéo publiée (fichier local) quand la page est visible.
class _PostVideo extends StatefulWidget {
  final String path;
  final bool active;

  const _PostVideo({required this.path, required this.active});

  @override
  State<_PostVideo> createState() => _PostVideoState();
}

class _PostVideoState extends State<_PostVideo> {
  /// Un seul lecteur vit à la fois : la page visible. Les pages voisines que
  /// le `PageView` garde en mémoire n'ouvrent pas de décodeur, sinon le
  /// matériel (limité en décodeurs H.264) refuse la lecture et l'écran reste
  /// sur l'indicateur de chargement.
  VideoPlayerController? _controller;
  bool _ready = false;

  @override
  void initState() {
    super.initState();
    if (widget.active) _start();
  }

  /// Ouvre et démarre le lecteur (une seule fois par page active).
  Future<void> _start() async {
    final current = _controller;
    if (current != null) {
      if (_ready) await current.play();
      return;
    }
    final controller = VideoPlayerController.file(File(widget.path));
    _controller = controller;
    try {
      await controller.initialize();
      await controller.setLooping(true);
      if (!mounted || _controller != controller) return;
      if (widget.active) await controller.play();
      if (!mounted || _controller != controller) return;
      setState(() => _ready = true);
    } catch (error) {
      debugPrint('Lecture vidéo impossible (${widget.path}) : $error');
    }
  }

  /// Libère le décodeur : la page n'est plus visible.
  void _stop() {
    final controller = _controller;
    _controller = null;
    _ready = false;
    controller?.pause();
    controller?.dispose();
    if (mounted) setState(() {});
  }

  @override
  void didUpdateWidget(covariant _PostVideo old) {
    super.didUpdateWidget(old);
    // Seul le passage de « page inactive » à « page active » démarre la
    // lecture. Avant, toute reconstruction (j'aime, commentaire, reprise du
    // fil) rappelait play() et une vidéo mise en pause repartait seule.
    if (widget.active && !old.active) {
      _start();
    } else if (!widget.active && old.active && _controller != null) {
      _stop();
    }
  }

  @override
  void dispose() {
    final controller = _controller;
    _controller = null;
    // Couper le son avant de libérer : quitter l'écran ne doit pas laisser la
    // piste audio jouer derrière.
    controller?.pause();
    controller?.dispose();
    super.dispose();
  }

  /// Pause ou reprise : un appui sur l'image de la vidéo visible.
  Future<void> _togglePlay() async {
    final controller = _controller;
    if (controller == null || !_ready) return;
    if (controller.value.isPlaying) {
      await controller.pause();
    } else {
      await controller.play();
    }
    // Met à jour l'icône « lecture » affichée au centre.
    if (mounted) setState(() {});
  }

  @override
  Widget build(BuildContext context) {
    final controller = _controller;
    if (!_ready || controller == null) {
      return const ColoredBox(
        color: Colors.black,
        child: Center(child: CircularProgressIndicator(color: Colors.white)),
      );
    }
    final playing = controller.value.isPlaying;
    return ColoredBox(
      color: Colors.black,
      child: Stack(
        fit: StackFit.expand,
        children: [
          GestureDetector(
            behavior: HitTestBehavior.opaque,
            onTap: _togglePlay,
            child: Center(
              child: AspectRatio(
                aspectRatio: controller.value.aspectRatio,
                child: VideoPlayer(controller),
              ),
            ),
          ),
          // Repère visuel seulement : l'appui passe sur la vidéo.
          if (!playing)
            IgnorePointer(
              child: Center(
                child: Container(
                  padding: const EdgeInsets.all(14),
                  decoration: const BoxDecoration(color: Colors.black45, shape: BoxShape.circle),
                  child: const Icon(Icons.play_arrow, color: Colors.white, size: 44),
                ),
              ),
            ),
        ],
      ),
    );
  }
}

/// Commentaires et réponses d'une publication : ajouter, répondre, aimer, modifier et supprimer les siens.
Future<void> showCommentsSheet(
  BuildContext context,
  int postId, {
  required ValueChanged<int> onOpenProfile,
}) =>
    showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      showDragHandle: true,
      builder: (context) => _CommentsSheet(postId: postId, onOpenProfile: onOpenProfile),
    );

class _CommentsSheet extends ConsumerStatefulWidget {
  final int postId;
  final ValueChanged<int> onOpenProfile;

  const _CommentsSheet({required this.postId, required this.onOpenProfile});

  @override
  ConsumerState<_CommentsSheet> createState() => _CommentsSheetState();
}

class _CommentsSheetState extends ConsumerState<_CommentsSheet> {
  final TextEditingController _text = TextEditingController();
  PostComment? _replyTo;
  PostComment? _editing;

  @override
  void dispose() {
    _text.dispose();
    super.dispose();
  }

  void _submit(VideoBridge bridge) {
    final value = _text.text.trim();
    if (value.isEmpty) return;
    if (value.length > maxCommentLength) {
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(
            'Le commentaire ne doit pas dépasser $maxCommentLength caractères '
            '(${value.length} saisis).',
          ),
        ),
      );
      return;
    }
    final editing = _editing;
    final reply = _replyTo;
    if (editing != null) {
      bridge.editComment(editing.id, value);
    } else {
      bridge.addComment(widget.postId, value, parentId: reply == null ? null : (reply.parentId ?? reply.id));
    }
    setState(() {
      _text.clear();
      _replyTo = null;
      _editing = null;
    });
  }

  @override
  Widget build(BuildContext context) {
    final bridge = ref.watch(videoBridgeProvider);
    final users = ref.watch(usersBridgeProvider);
    final me = users.me.id;
    String name(int id) => users.displayName(id);
    return Padding(
      padding: EdgeInsets.only(bottom: MediaQuery.of(context).viewInsets.bottom),
      child: SizedBox(
        height: MediaQuery.of(context).size.height * 0.7,
        child: ListenableBuilder(
          // Aussi l'annuaire : le nom d'un auteur lu à part (ex. « Compte supprimé ») s'affiche dès qu'il arrive
          listenable: Listenable.merge([bridge, users]),
          builder: (context, _) {
            final all = bridge.comments(widget.postId);
            // Une seule passe : réponses visibles groupées par parent. Avant,
            // chaque commentaire relisait toute la liste (n² comparaisons à
            // chaque reconstruction de la feuille).
            final replies = <int, List<PostComment>>{};
            for (final c in all) {
              final parent = c.parentId;
              if (!c.deleted && parent != null) {
                replies.putIfAbsent(parent, () => []).add(c);
              }
            }
            final visible = all
                .where((c) => !c.deleted || replies.containsKey(c.id))
                .toList();
            final roots = visible.where((c) => c.parentId == null).toList();

            Widget line(PostComment c) => Padding(
              padding: const EdgeInsets.symmetric(vertical: 6),
              child: Row(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  GestureDetector(
                    onTap: () {
                      Navigator.pop(context);
                      widget.onOpenProfile(c.authorId);
                    },
                    child: SocialAvatar(name: name(c.authorId), size: 32),
                  ),
                  const SizedBox(width: 10),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        GestureDetector(
                          onTap: () {
                            Navigator.pop(context);
                            widget.onOpenProfile(c.authorId);
                          },
                          child: Text(
                            '${name(c.authorId)}  ·  ${timeAgo(c.time)}${c.edited ? ' · modifié' : ''}',
                            style: const TextStyle(fontSize: 13, fontWeight: FontWeight.w600),
                          ),
                        ),
                        if (c.deleted)
                          const Text('Commentaire supprimé', style: TextStyle(fontStyle: FontStyle.italic))
                        else ...[
                          Text(c.text),
                          Wrap(
                            spacing: 14,
                            children: [
                              GestureDetector(
                                onTap: () => bridge.toggleCommentLike(c.id),
                                child: Text('${c.likes.contains(me) ? '❤️' : '🤍'} ${c.likes.length}', style: const TextStyle(fontSize: 12)),
                              ),
                              GestureDetector(
                                onTap: () => setState(() {
                                  _replyTo = c;
                                  _editing = null;
                                }),
                                child: const Text('Répondre', style: TextStyle(fontSize: 12)),
                              ),
                              if (c.authorId == me)
                                GestureDetector(
                                  onTap: () => setState(() {
                                    _editing = c;
                                    _replyTo = null;
                                    _text.text = c.text;
                                  }),
                                  child: const Text('Modifier', style: TextStyle(fontSize: 12)),
                                ),
                              if (c.authorId == me)
                                GestureDetector(
                                  onTap: () => bridge.removeComment(c.id),
                                  child: Text('Supprimer', style: TextStyle(fontSize: 12, color: Colors.red.shade700)),
                                ),
                            ],
                          ),
                        ],
                      ],
                    ),
                  ),
                ],
              ),
            );

            return Column(
              children: [
                Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 16),
                  child: Align(
                    alignment: Alignment.centerLeft,
                    child: Text(
                      'Commentaires (${all.where((c) => !c.deleted).length})',
                      style: const TextStyle(fontWeight: FontWeight.w700, fontSize: 16),
                    ),
                  ),
                ),
                const Divider(),
                Expanded(
                  child: roots.isEmpty
                      ? const Center(child: Text('Aucun commentaire. Soyez le premier !'))
                      : ListView(
                          padding: const EdgeInsets.symmetric(horizontal: 16),
                          children: [
                            for (final c in roots) ...[
                              line(c),
                              for (final r in replies[c.id] ?? const <PostComment>[])
                                Padding(padding: const EdgeInsets.only(left: 42), child: line(r)),
                            ],
                          ],
                        ),
                ),
                if (_replyTo != null || _editing != null)
                  Container(
                    color: NgomaColors.brand50,
                    padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 4),
                    child: Row(
                      children: [
                        Expanded(
                          child: Text(
                            _editing != null ? 'Modification du commentaire' : 'Réponse à ${name(_replyTo!.authorId)}',
                            style: const TextStyle(fontSize: 12),
                          ),
                        ),
                        TextButton(
                          onPressed: () => setState(() {
                            _replyTo = null;
                            _editing = null;
                            _text.clear();
                          }),
                          child: const Text('Annuler'),
                        ),
                      ],
                    ),
                  ),
                Padding(
                  padding: const EdgeInsets.all(12),
                  child: Row(
                    children: [
                      Expanded(
                        child: TextField(
                          controller: _text,
                          maxLength: maxCommentLength,
                          // Pas de troncature silencieuse : le compteur passe
                          // au rouge et l'envoi affiche un avertissement.
                          maxLengthEnforcement: MaxLengthEnforcement.none,
                          onSubmitted: (_) => _submit(bridge),
                          decoration: InputDecoration(
                            hintText: 'Ajouter un commentaire…',
                            filled: true,
                            border: OutlineInputBorder(
                              borderRadius: BorderRadius.circular(24),
                              borderSide: BorderSide.none,
                            ),
                          ),
                        ),
                      ),
                      const SizedBox(width: 8),
                      IconButton.filled(
                        style: IconButton.styleFrom(backgroundColor: NgomaColors.brand),
                        onPressed: () => _submit(bridge),
                        icon: Icon(_editing != null ? Icons.check : Icons.send),
                      ),
                    ],
                  ),
                ),
              ],
            );
          },
        ),
      ),
    );
  }
}

/// Publier : photo ou vidéo de la galerie (facultatif) et/ou une légende ; une légende seule est acceptée.
class PublishScreen extends ConsumerStatefulWidget {
  const PublishScreen({super.key});

  @override
  ConsumerState<PublishScreen> createState() => _PublishScreenState();
}

class _PublishScreenState extends ConsumerState<PublishScreen> {
  final TextEditingController _caption = TextEditingController();
  String? _path;

  @override
  void dispose() {
    _caption.dispose();
    super.dispose();
  }

  Future<void> _pick() async {
    final file = await ImagePicker().pickMedia();
    if (file != null) setState(() => _path = file.path);
  }

  @override
  Widget build(BuildContext context) {
    final caption = _caption.text.trim();
    // Même limite que le natif (2200) : l'utilisateur la voit avant d'envoyer.
    final tooLong = caption.length > maxCaptionLength;
    final canPublish = !tooLong && (_path != null || caption.isNotEmpty);
    return Scaffold(
      appBar: AppBar(title: const Text('Publier')),
      body: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          OutlinedButton.icon(
            onPressed: _pick,
            icon: const Icon(Icons.perm_media_outlined),
            label: Text(_path == null ? 'Ajouter une photo ou une vidéo (facultatif)' : _path!.split(RegExp(r'[\\/]')).last),
          ),
          const SizedBox(height: 14),
          TextField(
            controller: _caption,
            minLines: 2,
            maxLines: 4,
            maxLength: maxCaptionLength,
            maxLengthEnforcement: MaxLengthEnforcement.none,
            onChanged: (_) => setState(() {}),
            decoration: InputDecoration(
              labelText: 'Légende',
              errorMaxLines: 2,
              errorText: tooLong
                  ? 'La légende ne doit pas dépasser $maxCaptionLength caractères '
                        '(${caption.length} saisis).'
                  : null,
            ),
          ),
          const SizedBox(height: 18),
          FilledButton(
            style: FilledButton.styleFrom(
              backgroundColor: NgomaColors.brand,
              minimumSize: const Size.fromHeight(48),
            ),
            onPressed: canPublish
                ? () {
                    ref.read(videoBridgeProvider).publish(caption: caption, mediaPath: _path);
                    Navigator.of(context).pop(true);
                  }
                : null,
            child: const Text('Publier'),
          ),
        ],
      ),
    );
  }
}
