# cmod-a7-isp

An open-source image signal processor (ISP) in plain Verilog, small enough for
the Digilent **Cmod A7** (Artix-7 XC7A35T / XC7A15T) and built end to end with
open-source tools.

> 開源的影像訊號處理器（ISP）：Bayer RAW 進、RGB888 出，純 Verilog，可放進
> Digilent Cmod A7，並可完全用開源工具鏈（Yosys + nextpnr-xilinx）產生 bitstream。
> [線上檢視器](https://jingjeryen.github.io/cmod-a7-isp/web/)不需要板子也能操作（按 Simulator）。

```
Bayer RAW10 ─► BLC ─► DPC ─► WB ─► demosaic ─► CCM ─► gamma ─► CSC ─► RGB888 / YCbCr
                              ▲
                              └── AWB (grey world)
```

**[Open the viewer in your browser](https://jingjeryen.github.io/cmod-a7-isp/web/)** – it runs without a board:
press *Simulator*, then *Run on board*.

![demo](docs/demo.png)

*Left to right: the RAW mosaic, demosaic only, the full pipeline with calibrated
settings, the full pipeline with automatic white balance. Produced by
`tools/demo.py --rtl`, i.e. by simulating the Verilog.*

## Status

| | |
|---|---|
| RTL vs. bit-exact Python model | 17 tests, every output sample identical (`make test-core`) |
| Board design through its UART pins | passes at 12 Mbaud, including ±2.5 % baud rate error (`make test-uart`) |
| Synthesised netlists (Yosys) | pass both suites (`make test-gate`) |
| Place and route for XC7A35T-1CPG236 | done with nextpnr-xilinx, bitstream generated |
| Real hardware, 1 Mbaud | the Vivado bitstream from before the link was sped up returned bit-exact frames up to 640×480 on a Cmod A7-35T |
| **Real hardware, 12 Mbaud** | **not tested yet**; simulation only |

Until someone has run the 12 Mbaud version on a board, treat it as "should
work". `host/isp_uart.py process … --check` compares what the FPGA returns
with the model, so a single command tells you whether your board agrees.

## Pipeline

| Stage | File | What it does |
|---|---|---|
| BLC | `rtl/isp_blc.v` | black level subtraction per CFA channel |
| DPC | `rtl/isp_dpc.v` | hot/dead pixel detection against the 8 same-colour neighbours, replaced along the direction of least gradient |
| WB | `rtl/isp_wb.v` | R/G/B gains (U4.8) on the mosaic |
| AWB | `rtl/isp_awb.v` | grey-world statistics and a divider-free control loop for the R and B gains |
| Demosaic | `rtl/isp_demosaic.v` | Malvar-He-Cutler 5×5, shifts and adds only |
| CCM | `rtl/isp_ccm.v` | 3×3 colour matrix (S3.8) |
| Gamma | `rtl/isp_gamma.v` | 1024-entry table per channel, sRGB by default, reloadable at run time |
| CSC | `rtl/isp_csc.v` | optional RGB → YCbCr (BT.601 full range) |

All four Bayer orders are supported. Frame size is set at run time (width up
to 1024 with the default line buffers, raise `LB_AW` for more). Image borders
are mirrored, so the output frame has the same size as the input frame.

### Size and speed

Yosys 0.33 + nextpnr-xilinx, XC7A35T-1:

| | LUT | FF | DSP48 | RAMB18 |
|---|---|---|---|---|
| `isp_core` | ≈ 2400 | ≈ 1750 | 19 | 9 |
| whole Cmod A7 demo | ≈ 2900 | ≈ 2350 | 19 | 10 |

That is about 14 % of the LUTs of the 35T (28 % of the 15T). nextpnr-xilinx
reports 70 – 85 MHz for the single clock depending on the placement seed; at
one pixel per clock that is far more than VGA or 720p sensors need. The number
comes from nextpnr's timing model, not from Vivado.

## Try it without hardware

```bash
sudo apt install iverilog python3-numpy python3-pil
```

```bash
make test
```

```bash
IMG=some_photo.jpg make demo
```

`make demo` turns the photo into a synthetic RAW frame (tinted, noisy, with
stuck pixels), runs it through the simulated RTL and writes `build/demo.png`.

## Run it on a Cmod A7

The demo design (`boards/cmod_a7`) needs nothing but the board and a USB
cable: the PC sends a RAW frame over the on-board USB-UART bridge and gets the
processed picture back at 12 Mbaud, the most the board's USB chip can do. An
MMCM turns the 12 MHz oscillator into the 48 MHz everything runs at.

**Build** with the [openXC7](https://github.com/openXC7) toolchain (A7-35T):

```bash
make bit
```

See the top of `boards/cmod_a7/Makefile` if your tools are not in the default
places. The flow was exercised with Yosys 0.33 and nextpnr-xilinx / prjxray
built from source.

> **Yosys note.** Yosys 0.33 (the version in Ubuntu 24.04) silently drops the
> clock enable when it converts an enabled shift register into an `SRL16E`,
> which breaks any design whose pixel stream has gaps. The Makefile therefore
> synthesises with `-nosrl`, and the window registers carry a `keep` attribute
> as a second line of defence. If you write your own synthesis script, keep
> `-nosrl` or run `make test-gate` on the result.

For the A7-15T variant, or if you prefer Vivado:

```bash
vivado -mode batch -source boards/cmod_a7/build_vivado.tcl
```

The script has been run with Vivado 2026.1 on Windows;
[docs/vivado-handoff.md](docs/vivado-handoff.md) lists what is left to do on a
machine with Vivado and a board, and
[docs/toolchain-comparison.md](docs/toolchain-comparison.md) compares the two
flows.

**Load** (volatile, gone after power-off):

```bash
openFPGALoader -b cmoda7_35t build/cmod_a7/top.bit
```

**Use** (`pip install pyserial pillow numpy`; the UART is usually the second
port of the board, `/dev/ttyUSB1` on Linux):

```bash
host/isp_uart.py -p /dev/ttyUSB1 info
```

```bash
host/isp_uart.py -p /dev/ttyUSB1 process photo.jpg --from-rgb -o out.png --check
```

A 640×480 frame takes about 0.8 s (calculated from the line rate, 12 Mbaud).
Plug the board into a USB 2.0 or faster port. `led[1]` is on while a frame is
streaming, the red LED lights if the return path ever overflowed, `btn[0]` is
reset. The UART protocol is described at the top of
`boards/cmod_a7/rtl/cmod_a7_uart_top.v`.

The baud rate is fixed when the bitstream is built, and the host has to use the
same one. There is no flow control, so a computer that cannot take 1.2 MB/s
without pausing loses bytes; `isp_uart.py` then reports how many arrived. In that
case build for 3 Mbaud (`make bit BAUD=3000000`, or `-tclargs xc7a35tcpg236-1
83.33 vivado_3m 3000000` with Vivado) and pass `-b 3000000`.

Bitstreams from before that change run at 1 Mbaud: pass `-b 1000000`, or pick
that rate in the viewer. They also need two stop bits, since they cannot return
pixels as fast as they arrive and frames above about 28000 pixels lose bytes
otherwise. `isp_uart.py` and the viewer take care of that up to 1 Mbaud.

### Viewer in the browser (PC or Android phone)

`web/` is a static page that does the same job with sliders: pick a picture
(or take one on a phone), it becomes a synthetic RAW frame, goes to the board,
and the result is shown next to the output of a JavaScript copy of the model,
with a note saying whether the two are identical.

**Live page: <https://jingjeryen.github.io/cmod-a7-isp/web/>**

![The viewer in use](docs/viewer.gif)

*Recorded with the Simulator button, so the "Board" picture here comes from
the JavaScript model answering over the same protocol, not from an FPGA.
Shown: pick a picture, connect, run; switch every correction off to see what
the sensor delivers; drag the red gain; let auto white balance find the gains.*

To serve it from a checkout instead:

```bash
python3 -m http.server -d web 8000
```

Then open <http://localhost:8000>. The page can reach the board in two ways:

| Button | Browser API | Where it works |
|---|---|---|
| Serial port | Web Serial | Chrome or Edge on a computer |
| USB (Android) | WebUSB with a small FTDI driver in `web/link.js` | Chrome on Android, board on a USB-OTG cable |
| Simulator | none | everywhere; the JavaScript model answers in place of the board |

Both APIs need a secure origin: `localhost` on a computer, an `https://` page
such as the live one above on a phone. That page is this repository's `web/`
folder served by GitHub Pages (*Settings → Pages → Deploy from a branch →
`main`, `/ (root)`*); a fork gets its own copy the same way. On Windows and Linux desktops the
operating system's own FTDI driver holds the port, so use *Serial port* there.

`make test-web` checks the JavaScript model against the Python one and the
protocol code against the simulator. **Neither USB path has been tried with a
real board yet**; the WebUSB one in particular drives the FT2232H directly and
is the more likely of the two to need fixing.

## Using the core in your own design

Instantiate `isp_top` (core + registers, see [docs/registers.md](docs/registers.md))
or `isp_core` (plain configuration inputs).

```
          ┌───────────┐
in_valid ─►           ├─► out_valid
in_sof   ─►  isp_top  ├─► out_sof
in_data  ─►  (10 bit) ├─► out_data[23:0]   {R,G,B} or {Y,Cb,Cr}
          └───────────┘
```

* `valid` marks a pixel, `sof` marks the first pixel of a frame. Pixels come in
  raster order. There is no back-pressure and no blanking requirement, so a
  parallel (DVP) sensor can be connected directly: `in_valid = href`,
  `in_sof` = first pixel after `vsync`, clocked by the pixel clock.
* The output is the input delayed by 4 lines + 4 pixels (plus about 20 clocks).
  The tail of a frame therefore leaves while the next frame arrives. With
  continuous video nothing needs to be done; to get a single frame out, push
  `4*width + 8` dummy pixels after it.
* Sensors with fewer than 10 bits: put the samples in the upper bits.

### Tuning for a real sensor

1. `BLC_*`: the level the sensor reports in the dark (often 16 at 8 bit, 64 at 10 bit).
2. `GAIN_R/G/B`: shoot something grey with all gains at 256 and read `SUM_R/G/B`.
   Then `GAIN_R = 256 · SUM_G / (2 · SUM_R)` and `GAIN_B = 256 · SUM_G / (2 · SUM_B)`
   (the green sum covers twice as many pixels). Or simply set `AWB_EN`.
3. `CCM*`: from the sensor's data sheet or a colour chart fit; rows should sum
   to 256 so that grey stays grey.

`model/isp_model.py` is a bit-exact model of the pipeline, convenient for
trying settings on RAW files before touching the FPGA.

## Layout

```
rtl/               the ISP (synthesizable Verilog-2001, no vendor primitives)
model/             bit-exact Python reference model
tb/                testbenches and regression scripts
boards/cmod_a7/    Cmod A7 top level, constraints, build scripts
host/              PC side of the UART demo (command line)
web/               the same in a browser: viewer page for PC and Android
android/           Android app: takes a RAW photo and has the board process it (android/README.md)
tools/             RAW generator, gamma table generator, demo
docs/              register map, toolchain comparison, Vivado handoff
```

## Limitations and ideas

* Not yet proven on hardware (see Status).
* No noise reduction, lens shading correction, sharpening or auto exposure.
* AWB is plain grey world: scenes dominated by one colour get a cast.
* The Cmod A7 demo moves pictures over UART. A live camera demo (DVP sensor in,
  VGA or HDMI out, raw frame buffer in the on-board 512 KB SRAM) is the natural
  next step.
* The gamma tables are generated for 10-bit data; for another `BITS` rerun
  `tools/gen_gamma.py --bits N`.

## License

MIT, see [LICENSE](LICENSE). The demo picture is a NASA photograph (public
domain) taken from the scikit-image sample data.
