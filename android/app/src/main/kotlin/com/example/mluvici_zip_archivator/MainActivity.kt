package com.example.mluvici_zip_archivator

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.EventChannel

class MainActivity : FlutterActivity() {
    private val safChannel = "mluvici_zip/saf"
    private val zipChannel = "mluvici_zip/zip"
    private val eventChannel = "mluvici_zip/events"
    private val ttsChannel = "mluvici_zip/tts"
    private var pendingResult: MethodChannel.Result? = null
    private var service: ZipOperationService? = null
    private var ttsManager: TtsManager? = null
    private var accessibilityDetector: AccessibilityDetector? = null
    private var destroyed = false

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        service = ZipOperationService(ZipEngine(cacheDir.resolve("work").apply { mkdirs() }))
        ttsManager = TtsManager(this)
        accessibilityDetector = AccessibilityDetector(this)

        accessibilityDetector?.addStateListener { active ->
            ttsManager?.setScreenReaderActive(active)
        }

        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, safChannel).setMethodCallHandler { call, result ->
            when (call.method) {
                "pickFiles" -> { pendingResult = result; startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type="*/*"; putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true) }, 1001) }
                "pickFolder" -> { pendingResult = result; startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 1002) }
                else -> result.notImplemented()
            }
        }
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, zipChannel).setMethodCallHandler { call, result ->
            when (call.method) {
                "cancel" -> { service?.cancel(); result.success(null) }
                "resolveConflict" -> { service?.resolveConflict(call.argument<String>("operationId") ?: "", call.argument<String>("conflictId") ?: "", call.argument<String>("choice") ?: "", call.argument<String>("newEntryName")); result.success(null) }
                else -> result.notImplemented()
            }
        }
        EventChannel(flutterEngine.dartExecutor.binaryMessenger, eventChannel).setStreamHandler(object : EventChannel.StreamHandler {
            override fun onListen(arguments: Any?, events: EventChannel.EventSink?) { service?.setSink(events) }
            override fun onCancel(arguments: Any?) { service?.setSink(null) }
        })
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, ttsChannel).setMethodCallHandler { call, result ->
            val tm = ttsManager!!
            val ad = accessibilityDetector!!
            when (call.method) {
                "initialize" -> tm.initialize { status ->
                    if (!destroyed) result.success(mapOf(
                        "status" to status.name,
                        "accessibilitySpoken" to ad.hasSpokenService(),
                        "tts" to tm.getStatusMap(),
                        "mode" to tm.getMode()
                    ))
                }
                "speak" -> {
                    val text = call.argument<String>("text") ?: ""
                    val priority = call.argument<Int>("priority") ?: 0
                    val interrupt = call.argument<Boolean>("interrupt") ?: false
                    ad.refresh()
                    tm.setScreenReaderActive(ad.hasSpokenService())
                    result.success(tm.speak(text, priority, interrupt))
                }
                "stop" -> { tm.stop(); result.success(null) }
                "setLanguage" -> { val tag = call.argument<String>("language") ?: "cs-CZ"; result.success(tm.setLanguage(tag).name) }
                "setMode" -> {
                    ad.refresh()
                    tm.setScreenReaderActive(ad.hasSpokenService())
                    tm.setMode(call.argument<String>("mode") ?: "auto")
                    result.success(null)
                }
                "getStatus" -> {
                    ad.refresh()
                    result.success(mapOf(
                        "accessibilitySpoken" to ad.hasSpokenService(),
                        "tts" to tm.getStatusMap()
                    ))
                }
                else -> result.notImplemented()
            }
        }
    }

    override fun onDestroy() {
        destroyed = true
        accessibilityDetector?.stop()
        ttsManager?.shutdown()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        accessibilityDetector?.start()
        ttsManager?.setScreenReaderActive(accessibilityDetector?.hasSpokenService() ?: false)
    }

    override fun onPause() {
        accessibilityDetector?.stop()
        super.onPause()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val res = pendingResult; pendingResult = null
        if (resultCode != Activity.RESULT_OK || data == null) { res?.success(null); return }
        when (requestCode) {
            1001 -> {
                val uris = mutableListOf<String>()
                data.data?.let { uri -> try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}; uris.add(uri.toString()) }
                data.clipData?.let { cd -> for (i in 0 until cd.itemCount) { val uri = cd.getItemAt(i).uri; try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}; uris.add(uri.toString()) } }
                res?.success(uris)
            }
            1002 -> {
                val treeUri = data.data
                if (treeUri == null) { res?.success(null); return }
                try { contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
                Thread {
                    val entries = mutableListOf<Map<String, Any>>()
                    collectTree(treeUri, treeUri, "", entries)
                    runOnUiThread { res?.success(mapOf("treeUri" to treeUri.toString(), "entries" to entries)) }
                }.start()
            }
        }
    }

    private fun collectTree(root: Uri, node: Uri, path: String, out: MutableList<Map<String, Any>>) {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(root, DocumentsContract.getTreeDocumentId(node))
        val cursor = contentResolver.query(childrenUri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE), null, null, null)
        cursor?.use {
            while (it.moveToNext()) {
                val docId = it.getString(0); val name = it.getString(1) ?: ""; val mime = it.getString(2) ?: ""
                val size = if (it.isNull(3)) 0L else it.getLong(3)
                val childUri = DocumentsContract.buildDocumentUriUsingTree(root, docId)
                val childPath = if (path.isEmpty()) name else "$path/$name"
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    out.add(mapOf("path" to childPath, "uri" to childUri.toString(), "isDir" to true))
                    collectTree(root, childUri, childPath, out)
                } else out.add(mapOf("path" to childPath, "uri" to childUri.toString(), "isDir" to false, "size" to size))
            }
        }
    }
}
