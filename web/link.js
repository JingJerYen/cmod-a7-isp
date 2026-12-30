// SPDX-License-Identifier: MIT
// Talks to boards/cmod_a7 (see the protocol at the top of cmod_a7_uart_top.v).
// Three interchangeable transports:
//   SerialTransport  Web Serial   - desktop Chrome / Edge
//   FtdiTransport    WebUSB       - Chrome on Android (no kernel driver in the way)
//   SimTransport     no hardware  - the JavaScript model behind the same protocol
import { IspModel, ctrlWord, defaultConfig, srgbLut } from './isp-model.js';

export const REG = {
  ID: 0x00, VERSION: 0x01, CTRL: 0x02, WIDTH: 0x03, HEIGHT: 0x04,
  BLC_R: 0x05, BLC_GR: 0x06, BLC_GB: 0x07, BLC_B: 0x08, DPC_THR: 0x09,
  GAIN_R: 0x0a, GAIN_G: 0x0b, GAIN_B: 0x0c, CCM: 0x10,
  GAMMA_ADDR: 0x20, GAMMA_DATA: 0x21, STATUS: 0x30, AWB_R: 0x31, AWB_B: 0x32,
  SUM_R: 0x34, SUM_G: 0x36, SUM_B: 0x38, RESET: 0x3f,
};
export const ISP_ID = 0xa715;
export const flushPixels = (width) => 4 * width + 16;

// ------------------------------------------------------------------ encoding
export const encWrite = (addr, value) => [0x57, addr, value & 0xff, (value >> 8) & 0xff];
export const encRead = (addr) => [0x52, addr];

export function encConfig(cfg) {
  const w = [
    [REG.CTRL, ctrlWord(cfg)], [REG.WIDTH, cfg.width], [REG.HEIGHT, cfg.height],
    [REG.BLC_R, cfg.blc[0]], [REG.BLC_GR, cfg.blc[1]], [REG.BLC_GB, cfg.blc[2]], [REG.BLC_B, cfg.blc[3]],
    [REG.DPC_THR, cfg.dpcThr],
    [REG.GAIN_R, cfg.gain[0]], [REG.GAIN_G, cfg.gain[1]], [REG.GAIN_B, cfg.gain[2]],
    ...cfg.ccm.map((c, i) => [REG.CCM + i, c & 0xfff]),
  ];
  return Uint8Array.from(w.flatMap(([a, v]) => encWrite(a, v)));
}

/** 'F' command: the frames back to back, then padding that flushes the last one. */
export function encFrames(frames, width) {
  const n = frames.reduce((s, f) => s + f.length, 0) + flushPixels(width);
  const out = new Uint8Array(4 + 3 * n);
  out.set([0x46, n & 0xff, (n >> 8) & 0xff, (n >> 16) & 0xff]);
  let o = 4;
  for (const f of frames)
    for (let i = 0; i < f.length; i++, o += 3) {
      out[o] = f[i] & 0xff;
      out[o + 1] = (f[i] >> 8) & 0x03;
      out[o + 2] = i === 0 ? 1 : 0;             // start of frame
    }
  return out;
}

// --------------------------------------------------------------- byte queue
class ByteQueue {
  constructor() { this.chunks = []; this.size = 0; this.waiter = null; this.error = null; }

  push(bytes) {
    if (!bytes.length) return;
    this.chunks.push(bytes);
    this.size += bytes.length;
    if (this.waiter) { this.waiter(); this.waiter = null; }
  }

  fail(err) { this.error = err; if (this.waiter) { this.waiter(); this.waiter = null; } }

  clear() { this.chunks = []; this.size = 0; }

  /** Up to `max` bytes; waits at most `timeoutMs` for the first one. */
  async read(max, timeoutMs) {
    if (!this.size && !this.error) {
      let timer;
      await new Promise((resolve) => {
        this.waiter = resolve;
        timer = setTimeout(resolve, timeoutMs);
      });
      clearTimeout(timer);
      this.waiter = null;
    }
    if (!this.size && this.error) throw this.error;
    const out = new Uint8Array(Math.min(max, this.size));
    let o = 0;
    while (o < out.length) {
      const c = this.chunks[0];
      const take = Math.min(c.length, out.length - o);
      out.set(c.subarray(0, take), o);
      o += take;
      if (take === c.length) this.chunks.shift(); else this.chunks[0] = c.subarray(take);
    }
    this.size -= out.length;
    return out;
  }
}

