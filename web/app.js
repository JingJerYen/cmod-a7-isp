// SPDX-License-Identifier: MIT
import { IspModel, defaultConfig } from './isp-model.js';
import { rgbToRaw, sensorTuning } from './sensor.js';
import { FtdiTransport, IspLink, SerialTransport, SimTransport } from './link.js';

const $ = (id) => document.getElementById(id);
const AWB_PASSES = 8;
const state = { source: null, raw: null, width: 320, height: 240, link: null, busy: false, expected: null };

// ------------------------------------------------------------------ picture
/** A built-in test chart so that the page works before a picture is chosen. */
function testChart(w, h) {
  const c = new OffscreenCanvas(w, h);
  const g = c.getContext('2d');
  const sky = g.createLinearGradient(0, 0, 0, h);
  sky.addColorStop(0, '#5b9bd5'); sky.addColorStop(1, '#e8eef5');
  g.fillStyle = sky; g.fillRect(0, 0, w, h);
  const bars = ['#ffffff', '#f2d024', '#23c4c9', '#2fb344', '#c62fb5', '#d5332a', '#2a4bd5', '#111111'];
  bars.forEach((col, i) => { g.fillStyle = col; g.fillRect((i * w) / 8, h * 0.62, w / 8 + 1, h * 0.22); });
  const grey = g.createLinearGradient(0, 0, w, 0);
  grey.addColorStop(0, '#000'); grey.addColorStop(1, '#fff');
  g.fillStyle = grey; g.fillRect(0, h * 0.84, w, h * 0.16);
  g.fillStyle = '#f08a24'; g.beginPath(); g.arc(w * 0.22, h * 0.3, h * 0.17, 0, 7); g.fill();
  g.fillStyle = '#3a7d44'; g.beginPath(); g.moveTo(w * 0.45, h * 0.58); g.lineTo(w * 0.62, h * 0.12);
  g.lineTo(w * 0.79, h * 0.58); g.fill();
  g.strokeStyle = '#222'; g.lineWidth = 1;
  for (let i = 0; i < 14; i++) { g.beginPath(); g.moveTo(w * 0.84 + i * 3, h * 0.1); g.lineTo(w * 0.84 + i * 3, h * 0.55); g.stroke(); }
  return c;
}

function fitCover(img, w, h) {
  const c = new OffscreenCanvas(w, h);
  const g = c.getContext('2d');
  const s = Math.max(w / img.width, h / img.height);
  g.imageSmoothingQuality = 'high';
  g.drawImage(img, (w - img.width * s) / 2, (h - img.height * s) / 2, img.width * s, img.height * s);
  return c;
}

function rebuildRaw() {
  const [w, h] = $('size').value.split('x').map(Number);
  state.width = w; state.height = h;
  const canvas = state.source ? fitCover(state.source, w, h) : testChart(w, h);
  const rgba = canvas.getContext('2d').getImageData(0, 0, w, h).data;
  state.raw = rgbToRaw(rgba, w, h, Number($('bayer').value));
  const px = new Uint8ClampedArray(w * h * 4);
  for (let i = 0; i < w * h; i++) { const v = state.raw[i] >> 2; px.set([v, v, v, 255], i * 4); }
  draw($('cRaw'), px, w, h);
  $('rawInfo').textContent = `${w} × ${h}, 10 bit`;
  clearBoard();
  updateModel();
}

function draw(canvas, rgba, w, h) {
  canvas.width = w; canvas.height = h;
  canvas.getContext('2d').putImageData(new ImageData(rgba, w, h), 0, 0);
}

function drawRgb(canvas, rgb, w, h) {
  const px = new Uint8ClampedArray(w * h * 4);
  for (let i = 0, o = 0; i < rgb.length; i += 3, o += 4) {
    px[o] = rgb[i]; px[o + 1] = rgb[i + 1]; px[o + 2] = rgb[i + 2]; px[o + 3] = 255;
  }
  draw(canvas, px, w, h);
}

// ----------------------------------------------------------------- settings
function currentConfig() {
  const tune = sensorTuning();
  return defaultConfig({
    width: state.width, height: state.height, bayer: Number($('bayer').value),
    blc: $('blc').checked ? tune.blc : [0, 0, 0, 0],
    dpcEn: $('dpc').checked, dpcThr: Number($('dpcThr').value),
    awbEn: $('awb').checked,
    gain: [Number($('gainR').value), Number($('gainG').value), Number($('gainB').value)],
    ccmEn: $('ccm').checked, ccm: tune.ccm,
    gammaEn: $('gamma').checked, cscEn: $('csc').checked,
  });
}

function framesFor(cfg) { return Array(cfg.awbEn ? AWB_PASSES : 1).fill(state.raw); }

function showSliders() {
  for (const id of ['gainR', 'gainG', 'gainB']) $(`${id}v`).textContent = (Number($(id).value) / 256).toFixed(2);
  $('dpcThrv').textContent = $('dpcThr').value;
}

