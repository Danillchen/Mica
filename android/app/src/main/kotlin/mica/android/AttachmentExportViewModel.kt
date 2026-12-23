package mica.android

import android.app.Application
import android.net.Uri
import android.widget.Toast
import java.io.File
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class AttachmentExportViewModel(application: Application) : AndroidViewModel(application) {
    internal sealed interface Source {
        class Document(val downloaded: AttachmentFileLoader.DownloadedFile, val archiveGeneration: Long?) : Source
        class Image(val photo: PhotoExport) : Source
    }
    private val request = AttachmentExportRequest<Source>()
    private var writer: Job? = null
    private var nextEpoch = 0L
    @Volatile private var exportEpoch: Long? = null
    private var resettingAccount = false
    private var sawUnavailableAfterReset = false

    val busy: Boolean get() = request.busy

    fun keepsSession() = request.keepsSession(exportEpoch)

    fun begin(source: AttachmentFileLoader.DownloadedFile, archiveGeneration: Long? = null) =
        exportEpoch?.let { request.begin(Source.Document(source, archiveGeneration), it) }

    fun begin(photo: PhotoExport) = exportEpoch?.let { request.begin(Source.Image(photo), it) }

    fun launchFailed(ticket: AttachmentExportRequest.Ticket<Source>) =
        request.launchFailed(ticket)

    fun observeSnapshot(available: Boolean) {
        if (!available) {
            if (resettingAccount) sawUnavailableAfterReset = true
            invalidateAccount()
        } else if (!resettingAccount || sawUnavailableAfterReset) {
            resettingAccount = false
            if (exportEpoch == null) exportEpoch = ++nextEpoch
        }
    }

    fun accountReset() {
        resettingAccount = true
        sawUnavailableAfterReset = false
        invalidateAccount()
    }

    private fun invalidateAccount() {
        exportEpoch = null
        if (request.invalidate(null)) writer?.cancel()
    }

    fun pickerReturned(destination: Uri?, archiveGeneration: () -> Long?, hasAvailableSnapshot: () -> Boolean) {
        fun currentSessionEpoch() = exportEpoch.takeIf { hasAvailableSnapshot() }
        if (!hasAvailableSnapshot()) observeSnapshot(false)
        val ticket = request.complete(currentSessionEpoch(), hasDestination = destination != null)
        if (ticket == null || destination == null) {
            NetDiagnostics.write("FILE_EXPORT CANCELLED")
            return
        }

        val context = getApplication<Application>()
        writer = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val coroutine = currentCoroutineContext()
                    val source = ticket.source
                    val generation = (source as? Source.Document)?.archiveGeneration
                    fun verifyActive() {
                        coroutine.ensureActive()
                        if (ticket.sessionEpoch != currentSessionEpoch() ||
                            generation?.let { it != archiveGeneration() } == true
                        ) throw CancellationException("Attachment export expired")
                    }
                    fun openDestination() = context.contentResolver.openOutputStream(destination, "wt")
                        ?: error("Destination unavailable")
                    when (source) {
                        is Source.Image -> source.photo.write(::verifyActive, ::openDestination)
                        is Source.Document -> {
                            val root = if (generation != null) File(context.noBackupFilesDir, DELETED_ARCHIVE_DIRECTORY)
                                else File(context.cacheDir, "mica-attachments")
                            copyAttachmentExportFromDirectory(root, source.downloaded.file, source.downloaded.size,
                                ::verifyActive, ::openDestination)
                        }
                    }
                }
                ensureActive()
                if (ticket.sessionEpoch == currentSessionEpoch()) {
                    NetDiagnostics.write("FILE_EXPORT COMPLETE")
                    Toast.makeText(context, "Файл сохранён", Toast.LENGTH_SHORT).show()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                NetDiagnostics.write("FILE_EXPORT FAILED")
                if (ticket.sessionEpoch == currentSessionEpoch()) {
                    Toast.makeText(context, "Не удалось сохранить файл", Toast.LENGTH_SHORT).show()
                }
            } finally {
                request.finish(ticket)
                writer = null
            }
        }
    }

}
