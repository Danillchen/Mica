package mica.android

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.util.Locale

internal object AttachmentFileOpener {

    private val knownMimeTypes = mapOf(

        "pdf" to
            "application/pdf",

        "doc" to
            "application/msword",

        "docx" to
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",

        "xls" to
            "application/vnd.ms-excel",

        "xlsx" to
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",

        "ppt" to
            "application/vnd.ms-powerpoint",

        "pptx" to
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",

        "txt" to "text/plain",
        "csv" to "text/csv",
        "rtf" to "application/rtf",

        "zip" to "application/zip",
        "rar" to "application/vnd.rar",
        "7z" to "application/x-7z-compressed",

        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "png" to "image/png",
        "webp" to "image/webp",

        "mp3" to "audio/mpeg",
        "mp4" to "video/mp4"
    )

    private fun mimeType(
        name: String
    ): String {

        val extension = name
            .substringAfterLast('.', "")
            .lowercase(Locale.ROOT)

        return knownMimeTypes[extension]
            ?: MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(extension)
            ?: "application/octet-stream"
    }

    fun open(
        context: Context,
        downloaded:
            AttachmentFileLoader.DownloadedFile
    ): Boolean {

        try {

            val directory = File(
                context.cacheDir,
                "mica-attachments"
            ).canonicalFile

            val file =
                downloaded.file.canonicalFile

            if (
                !file.isFile ||
                file.parentFile != directory ||
                file.length() != downloaded.size
            ) {

                notify(
                    context,
                    "Файл недоступен"
                )

                return false
            }

            val mime =
                mimeType(downloaded.displayName)

            if (!canOpenAttachment(downloaded.displayName) ||
                mime == "application/vnd.android.package-archive"
            ) {

                notify(
                    context,
                    "Открытие исполняемых файлов не поддерживается"
                )

                return false
            }

            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.attachments",
                file,
                downloaded.displayName
            )

            val intent = Intent(
                Intent.ACTION_VIEW
            ).apply {

                setDataAndType(uri, mime)

                clipData = ClipData.newRawUri(
                    "attachment",
                    uri
                )

                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }

            val chooser = Intent.createChooser(
                intent,
                "Открыть файл"
            ).apply {

                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }

            MediaCache.documents(context).retain(file)
            context.startActivity(chooser)

            NetDiagnostics.write(
                "FILE_OPEN REQUESTED"
            )

            return true

        } catch (_: ActivityNotFoundException) {

            notify(
                context,
                "Нет приложения для открытия файла"
            )

        } catch (_: Exception) {

            NetDiagnostics.write(
                "FILE_OPEN FAILED"
            )

            notify(
                context,
                "Не удалось открыть файл"
            )
        }

        return false
    }

    private fun notify(
        context: Context,
        message: String
    ) {

        Toast.makeText(
            context,
            message,
            Toast.LENGTH_SHORT
        ).show()
    }
}