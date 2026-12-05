package dev.quire.compose.ui

/**
 * The ➤'s receipt, staged by the capture window and taken by the shell.
 *
 * **The order is the product's: the capture window closes first, the page says
 * what happened second.** A toast raised in the same breath as the close would
 * be drawn over the window that is still on its way out — and over the
 * keyboard that leaves with it — so the receipt would be read against a scrim
 * instead of against the list it wrote into. The desktop shell's own toast has
 * the same order for the same reason: it lands on the page, never on the popup
 * that is closing.
 *
 * One holder, so the two ends cannot disagree about whether a receipt is
 * waiting: the capture window stages it, the shell takes it, and a take empties
 * the holder even when it finds nothing.
 */
class StagedReceipt {

    private var message: String? = null

    /** The ➤ was pressed: the receipt waits for the capture window to go. */
    fun stage(message: String) {
        this.message = message
    }

    /**
     * The receipt may land now — which is only true once the capture window is
     * gone.
     *
     * [windowClosed] is the shell's own answer to "is the window still up", and
     * the gate lives here rather than at the call site so the rule is one rule
     * and not two that can drift apart. A take that is refused leaves the
     * receipt staged: it was not shown, so it must still be there when the
     * window is.
     */
    fun take(windowClosed: Boolean): String? {
        if (!windowClosed) return null
        val staged = message ?: return null
        message = null
        return staged
    }
}
