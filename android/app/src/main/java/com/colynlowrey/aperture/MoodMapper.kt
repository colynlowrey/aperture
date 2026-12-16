package com.colynlowrey.aperture

// TEACHING NOTE -- slice 3: MOOD INPUT. This file is the agent's future
// home, so the boundary matters more than the implementation:
//
//   contract: free text in + current recipe  ->  new recipe out
//
// v1 of this contract was "text -> recipe from DEFAULT", and it failed
// in the user's hands: the mood box behaved like a preset search (typing
// "dusk" just loaded the dusk chip) and every input rebuilt from
// default instead of tuning what you were already looking at. The
// contract is now split the way photographers actually talk:
//
//   SCENE words ("golden hour", "moody", "winter") name a LOOK.
//     They build a fresh recipe from DEFAULT and bend it -- a scene is
//     a starting point, not a tweak.
//
//   CORRECTION words ("warmer", "less grain", "too dark") ADJUST the
//     recipe that's currently active. Half-strength deltas (see
//     feedback-handling.md): a correction is a nudge, not a rewrite.
//
//   Both can appear in one input: the scene sets the base, corrections
//     ride on top ("moody but too dark" = fresh moody + a nudge).
//
// Preset NAMES are deliberately NOT matched here -- presets live in the
// looks tray; the mood box is for words. The future on-device model
// implements this SAME contract with real language understanding;
// nothing else in the app changes when it lands.
//
// Design rules (mirrors the Look Lab's philosophy):
//   * scenes start from DEFAULT (honest rendering) and BEND it
//   * corrections start from the CURRENT recipe -- never reset what
//     the user is looking at because they typed a tweak
//   * every knob change is bounded (coerce) so no input can produce a
//     broken recipe
//   * matched cues are reported back in plain words, not hidden --
//     teaching mode and the future agent both want to SAY why these
//     settings were chosen

data class MoodResult(
    val recipe: LookRecipe,
    /** Which cues fired, in plain words -- surfaced to the user. */
    val matched: List<String>,
    /** True when scene words built a fresh look (vs. corrections only). */
    val fromScene: Boolean,
)

object MoodMapper {

    /**
     * @param text free-form mood words
     * @param current the recipe the viewfinder is showing right now;
     *   corrections nudge THIS, scenes replace it with a fresh bend of
     *   DEFAULT.
     */
    fun map(text: String, current: LookRecipe): MoodResult {
        val t = text.lowercase().trim()
        if (t.isEmpty()) return MoodResult(current, emptyList(), false)

        // Corrections are checked FIRST and their matched span is
        // blanked out of the working text, so "warmer" can't also trip
        // the "warm" scene and "too dark" can't trip "dark".
        var work = t
        val corrections = mutableListOf<Correction>()
        for (c in CORRECTIONS) {
            var hit = false
            for (key in c.keys) {
                if (work.contains(key)) {
                    work = work.replace(key, " ")
                    hit = true
                }
            }
            if (hit) corrections += c
        }

        // Scene cues run on whatever text is left.
        val scenes = SCENES.filter { s -> s.keys.any { work.contains(it) } }

        if (scenes.isEmpty() && corrections.isEmpty()) {
            // Nothing recognized: keep the current look. Never reset
            // the user's recipe because of a typo.
            return MoodResult(current, emptyList(), false)
        }

        // Scene words rebuild from the honest default; corrections ride
        // on top of that base -- or on the current look if no scene
        // fired. (Scene base first, then corrections: agreed contract.)
        var r = if (scenes.isNotEmpty()) LookRecipe.DEFAULT else current
        val matched = mutableListOf<String>()
        scenes.forEach { matched += it.cue; r = it.bend(r) }
        corrections.forEach { matched += it.cue; r = it.bend(r) }

        // Final safety net -- even after the bounded increments above,
        // clamp every knob to its legal range. No input, however
        // hostile, can produce a recipe outside what the Look Lab ever
        // approved.
        r = r.copy(
            name = label(text),
            blacks = r.blacks.coerceIn(0f, 0.15f),
            lift = r.lift.coerceIn(0f, 0.15f),
            contrast = r.contrast.coerceIn(0.85f, 1.35f),
            warmth = r.warmth.coerceIn(-0.15f, 0.25f),
            saturation = r.saturation.coerceIn(0f, 1.6f),
            grain = r.grain.coerceIn(0f, 1f),
            local = r.local.coerceIn(0f, 0.6f),
        )
        return MoodResult(r, matched, scenes.isNotEmpty())
    }

    // The user's own words become the recipe's name (and the chip label),
    // truncated so the chip row never overflows.
    private fun label(text: String): String {
        val trimmed = text.trim()
        return if (trimmed.length > 18) trimmed.take(17) + "\u2026" else trimmed
    }

    // ------------------------------------------------------------------
    // Vocabulary. Scene table mirrors references/mood-to-recipe.md;
    // correction deltas are HALF strength (feedback-handling.md) because
    // a correction nudges, it doesn't rewrite.

    private class Scene(
        val keys: List<String>,
        val cue: String,
        val bend: (LookRecipe) -> LookRecipe,
    )

    private class Correction(
        val keys: List<String>,
        val cue: String,
        val bend: (LookRecipe) -> LookRecipe,
    )

