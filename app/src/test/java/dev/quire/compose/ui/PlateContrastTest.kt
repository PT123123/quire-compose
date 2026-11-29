package dev.quire.compose.ui

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The plate's edge, measured rather than eyeballed.
 *
 * The note page's body used to sit straight on the page in the page's own ink,
 * ringed by `cardBorder` — a line that measures 1.35:1 over the plate on 明亮 and
 * 1.72–1.84:1 on the dark themes. Nobody could say where the note ended and the
 * chrome began, and no amount of looking at one theme would have found it: the
 * flat dark themes draw that line acceptably and the light and gradient ones
 * draw nothing. So the gate runs over [ThemeCatalog] end to end, with the old
 * token as its own control.
 *
 * The numbers are the ones the desktop shell's own contrast rule uses: a
 * structural line clears 2.2:1 against what is behind it, a surface clears
 * 1.12:1, and ink a reader must actually read clears 4.5:1.
 */
class PlateContrastTest {

    /** A hairline that separates: 2.2:1 against the page, both stops of a ramp. */
    private val edgeAgainstPage = 2.2

    /** The same line where it crosses the plate's own fill. */
    private val edgeAgainstPlate = 1.5

    /** A plate is a different surface from the page, not just a different shape. */
    private val plateAgainstPage = 1.12

    /** Body ink on the plate. */
    private val inkOnPlate = 4.5

    /** The meta line's ink on the page. */
    private val secondaryInkOnPage = 3.0

    /** The helper ink — a placeholder, a toolbar key — a reader must actually read. */
    private val mutedInkOnPage = 4.5

    private fun fail(theme: String, fact: String, ratio: Double, floor: Double): String =
        "$theme — $fact = ${"%.2f".format(ratio)}:1, needs $floor:1"

    @Test
    fun plate_border_is_an_edge_on_every_theme() {
        for (p in ThemeCatalog) {
            val c = colorsFor(p)
            val againstPage = contrastRatio(c.plateBorder, c.background)
            assertTrue(fail(p.id, "plateBorder vs page", againstPage, edgeAgainstPage), againstPage >= edgeAgainstPage)
            // 渐变主题的第二个停靠点: the ramp's bottom is a different page.
            val againstRamp = contrastRatio(c.plateBorder, p.grad2)
            assertTrue(fail(p.id, "plateBorder vs ramp bottom", againstRamp, edgeAgainstPage), againstRamp >= edgeAgainstPage)
            val againstPlate = contrastRatio(c.plateBorder, c.card.over(c.background))
            assertTrue(fail(p.id, "plateBorder vs plate", againstPlate, edgeAgainstPlate), againstPlate >= edgeAgainstPlate)
        }
    }

    @Test
    fun the_plate_itself_is_a_surface() {
        for (p in ThemeCatalog) {
            val c = colorsFor(p)
            val plate = c.card.over(c.background)
            val ratio = contrastRatio(plate, c.background)
            assertTrue(fail(p.id, "card vs page", ratio, plateAgainstPage), ratio >= plateAgainstPage)
            val ink = contrastRatio(c.textPrimary, plate)
            assertTrue(fail(p.id, "textPrimary vs plate", ink, inkOnPlate), ink >= inkOnPlate)
            val muted = contrastRatio(c.textSecondary, c.background)
            assertTrue(fail(p.id, "textSecondary vs page", muted, secondaryInkOnPage), muted >= secondaryInkOnPage)
        }
    }

    /**
     * The control: this is what the page looked like before, and the gate is the
     * difference. If [cardBorder] ever clears the edge floor on its own, the
     * derivation above is solving a problem that no longer exists and this test
     * should be deleted rather than kept green.
     */
    @Test
    fun the_old_hairline_is_not_an_edge() {
        for (p in ThemeCatalog) {
            val c = colorsFor(p)
            val ratio = contrastRatio(c.cardBorder.over(c.card.over(c.background)), c.background)
            assertTrue(
                "${p.id} — cardBorder vs page = ${"%.2f".format(ratio)}:1; it now clears the edge floor, " +
                    "so plateBorder is redundant",
                ratio < edgeAgainstPage,
            )
        }
    }

    /**
     * The helper ink clears the reading floor on every theme, both stops of the
     * ramp — the composer's placeholder and the capture toolbar's keys are
     * muted ink a reader must actually read, and on 翡翠绿's own green the raw
     * catalog row sat at 4.1:1, under the floor.
     */
    @Test
    fun muted_ink_clears_the_reading_floor_on_every_theme() {
        for (p in ThemeCatalog) {
            val c = colorsFor(p)
            val againstPage = contrastRatio(c.textMuted, c.background)
            assertTrue(
                fail(p.id, "textMuted vs page", againstPage, mutedInkOnPage),
                againstPage >= mutedInkOnPage,
            )
            val againstRamp = contrastRatio(c.textMuted, p.grad2)
            assertTrue(
                fail(p.id, "textMuted vs ramp bottom", againstRamp, mutedInkOnPage),
                againstRamp >= mutedInkOnPage,
            )
        }
    }

    /**
     * The lift is earned only where the raw row fails: the ten themes whose
     * `fg-muted` already clears the floor keep their catalog ink untouched, and
     * the solver's step stays a step — muted never crosses [textSecondary]'s
     * weight, or the hierarchy it carries inverts.
     */
    @Test
    fun the_muted_lift_leaves_passing_themes_untouched() {
        for (p in ThemeCatalog) {
            val c = colorsFor(p)
            val raw = contrastRatio(p.fgMuted, p.bg)
            if (raw >= mutedInkOnPage && contrastRatio(p.fgMuted, p.grad2) >= mutedInkOnPage) {
                assertTrue(
                    "${p.id} — muted was solved although the raw row clears the floor",
                    c.textMuted == p.fgMuted,
                )
            }
            val muted = contrastRatio(c.textMuted, c.background)
            val secondary = contrastRatio(c.textSecondary, c.background)
            assertTrue(
                "${p.id} — muted ${"%.2f".format(muted)}:1 reads heavier than secondary " +
                    "${"%.2f".format(secondary)}:1; the hierarchy inverted",
                muted <= secondary,
            )
        }
    }

    /**
     * The derivation is per-theme, not one constant: 明亮's dark ink needs a
     * heavier hand than the dark themes' near-white. If the two ever converge,
     * the solver has stopped reading the theme.
     */
    @Test
    fun the_edge_is_solved_from_each_theme_not_one_constant() {
        val dark = colorsFor(themeById("midnight")).plateBorder
        val light = colorsFor(themeById("light")).plateBorder
        assertTrue("明亮 and 暗夜蓝 draw the same line — the solver stopped bisecting", dark != light)
        // Each theme's own ink, so a violet page never gets a blue-grey rule.
        val violet = colorsFor(themeById("violet")).plateBorder
        assertTrue("violet and midnight share a hue", violet != dark)
    }
}
