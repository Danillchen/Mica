package mica.android

import java.io.IOException
import java.util.concurrent.CancellationException

/** EXIF orientation expressed as a clockwise rotation, then a horizontal reflection. */
internal data class PhotoOrientation(val rotation: Int = 0, val reflectX: Boolean = false) {
    companion object {
        fun forPreview(mime: String?, sdk: Int, readOrientation: () -> Int?): PhotoOrientation {
            // The framework EXIF reader gained PNG and WebP support in Android 11 (API 30).
            val supported = when (mime) {
                "image/jpeg" -> true
                "image/png", "image/webp" -> sdk >= 30
                else -> false
            }
            if (!supported) return PhotoOrientation()

            val value = try {
                readOrientation()
            } catch (error: CancellationException) {
                throw error
            } catch (_: IOException) {
                null
            } catch (_: RuntimeException) {
                null
            }
            // Metadata is optional; a usable decoded thumbnail is better than a placeholder.
            return value?.let(::fromExif) ?: PhotoOrientation()
        }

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
