import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:harbor_ssh/data/connection_keep_alive.dart';
import 'package:harbor_ssh/data/webdav_sync.dart';
import 'package:harbor_ssh/domain/host.dart';
import 'package:harbor_ssh/domain/sync_snapshot.dart';
import 'package:harbor_ssh/ui/app.dart';
import 'package:harbor_ssh/ui/workspace_model.dart';

import 'support.dart';

class _AutomaticWorkspace extends WorkspaceModel {
  _AutomaticWorkspace({super.keepAlive}) : super(memoryRepository());
  int syncCalls = 0;

  @override
  Future<void> syncNow({SyncConflictChoice? choice}) async {
    syncCalls++;
  }
}

/// Stands in for the Android foreground service: holds while sessions exist.
class _FakeKeepAlive implements ConnectionKeepAlive {
  final counts = <int>[];
  @override
  Future<bool> update(int connections) async {
    counts.add(connections);
    return connections > 0;
  }

  @override
  set onDisconnectAll(VoidCallback? callback) {}
}

const _automatic = WebDavSettings(
  url: 'https://dav.example.com/HarborSSH/',
  username: 'test',
  password: 'app-password',
  encryptionPassword: 'encryption-password',
  automatic: true,
);

// Follow the same intermediate states as the engine, rather than sending
// illegal direct transitions such as paused -> resumed to framework listeners.
void _resume(WidgetTester tester) {
  final binding = tester.binding;
  if (binding.lifecycleState == AppLifecycleState.paused) {
    binding.handleAppLifecycleStateChanged(AppLifecycleState.hidden);
  }
  if (binding.lifecycleState == AppLifecycleState.hidden) {
    binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
  }
  if (binding.lifecycleState != AppLifecycleState.resumed) {
    binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
  }
}

void _hide(WidgetTester tester) {
  final binding = tester.binding;
  if (binding.lifecycleState == null ||
      binding.lifecycleState == AppLifecycleState.detached) {
    _resume(tester);
  }
  if (binding.lifecycleState == AppLifecycleState.resumed) {
    binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
  }
  if (binding.lifecycleState != AppLifecycleState.hidden) {
    binding.handleAppLifecycleStateChanged(AppLifecycleState.hidden);
  }
}

void _pause(WidgetTester tester) {
  if (tester.binding.lifecycleState == AppLifecycleState.paused) return;
  _hide(tester);
  tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
}

void main() {
  testWidgets('启动时已处于后台不会安排自动同步', (tester) async {
    _hide(tester);
    final model = _AutomaticWorkspace();
    await model.configureSync(_automatic);
    await tester.pumpWidget(HarborApp(model: model));
    await tester.pumpAndSettle();
    await tester.pump(const Duration(minutes: 3));
    expect(model.syncCalls, 0);
    _resume(tester);
    await tester.pump();
    await tester.pump(const Duration(seconds: 2));
    expect(model.syncCalls, 1);
    await tester.pumpWidget(const SizedBox.shrink());
  }, variant: TargetPlatformVariant({TargetPlatform.android}));

  for (final platform in [TargetPlatform.android, TargetPlatform.iOS]) {
    testWidgets('$platform 生命周期暂停并恢复自动同步', (tester) async {
      _resume(tester);
      final model = _AutomaticWorkspace();
      await tester.pumpWidget(HarborApp(model: model));
      await tester.pumpAndSettle();
      await model.configureSync(_automatic);
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
      await tester.pump(const Duration(seconds: 2));
      expect(model.syncCalls, 1);

      _pause(tester);
      await tester.pump(const Duration(minutes: 3));
      expect(model.syncCalls, 1);
      _resume(tester);
      await tester.pump();
      await tester.pump(const Duration(seconds: 1));
      expect(model.syncCalls, 1);
      await tester.pump(const Duration(seconds: 1));
      expect(model.syncCalls, 2);

      _pause(tester);
      _resume(tester);
      _pause(tester);
      await tester.pump(const Duration(minutes: 3));
      expect(model.syncCalls, 2);
      // Resume rendering before replacing the root; a paused scheduler does
      // not draw the frame which would dispose HarborApp and its model.
      _resume(tester);
      await tester.pumpWidget(const SizedBox.shrink());
      _pause(tester);
      _resume(tester);
      await tester.pump(const Duration(minutes: 3));
      expect(model.syncCalls, 2);
    }, variant: TargetPlatformVariant({platform}));
  }

  testWidgets('桌面失焦和隐藏不停止自动同步', (tester) async {
    _resume(tester);
    final model = _AutomaticWorkspace();
    await tester.pumpWidget(HarborApp(model: model));
    await tester.pumpAndSettle();
    await model.configureSync(_automatic);
    _pause(tester);
    await tester.pump(const Duration(seconds: 2));
    expect(model.syncCalls, 1);
    await tester.pump(const Duration(minutes: 2));
    await tester.pump(const Duration(seconds: 2));
    expect(model.syncCalls, 2);
    _resume(tester);
    await tester.pumpWidget(const SizedBox.shrink());
  }, variant: TargetPlatformVariant({TargetPlatform.macOS}));

  testWidgets('Android 切后台时立即补传尚未上传的修改，之后不再调度', (tester) async {
    _resume(tester);
    final model = _AutomaticWorkspace();
    await tester.pumpWidget(HarborApp(model: model));
    await tester.pumpAndSettle();
    await model.configureSync(_automatic);
    await tester.pump(const Duration(seconds: 2));
    expect(model.syncCalls, 1);

    // An edit schedules the debounced upload; leaving before it fires must
    // not hold the edit back until the next resume.
    await model.toggleFavorite(testHost);
    _pause(tester);
    await tester.pump();
    expect(model.syncCalls, 2);
    await tester.pump(const Duration(minutes: 5));
    expect(model.syncCalls, 2);

    _resume(tester);
    await tester.pumpWidget(const SizedBox.shrink());
  }, variant: TargetPlatformVariant({TargetPlatform.android}));

  testWidgets('Android 有 SSH 连接时保活，后台继续自动同步，断开后恢复暂停', (tester) async {
    _resume(tester);
    final keepAlive = _FakeKeepAlive();
    final model = _AutomaticWorkspace(keepAlive: keepAlive);
    await tester.pumpWidget(HarborApp(model: model));
    await tester.pumpAndSettle();
    await model.configureSync(_automatic);
    await tester.pump(const Duration(seconds: 2));
    expect(model.syncCalls, 1);

    model.connect(
      testHost,
      const Credentials(password: 'unused'),
      (_, _) async => false,
    );
    await tester.pump();
    final session = model.sessions.single;
    expect(keepAlive.counts, [1]);

    _pause(tester);
    await tester.pump();
    await tester.pump(const Duration(minutes: 2));
    await tester.pump(const Duration(seconds: 2));
    expect(model.syncCalls, 2, reason: '保活期间后台照常每两分钟同步');

    model.closeSession(session);
    await tester.pump();
    expect(keepAlive.counts.last, 0);
    await tester.pump(const Duration(minutes: 5));
    expect(model.syncCalls, 2, reason: '没有连接后回到后台暂停策略');

    _resume(tester);
    await tester.pumpWidget(const SizedBox.shrink());
  }, variant: TargetPlatformVariant({TargetPlatform.android}));
}
