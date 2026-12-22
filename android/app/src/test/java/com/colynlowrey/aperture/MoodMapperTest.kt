package com.colynlowrey.aperture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

// The mood-mapper phrase battery. Every phrase here was previously
// verified by hand on the Pixel 8a via logcat/toast (the A-D smoke
// tests, the 9-phrase and 11-phrase batteries of 2026-12-15, the
// blacks/whites/hue fixes of 2026-12-18) -- now they run on the JVM
// in milliseconds. If a new key ever steals an old phrase, this fails
// before the device ever sees it.
class MoodMapperTest {

    private fun map(text: String, current: LookRecipe = LookRecipe.DEFAULT) =
        MoodMapper.map(text, current)

    // ------------------------------------------------------------------
    // Scenes (build a fresh look from DEFAULT).

    @Test
    fun `golden hour builds the warmth scene`() {
        val r = map("golden hour")
        assertTrue(r.fromScene)
        assertTrue(r.matched.contains("warmth"))
        assertEquals(0.14f, r.recipe.warmth, 0.001f)
    }

    @Test
    fun `golden hour and less grain is scene plus correction`() {
        val r = map("golden hour and less grain")
        assertTrue(r.fromScene)
        assertTrue(r.matched.contains("warmth"))
        assertTrue(r.matched.contains("grain down"))
        assertEquals(0.10f, r.recipe.grain, 0.001f)
    }

    @Test
    fun `black and white is monochrome`() {
        val r = map("black and white")
        assertTrue(r.fromScene)
        assertTrue(r.matched.contains("monochrome"))
        assertEquals(0f, r.recipe.saturation, 0.001f)
    }

    @Test
    fun `black and white survives the singular black rewrite`() {
        // The normalize() rewrite turns "black" into "blacks" EXCEPT
        // inside this phrase -- an unguarded rewrite would leave the
        // scene with nothing to match.
        val r = map("black and white")
        assertTrue(r.matched.contains("monochrome"))
    }

    @Test
    fun `black and white and less grain keeps monochrome`() {
        // Regression from 2026-12-15: corrections blank their span
        // first, then the scene runs on what is left.
        val r = map("black and white and less grain")
        assertTrue(r.fromScene)
        assertTrue(r.matched.contains("monochrome"))
        assertTrue(r.matched.contains("grain down"))
        assertEquals(0f, r.recipe.saturation, 0.001f)
        assertEquals(0.10f, r.recipe.grain, 0.001f)
    }

    @Test
    fun `ampersand monochrome variants work`() {
        assertTrue(map("black & white").matched.contains("monochrome"))
        assertTrue(map("grayscale").matched.contains("monochrome"))
        assertTrue(map("greyscale").matched.contains("monochrome"))
    }

    @Test
    fun `bare blue stays the cool scene`() {
        // "bluer"/"more blue" are correction keys now -- the bare scene
        // word must not be stolen by them (corrections match first).
        val r = map("blue")
        assertTrue(r.fromScene)
        assertTrue(r.matched.contains("cool tones"))
        assertEquals(-0.02f, r.recipe.warmth, 0.001f)
    }

    @Test
    fun `golden stays the warmth scene`() {
        // "more gold" is a correction key -- it must not claim "golden".
        val r = map("golden")
        assertTrue(r.fromScene)
        assertTrue(r.matched.contains("warmth"))
    }

    // ------------------------------------------------------------------
    // Corrections (nudge the CURRENT recipe; fromScene stays false).

    @Test
    fun `less grain nudges grain down`() {
        val r = map("less grain")
        assertTrue(!r.fromScene)
        assertEquals(listOf("grain down"), r.matched)
        assertEquals(0.10f, r.recipe.grain, 0.001f)
    }

    @Test
    fun `add grain and I want grain nudge up`() {
        assertEquals(0.40f, map("add grain").recipe.grain, 0.001f)
        assertEquals(0.40f, map("I want grain").recipe.grain, 0.001f)
        assertEquals(0.10f, map("remove the grain").recipe.grain, 0.001f)
    }

    @Test
    fun `less grain and too grainy fires once and kills the film scene`() {
        val r = map("less grain and too grainy")
        assertEquals(listOf("grain down"), r.matched)
        assertTrue(!r.fromScene)
        assertEquals(0.10f, r.recipe.grain, 0.001f)
    }

    @Test
    fun `too much contrast nudges contrast down`() {
        val r = map("too much contrast")
        assertEquals(listOf("contrast down"), r.matched)
        assertEquals(1.02f, r.recipe.contrast, 0.001f)
    }

    @Test
    fun `make it warmer nudges warmth up`() {
        val r = map("make it warmer")
        assertEquals(listOf("warmth up"), r.matched)
        assertEquals(0.12f, r.recipe.warmth, 0.001f)
    }

