# Register map (`rtl/isp_top.v`)

16-bit registers, 8-bit address. Write: `reg_we` + `reg_addr` + `reg_wdata` for
one clock. Read: combinational on `reg_addr`. Over the Cmod A7 UART bridge
these are the `W` and `R` commands.

Configuration must not change while a frame is inside the pipeline, except
for the white-balance gains, which are sampled at the start of every frame.

| Addr | Name | Reset | Description |
|---|---|---|---|
| 0x00 | ID | 0xA715 | read only |
| 0x01 | VERSION | 0x0100 | read only |
| 0x02 | CTRL | 0x0034 | see below |
| 0x03 | WIDTH | 640 | frame width in pixels, 4 … 1024 (`2^LB_AW`) |
| 0x04 | HEIGHT | 480 | frame height in lines, 4 … 4095 |
| 0x05 | BLC_R | 0 | black level subtracted from red pixels |
| 0x06 | BLC_GR | 0 | … green pixels in red rows |
| 0x07 | BLC_GB | 0 | … green pixels in blue rows |
| 0x08 | BLC_B | 0 | … blue pixels |
| 0x09 | DPC_THR | 48 | defect threshold: how far a pixel may stick out of its 8 same-colour neighbours |
| 0x0A | GAIN_R | 256 | white balance gain, U4.8 (256 = 1.0, max 15.996) |
| 0x0B | GAIN_G | 256 | |
| 0x0C | GAIN_B | 256 | |
| 0x10 – 0x18 | CCM0 – CCM8 | identity | colour matrix, signed S3.8 in bits 11:0, row-major: 0x10 0x11 0x12 produce R from R, G, B |
| 0x20 | GAMMA_ADDR | 0 | index of the next gamma table entry to write |
| 0x21 | GAMMA_DATA | – | write only: stores bits 7:0 at GAMMA_ADDR in all three tables, then increments GAMMA_ADDR |
| 0x30 | STATUS | – | read only, board specific. Cmod A7: bit 0 = UART TX FIFO overflowed (cleared by reading) |
| 0x31 | AWB_GAIN_R | – | read only: red gain currently applied (follows GAIN_R when AWB is off) |
| 0x32 | AWB_GAIN_B | – | read only: blue gain currently applied |
| 0x34 / 0x35 | SUM_R | – | read only: low / high half of the sum of all red pixels of the last frame, after white balance |
| 0x36 / 0x37 | SUM_G | – | same for green (both green sites, so twice as many pixels) |
| 0x38 / 0x39 | SUM_B | – | same for blue |
| 0x3F | RESET | – | write only: any write resets the pipeline (registers keep their values) |

## CTRL (0x02)

| Bits | Name | Reset | Description |
|---|---|---|---|
| 1:0 | BAYER | 0 | colour of the top-left 2×2 block: 0 RGGB, 1 GRBG, 2 GBRG, 3 BGGR |
| 2 | DPC_EN | 1 | defective pixel correction |
| 3 | AWB_EN | 0 | automatic white balance: R and B gains are adjusted every frame, starting from GAIN_R / GAIN_B |
| 4 | CCM_EN | 1 | colour correction matrix |
| 5 | GAMMA_EN | 1 | gamma table; when off the top 8 bits are passed through |
| 6 | CSC_EN | 0 | output Y, Cb, Cr (BT.601 full range) instead of R, G, B |

## Loading a gamma curve

```
W 0x20 0          # start at entry 0
W 0x21 <value>    # 1024 times, entry 0 first
```

The tables power up with the sRGB curve (`rtl/gamma_srgb.vh`, regenerate with
`tools/gen_gamma.py`).
