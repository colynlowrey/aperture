"""
Aperture Look Lab
=================
Prototype for Aperture's default "look": true blacks, warm hues,
natural texture (no artificial sharpening), plus optional film grain.

Usage
-----
Process one photo:
    python process.py samples/yourphoto.jpg

Process everything in samples/:
    python process.py samples

Tune the look (all knobs optional, values below are the defaults):
    python process.py samples/yourphoto.jpg --blacks 0.02 --warmth 0.08 ^
        --saturation 1.08 --contrast 1.06 --grain 0.35 --sharpen 0.0

A side-by-side comparison (original | processed) is written to out/ so
you can judge the look quickly.

The numbers this pipeline settles on become Aperture's "default recipe" --
the baseline the agent will later vary when you describe a mood.
"""

import argparse
import sys
from pathlib import Path

import numpy as np
from PIL import Image, ImageFilter

# Default recipe (Aperture's "house" look; chip name "house" since the
# 2026-12-21 filter review -- was "default"). Tune these, then we freeze them.
DEFAULTS = {
    "blacks": 0.01,      # shadow floor crush: how deep the blacks go
    "lift": 0.06,        # shadow lift: recover detail in dark areas
    "contrast": 1.06,    # S-curve-ish contrast around mid gray
    "local": 0.25,       # local contrast: light sources snap against dark
    "warmth": 0.08,      # red up / blue down shift (warm hues)
    "saturation": 1.08,  # color richness
    "grain": 0.25,       # film grain amount (0 = off)
    "sharpen": 0.0,      # unsharp mask amount (0 = OFF by default, on purpose)
}

# Named recipes. Different scenes want different looks -- these presets are
# the ancestor of the agent's "mood -> settings" decisions in the app.
# Renamed 2026-12-21 (filter review): noir -> chrome, dusk -> ember.
PRESETS = {
    # "chrome": the mono look (was "noir" -- film noir promised black and
    # white and shipped full color; chrome = polished metal, no color
    # implied). The light source is the hero: deep blacks, no shadow
    # lift, extra local contrast so the glow gradient snaps against the
    # dark. Warmth 0 and saturation 0 so luminance comes from untinted
    # channels -- an honest B&W, not a tinted gray.
    "chrome": {
        "blacks": 0.035, "lift": 0.0, "contrast": 1.10, "local": 0.40,
        "warmth": 0.0, "saturation": 0.0, "grain": 0.25, "sharpen": 0.0,
    },
    # "ember" (was "dusk"): evening identity, not a timid midpoint. User
    # feedback showed the old dusk (warmth 0.08, sat 1.08 -- identical to
    # default) was invisible next to default. Ember owns amber low light,
    # dead-eved shadows, punchier contrast, muted color, heavier grain.
    "ember": {
        "blacks": 0.03, "lift": 0.02, "contrast": 1.12, "local": 0.35,
        "warmth": 0.16, "saturation": 1.00, "grain": 0.40, "sharpen": 0.0,
    },
}


def load(path: Path) -> np.ndarray:
    """Load an image as float RGB in [0, 1]."""
    img = Image.open(path).convert("RGB")
    return np.asarray(img, dtype=np.float64) / 255.0


def crush_blacks(img: np.ndarray, blacks: float) -> np.ndarray:
    """
    TEACHING NOTE -- "true blacks":
    Phone JPEGs rarely have pixels near pure black; shadows sit at a muddy
    gray floor (e.g. 0.05-0.10). Subtracting a small black point remaps that
    floor to 0 so blacks read as TRUE black. Dividing by (1 - blacks)
    renormalizes so highlights are untouched.
    """
    if blacks <= 0:
        return img
    return np.clip((img - blacks) / (1.0 - blacks), 0.0, 1.0)


def lift_shadows(img: np.ndarray, lift: float) -> np.ndarray:
    """
    TEACHING NOTE -- shadow lift (the counterweight to black crush):
    Crush guarantees deep blacks, but a fixed crush can bury content that
    lives in the shadows (people on a dark sidewalk!). Lift adds brightness
    weighted by (1 - x)^2: strongest in the darkest pixels, ~zero at the
    highlights. Crush then lift = "true blacks, but alive."
    """
    if lift <= 0:
        return img
    return np.clip(img + lift * (1.0 - img) ** 2, 0.0, 1.0)


