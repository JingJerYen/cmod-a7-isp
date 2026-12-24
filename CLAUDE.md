# cmod-a7-isp

Open-source image signal processor in Verilog for the Digilent Cmod A7.
Start with README.md; registers are in docs/registers.md.

- `rtl/` is the product. Every stage has a bit-exact twin in
  `model/isp_model.py`; change both together and keep `make test` green.
- `make test` (Icarus + numpy) runs the core and board-level regressions in
  under a minute. `make test-gate` repeats them on Yosys netlists (~15 min).
  `--sim xsim` on either script in `tb/` uses Vivado's simulator instead
  (the only option on a Windows PC without Icarus); add
  `--gate build/vivado/top_funcsim.v` for Vivado's netlist.
- Open-source bitstream flow: `boards/cmod_a7/Makefile`. Keep `-nosrl`
  (Yosys 0.33 drops clock enables on inferred SRLs).
- Vivado flow: `boards/cmod_a7/build_vivado.tcl`, run with Vivado 2026.1
  (results in docs/toolchain-comparison.md). `program_vivado.tcl` and
  everything else that needs a board is still pending, see
  docs/vivado-handoff.md.
- Nothing has run on real hardware yet. Do not claim otherwise in docs until
  `host/isp_uart.py … --check` has passed on a board.
