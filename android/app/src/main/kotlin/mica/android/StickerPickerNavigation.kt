package mica.android

/** Navigation belongs to this picker opening, not to an asynchronous catalog response. */
internal class StickerPickerNavigation(private val initialPack: Long?) {
    private var initialChoicePending = true
    var revision = 0L
        private set

    fun explicitChoice() {
        initialChoicePending = false
        revision++
    }

    data class Accepted(val packId: Long?)

    /** A direct entry can resolve as soon as its pack arrives; recent metadata is optional. */
    fun directPackLoaded(requestRevision: Long, packIds: List<Long>): Long? {
        if (requestRevision != revision || !initialChoicePending) return null
        val pack = initialPack?.takeIf { it in packIds } ?: return null
        initialChoicePending = false
        return pack
    }

    /** null means stale; Accepted(null) means display the recent stickers. */
    fun recentLoaded(requestRevision: Long, packIds: List<Long>, hasRecent: Boolean): Accepted? {
        if (requestRevision != revision) return null
        directPackLoaded(requestRevision, packIds)?.let { return Accepted(it) }
        if (!initialChoicePending) return Accepted(null)
        initialChoicePending = false
        return Accepted(packIds.firstOrNull().takeUnless { hasRecent })
    }
}
