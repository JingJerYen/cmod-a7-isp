# Open-source flow vs. Vivado

Same RTL (`cmod_a7_uart_top`), same constraints, same part (XC7A35T-1CPG236).
Both columns are measured: the open-source one in a cloud container, the
Vivado one by running `boards/cmod_a7/build_vivado.tcl` on a Windows 11 laptop
(see [vivado-handoff.md](vivado-handoff.md)).

**The utilisation, timing, power and run time figures below belong to the 1 Mbaud
version of the design**, whose only clock was the board's 12 MHz oscillator.
Since then the UART link was sped up to 12 Mbaud and an MMCM makes 48 MHz for
the whole design; these figures have not been updated since. The netlists that
passed in Vivado's simulator are from the 1 Mbaud version too.

## Results

| | Yosys 0.33 + nextpnr-xilinx `bc9b234` + prjxray `c9f02d8` | Vivado 2026.1 (build 6511674, win64) |
|---|---|---|
| LUTs | 2875 (LUT2 735, LUT3 621, LUT4 299, LUT5 930, LUT6 290) | 2887 (LUT1 247, LUT2 352, LUT3 523, LUT4 477, LUT5 505, LUT6 783), packed into 2436 LUT sites = 11.7 % of the 35T |
| Flip-flops | 2339 | 2080 (FDRE 2041, FDSE 39) |
| CARRY4 | 297 | 364 |
| DSP48E1 | 19 | 20 (CCM 9, CSC 8, AWB 2, WB 1) |
| Block RAM | 10 × RAMB18 | 6 × RAMB18 + 2 × RAMB36 (5 tiles, the same capacity) |
| Shift-register LUTs | 0 (`-nosrl`, see below) | 0 (none to infer, see below) |
| Fmax, 12 MHz constraint | 66 / 72 / 80 / 82 MHz (seeds 4, 1, 2, 3) | 67.4 MHz (slack 68.5 ns; Vivado stops optimising once timing is met) |
| Fmax, 100 MHz constraint | identical to the row above for every seed | 95.3 MHz (WNS −0.49 ns); 96.1 MHz when asked for 125 MHz (WNS −2.40 ns) |
| Worst hold slack | not reported | +0.029 ns, met (12 MHz build) |
| Run time: synthesis | 28 s | 66 – 112 s |
| Run time: place and route | 25 s | 60 – 89 s at 12 MHz, 121 s at 100 MHz, 168 s at 125 MHz |
| Run time: bitstream | 17 s | 24 – 30 s |
| Netlist passes `tb/run_tests.py --gate` | yes, 17 / 17 | yes, 17 / 17 (xsim + unisim, `isp_top` synthesised out of context) |
| Netlist passes `tb/run_uart_test.py --gate` | yes, the 12 Mbaud version as well | yes (xsim + unisim, `build/vivado/top_funcsim.v`) |
| Board returns model-exact frames (`isp_uart.py … --check`) | not tested | yes, on a Cmod A7-35T: the 1 Mbaud version up to 640×480, the 12 Mbaud version up to 1020×768 |

The open-source numbers were measured on a 4-core cloud VM, the Vivado numbers
on a laptop (Core i5-1235U, 10 cores, 16 GB, Windows 11), so the run times
compare flows only roughly; the Vivado ranges are two runs of the same build
and show how much a laptop varies by itself. LUT counts are primitives in the
netlist; nextpnr reports 4946 "SLICE_LUTX" because it counts LUT5 and LUT6
halves separately, Vivado reports 2436 "Slice LUTs" because it packs pairs of
small LUTs into one site. The Vivado utilisation is post-route at the 12 MHz
constraint; at the tighter constraints physical optimisation replicates about
60 registers and the design takes up to 2506 LUT sites.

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

## What was observed with Vivado

* **The build script ran unchanged.** `build_vivado.tcl` was written without
  access to Vivado and produced a bitstream at the first attempt. Synthesis
  gives 10 warnings, all harmless (`led0_b` tied high, `btn[1]` and
  `reg_wdata[15:12]` unused, two registers trimmed by a bit or four); no
  critical warnings anywhere in the flow.
* **The gamma tables are initialised.** The 1024 assignments in the `initial`
  block of `rtl/isp_gamma.v` end up in the `INIT_xx` strings of the three
  RAMB18E1 (checked in the netlist: 0, 3, 6, 10, 13 … as in `gamma_srgb.vh`),
  and the gate-level tests, which run with gamma on, pass.