    @Test
    fun `sharper teaches local contrast not sharpening`() {
        val r = map("sharper")
        assertEquals(listOf("local contrast up"), r.matched)
        assertEquals(0.33f, r.recipe.local, 0.001f)
    }

    @Test
    fun `boost blacks and contrast distributes the direction`() {
        val r = map("boost blacks and contrast")
        assertTrue(r.matched.contains("deeper blacks"))
        assertTrue(r.matched.contains("contrast up"))
        assertEquals(0.018f, r.recipe.blacks, 0.001f)
        assertEquals(1.10f, r.recipe.contrast, 0.001f)
    }

    @Test
    fun `less blacks lifts shadows`() {
        val r = map("less blacks")
        assertEquals(listOf("lifted shadows"), r.matched)
        assertEquals(0.005f, r.recipe.blacks, 0.001f)
        assertEquals(0.08f, r.recipe.lift, 0.001f)
    }

    @Test
    fun `less grain and contrast goes both ways down`() {
        val r = map("less grain and contrast")
        assertTrue(r.matched.contains("grain down"))
        assertTrue(r.matched.contains("contrast down"))
    }

    @Test
    fun `too dark lifts shadows`() {
        val r = map("too dark")
        assertEquals(listOf("lifted shadows"), r.matched)
        assertEquals(0.08f, r.recipe.lift, 0.001f)
    }

    @Test
    fun `zebra monkey keeps the current look`() {
        // Was "purple monkey" until the tint knob (2026-12-21) made
        // bare "purple" a recognized scene -- an unknown INPUT still
        // must not touch the look, so the phrase moved to genuinely
        // unknown words. ("purple monkey" now applies the purple
        // scene; see the tint block below.)
        val current = LookRecipe.DUSK
        val r = map("zebra monkey", current)
        assertTrue(r.matched.isEmpty())
        assertSame(current, r.recipe)
    }

    // ------------------------------------------------------------------
    // Singular black (2026-12-18): "more black" reported as no-match.

    @Test
    fun `more black deepens blacks`() {
        val r = map("more black")
        assertEquals(listOf("deeper blacks"), r.matched)
        assertEquals(0.018f, r.recipe.blacks, 0.001f)
    }

    @Test
    fun `bare black deepens blacks`() {
        assertEquals(listOf("deeper blacks"), map("black").matched)
    }

    @Test
    fun `less black lifts shadows`() {
        assertEquals(listOf("lifted shadows"), map("less black").matched)
    }

    @Test
    fun `too black lifts shadows not deeper`() {
        // "too blacks" must be claimed by the lift row, which runs
        // BEFORE the deeper-blacks row's bare "blacks" key.
        val r = map("too black")
        assertEquals(listOf("lifted shadows"), r.matched)
    }

    // ------------------------------------------------------------------
    // Whites (2026-12-18): user choice -- brighter highlights, the
    // symmetric opposite of deeper blacks. Never a bare "white" key:
    // it would swallow the first word of "black and white".

    @Test
    fun `more white brightens the highlight end`() {
        val r = map("more white")
        assertEquals(listOf("whites up"), r.matched)
        assertEquals(1.10f, r.recipe.contrast, 0.001f)
        assertEquals(0.30f, r.recipe.local, 0.001f)
    }

    @Test
    fun `whiter and brighter whites also brighten`() {
        assertEquals(listOf("whites up"), map("whiter").matched)
        assertEquals(listOf("whites up"), map("brighter whites").matched)
    }

    @Test
    fun `less white dulls the highlight end`() {
        val r = map("less white")
        assertEquals(listOf("whites down"), r.matched)
        assertEquals(1.02f, r.recipe.contrast, 0.001f)
    }

    // ------------------------------------------------------------------
    // Hue words (2026-12-18 color scan): red/orange/yellow/gold ride
    // warmth up, blue rides warmth down. Directional keys only.

    @Test
    fun `warm axis hues nudge warmth up`() {
        for (phrase in listOf(
            "more red", "redder", "more orange", "more yellow",
            "yellower", "more gold", "less blue", "too blue",
        )) {
            val r = map(phrase)
            assertEquals("$phrase -> cues", listOf("warmth up"), r.matched)
            assertEquals("$phrase -> warmth", 0.12f, r.recipe.warmth, 0.001f)
        }
    }

    @Test
    fun `cool axis hues nudge warmth down`() {
        for (phrase in listOf(
            "more blue", "bluer", "less red", "less orange",
            "less yellow", "too red", "too yellow",
        )) {
            val r = map(phrase)
            assertEquals("$phrase -> cues", listOf("warmth down"), r.matched)
            assertEquals("$phrase -> warmth", 0.04f, r.recipe.warmth, 0.001f)
        }
    }

