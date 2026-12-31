package com.janeluo.tuneunseal.library

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri

/**
 * Intent builders and result helpers for the SAF flows owned by M1-B.
 *
 * M1-C launches these from the library UI and passes the resulting URIs to
 * [LibraryManager]. Kept separate from [LibraryManager] so the UI layer can
 * test its own wiring without touching `ContentResolver`.
 */
object SafIntents {

    const val MIME_M3U = "audio/x-mpegurl"
    const val MIME_M3U8 = "application/vnd.apple.mpegurl"
    const val MIME_AUDIO_ANY = "audio/*"

    private val PERSISTABLE_FLAGS =
        Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION

    /**
     * `ACTION_OPEN_DOCUMENT_TREE` to add a library root folder (recursive).
     *
     * Do NOT add [Intent.CATEGORY_OPENABLE]: stock Android DocumentsUI
     * `PickActivity` only declares the DEFAULT category, so an OPEN_DOCUMENT_TREE
     * intent carrying CATEGORY_OPENABLE fails to resolve
     * (`No Activity found to handle Intent`, result code -91) on API 34.
     */
    fun openTreeIntent(initialUri: String? = null): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(PERSISTABLE_FLAGS)
            if (initialUri != null) putExtra("android.provider.extra.INITIAL_URI", Uri.parse(initialUri))
        }

    /**
     * `ACTION_OPEN_DOCUMENT` multi-select for importing individual audio
     * documents. Encrypted/unsupported selections are skipped by
     * [LibraryEngine.addFiles]; single-file imports never register a root.
     * The persistable flag lets [LibraryManager.importFiles] keep read access
     * to each selected document across process restarts.
     */
    fun openAudioDocumentsIntent(): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/*", "application/ogg", "application/octet-stream"))
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
            )
        }

    /** `ACTION_OPEN_DOCUMENT` for one `.m3u` / `.m3u8` playlist file. */
    fun openM3uDocumentIntent(): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf(MIME_M3U, MIME_M3U8, "audio/mpegurl", "text/plain", "application/octet-stream"),
            )
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

    /** `ACTION_CREATE_DOCUMENT` for exporting a playlist as UTF-8 M3U8. */
    fun createM3uDocumentIntent(suggestedName: String): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = MIME_M3U8
            putExtra(Intent.EXTRA_TITLE, suggestedName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }

    /**
     * Extract selected document URIs from an `ACTION_OPEN_DOCUMENT` result,
     * handling both multi-select `clipData` and a single `data` URI. Order is
     * the user's selection order, duplicates dropped.
     */
    fun selectedUris(resultCode: Int, data: Intent?): List<String> {
        if (resultCode != Activity.RESULT_OK || data == null) return emptyList()
        val out = LinkedHashSet<String>()
        val clip: ClipData? = data.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i).uri?.toString()?.let { out.add(it) }
            }
        }
        data.data?.toString()?.let { out.add(it) }
        return out.toList()
    }
}
