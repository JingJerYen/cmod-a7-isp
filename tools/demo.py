#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""End-to-end demo without hardware: picture -> synthetic RAW -> ISP -> picture.

    tools/demo.py photo.jpg -o docs/demo.png            # bit-exact Python model
    tools/demo.py photo.jpg -o docs/demo.png --rtl      # the Verilog, via Icarus

Writes a side-by-side image: the RAW mosaic as a sensor delivers it, the
result with every correction switched off, and the full pipeline output.
"""
import argparse
import os
import sys

import numpy as np
from PIL import Image

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
for d in ("model", "tb", "tools"):
    sys.path.insert(0, os.path.join(ROOT, d))
from isp_model import IspConfig, IspModel  # noqa: E402
from make_raw import rgb_to_raw  # noqa: E402


def run(cfg, frames, rtl):
    model = IspModel(cfg)
    out = [model.process(f) for f in frames]
    if rtl:
        import run_tests
        run_tests.compile_sim()
        err = run_tests.run_case("demo", cfg, frames)
        if err:
            sys.exit("RTL does not match the model: " + err)
    return out, model


def psnr(a, b):
    mse = np.mean((a.astype(np.float64) - b.astype(np.float64)) ** 2)
    return 10 * np.log10(255 ** 2 / mse)


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("input")
    ap.add_argument("-o", "--output", default="demo.png")
    ap.add_argument("--size", type=int, nargs=2, default=(320, 240), metavar=("W", "H"))
    ap.add_argument("--rtl", action="store_true", help="also simulate the RTL and require a match")
    ap.add_argument("--awb-frames", type=int, default=40)
    args = ap.parse_args()

    ref = np.asarray(Image.open(args.input).convert("RGB").resize(tuple(args.size), Image.LANCZOS))
    shot = rgb_to_raw(ref)
    raw = shot["raw"]
    h, w = raw.shape

    # 1. everything off: demosaic only
    plain = IspConfig(width=w, height=h, dpc_en=False, ccm_en=False, gamma_en=False)
    (img_plain,), _ = run(plain, [raw], False)
    # 2. calibrated: known black level, white balance and colour matrix
    tuned = IspConfig(width=w, height=h, blc=shot["blc"], gain=shot["gain"], ccm=shot["ccm"])
    (img_tuned,), _ = run(tuned, [raw], args.rtl)
    # 3. same, but white balance found by the AWB loop from neutral gains
    auto = IspConfig(width=w, height=h, blc=shot["blc"], ccm=shot["ccm"], awb_en=True)
    imgs_auto, model = run(auto, [raw] * args.awb_frames, False)

    print("PSNR against the source picture: plain %.1f dB, tuned %.1f dB, AWB %.1f dB"
          % (psnr(img_plain, ref), psnr(img_tuned, ref), psnr(imgs_auto[-1], ref)))
    print("AWB gains after %d frames: R %.3f B %.3f (sensor model: R %.3f B %.3f)"
          % (args.awb_frames, model.awb_gain[0] / 256, model.awb_gain[1] / 256,
             shot["gain"][0] / 256, shot["gain"][2] / 256))
    if args.rtl:
        print("RTL simulation matches the model bit for bit")

    mosaic = np.repeat((raw >> 2).astype(np.uint8)[..., None], 3, axis=-1)
    Image.fromarray(np.hstack([mosaic, img_plain, img_tuned, imgs_auto[-1]])).save(args.output)
    print("wrote", args.output)


if __name__ == "__main__":
    main()
