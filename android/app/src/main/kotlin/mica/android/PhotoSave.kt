package mica.android

import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import mica.network.ChatAttachment

internal val ChatAttachment.Photo.exportUrl: String? get() = baseUrl ?: previewUrl

/** Only a user action starts a save. Do not retain a pending download across account or chat changes. */
@Stable
internal class PhotoSave {
    class Request(val messageId: String, val item: ChatAttachment.Photo, val viewer: ConversationPhotoViewerOpen?)
    var pending by mutableStateOf<Request?>(null)
        private set

    fun start(id: String, item: ChatAttachment.Photo, viewer: ConversationPhotoViewerOpen? = null) {
        if (pending == null && item.exportUrl != null) pending = Request(id, item, viewer)
    }

    fun cancel() { pending = null }
}

@Composable
internal fun rememberPhotoSave(
    scope: ConversationPhotoViewerScope, history: ConversationPhotoHistory, viewer: ConversationPhotoViewerOpen?
): PhotoSave {
    val context = LocalContext.current
    val owner = remember(scope, context) { PhotoSave() }
    val request = owner.pending ?: return owner
    val valid = request.viewer === viewer && history.canExport(request.messageId, request.item)
    if (!valid) {
        SideEffect { if (owner.pending === request) owner.cancel() }
        return owner
    }
    LaunchedEffect(owner, request) {
        try {
            val photo = AttachmentImageLoader.exportPhoto(checkNotNull(request.item.exportUrl))
            val activity = findMicaActivity(context) ?: return@LaunchedEffect
            if (owner.pending !== request ||
                !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            ) return@LaunchedEffect
            if (photo != null) activity.savePhoto(photo)
            else Toast.makeText(context, "Не удалось получить фото для сохранения", Toast.LENGTH_SHORT).show()
        } finally {
            if (owner.pending === request) owner.cancel()
        }
    }
    return owner
}
