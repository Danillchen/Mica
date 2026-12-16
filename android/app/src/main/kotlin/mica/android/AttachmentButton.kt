package mica.android

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
internal fun AttachmentButton(modifier: Modifier = Modifier, enabled: Boolean, onClick: () -> Unit) =
    IconControl(Symbol.Attachment, "Прикрепить вложение", modifier, enabled = enabled, onClick = onClick)
