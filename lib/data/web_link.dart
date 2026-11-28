import 'package:url_launcher/url_launcher.dart';

/// Opens a web URL in the desktop's default browser.
///
/// On Windows this goes through `ShellExecute` (url_launcher), never
/// `explorer.exe <url>`: Explorer opens the Documents folder instead of the
/// browser for URLs whose query string contains `=` or `&`, such as OAuth
/// callbacks like `http://127.0.0.1:53682/auth?state=…`. The URL is passed as
/// data, never as shell command text.
Future<void> openWebLink(Uri uri) async {
  if ((uri.scheme != 'http' && uri.scheme != 'https') || uri.host.isEmpty) {
    throw ArgumentError.value(uri, 'uri', 'Expected an HTTP(S) URL');
  }
  if (!await launchUrl(uri, mode: LaunchMode.externalApplication)) {
    throw StateError('No application can open $uri');
  }
}
