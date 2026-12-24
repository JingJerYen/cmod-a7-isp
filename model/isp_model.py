# SPDX-License-Identifier: MIT
"""Bit-exact reference model of rtl/isp_core.v.

Every function mirrors one RTL stage with integer arithmetic only, so the
output of `IspModel.process()` must equal the RTL output sample for sample.
The model is also handy for tuning: run it on a RAW file before touching the
board.
"""
from dataclasses import dataclass, field

import numpy as np

BAYER = {"RGGB": 0, "GRBG": 1, "GBRG": 2, "BGGR": 3}


def srgb_lut(bits=10):
    x = np.arange(1 << bits) / ((1 << bits) - 1)
    y = np.where(x <= 0.0031308, 12.92 * x, 1.055 * np.power(x, 1 / 2.4) - 0.055)
    return np.round(255 * y).astype(np.int64)


@dataclass
class IspConfig:
    width: int = 640
    height: int = 480
    bits: int = 10
    bayer: int = 0                      # 0 RGGB, 1 GRBG, 2 GBRG, 3 BGGR
    blc: tuple = (0, 0, 0, 0)           # R, Gr, Gb, B
    dpc_en: bool = True
    dpc_thr: int = 48
    awb_en: bool = False
    gain: tuple = (256, 256, 256)       # R, G, B   (U4.8)
    ccm_en: bool = True
    ccm: tuple = (256, 0, 0, 0, 256, 0, 0, 0, 256)   # S3.8 row-major
    gamma_en: bool = True
    gamma_lut: np.ndarray = field(default_factory=srgb_lut)
    csc_en: bool = False

    @property
    def ctrl(self):
        return (self.bayer | self.dpc_en << 2 | self.awb_en << 3 | self.ccm_en << 4
                | self.gamma_en << 5 | self.csc_en << 6)


def cfa_phase(h, w, bayer):
    """Returns (py, px): py=0,px=0 red; 0,1 green (red row); 1,0 green; 1,1 blue."""
    yy, xx = np.mgrid[0:h, 0:w]
    return (yy ^ (bayer >> 1)) & 1, (xx ^ bayer) & 1


def blc(raw, cfg):
    py, px = cfa_phase(*raw.shape, cfg.bayer)
    offs = np.array(cfg.blc, dtype=np.int64)[py * 2 + px]
    return np.maximum(raw.astype(np.int64) - offs, 0)


def _win(a, dy, dx):
    """View of `a` (already reflect-padded by 2) shifted by (dy, dx)."""
    h, w = a.shape[0] - 4, a.shape[1] - 4
    return a[2 + dy:2 + dy + h, 2 + dx:2 + dx + w]


def dpc(img, cfg):
    if not cfg.dpc_en:
        return img
    p2 = np.pad(img, 2, mode="reflect")
    p = img
    nb = {k: _win(p2, *k) for k in [(-2, -2), (-2, 0), (-2, 2), (0, -2), (0, 2),
                                     (2, -2), (2, 0), (2, 2)]}
    stack = np.stack(list(nb.values()))
    hot = p > stack.max(0) + cfg.dpc_thr
    dead = p + cfg.dpc_thr < stack.min(0)
    pairs = [(nb[(-2, 0)], nb[(2, 0)]), (nb[(0, -2)], nb[(0, 2)]),
             (nb[(-2, -2)], nb[(2, 2)]), (nb[(-2, 2)], nb[(2, -2)])]
    best_d = np.abs(pairs[0][0] - pairs[0][1])
    best_a = (pairs[0][0] + pairs[0][1] + 1) >> 1
    for a, b in pairs[1:]:
        d = np.abs(a - b)
        take = d < best_d
        best_a = np.where(take, (a + b + 1) >> 1, best_a)
        best_d = np.where(take, d, best_d)
    return np.where(hot | dead, best_a, p)


def wb(img, cfg, gain_r, gain_b):
    py, px = cfa_phase(*img.shape, cfg.bayer)
    gain = np.where(px == py, np.where(px == 1, gain_b, gain_r), cfg.gain[1])
    return np.minimum((img * gain + 128) >> 8, (1 << cfg.bits) - 1)


def awb_sums(img, cfg):
    py, px = cfa_phase(*img.shape, cfg.bayer)
    return (int(img[(py == 0) & (px == 0)].sum()), int(img[px != py].sum()),
            int(img[(py == 1) & (px == 1)].sum()))


