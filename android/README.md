# Android app

Takes a RAW (Bayer) photo with the phone's camera, sends it over USB to the ISP
on a Cmod A7, and shows and saves the picture the board returns. The phone does
no image processing of its own: it only shrinks the mosaic to a size the ISP
accepts and passes on the black levels, white balance gains and colour matrix
the camera reports.

The user interface is in Traditional Chinese.

> **Status: little tried on real hardware.** One 1020×768 picture taken with a
> Pixel 6 has gone through a real board at 12 Mbaud, with the board's own white
> balance and the bit-exact check on: all 2,695,680 bytes were identical,
> nothing overran, and it took 2.82 s including the check. The RAW preview ran
> at 30.1 frames per second on that phone. An earlier version failed to take a
> picture from the RAW preview there; whether the picture above was started from
> it was not recorded, so that fix is not confirmed on a phone. What has been
> tested otherwise is listed under [Tests](#tests). The app was written for a
> Pixel 6 but reads everything it needs from the camera at run time.

## Install

1. On GitHub, open the newest green run of the workflow *Android app*, download
   the artifact `cmod-a7-ispcam-apk` (you have to be signed in) and unzip it.
2. **Uninstall an older version first.** Every build is signed with a key made
   up on the spot, and Android refuses to update an app whose key has changed.
   Pictures already saved to the gallery stay.
3. Open `cmod-a7-ispcam.apk` on the phone and allow the installation.

Android 10 or later is required, and a back camera with RAW support for real
photos.

## Use

The board needs a bitstream built for 12 Mbaud, the default since the UART link
was sped up (branch `uart-12mbaud`). With an older 1 Mbaud bitstream in its flash
it does not answer this app.

1. Connect the board to the phone with a USB OTG adapter and wait about 6 s:
   that is how long the FPGA takes to load the ISP from its flash. Allow the
   app to use the board when Android asks.
2. Choose the options and press the button (拍照).

| Option | Meaning |
|---|---|
| 來源 source | 相機: the camera. 測試圖: a built-in synthetic RAW frame, for trying the app without a RAW camera. |
| 預覽 preview | 彩色: the phone's usual colour preview. RAW 黑白: the sensor's own samples as grey dots, see below. Pictures come out the same with either. |
| 處理 target | USB 開發板: the board. 模擬器: the Kotlin copy of the model answers over the same protocol; no board needed. |
| 尺寸 size | 320×240, 640×480, or the largest the ISP takes (1020×768 from a 4080×3072 sensor) |
| 逐位元組核對 check | runs the bit-exact model on the same frame and reports whether the board returned exactly the same bytes |
| ISP 自動白平衡 ISP white balance | the board's own grey-world loop finds the gains, on a thumbnail sent 24 times (about 0.3 s), instead of the phone's gains |

Transfer times at 12 Mbaud: about 0.2 s, 0.8 s and 2 s (calculated). Leave the app open and the
cable alone until the picture appears. It is saved to `Pictures/CmodA7` as PNG,
so the file holds exactly the bytes the board returned.

If something fails, open 診斷資訊 (diagnostics), press 複製全部 (copy all) and
paste the text into the problem report. It holds the camera's RAW properties, the frame
rate of the RAW preview, the values used for the last picture, the USB
descriptors, the number of bytes received and the last error; no serial numbers.

### RAW preview

RAW 黑白 shows what the sensor delivers before anything is corrected: 0 is
black, the white level is white, and everything between lies on a straight line.
There is no black level subtraction, white balance, demosaicing, colour matrix
or gamma, so the picture is dark and its shadows are slightly grey. That is
normal. Red, green and blue sites stay separate dots of different grey, which
gives coloured areas a fine checkered pattern.

A sensor has far more samples than a screen has room for, so each dot is a
single sample picked from a small square, and the rest are left out. The picture
sent to the board uses the mean instead; it has less noise and smoother edges
than the preview. A dot is 3×3 screen pixels, without smoothing.

The RAW preview pauses from the moment a picture is taken until the viewfinder
is back, so that it cannot slow down the USB transfer. It drops the frames it
has no time for. The diagnostics show the frame rate that was measured and the
limits the camera states. The choice is greyed out if the camera has no RAW.

## Limits

* The ISP has no lens shading correction and no noise reduction, so corners are
  darker than in the phone's own photos and dark scenes are noisy.
* Green has a gain of 1.0, so a clipped highlight ends up a little short of
  full scale in green after black level subtraction and can look slightly pink.
* Brightness is that of the RAW data. A phone may add digital gain of its own
  after RAW (*post-RAW boost* in the diagnostics, 100 means none), in which case
  its preview is brighter than the result.
* The largest picture is 1024 pixels wide (the ISP's line buffers).
* No live preview through the ISP: the UART is too slow for more than a few
  small pictures per second. Both previews come from the phone.
* Pictures are turned by the sensor orientation only. Hold the phone upright.
* Only photos taken in this app go through the board.

## How it works

`app/src/main/java/cmoda7/ispcam/core` has no Android dependency and is what the
unit tests cover; `…/app` is the Android side.

| File | Content |
|---|---|
| `core/IspModel.kt` | bit-exact port of `model/isp_model.py` |
| `core/Protocol.kt`, `IspLink.kt` | the UART protocol, counterpart of `host/isp_uart.py` |
| `core/Ftdi.kt` | FT2232H set-up values, removal of the two status bytes per USB packet |
| `core/SimTransport.kt` | the simulated board |
| `core/Mosaic.kt` | RAW buffer to 10-bit mosaic |
| `core/RawView.kt` | RAW buffer to the grey dots of the RAW preview |
| `core/FrameGate.kt` | drops the RAW preview frames that come while one is being converted |
| `core/StillFilter.kt` | tells the still from late frames of the RAW preview |
| `core/Tuning.kt` | camera metadata to ISP registers |
| `core/Developer.kt` | one picture from mosaic to checked RGB |
| `app/CameraController.kt`, `RawCamera.kt` | Camera2 previews and RAW capture |
| `app/RawPreviewView.kt` | draws the RAW preview and measures its frame rate |
| `app/UsbFtdiTransport.kt` | USB transfers |
| `app/PictureJob.kt` | everything between the button and the gallery |

**Shrinking.** An output pixel is the mean of the samples of its own CFA site
inside its own k×k cell, and crops start at even offsets, so the result is
again a mosaic with the sensor's Bayer order. Averaging whole 2k×2k blocks would
put the red, green and blue centroids on the same spot and cause colour fringes.

**Registers.** Black levels come from `SENSOR_DYNAMIC_BLACK_LEVEL`, else
`SENSOR_BLACK_LEVEL_PATTERN`; gains from `COLOR_CORRECTION_GAINS`, else
`SENSOR_NEUTRAL_COLOR_POINT`; the matrix from `COLOR_CORRECTION_TRANSFORM`.
Whatever is missing is replaced by a neutral value, and the diagnostics say so.

**USB.** Only interface 1 of the FT2232H is used; interface 0 is JTAG. The port
runs at 12 Mbaud, the most the chip can do. There is no flow control, so 32 read
requests of 8 KB, 0.2 s of data, are always queued while another thread writes.
Received bytes are counted; the board's overflow flag is not trusted.

## Build

JDK 17 or later and an Android SDK with platform 36:

```bash
cd android && ./gradlew testDebugUnitTest assembleDebug
```

The APK is `app/build/outputs/apk/debug/app-debug.apk`. There is no release
signing configuration, and no key belongs in this repository.

## Tests

`testDebugUnitTest` runs on the JVM and covers the Kotlin model against vectors
from `model/isp_model.py` (all Bayer orders, DPC, AWB, gains, matrix, gamma),
the protocol against bytes from `host/isp_uart.py`, status byte removal,
shrinking, the RAW preview's grey values, dots, orientation and dropping of late
frames, register conversion, and full runs through the simulated board,
including lost bytes, a silent board, an unplugged cable and cancelling. After a
change to the model or the protocol, rewrite the vectors:

```bash
android/tools/gen_vectors.py
```

The whole app was also run on the Android 14 emulator, with the emulator's RAW
camera and an emulated FT2232H (USB/IP) that passed the bytes to
`model/isp_model.py` at UART speed (1 Mbaud then) and lost what did not fit its
4 KB buffer.
Pictures up to 928×696 came back identical with the check on, and cancelling,
unplugging, a wrong byte, a missing byte and a refused USB permission were
reported as they should be. That set-up is not part of the repository.

Pictures were taken there from both previews, from the RAW preview after 1, 10
and 60 s and several in a row, to the simulator and to the emulated board. The
same was repeated with every RAW preview frame held up by 300 ms, since the
speed of a real phone is not known.

Not covered by these tests: a real phone, a real sensor, a real FT2232H and the
board itself; see the status at the top.
