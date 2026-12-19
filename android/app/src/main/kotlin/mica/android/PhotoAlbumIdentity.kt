package mica.android

import java.math.BigInteger

/** Two occurrences of the same photo are distinct pages; order and multiplicity matter. */
internal data class PhotoAlbumIdentity(val messageId: String, val orderedIds: List<BigInteger>) {
    fun saveOpenPhoto(index: Int, interactive: Boolean = true): List<String> =
        if (interactive && index in orderedIds.indices) {
            listOf(messageId, index.toString()) + orderedIds.map { it.toString() }
        } else emptyList()

    fun restoreOpenPhoto(saved: List<String>, interactive: Boolean = true): Int? {
        if (!interactive) return null
        val index = saved.getOrNull(1)?.toIntOrNull() ?: return null
        // rememberSaveable inputs reset current state, but they are not checked during restoration.
        return index.takeIf { it in orderedIds.indices && saved == saveOpenPhoto(it) }
    }
}

internal fun <T> photoAlbumIdentity(
    messageId: String,
    photos: List<T>,
    idOf: (T) -> BigInteger
): PhotoAlbumIdentity = PhotoAlbumIdentity(messageId, photos.map(idOf))
