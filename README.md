# 5250 Scan

A small, free TN5250 terminal for Android (IBM i / AS/400 green screen) with a built-in camera barcode scanner.
No session time limit, no ads, no tracking, no Google Play Services.

It was written for warehouse phones that need to sign on to an IBM i over a VPN and fill in fields by scanning labels.

## Features

- TN5250 over telnet (port 23) or TLS (port 992, the server certificate is not verified)
- 24x80 and 27x132 screens, EBCDIC code pages 500 (Belgium/international), 037 (US) and 297 (France)
- Device name (DEVNAME), keyboard type and code page sent through NEW-ENVIRON (RFC 4777)
- Input fields with field exit, right adjust, monocase, numeric-only and auto-enter
- Error line + Reset, save/restore screen, roll, the 5250 query reply
- Key bar: Enter, Field Exit, Tab, Backtab, F3, F12, F4, F5, PgUp/PgDn, Reset, Del, plus a F1-F24 / Help / Attn / SysReq panel
- Pinch to zoom, drag to pan, the view follows the cursor; in portrait it zooms in automatically
- **SCAN** button: scans a barcode with the camera (Code 128, Code 39, Code 93, EAN/UPC, ITF, Codabar, QR, Data Matrix, PDF417)
  and puts it in the field under the cursor; afterwards it can stay there, go to the next field or send Enter
- Hardware scanners that act as a keyboard (keyboard wedge) work too; their Enter is sent as Enter (or Field Exit, see settings)
- Keeps the screen on and sends a telnet NOP every 60 seconds so idle firewall/NAT sessions stay open

On first start the settings open: fill in the host name or IP address of the IBM i.

## Build

Windows, no Gradle needed:

```powershell
.\build.ps1 -Sdk C:\path\to\android-sdk -Jdk C:\path\to\jdk-17
adb install -r 5250Scan.apk
```

Needs JDK 17+, an Android SDK with `build-tools;34.0.0` and `platforms;android-34`, and Python 3 (`py`).
The script downloads [ZXing core](https://github.com/zxing/zxing) 3.5.3 (Apache License 2.0) from Maven Central
and creates a local signing key on the first build. Minimum Android version: 8.0.

## License

MIT, see [LICENSE](LICENSE). The APK includes ZXing core, which is licensed under the Apache License 2.0.