def contrast_curve(img: np.ndarray, c: float) -> np.ndarray:
    """
    TEACHING NOTE -- "pop":
    A linear contrast curve pivoted at mid-gray. c > 1 expands distances
    from mid-gray: brights brighter, darks darker. Mild values (1.05-1.10)
    give punch without clipping.
    """
    return np.clip((img - 0.5) * c + 0.5, 0.0, 1.0)


def local_contrast(img: np.ndarray, amount: float) -> np.ndarray:
    """
    TEACHING NOTE -- local contrast ("clarity"):
    Global curves reshape the histogram; they can't sharpen the *spatial*
    transition from a light source to the black around it. Local contrast
    works per-region: blur the image heavily, subtract that to isolate
    mid-scale detail (the glow gradient itself), then add it back amplified.
    The bright side of the transition gets brighter, the dark side darker --
    the light source snaps against black. Large blur radius = tonal punch,
    NOT the fine-edge halo sharpening this project deliberately avoids.
    """
    if amount <= 0:
        return img
    h, w = img.shape[:2]
    radius = max(4.0, min(h, w) / 25)
    pil = Image.fromarray((img * 255).round().clip(0, 255).astype(np.uint8))
    blurred = np.asarray(pil.filter(ImageFilter.GaussianBlur(radius=radius)), dtype=np.float64) / 255.0
    detail = img - blurred
    return np.clip(img + amount * detail, 0.0, 1.0)


def warm(img: np.ndarray, w: float) -> np.ndarray:
    """
    TEACHING NOTE -- "warm hues":
    A simple white-balance-style shift: red channel up, blue channel down.
    In gamma-encoded (display) space this reads as golden/amber warmth,
    like tungsten light or late-afternoon sun.
    """
    out = img.copy()
    out[..., 0] *= (1.0 + w)   # R up
    out[..., 2] *= (1.0 - w)   # B down
    return np.clip(out, 0.0, 1.0)


def saturate(img: np.ndarray, s: float) -> np.ndarray:
    """
    TEACHING NOTE -- saturation:
    Pull each pixel toward/away from its own luminance. s = 1 is unchanged,
    s = 0 is grayscale. Applied AFTER warmth so the warm shift stays intact.
    """
    luma = img @ np.array([0.2126, 0.7152, 0.0722])
    luma = luma[..., np.newaxis]
    return np.clip(luma + (img - luma) * s, 0.0, 1.0)


def _box_blur(a: np.ndarray, r: int) -> np.ndarray:
    """Separable box blur via cumulative sums (no scipy needed)."""
    for axis in (0, 1):
        k = 2 * r + 1
        pads = [(0, 0), (0, 0)]
        pads[axis] = (r, r)
        p = np.pad(a, pads, mode="edge")
        c = np.cumsum(p, axis=axis)
        zero = np.zeros_like(np.take(c, [0], axis=axis))
        c = np.concatenate([zero, c], axis=axis)  # c_prep[t] = sum p[0..t-1]
        hi = np.take(c, list(range(2 * r + 1, 2 * r + 1 + a.shape[axis])), axis=axis)
        lo = np.take(c, list(range(0, a.shape[axis])), axis=axis)
        a = (hi - lo) / k
    return a


def add_grain(img: np.ndarray, amount: float, seed: int = 7) -> np.ndarray:
    """
    TEACHING NOTE -- film grain:
    Real film grain is (a) clumpy, not pixel-level static, and (b) most
    visible in midtones/shadows, nearly invisible in highlights (that's
    where film is densest). So we:
      1. generate Gaussian noise,
      2. blur it slightly -> clumps,
      3. scale its visibility by a curve that fades out in highlights,
      4. add it equally to all channels (luminance grain, no color speckle).
    """
    if amount <= 0:
        return img
    h, w = img.shape[:2]
    rng = np.random.default_rng(seed)
    noise = rng.normal(0.0, 1.0, (h, w))

    # Blur the noise so grains clump like film. Two small box-blur passes
    # approximate a soft triangular kernel. Clump size scales with image
    # resolution so grain reads as FILM texture, not pixel-level sensor
    # noise. Normalize back to unit std so the strength slider means the
    # same thing regardless of kernel size.
    r = max(1, round(min(h, w) / 800))
    clumps = _box_blur(noise, r)
    clumps = _box_blur(clumps, r)
    std = clumps.std()
    if std > 0:
        clumps = clumps / std

    # Visibility follows EXPOSURE, like real film: grain is densest where
    # the negative got the least light (shadows) and fades as brightness
    # rises. That keeps grain CONSISTENT WITH THE LIGHT SOURCES -- brightly
    # lit fog around a lamp shows almost none, even though it looks gray.
    luma = img @ np.array([0.2126, 0.7152, 0.0722])
    vis = (1.0 - luma) ** 2

    strength = amount * 0.045  # scale slider to a sane sigma
    return np.clip(img + clumps[..., np.newaxis] * vis[..., np.newaxis] * strength, 0.0, 1.0)