    private val SCENES = listOf(
        Scene(
            listOf("warm", "golden", "sunset", "sunlight", "honey", "amber", "cozy", "autumn"),
            "warmth",
        ) { r -> r.copy(warmth = (r.warmth + 0.06f).coerceAtMost(0.25f)) },
        Scene(
            listOf("cold", "cool", "blue", "winter", "icy", "moonlight", "steel", "clinical"),
            "cool tones",
        ) { r -> r.copy(warmth = (r.warmth - 0.10f).coerceAtLeast(-0.15f)) },
        Scene(
            listOf(
                "dusk", "evening", "night", "moody", "dramatic", "noir",
                "shadow", "gritty", "cinematic", "dark",
            ),
            "crushed shadows",
        ) { r ->
            r.copy(
                blacks = r.blacks + 0.012f,
                contrast = r.contrast + 0.03f,
                lift = (r.lift - 0.03f).coerceAtLeast(0f),
                local = r.local + 0.06f,
            )
        },
        Scene(
            listOf("soft", "gentle", "dreamy", "pastel", "airy", "mist", "fog", "hazy", "portrait"),
            "soft tone",
        ) { r ->
            r.copy(
                contrast = (r.contrast - 0.05f).coerceAtLeast(0.85f),
                lift = (r.lift + 0.03f).coerceAtMost(0.15f),
                saturation = (r.saturation - 0.10f).coerceAtLeast(0f),
            )
        },
        Scene(listOf("vivid", "punchy", "bold", "colorful", "pop", "vibrant"), "saturation") { r ->
            r.copy(
                saturation = (r.saturation + 0.15f).coerceAtMost(1.6f),
                contrast = (r.contrast + 0.03f).coerceAtMost(1.35f),
            )
        },
        Scene(
            listOf("film", "analog", "analogue", "vintage", "retro", "grainy", "35mm", "expired"),
            "film grain",
        ) { r ->
            r.copy(
                grain = (r.grain + 0.35f).coerceAtMost(1f),
                warmth = (r.warmth + 0.03f).coerceAtMost(0.25f),
            )
        },
        Scene(listOf("clean", "smooth", "digital", "pristine"), "no grain") { r ->
            r.copy(grain = 0f, local = (r.local - 0.10f).coerceAtLeast(0f))
        },
        Scene(listOf("black and white", "b&w", "monochrome", "desaturat"), "monochrome") { r ->
            r.copy(
                saturation = 0f,
                blacks = (r.blacks + 0.015f).coerceAtMost(0.15f),
                local = r.local + 0.08f,
            )
        },
    )

    // Corrections nudge the CURRENT recipe. Deltas come from the
    // feedback-handling table (half the scene's strength), keys are
    // ordered longest-first so specific phrases win their substring.
    private val CORRECTIONS = listOf(
        Correction(listOf("not warm enough", "warm it up", "more warmth", "warmer"), "warmth up") { r ->
            r.copy(warmth = (r.warmth + 0.04f).coerceAtMost(0.25f))
        },
        Correction(listOf("too warm", "less warm", "cool it down", "cooler"), "warmth down") { r ->
            r.copy(warmth = (r.warmth - 0.04f).coerceAtLeast(-0.15f))
        },
        Correction(listOf("no grain", "remove the grain", "less grain", "too grainy"), "grain down") { r ->
            r.copy(grain = (r.grain - 0.15f).coerceAtLeast(0f))
        },
        Correction(listOf("more grain", "needs texture", "grainier"), "grain up") { r ->
            r.copy(grain = (r.grain + 0.15f).coerceAtMost(1f))
        },
        Correction(listOf("too punchy", "too harsh", "less contrast", "harsh contrast"), "contrast down") { r ->
            r.copy(contrast = (r.contrast - 0.04f).coerceAtLeast(0.85f))
        },
        Correction(listOf("flat", "needs pop", "more contrast", "needs contrast"), "contrast up") { r ->
            r.copy(
                contrast = (r.contrast + 0.04f).coerceAtMost(1.35f),
                local = (r.local + 0.05f).coerceAtMost(0.6f),
            )
        },
        Correction(listOf("too saturated", "less color", "colors too loud", "mute the colors"), "color down") { r ->
            r.copy(saturation = (r.saturation - 0.10f).coerceAtLeast(0f))
        },
        Correction(listOf("needs color", "more color", "more saturated"), "color up") { r ->
            r.copy(saturation = (r.saturation + 0.10f).coerceAtMost(1.6f))
        },
        Correction(listOf("too soft", "needs clarity", "crisper"), "local contrast up") { r ->
            // Never reach for sharpening -- local contrast is the
            // honest way to make something read as crisp.
            r.copy(local = (r.local + 0.08f).coerceAtMost(0.6f))
        },
        Correction(listOf("blacks are muddy", "muddy blacks"), "deeper blacks") { r ->
            r.copy(
                blacks = (r.blacks - 0.008f).coerceAtLeast(0f),
                lift = (r.lift - 0.015f).coerceAtLeast(0f),
            )
        },
        Correction(listOf("shadows too dead", "lift the shadows"), "lifted shadows") { r ->
            r.copy(
                lift = (r.lift + 0.02f).coerceAtMost(0.15f),
                blacks = (r.blacks - 0.005f).coerceAtLeast(0f),
            )
        },
        Correction(listOf("too dark", "too dim", "underexposed"), "lifted shadows") { r ->
            // "Too dark" on the LOOK side: recover shadow detail. (The
            // exposure row is the sensor-side answer; both exist.)
            r.copy(
                lift = (r.lift + 0.02f).coerceAtMost(0.15f),
                blacks = (r.blacks - 0.005f).coerceAtLeast(0f),
            )
        },
        Correction(listOf("too bright", "overexposed", "blown out"), "deeper blacks") { r ->
            r.copy(
                blacks = (r.blacks + 0.008f).coerceAtMost(0.15f),
                lift = (r.lift - 0.015f).coerceAtLeast(0f),
            )
        },
    )
}
