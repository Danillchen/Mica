package mica.android

import java.io.File

internal enum class MimpUpdateRejection {
    InvalidFile,
    UnreadableApk,
    InstalledPackageUnavailable,
    PackageMismatch,
    VersionNameMismatch,
    NotNewer,
    IncompatibleSdk,
    SignerMismatch,
    InstallerUnavailable,
    PermissionSettingsUnavailable
}

/** Values reported by Android's package manager, not release notes or asset filenames. */
internal data class MimpUpdatePackage(
    val packageName: String,
    val versionName: String?,
    val versionCode: Long,
    val minSdk: Int?,
    val currentSigners: List<ByteArray>?
)

private const val VERSION_PART = "(?:0|[1-9][0-9]{0,8})"
private const val NUMERIC_VERSION = "$VERSION_PART\\.$VERSION_PART\\.$VERSION_PART"
private val numericMimpVersionName = Regex(NUMERIC_VERSION)
private val mimpReadyApkName = Regex("Mimp-$NUMERIC_VERSION-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.apk")

internal data class MimpPrivateUpdateApk(val file: File, val length: Long, val modified: Long)

/** A generated `.apk` within the private update cache, never a partial file or a link out. */
internal fun readMimpPrivateApk(cacheDir: File, apk: File): MimpPrivateUpdateApk? = runCatching {
    if (!mimpReadyApkName.matches(apk.name)) return null
    val root = File(cacheDir.canonicalFile, "mimp-updates")
    val expected = File(root, apk.name)
    if (root.canonicalFile != root || apk.parentFile?.canonicalFile != root ||
        apk.canonicalFile != expected || !expected.isFile) return null
    val length = expected.length()
    if (length <= 0L) return null
    MimpPrivateUpdateApk(expected, length, expected.lastModified())
}.getOrNull()

internal fun mimpPackageUpdateRejection(
    applicationPackage: String,
    installed: MimpUpdatePackage,
    candidate: MimpUpdatePackage,
    advertisedVersion: String,
    deviceSdk: Int
): MimpUpdateRejection? = when {
    applicationPackage.isEmpty() || installed.packageName != applicationPackage || installed.versionCode <= 0L ->
        MimpUpdateRejection.InstalledPackageUnavailable
    candidate.packageName != applicationPackage -> MimpUpdateRejection.PackageMismatch
    !numericMimpVersionName.matches(advertisedVersion) || candidate.versionName != advertisedVersion ->
        MimpUpdateRejection.VersionNameMismatch
    candidate.versionCode <= installed.versionCode -> MimpUpdateRejection.NotNewer
    candidate.minSdk?.let { it > deviceSdk } == true -> MimpUpdateRejection.IncompatibleSdk
    !sameMimpCurrentSigners(installed.currentSigners, candidate.currentSigners) -> MimpUpdateRejection.SignerMismatch
    else -> null
}

private fun sameMimpCurrentSigners(installed: List<ByteArray>?, candidate: List<ByteArray>?): Boolean {
    if (installed.isNullOrEmpty() || candidate.isNullOrEmpty()) return false
    if (installed.any(ByteArray::isEmpty) || candidate.any(ByteArray::isEmpty)) return false
    // Platform certificates are byte strings and simultaneous signer order is not meaningful.
    return installed.all { expected -> candidate.any { it.contentEquals(expected) } } &&
        candidate.all { advertised -> installed.any { it.contentEquals(advertised) } }
}
