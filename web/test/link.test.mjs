// SPDX-License-Identifier: MIT
// node --test web/test/link.test.mjs
import assert from 'node:assert/strict';
import test from 'node:test';
import { IspModel, defaultConfig } from '../isp-model.js';
import {
  FtdiTransport, IspLink, SerialTransport, SimTransport, encFrames, flushPixels, ftdiDivisor,
} from '../link.js';

const pattern = (n, k) => Uint16Array.from({ length: n }, (_, i) => (i * k) % 1024);

test('FTDI baud rate divisors match the Linux ftdi_sio driver', () => {
  assert.equal(ftdiDivisor(1e6, true), 0x2000c);       // FT2232H: 12 MHz / 12
  assert.equal(ftdiDivisor(3e6, true), 0x20004);
  assert.equal(ftdiDivisor(12e6, true), 0x20000);
  assert.equal(ftdiDivisor(115200, true), 0x2c068);
  assert.equal(ftdiDivisor(115200, false), 0x1a);      // FT232R: 3 MHz / 26
  assert.equal(ftdiDivisor(2e6, false), 1);
  assert.equal(ftdiDivisor(3e6, false), 0);
});

// With one stop bit the host outruns the board and large frames lose bytes.
function withNavigator(value, fn) {
  const old = Object.getOwnPropertyDescriptor(globalThis, 'navigator');
  Object.defineProperty(globalThis, 'navigator', { value, configurable: true });
  return fn().finally(() => {
    if (old) Object.defineProperty(globalThis, 'navigator', old); else delete globalThis.navigator;
  });
}

test('Web Serial opens the port with two stop bits', async () => {
  let options;
  const port = {
    open: async (o) => { options = o; },
    writable: { getWriter: () => ({}) },
    readable: { getReader: () => ({ read: async () => ({ done: true }) }) },
  };
  await withNavigator({ serial: { requestPort: async () => port } },
    () => new SerialTransport().open(1e6));
  assert.equal(options.baudRate, 1e6);
  assert.equal(options.stopBits, 2);
});

test('WebUSB sets the FTDI chip to 8 data bits and two stop bits', async () => {
  const setData = [];
  const iface = (interfaceNumber) => ({ interfaceNumber, alternate: { endpoints: [
    { direction: 'in', endpointNumber: 1, packetSize: 512 }, { direction: 'out', endpointNumber: 2 }] } });
  const dev = {
    deviceVersionMajor: 7,
    configuration: { interfaces: [iface(0), iface(1)] },
    open: async () => {}, claimInterface: async () => {},
    transferIn: () => new Promise(() => {}),
    controlTransferOut: async ({ request, value, index }) => {
      if (request === 4) setData.push([value, index]);
    },
  };
  await withNavigator({ usb: { requestDevice: async () => dev } },
    () => new FtdiTransport().open(1e6));
  assert.deepEqual(setData, [[0x1008, 2]]);            // stop bits in bits 12:11, channel B
});

test('frame command layout', () => {
  const b = encFrames([Uint16Array.of(0x3ff, 0x155)], 2);
  const n = 2 + flushPixels(2);
  assert.deepEqual([...b.subarray(0, 10)], [0x46, n, 0, 0, 0xff, 0x03, 1, 0x55, 0x01, 0]);
  assert.equal(b.length, 4 + 3 * n);
});

test('a run through the simulated board equals the model', async () => {
  const t = new SimTransport();
  await t.open();
  const link = new IspLink(t);
  await t.write(Uint8Array.of(0x00, 0xff));            // garbage before a command is ignored
  assert.equal(await link.identify(), 0x0100);
  const cfg = defaultConfig({
    width: 24, height: 16, bayer: 2, awbEn: true, blc: [8, 8, 8, 8],
    ccm: [420, -120, -44, -70, 400, -74, -20, -160, 436],
  });
  const frames = [pattern(384, 7919), pattern(384, 104729), pattern(384, 7919), pattern(384, 31)];
  const res = await link.process(cfg, frames);
  const model = new IspModel(cfg);
  frames.forEach((f, i) => assert.deepEqual(res.frames[i], model.process(f), `frame ${i}`));
  assert.deepEqual(res.awbGain, model.gainReg);
  assert.equal(res.overflow, false);
});

test('a second run starts from a clean state', async () => {
  const t = new SimTransport();
  await t.open();
  const link = new IspLink(t);
  const cfg = defaultConfig({ width: 16, height: 8, awbEn: true });
  const frames = [pattern(128, 13), pattern(128, 17)];
  const first = await link.process(cfg, frames);
  const second = await link.process(cfg, frames);
  assert.deepEqual(second.frames, first.frames);
});

test('a silent board is reported, not waited for', async () => {
  const dead = { write: async () => {}, read: async () => new Uint8Array(0), drain() {} };
  await assert.rejects(new IspLink(dead).identify(), /no answer/);
});
