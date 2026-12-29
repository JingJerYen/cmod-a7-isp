# cmod-a7-isp

Open-source image signal processor in Verilog for the Digilent Cmod A7.
Start with README.md; registers are in docs/registers.md.

- `rtl/` is the product. Every stage has a bit-exact twin in
  `model/isp_model.py`; change both together and keep `make test` green.
- `web/` is a static viewer page. `web/isp-model.js` is a third copy of the
  model; `make test-web` (Node.js) checks it against the Python one.
- `android/` is a native app (`android/README.md`); its Kotlin copy of the model is tested against vectors from `android/tools/gen_vectors.py`.
- `make test` (Icarus + numpy) runs the core and board-level regressions in
  under a minute. `make test-gate` repeats them on Yosys netlists (~15 min).
- Open-source bitstream flow: `boards/cmod_a7/Makefile`. Keep `-nosrl`
  (Yosys 0.33 drops clock enables on inferred SRLs).
- Vivado flow: `boards/cmod_a7/build_vivado.tcl`, written blind. The pending
  local work is described in docs/vivado-handoff.md.
- Nothing has run on real hardware yet. Do not claim otherwise in docs until
  `host/isp_uart.py … --check` has passed on a board.
