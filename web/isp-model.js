// SPDX-License-Identifier: MIT
// Bit-exact JavaScript port of model/isp_model.py (and therefore of the RTL).
// tb/check_js_model.py compares the two on random frames.

export const BAYER = { RGGB: 0, GRBG: 1, GBRG: 2, BGGR: 3 };

export function srgbLut(bits = 10) {
  const n = 1 << bits;
  const lut = new Uint8Array(n);
  for (let i = 0; i < n; i++) {
    const x = i / (n - 1);
    const y = x <= 0.0031308 ? 12.92 * x : 1.055 * Math.pow(x, 1 / 2.4) - 0.055;
    lut[i] = Math.round(255 * y);
  }
  return lut;
}

export function defaultConfig(overrides = {}) {
  return {
    width: 640, height: 480, bits: 10, bayer: 0,
    blc: [0, 0, 0, 0],                       // R, Gr, Gb, B
    dpcEn: true, dpcThr: 48,
    awbEn: false, gain: [256, 256, 256],     // R, G, B (U4.8)
    ccmEn: true, ccm: [256, 0, 0, 0, 256, 0, 0, 0, 256],
    gammaEn: true, cscEn: false,
    ...overrides,
  };
}

export function ctrlWord(cfg) {
  return cfg.bayer | (cfg.dpcEn << 2) | (cfg.awbEn << 3) | (cfg.ccmEn << 4)
       | (cfg.gammaEn << 5) | (cfg.cscEn << 6);
}

// CFA site of pixel (x, y): 0 red, 1 green in a red row, 2 green in a blue row, 3 blue
const site = (x, y, bayer) => (((y ^ (bayer >> 1)) & 1) << 1) | ((x ^ bayer) & 1);
const reflect = (i, n) => (i < 0 ? -i : i >= n ? 2 * (n - 1) - i : i);
const clamp = (v, hi) => (v < 0 ? 0 : v > hi ? hi : v);

function blc(raw, cfg) {
  const { width: w, height: h } = cfg;
  const out = new Int32Array(w * h);
  for (let y = 0; y < h; y++)
    for (let x = 0; x < w; x++) {
      const v = raw[y * w + x] - cfg.blc[site(x, y, cfg.bayer)];
      out[y * w + x] = v < 0 ? 0 : v;
    }
  return out;
}

function dpc(img, cfg) {
  if (!cfg.dpcEn) return img;
  const { width: w, height: h, dpcThr: thr } = cfg;
  const out = new Int32Array(w * h);
  const at = (x, y) => img[reflect(y, h) * w + reflect(x, w)];
  for (let y = 0; y < h; y++)
    for (let x = 0; x < w; x++) {
      const p = img[y * w + x];
      const ul = at(x - 2, y - 2), u = at(x, y - 2), ur = at(x + 2, y - 2);
      const l = at(x - 2, y), r = at(x + 2, y);
      const dl = at(x - 2, y + 2), d = at(x, y + 2), dr = at(x + 2, y + 2);
      const mx = Math.max(ul, u, ur, l, r, dl, d, dr);
      const mn = Math.min(ul, u, ur, l, r, dl, d, dr);
      let v = p;
      if (p > mx + thr || p + thr < mn) {
        let bestD = Math.abs(u - d), bestA = (u + d + 1) >> 1;
        const tryPair = (a, b) => {
          const dd = Math.abs(a - b);
          if (dd < bestD) { bestD = dd; bestA = (a + b + 1) >> 1; }
        };
        tryPair(l, r); tryPair(ul, dr); tryPair(ur, dl);
        v = bestA;
      }
      out[y * w + x] = v;
    }
  return out;
}

function wb(img, cfg, gainR, gainB) {
  const { width: w, height: h } = cfg;
  const mx = (1 << cfg.bits) - 1;
  const gains = [gainR, cfg.gain[1], cfg.gain[1], gainB];
  const out = new Int32Array(w * h);
  for (let y = 0; y < h; y++)
    for (let x = 0; x < w; x++) {
      const v = (img[y * w + x] * gains[site(x, y, cfg.bayer)] + 128) >> 8;
      out[y * w + x] = v > mx ? mx : v;
    }
  return out;
}

function awbSums(img, cfg) {
  const { width: w, height: h } = cfg;
  const s = [0, 0, 0];
  for (let y = 0; y < h; y++)
    for (let x = 0; x < w; x++) {
      const k = site(x, y, cfg.bayer);
      s[k === 0 ? 0 : k === 3 ? 2 : 1] += img[y * w + x];
    }
  return s;
}

export function awbUpdate(gain, sums) {
  const sg = Math.floor(sums[1] / 2);
  const msb = sg > 0 ? 31 - Math.clz32(sg) : -1;
  const err = (s) => (msb < 7 ? 0 : Math.max(Math.floor((sg - s) / 2 ** (msb - 7)), -512));
  const upd = (g, e) => {
    let delta = Math.floor((g * e) / 1024);
    if (delta === 0 && e > 0) delta = 1;
    return Math.min(Math.max(g + delta, 64), 4095);
  };
  return [upd(gain[0], err(sums[0])), upd(gain[1], err(sums[2]))];
}

