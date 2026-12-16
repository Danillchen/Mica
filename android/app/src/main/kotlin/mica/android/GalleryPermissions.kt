package mica.android

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

internal enum class GalleryAccess {

    Full,
    Partial,
    Denied
}

internal object GalleryPermissions {

    fun current(
        context: Context
    ): GalleryAccess {

        if (
            Build.VERSION.SDK_INT >=
                Build.VERSION_CODES.TIRAMISU
        ) {

            if (
                granted(
                    context,
                    Manifest.permission.READ_MEDIA_IMAGES
                )
            ) {

                return GalleryAccess.Full
            }

            if (
                Build.VERSION.SDK_INT >=
                    Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                granted(
                    context,
                    Manifest.permission
                        .READ_MEDIA_VISUAL_USER_SELECTED
                )
            ) {

                return GalleryAccess.Partial
            }

            return GalleryAccess.Denied
        }

        return if (
            granted(
                context,
                Manifest.permission.READ_EXTERNAL_STORAGE
            )
        ) {

            GalleryAccess.Full

        } else {

            GalleryAccess.Denied
        }
    }

    fun required(): Array<String> {

        return when {

            Build.VERSION.SDK_INT >=
                Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {

                arrayOf(
                    Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission
                        .READ_MEDIA_VISUAL_USER_SELECTED
                )
            }

            Build.VERSION.SDK_INT >=
                Build.VERSION_CODES.TIRAMISU -> {

                arrayOf(
                    Manifest.permission.READ_MEDIA_IMAGES
                )
            }

            else -> {

                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE
                )
            }
        }
    }

    private fun granted(
        context: Context,
        permission: String
    ): Boolean {

        return context.checkSelfPermission(
            permission
        ) == PackageManager.PERMISSION_GRANTED
    }
}