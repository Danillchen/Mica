package mica.android

/** EXIF orientation expressed as a clockwise rotation, then a horizontal reflection. */
internal data class PhotoOrientation(val rotation: Int = 0, val reflectX: Boolean = false) {
    companion object {
        fun fromExif(value: Int): PhotoOrientation = when (value) {
            2 -> PhotoOrientation(reflectX = true)
            3 -> PhotoOrientation(180)
            4 -> PhotoOrientation(180, reflectX = true)
            5 -> PhotoOrientation(90, reflectX = true)
            6 -> PhotoOrientation(90)
            7 -> PhotoOrientation(270, reflectX = true)
            8 -> PhotoOrientation(270)
            else -> PhotoOrientation()
        }
    }
}