    @Test
    fun `direction rewrites reach the hue keys`() {
        assertEquals(listOf("warmth up"), map("boost red").matched)
        assertEquals(listOf("warmth up"), map("kill the blue").matched)
        assertEquals(listOf("warmth down"), map("remove the red").matched)
    }

    @Test
    fun `directionless hue words still claim the right row first`() {
        // Ordering: "less blue" lives in the UP row and "less red" in
        // the DOWN row -- neither may be stolen by the opposite row's
        // keys, and no bare color key exists to claim them early.
        assertEquals(listOf("warmth up"), map("less blue").matched)
        assertEquals(listOf("warmth down"), map("less red").matched)
        assertEquals(listOf("warmth down"), map("less yellow").matched)
    }

    // ------------------------------------------------------------------
    // Tint knob (2026-12-21): the second color dial, green <-> magenta
    // (negative rail = green, positive = magenta -- Lightroom's tint
    // convention). The old honest-gap test lived here and asserted the
    // OPPOSITE; the knob exists now, so green/purple/pink must route
    // through it instead of staying unrecognized.

    @Test
    fun `more green nudges tint toward green`() {
        val r = map("more green")
        assertEquals(listOf("tint green"), r.matched)
        assertTrue(!r.fromScene)
        assertEquals(-0.04f, r.recipe.tint, 0.001f)
    }

    @Test
    fun `less green pushes tint to the magenta side`() {
        val r = map("less green")
        assertEquals(listOf("tint magenta"), r.matched)
        assertEquals(0.04f, r.recipe.tint, 0.001f)
    }

    @Test
    fun `magenta-side phrases ride the same rail`() {
        for (phrase in listOf(
            "more purple", "more pink", "more magenta", "pinker", "purpler",
        )) {
            val r = map(phrase)
            assertEquals("$phrase -> cues", listOf("tint magenta"), r.matched)
            assertEquals("$phrase -> tint", 0.04f, r.recipe.tint, 0.001f)
        }
        for (phrase in listOf(
            "less pink", "less purple", "too purple", "too pink",
            "greener", "less magenta",
        )) {
            val r = map(phrase)
            assertEquals("$phrase -> cues", listOf("tint green"), r.matched)
            assertEquals("$phrase -> tint", -0.04f, r.recipe.tint, 0.001f)
        }
    }

    @Test
    fun `bare green is a scene like bare blue`() {
        val r = map("green")
        assertTrue(r.fromScene)
        assertEquals(listOf("green tint"), r.matched)
        assertEquals(-0.10f, r.recipe.tint, 0.001f)
    }

    @Test
    fun `purple scene reads violet not pink`() {
        // The purple scene eases warmth down along with tint up, so
        // magenta + a cooler cast = violet instead of bubblegum.
        val r = map("purple")
        assertTrue(r.fromScene)
        assertEquals(listOf("purple tint"), r.matched)
        assertEquals(0.10f, r.recipe.tint, 0.001f)
        assertEquals(-0.02f, r.recipe.warmth, 0.001f)
    }

    @Test
    fun `pink scene tints magenta without touching warmth`() {
        val r = map("pink")
        assertTrue(r.fromScene)
        assertEquals(listOf("pink tint"), r.matched)
        assertEquals(0.10f, r.recipe.tint, 0.001f)
        assertEquals(0.08f, r.recipe.warmth, 0.001f)
    }

    @Test
    fun `green scene survives a correction in the same sentence`() {
        // The distribution layer must NOT treat "green" as a topic --
        // "green and less grain" would otherwise become "less green
        // and less grain" and flip the scene into a correction.
        val r = map("green and less grain")
        assertTrue(r.fromScene)
        assertTrue(r.matched.contains("green tint"))
        assertTrue(r.matched.contains("grain down"))
        assertEquals(-0.10f, r.recipe.tint, 0.001f)
        assertEquals(0.10f, r.recipe.grain, 0.001f)
    }

    @Test
    fun `tint clamps at both rails`() {
        var r = map("more green")
        repeat(6) { r = map("more green", r.recipe) }
        assertEquals(-0.15f, r.recipe.tint, 0.001f)
        var m = map("more pink")
        repeat(6) { m = map("more pink", m.recipe) }
        assertEquals(0.15f, m.recipe.tint, 0.001f)
    }

    @Test
    fun `purple monkey now applies the purple scene`() {
        // Documented behavior change: "purple" became a recognized
        // scene word, so this phrase is no longer unknown input.
        val r = map("purple monkey")
        assertTrue(r.fromScene)
        assertTrue(r.matched.contains("purple tint"))
    }
}
