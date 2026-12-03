# Aperture

> **Logline:** Aperture is an Android camera app where an on-device AI agent helps you get the shot *before* you take it: describe the mood or features you want to highlight, and the agent tunes the camera for that image — with defaults that favor true blacks, warm hues, and natural texture instead of artificial sharpening. After capture, an agentic editor with deeper options (like film grain) refines the result, and a toggleable teaching mode explains the craft as you shoot.

*Working name — "Aperture" is a placeholder, not final.*

## The Four Pillars

1. **Intent before the shot** — you describe the mood or features to highlight; the agent tunes the camera for that image.
2. **Honest rendering by default** — true blacks, warm hues, natural texture; never artificially sharpened.
3. **Teach, don't just do** — a toggleable mode that explains the craft as you shoot, so you grow as a photographer.
4. **Deep, on-device editing** — an agentic editor with richer options (film grain and beyond), fully offline and private.

## Scope

### Frontend
- [ ] Camera viewfinder — full-screen, minimal chrome, RAW-capable capture — [in progress]
- [ ] Walking skeleton — Compose app: CameraX preview → shutter → save JPEG to Pictures/Aperture via MediaStore — [done]
- [ ] Live look preview — preset chips (off/default/dusk/noir) filter the viewfinder in real time via GPU RenderEffect; capture runs the full recipe so the saved photo matches — [done]
- [ ] Mood/intent input — text field above the chips: free text → recipe via `MoodMapper` (keyword scorer; the contract the on-device agent will implement later) — [done]
- [ ] Capture UX (phone readiness) — tap-to-focus with focus ring; shutter busy-state (dims + "processing…") prevents duplicate captures — [done]
- [ ] Capture controls — exposure compensation stepper (EV, first agent-facing capture knob), front/back camera flip, debug-only diagnostics overlay (capture dims · look/total time · peak native heap) — [done]
- [ ] Live capture suggestions — agent's guidance surfaced in the viewfinder (exposure, WB, framing hints) — [planned]
- [ ] Teaching mode toggle — on/off switch; when on, brief "why" cards appear as you shoot — [planned]
- [ ] Gallery / filmstrip — recent shots, tap into editor — [planned]
- [ ] Editor — deeper controls: tone curve, black point, hue warmth, film grain, sharpening amount — [planned]
- [ ] Before/after compare — split or hold-to-compare view — [planned]
- [ ] Onboarding — first-run explainer of the agent + defaults — [planned]

### Backend (on-device)
- [ ] Look Lab prototype — laptop-side pipeline defining the default recipe (true blacks, warm hues, grain); informs default profile + editing engine — [done]
- [ ] Recipe v1 → Kotlin port — `LookRecipe.kt` (color-matrix stages) + `LookLab.kt` (capture-side grain/local contrast) ported from `look-lab/process.py` — [done]
- [ ] Capture pipeline hardening — row-band processing + source-bitmap ownership in `LookLab` (~104 MB peak vs ~240 MB) and `largeHeap`, so 12 MP phone photos don't OOM — [done]
- [ ] RAW capture pipeline (Camera2 API, DNG) with manual WB/exposure/focus control — [planned]
- [ ] Local agent runtime — on-device model translating mood text → capture parameters — [planned]
- [ ] Default look profile — tonemapping/processing tuned for true blacks, warm hues, minimal sharpening — [planned]
- [ ] Editing engine — non-destructive edit stack applied to RAW, with grain synthesis — [planned]
- [ ] Local storage — photos + edit recipes in app storage (no cloud) — [planned]
- [ ] Teaching content engine — agent-generated explanations tied to actual settings used — [planned]

## Timeline Estimate

_Assumes part-time, agent-assisted work (evenings/weekends, you + agent)._

- Build: 4–6 weeks
- QA & Testing: 1–2 weeks
- Polish: 1–2 weeks
- Iteration: 1–2 weeks
- **Total: 7–12 weeks**

## Change Log

