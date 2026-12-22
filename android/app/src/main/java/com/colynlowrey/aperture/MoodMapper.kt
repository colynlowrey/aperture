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
        val t = normalize(text.lowercase().trim())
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
            tint = r.tint.coerceIn(-0.15f, 0.15f),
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
        // ---- Tint scenes (2026-12-21 tint knob): bare color words are
        // LOOKS, same contract as bare "blue" above (scene, fresh from
        // DEFAULT). Directional phrases ("more green") never reach
        // here -- corrections match first and blank their span. Purple
        // also eases warmth down so the magenta reads violet instead
        // of pink. ----
        Scene(
            listOf("green", "emerald", "foliage", "grass"),
            "green tint",
        ) { r -> r.copy(tint = (r.tint - 0.10f).coerceAtLeast(-0.15f)) },
        Scene(
            listOf("purple", "violet", "lavender", "plum"),
            "purple tint",
        ) { r ->
            r.copy(
                tint = (r.tint + 0.10f).coerceAtMost(0.15f),
                warmth = (r.warmth - 0.10f).coerceAtLeast(-0.15f),
            )
        },
        Scene(
            listOf("pink", "magenta", "rose", "blush"),
            "pink tint",
        ) { r -> r.copy(tint = (r.tint + 0.10f).coerceAtMost(0.15f)) },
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
        Scene(
            listOf(
                "black and white", "black & white", "b&w", "monochrome",
                "desaturat", "grayscale", "greyscale",
            ),
            "monochrome"
        ) { r ->
            r.copy(
                saturation = 0f,
                blacks = (r.blacks + 0.015f).coerceAtMost(0.15f),
                local = r.local + 0.08f,
            )
        },
    )

    // Spoken phrasing -> canonical direction words. Whole-word rewrites
    // only ("additional" never becomes "itional"), multi-word phrases
    // first so "get rid of" wins over any single word.
    private val REWRITES = listOf(
        "get rid of" to "less",
        "take out" to "less",
        "add" to "more",
        "put" to "more",
        "increase" to "more",
        "boost" to "more",
        "raise" to "more",
        "bump" to "more",
        "strengthen" to "more",
        "deepen" to "more",
        "extra" to "more",
        "remove" to "less",
        "reduce" to "less",
        "soften" to "less",
        "kill" to "less",
        "drop" to "less",
    )

    // Words people say that carry no matching meaning of their own.
    // Stripped AFTER the rewrites, so "add the grain" -> "more the
    // grain" -> "more grain". Kept off any word that appears inside a
    // scene or correction key ("and" would break "black and white").
    private val FILLERS = listOf(
        "a little bit of", "a bit of", "little bit", "bit of",
        "a little", "i'd like", "id like", "i want", "can you",
        "could you", "give me", "gimme", "please", "make it",
        "the", "a", "some",
    )

    // Topic stems: the words a sentence-level direction can attach to.
    // Only clauses containing one of these inherit the direction, which
    // is what keeps scene keys intact across a split -- "black and
    // white and less grain" survives because "white" isn't a topic.
    private val TOPICS = listOf(
        "black", "contrast", "grain", "warm", "color", "saturat",
        "clarity", "shadow", "texture", "pop",
    )

    /**
     * The keys below are canonical phrases; this rewrites how people
     * actually ask onto them: "add grain" -> "more grain", "remove the
     * grain" -> "less grain", "i want grain" -> "grain". Mechanical
     * and bounded on purpose -- the future on-device model replaces
     * THIS layer, not the contract it serves.
     */
    private fun normalize(text: String): String {
        var s = text
        for ((from, to) in REWRITES) {
            s = Regex("\\b$from\\b").replace(s, to)
        }
        // Singular "black" behaves like "blacks" -- "more black" is how
        // people actually say it (user report 2026-12-18: "more black"
        // -> no mood words recognized). The lookahead keeps the
        // monochrome scene key intact: corrections match BEFORE scenes,
        // so a blanket rewrite would silently kill "black and white".
        s = Regex("\\bblack\\b(?!\\s+(?:and|&)\\s+white)").replace(s, "blacks")
        for (f in FILLERS) {
            s = Regex("\\b$f\\b").replace(s, " ")
        }
        s = s.replace(Regex("\\s+"), " ").trim()
        return distributeDirection(s)
    }

    // One direction can carry a whole sentence: "boost blacks and
    // contrast" (already rewritten to "more blacks and contrast")
    // becomes "more blacks and more contrast", so contiguous phrase
    // keys still match. Clauses that already name a direction
    // (more/less/too) keep theirs; clauses without a known topic are
    // untouched, and separators are preserved verbatim so multi-word
    // scene keys ("black and white") survive the split.
    private fun distributeDirection(t: String): String {
        val dir = listOf("more", "less").firstOrNull {
            Regex("\\b$it\\b").containsMatchIn(t)
        } ?: return t
        val sep = Regex("\\s+(?:and|&)\\s+|\\s*[,;+]\\s*")
        val explicit = Regex("\\b(?:more|less|too)\\b")
        fun expand(clause: String): String {
            val c = clause.trim()
            if (c.isEmpty() || explicit.containsMatchIn(c)) return clause
            return if (TOPICS.any { c.contains(it) }) "$dir $clause" else clause
        }
        val out = StringBuilder()
        var last = 0
        for (m in sep.findAll(t)) {
            out.append(expand(t.substring(last, m.range.first)))
            out.append(m.value)
            last = m.range.last + 1
        }
        out.append(expand(t.substring(last)))
        return out.toString().replace(Regex("\\s+"), " ").trim()
    }

    // Corrections nudge the CURRENT recipe. Deltas come from the
    // feedback-handling table (half the scene's strength), keys are
    // ordered longest-first so specific phrases win their substring.
    // Bare topic words ("grain", "clarity") sit LAST in their list and
    // only where the opposite direction can't be confused: "less grain"
    // is caught by the earlier grain-down correction first, so the bare
    // key can't flip it.
    private val CORRECTIONS = listOf(
        Correction(
            listOf(
                "not warm enough", "more warmth", "warm it up", "more warm",
                "too cold", "warmer",
                // Hue words on the warm axis (color scan 2026-12-18):
                // red/orange/yellow/gold ride warmth up, "less blue" is
                // the same direction. Directional keys ONLY -- a bare
                // "yellow" would claim "less yellow" before the down
                // row runs (the bare-grain ordering trap).
                "more red", "redder", "more orange", "more yellow",
                "yellower", "more gold", "less blue", "too blue",
            ),
            "warmth up",
        ) { r -> r.copy(warmth = (r.warmth + 0.04f).coerceAtMost(0.25f)) },
        Correction(
            listOf(
                "cool it down", "less warm", "too warm", "too hot",
                "cooler", "colder",
                // Cool-axis hue words (mirror of the row above).
                "more blue", "bluer", "less red", "less orange",
                "less yellow", "too red", "too yellow",
            ),
            "warmth down",
        ) { r -> r.copy(warmth = (r.warmth - 0.04f).coerceAtLeast(-0.15f)) },
        // ---- Tint corrections (2026-12-21): the second color dial.
        // Directional keys ONLY, same rule as the warmth hues. The
        // substring trap: a bare "green" key here would match INSIDE
        // "less green" (wrong direction, claimed before the row below
        // runs) and would also swallow the bare-color scene intent —
        // corrections match first, so "green" as a scene needs no
        // correction key. Green direction = tint DOWN (negative rail
        // is green). ----
        Correction(
            listOf(
                "more green", "greener",
                // Removing magenta-side color = same direction as
                // adding green ("kill the pink" rewrites to "less
                // pink" through the normal rewrite/filler layer).
                "less magenta", "less purple", "less pink",
                "too purple", "too pink", "too magenta",
            ),
            "tint green",
        ) { r -> r.copy(tint = (r.tint - 0.04f).coerceAtLeast(-0.15f)) },
        Correction(
            listOf(
                "less green", "too green", "duller green",
                // Adding magenta-side color: purple, pink, magenta all
                // ride the same rail (magenta = R+B up, G down).
                "more purple", "more pink", "more magenta",
                "pinker", "purpler",
            ),
            "tint magenta",
        ) { r -> r.copy(tint = (r.tint + 0.04f).coerceAtMost(0.15f)) },
        Correction(
            listOf("remove the grain", "too much grain", "less grain", "too grainy", "no grain"),
            "grain down",
        ) { r -> r.copy(grain = (r.grain - 0.15f).coerceAtLeast(0f)) },
        Correction(
            listOf("needs texture", "more texture", "more grain", "grainier", "grain"),
            "grain up",
        ) { r -> r.copy(grain = (r.grain + 0.15f).coerceAtMost(1f)) },
        Correction(
            listOf(
                "too much contrast", "harsh contrast", "less contrast",
                "less clarity", "too punchy", "too harsh",
            ),
            "contrast down",
        ) { r -> r.copy(contrast = (r.contrast - 0.04f).coerceAtLeast(0.85f)) },
        Correction(
            listOf(
                "less white", "less whites", "duller whites", "whites down",
            ),
            "whites down",
        ) { r -> r.copy(contrast = (r.contrast - 0.04f).coerceAtLeast(0.85f)) },
        Correction(
            listOf("needs contrast", "more contrast", "needs pop", "more pop", "flat", "contrast"),
            "contrast up",
        ) { r ->
            r.copy(
                contrast = (r.contrast + 0.04f).coerceAtMost(1.35f),
                local = (r.local + 0.05f).coerceAtMost(0.6f),
            )
        },
        Correction(
            listOf(
                "more white", "more whites", "whiter",
                "whites up", "brighter whites",
            ),
            "whites up",
        ) { r ->
            // "More white" = the highlight end pops (user choice
            // 2026-12-18: brighter whites, NOT white balance). Same
            // bend as contrast up: contrast expands around mid gray,
            // so the bright end rises -- the symmetric opposite of
            // "more black" deepening shadows. Directional keys ONLY,
            // never a bare "white": corrections match before scenes,
            // so a bare key would swallow the first word of the
            // "black and white" monochrome scene.
            r.copy(
                contrast = (r.contrast + 0.04f).coerceAtMost(1.35f),
                local = (r.local + 0.05f).coerceAtMost(0.6f),
            )
        },
        Correction(
            listOf(
                "too much saturation", "colors too loud", "mute the colors",
                "too saturated", "mute colors", "less color",
            ),
            "color down",
        ) { r -> r.copy(saturation = (r.saturation - 0.10f).coerceAtLeast(0f)) },
        Correction(
            listOf("more saturation", "more saturated", "needs color", "more color"),
            "color up",
        ) { r -> r.copy(saturation = (r.saturation + 0.10f).coerceAtMost(1.6f)) },
        Correction(
            listOf("needs clarity", "more clarity", "too soft", "clarity", "crisp", "sharp"),
            "local contrast up",
        ) { r ->
            // Never reach for sharpening -- local contrast is the
            // honest way to make something read as crisp. ("sharp" is
            // read as this nudge, so "sharper"/"sharpen" land here too
            // -- the teaching point writes itself.)
            r.copy(local = (r.local + 0.08f).coerceAtMost(0.6f))
        },
        // Lifted shadows runs BEFORE the deeper-blacks correction so
        // its "less blacks" key claims the lift direction for the bare
        // "blacks" topic; the bare key below can't flip it.
        Correction(
            listOf(
                "shadows too dead", "lift the shadows", "lift shadows",
                "lift blacks", "less blacks", "too blacks",
            ),
            "lifted shadows",
        ) { r ->
            r.copy(
                lift = (r.lift + 0.02f).coerceAtMost(0.15f),
                blacks = (r.blacks - 0.005f).coerceAtLeast(0f),
            )
        },
        Correction(
            listOf(
                "blacks are muddy", "muddy shadows", "muddy blacks",
                "more blacks", "deeper blacks", "deeper shadows",
                "stronger blacks", "crush blacks", "blacks",
            ),
            "deeper blacks",
        ) { r ->
            // Sign flipped 2026-12-15: blacks is a floor CRUSH
            // (y = (x-b)/(1-b)), so deeper blacks means a HIGHER b --
            // the old -0.008 delivered the opposite of its own cue and
            // disagreed with the identical-intent "too bright" row.
            r.copy(
                blacks = (r.blacks + 0.008f).coerceAtMost(0.15f),
                lift = (r.lift - 0.015f).coerceAtLeast(0f),
            )
        },
        Correction(
            listOf("underexposed", "too dark", "too dim"),
            "lifted shadows",
        ) { r ->
            // "Too dark" on the LOOK side: recover shadow detail. (The
            // exposure row is the sensor-side answer; both exist.)
            r.copy(
                lift = (r.lift + 0.02f).coerceAtMost(0.15f),
                blacks = (r.blacks - 0.005f).coerceAtLeast(0f),
            )
        },
        Correction(
            listOf("blown out", "too bright", "overexposed"),
            "deeper blacks",
        ) { r ->
            r.copy(
                blacks = (r.blacks + 0.008f).coerceAtMost(0.15f),
                lift = (r.lift - 0.015f).coerceAtLeast(0f),
            )
        },
    )
}