* **Timing is constraint-driven.** Asked for 12 MHz, Vivado delivers 67 MHz
  and stops: the critical path (demosaic output to a CCM multiplier input,
  14.4 ns) is 71 % routing. Asked for 100 or 125 MHz it reaches 95 – 96 MHz
  and the critical path becomes pure logic (83 %). There is one result per
  constraint and no seed to try.
* **Where the speed limit is.** At both tight constraints the worst path is
  in `isp_csc`: a constant multiplier in one DSP48E1 feeding the adder of the
  next, with no register in between (10.4 ns through two DSP48E1 and three
  CARRY4 in the 125 MHz run). The DRC says the same thing in 29 to 35
  advisories about unpipelined DSP inputs and outputs (DPIP-1, DPOP-1,
  DPOP-2), and nothing else. A register stage inside the
  CSC, or building its constant multipliers from shifts and adds, is the way
  past 100 MHz; at one pixel per clock nothing in the current design needs it.
* **Constant multipliers go to DSP blocks here too.** Seven of the 20 DSP48E1
  multiply by a fixed BT.601 coefficient and an eighth is used as a plain
  adder (`build/vivado/dsp.txt` lists all of them). The other twelve are real
  multipliers: nine for the colour matrix, two in the AWB loop, one for the
  white balance gain. `(* use_dsp = "no" *)` on `isp_csc` would move the
  constant ones into LUTs.
* **Fewer flip-flops, same RAM.** Vivado absorbs pipeline registers into the
  DSP48E1 (M and P registers), and between synthesis and routing the count
  drops by another 160, hence 2080 against 2339. The 40-bit line buffers become one
  RAMB36 plus one RAMB18 each instead of three RAMB18.
* **Shift registers.** No SRL appears in the design: the window registers
  carry `keep`, every one of their taps is read, and no other chain is long
  enough. On the minimal test above Vivado keeps three flip-flops with
  `en` on every `CE`; lengthened to eight
  stages it builds FDRE + SRL16E + FDRE, again with `en` on every `CE`. The
  Yosys 0.33 problem does not exist here.
* **Things only Vivado reports.** Hold slack (+0.02 to +0.035 ns, met in all
  three builds). Power: 74 mW in total at 12 MHz, of which 72 mW is static
  (vectorless estimate, medium confidence). Methodology checks: the UART and
  LED pins have no input/output delay constraints (TIMING-18, harmless for an
  asynchronous UART) and the block RAMs have no output register (SYNTH-6).
  Per-module utilisation (`utilization_hier.rpt`): DPC 612 LUTs, AWB 591,
  demosaic 505, WB 146, CSC 110, BLC 93, and about 135 for the UART, its
  FIFO and the command decoder together.
* **A simulator with the vendor's primitive models.** `--sim xsim` in the two
  regression scripts runs the RTL and the netlists in Vivado's simulator with
  its own unisim library. That found two assumptions in the testbenches that
  Icarus with Yosys' cell models never exercised: the unisim flip-flops are
  held in global set/reset for the first 100 ns (the `isp_top` testbench
  released its reset at 35 ns and lost three register writes), and file names
  passed by plusarg were limited to 128 characters.
* **Device coverage.** Vivado knows the XC7A15T, so the smaller Cmod A7 can be
  built (`-tclargs xc7a15tcpg236-1`). Tried: same netlist and timing, 23 % of
  its LUTs, 44 % of its DSP48 and 20 % of its block RAM.
* **Speed and cost.** Roughly three to five minutes from RTL to bitstream
  against 70 s, and a multi-gigabyte installation. Both Cmod A7 parts are in
  the free Vivado Standard edition.

## Not done yet

* No bitstream from the open-source flow has been on a board; that remains the
  real test of that flow (step 5 of the handoff note).
* The figures above have not been measured again for the 12 Mbaud version, and
  its netlist has not been simulated with xsim.
* The Yosys netlists have not been run under xsim. `tb/run_uart_test.py --sim
  xsim --gate build/cmod_a7/top_synth.v` would check `tb/ramb18e1_model.v`
  against the vendor's RAMB18E1; it needs a machine with both tool chains.
