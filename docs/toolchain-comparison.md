# Open-source flow vs. Vivado

Same RTL (`cmod_a7_uart_top`), same constraints, same part (XC7A35T-1CPG236).
The open-source column is measured; the Vivado column is filled in by running
`boards/cmod_a7/build_vivado.tcl` (see [vivado-handoff.md](vivado-handoff.md)).

## Results

| | Yosys 0.33 + nextpnr-xilinx `bc9b234` + prjxray `c9f02d8` | Vivado (version: _tbd_) |
|---|---|---|
| LUTs | 2875 (LUT2 735, LUT3 621, LUT4 299, LUT5 930, LUT6 290) | _tbd_ |
| Flip-flops | 2339 | _tbd_ |
| CARRY4 | 297 | _tbd_ |
| DSP48E1 | 19 | _tbd_ |
| Block RAM | 10 × RAMB18 | _tbd_ |
| Shift-register LUTs | 0 (`-nosrl`, see below) | _tbd_ |
| Fmax, 12 MHz constraint | 66 / 72 / 80 / 82 MHz (seeds 4, 1, 2, 3) | _tbd_ |
| Fmax, 100 MHz constraint | identical to the row above for every seed | _tbd_ |
| Run time: synthesis | 28 s | _tbd_ |
| Run time: place and route | 25 s | _tbd_ |
| Run time: bitstream | 17 s | _tbd_ |
| Netlist passes `tb/run_tests.py --gate` | yes, 17 / 17 | _tbd_ |
| Netlist passes `tb/run_uart_test.py --gate` | yes | _tbd_ |
| Board returns model-exact frames (`isp_uart.py … --check`) | not tested | _tbd_ |

Measured on a 4-core cloud VM. LUT counts are post-synthesis; nextpnr reports
4946 "SLICE_LUTX" because it counts LUT5 and LUT6 halves separately.

## What was observed with the open-source flow

* **A miscompilation.** Yosys 0.33's `xilinx_srl` pass converts a
  clock-enabled shift register of three or more stages into an `SRL16E` with
  `CE` tied high. Minimal reproduction:

  ```verilog
  module srl_test(input clk, input en, input d, output q);
      reg [2:0] sr;
      always @(posedge clk) if (en) sr <= {sr[1:0], d};
      assign q = sr[2];
  endmodule
  ```

  `yosys -p "read_verilog srl_test.v; synth_xilinx -top srl_test"` leaves `en`
  unconnected. Found by gate-level simulation; avoided with `-nosrl` and a
  `keep` attribute on the affected registers. Worth checking whether a newer
  Yosys still does this.
* **Timing is not constraint-driven in practice.** Tightening the clock from
  12 MHz to 100 MHz changes nothing; the result depends only on the seed, with
  a spread of 66 – 82 MHz. Fmax comes from nextpnr's own delay model.
* **Constraint coverage is small.** The XDC parser accepts pin locations, I/O
  standards and `create_clock`; `set_property … [current_design]` is ignored
  with a warning. No I/O timing, no false paths, no multicycle paths.
* **No simulation model for block RAM.** Yosys ships `RAMB18E1` as a black
  box, so `tb/ramb18e1_model.v` had to be written to simulate the netlist.
* **Constant multipliers go to DSP blocks.** The colour space converter's
  fixed coefficients take DSP48s (19 in total) where shift-and-add would do.
* **Device coverage.** The database has the XC7A35T but not the XC7A15T, so
  the smaller Cmod A7 cannot be built this way.
* **Speed and cost.** About 70 s from RTL to bitstream, no licence, no
  multi-gigabyte install; the tools built from source in a few minutes.

## Things to look at on the Vivado side

Utilisation per primitive, how many DSP48s it infers and for which
multipliers, whether it packs the window registers into SRLs correctly, Fmax
at both constraints (the handoff note explains how), run times, and anything
Vivado reports that the open flow cannot: DRC, I/O timing, power, hold slack.
