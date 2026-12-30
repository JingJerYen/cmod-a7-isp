# Handoff: build and verify with Vivado on a local PC

The design was written in a cloud container without Vivado and without a
board. Steps 1 – 4 below were then done on a Windows 11 PC with Vivado 2026.1
(December 2026) for the first version of the design, which ran at 12 MHz with a
1 Mbaud link. The version with 48 MHz and 12 Mbaud has since been built with
Vivado and has passed step 5 on a Cmod A7-35T. **Still open is the open-source
bitstream on a board**, and steps 3 and 4 for the 12 Mbaud version. This note is
the brief for whoever (person or Claude session) continues on a machine that has
Vivado and a Cmod A7.

## State

* RTL, Python model, testbenches, host tool: done, see the README.
* Verified in simulation: RTL and Yosys netlists against the model (Icarus);
  RTL and Vivado netlists against the model (xsim with Vivado's unisim
  library), this part for the 1 Mbaud version only.
* Bitstreams from both flows exist. Vivado's returns bit-exact frames on a Cmod
  A7-35T at 12 Mbaud (figures in the README); the open-source one has not been
  on a board.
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
3. **Fmax run.** *Done for the 1 Mbaud version: 96 MHz.* The normal build is
   constrained to the clock the board really has, which says little about speed.
   Build again over-constrained into a separate directory (this leaves the MMCM
   out) and read `fmax_mhz` from `build/vivado_fast/runtime.txt`:

   ```bash
   vivado -mode batch -source boards/cmod_a7/build_vivado.tcl -tclargs xc7a35tcpg236-1 8.0 vivado_fast
   ```

4. **Simulate Vivado's netlist.** *Done for the 1 Mbaud version, both pass.*
   With Vivado's `bin` directory on PATH (or `XILINX_VIVADO` set) and Python 3
   with numpy:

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
   `tb/ramb18e1_model.v` against the vendor's RAMB18E1; and running the
   scripts with `--sim xsim` again, because the 12 Mbaud tests and the MMCM
   were added to them on a machine without Vivado.
5. **Program the board and test it.** *Done for Vivado's bitstream (loaded from
   flash), open for the open-source one and for `program_vivado.tcl`.* Plug in
   the Cmod A7, then:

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
   `/dev/ttyUSB1` on Linux. `--check` must print `bit-exact match`. If the
   programming script finds no cable although the board shows up as a USB serial
   device, the Digilent cable drivers are missing
   (`<Vivado>\data\xicom\cable_drivers`, an option of the installer). Also load the open-source bitstream (`build/cmod_a7/top.bit`,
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
* **Baud rate.** 12 Mbaud = 4 clocks per bit of the 48 MHz clock. If the link is
  flaky, rebuild with a lower rate (fourth argument of `build_vivado.tcl`, e.g.
  3000000) and pass the same number to the tool with `-b`.
* **Path length on Windows.** Vivado keeps deeply nested temporary files in the
  directory it is started from and dies with "An unrecoverable error has
  occured" when their paths exceed 260 characters. Start it from a directory
  with a short path; `build_vivado.tcl` can be run from anywhere.
* **Windows.** The Python scripts are plain Python 3; `make` and Icarus are
  only needed for simulation, and `--sim xsim` does without both.
