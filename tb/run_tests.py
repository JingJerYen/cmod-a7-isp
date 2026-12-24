#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Regression: random and directed frames through the RTL (Icarus Verilog),
compared sample-for-sample against model/isp_model.py.

    tb/run_tests.py                        # full regression
    tb/run_tests.py -k awb                 # only tests whose name contains "awb"
    tb/run_tests.py --gate netlist.v       # same tests on a Yosys netlist of isp_top
"""
import argparse
import os
import re
import subprocess
import sys

import numpy as np

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT, "model"))
from isp_model import IspConfig, IspModel  # noqa: E402

BUILD = os.path.join(ROOT, "build", "sim")
RTL = ["isp_top", "isp_core", "isp_xy", "isp_blc", "isp_window5x5", "isp_dpc", "isp_wb",
       "isp_awb", "isp_demosaic", "isp_ccm", "isp_gamma", "isp_csc", "isp_frame_gate"]


def reg_writes(cfg, default_lut):
    """Register writes that put `cfg` into isp_top (see docs/registers.md)."""
    w = [(0x02, cfg.ctrl), (0x03, cfg.width), (0x04, cfg.height),
         (0x05, cfg.blc[0]), (0x06, cfg.blc[1]), (0x07, cfg.blc[2]), (0x08, cfg.blc[3]),
         (0x09, cfg.dpc_thr),
         (0x0A, cfg.gain[0]), (0x0B, cfg.gain[1]), (0x0C, cfg.gain[2])]
    w += [(0x10 + i, c & 0xFFF) for i, c in enumerate(cfg.ccm)]
    if not np.array_equal(cfg.gamma_lut, default_lut):
        w.append((0x20, 0))
        w += [(0x21, int(v)) for v in cfg.gamma_lut]
    return w


def build_stim(cfg, frames, default_lut, idle_between=0):
    words = [0x10000000 | a << 16 | (d & 0xFFFF) for a, d in reg_writes(cfg, default_lut)]
    words.append(0x103F0001)                    # soft reset: start from a clean pipeline
    words.append(0x30000004)
    for f in frames:
        flat = np.asarray(f).reshape(-1)
        px = 0x20000000 | flat.astype(np.int64)
        px[0] |= 0x01000000
        words += px.tolist()
        if idle_between:
            words.append(0x30000000 | idle_between)
    words += [0x20000000] * (4 * cfg.width + 8)     # flush the last frame
    return words


def read_back(cfg, model):
    """Read-only registers the model can predict."""
    sums = model.sums
    exp = [(0x00, 0xA715), (0x03, cfg.width), (0x04, cfg.height), (0x02, cfg.ctrl),
           (0x34, sums[0] & 0xFFFF), (0x35, sums[0] >> 16),
           (0x36, sums[1] & 0xFFFF), (0x37, sums[1] >> 16),
           (0x38, sums[2] & 0xFFFF), (0x39, sums[2] >> 16),
           (0x12, cfg.ccm[2] & 0xFFFF)]
    return [0x40000000 | a << 16 | (d & 0xFFFF) for a, d in exp]


VVP = "tb_isp_top.vvp"


def simulate(name, words, gap, seed):
    stim = os.path.join(BUILD, name + ".stim")
    out = os.path.join(BUILD, name + ".out")
    with open(stim, "w") as f:
        f.write("\n".join("%08x" % w for w in words + [0xF0000000]) + "\n")
    res = subprocess.run(["vvp", "-n", os.path.join(BUILD, VVP),
                          "+stim=" + stim, "+out=" + out, "+gap=%d" % gap, "+seed=%d" % seed],
                         capture_output=True, text=True)
    if "TB_DONE errors=0" not in res.stdout:
        raise RuntimeError("simulation failed:\n" + res.stdout[-2000:] + res.stderr[-2000:])
    sof, data = [], []
    with open(out) as f:
        for line in f:
            s, d = line.split()
            sof.append(s == "1")
            data.append(int(d, 16))
    return np.array(sof, dtype=bool), np.array(data, dtype=np.int64)


def run_case(name, cfg, frames, gap=0, seed=1, idle_between=0):
    default_lut = IspConfig().gamma_lut
    model = IspModel(cfg)
    expected = [model.process(f) for f in frames]
    words = build_stim(cfg, frames, default_lut, idle_between) + read_back(cfg, model)
    sof, data = simulate(name, words, gap, seed)
    n = cfg.width * cfg.height
    if len(data) != n * len(frames):
        return "got %d pixels, expected %d" % (len(data), n * len(frames))
    exp_sof = np.zeros(len(data), dtype=bool)
    exp_sof[::n] = True
    if not np.array_equal(sof, exp_sof):
        return "sof markers misplaced"
    got = np.stack([(data >> 16) & 255, (data >> 8) & 255, data & 255], axis=-1)
    got = got.reshape(len(frames), cfg.height, cfg.width, 3)
    for i, e in enumerate(expected):
        if not np.array_equal(got[i], e):
            bad = np.argwhere(got[i] != e)
            y, x, c = bad[0]
            return ("frame %d: %d mismatching samples, first at x=%d y=%d c=%d: rtl %d, model %d"
                    % (i, len(bad), x, y, c, got[i][y, x, c], e[y, x, c]))
    return None


# ------------------------------------------------------------------ test images
def img_noise(rng, h, w):
    return rng.integers(0, 1024, size=(h, w))


def img_scene(rng, h, w, tint=(1.0, 1.0, 1.0), defects=0):
    """Smooth colourful scene with edges, mosaicked RGGB-style by the caller."""
    yy, xx = np.mgrid[0:h, 0:w]
    r = 500 + 400 * np.sin(xx / 5.0) * np.cos(yy / 7.0)
    g = 500 + 400 * np.cos((xx + yy) / 6.0)
    b = 500 + 450 * np.sign(np.sin(xx / 4.0 + yy / 9.0))
    rgb = np.stack([r * tint[0], g * tint[1], b * tint[2]], axis=-1)
    rgb = np.clip(rgb + rng.normal(0, 6, rgb.shape), 0, 1023).astype(np.int64)
    return rgb, defects


def mosaic(rgb, bayer, rng=None, defects=0):
    h, w, _ = rgb.shape
    yy, xx = np.mgrid[0:h, 0:w]
    py, px = (yy ^ (bayer >> 1)) & 1, (xx ^ bayer) & 1
    ch = np.where(py == px, np.where(px == 1, 2, 0), 1)
    raw = np.take_along_axis(rgb, ch[..., None], axis=-1)[..., 0].copy()
    for _ in range(defects):
        raw[rng.integers(0, h), rng.integers(0, w)] = rng.choice([0, 1023])
    return raw


def rand_cfg(rng, w, h, **kw):
    ccm = rng.integers(-300, 300, size=9)
    ccm[[0, 4, 8]] += 400
    base = dict(width=w, height=h, bayer=int(rng.integers(0, 4)),
                blc=tuple(int(v) for v in rng.integers(0, 80, size=4)),
                dpc_en=bool(rng.integers(0, 2)), dpc_thr=int(rng.integers(0, 200)),
                gain=tuple(int(v) for v in rng.integers(128, 900, size=3)),
                ccm_en=bool(rng.integers(0, 4) > 0), ccm=tuple(int(v) for v in ccm),
                gamma_en=bool(rng.integers(0, 4) > 0), csc_en=bool(rng.integers(0, 2)))
    base.update(kw)
    return IspConfig(**base)


def cases():
    rng = np.random.default_rng(2026)
    out = []
    # 1. default configuration, one frame of noise (exercises every clamp)
    out.append(("default_noise", IspConfig(width=32, height=24), [img_noise(rng, 24, 32)],
                dict(gap=2)))
    # 2. smallest legal frame, back-to-back pixels, three frames
    out.append(("tiny_4x4", rand_cfg(rng, 4, 4), [img_noise(rng, 4, 4) for _ in range(3)],
                dict(gap=0)))
    # 3. random configurations / sizes (odd sizes included), random valid gaps
    for i, (w, h) in enumerate([(33, 21), (64, 48), (17, 40), (50, 9), (128, 30), (6, 5)]):
        cfg = rand_cfg(rng, w, h)
        frames = [img_noise(rng, h, w) for _ in range(2)]
        scene, _ = img_scene(rng, h, w)
        frames.append(mosaic(scene, cfg.bayer, rng, defects=8))
        out.append(("random_%d_%dx%d" % (i, w, h), cfg, frames, dict(gap=i % 4, seed=i + 3)))
    # 4. all four Bayer phases on a scene with defects, DPC on
    for name, bayer in (("rggb", 0), ("grbg", 1), ("gbrg", 2), ("bggr", 3)):
        cfg = IspConfig(width=40, height=30, bayer=bayer, blc=(16, 18, 20, 22), dpc_thr=40,
                        gain=(410, 256, 380), ccm=(420, -120, -44, -70, 400, -74, -20, -160, 436))
        scene, _ = img_scene(rng, 30, 40)
        out.append(("bayer_" + name, cfg, [mosaic(scene, bayer, rng, defects=20)], dict(gap=1)))
    # 5. extremes: all-zero, full-scale, maximum gains
    cfg = IspConfig(width=16, height=12, gain=(4095, 4095, 4095), dpc_thr=0,
                    ccm=(2047, -2048, 2047, -2048, 2047, -2048, 2047, 2047, 2047), csc_en=True)
    out.append(("extremes", cfg, [np.zeros((12, 16), int), np.full((12, 16), 1023),
                                  img_noise(rng, 12, 16)], dict(gap=0)))
    # 6. custom gamma table written through the register port
    lut = np.round(255 * (np.arange(1024) / 1023) ** (1 / 1.8)).astype(np.int64)
    cfg = IspConfig(width=24, height=16, gamma_lut=lut)
    out.append(("custom_gamma", cfg, [img_noise(rng, 16, 24)], dict(gap=1)))
    # 7. AWB loop over many frames, tinted scene, slow and back-to-back pixel timing
    for name, gap in (("awb_gapped", 3), ("awb_back_to_back", 0)):
        cfg = IspConfig(width=24, height=16, awb_en=True, bayer=1, blc=(8, 8, 8, 8),
                        gain=(256, 256, 256))
        frames = []
        for _ in range(24):
            scene, _ = img_scene(rng, 16, 24, tint=(0.55, 1.0, 1.5))
            frames.append(mosaic(scene, cfg.bayer))
        out.append((name, cfg, frames, dict(gap=gap)))
    # 8. AWB starting from silly gains, dark frames (loop must hold still)
    cfg = IspConfig(width=16, height=8, awb_en=True, gain=(4000, 256, 70))
    frames = [img_noise(rng, 8, 16) for _ in range(6)] + [np.zeros((8, 16), int)] * 3 \
        + [img_noise(rng, 8, 16) // 64 for _ in range(3)]
    out.append(("awb_extremes", cfg, frames, dict(gap=0)))
    return out


def cells_without_ramb18(cells_path):
    """Yosys' RAMB18E1 is a black box; tb/ramb18e1_model.v replaces it."""
    cells = re.sub(r"\nmodule RAMB18E1 \(.*?\nendmodule", "\n", open(cells_path).read(), flags=re.S)
    out = os.path.join(BUILD, "cells_sim_noramb18.v")
    with open(out, "w") as f:
        f.write(cells)
    return [out, os.path.join(ROOT, "tb", "ramb18e1_model.v")]


