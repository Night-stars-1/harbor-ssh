import 'package:flutter/material.dart';
import 'package:path_provider/path_provider.dart';

import 'data/ai_conversation_store.dart';
import 'data/connection_keep_alive.dart';
import 'data/app_update.dart';
import 'ui/ai_window_app.dart';
import 'ui/ai_window_bridge.dart';
import 'data/host_repository.dart';
import 'ui/app.dart';
import 'ui/workspace_model.dart';
import 'ui/window_frame.dart';
import 'ui/settings_window_app.dart';
import 'ui/settings_window_bridge.dart';
import 'ui/sync_settings_controller.dart';

Future<void> main(List<String> arguments) async {
  WidgetsFlutterBinding.ensureInitialized();
  final settings =
      usesWindowsTitleBar && arguments.contains('--settings-window');
  final ai = usesWindowsTitleBar && arguments.contains('--ai-window');
  // macOS shows the main window only after it is configured; size it for the
  // saved layout first so a window without a side panel opens narrower.
  final sidebarless =
      usesMacosTitleBar &&
      (await WorkspaceModel.readAppearance(PreferencesStore()))
              ?.sidebarHidden ==
          true;
  await initializeWindowsWindow(
    settings: settings,
    ai: ai,
    size: sidebarless ? macosSidebarlessWindowSize : null,
  );
  if (settings) {
    runApp(const SettingsWindowApp());
    return;
  }
  if (ai) {
    runApp(const AiWindowApp());
    return;
  }
  final repository = HostRepository.platform();
  final model = WorkspaceModel(
    repository,
    localDocumentsDirectory: getApplicationDocumentsDirectory,
    aiHistoryStore: AiConversationStore(
      secrets: repository.secrets,
      directory: getApplicationSupportDirectory,
    ),
    keepAlive: platformConnectionKeepAlive(),
  );
  final aiWindow = usesWindowsTitleBar
      ? (AiWindowHost(appearance: () => model.appearance.value)..attach())
      : null;
  if (aiWindow != null) model.appearance.addListener(aiWindow.refresh);
  final host = usesWindowsTitleBar
      ? (SettingsWindowHost(LocalSyncSettingsController(model))..attach())
      : null;
  runApp(
    HarborApp(
      model: model,
      settingsWindow: host,
      aiWindow: aiWindow,
      updaterFactory: AppUpdater.new,
    ),
  );
}
