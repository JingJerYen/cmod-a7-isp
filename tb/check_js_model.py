#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Checks web/isp-model.js against model/isp_model.py on random frames (needs Node.js)."""
import json
import os
import subprocess
import sys
import tempfile

import numpy as np

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT, "model"))
sys.path.insert(0, os.path.join(ROOT, "tb"))
from isp_model import IspConfig, IspModel, srgb_lut  # noqa: E402
from run_tests import rand_cfg  # noqa: E402

RUNNER = """
import { readFileSync } from 'node:fs';
import { IspModel, defaultConfig, srgbLut } from '%s';
const cases = JSON.parse(readFileSync(process.argv[2], 'utf8'));
const out = cases.map((c) => {
  const model = new IspModel(defaultConfig(c.cfg));
  const frames = c.frames.map((f) => Array.from(model.process(Int32Array.from(f))));
  return { frames, sums: model.sums, gain: model.gainReg };
});
console.log(JSON.stringify({ lut: Array.from(srgbLut()), out }));
"""


def js_cfg(c):
    return dict(width=c.width, height=c.height, bayer=c.bayer, blc=list(c.blc), dpcEn=c.dpc_en,
                dpcThr=c.dpc_thr, awbEn=c.awb_en, gain=list(c.gain), ccmEn=c.ccm_en,
                ccm=list(c.ccm), gammaEn=c.gamma_en, cscEn=c.csc_en)


def main():
    rng = np.random.default_rng(11)
    cases = []
    for i, (w, h) in enumerate([(32, 24), (17, 9), (4, 4), (40, 30), (64, 48), (24, 16), (16, 8)]):
        cfg = rand_cfg(rng, w, h, awb_en=bool(i % 2))
        scale = 1 if i != 6 else 64            # one dark sequence for the AWB hold-off
        frames = [rng.integers(0, 1024, (h, w)) // scale for _ in range(1 + 5 * (i % 2))]
        cases.append((cfg, frames))
    cases.append((IspConfig(width=16, height=12, awb_en=True, gain=(4000, 256, 70)),
                  [rng.integers(0, 1024, (12, 16)) for _ in range(8)]))

    with tempfile.TemporaryDirectory() as tmp:
        runner = os.path.join(tmp, "run.mjs")
        data = os.path.join(tmp, "cases.json")
        with open(runner, "w") as f:
            f.write(RUNNER % os.path.join(ROOT, "web", "isp-model.js"))
        with open(data, "w") as f:
            json.dump([dict(cfg=js_cfg(c), frames=[fr.reshape(-1).tolist() for fr in frs])
                       for c, frs in cases], f)
        res = json.loads(subprocess.run(["node", runner, data], check=True,
                                        capture_output=True, text=True).stdout)

    failed = 0
    if res["lut"] != srgb_lut().tolist():
        print("gamma table differs")
        failed += 1
    for i, ((cfg, frames), got) in enumerate(zip(cases, res["out"])):
        model = IspModel(cfg)
        exp = [model.process(f).reshape(-1).tolist() for f in frames]
        ok = (exp == got["frames"] and list(model.sums) == got["sums"]
              and list(model.awb_gain) == got["gain"])
        print("js_model_%d  %3dx%-3d %d frame(s) awb=%d  %s"
              % (i, cfg.width, cfg.height, len(frames), cfg.awb_en, "PASS" if ok else "FAIL"))
        failed += not ok
    print("\n%s" % ("ALL TESTS PASSED" if not failed else "%d TEST(S) FAILED" % failed))
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
