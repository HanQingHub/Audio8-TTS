package com.audio8.tts.controller

import java.io.File

/**
 * UI-facing capabilities that need an Activity (runtime permission + system document pickers + share
 * sheet). [Audio8Controller] calls these; [com.audio8.tts.MainActivity] implements them with the
 * AndroidX Activity Result APIs and reports the chosen URI back through the callbacks on the controller.
 */
interface Audio8Host {
    /** Launch the RECORD_AUDIO runtime-permission request. Result → [Audio8Controller.onRecordPermissionResult]. */
    fun requestRecordPermission()

    /** Launch ACTION_OPEN_DOCUMENT for the given MIME types. Result → [Audio8Controller.onDocumentPicked]. */
    fun openDocument(mimeTypes: Array<String>)

    /** Launch ACTION_CREATE_DOCUMENT. Result → [Audio8Controller.onCreateDocumentResult]. */
    fun createDocument(mimeType: String, suggestedName: String)

    /** Present the Android share sheet for a local file inside the FileProvider cache path. */
    fun shareFile(file: File, mimeType: String, title: String)

    /** Hand a verified update APK (inside the update FileProvider path) to the system package installer. */
    fun installApk(file: File)

    /** Open the system "install unknown apps" permission page for this app. */
    fun openUnknownSourcesSettings()
}
