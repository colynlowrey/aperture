# Aperture Look Lab

The prototype for Aperture's **default look**: true blacks, warm hues,
natural texture (no artificial sharpening), plus optional film grain.

This runs on your laptop so we can iterate on the *look* in seconds instead
of rebuilding an Android app for every experiment. The recipe we settle on
here becomes the app's default profile — and later, the baseline the agent
varies when you describe a mood.

## How to use

1. **Drop 2–3 of your own photos** into `samples/` (plain JPGs from your
   phone are perfect). Personal photos are git-ignored — they will NOT be
   pushed to GitHub.
2. Process everything:
   ```
   python process.py samples
   ```
3. Open `out/` — each photo gets:
   - `*_compare.jpg` — original | processed, side by side
   - `*_aperture.jpg` — the processed photo alone

## Tuning the look

Every knob has a default (Aperture's starting recipe):

```
python process.py samples/yourphoto.jpg --blacks 0.02 --warmth 0.08 --grain 0.35
```

| Knob | Default | What it does |
|---|---|---|
| `--blacks` | 0.01 | Depth of the shadow floor (true blacks) |
| `--lift` | 0.06 | Shadow recovery — keeps dark content alive |
| `--contrast` | 1.06 | Punch around mid-gray |
| `--local` | 0.25 | Local contrast — light sources snap against dark |
| `--warmth` | 0.08 | Red up / blue down (warm hues) |
| `--saturation` | 1.08 | Color richness |
| `--grain` | 0.25 | Film grain, exposure-based visibility (0 = off) |
| `--sharpen` | 0.0 | Unsharp mask — **off by default, on purpose** |

## Presets

Named recipes for different scene types — the ancestor of the agent's
mood-to-settings decisions:

| Preset | Personality |
|---|---|
| `house` | People & scenes — shadows stay alive (the base recipe; was `default`) |
| `ember` | Night scenes — deep blacks, amber light, heavier grain (was `dusk`) |
| `chrome` | True black & white — light source as hero, maximal contrast (was `noir`, now actually mono) |

Usage: `python process.py samples\photo.jpg --preset ember`

Every stage is commented in `process.py` with a TEACHING NOTE explaining
the *why* behind it.
