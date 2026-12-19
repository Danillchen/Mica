package mica.android

import kotlinx.coroutines.runBlocking
import mica.network.LocalContract
import mica.network.MessageFeatures
import mica.protocol.Value
import org.junit.Assert.*
import org.junit.Test

class StickerCatalogPresentationTest {
    @Test fun fixtureReadsCursorAndPreservesOrderedAddressedAssetsAcrossShortBoundary() = runBlocking {
        val requested = mutableListOf<List<Long>>()
        val cursors = mutableListOf<Long>()
        val catalog = MessageCatalog { opcode, body ->
            when (opcode) {
                MessageFeatures.SYNC -> if (body.fields["type"] == Value.Text("FAVORITE_STICKER")) {
                    LocalContract.fields()
                } else indexPage(1L..45L, 77L)
                MessageFeatures.SECTION -> {
                    cursors += (body.fields["from"] as Value.Integer).value.toLong()
                    indexPage(46L..145L, null)
                }
                MessageFeatures.ASSETS -> {
                    val ids = ((body.fields["ids"] as Value.Array).values)
                        .map { (it as Value.Integer).value.toLong() }
                    requested += ids
                    LocalContract.fields("stickerSets" to Value.Array(ids.asReversed().map { id ->
                        LocalContract.fields("id" to number(id), "name" to Value.Text("Набор $id"))
                    }))
                }
                else -> error("Unexpected catalog request $opcode")
            }
        }

        val initial = catalog.index()
        assertEquals(77L, initial.marker)
        val pager = StickerPageCursor(pageSize = 40)
        suspend fun loadSlice(ids: List<Long>) = requireNotNull(pager.begin(ids)).let { request ->
            catalog.packs(request.ids).also { assertTrue(pager.complete(request)) }
        }

        val first = loadSlice(initial.sets)
        val boundary = loadSlice(initial.sets)
        assertFalse(pager.hasMore(initial.sets))
        val next = catalog.page(requireNotNull(initial.marker))
        val afterBoundary = loadSlice(initial.sets + next.sets)
        assertEquals((1L..85L).toList(), (first + boundary + afterBoundary).map { it.id })
        assertEquals(listOf((1L..40L).toList(), (41L..45L).toList(), (46L..85L).toList()), requested)
        assertEquals(listOf(77L), cursors)
        assertNull(next.marker)
    }

    @Test fun failedAssetBatchRetriesSameIdsAndSubsetIsNotCountedAsAnExtraPage() = runBlocking {
        val requests = mutableListOf<List<Long>>()
        val catalog = MessageCatalog { opcode, body ->
            assertEquals(MessageFeatures.ASSETS, opcode)
            val ids = (body.fields["ids"] as Value.Array).values.map { (it as Value.Integer).value.toLong() }
            requests += ids
            if (requests.size == 2) throw IllegalStateException("synthetic catalog failure")
            val resolved = if (requests.size == 3) listOf(4L) else ids
            LocalContract.fields("stickers" to Value.Array(resolved.map { id ->
                LocalContract.fields("id" to number(id))
            }))
        }
        val pager = StickerPageCursor(pageSize = 2)
        val ids = (1L..6L).toList()

        val first = requireNotNull(pager.begin(ids))
        assertEquals(listOf(1L, 2L), catalog.stickers(first.ids).map { it.id })
        assertTrue(pager.complete(first))
        val failed = requireNotNull(pager.begin(ids))
        try {
            catalog.stickers(failed.ids)
            fail("Expected the synthetic catalog failure")
        } catch (_: IllegalStateException) {
            assertTrue(pager.fail(failed))
        }
        val retry = requireNotNull(pager.begin(ids))
        assertEquals(listOf(4L), catalog.stickers(retry.ids).map { it.id })
        assertTrue(pager.complete(retry))
        assertEquals(4, pager.acceptedCount)
        val last = requireNotNull(pager.begin(ids))
        assertEquals(listOf(5L, 6L), catalog.stickers(last.ids).map { it.id })
        assertTrue(pager.complete(last))
        assertFalse(pager.hasMore(ids))
        assertEquals(listOf(listOf(1L, 2L), listOf(3L, 4L), listOf(3L, 4L), listOf(5L, 6L)), requests)
    }

    private fun indexPage(ids: LongRange, marker: Long?) = Value.Object(buildMap {
        put("stickerSets", Value.Array(ids.map(::number)))
        marker?.let { put("marker", number(it)) }
    })

    private fun number(value: Long) = Value.Integer(value.toBigInteger())
}
