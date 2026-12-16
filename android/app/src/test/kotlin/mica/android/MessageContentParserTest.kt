package mica.android

import mica.protocol.Value
import mica.network.ChatAttachment
import mica.network.MessageContentParser
import mica.network.MessageLinkKind

import org.junit.Test
import org.junit.Assert.*

class MessageContentParserTest {

    private fun obj(
        vararg fields: Pair<String, Value>
    ): Value.Object =
        Value.Object(mapOf(*fields))

    private fun number(
        value: Long
    ): Value.Integer =
        Value.Integer(value.toBigInteger())

    private fun text(
        value: String
    ): Value.Text =
        Value.Text(value)

    private fun file(): Value.Object =
        obj(
            "_type" to text("FILE"),
            "fileId" to number(101),
            "name" to text("test.xlsx"),
            "size" to number(1024)
        )

    private fun linked(
        type: String,
        original: Value.Object
    ): Value.Object =
        obj(
            "type" to text(type),
            "chatId" to number(20),
            "message" to original
        )

    @Test
    fun plainMessage() {

        val result = MessageContentParser.parse(
            obj(
                "text" to text("Hello")
            ).fields
        )

        assertEquals("Hello", result.text)
        assertFalse(result.hasAttachments)
        assertNull(result.link)
    }

    @Test
    fun forwardedExcel() {

        val original = obj(
            "id" to number(100),
            "text" to text(""),
            "attaches" to Value.Array(
                listOf(file())
            )
        )

        val result = MessageContentParser.parse(
            obj(
                "text" to text(""),
                "attaches" to Value.Array(
                    emptyList()
                ),
                "link" to linked(
                    "FORWARD",
                    original
                )
            ).fields
        )

        assertTrue(result.hasAttachments)

        assertEquals(
            MessageLinkKind.Forward,
            result.link?.kind
        )

        val attachment =
            result.attachments.single()
                as ChatAttachment.File

        assertEquals(
            "test.xlsx",
            attachment.name
        )
    }

    @Test
    fun replyDoesNotCopyAttachments() {

        val original = obj(
            "id" to number(100),
            "text" to text("Original"),
            "attaches" to Value.Array(
                listOf(file())
            )
        )

        val result = MessageContentParser.parse(
            obj(
                "text" to text("Reply"),
                "link" to linked(
                    "REPLY",
                    original
                )
            ).fields
        )

        assertEquals("Reply", result.text)
        assertTrue(result.attachments.isEmpty())

        assertEquals(
            MessageLinkKind.Reply,
            result.link?.kind
        )
    }

    @Test
    fun forwardedText() {

        val result = MessageContentParser.parse(
            obj(
                "text" to text(""),
                "link" to linked(
                    "FORWARD",
                    obj(
                        "text" to text("Original")
                    )
                )
            ).fields
        )

        assertEquals(
            "Original",
            result.text
        )
    }

    @Test
    fun removedMessageHidesContent() {

        val result = MessageContentParser.parse(
            obj(
                "status" to text("REMOVED"),
                "text" to text("Hidden"),
                "attaches" to Value.Array(
                    listOf(file())
                )
            ).fields
        )

        assertNull(result.text)
        assertTrue(result.attachments.isEmpty())
        assertFalse(result.hasAttachments)
    }

    @Test
    fun unknownLinkDoesNotCopyOriginal() {

        val result = MessageContentParser.parse(
            obj(
                "text" to text("Own"),
                "link" to linked(
                    "UNKNOWN",
                    obj(
                        "attaches" to Value.Array(
                            listOf(file())
                        )
                    )
                )
            ).fields
        )

        assertEquals("Own", result.text)
        assertTrue(result.attachments.isEmpty())
        assertNull(result.link)
    }
}