function demosaic(img, cfg) {
  const { width: w, height: h } = cfg;
  const mx = (1 << cfg.bits) - 1;
  const out = new Int32Array(w * h * 3);
  const at = (x, y) => img[reflect(y, h) * w + reflect(x, w)];
  const fin = (v) => clamp((v + 8) >> 4, mx);
  for (let y = 0; y < h; y++)
    for (let x = 0; x < w; x++) {
      const p = img[y * w + x];
      const ns1 = at(x, y - 1) + at(x, y + 1);
      const ew1 = at(x - 1, y) + at(x + 1, y);
      const diag = at(x - 1, y - 1) + at(x + 1, y - 1) + at(x - 1, y + 1) + at(x + 1, y + 1);
      const ns2 = at(x, y - 2) + at(x, y + 2);
      const ew2 = at(x - 2, y) + at(x + 2, y);
      const kG = fin(8 * p + 4 * (ns1 + ew1) - 2 * (ns2 + ew2));
      const kH = fin(10 * p + 8 * ew1 - 2 * diag - 2 * ew2 + ns2);
      const kV = fin(10 * p + 8 * ns1 - 2 * diag - 2 * ns2 + ew2);
      const kO = fin(12 * p + 4 * diag - 3 * (ns2 + ew2));
      const o = (y * w + x) * 3;
      switch (site(x, y, cfg.bayer)) {
        case 0: out[o] = p;  out[o + 1] = kG; out[o + 2] = kO; break;
        case 1: out[o] = kH; out[o + 1] = p;  out[o + 2] = kV; break;
        case 2: out[o] = kV; out[o + 1] = p;  out[o + 2] = kH; break;
        default: out[o] = kO; out[o + 1] = kG; out[o + 2] = p;
      }
    }
  return out;
}

function ccm(rgb, cfg) {
  if (!cfg.ccmEn) return rgb;
  const mx = (1 << cfg.bits) - 1;
  const m = cfg.ccm;
  const out = new Int32Array(rgb.length);
  for (let i = 0; i < rgb.length; i += 3) {
    const r = rgb[i], g = rgb[i + 1], b = rgb[i + 2];
    out[i]     = clamp((m[0] * r + m[1] * g + m[2] * b + 128) >> 8, mx);
    out[i + 1] = clamp((m[3] * r + m[4] * g + m[5] * b + 128) >> 8, mx);
    out[i + 2] = clamp((m[6] * r + m[7] * g + m[8] * b + 128) >> 8, mx);
  }
  return out;
}

function gammaCsc(rgb, cfg, lut) {
  const out = new Uint8Array(rgb.length);
  const shift = cfg.bits - 8;
  for (let i = 0; i < rgb.length; i += 3) {
    let r, g, b;
    if (cfg.gammaEn) { r = lut[rgb[i]]; g = lut[rgb[i + 1]]; b = lut[rgb[i + 2]]; }
    else { r = rgb[i] >> shift; g = rgb[i + 1] >> shift; b = rgb[i + 2] >> shift; }
    if (cfg.cscEn) {
      out[i]     = clamp((77 * r + 150 * g + 29 * b + 128) >> 8, 255);
      out[i + 1] = clamp(((-43 * r - 85 * g + 128 * b + 128) >> 8) + 128, 255);
      out[i + 2] = clamp(((128 * r - 107 * g - 21 * b + 128) >> 8) + 128, 255);
    } else {
      out[i] = r; out[i + 1] = g; out[i + 2] = b;
    }
  }
  return out;
}

/** Stateful model: call process() once per frame, in order. */
export class IspModel {
  constructor(cfg, lut = srgbLut(cfg.bits)) {
    this.cfg = cfg;
    this.lut = lut;
    this.reset();
  }

  reset() {
    this.gainReg = [this.cfg.gain[0], this.cfg.gain[2]];
    this.pending = null;
    this.sums = [0, 0, 0];
  }

  /** raw: width*height samples (0 .. 2^bits-1). Returns Uint8Array RGB (or YCbCr). */
  process(raw) {
    const cfg = this.cfg;
    if (!cfg.awbEn) this.gainReg = [cfg.gain[0], cfg.gain[2]];
    const [gainR, gainB] = this.gainReg;            // latched on this frame's sof
    if (cfg.awbEn && this.pending) this.gainReg = awbUpdate(this.gainReg, this.pending);
    const x = wb(dpc(blc(raw, cfg), cfg), cfg, gainR, gainB);
    this.sums = this.pending = awbSums(x, cfg);
    return gammaCsc(ccm(demosaic(x, cfg), cfg), cfg, this.lut);
  }
}
