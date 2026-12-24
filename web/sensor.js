// SPDX-License-Identifier: MIT
// Turns an ordinary sRGB picture into a plausible 10-bit Bayer RAW frame, the
// same crude sensor model as tools/make_raw.py: undo the sRGB curve, apply the
// inverse colour matrix and white balance, add black level, noise and a few
// stuck pixels, then mosaic.

export const SENSOR = {
  ccm: [1.64, -0.52, -0.12, -0.27, 1.56, -0.29, -0.08, -0.62, 1.70],  // camera RGB -> sRGB
  wb: [1.86, 1.0, 1.52],
  black: 64,
};

function inv3(m) {
  const [a, b, c, d, e, f, g, h, i] = m;
  const det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g);
  return [e * i - f * h, c * h - b * i, b * f - c * e,
          f * g - d * i, a * i - c * g, c * d - a * f,
          d * h - e * g, b * g - a * h, a * e - b * d].map((v) => v / det);
}

function rng(seed) {                    // mulberry32
  let s = seed >>> 0;
  return () => {
    s = (s + 0x6d2b79f5) >>> 0;
    let t = s;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

/** rgba: Uint8ClampedArray from ImageData. Returns Uint16Array mosaic (0..1023). */
export function rgbToRaw(rgba, width, height, bayer = 0, { noise = true, defects = 0.0005, seed = 1 } = {}) {
  const inv = inv3(SENSOR.ccm);
  const rand = rng(seed);
  const gauss = () => Math.sqrt(-2 * Math.log(rand() + 1e-12)) * Math.cos(2 * Math.PI * rand());
  const lin = (v) => { const x = v / 255; return x <= 0.04045 ? x / 12.92 : ((x + 0.055) / 1.055) ** 2.4; };
  const raw = new Uint16Array(width * height);
  const full = 1023 - SENSOR.black;
  for (let y = 0; y < height; y++)
    for (let x = 0; x < width; x++) {
      const i = (y * width + x) * 4;
      const r = lin(rgba[i]), g = lin(rgba[i + 1]), b = lin(rgba[i + 2]);
      const py = (y ^ (bayer >> 1)) & 1, px = (x ^ bayer) & 1;
      const ch = py === px ? (px ? 2 : 0) : 1;
      let v = (inv[ch * 3] * r + inv[ch * 3 + 1] * g + inv[ch * 3 + 2] * b) / SENSOR.wb[ch];
      v = Math.min(Math.max(v, 0), 1) * full;
      if (noise) v += gauss() * Math.sqrt(v * 0.25 + 2.0);
      raw[y * width + x] = Math.min(Math.max(Math.round(v + SENSOR.black), 0), 1023);
    }
  const nDef = Math.floor(defects * width * height);
  for (let k = 0; k < nDef; k++)
    raw[Math.floor(rand() * height) * width + Math.floor(rand() * width)] = rand() < 0.5 ? 0 : 1023;
  return raw;
}

/** Register values that undo the sensor model. */
export function sensorTuning() {
  return {
    blc: [SENSOR.black, SENSOR.black, SENSOR.black, SENSOR.black],
    gain: SENSOR.wb.map((g) => Math.round(g * 256)),
    ccm: SENSOR.ccm.map((c) => Math.round(c * 256)),
  };
}
