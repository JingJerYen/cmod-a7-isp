# Handoff: build and verify with Vivado on a local PC

The design was written in a cloud container without Vivado and without a
board. Steps 1 – 4 below were then done on a Windows 11 PC with Vivado 2026.1
(December 2026); no board was connected to it, so **steps 5 and 6 are still
open**. This note is the brief for whoever (person or Claude session)
continues on a machine that has Vivado and a Cmod A7.

## State

* RTL, Python model, testbenches, host tool: done, see the README.
* Verified in simulation: RTL and Yosys netlists against the model (Icarus);
  RTL and Vivado netlists against the model (xsim with Vivado's unisim
  library).
* Bitstreams from both flows exist; neither has been on a board.
* `boards/cmod_a7/build_vivado.tcl` works (Vivado 2026.1, 35T and 15T).
  `program_vivado.tcl` has only been run without a board, where it stops
  with "no JTAG cable found"; the part after that is untested.
* Results so far: [toolchain-comparison.md](toolchain-comparison.md).

## Tasks

1. **Find Vivado.** *Done.* `vivado -version`. On Windows it is usually not on
   PATH: look for `<install dir>\<ver>\Vivado\bin\vivado.bat`
   (`C:\Xilinx\Vivado\<ver>\bin` for older releases; the Start menu
   shortcut or the "Uninstall" entry in the registry gives the directory).
2. **Build.** *Done.* From the repository root:

   ```bash
   vivado -mode batch -source boards/cmod_a7/build_vivado.tcl
   ```

   For the A7-15T board add `-tclargs xc7a15tcpg236-1`. The 35T bitstream
   does not load into a 15T or the other way round, so check the marking on
   the FPGA first.
3. **Fmax run.** *Done: 96 MHz.* The normal build is constrained to 12 MHz,
   which says little about speed. Build again over-constrained into a separate
   directory and read `fmax_mhz` from `build/vivado_fast/runtime.txt`:

   ```bash
   vivado -mode batch -source boards/cmod_a7/build_vivado.tcl -tclargs xc7a35tcpg236-1 8.0 vivado_fast
   ```

4. **Simulate Vivado's netlist.** *Done, both pass.* With Vivado's `bin`
   directory on PATH (or `XILINX_VIVADO` set) and Python 3 with numpy:

   ```bash
   python tb/run_uart_test.py --sim xsim --gate build/vivado/top_funcsim.v
   ```

   ```bash
   vivado -mode batch -source boards/cmod_a7/synth_isp_top_vivado.tcl
   ```

   ```bash
   python tb/run_tests.py --sim xsim --gate build/vivado_isp_top/isp_top_funcsim.v
   ```

   The first takes about two minutes, the last about six. Without `--gate`
   the same scripts run the RTL in xsim. On a PC without a Python
   installation the interpreter that comes with Vivado
   (`<Vivado>\tps\win64\python-3.x\python.exe`) already has numpy.
   Still open: running the *Yosys* netlist the same way
   (`--sim xsim --gate build/cmod_a7/top_synth.v`), which would check
   `tb/ramb18e1_model.v` against the vendor's RAMB18E1; and running
   `make test` once with Icarus, because the scripts were restructured on a
   machine that did not have it.
5. **Program the board and test it.** *Open.* Plug in the Cmod A7, then:

   ```bash
   vivado -mode batch -source boards/cmod_a7/program_vivado.tcl
   ```

   ```bash
   pip install pyserial pillow numpy
   ```

   ```bash
   python host/isp_uart.py -p <port> info
   ```

   ```bash
   python host/isp_uart.py -p <port> process <any photo> --from-rgb -o out.png --check
   ```

   `<port>` is the board's second serial port: `COMx` on Windows (Device
   Manager, "USB Serial Port"; Bluetooth ports are not it), usually
   `/dev/ttyUSB1` on Linux. `--check` must print `bit-exact match`. Start
   with a small picture (`tools/make_raw.py --size 160 120`) since 640×480
   takes ten seconds. If the programming script finds no cable although the
   board shows up as a USB serial device, the Digilent cable drivers are
   missing (`<Vivado>\data\xicom\cable_drivers`, an option of the
   installer). Also load the open-source bitstream (`build/cmod_a7/top.bit`,
   or rebuild it) the same way and run the same check: that is the real test
   of the open flow.
6. **Record the result**: the last row of the table in
   `docs/toolchain-comparison.md`, the Status table in the README, the note at
   the top of `program_vivado.tcl` and the last line of `CLAUDE.md`. Do not
   write that it works on hardware unless `--check` passed.

## Where trouble is most likely

* **Gamma table contents.** `rtl/isp_gamma.v` initialises its RAM with 1024
  assignments in an `initial` block (`gamma_srgb.vh`). Vivado 2026.1 honours
  it (the values are in the RAMB18 `INIT` strings and the netlist simulation
  passes), so this is now unlikely. The symptom would be pictures that come
  out black with gamma on and correct with `CTRL.GAMMA_EN = 0`; the fix,
  `$readmemh` or loading the table through registers 0x20/0x21.
* **UART direction.** `uart_txd_in` (J17) is the FPGA's input. If `info` gets
  no answer, check the port number first, then this.
* **Baud rate.** 1 Mbaud = 12 clocks per bit from the 12 MHz oscillator. If
  the link is flaky, rebuild with a lower `BAUD` parameter (e.g. 500000,
  `-generic BAUD=500000` on `synth_design`) and pass `-b 500000` to the tool.
* **Windows.** The Python scripts are plain Python 3; `make` and Icarus are
  only needed for simulation, and `--sim xsim` does without both.
