package mica.android

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import mica.network.*
import mica.protocol.Value

internal data class Participant(val name: String?, val avatar: String?)

/** One directory per signed-in session. Only look up IDs already supplied by MAX. */
internal class ParticipantDirectory(
    private val fetch: suspend (Int, Value.Object) -> Value.Object,
    private val now: () -> Long = System::currentTimeMillis
) {
    private val mutable = MutableStateFlow<Map<String, Participant>>(emptyMap())
    val entries = mutable.asStateFlow()
    private val pending = mutableSetOf<String>()
    private val retryAt = LinkedHashMap<String, Long>()
    private var epoch = 0L

    @Synchronized fun clear() {
        epoch++
        pending.clear()
        retryAt.clear()
        mutable.value = emptyMap()
    }

    private fun read(body: Value.Object, allowed: Set<String>?): Map<String, Participant> {
        val items = (body.fields["contacts"] as? Value.Array)?.values ?: return emptyMap()
        val out = LinkedHashMap<String, Participant>()
        for (item in items) {
            val fields = (item as? Value.Object)?.fields ?: continue
            val id = fields["id"].chatNumericId()?.takeIf { it.signum() > 0 && it.bitLength() <= 63 }?.toString() ?: continue
            if (allowed != null && id !in allowed) continue
            val name = ChatList.contactName(item)?.take(160)?.let(ChatList::safeTitle)?.takeIf(String::isNotBlank)
            val avatar = ChatList.contactAvatar(item)?.takeIf { allowedAvatarUrl(it) != null }
            if (name != null || avatar != null) out[id] = Participant(name, avatar)
            if (out.size >= CAPACITY) break
        }
        return out
    }

    @Synchronized private fun publish(batch: Map<String, Participant>, expected: Long) {
        if (epoch != expected || batch.isEmpty()) return
        val updated = LinkedHashMap(mutable.value)
        for ((id, profile) in batch) {
            val old = updated.remove(id)
            updated[id] = Participant(profile.name ?: old?.name, profile.avatar ?: old?.avatar)
        }
        while (updated.size > CAPACITY) updated.remove(updated.keys.first())
        mutable.value = updated
    }

    fun seed(body: Value.Object) {
        val expected = synchronized(this) { epoch }
        publish(read(body, null), expected)
    }

    suspend fun resolve(ids: Iterable<String>): Map<String, Participant> {
        val requested = ids.asSequence().filter { id ->
            id.length in 1..19 && id.toLongOrNull()?.let { it > 0 && it.toString() == id } == true
        }.distinct().take(BATCH).toList()
        val expected: Long
        val batch: Set<String>
        synchronized(this) {
            expected = epoch
            val current = mutable.value
            val time = now()
            batch = requested.filterTo(linkedSetOf()) { id ->
                val person = current[id]
                (person?.name == null || person.avatar == null) &&
                    time >= (retryAt[id] ?: 0L) && pending.add(id)
            }
        }
        if (batch.isNotEmpty()) {
            var retryDelay = 0L
            try {
                val body = fetch(ChatTools.CONTACTS, LocalContract.fields("contactIds" to Value.Array(
                    batch.map { Value.Integer(it.toBigInteger()) })))
                val result = withContext(Dispatchers.Default) { read(body, batch) }
                publish(result, expected)
                retryDelay = 10 * 60_000L
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // Optional enrichment must not interrupt history loading or trigger a reconnect.
                retryDelay = 30_000L
            } finally {
                synchronized(this) {
                    if (expected == epoch) {
                        pending.removeAll(batch)
                        if (retryDelay > 0) for (id in batch) retryAt[id] = now() + retryDelay
                        while (retryAt.size > CAPACITY) retryAt.remove(retryAt.keys.first())
                    }
                }
            }
        }
        val snapshot = mutable.value
        return requested.mapNotNull { id -> snapshot[id]?.let { id to it } }.toMap()
    }

    private companion object {
        const val BATCH = 64
        const val CAPACITY = 2048
    }
}
