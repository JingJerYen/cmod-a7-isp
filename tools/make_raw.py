#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Turn an ordinary sRGB picture into a plausible 10-bit Bayer RAW frame.

A crude sensor model, enough to exercise every ISP stage: undo the sRGB curve,
apply the inverse of a colour matrix and of the white-balance gains, add a
black level, shot/read noise and a few stuck pixels, then mosaic.

    tools/make_raw.py photo.jpg -o shot.png      # 16-bit PNG mosaic + shot.json
"""
import argparse
import json

import numpy as np

# camera RGB -> sRGB matrix of an imaginary sensor (rows sum to 1)
CCM = np.array([[1.64, -0.52, -0.12],
                [-0.27, 1.56, -0.29],
                [-0.08, -0.62, 1.70]])
WB = (1.86, 1.0, 1.52)          # gains that undo the sensor/illuminant tint
BLACK = 64


def rgb_to_raw(rgb, bayer=0, noise=True, defects=0.0005, seed=1):
    """rgb: HxWx3 uint8 (sRGB). Returns dict with raw (HxW, 0..1023) and the tuning."""
    rng = np.random.default_rng(seed)
    x = rgb.astype(np.float64) / 255
    lin = np.where(x <= 0.04045, x / 12.92, ((x + 0.055) / 1.055) ** 2.4)
    cam = lin @ np.linalg.inv(CCM).T / np.array(WB)
    sig = np.clip(cam, 0, 1) * (1023 - BLACK)
    if noise:
        sig = sig + rng.normal(0, 1, sig.shape) * np.sqrt(sig * 0.25 + 2.0)
    h, w, _ = rgb.shape
    yy, xx = np.mgrid[0:h, 0:w]
    py, px = (yy ^ (bayer >> 1)) & 1, (xx ^ bayer) & 1
    ch = np.where(py == px, np.where(px == 1, 2, 0), 1)
    raw = np.take_along_axis(sig, ch[..., None], axis=-1)[..., 0] + BLACK
    raw = np.clip(np.round(raw), 0, 1023).astype(np.uint16)
    n_def = int(defects * h * w)
    raw[rng.integers(0, h, n_def), rng.integers(0, w, n_def)] = rng.choice([0, 1023], n_def)
    return dict(raw=raw, bayer=bayer, blc=(BLACK,) * 4,
                gain=tuple(int(round(g * 256)) for g in WB),
                ccm=tuple(int(v) for v in np.round(CCM * 256).reshape(-1)))


def main():
    from PIL import Image
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("input")
    ap.add_argument("-o", "--output", default="raw.png")
    ap.add_argument("--bayer", type=int, default=0, help="0 RGGB, 1 GRBG, 2 GBRG, 3 BGGR")
    ap.add_argument("--size", type=int, nargs=2, metavar=("W", "H"))
    args = ap.parse_args()
    img = Image.open(args.input).convert("RGB")
    if args.size:
        img = img.resize(tuple(args.size), Image.LANCZOS)
    r = rgb_to_raw(np.asarray(img), bayer=args.bayer)
    Image.fromarray(r.pop("raw")).save(args.output)
    with open(args.output.rsplit(".", 1)[0] + ".json", "w") as f:
        json.dump(r, f, indent=2)
    print("wrote", args.output)


if __name__ == "__main__":
    main()
