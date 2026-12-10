import 'package:flutter/material.dart';

/// Observateur de navigation partagé : un écran peut savoir qu'une autre page
/// vient de s'afficher au-dessus de lui (`didPushNext`) et reprendre la main
/// quand elle se ferme (`didPopNext`).
final RouteObserver<PageRoute<dynamic>> appRouteObserver =
    RouteObserver<PageRoute<dynamic>>();