function updateModel() {
  showSliders();
  if (!state.raw) return;
  const cfg = currentConfig();
  const model = new IspModel(cfg);
  state.expected = framesFor(cfg).map((f) => model.process(f));
  drawRgb($('cModel'), state.expected.at(-1), cfg.width, cfg.height);
  $('modelInfo').textContent = cfg.awbEn
    ? `AWB gains R ${(model.gainReg[0] / 256).toFixed(2)} B ${(model.gainReg[1] / 256).toFixed(2)}` : '';
}

function preset(tuned) {
  const t = sensorTuning();
  for (const id of ['blc', 'dpc', 'ccm', 'gamma']) $(id).checked = tuned;
  $('awb').checked = false; $('csc').checked = false;
  $('gainR').value = tuned ? t.gain[0] : 256;
  $('gainG').value = 256;
  $('gainB').value = tuned ? t.gain[2] : 256;
  clearBoard();
  updateModel();
}

// -------------------------------------------------------------------- board
function setStatus(text, error = false) {
  $('status').textContent = text;
  $('status').classList.toggle('error', error);
}

function clearBoard() {
  const c = $('cBoard');
  c.width = state.width; c.height = state.height;
  $('boardInfo').textContent = '';
  $('boardInfo').className = 'badge';
}

function refreshButtons() {
  $('connectSerial').disabled = state.busy || !SerialTransport.supported;
  $('connectUsb').disabled = state.busy || !FtdiTransport.supported;
  $('connectSim').disabled = state.busy;
  $('run').disabled = state.busy || !state.link;
}

async function connect(Transport) {
  state.busy = true; refreshButtons();
  try {
    if (state.link) { await state.link.t.close(); state.link = null; }
    const t = new Transport();
    await t.open(Number($('baud').value));
    const link = new IspLink(t);
    try {
      const version = await link.identify();
      state.link = link;
      setStatus(`Connected through ${t.name}. ISP version ${(version >> 8)}.${String(version & 255).padStart(2, '0')}.`);
    } catch (e) { await t.close(); throw e; }
  } catch (e) {
    setStatus(e.name === 'NotFoundError' ? 'No device chosen.' : `Could not connect: ${e.message}`, true);
  }
  state.busy = false; refreshButtons();
}

async function run() {
  const cfg = currentConfig();
  const frames = framesFor(cfg);
  const expected = state.expected;
  state.busy = true; refreshButtons();
  $('progress').hidden = false; $('progress').value = 0;
  setStatus(`Sending ${frames.length} frame(s)…`);
  const t0 = performance.now();
  try {
    const res = await state.link.process(cfg, frames, (p) => { $('progress').value = p; });
    const secs = (performance.now() - t0) / 1000;
    drawRgb($('cBoard'), res.frames.at(-1), cfg.width, cfg.height);
    let diff = 0;
    res.frames.forEach((f, i) => { for (let k = 0; k < f.length; k++) diff += f[k] !== expected[i][k]; });
    const info = $('boardInfo');
    info.textContent = diff ? `${diff} bytes differ from the model` : 'matches the model exactly';
    info.className = `badge ${diff ? 'bad' : 'ok'}`;
    const total = res.frames.length * cfg.width * cfg.height * 3;
    setStatus(`Done in ${secs.toFixed(1)} s (${Math.round(total / secs / 1000)} kB/s).`
      + (cfg.awbEn ? ` AWB gains R ${(res.awbGain[0] / 256).toFixed(2)} B ${(res.awbGain[1] / 256).toFixed(2)}.` : '')
      + (res.overflow ? ' The board reported a transmit overflow.' : ''), res.overflow);
  } catch (e) {
    setStatus(`Failed: ${e.message}`, true);
  }
  $('progress').hidden = true;
  state.busy = false; refreshButtons();
}

// ------------------------------------------------------------------- wiring
$('file').addEventListener('change', async (e) => {
  const f = e.target.files[0];
  if (!f) return;
  try { state.source = await createImageBitmap(f); rebuildRaw(); }
  catch { setStatus('That file could not be read as a picture.', true); }
});
for (const id of ['size', 'bayer']) $(id).addEventListener('change', rebuildRaw);
for (const id of ['blc', 'dpc', 'ccm', 'gamma', 'awb', 'csc'])
  $(id).addEventListener('change', () => { clearBoard(); updateModel(); });
let sliderFrame = 0;
for (const id of ['gainR', 'gainG', 'gainB', 'dpcThr'])
  $(id).addEventListener('input', () => {      // follow the slider, at most once per repaint
    showSliders();
    cancelAnimationFrame(sliderFrame);
    sliderFrame = requestAnimationFrame(() => { clearBoard(); updateModel(); });
  });
$('presetTuned').addEventListener('click', () => preset(true));
$('presetNeutral').addEventListener('click', () => preset(false));
$('connectSerial').addEventListener('click', () => connect(SerialTransport));
$('connectUsb').addEventListener('click', () => connect(FtdiTransport));
$('connectSim').addEventListener('click', () => connect(SimTransport));
$('run').addEventListener('click', run);

if (!SerialTransport.supported) $('connectSerial').title = 'Web Serial needs Chrome or Edge on a computer';
if (!FtdiTransport.supported) $('connectUsb').title = 'WebUSB needs Chrome';
refreshButtons();
rebuildRaw();
