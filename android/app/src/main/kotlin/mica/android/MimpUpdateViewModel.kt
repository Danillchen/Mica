package mica.android

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** User-initiated app updates only; independent of MAX protocol version discovery. */
internal class MimpUpdateViewModel(application: Application) : AndroidViewModel(application) {
    private val installer = MimpUpdateInstaller(application)
    private val cacheDir = application.cacheDir
    private val updates = MutableStateFlow<MimpUpdateState>(MimpUpdateState.Idle)
    val state = updates.asStateFlow()

    @Suppress("DEPRECATION")
    val currentVersion: String = runCatching {
        application.packageManager.getPackageInfo(application.packageName, 0).versionName.orEmpty()
    }.getOrDefault("")

    private var operation: Job? = null
    private var available: MimpRelease? = null
    private var downloaded: Pair<MimpRelease, File>? = null
    private var preparingInstall = false

    fun check() {
        if (operation?.isActive == true || preparingInstall) return
        if (currentVersion.isBlank()) {
            fail(MimpUpdateState.FailureReason.InvalidUpdate)
            return
        }
        available = null
        downloaded = null
        updates.value = MimpUpdateState.Checking
        operation = viewModelScope.launch {
            try {
                val release = withContext(Dispatchers.IO) { MimpGitHubUpdates.check(currentVersion) }
                ensureActive()
                available = release
                updates.value = release?.let { MimpUpdateState.Available(it.version) } ?: MimpUpdateState.UpToDate
            } catch (error: CancellationException) {
                throw error
            } catch (_: MimpUpdateMetadataException) {
                fail(MimpUpdateState.FailureReason.InvalidUpdate)
            } catch (_: MimpUpdateIntegrityException) {
                fail(MimpUpdateState.FailureReason.InvalidUpdate)
            } catch (_: IOException) {
                fail(MimpUpdateState.FailureReason.Network)
            } catch (_: Exception) {
                fail(MimpUpdateState.FailureReason.InvalidUpdate)
            }
        }
    }

    fun download() {
        val release = available ?: return
        if (operation?.isActive == true || preparingInstall || updates.value !is MimpUpdateState.Available) return
        updates.value = MimpUpdateState.Downloading(0f)
        operation = viewModelScope.launch {
            var output: File? = null
            var keep = false
            try {
                val inspected = withContext(Dispatchers.IO) {
                    val directory = MimpUpdatePartFiles.directoryIn(cacheDir)
                    if ((!directory.isDirectory && !directory.mkdirs()) ||
                        directory.canonicalFile != directory.absoluteFile
                    ) return@withContext null
                    MimpGitHubUpdates.pruneAbandonedPartFiles(directory)
                    pruneExpiredApks(directory)
                    if (directory.usableSpace <= release.size + 8_000_000L) return@withContext null
                    val owner = currentCoroutineContext()
                    var lastPercent = -1
                    val file = MimpGitHubUpdates.download(release, directory, { owner.isActive }) { bytes ->
                        val percent = (100 * bytes / release.size).toInt().coerceIn(0, 100)
                        if (owner.isActive && percent != lastPercent) {
                            lastPercent = percent
                            updates.value = MimpUpdateState.Downloading(percent / 100f)
                        }
                    }
                    output = file
                    owner.ensureActive()
                    installer.inspect(file, release.version)
                }
                ensureActive()
                when (inspected) {
                    null -> fail(MimpUpdateState.FailureReason.Storage)
                    is MimpApkInspection.Verified -> {
                        val file = requireNotNull(output)
                        downloaded = release to file
                        keep = true
                        updates.value = if (installer.canRequestPackageInstalls())
                            MimpUpdateState.Ready(release.version)
                        else MimpUpdateState.PermissionRequired(release.version)
                    }
                    is MimpApkInspection.Rejected -> fail(MimpUpdateState.FailureReason.InvalidUpdate)
                }
            } catch (error: CancellationException) {
                updates.value = MimpUpdateState.Available(release.version)
                throw error
            } catch (_: MimpUpdateMetadataException) {
                fail(MimpUpdateState.FailureReason.InvalidUpdate)
            } catch (_: MimpUpdateIntegrityException) {
                fail(MimpUpdateState.FailureReason.InvalidUpdate)
            } catch (_: IOException) {
                fail(MimpUpdateState.FailureReason.Network)
            } catch (_: Exception) {
                fail(MimpUpdateState.FailureReason.InvalidUpdate)
            } finally {
                if (!keep) withContext(NonCancellable + Dispatchers.IO) { output?.delete() }
            }
        }
    }

    fun cancelDownload() {
        if (updates.value is MimpUpdateState.Downloading) operation?.cancel()
    }

    fun refreshInstallPermission() {
        val (release, _) = downloaded ?: return
        if (updates.value !is MimpUpdateState.Ready && updates.value !is MimpUpdateState.PermissionRequired) return
        updates.value = if (installer.canRequestPackageInstalls()) MimpUpdateState.Ready(release.version)
        else MimpUpdateState.PermissionRequired(release.version)
    }

    suspend fun prepareInstall(): Intent? {
        val (release, apk) = downloaded ?: return null
        if (preparingInstall || operation?.isActive == true) return null
        preparingInstall = true
        return try {
            when (val result = withContext(Dispatchers.IO) { installer.prepareInstall(apk, release.version) }) {
                is MimpInstallAction.Confirm -> result.intent.also { updates.value = MimpUpdateState.Ready(release.version) }
                is MimpInstallAction.NeedPermission -> result.intent.also {
                    updates.value = MimpUpdateState.PermissionRequired(release.version)
                }
                is MimpInstallAction.Rejected -> {
                    val unavailable = result.reason in setOf(
                        MimpUpdateRejection.InstallerUnavailable, MimpUpdateRejection.PermissionSettingsUnavailable
                    )
                    fail(if (unavailable) MimpUpdateState.FailureReason.InstallerUnavailable
                        else MimpUpdateState.FailureReason.InvalidUpdate)
                    null
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            fail(MimpUpdateState.FailureReason.InstallerUnavailable)
            null
        } finally {
            preparingInstall = false
        }
    }

    fun installUnavailable() = fail(MimpUpdateState.FailureReason.InstallerUnavailable)

    private fun fail(reason: MimpUpdateState.FailureReason) {
        updates.value = MimpUpdateState.Failure(reason)
    }

    private fun pruneExpiredApks(directory: File) {
        // Keep the existing expiry for generated APK cache files separate from retry-time part cleanup.
        val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        directory.listFiles().orEmpty().filter {
            generatedUpdateApkName.matches(it.name) && it.isFile &&
                it.canonicalFile == it.absoluteFile && it.lastModified() in 1 until cutoff
        }.forEach { runCatching { it.delete() } }
    }
}

private val generatedUpdateApkName =
    Regex("""Mimp-(?:[0-9]{1,9}\.){2}[0-9]{1,9}-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\.apk""")
