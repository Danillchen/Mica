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

    /** null means stale; Accepted(null) means display the recent stickers. */
    fun recentLoaded(requestRevision: Long, packIds: List<Long>, hasRecent: Boolean): Accepted? {
        if (requestRevision != revision) return null
        if (!initialChoicePending) return Accepted(null)
        initialChoicePending = false
        val initial = initialPack?.takeIf { it in packIds }
        return Accepted(initial ?: packIds.firstOrNull().takeUnless { hasRecent })
    }
}
