package com.audio8.tts

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.audio8.tts.controller.Audio8Controller
import com.audio8.tts.controller.Audio8Host
import com.audio8.tts.ui.Audio8Root
import java.io.File

/**
 * Single Activity. All state lives in [Audio8Application.controller]; this class only renders the
 * Compose tree and implements the four host capabilities (record permission, open document,
 * create document, share file) via the Activity Result APIs.
 */
class MainActivity : ComponentActivity(), Audio8Host {
    private val controller: Audio8Controller
        get() = (application as Audio8Application).controller

    private val recordPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> controller.onRecordPermissionResult(granted) }

    private val openDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            controller.onDocumentPicked(uri)
        } else {
            controller.onDocumentPickCancelled()
        }
    }

    private val createDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("audio/wav"),
    ) { uri: Uri? -> controller.onCreateDocumentResult(uri) }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val c = controller
        c.host = this
        setContent {
            val state by c.state.collectAsStateWithLifecycle()
            Audio8Root(state = state, actions = c.actions, modifier = Modifier)
        }
    }

    override fun onStart() {
        super.onStart()
        controller.host = this
    }

    override fun onStop() {
        // Keep the host reference only while visible; pending permission/document results still return via launchers.
        super.onStop()
    }

    override fun requestRecordPermission() {
        recordPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    override fun openDocument(mimeTypes: Array<String>) {
        val types = if (mimeTypes.isEmpty()) arrayOf("*/*") else mimeTypes
        openDocumentLauncher.launch(types)
    }

    override fun createDocument(mimeType: String, suggestedName: String) {
        // ActivityResultContracts.CreateDocument takes the MIME type in its constructor; launch(suggestedName) only carries the name.
        // The launchers are registered per MIME kind, so pick the matching one.
        when (mimeType) {
            "application/json" -> createJsonLauncher.launch(suggestedName)
            else -> createDocumentLauncher.launch(suggestedName)
        }
    }

    private val createJsonLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri: Uri? -> controller.onCreateDocumentResult(uri) }

    override fun shareFile(file: File, mimeType: String, title: String) {
        runCatching {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TITLE, title)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, title))
        }
    }

    /**
     * Hands a verified update APK to the system package installer. The file lives under
     * files/audio8/update/, exposed read-only through the update FileProvider path.
     */
    override fun installApk(file: File) {
        runCatching {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        }.onFailure { error ->
            controller.notifyHostError("无法调起系统安装器：${error.message ?: error.javaClass.simpleName}")
        }
    }

    /** Opens the per-app "install unknown apps" switch; falls back to app details when unavailable. */
    override fun openUnknownSourcesSettings() {
        val opened = runCatching {
            startActivity(
                Intent(
                    android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName"),
                ),
            )
        }.isSuccess
        if (!opened) {
            runCatching {
                startActivity(
                    Intent(
                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:$packageName"),
                    ),
                )
            }
        }
    }
}
