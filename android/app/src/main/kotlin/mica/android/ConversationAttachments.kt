package mica.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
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
    onFileAction: ((ChatAttachment.File) -> Unit)? = null,
    onMenu: (() -> Unit)?,
    onPhotoMenu: ((ChatAttachment.Photo) -> Unit)?,
    onOpenPhoto: (PhotoAlbumIdentity, Int) -> Unit
) {
    if (attachments.isEmpty()) return

    val photos = attachments.filterIsInstance<ChatAttachment.Photo>()
    val others = attachments.filterNot {
        it is ChatAttachment.Photo
    }

    // Send the displayed order with the tapped index; the conversation rechecks them against live rows.
    val album = remember(messageId, photos) { photoAlbumIdentity(messageId, photos) { it.id } }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (photos.isNotEmpty()) {
            PhotoAlbum(
                photos = photos,
                interactive = interactive,
                onMenu = onPhotoMenu,
                onOpen = { index -> if (interactive) onOpenPhoto(album, index) }
            )
        }

        others.forEachIndexed { index, attachment ->
            key("other-$index") {
                when (attachment) {

                    is ChatAttachment.Video, is ChatAttachment.Audio ->
                        MediaTile(attachment, messageId, player, interactive, onMenu)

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
    onMenu: ((ChatAttachment.Photo) -> Unit)?,
    onOpen: (Int) -> Unit
) {
    when (photos.size) {
        1 -> {
            ConversationPhoto(
                attachment = photos[0],
                modifier = Modifier.fillMaxWidth(),
                allowNetwork = true,
                interactive = interactive,
                onMenu = onMenu,
                onOpen = { onOpen(0) },
                imageContentScale = ContentScale.Fit
            )
        }

        2 -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement =
                    Arrangement.spacedBy(6.dp)
            ) {
                photos.forEachIndexed { index, photo ->
                    ConversationPhoto(
                        attachment = photo,
                        modifier = Modifier.weight(1f),
                        allowNetwork = true,
                        interactive = interactive,
                        onMenu = onMenu,
                        onOpen = { onOpen(index) },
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
                    onMenu = onMenu,
                    onOpen = { onOpen(0) },
                    forcedAspectRatio = 1.45f,
                    imageContentScale = ContentScale.Crop
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement =
                        Arrangement.spacedBy(6.dp)
                ) {
                    photos.drop(1).forEachIndexed { index, photo ->
                        ConversationPhoto(
                            attachment = photo,
                            modifier = Modifier.weight(1f),
                            allowNetwork = true,
                            interactive = interactive,
                            onMenu = onMenu,
                            onOpen = { onOpen(index + 1) },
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
                photos.chunked(2).forEachIndexed { row, rowPhotos ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement =
                            Arrangement.spacedBy(6.dp)
                    ) {
                        rowPhotos.forEachIndexed { column, photo ->
                            ConversationPhoto(
                                attachment = photo,
                                modifier = Modifier.weight(1f),
                                allowNetwork = true,
                                interactive = interactive,
                                onMenu = onMenu,
                                onOpen = { onOpen(row * 2 + column) },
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
                photos.chunked(2).forEachIndexed { row, rowPhotos ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement =
                            Arrangement.spacedBy(6.dp)
                    ) {
                        rowPhotos.forEachIndexed { column, photo ->
                            ConversationPhoto(
                                attachment = photo,
                                modifier = Modifier.weight(1f),
                                allowNetwork = true,
                                interactive = interactive,
                                onMenu = onMenu,
                                onOpen = { onOpen(row * 2 + column) },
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
