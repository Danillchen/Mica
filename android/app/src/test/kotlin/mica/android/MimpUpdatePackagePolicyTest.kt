package mica.android

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MimpUpdatePackagePolicyTest {
    @get:Rule val folder = TemporaryFolder()

    private val app = "mica.android"
    private val readyName = "Mimp-0.2.20-3eb14825-77a2-4c0c-89e9-b7be6d91d130.apk"
    private val firstCert = byteArrayOf(1, 2, 3)
    private val secondCert = byteArrayOf(4, 5, 6)
    private val installed = MimpUpdatePackage(app, "0.2.19", (1L shl 32) + 219, 26, listOf(firstCert, secondCert))
    private val candidate = installed.copy(versionName = "0.2.20", versionCode = (1L shl 32) + 220)

    private fun reject(
        update: MimpUpdatePackage = candidate,
        advertised: String = "0.2.20",
        installedPackage: MimpUpdatePackage = installed,
        sdk: Int = 36
    ) = mimpPackageUpdateRejection(app, installedPackage, update, advertised, sdk)

    @Test fun requiresExactPackageAndValidOwnPackageMetadata() {
        assertEquals(MimpUpdateRejection.PackageMismatch, reject(candidate.copy(packageName = "mica.android.extra")))
        assertEquals(MimpUpdateRejection.InstalledPackageUnavailable,
            reject(installedPackage = installed.copy(packageName = "another.app")))
        assertEquals(MimpUpdateRejection.InstalledPackageUnavailable,
            reject(installedPackage = installed.copy(versionCode = 0)))
    }

    @Test fun requiresTheExactAdvertisedNumericVersionName() {
        assertEquals(MimpUpdateRejection.VersionNameMismatch, reject(candidate.copy(versionName = "0.2.21")))
        assertEquals(MimpUpdateRejection.VersionNameMismatch, reject(candidate.copy(versionName = "0.2.020")))
        assertEquals(MimpUpdateRejection.VersionNameMismatch, reject(candidate.copy(versionName = null)))
        assertEquals(MimpUpdateRejection.VersionNameMismatch, reject(candidate.copy(versionName = "v0.2.20"), "v0.2.20"))
    }

    @Test fun requiresAStrictlyNewerLongVersionCode() {
        assertEquals(MimpUpdateRejection.NotNewer, reject(candidate.copy(versionCode = installed.versionCode)))
        assertEquals(MimpUpdateRejection.NotNewer, reject(candidate.copy(versionCode = 9999)))
        assertNull(reject(candidate.copy(versionCode = 2L shl 32)))
    }

    @Test fun orientsMinimumSdkAgainstTheActualDevice() {
        assertEquals(MimpUpdateRejection.IncompatibleSdk, reject(candidate.copy(minSdk = 28), sdk = 27))
        assertNull(reject(candidate.copy(minSdk = 27), sdk = 27))
    }

    @Test fun requiresAllAndOnlyTheCurrentSignerCertificates() {
        assertNull(reject(candidate.copy(currentSigners = listOf(secondCert.copyOf(), firstCert.copyOf()))))
        assertEquals(MimpUpdateRejection.SignerMismatch, reject(candidate.copy(currentSigners = listOf(firstCert))))
        assertEquals(MimpUpdateRejection.SignerMismatch,
            reject(candidate.copy(currentSigners = listOf(firstCert, secondCert, byteArrayOf(9)))))
        assertEquals(MimpUpdateRejection.SignerMismatch,
            reject(candidate.copy(currentSigners = listOf(firstCert, byteArrayOf(4, 5, 7)))))
    }

    @Test fun rejectsMissingUnsignedOrEmptySignerMetadata() {
        assertEquals(MimpUpdateRejection.SignerMismatch, reject(candidate.copy(currentSigners = null)))
        assertEquals(MimpUpdateRejection.SignerMismatch, reject(candidate.copy(currentSigners = emptyList())))
        assertEquals(MimpUpdateRejection.SignerMismatch, reject(candidate.copy(currentSigners = listOf(byteArrayOf()))))
        assertEquals(MimpUpdateRejection.SignerMismatch, reject(installedPackage = installed.copy(currentSigners = null)))
    }

    @Test fun acceptsOnlyAnExistingGeneratedReadyFileInThePrivateUpdateDirectory() {
        val cache = folder.newFolder()
        val dir = File(cache, "mimp-updates").apply { mkdir() }
        val ready = File(dir, readyName)
        assertNull(readMimpPrivateApk(cache, ready))
        ready.writeBytes(byteArrayOf())
        assertNull(readMimpPrivateApk(cache, ready))
        ready.writeBytes(byteArrayOf(123))
        val inspected = checkNotNull(readMimpPrivateApk(cache, ready))
        assertEquals(1L, inspected.length)
        ready.appendBytes(byteArrayOf(42))
        assertNotEquals(inspected, readMimpPrivateApk(cache, ready))

        val partial = File(dir, "mimp-update-temp.part").apply { writeBytes(byteArrayOf(123)) }
        val other = File(dir, "package.apk").apply { writeBytes(byteArrayOf(123)) }
        val outside = File(cache, readyName).apply { writeBytes(byteArrayOf(123)) }
        assertNull(readMimpPrivateApk(cache, partial))
        assertNull(readMimpPrivateApk(cache, other))
        assertNull(readMimpPrivateApk(cache, outside))
    }

    @Test fun rejectsSymlinkingTheGeneratedFileOrTheCacheSubdirectory() {
        val cache = folder.newFolder()
        val dir = File(cache, "mimp-updates").apply { mkdir() }
        val outside = folder.newFolder()
        val target = File(outside, readyName).apply { writeBytes(byteArrayOf(123)) }
        val link = File(dir, readyName)
        Files.createSymbolicLink(link.toPath(), target.toPath())
        assertNull(readMimpPrivateApk(cache, link))
        Files.delete(link.toPath())
        Files.delete(dir.toPath())
        Files.createSymbolicLink(dir.toPath(), outside.toPath())
        assertNull(readMimpPrivateApk(cache, link))
    }
}