def awb_update(gain, sums):
    """One step of the RTL control loop. gain = (r, b), sums = (r, g, b)."""
    sg = sums[1] >> 1
    msb = sg.bit_length() - 1

    def err(s):
        if msb < 7:
            return 0
        return max((sg - s) >> (msb - 7), -512)

    def upd(g, e):
        delta = (g * e) >> 10
        if delta == 0 and e > 0:
            delta = 1
        return min(max(g + delta, 64), 4095)

    return upd(gain[0], err(sums[0])), upd(gain[1], err(sums[2]))


def demosaic(img, cfg):
    mx = (1 << cfg.bits) - 1
    p2 = np.pad(img, 2, mode="reflect")
    p = img
    ns1 = _win(p2, -1, 0) + _win(p2, 1, 0)
    ew1 = _win(p2, 0, -1) + _win(p2, 0, 1)
    diag = _win(p2, -1, -1) + _win(p2, -1, 1) + _win(p2, 1, -1) + _win(p2, 1, 1)
    ns2 = _win(p2, -2, 0) + _win(p2, 2, 0)
    ew2 = _win(p2, 0, -2) + _win(p2, 0, 2)

    def fin(v):
        return np.clip((v + 8) >> 4, 0, mx)

    k_g = fin(8 * p + 4 * (ns1 + ew1) - 2 * (ns2 + ew2))
    k_h = fin(10 * p + 8 * ew1 - 2 * diag - 2 * ew2 + ns2)
    k_v = fin(10 * p + 8 * ns1 - 2 * diag - 2 * ns2 + ew2)
    k_o = fin(12 * p + 4 * diag - 3 * (ns2 + ew2))

    py, px = cfa_phase(*img.shape, cfg.bayer)
    site = py * 2 + px
    r = np.choose(site, [p, k_h, k_v, k_o])
    g = np.choose(site, [k_g, p, p, k_g])
    b = np.choose(site, [k_o, k_v, k_h, p])
    return np.stack([r, g, b], axis=-1)


def ccm(rgb, cfg):
    if not cfg.ccm_en:
        return rgb
    m = np.array(cfg.ccm, dtype=np.int64).reshape(3, 3)
    out = (rgb @ m.T + 128) >> 8
    return np.clip(out, 0, (1 << cfg.bits) - 1)


def gamma(rgb, cfg):
    if not cfg.gamma_en:
        return rgb >> (cfg.bits - 8)
    return np.asarray(cfg.gamma_lut, dtype=np.int64)[rgb]


def csc(rgb, cfg):
    if not cfg.csc_en:
        return rgb
    r, g, b = rgb[..., 0], rgb[..., 1], rgb[..., 2]
    y = (77 * r + 150 * g + 29 * b + 128) >> 8
    cb = ((-43 * r - 85 * g + 128 * b + 128) >> 8) + 128
    cr = ((128 * r - 107 * g - 21 * b + 128) >> 8) + 128
    return np.clip(np.stack([y, cb, cr], axis=-1), 0, 255)


class IspModel:
    """Stateful model: call process() once per frame, in order."""

    def __init__(self, cfg):
        self.cfg = cfg
        self.reset()

    def reset(self):
        self._gain_reg = (self.cfg.gain[0], self.cfg.gain[2])   # RTL gain register
        self._pending = None            # statistics waiting for the next sof
        self.sums = (0, 0, 0)

    @property
    def awb_gain(self):
        return self._gain_reg

    def process(self, raw):
        cfg = self.cfg
        raw = np.asarray(raw, dtype=np.int64)
        assert raw.shape == (cfg.height, cfg.width)
        if not cfg.awb_en:
            self._gain_reg = (cfg.gain[0], cfg.gain[2])
        gain_r, gain_b = self._gain_reg         # latched on this frame's sof
        if cfg.awb_en and self._pending is not None:
            self._gain_reg = awb_update(self._gain_reg, self._pending)
        x = dpc(blc(raw, cfg), cfg)
        x = wb(x, cfg, gain_r, gain_b)
        self.sums = self._pending = awb_sums(x, cfg)
        x = demosaic(x, cfg)
        x = csc(gamma(ccm(x, cfg), cfg), cfg)
        return x.astype(np.uint8)
