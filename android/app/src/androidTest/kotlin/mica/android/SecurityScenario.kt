package mica.android

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import java.util.UUID
import java.io.File

internal class SecurityScenario(private val test: Instrumentation) {
    fun run() {
        val output = Bundle()
        val context = test.targetContext
        val namespace = "mica-g-isolated-" + UUID.randomUUID()
        val first = AndroidSessionStore(context, "$namespace-a")
        val second = AndroidSessionStore(context, "$namespace-b")
        val temp = File(context.cacheDir, namespace)
        var passed = false
        try {
            val tokenA = "synthetic-session-A".encodeToByteArray()
            val tokenB = "synthetic-session-B".encodeToByteArray()
            first.save(tokenA)
            second.save(tokenB)
            check(first.load()?.contentEquals(tokenA) == true)
            check(second.load()?.contentEquals(tokenB) == true)
            val prefsA = context.getSharedPreferences("$namespace-a", 0)
            val prefsB = context.getSharedPreferences("$namespace-b", 0)
            val encryptedA = checkNotNull(prefsA.getString("encrypted-session", null))
            check(!encryptedA.contains("synthetic-session-A"))
            val encryptedB = checkNotNull(prefsB.getString("encrypted-session", null))
            check(prefsA.edit().putString("encrypted-session", encryptedB).commit())
            check(runCatching(first::load).exceptionOrNull() is SessionStorageException)
            first.clear()
            check(first.load() == null)
            check(second.load()?.contentEquals(tokenB) == true)

            check(temp.mkdir())
            val cache = DocumentCacheQuota(temp.canonicalFile, 64)
            val lease = checkNotNull(cache.reserve(48))
            val partial = File(temp, "synthetic.part")
            partial.writeBytes(ByteArray(16))
            check(!cache.clear())
            check(partial.exists())
            lease.close()
            check(cache.clear() && !partial.exists())
            check(second.load()?.contentEquals(tokenB) == true)
            output.putString("stream", "\nPASS isolated Keystore namespaces, corruption handling, cache protection and cleanup\n")
            passed = true
        } catch (error: Throwable) {
            output.putString("stream", "\nFAIL ${error.javaClass.simpleName} at ${error.stackTrace.firstOrNull()}\n")
        } finally {
            runCatching(first::clear)
            runCatching(second::clear)
            File(temp, "synthetic.part").delete()
            temp.delete()
            context.deleteSharedPreferences("$namespace-a")
            context.deleteSharedPreferences("$namespace-b")
        }
        test.finish(if (passed) Activity.RESULT_OK else Activity.RESULT_CANCELED, output)
    }
}
