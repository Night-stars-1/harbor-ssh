package dev.harborssh.harbor_ssh

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import android.provider.Settings
import androidx.core.content.FileProvider
import android.view.View
import android.view.ViewGroup
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.android.FlutterView
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import java.io.File
import java.io.OutputStream
import java.util.concurrent.Executors


class MainActivity : FlutterActivity() {
    private val transfers = Executors.newSingleThreadExecutor()
    private var pendingCreate: MethodChannel.Result? = null
    private var output: OutputStream? = null
    @Volatile private var outputUri: Uri? = null
    private val createDocumentRequest = 4831
    private val installPermissionRequest = 4832
    private var pendingInstall: Pair<MethodChannel.Result, File>? = null
    private val notificationPermissionRequest = 4833

    override fun onPostResume() {
        super.onPostResume()
        skipImeInsetAnimation(window.decorView)
    }

    private fun skipImeInsetAnimation(root: View) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val flutterView = findFlutterView(root) ?: return
        flutterView.setWindowInsetsAnimationCallback(null)
        flutterView.setOnApplyWindowInsetsListener { view, insets ->
            view.onApplyWindowInsets(insets)
        }
    }

    private fun findFlutterView(view: View): FlutterView? {
        if (view is FlutterView) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                findFlutterView(view.getChildAt(index))?.let { return it }
            }
        }
        return null
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "dev.harborssh/file_transfer")
            .setMethodCallHandler { call, result ->
                if (call.method == "create") {
                    if (pendingCreate != null || outputUri != null) {
                        result.error("busy", "已有下载正在保存", null)
                    } else {
                        pendingCreate = result
                        try {
                            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                addCategory(Intent.CATEGORY_OPENABLE)
                                type = "application/octet-stream"
                                putExtra(Intent.EXTRA_TITLE, call.argument<String>("name"))
                            }, createDocumentRequest)
                        } catch (error: Exception) {
                            pendingCreate = null
                            result.error("save_failed", error.message, null)
                        }
                    }
                } else if (call.method in listOf("write", "finish", "abort")) {
                    transfers.execute {
                        try {
                            when (call.method) {
                                "write" -> (output ?: error("没有打开的下载文件")).write(call.arguments as ByteArray)
                                "finish" -> {
                                    output?.flush()
                                    output?.close()
                                    output = null
                                    outputUri = null
                                }
                                "abort" -> cleanupDownload()
                            }
                            runOnUiThread { result.success(null) }
                        } catch (error: Exception) {
                            runOnUiThread { result.error("save_failed", error.message, null) }
                        }
                    }
                } else result.notImplemented()
            }
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "dev.harborssh/app_update")
            .setMethodCallHandler { call, result ->
                when (call.method) {
                    "abis" -> result.success(Build.SUPPORTED_ABIS.toList())
                    "install" -> {
                        val apk = File(call.arguments as String)
                        // Only packages this app downloaded into its own cache may be installed.
                        if (!apk.canonicalPath.startsWith(File(cacheDir, "harbor-update").canonicalPath + File.separator)) {
                            result.error("install_failed", "安装包位置无效", null)
                        } else if (pendingInstall != null) {
                            result.error("busy", "正在等待安装授权", null)
                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
                            pendingInstall = result to apk
                            try {
                                startActivityForResult(
                                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")),
                                    installPermissionRequest,
                                )
                            } catch (error: Exception) {
                                pendingInstall = null
                                result.error("install_failed", error.message, null)
                            }
                        } else installApk(apk, result)
                    }
                    else -> result.notImplemented()
                }
            }
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "dev.harborssh/open_file")
            .setMethodCallHandler { call, result ->
                if (call.method == "open") openExternal(File(call.arguments as String), result)
                else result.notImplemented()
            }
        val keepAlive = MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "dev.harborssh/keep_alive")
        keepAlive.setMethodCallHandler { call, result ->
            if (call.method != "update") {
                result.notImplemented()
                return@setMethodCallHandler
            }
            val count = call.arguments as Int
            try {
                if (count > 0) requestNotificationPermission()
                ConnectionKeepAliveService.update(this, count)
                result.success(count > 0)
            } catch (error: Exception) {
                // Android 12+ refuses to start a foreground service while the
                // app is in the background; Dart keeps the pause policy then.
                result.error("keep_alive_failed", error.message, null)
            }
        }
        ConnectionKeepAliveService.onDisconnectAll = {
            runOnUiThread { keepAlive.invokeMethod("disconnectAll", null) }
        }
    }

    /** The keep-alive works without it, but its notification stays hidden. */
    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), notificationPermissionRequest)
    }

    /** Hands a copy under cache/harbor-external to another app, read-only. */
    private fun openExternal(file: File, result: MethodChannel.Result) {
        if (!file.canonicalPath.startsWith(File(cacheDir, "harbor-external").canonicalPath + File.separator)) {
            result.error("open_failed", "文件位置无效", null)
            return
        }
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.updates", file)
            val extension = file.extension.lowercase()
            val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "text/plain"
            val view = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, type)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(view, "打开方式"))
            result.success(null)
        } catch (error: Exception) {
            result.error("open_failed", error.message, null)
        }
    }

    private fun installApk(apk: File, result: MethodChannel.Result) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.updates", apk)
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            result.success(null)
        } catch (error: Exception) {
            result.error("install_failed", error.message, null)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == installPermissionRequest) {
            val (result, apk) = pendingInstall ?: return
            pendingInstall = null
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()) {
                installApk(apk, result)
            } else {
                result.error("permission_denied", "未允许安装未知应用", null)
            }
            return
        }
        if (requestCode != createDocumentRequest) return
        val result = pendingCreate ?: return
        pendingCreate = null
        val uri = data?.data
        if (resultCode != Activity.RESULT_OK || uri == null) {
            result.success(false)
            return
        }
        outputUri = uri
        transfers.execute {
            try {
                output = contentResolver.openOutputStream(uri, "w") ?: error("无法打开保存位置")
                runOnUiThread { result.success(true) }
            } catch (error: Exception) {
                try { cleanupDownload() } catch (_: Exception) {}
                runOnUiThread { result.error("save_failed", error.message, null) }
            }
        }
    }

    private fun cleanupDownload() {
        try { output?.close() } finally {
            output = null
            val uri = outputUri
            outputUri = null
            if (uri != null) DocumentsContract.deleteDocument(contentResolver, uri)
        }
    }

    override fun onDestroy() {
        pendingCreate?.error("closed", "文件选择已结束", null)
        pendingCreate = null
        pendingInstall?.first?.error("closed", "安装授权已结束", null)
        pendingInstall = null
        transfers.execute { try { cleanupDownload() } catch (_: Exception) {} }
        transfers.shutdown()
        // The sessions live in this activity's engine; nothing remains to keep.
        if (isFinishing) {
            ConnectionKeepAliveService.onDisconnectAll = null
            ConnectionKeepAliveService.update(this, 0)
        }
        super.onDestroy()
    }
}