// The board returns bytes as fast as they can arrive, so one stop bit is enough.
// The 1 Mbaud bitstreams built before it could do that needed 123 clocks to
// return a byte and 120 to receive one; frames of more than about 28000 pixels
// (320x240, say) then overran the 2 KB FIFO and bytes got lost. A second stop
// bit slows the host down to 132 clocks per byte.
export const stopBits = (baud) => (baud <= 1e6 ? 2 : 1);

// ---------------------------------------------------------------- Web Serial
export class SerialTransport {
  static get supported() { return typeof navigator !== 'undefined' && 'serial' in navigator; }
  name = 'USB serial port';

  async open(baud) {
    this.port = await navigator.serial.requestPort();
    await this.port.open({ baudRate: baud, stopBits: stopBits(baud), bufferSize: 1 << 20 });
    this.queue = new ByteQueue();
    this.writer = this.port.writable.getWriter();
    this.reader = this.port.readable.getReader();
    this.pump = (async () => {
      try {
        for (;;) {
          const { value, done } = await this.reader.read();
          if (done) break;
          this.queue.push(value);
        }
      } catch (e) { this.queue.fail(e); }
    })();
  }

  write(bytes) { return this.writer.write(bytes); }
  read(max, timeoutMs) { return this.queue.read(max, timeoutMs); }
  drain() { this.queue.clear(); }

  async close() {
    try { await this.reader.cancel(); await this.pump; this.reader.releaseLock(); } catch { /* closing */ }
    try { this.writer.releaseLock(); await this.port.close(); } catch { /* closing */ }
  }
}

// ------------------------------------------------------------- WebUSB + FTDI
const FTDI_VID = 0x0403;
const SIO = { RESET: 0, SET_FLOW: 2, SET_BAUD: 3, SET_DATA: 4, SET_LATENCY: 9 };

/** Baud rate divisor as the Linux ftdi_sio driver computes it. */
export function ftdiDivisor(baud, hiSpeedChip) {
  const frac = [0, 3, 2, 4, 1, 5, 6, 7];
  const base = hiSpeedChip ? 120e6 / 10 : 48e6 / 16;
  const d3 = Math.round((8 * base) / baud);
  let div = (d3 >> 3) | (frac[d3 & 7] << 14);
  if (div === 1) div = 0; else if (div === 0x4001) div = 1;
  return hiSpeedChip ? div | 0x20000 : div;
}

export class FtdiTransport {
  static get supported() { return typeof navigator !== 'undefined' && 'usb' in navigator; }
  name = 'USB (FTDI)';

  async open(baud) {
    const dev = await navigator.usb.requestDevice({ filters: [{ vendorId: FTDI_VID }] });
    this.dev = dev;
    await dev.open();
    if (!dev.configuration) await dev.selectConfiguration(1);
    const ifaces = dev.configuration.interfaces;
    // On the Cmod A7 channel A is JTAG and channel B (the last interface) is the UART.
    const iface = ifaces[ifaces.length - 1];
    await dev.claimInterface(iface.interfaceNumber);
    const eps = iface.alternate.endpoints;
    this.epIn = eps.find((e) => e.direction === 'in');
    this.epOut = eps.find((e) => e.direction === 'out');
    const multi = ifaces.length > 1;
    this.port = multi ? iface.interfaceNumber + 1 : 0;
    const hiSpeed = dev.deviceVersionMajor >= 7;         // FT2232H, FT4232H, FT232H
    const div = ftdiDivisor(baud, hiSpeed);
    await this.ctrl(SIO.RESET, 0);
    await this.ctrl(SIO.SET_BAUD, div & 0xffff, multi ? ((div >> 16) << 8) | this.port : div >> 16);
    // 8 data bits, no parity; bits 12:11 are 0 for one stop bit and 2 for two
    await this.ctrl(SIO.SET_DATA, 0x0008 | (stopBits(baud) === 2 ? 2 << 11 : 0));
    await this.ctrl(SIO.SET_FLOW, 0);
    await this.ctrl(SIO.SET_LATENCY, 4);
    await this.ctrl(SIO.RESET, 1);                       // purge RX
    await this.ctrl(SIO.RESET, 2);                       // purge TX
    this.queue = new ByteQueue();
    this.closed = false;
    this.pump = this.readLoop();
  }

