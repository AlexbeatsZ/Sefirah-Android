package sefirah.transfer

import android.net.Uri
import android.provider.DocumentsContract

/** Maps a saved document-tree storage location back to a shared-storage path that can be recreated. */
internal object StorageLocationPaths {
    private const val PRIMARY_VOLUME = "primary"
    private const val DOWNLOAD_DIRECTORY = "Download"

    /** Relative path such as "Download/sefirah" for an external-storage tree URI, or null. */
    fun sharedDownloadRelativePath(treeUri: Uri): String? {
        if (treeUri.authority != "com.android.externalstorage.documents") return null
        val documentId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return null
        return downloadRelativePath(documentId)
    }

    /** Accepts only "primary:Download" or a clean subdirectory of it. */
    fun downloadRelativePath(treeDocumentId: String): String? {
        val volume = treeDocumentId.substringBefore(':', missingDelimiterValue = "")
        if (volume != PRIMARY_VOLUME) return null
        val segments = treeDocumentId.substringAfter(':').split('/').filter { it.isNotEmpty() }
        if (segments.firstOrNull() != DOWNLOAD_DIRECTORY) return null
        if (segments.any { it == "." || it == ".." || it.any(Char::isISOControl) }) return null
        return segments.joinToString("/")
    }
}
