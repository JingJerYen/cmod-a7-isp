#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Host side of the Cmod A7 UART demo (boards/cmod_a7).

    host/isp_uart.py -p /dev/ttyUSB1 info
    host/isp_uart.py -p /dev/ttyUSB1 process shot.png -o out.png --bayer RGGB
    host/isp_uart.py -p /dev/ttyUSB1 process photo.jpg --from-rgb -o out.png --check

`process` accepts a Bayer mosaic (16-bit PNG/TIFF or .npy, values 0..1023) or,
with --from-rgb, any ordinary picture that is turned into a synthetic RAW
frame first. --check runs the same frame through the bit-exact Python model
and reports whether the FPGA returned exactly the same bytes.
"""
import argparse
import os
import sys
import threading

import numpy as np

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "model"))
from isp_model import BAYER, IspConfig, IspModel  # noqa: E402

REG = dict(ID=0x00, VERSION=0x01, CTRL=0x02, WIDTH=0x03, HEIGHT=0x04,
           BLC_R=0x05, BLC_GR=0x06, BLC_GB=0x07, BLC_B=0x08, DPC_THR=0x09,
           GAIN_R=0x0A, GAIN_G=0x0B, GAIN_B=0x0C, CCM=0x10,
           GAMMA_ADDR=0x20, GAMMA_DATA=0x21, STATUS=0x30, AWB_R=0x31, AWB_B=0x32,
           SUM_R=0x34, SUM_G=0x36, SUM_B=0x38, RESET=0x3F)
ISP_ID = 0xA715


def flush_pixels(width):
    """Padding that pushes the tail of the last frame out (4 lines + 8 pixels needed)."""
    return 4 * width + 16


# ----------------------------------------------------------- protocol encoding
def enc_write(addr, value):
    return bytes([ord("W"), addr, value & 0xFF, (value >> 8) & 0xFF])


def enc_read(addr):
    return bytes([ord("R"), addr])


def enc_config(cfg, write_gamma=False):
    b = b"".join(enc_write(a, v) for a, v in [
        (REG["CTRL"], cfg.ctrl), (REG["WIDTH"], cfg.width), (REG["HEIGHT"], cfg.height),
        (REG["BLC_R"], cfg.blc[0]), (REG["BLC_GR"], cfg.blc[1]),
        (REG["BLC_GB"], cfg.blc[2]), (REG["BLC_B"], cfg.blc[3]),
        (REG["DPC_THR"], cfg.dpc_thr),
        (REG["GAIN_R"], cfg.gain[0]), (REG["GAIN_G"], cfg.gain[1]), (REG["GAIN_B"], cfg.gain[2])])
    b += b"".join(enc_write(REG["CCM"] + i, c & 0xFFF) for i, c in enumerate(cfg.ccm))
    if write_gamma:
        b += enc_write(REG["GAMMA_ADDR"], 0)
        b += b"".join(enc_write(REG["GAMMA_DATA"], int(v)) for v in cfg.gamma_lut)
    return b


def enc_frames(frames, width):
    """'F' command carrying the given frames back to back plus flush padding."""
    px = []
    for f in frames:
        flat = np.asarray(f, dtype=np.uint32).reshape(-1)
        pkt = np.zeros((flat.size, 3), dtype=np.uint8)
        pkt[:, 0] = flat & 0xFF
        pkt[:, 1] = (flat >> 8) & 0x03
        pkt[0, 2] = 1                                   # start of frame
        px.append(pkt)
    px.append(np.zeros((flush_pixels(width), 3), dtype=np.uint8))
    body = np.concatenate(px)
    n = len(body)
    return bytes([ord("F"), n & 0xFF, (n >> 8) & 0xFF, (n >> 16) & 0xFF]) + body.tobytes()


# ------------------------------------------------------------------ serial link
class IspLink:
    def __init__(self, port, baud=1_000_000, timeout=2.0):
        import serial                                   # pyserial
        # Two stop bits are required. The board needs 123 clocks to return a byte
        # but only 120 to receive one with a single stop bit; frames of more than
        # about 28000 pixels (320x240, say) then overrun its 2 KB FIFO and bytes
        # get lost. The second stop bit slows the host down to 132 clocks.
        self.ser = serial.Serial(port, baud, stopbits=serial.STOPBITS_TWO, timeout=timeout)
        self.ser.reset_input_buffer()

    def close(self):
        self.ser.close()

    def write_reg(self, addr, value):
        self.ser.write(enc_write(addr, value))

    def read_reg(self, addr):
        self.ser.write(enc_read(addr))
        d = self.ser.read(2)
        if len(d) != 2:
            raise IOError("no answer from the FPGA (wrong port, or bitstream not loaded?)")
        return d[0] | d[1] << 8

    def read_reg32(self, addr):
        return self.read_reg(addr) | self.read_reg(addr + 1) << 16

    def configure(self, cfg, write_gamma=False):
        self.ser.write(enc_config(cfg, write_gamma))
        self.ser.flush()

    def process(self, cfg, frames):
        """Send frames (list of HxW arrays), return list of HxWx3 uint8 arrays."""
        want = cfg.width * cfg.height * 3 * len(frames)
        got = bytearray()

        def reader():
            while len(got) < want:
                d = self.ser.read(min(4096, want - len(got)))
                if not d:
                    break
                got.extend(d)

        t = threading.Thread(target=reader)
        t.start()
        self.ser.write(enc_frames(frames, cfg.width))
        self.ser.flush()
        t.join()
        if len(got) != want:
            raise IOError("received %d of %d bytes" % (len(got), want))
        out = np.frombuffer(bytes(got), dtype=np.uint8)
        return list(out.reshape(len(frames), cfg.height, cfg.width, 3))


# ------------------------------------------------------------------------- CLI
def load_raw(path, args):
    from PIL import Image
    sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "tools"))
    if args.from_rgb:
        from make_raw import rgb_to_raw
        rgb = np.asarray(Image.open(path).convert("RGB"))
        return rgb_to_raw(rgb, bayer=BAYER[args.bayer])["raw"]
    if path.endswith(".npy"):
        return np.load(path)
    return np.asarray(Image.open(path))


def main():
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("-p", "--port", required=True, help="serial port, e.g. /dev/ttyUSB1 or COM5")
    ap.add_argument("-b", "--baud", type=int, default=1_000_000)
    sub = ap.add_subparsers(dest="cmd", required=True)
    sub.add_parser("info", help="read ID, version and status")
    pp = sub.add_parser("process", help="run one frame through the FPGA")
    pp.add_argument("input")
    pp.add_argument("-o", "--output", default="out.png")
    pp.add_argument("--bayer", default="RGGB", choices=sorted(BAYER))
    pp.add_argument("--from-rgb", action="store_true",
                    help="input is an ordinary picture; synthesise a RAW frame from it")
    pp.add_argument("--blc", type=int, nargs=4, default=None, metavar=("R", "GR", "GB", "B"))
    pp.add_argument("--gain", type=float, nargs=3, default=None, metavar=("R", "G", "B"))
    pp.add_argument("--ccm", type=float, nargs=9, default=None)
    pp.add_argument("--dpc-thr", type=int, default=48)
    pp.add_argument("--no-dpc", action="store_true")
    pp.add_argument("--awb", type=int, default=0, metavar="N",
                    help="let the AWB loop run on the frame N times before the final pass")
    pp.add_argument("--check", action="store_true", help="compare with the Python model")
    args = ap.parse_args()

    link = IspLink(args.port, args.baud)
    ident = link.read_reg(REG["ID"])
    if ident != ISP_ID:
        sys.exit("unexpected ID 0x%04x (expected 0x%04x)" % (ident, ISP_ID))
    if args.cmd == "info":
        print("ISP id 0x%04x, version 0x%04x, status 0x%04x, frame %dx%d"
              % (ident, link.read_reg(REG["VERSION"]), link.read_reg(REG["STATUS"]),
                 link.read_reg(REG["WIDTH"]), link.read_reg(REG["HEIGHT"])))
        return

    from PIL import Image
    raw = load_raw(args.input, args)
    h, w = raw.shape
    cfg = IspConfig(width=w, height=h, bayer=BAYER[args.bayer],
                    dpc_en=not args.no_dpc, dpc_thr=args.dpc_thr, awb_en=args.awb > 0)
    if args.from_rgb and args.blc is None:
        cfg.blc = (64, 64, 64, 64)                      # what make_raw.py adds
    if args.blc:
        cfg.blc = tuple(args.blc)
    if args.gain:
        cfg.gain = tuple(int(round(g * 256)) for g in args.gain)
    if args.ccm:
        cfg.ccm = tuple(int(round(c * 256)) for c in args.ccm)

    link.configure(cfg)
    link.write_reg(REG["RESET"], 1)
    frames = [raw] * (args.awb + 1)
    out = link.process(cfg, frames)
    Image.fromarray(out[-1]).save(args.output)
    status = link.read_reg(REG["STATUS"])
    print("wrote %s (%dx%d), AWB gains R %.3f B %.3f%s"
          % (args.output, w, h, link.read_reg(REG["AWB_R"]) / 256,
             link.read_reg(REG["AWB_B"]) / 256, ", TX OVERFLOW" if status & 1 else ""))
    if args.check:
        model = IspModel(cfg)
        ref = [model.process(f) for f in frames]
        same = all(np.array_equal(a, b) for a, b in zip(out, ref))
        print("model check: %s" % ("bit-exact match" if same else "MISMATCH"))
        sys.exit(0 if same else 1)


if __name__ == "__main__":
    main()
