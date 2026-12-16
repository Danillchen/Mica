package mica.android

import mica.network.SendState

internal data class MessageSendResult(
    val state: SendState,
    val message: ConversationMessage? = null,
    val clientId: Long? = null
)