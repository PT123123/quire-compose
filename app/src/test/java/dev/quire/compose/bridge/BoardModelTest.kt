package dev.quire.compose.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject

/** The board projection on the wire: strings and UUIDs, never node dimensions. */
class BoardModelTest {
    private val body = """
        {
          "ok": true,
          "view": {
            "pages": [], "blocks": [], "recents": [], "favorites": [],
            "org": { "notes": [], "tasks": [], "lists": [] },
            "activePage": 7,
            "title": "画板",
            "locked": false,
            "board": {
              "uuid": "board-uuid",
              "page": 7,
              "nodes": [
                { "id": "n1", "page": 2, "title": "需求", "shape": "diamond", "col": 1, "row": 0 },
                { "id": "n2", "page": 99, "title": null, "shape": "circle", "col": 0, "row": 1 }
              ],
              "edges": [
                { "id": "e1", "from": "n1", "to": "n2", "dashed": true, "arrow": true }
              ]
            }
          }
        }
    """.trimIndent()

    @Test
    fun the_board_carries_page_links_shapes_and_edge_tokens() {
        val view = (parseReply(body) as Reply.Updated).view
        val board = view.board!!
        assertEquals("board-uuid", board.uuid)
        assertEquals(2, board.nodes.size)
        assertEquals("需求", board.nodes[0].title)
        assertEquals("diamond", board.nodes[0].shape)
        assertNull("a deleted target is an explicit absence, not an empty title", board.nodes[1].title)
        assertTrue(board.edges.single().dashed)
        assertTrue(board.edges.single().arrow)
        assertEquals("n1", board.edges.single().from)
    }

    @Test
    fun a_document_page_has_no_board() {
        val json = JSONObject(body)
        json.getJSONObject("view").remove("board")
        val view = (parseReply(json.toString()) as Reply.Updated).view
        assertNull(view.board)
    }
}
