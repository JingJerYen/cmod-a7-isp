#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Board-level regression: drives boards/cmod_a7 through its UART pins with the
byte streams host/isp_uart.py would send and checks every returned byte against
the model. Run at nominal baud and with the host 2.5 % fast and slow, with a
return FIFO so small that any pause between returned bytes or any lost byte
shows, and with the 12 MHz / 3 Mbaud variant that has no MMCM."""
import argparse
import os
import subprocess
import sys

import numpy as np

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT, "model"))
sys.path.insert(0, os.path.join(ROOT, "host"))
sys.path.insert(0, os.path.join(ROOT, "tb"))
import isp_uart as host  # noqa: E402
from isp_model import IspConfig, IspModel  # noqa: E402
from run_tests import RTL, cells_without_ramb18, img_scene, mosaic  # noqa: E402

BUILD = os.path.join(ROOT, "build", "sim")
BOARD = os.path.join(ROOT, "boards", "cmod_a7", "rtl")


def words(data):
    return ["%04x" % b for b in data]


def pause(n):
    return ["1%03x" % n]


def run(name, bit_ps, gate=False, vvp="tb_cmod_a7_uart.vvp", overflow=False):
    """Returns None or an error message. `overflow` says that the FIFO is expected to
    overflow, which has to lose bytes and to show in the STATUS register."""
    rng = np.random.default_rng(7)
    cfg = IspConfig(width=24, height=16, bayer=3, blc=(12, 12, 12, 12), dpc_thr=30,
                    gain=(450, 256, 390), ccm=(420, -120, -44, -70, 400, -74, -20, -160, 436))
    scene, _ = img_scene(rng, cfg.height, cfg.width)
    frames = [mosaic(scene, cfg.bayer, rng, defects=6), rng.integers(0, 1024, (16, 24))]
    model = IspModel(cfg)
    expected = np.stack([model.process(f) for f in frames])

    stim = []
    stim += words(b"\x00zz")                                    # garbage is ignored
    if not gate:        # an unfinished command has to time out (too slow for gate level)
        stim += words(b"W\x03") + pause(80)
    stim += words(host.enc_read(host.REG["ID"]))
    stim += words(host.enc_read(host.REG["WIDTH"]))             # still the default: 24
    stim += words(host.enc_config(cfg))
    stim += words(host.enc_write(host.REG["RESET"], 1))
    stim += words(host.enc_frames(frames, cfg.width))
    stim += pause(40)
    for r in ("STATUS", "STATUS", "SUM_R", "SUM_G", "SUM_B"):
        stim += words(host.enc_read(host.REG[r]))
    stim += words(host.enc_read(host.REG["CCM"] + 1))
    stim.append("ffff")

    stim_file = os.path.join(BUILD, name + ".stim")
    out_file = os.path.join(BUILD, name + ".out")
    with open(stim_file, "w") as f:
        f.write("\n".join(stim) + "\n")
    res = subprocess.run(["vvp", "-n", os.path.join(BUILD, vvp),
                          "+stim=" + stim_file, "+out=" + out_file, "+bit_ps=%d" % bit_ps],
                         capture_output=True, text=True)
    if "TB_DONE overflow=0" not in res.stdout or "FRAMING" in res.stdout:
        return "simulation failed: " + res.stdout[-500:] + res.stderr[-500:]
    got = np.array([int(line, 16) for line in open(out_file)], dtype=np.int64)

    n = expected.size
    if overflow:
        if len(got) >= 4 + n + 12:
            return "no byte was lost, the test does not test anything"
        if list(got[-12:-8]) != [1, 0, 0, 0]:       # set, and cleared by the first read
            return "bytes were lost but STATUS reads %s" % got[-12:-8]
        return None
    if len(got) != 4 + n + 12:
        return "got %d bytes, expected %d" % (len(got), 4 + n + 12)
    head, pix, tail = got[:4], got[4:4 + n], got[4 + n:]
    le16 = lambda b: int(b[0]) | int(b[1]) << 8                 # noqa: E731
    if le16(head[0:2]) != host.ISP_ID or le16(head[2:4]) != (640 if gate else 24):
        return "register read-back wrong: %s" % head
    if not np.array_equal(pix.reshape(expected.shape), expected):
        return "%d pixel bytes differ from the model" % np.count_nonzero(
            pix.reshape(expected.shape) != expected)
    sums = model.sums
    exp_tail = [0, 0, 0, 0, sums[0] & 255, sums[0] >> 8 & 255, sums[1] & 255, sums[1] >> 8 & 255,
                sums[2] & 255, sums[2] >> 8 & 255, cfg.ccm[1] & 255, (cfg.ccm[1] >> 8) & 255]
    if list(tail) != exp_tail:
        return "status/statistics read-back wrong: %s vs %s" % (list(tail), exp_tail)
    return None


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--gate", metavar="NETLIST.v",
                    help="simulate a synthesised netlist (needs Yosys' Xilinx cell models)")
    ap.add_argument("--cells", default="/usr/share/yosys/xilinx/cells_sim.v")
    args = ap.parse_args()
    os.makedirs(BUILD, exist_ok=True)
    tb = [os.path.join(ROOT, "tb", f) for f in ("tb_cmod_a7_uart.v", "xilinx_clk_models.v")]
    if args.gate:
        subprocess.run(["iverilog", "-g2005", "-DGATE",
                        "-o", os.path.join(BUILD, "tb_cmod_a7_uart_gate.vvp"), args.gate]
                       + tb + cells_without_ramb18(args.cells), check=True)
        runs = (("uart_gate_level", 83_333, dict(gate=True, vvp="tb_cmod_a7_uart_gate.vvp")),)
    else:
        srcs = [os.path.join(ROOT, "rtl", m + ".v") for m in RTL]
        srcs += [os.path.join(BOARD, m + ".v") for m in
                 ("cmod_a7_uart_top", "clk_gen", "uart_rx", "uart_tx", "sync_fifo")]
        small, slow_clk = "tb_cmod_a7_uart_small.vvp", "tb_cmod_a7_uart_12mhz.vvp"
        for vvp, params in (("tb_cmod_a7_uart.vvp", {}), (small, dict(FIFO_AW=5)),
                            (slow_clk, dict(CLK_HZ=12_000_000, BAUD=3_000_000))):
            subprocess.run(["iverilog", "-g2005", "-I", os.path.join(ROOT, "rtl")]
                           + ["-Ptb_cmod_a7_uart.%s=%d" % kv for kv in params.items()]
                           + ["-s", "tb_cmod_a7_uart", "-o", os.path.join(BUILD, vvp)]
                           + tb + srcs, check=True)
        # 32 bytes of FIFO are enough only if bytes return without any pause: one
        # clock lost per byte would fill it after 1280 of the 2304 bytes
        runs = (("uart_nominal", 83_333, {}), ("uart_host_fast", 81_250, {}),
                ("uart_host_slow", 85_417, {}), ("uart_gapless", 83_333, dict(vvp=small)),
                ("uart_overflow", 81_250, dict(vvp=small, overflow=True)),
                ("uart_12mhz_3mbaud", 333_333, dict(vvp=slow_clk)))
    failed = 0
    for name, bit_ps, kw in runs:
        err = run(name, bit_ps, **kw)
        print("%-18s %s" % (name, "PASS" if err is None else "FAIL: " + err))
        failed += err is not None
    print("\n%s" % ("ALL TESTS PASSED" if not failed else "%d TEST(S) FAILED" % failed))
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