def unsharp(img: np.ndarray, amount: float) -> np.ndarray:
    """
    TEACHING NOTE -- sharpening:
    Pixel's default output is sharpened, which is exactly the "artificial"
    crispness you dislike -- it adds halos along edges. Aperture's default
    is sharpen = 0. This knob exists mainly so we can compare side by side.
    """
    if amount <= 0:
        return img
    pil = Image.fromarray((img * 255).round().clip(0, 255).astype(np.uint8))
    pil = pil.filter(ImageFilter.UnsharpMask(radius=2.0, percent=int(amount * 100), threshold=3))
    return np.asarray(pil, dtype=np.float64) / 255.0


def to_u8(img: np.ndarray) -> Image.Image:
    return Image.fromarray((img * 255.0).round().clip(0, 255).astype(np.uint8), mode="RGB")


def process(path: Path, args) -> None:
    out_dir = Path(args.out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)

    img = load(path)
    current = img
    current = crush_blacks(current, args.blacks);      print(f"  [1/8] blacks      {args.blacks:.2f}")
    current = contrast_curve(current, args.contrast);  print(f"  [2/8] contrast    {args.contrast:.2f}")
    current = lift_shadows(current, args.lift);        print(f"  [3/8] lift        {args.lift:.2f}")
    current = local_contrast(current, args.local);     print(f"  [4/8] local       {args.local:.2f}")
    current = warm(current, args.warmth);              print(f"  [5/8] warmth      {args.warmth:.2f}")
    current = saturate(current, args.saturation);      print(f"  [6/8] saturation  {args.saturation:.2f}")
    current = add_grain(current, args.grain);          print(f"  [7/8] grain       {args.grain:.2f}")
    current = unsharp(current, args.sharpen);          print(f"  [8/8] sharpen     {args.sharpen:.2f}")

    # Side-by-side comparison: original | divider | processed.
    h = max(img.shape[0], current.shape[0])
    divider = np.full((h, 6, 3), 255.0)
    comp = np.concatenate([img, divider, current], axis=1)
    out_name = f"{path.stem}_compare.jpg"
    to_u8(comp).save(out_dir / out_name, quality=92)

    # Processed-only version at full quality.
    to_u8(current).save(out_dir / f"{path.stem}_aperture.jpg", quality=95)
    print(f"  -> {out_dir / out_name}")


def collect_inputs(target: Path) -> list[Path]:
    if target.is_dir():
        files = sorted(
            p for p in target.iterdir()
            if p.suffix.lower() in {".jpg", ".jpeg", ".png", ".heic", ".webp"}
        )
        if not files:
            print(f"No photos found in {target} -- drop a few JPGs in there first.")
            sys.exit(1)
        return files
    return [target]


def main() -> None:
    parser = argparse.ArgumentParser(description="Aperture Look Lab")
    parser.add_argument("input", help="photo file or directory (e.g. samples)")
    parser.add_argument("--preset", choices=sorted(PRESETS), default=None,
                        help="named recipe (e.g. chrome); explicit flags still win")
    for key in DEFAULTS:
        parser.add_argument(f"--{key}", type=float, default=None)
    parser.add_argument("--out-dir", default="out")
    args = parser.parse_args()

    # Resolve the recipe: DEFAULTS <- preset <- explicit flags.
    recipe = dict(DEFAULTS)
    if args.preset:
        recipe.update(PRESETS[args.preset])
    for key in DEFAULTS:
        val = getattr(args, key)
        if val is not None:
            recipe[key] = val
    for key, val in recipe.items():
        setattr(args, key, val)

    target = Path(args.input)
    if not target.exists():
        print(f"Input not found: {target}")
        sys.exit(1)

    label = f"{args.preset}" if args.preset else "defaults"
    print(f"Aperture Look Lab [{label}] -- blacks={args.blacks}, lift={args.lift}, contrast={args.contrast}, "
          f"local={args.local}, warmth={args.warmth}, saturation={args.saturation}, grain={args.grain}, "
          f"sharpen={args.sharpen}")
    for path in collect_inputs(target):
        print(f"\n{path.name}")
        process(path, args)


if __name__ == "__main__":
    main()
