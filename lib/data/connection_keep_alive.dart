import 'dart:io';

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

/// Keeps the app process running in the background while SSH connections are
/// open, so the system does not freeze sockets, keepalives and cloud sync.
abstract interface class ConnectionKeepAlive {
  /// Shows, updates or (for zero) stops the keep-alive for [connections] open
  /// SSH connections. Returns whether it now keeps the app running.
  Future<bool> update(int connections);

  /// Called when the user asks the system keep-alive to drop every connection.
  set onDisconnectAll(VoidCallback? callback);
}

/// Platforms whose background apps keep running need no keep-alive.
class NoConnectionKeepAlive implements ConnectionKeepAlive {
  const NoConnectionKeepAlive();
  @override
  Future<bool> update(int connections) async => false;
  @override
  set onDisconnectAll(VoidCallback? callback) {}
}

/// Native keep-alive behind `dev.harborssh/keep_alive`.
///
/// Android: a foreground service with an ongoing notification. Android freezes
/// background apps within seconds otherwise, and servers then drop the
/// unanswered SSH sessions.
///
/// macOS: a user-initiated activity that opts out of App Nap, which otherwise
/// defers the timers of hidden or occluded apps, delaying SSH keepalives and
/// automatic sync. Idle system sleep stays allowed.
class ChannelConnectionKeepAlive implements ConnectionKeepAlive {
  ChannelConnectionKeepAlive() {
    _channel.setMethodCallHandler((call) async {
      if (call.method == 'disconnectAll') _onDisconnectAll?.call();
    });
  }

  static const _channel = MethodChannel('dev.harborssh/keep_alive');
  VoidCallback? _onDisconnectAll;

  @override
  set onDisconnectAll(VoidCallback? callback) => _onDisconnectAll = callback;

  @override
  Future<bool> update(int connections) async {
    try {
      return await _channel.invokeMethod<bool>('update', connections) ?? false;
    } on PlatformException {
      // The system refused the service, e.g. a start from the background.
      return false;
    }
  }
}

ConnectionKeepAlive platformConnectionKeepAlive() =>
    !kIsWeb && (Platform.isAndroid || Platform.isMacOS)
    ? ChannelConnectionKeepAlive()
    : const NoConnectionKeepAlive();