def compile_sim(gate=None, cells="/usr/share/yosys/xilinx/cells_sim.v"):
    """Build the simulator for the RTL, or for a synthesised isp_top netlist."""
    global VVP
    os.makedirs(BUILD, exist_ok=True)
    tb = os.path.join(ROOT, "tb", "tb_isp_top.v")
    if gate:
        VVP = "tb_isp_top_gate.vvp"
        subprocess.run(["iverilog", "-g2005", "-DGATE", "-o", os.path.join(BUILD, VVP), tb, gate]
                       + cells_without_ramb18(cells), check=True)
    else:
        VVP = "tb_isp_top.vvp"
        srcs = [os.path.join(ROOT, "rtl", m + ".v") for m in RTL]
        subprocess.run(["iverilog", "-g2005", "-I", os.path.join(ROOT, "rtl"),
                        "-o", os.path.join(BUILD, VVP), tb] + srcs, check=True)


def main():
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("-k", default="", help="only run tests whose name contains this")
    ap.add_argument("--gate", metavar="NETLIST.v",
                    help="simulate a synthesised isp_top netlist instead of the RTL")
    ap.add_argument("--cells", default="/usr/share/yosys/xilinx/cells_sim.v")
    args = ap.parse_args()
    compile_sim(args.gate, args.cells)
    failed = 0
    for name, cfg, frames, kw in cases():
        if args.k not in name:
            continue
        err = run_case(name, cfg, frames, **kw)
        print("%-28s %4dx%-4d %2d frame(s)  %s" % (name, cfg.width, cfg.height, len(frames),
                                                  "PASS" if err is None else "FAIL: " + err))
        failed += err is not None
    print("\n%s" % ("ALL TESTS PASSED" if not failed else "%d TEST(S) FAILED" % failed))
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
