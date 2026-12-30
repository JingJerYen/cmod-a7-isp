# Handoff: build and verify with Vivado on a local PC

Everything so far was done in a cloud container without Vivado and without a
board. This note is the brief for whoever (person or Claude session) continues
on a machine that has both.

## State

* RTL, Python model, testbenches, host tool: done, see the README.
* Verified: RTL and Yosys netlists against the model in simulation (Icarus).
* Bitstream from the open-source flow exists but has never been on a board.
* `boards/cmod_a7/build_vivado.tcl` and `program_vivado.tcl` were written
  blind. Expect to fix small things in them.

## Tasks

1. **Find Vivado.** `vivado -version`. On Windows it is usually not on PATH:
   look for `C:\Xilinx\Vivado\<ver>\bin\vivado.bat` (or `C:\AMDDesignTools`).
   Note the version in `docs/toolchain-comparison.md`.
2. **Build.** From the repository root:

   ```bash
   vivado -mode batch -source boards/cmod_a7/build_vivado.tcl
   ```

   For the A7-15T board add `-tclargs xc7a15tcpg236-1`. Fix the script if it
   fails, and remove its "has not been run" note once it works.
3. **Fmax run.** The normal build is constrained to 12 MHz, which says little
   about speed. Build again over-constrained into a separate directory and
   read `fmax_mhz` from `build/vivado_fast/runtime.txt`:

   ```bash
   vivado -mode batch -source boards/cmod_a7/build_vivado.tcl -tclargs xc7a35tcpg236-1 8.0 vivado_fast
   ```

4. **Simulate Vivado's netlist** (optional but valuable). The build writes
   `build/vivado/top_funcsim.v`. `tb/tb_cmod_a7_uart.v` compiled with `-DGATE`
   runs on a flat netlist of `cmod_a7_uart_top`; `tb/run_uart_test.py --gate`
   drives it with Icarus and Yosys' cell models, which will not cover
   everything Vivado emits. Use xsim with the real unisim library instead,
   roughly:

   ```bash
   xvlog -d GATE tb/tb_cmod_a7_uart.v build/vivado/top_funcsim.v $XILINX_VIVADO/data/verilog/src/glbl.v
   xelab tb_cmod_a7_uart glbl -L unisims_ver -s uart_gate
   xsim uart_gate -testplusarg stim=<file> -testplusarg out=<file> -R
   ```

   The stimulus and the expected bytes come from `tb/run_uart_test.py`
   (`run()` builds both); the cleanest way is a `--sim xsim` option there.
   This also cross-checks `tb/ramb18e1_model.v`, which was written from the
   primitive's documentation.
5. **Program the board and test it.** Plug in the Cmod A7, then:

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
   Manager), usually `/dev/ttyUSB1` on Linux. `--check` must print
   `bit-exact match`. Start with a small picture (`tools/make_raw.py --size
   160 120`) since 640×480 takes ten seconds. Also load the open-source
   bitstream (`build/cmod_a7/top.bit`, or rebuild it) the same way and run the
   same check: that is the real test of the open flow.
6. **Fill in `docs/toolchain-comparison.md`** and update the Status table in
   the README with what was actually observed on hardware.

## Where trouble is most likely

* **Gamma table contents.** `rtl/isp_gamma.v` initialises its RAM with 1024
  assignments in an `initial` block (`gamma_srgb.vh`). If Vivado ignores that,
  pictures come out black with gamma on and correct with `CTRL.GAMMA_EN = 0`.
  Fix: switch to `$readmemh`, or load the table through registers 0x20/0x21.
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
  only needed for simulation.
