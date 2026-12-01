package sefirah.transfer

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import io.ktor.utils.io.cancel
import io.ktor.utils.io.jvm.javaio.toByteReadChannel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.streams.asByteWriteChannel
import io.ktor.utils.io.writeStringUtf8
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import sefirah.common.R
import sefirah.common.notifications.NotificationCenter
import sefirah.common.util.createTempFileUri
import sefirah.domain.interfaces.PreferencesRepository
import sefirah.domain.model.FileMetadata
import java.io.File
import java.io.IOException
import javax.net.ssl.SSLSocket

/**
 * Handles receiving files from a remote device.
 * @param notificationCenter If null, no notifications are shown.
 * @param useTempStorage If true, write to a temp file (clipboard); otherwise use Downloads/custom storage.
 */
class ReceiveFileHandler(
    private val context: Context,
    private val transferId: String,
    private val clientSocket: SSLSocket,
    private val files: List<FileMetadata>,
    private val deviceName: String,
    private val preferencesRepository: PreferencesRepository? = null,
    notificationCenter: NotificationCenter? = null,
    private val useTempStorage: Boolean = false,
) {
    private val totalBytes: Long = files.sumOf { it.fileSize }
    private var totalBytesReceived: Long = 0

    private val notification: TransferNotification? = notificationCenter?.let {
        TransferNotification(context, transferId, it)
    }

    suspend fun receive(): Uri? {
        clientSocket.soTimeout = 30_000
        val readChannel = clientSocket.inputStream.toByteReadChannel()
        val writeChannel = clientSocket.outputStream.asByteWriteChannel()
        var lastFileUri: Uri? = null

        try {
            notification?.let {
                val title = context.getString(
                    R.string.notification_receiving_title_format,
                    context.getString(R.string.notification_receiving_action),
                    files.size,
                    if (files.size == 1) {
                        context.getString(R.string.notification_file)
                    } else {
                        context.getString(R.string.notification_files)
                    },
                    context.getString(R.string.notification_from),
                    deviceName
                )
                it.showPreparing(title)
            }

            files.forEachIndexed { index, metadata ->
                currentCoroutineContext().ensureActive()

                lastFileUri = receiveFile(readChannel, writeChannel, metadata, index + 1)
            }

            notification?.showCompleted(
                files.size,
                fileUri = if (files.size == 1) lastFileUri else null,
                mimeType = if (files.size == 1) files.first().mimeType else null
            )

            return lastFileUri
        } catch (e: CancellationException) {
            notification?.cancel()
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Receive failed", e)
            notification?.showError(e.message ?: "Transfer failed")
            throw e
        } finally {
            try { clientSocket.close() } catch (_: Exception) { }
            readChannel.cancel()
            writeChannel.cancel(IOException("Transfer closed"))
        }
    }

    private suspend fun receiveFile(
        readChannel: io.ktor.utils.io.ByteReadChannel,
        writeChannel: io.ktor.utils.io.ByteWriteChannel,
        metadata: FileMetadata,
        fileIndex: Int
    ): Uri {
        require(metadata.fileSize >= 0) { "Invalid file size" }
        val fileUri = createOutputUri(metadata)

        try {
            writeChannel.writeStringUtf8(SendFileHandler.TRANSFER_START_MESSAGE + "\n")
            writeChannel.flush()

            context.contentResolver.openOutputStream(fileUri)?.use { output ->
                var currentFileReceived = 0L
                val buffer = ByteArray(BUFFER_SIZE)

                while (currentFileReceived < metadata.fileSize) {
                    currentCoroutineContext().ensureActive()

                    val bytesToRead = minOf(buffer.size.toLong(), metadata.fileSize - currentFileReceived).toInt()
                    val bytesRead = readChannel.readAvailable(buffer, 0, bytesToRead)

                    if (bytesRead <= 0) break
                    output.write(buffer, 0, bytesRead)
                    currentFileReceived += bytesRead
                    totalBytesReceived += bytesRead

                    notification?.updateProgress(
                        bytesTransferred = totalBytesReceived,
                        totalBytes = totalBytes,
                        fileName = metadata.fileName,
                        fileIndex = fileIndex,
                        fileCount = files.size
                    )
                }

                if (currentFileReceived != metadata.fileSize) {
                    throw IOException("Incomplete transfer: received $currentFileReceived bytes out of ${metadata.fileSize}")
                }

                writeChannel.writeStringUtf8(SendFileHandler.TRANSFER_COMPLETE_MESSAGE + "\n")
                writeChannel.flush()
            } ?: throw IOException("Failed to open output stream")

            return fileUri
        } catch (e: Exception) {
            try { context.contentResolver.delete(fileUri, null, null) }
            catch (_: Exception) { }
            throw e
        }
    }

    private suspend fun createOutputUri(metadata: FileMetadata): Uri {
        require(metadata.fileName.isNotBlank() && metadata.fileName !in listOf(".", "..") &&
            metadata.fileName.none { it == '/' || it == '\\' || it == ':' || it.isISOControl() }) { "Invalid file name" }
        if (useTempStorage) {
            val extension = metadata.mimeType
                .substringAfter('/')
                .substringBefore(';')
                .lowercase()
                .ifEmpty { "png" }
            return createTempFileUri(context, FileMetadata.CLIPBOARD_FILE_NAME, extension)
        }

        // Normal mode -> storage location or Downloads
        val storageLocation = preferencesRepository?.getStorageLocation()?.first().orEmpty()
        val relativePath = if (storageLocation.isNotEmpty()) {
            val storageUri = storageLocation.toUri()
            createInCustomStorage(metadata, storageUri)?.let { return it }
            // The chosen folder is gone (deleted or moved) or no longer writable. When it lives under
            // the shared Download directory, write through the same relative path: MediaStore and the
            // legacy filesystem both recreate missing directories, which also revives the saved tree grant.
            StorageLocationPaths.sharedDownloadRelativePath(storageUri)
                .also { Log.w(TAG, "Custom storage unavailable; writing to ${it ?: Environment.DIRECTORY_DOWNLOADS}") }
                ?: Environment.DIRECTORY_DOWNLOADS
        } else {
            Environment.DIRECTORY_DOWNLOADS
        }

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            insertDownload(metadata, relativePath)
        } else {
            val directory = File(Environment.getExternalStorageDirectory(), relativePath)
            val fileName = getUniqueFileName(metadata.fileName) { candidate ->
                File(directory, candidate).exists()
            }
            val file = File(directory, fileName)
            if (!withContext(Dispatchers.IO) {
                    (directory.isDirectory || directory.mkdirs()) && file.createNewFile()
                }) throw IOException("Failed to create file in $relativePath")
            Uri.fromFile(file)
        }
    }

    /** Returns null when the saved document tree cannot take a new file. */
    private fun createInCustomStorage(metadata: FileMetadata, storageUri: Uri): Uri? = try {
        DocumentFile.fromTreeUri(context, storageUri)
            ?.takeIf { it.isDirectory && it.canWrite() }
            ?.let { directory ->
                val fileName = getUniqueFileName(metadata.fileName) { candidate ->
                    directory.findFile(candidate) != null
                }
                directory.createFile(metadata.mimeType, fileName)?.uri
            }
    } catch (e: Exception) {
        Log.w(TAG, "Custom storage access failed", e)
        null
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun insertDownload(metadata: FileMetadata, relativePath: String): Uri {
        val fileName = getUniqueFileName(metadata.fileName) { candidate ->
            downloadFileExists(candidate, relativePath)
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, metadata.mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
        }
        return context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Failed to create MediaStore entry in $relativePath")
    }

    private fun getUniqueFileName(
        fileName: String,
        exists: (String) -> Boolean
    ): String {
        if (!exists(fileName)) return fileName

        val lastDotIndex = fileName.lastIndexOf('.')
        val hasExtension = lastDotIndex > 0 && lastDotIndex < fileName.lastIndex
        val baseName = if (hasExtension) fileName.substring(0, lastDotIndex) else fileName
        val extension = if (hasExtension) fileName.substring(lastDotIndex) else ""

        var copyIndex = 1
        var candidate: String
        do {
            candidate = "$baseName ($copyIndex)$extension"
            copyIndex++
        } while (exists(candidate))

        return candidate
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun downloadFileExists(fileName: String, relativePath: String): Boolean {
        val projection = arrayOf(MediaStore.Downloads._ID)
        val selection = "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?"
        val selectionArgs = arrayOf(fileName, "${relativePath.trimEnd('/')}/")

        return context.contentResolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            selectionArgs,
            null
        )?.use { cursor ->
            cursor.moveToFirst()
        } ?: false
    }

    companion object {
        private const val TAG = "ReceiveFileHandler"
        private const val BUFFER_SIZE = 131072 * 4 // 512 KB
    }
}
