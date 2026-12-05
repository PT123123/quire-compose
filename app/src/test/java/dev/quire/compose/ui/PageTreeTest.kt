package dev.quire.compose.ui

import dev.quire.compose.bridge.PageRow
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The page tree, as the drawer draws it.
 *
 * A page is a tree, not a row: deleting one takes its whole subtree with it,
 * so the rows that are on their way out have to leave the tree together —
 * otherwise the drawer keeps drawing a child whose parent is already gone.
 */
class PageTreeTest {

    private fun page(id: Long, parent: Long? = null, depth: Int = 0) = PageRow(
        id = id,
        title = "p$id",
        depth = depth,
        parent = parent,
        favorite = false,
        expanded = true,
        hasChildren = false,
        icon = "",
        locked = false,
    )

    private val tree = listOf(
        page(1),
        page(2, parent = 1, depth = 1),
        page(3, parent = 2, depth = 2),
        page(4, parent = 1, depth = 1),
    )

    @Test
    fun a_page_takes_its_children_with_it() {
        assertEquals(setOf(1L, 2L, 3L, 4L), PageTree.subtreeIds(tree, 1))
    }

    @Test
    fun a_child_takes_only_its_own_branch() {
        assertEquals(setOf(2L, 3L), PageTree.subtreeIds(tree, 2))
    }

    @Test
    fun a_leaf_is_just_itself() {
        assertEquals(setOf(3L), PageTree.subtreeIds(tree, 3))
        assertEquals(setOf(4L), PageTree.subtreeIds(tree, 4))
    }

    @Test
    fun a_page_that_is_not_in_the_tree_is_nothing() {
        assertEquals(emptySet<Long>(), PageTree.subtreeIds(tree, 99))
    }

    @Test
    fun a_broken_tree_does_not_take_the_whole_library_with_it() {
        // The parent is missing from the list: the walk ends there, so the row
        // stays visible rather than vanishing with a subtree nobody named.
        val broken = listOf(page(1), page(2, parent = 99, depth = 1))

        assertEquals(setOf(2L), PageTree.subtreeIds(broken, 99))
        assertEquals(setOf(1L), PageTree.subtreeIds(broken, 1))
    }
}