  ctrl(request, value, index = this.port) {
    return this.dev.controlTransferOut(
      { requestType: 'vendor', recipient: 'device', request, value, index });
  }

  // Several IN transfers stay queued at all times: the UART has no flow
  // control, so the chip's 4 kB buffer must never wait for JavaScript.
  async readLoop() {
    const packet = this.epIn.packetSize;
    const pending = [];
    const issue = () => pending.push(this.dev.transferIn(this.epIn.endpointNumber, packet * 16));
    for (let i = 0; i < 16; i++) issue();                // 128 kB, 0.1 s at 12 Mbaud
    while (!this.closed) {
      let res;
      try { res = await pending.shift(); } catch (e) { if (!this.closed) this.queue.fail(e); return; }
      issue();
      if (res.status === 'stall') { await this.dev.clearHalt('in', this.epIn.endpointNumber); continue; }
      const d = new Uint8Array(res.data.buffer, res.data.byteOffset, res.data.byteLength);
      for (let off = 0; off < d.length; off += packet)   // each packet starts with 2 status bytes
        this.queue.push(d.slice(off + 2, Math.min(off + packet, d.length)));
    }
  }

  async write(bytes) {
    for (let o = 0; o < bytes.length; o += 4096)
      await this.dev.transferOut(this.epOut.endpointNumber, bytes.subarray(o, o + 4096));
  }

  read(max, timeoutMs) { return this.queue.read(max, timeoutMs); }
  drain() { this.queue.clear(); }

  async close() {
    this.closed = true;
    try { await this.dev.close(); } catch { /* closing */ }
  }
}

// ----------------------------------------------------------------- simulator
export class SimTransport {
  static get supported() { return true; }
  name = 'simulator';

  async open() {
    this.queue = new ByteQueue();
    this.rx = new Uint8Array(0);
    this.regs = new Map([[REG.ID, ISP_ID], [REG.VERSION, 0x0100], [REG.CTRL, 0x34],
                         [REG.WIDTH, 640], [REG.HEIGHT, 480], [REG.DPC_THR, 48],
                         [REG.GAIN_R, 256], [REG.GAIN_G, 256], [REG.GAIN_B, 256],
                         [REG.CCM, 256], [REG.CCM + 4, 256], [REG.CCM + 8, 256]]);
    this.lut = srgbLut();
    this.model = null;
  }

  reg(a) { return this.regs.get(a) ?? 0; }

  config() {
    const c = this.reg(REG.CTRL);
    const s12 = (v) => ((v & 0xfff) ^ 0x800) - 0x800;
    return defaultConfig({
      width: this.reg(REG.WIDTH), height: this.reg(REG.HEIGHT), bayer: c & 3,
      dpcEn: !!(c & 4), awbEn: !!(c & 8), ccmEn: !!(c & 16), gammaEn: !!(c & 32), cscEn: !!(c & 64),
      blc: [0, 1, 2, 3].map((i) => this.reg(REG.BLC_R + i)), dpcThr: this.reg(REG.DPC_THR),
      gain: [0, 1, 2].map((i) => this.reg(REG.GAIN_R + i)),
      ccm: Array.from({ length: 9 }, (_, i) => s12(this.reg(REG.CCM + i))),
    });
  }

