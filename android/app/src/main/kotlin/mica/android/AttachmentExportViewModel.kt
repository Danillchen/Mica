package mica.android

import android.app.Application
import android.net.Uri
import android.widget.Toast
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
    private val request = AttachmentExportRequest<AttachmentFileLoader.DownloadedFile>()
    private var writer: Job? = null
    private var nextEpoch = 0L
    @Volatile private var exportEpoch: Long? = null
    private var resettingAccount = false
    private var sawUnavailableAfterReset = false

    val busy: Boolean get() = request.busy

    fun keepsSession() = request.keepsSession(exportEpoch)

    fun begin(source: AttachmentFileLoader.DownloadedFile) = exportEpoch?.let { request.begin(source, it) }

    fun launchFailed(ticket: AttachmentExportRequest.Ticket<AttachmentFileLoader.DownloadedFile>) =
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

    fun pickerReturned(destination: Uri?, hasAvailableSnapshot: () -> Boolean) {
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
                    copyAttachmentExport(context.cacheDir, source.file, source.size,
                        verifyActive = {
                            coroutine.ensureActive()
                            if (ticket.sessionEpoch != currentSessionEpoch())
                                throw CancellationException("Attachment export expired")
                        },
                        openDestination = {
                            context.contentResolver.openOutputStream(destination, "wt")
                                ?: error("Destination unavailable")
                        })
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
