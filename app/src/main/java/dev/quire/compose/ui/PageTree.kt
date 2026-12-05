package dev.quire.compose.ui

import dev.quire.compose.bridge.PageRow

/**
 * The page tree, as the drawer draws it.
 *
 * **A page is a tree, not a row.** Deleting one page takes its whole subtree
 * with it, so a row that is on its way out has to take its children out of the
 * tree as well — otherwise the drawer keeps drawing a child whose parent is
 * gone, and the tree says a shape the library no longer has.
 */
object PageTree {

    /**
     * The ids of [root]'s subtree: the page itself and every page under it.
     *
     * The tree arrives as a flat list in tree order, and every row knows its
     * parent, so a row belongs to the subtree exactly when walking up its
     * parents reaches [root]. A row whose parent is missing from the list ends
     * that walk — a broken tree must not make the whole subtree disappear.
     */
    fun subtreeIds(pages: List<PageRow>, root: Long): Set<Long> {
        val parents = pages.associate { it.id to it.parent }
        val hidden = HashSet<Long>()
        for (page in pages) {
            var id: Long? = page.id
            while (id != null) {
                if (id == root) {
                    hidden += page.id
                    break
                }
                id = parents[id]
            }
        }
        return hidden
    }
}
