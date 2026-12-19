package mica.android

import java.math.BigInteger

/** Two occurrences of the same photo are distinct pages; order and multiplicity matter. */
internal data class PhotoAlbumIdentity(val messageId: String, val orderedIds: List<BigInteger>)

internal fun <T> photoAlbumIdentity(
    messageId: String,
    photos: List<T>,
    idOf: (T) -> BigInteger
): PhotoAlbumIdentity = PhotoAlbumIdentity(messageId, photos.map(idOf))
