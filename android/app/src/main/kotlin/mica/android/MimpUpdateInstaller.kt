package mica.android

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File

internal sealed interface MimpApkInspection {
    data class Verified(val versionName: String, val versionCode: Long) : MimpApkInspection
    data class Rejected(val reason: MimpUpdateRejection) : MimpApkInspection
}

internal sealed interface MimpInstallAction {
    data class Confirm(val intent: Intent) : MimpInstallAction
    data class NeedPermission(val intent: Intent) : MimpInstallAction
    data class Rejected(val reason: MimpUpdateRejection) : MimpInstallAction
}

/** Local package inspection and explicit handoff only. The system installer verifies and installs. */
internal class MimpUpdateInstaller(context: Context) {
    private val app = context.applicationContext
    private val packageManager = app.packageManager

    /** Run on a worker; no URI grant or user interaction occurs during inspection. */
    fun inspect(apk: File, advertisedVersion: String): MimpApkInspection {
        val source = readMimpPrivateApk(app.cacheDir, apk) ?: return MimpApkInspection.Rejected(MimpUpdateRejection.InvalidFile)
        return inspect(source, advertisedVersion)
    }

    fun canRequestPackageInstalls(): Boolean =
        runCatching { packageManager.canRequestPackageInstalls() }.getOrDefault(false)

    /** Run on a worker for an explicit button press, including after returning from Settings. */
    fun prepareInstall(apk: File, advertisedVersion: String): MimpInstallAction {
        val source = readMimpPrivateApk(app.cacheDir, apk) ?: return MimpInstallAction.Rejected(MimpUpdateRejection.InvalidFile)
        val inspection = inspect(source, advertisedVersion)
        if (inspection is MimpApkInspection.Rejected) return MimpInstallAction.Rejected(inspection.reason)

        if (!canRequestPackageInstalls()) {
            val settings = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.fromParts("package", app.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return if (settings.restrictToSystemHandler()) MimpInstallAction.NeedPermission(settings)
            else MimpInstallAction.Rejected(MimpUpdateRejection.PermissionSettingsUnavailable)
        }

        val uri = runCatching { FileProvider.getUriForFile(app, "${app.packageName}.attachments", source.file) }
            .getOrNull() ?: return MimpInstallAction.Rejected(MimpUpdateRejection.InstallerUnavailable)
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, APK_MIME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .apply { clipData = ClipData.newRawUri("Mimp update", uri) }
        if (!intent.restrictToSystemHandler()) return MimpInstallAction.Rejected(MimpUpdateRejection.InstallerUnavailable)
        // The cache file is uniquely named and atomically published by the downloader. Detect any
        // missing/changed file before handing off; Android still validates the bytes it actually reads.
        if (readMimpPrivateApk(app.cacheDir, source.file) != source) return MimpInstallAction.Rejected(MimpUpdateRejection.InvalidFile)
        return MimpInstallAction.Confirm(intent)
    }

    @Suppress("DEPRECATION") // API 26–27 require GET_SIGNATURES and the int flags APIs.
    private fun inspect(source: MimpPrivateUpdateApk, advertisedVersion: String): MimpApkInspection {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES
            else PackageManager.GET_SIGNATURES
        val installed = runCatching { packageManager.getPackageInfo(app.packageName, flags).updatePackage() }.getOrNull()
            ?: return MimpApkInspection.Rejected(MimpUpdateRejection.InstalledPackageUnavailable)
        val candidate = runCatching { packageManager.getPackageArchiveInfo(source.file.path, flags)?.updatePackage() }.getOrNull()
            ?: return MimpApkInspection.Rejected(MimpUpdateRejection.UnreadableApk)
        val rejection = mimpPackageUpdateRejection(app.packageName, installed, candidate, advertisedVersion, Build.VERSION.SDK_INT)
        if (rejection != null) return MimpApkInspection.Rejected(rejection)
        if (readMimpPrivateApk(app.cacheDir, source.file) != source) return MimpApkInspection.Rejected(MimpUpdateRejection.InvalidFile)
        return MimpApkInspection.Verified(advertisedVersion, candidate.versionCode)
    }

    @Suppress("DEPRECATION")
    private fun PackageInfo.updatePackage(): MimpUpdatePackage {
        val modern = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
        return MimpUpdatePackage(
            packageName, versionName, if (modern) longVersionCode else versionCode.toLong(),
            applicationInfo?.minSdkVersion,
            (if (modern) signingInfo?.apkContentsSigners else signatures)?.map(Signature::toByteArray)
        )
    }

    @Suppress("DEPRECATION")
    private fun Intent.restrictToSystemHandler(): Boolean = runCatching {
        val flags = PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY
        val candidates = packageManager.queryIntentActivities(this, flags).mapNotNull { resolved ->
            val activity = resolved.activityInfo ?: return@mapNotNull null
            val system = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
            if (!activity.enabled || !activity.exported || activity.applicationInfo.flags and system == 0) null
            else ComponentName(activity.packageName, activity.name)
        }.distinct()
        // Never explicitly select an Android ResolverActivity or give the APK to a non-system app.
        val handler = candidates.singleOrNull() ?: packageManager.resolveActivity(this, flags)?.activityInfo?.let {
            ComponentName(it.packageName, it.name).takeIf(candidates::contains)
        } ?: return false
        component = handler
        true
    }.getOrDefault(false)

    private companion object {
        const val APK_MIME = "application/vnd.android.package-archive"
    }
}
