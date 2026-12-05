package dev.quire.compose.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The ➤'s receipt, in the order the product wants it: **the capture window
 * closes first, the page says what happened second.**
 *
 * The gate lives in the holder rather than at the call site, so this is where
 * the rule is proved: a receipt taken while the window is still up is nothing,
 * and the same receipt taken once the window is gone is the toast.
 */
class StagedReceiptTest {

    @Test
    fun a_receipt_waits_for_the_capture_window_to_be_gone() {
        val receipt = StagedReceipt()
        receipt.stage("已发送 · 笔记已保存到列表")

        assertNull(
            "the toast must not land while the capture window is still up",
            receipt.take(windowClosed = false),
        )
        assertEquals("已发送 · 笔记已保存到列表", receipt.take(windowClosed = true))
    }

    @Test
    fun a_receipt_that_was_refused_is_still_waiting() {
        val receipt = StagedReceipt()
        receipt.stage("已发送 · 任务已添加")

        assertNull(receipt.take(windowClosed = false))
        assertEquals(
            "a receipt that was not shown must still be there when the window is",
            "已发送 · 任务已添加",
            receipt.take(windowClosed = true),
        )
    }

    @Test
    fun a_receipt_lands_once_and_only_once() {
        val receipt = StagedReceipt()
        receipt.stage("已发送 · 评论已添加")

        assertEquals("已发送 · 评论已添加", receipt.take(windowClosed = true))
        assertNull("a toast that lowered itself must not raise itself again", receipt.take(windowClosed = true))
    }

    @Test
    fun a_second_send_replaces_the_first_receipt() {
        val receipt = StagedReceipt()
        receipt.stage("已发送 · 笔记已保存到列表")
        receipt.stage("已发送 · 评论已添加")

        assertEquals("已发送 · 评论已添加", receipt.take(windowClosed = true))
    }

    @Test
    fun a_receipt_that_was_never_staged_is_nothing() {
        assertNull(StagedReceipt().take(windowClosed = true))
    }
}