- 2026-11-17 — Project bootstrapped. Logline confirmed: camera-first, mood-driven capture with on-device agent; defaults favor true blacks, warm hues, no artificial sharpening; agentic editor + toggleable teaching mode.
- 2026-11-17 — Four pillars recorded (intent-first capture, honest defaults, teaching mode, deep on-device editing).
- 2026-11-17 — Scope drafted (8 frontend, 6 backend features, all [planned]) and 7–12 week part-time estimate added. Name "Aperture" kept as placeholder; final name TBD, should evoke mood-driven capture with honest rendering.
- 2026-11-17 — Look Lab started in `look-lab/`: laptop-side Python pipeline (blacks crush, contrast, warmth, saturation, film grain, sharpening off by default) to prototype the default recipe before any Android work. Personal sample photos git-ignored.
- 2026-11-17 — Look tuning iterations with user's photos: grain made exposure-based and resolution-scaled; shadow lift added; local contrast added; named presets introduced. **Recipe v1**: `default` (people/scenes) and `dusk` (night scenes) approved by user; `noir` kept as the extreme reference. This is the DNA the app ships with and the vocabulary the agent will vary per mood.
- 2026-11-17 — Android walking skeleton built and compiles (`android/`): JDK 17 + Android SDK (platform 34) + Gradle 8.9 installed on laptop; Kotlin + Compose + CameraX app (preview → shutter → MediaStore save) produces app-debug.apk (24.7 MB). Toolchain risk retired.
- 2026-11-18 — Emulator dev environment: Virtual Machine Platform enabled (WHPX active), Pixel 6 / Android 14 AVD `aperture_avd` created, APK installed and **walking skeleton verified end-to-end on the emulator** — preview renders, shutter captures, JPEG lands in `Pictures/Aperture/` via MediaStore. Camera permission flow exercised.
- 2026-11-18 — **Slice 2: live look preview verified on emulator.** Recipe v1 ported to Kotlin (`LookRecipe.kt`, `LookLab.kt`); viewfinder filtered in real time with `RenderEffect` + `ColorMatrixColorFilter` (API 31+); preset chips switch looks instantly; capture runs the full CPU recipe (adds grain + local contrast the preview can't show) and saves via MediaStore. Fixed EXIF-rotation bug (saved photos were sideways — JPEG pixels are landscape, we now bake the Orientation tag into the bitmap). Preview matrix documents its linearized-lift approximation vs. the exact capture formula.
- 2026-11-23 — **Slice 3: mood input verified on emulator.** `MoodMapper.kt` defines the agent's contract (free text → `LookRecipe`) with a deterministic keyword scorer as stand-in: bounded knob deltas from DEFAULT, final clamp on every parameter, matched cues surfaced in a toast ("Mood applied: warmth + film grain + crushed shadows"). UI: text field + Set button on a scrim above the chips; applied moods become their own re-selectable chip; typing an exact preset name selects that preset. Capture under "warm film evening" saved with the derived recipe (warm cast, muted saturation, grain baked into the shadows).
- 2026-11-23 — **Photography Craft skill added to agent setup** (`~/.config/opencode/skills/photography-craft/`): SKILL.md + 5 references (mood-to-recipe, exposure-and-light, composition, film-look, teaching-phrasing). Surveyed the open-source skill ecosystem first — existing "photography" skills are mostly image-generation prompting, none encode mood→parameter mapping or honest-rendering rules. This skill now grounds design decisions, MoodMapper tuning, and future teaching-mode content; candidate for vendoring into the repo once the on-device agent needs it.
- 2026-11-23 — **Aesthetic judgment + feedback handling added to agent setup.** (1) Vendored `photo-composition-critic` (curiositech/windags-skills, Apache-2.0, attribution kept) for quality/composition critique — genre decision paths, quality gates, anti-dogma failure modes. (2) Wrote `photography-craft/references/feedback-handling.md` (nothing suitable existed open-source): feedback taxonomy, half-strength correction deltas, preference memory ("always" rules recur before becoming permanent), response etiquette incl. honest pillar-conflict refusal. The two skills split cleanly: critic *evaluates* images, photography-craft *produces* looks and handles interaction.
- 2026-12-02 — **Slice 4: phone readiness verified on emulator.** Audited the capture pipeline against real-phone resolutions (12 MP vs the emulator's 2.6 MP) and landed three fixes: (1) `LookLab` now processes in ~1M-pixel row bands and consumes its source bitmap after the matrix draw — peak heap ~104 MB instead of ~240 MB, which would have OOM'd the default 256 MB heap on first phone capture; band order stays row-major so grain/local-contrast output is unchanged (verified: saved photo shows no seams). (2) Tap-to-focus via CameraX `startFocusAndMetering` with a 700 ms white focus ring at the tap point — real cameras lock AF once and stay, which the emulator's flat scene hid. (3) Shutter busy-state: dimmed + inert while processing with a reserved "processing…" label, cleared by an `onFinished` callback that fires on every exit path — prevents duplicate captures during the multi-second pipeline. `largeHeap=true` added as insurance. Ready to move off the emulator onto the user's real phone (Android 17 → live viewfinder filter works as built).
- 2026-12-02 — **Slice 5: validation instrumentation verified on emulator.** Three pieces so the first real-phone session produces measurements, not vibes: (1) **Diagnostics overlay** (debug builds only, gated on the debuggable flag): capture dims · look/total ms · peak native heap — `LookLab` samples `Debug.getNativeHeapAllocatedSize()` at the hot points (matrix draw, blur existence, per band) since bitmap pixels live in native memory on API 26+. Back-camera capture read `1856x1392 · peak 41MB`, front read `1920x1440 · peak 42MB` — scaling the 2.6 MP peak to 12 MP lands on the ~104 MB design target, inside `largeHeap`. (2) **Exposure compensation stepper** — first agent-facing capture knob (mood drives the look, EV drives the sensor), via `exposureState`/`setExposureCompensationIndex`; verified +0.0 → +0.3 per tap with hardware state re-read on every camera bind; row hides itself when the device reports no EV support. (3) **Camera flip** — front/back rebind keyed on `useFront`; verified both paths: success (front preview + front capture, EXIF upright on the second sensor) and failure (an AVD with `hw.camera.front=none` → toast → auto-revert to back → live preview recovered, EV re-seeded). AVD updated to `hw.camera.front=emulated` for future runs.
- 2026-12-02 — **First feedback round from real-device shooting (Pixel 8a).** User verdict: tap-to-focus ✅, flip ✅; two changes requested: (1) *"dusk ≈ default"* — audit showed the two presets shared identical warmth/saturation/grain and differed only by three timid tone nudges, invisible in the matrix-only preview. **Dusk v2** (Kotlin + `look-lab/process.py` kept in sync): warmth 0.08→0.16, saturation 1.08→1.00, contrast 1.06→1.12, lift 0.06→0.02, blacks 0.010→0.030, grain 0.25→0.40, local 0.25→0.35 — every matrix-visible knob now moves, so the viewfinder shows the difference before shooting. (2) *"load with default, summon filters differently"* → **collapsed "looks" tray**: viewfinder loads clean on DEFAULT; a `look: <name>` button expands the preset chips on demand (auto-expands when a mood is applied, collapses after picking a look). (3) **EV renamed "exposure"** in the UI (jargon → plain word). Also chased a suspected front-camera black-capture bug during testing — ruled out: it was test-environment noise (keyboard/windowed-mode taps while the user actively used the phone); a clean back-vs-front A/B captured bright on both sensors (luma 89.9 / 100.5).
- 2026-12-02 — **First real-device session (Pixel 8a, Android 17) + 16 KB page-size fix.** First launch showed Android's "app isn't 16 KB compatible" warning: `camera-core 1.3.4` and `graphics-path 1.0.1` (transitive via Compose) ship native libs built for 4 KB pages. Bumped camera → **1.4.2** (verified 16 KB-aligned by parsing ELF `PT_LOAD` headers directly; 1.5.3+ demands AGP 8.6+/compileSdk 35+, deferred to its own toolchain slice) and pinned `graphics-path` → **1.1.0**. Warning gone on relaunch. **First real capture validates the phone-readiness slice: `4032x3024 (12.2 MP) · look 3281ms · total 3873ms · peak 111 MB`** — peak matches the ~104 MB banding design (the old full-array path would have needed ~240 MB), the full pipeline runs under 4 s on real hardware (the emulator's 8.5 s at 2.6 MP was virtualization overhead, not the code), the saved photo is portrait (EXIF path correct on real sensor) and shows the default recipe's warm cast (mean R−B = +24) with true blacks present. Diagnostics overlay, busy shutter, and EV row all functioning on-device.