  async write(bytes) {
    const joined = new Uint8Array(this.rx.length + bytes.length);
    joined.set(this.rx);
    joined.set(bytes, this.rx.length);
    let rx = joined;
    for (;;) {
      if (rx[0] === 0x57 && rx.length >= 4) {                    // W
        const addr = rx[1], value = rx[2] | (rx[3] << 8);
        if (addr === REG.GAMMA_DATA) {
          const a = this.reg(REG.GAMMA_ADDR);
          this.lut[a] = value & 0xff;
          this.regs.set(REG.GAMMA_ADDR, (a + 1) & 0x3ff);
        } else if (addr === REG.RESET) {
          this.model = null;
        } else {
          this.regs.set(addr, value);
        }
        rx = rx.subarray(4);
      } else if (rx[0] === 0x52 && rx.length >= 2) {             // R
        const v = this.reg(rx[1]);
        this.queue.push(Uint8Array.of(v & 0xff, v >> 8));
        rx = rx.subarray(2);
      } else if (rx[0] === 0x46 && rx.length >= 4) {             // F
        const n = rx[1] | (rx[2] << 8) | (rx[3] << 16);
        if (rx.length < 4 + 3 * n) break;
        await this.stream(rx.subarray(4, 4 + 3 * n), n);
        rx = rx.subarray(4 + 3 * n);
      } else if (rx.length && ![0x57, 0x52, 0x46].includes(rx[0])) {
        rx = rx.subarray(1);                                     // not a command: ignored
      } else {
        break;
      }
    }
    this.rx = rx.slice();
  }

  async stream(body, n) {
    const cfg = this.config();
    const size = cfg.width * cfg.height;
    if (!this.model) this.model = new IspModel(cfg, this.lut);
    this.model.cfg = cfg;
    for (let s = 0; s < n; s++) {
      if (!(body[3 * s + 2] & 1)) continue;
      // like the hardware, a frame only comes out once 4 lines + 4 pixels have followed it
      if (s + size + 4 * cfg.width + 4 > n) break;
      const raw = new Int32Array(size);
      for (let i = 0; i < size; i++) raw[i] = body[3 * (s + i)] | ((body[3 * (s + i) + 1] & 3) << 8);
      this.queue.push(this.model.process(raw));
      const [r, g, b] = this.model.sums;
      [[REG.SUM_R, r], [REG.SUM_G, g], [REG.SUM_B, b]].forEach(([a, v]) => {
        this.regs.set(a, v & 0xffff);
        this.regs.set(a + 1, Math.floor(v / 65536));
      });
      this.regs.set(REG.AWB_R, this.model.gainReg[0]);
      this.regs.set(REG.AWB_B, this.model.gainReg[1]);
      s += size - 1;
      await new Promise((r2) => setTimeout(r2, 0));              // let the page breathe
    }
  }

  read(max, timeoutMs) { return this.queue.read(max, timeoutMs); }
  drain() { this.queue.clear(); }
  async close() {}
}

// ---------------------------------------------------------------- high level
export class IspLink {
  constructor(transport) { this.t = transport; }

  async readExact(n, timeoutMs, onProgress) {
    const out = new Uint8Array(n);
    let got = 0;
    while (got < n) {
      const d = await this.t.read(n - got, timeoutMs);
      if (!d.length) throw new Error(`timeout: received ${got} of ${n} bytes`);
      out.set(d, got);
      got += d.length;
      if (onProgress) onProgress(got / n);
    }
    return out;
  }

  async writeReg(addr, value) { await this.t.write(Uint8Array.from(encWrite(addr, value))); }

  async readReg(addr) {
    await this.t.write(Uint8Array.from(encRead(addr)));
    const d = await this.readExact(2, 1000);
    return d[0] | (d[1] << 8);
  }

  /** Throws unless an ISP answers. Returns its version. */
  async identify() {
    this.t.drain();
    let id;
    try { id = await this.readReg(REG.ID); } catch { throw new Error('no answer from the board (does the baud rate match the bitstream?)'); }
    if (id !== ISP_ID) throw new Error(`unexpected ID 0x${id.toString(16)}`);
    return this.readReg(REG.VERSION);
  }

  /** Runs frames (arrays of width*height samples) through the board. */
  async process(cfg, frames, onProgress) {
    this.t.drain();
    await this.t.write(encConfig(cfg));
    await this.writeReg(REG.RESET, 1);
    const size = cfg.width * cfg.height * 3;
    const writing = this.t.write(encFrames(frames, cfg.width));
    writing.catch(() => {});                    // reported through the read below
    const data = await this.readExact(size * frames.length, 3000, onProgress);
    await writing;
    const status = await this.readReg(REG.STATUS);
    return {
      frames: frames.map((_, i) => data.subarray(i * size, (i + 1) * size)),
      overflow: !!(status & 1),
      awbGain: [await this.readReg(REG.AWB_R), await this.readReg(REG.AWB_B)],
    };
  }
}
