package mica.android

import mica.network.ChatKind
import mica.network.ChatMessageActions
import mica.network.ChatSend
import mica.network.SendState
import mica.protocol.Packet
import mica.protocol.Value
import org.junit.Assert.*
import org.junit.Test

class MessageActionsTests {
    private val chat = Chat("1", "Fixture", "", kind = ChatKind.DIALOG)
    private val owned = ConversationMessage("4", "1", 100, "original", true, false, false)
    private val id = 4.toBigInteger()
    private val chatId = 1.toBigInteger()

    @Test fun repliesKeepOwnAttachments() {
        val file = Value.Object(mapOf("_type" to Value.Text("FILE"), "fileId" to Value.Integer(8.toBigInteger())))
        val body = ChatSend.requestBody(chatId, "", -12, listOf(file), id)
        val message = (body.fields["message"] as Value.Object).fields
        assertEquals(Value.Array(listOf(file)), message["attaches"])
        assertEquals(Value.Object(mapOf("type" to Value.Text("REPLY"), "messageId" to Value.Integer(id))), message["link"])
    }

    @Test fun forwardsBySourceReferenceWithoutUploading() {
        val payload = ChatMessageActions.forwardBody(9.toBigInteger(), chatId, id, -5)
        val message = (payload.fields["message"] as Value.Object).fields
        val link = (message["link"] as Value.Object).fields
        assertEquals(Value.Integer(9.toBigInteger()), payload.fields["chatId"])
        assertEquals(Value.Text("FORWARD"), link["type"])
        assertEquals(Value.Integer(chatId), link["chatId"])
        assertEquals(Value.Text("4"), link["messageId"])
        assertEquals(Value.Array(emptyList()), message["attaches"])
    }

    @Test fun editingCaptionOmitsAttachments() {
        val payload = ChatMessageActions.editBody(chatId, id, "new caption").fields
        assertEquals(Value.Text("new caption"), payload["text"])
        assertEquals(Value.Integer(id), payload["messageId"])
        assertFalse("attachments" in payload)
    }

    @Test fun deleteScopesAndConfirmation() {
        val payload = ChatMessageActions.deleteBody(chatId, listOf(id, 5.toBigInteger()), true)
        assertEquals(Value.Bool(true), payload.fields["forMe"])
        assertEquals(Value.Array(listOf(Value.Integer(id), Value.Integer(5.toBigInteger()))), payload.fields["messageIds"])
        assertEquals(SendState.ACCEPTED, ChatMessageActions.result(Packet(11, 1, 1, 66, Value.Object(emptyMap())), 66))
        assertEquals(SendState.UNCONFIRMED, ChatMessageActions.result(Packet(11, 1, 1, 64, payload), 66))
        assertEquals(SendState.REJECTED, ChatMessageActions.result(Packet(11, 3, 1, 66, payload), 66))
    }

    @Test fun deletionEventAcceptsChatObjectAndDeduplicatesIds() {
        val body = Value.Object(mapOf(
            "chat" to Value.Object(mapOf("id" to Value.Integer(chatId))),
            "messageIds" to Value.Array(listOf(Value.Integer(id), Value.Text("4"), Value.Text("invalid")))
        ))
        val events = ConversationEvents.changes(Packet(11, 0, 1, 142, body), chatId)
        assertEquals("1", events.single().chatId)
        assertEquals("4", events.single().message.id)
        assertTrue(events.single().message.removed)
    }

    @Test fun safeRightsForOwnForeignRemovedAndReadOnlyMessages() {
        val rights = messageActionRights(chat, owned)
        assertTrue(rights.edit && rights.deleteForEveryone && rights.reply && rights.copy)
        val foreign = messageActionRights(chat, owned.copy(outgoing = false))
        assertFalse(foreign.edit || foreign.deleteForEveryone)
        assertTrue(foreign.delete && foreign.forward)
        assertEquals(MessageActionRights(), messageActionRights(chat, owned.copy(removed = true)))
        val readOnly = messageActionRights(chat.copy(kind = ChatKind.CHANNEL), owned)
        assertFalse(readOnly.reply || readOnly.delete || readOnly.edit)
    }

    @Test fun partialEditPreservesAttachmentsAndOlderEditCannotOverwrite() {
        val before = owned.copy(hasAttachments = true)
        val edit = owned.copy(text = "changed", edited = true, partial = true, revision = 200)
        val changed = ConversationMerge.merge(listOf(before), listOf(edit)).single()
        assertTrue(changed.hasAttachments)
        assertTrue(changed.edited)
        assertEquals("changed", changed.text)
        val late = edit.copy(text = "late", revision = 150)
        assertEquals(changed, ConversationMerge.merge(listOf(changed), listOf(late)).single())
    }

    @Test fun deletedMessageCannotBeRestoredByOlderHistory() {
        val removed = ConversationMerge.merge(listOf(owned), listOf(ConversationEvents.removed(owned.id))).single()
        assertTrue(removed.removed)
        assertNull(removed.text)
        assertEquals(removed, ConversationMerge.merge(listOf(removed), listOf(owned)).single())
    }
}
