package mica.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import mica.network.ChatAttachment

@Composable
internal fun ConversationAttachments(
    attachments: List<ChatAttachment>,
    player: ConversationPlayer, messageId: String, interactive: Boolean,
    modifier: Modifier = Modifier,
    fileTransfers: Map<String, ChatsViewModel.FileTransfer> = emptyMap(),
    onFileAction: ((ChatAttachment.File) -> Unit)? = null
) {
    if (attachments.isEmpty()) return

    val photos = attachments.filterIsInstance<ChatAttachment.Photo>()
    val others = attachments.filterNot {
        it is ChatAttachment.Photo
    }

    // A history refresh creates new Photo objects, even for an unchanged album.
    // Keep an open pager only for the same message and the same ordered set of IDs.
    val album = remember(messageId, photos) { photoAlbumIdentity(messageId, photos) { it.id } }
    val openPhotoSaver = remember(album, interactive) {
        listSaver<Int, String>(
            save = { album.saveOpenPhoto(it, interactive) },
            restore = { album.restoreOpenPhoto(it, interactive) }
        )
    }
    // Changing policy clears an open viewer; switching it back on does not reopen anything.
    var viewerIndex by rememberSaveable(album, interactive, stateSaver = openPhotoSaver) { mutableStateOf(-1) }
    var viewerOpening by rememberSaveable(album) { mutableLongStateOf(0L) }

    val selectedIndex = viewerIndex
    if (interactive && selectedIndex in photos.indices) {
        // Restore a swipe after recreation, but never borrow the pager from an earlier opening.
        key(album, viewerOpening) {
            PhotoViewer(
                photos = photos,
                initialIndex = selectedIndex,
                album = album,
                opening = viewerOpening,
                onDismiss = { viewerIndex = -1 }
            )
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (photos.isNotEmpty()) {
            PhotoAlbum(
                photos = photos,
                interactive = interactive,
                onOpen = { photo ->
                    val index = photos.indexOf(photo)
                    if (interactive && index >= 0) {
                        viewerOpening++
                        viewerIndex = index
                    }
                }
            )
        }

        others.forEachIndexed { index, attachment ->
            key("other-$index") {
                when (attachment) {

                    is ChatAttachment.Video, is ChatAttachment.Audio ->
                        MediaTile(attachment, messageId, player, interactive)

                    is ChatAttachment.File -> {
                        val transfer =
                            fileTransfers[
                                attachment.id.toString()
                            ]

                        val transferState =
                            transfer?.state
                                ?: if (onFileAction != null)
                                    FileTransferState.Available
                                else
                                    FileTransferState.Unavailable

                        ConversationFile(
                            attachment = attachment,
                            transferState = transferState,
                            progress = transfer?.progress,
                            downloadedBytes =
                                transfer?.downloadedBytes ?: 0L,
                            totalBytes =
                                transfer?.totalBytes,
                            downloadedFile =
                                transfer?.downloadedFile,
                            onAction = onFileAction?.takeIf { interactive }?.let { action ->
                                { action(attachment) }
                            }
                        )
                    }

                    is ChatAttachment.Unsupported -> {
                        AttachmentPlaceholder("Вложение")
                    }

                    else -> Unit
                }
            }
        }
    }
}

@Composable
private fun PhotoAlbum(
    photos: List<ChatAttachment.Photo>,
    interactive: Boolean,
    onOpen: (ChatAttachment.Photo) -> Unit
) {
    when (photos.size) {
        1 -> {
            ConversationPhoto(
                attachment = photos[0],
                modifier = Modifier.fillMaxWidth(),
                allowNetwork = true,
                interactive = interactive,
                onOpen = onOpen,
                imageContentScale = ContentScale.Fit
            )
        }

        2 -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement =
                    Arrangement.spacedBy(6.dp)
            ) {
                photos.forEach { photo ->
                    ConversationPhoto(
                        attachment = photo,
                        modifier = Modifier.weight(1f),
                        allowNetwork = true,
                        interactive = interactive,
                        onOpen = onOpen,
                        forcedAspectRatio = 1f,
                        imageContentScale = ContentScale.Crop
                    )
                }
            }
        }

        3 -> {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement =
                    Arrangement.spacedBy(6.dp)
            ) {
                ConversationPhoto(
                    attachment = photos[0],
                    modifier = Modifier.fillMaxWidth(),
                    allowNetwork = true,
                    interactive = interactive,
                    onOpen = onOpen,
                    forcedAspectRatio = 1.45f,
                    imageContentScale = ContentScale.Crop
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement =
                        Arrangement.spacedBy(6.dp)
                ) {
                    photos.drop(1).forEach { photo ->
                        ConversationPhoto(
                            attachment = photo,
                            modifier = Modifier.weight(1f),
                            allowNetwork = true,
                            interactive = interactive,
                            onOpen = onOpen,
                            forcedAspectRatio = 1f,
                            imageContentScale = ContentScale.Crop
                        )
                    }
                }
            }
        }

        4 -> {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement =
                    Arrangement.spacedBy(6.dp)
            ) {
                photos.chunked(2).forEach { rowPhotos ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement =
                            Arrangement.spacedBy(6.dp)
                    ) {
                        rowPhotos.forEach { photo ->
                            ConversationPhoto(
                                attachment = photo,
                                modifier = Modifier.weight(1f),
                                allowNetwork = true,
                                interactive = interactive,
                                onOpen = onOpen,
                                forcedAspectRatio = 1f,
                                imageContentScale = ContentScale.Crop
                            )
                        }
                    }
                }
            }
        }

        else -> {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement =
                    Arrangement.spacedBy(6.dp)
            ) {
                photos.chunked(2).forEach { rowPhotos ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement =
                            Arrangement.spacedBy(6.dp)
                    ) {
                        rowPhotos.forEach { photo ->
                            ConversationPhoto(
                                attachment = photo,
                                modifier = Modifier.weight(1f),
                                allowNetwork = true,
                                interactive = interactive,
                                onOpen = onOpen,
                                forcedAspectRatio = 1f,
                                imageContentScale = ContentScale.Crop
                            )
                        }

                        if (rowPhotos.size == 1) {
                            Spacer(
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AttachmentPlaceholder(
    title: String
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        BasicText(
            text = title,
            style = uiStyle(
                color = Palette.muted,
                fontSize = 13.sp
            )
        )
    }
}
