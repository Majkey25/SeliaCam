# SeliaCam

Use a spare Android phone as a webcam in a 64-bit Windows app. Connect over USB or a local network. The phone waits with the camera closed until an app on the PC opens **SeliaCam**.

[Download the Android APK](https://github.com/Majkey25/SeliaCam/releases/latest/download/SeliaCam.apk) · [Download the Windows x64 receiver](https://github.com/Majkey25/SeliaCam/releases/latest/download/SeliaCam-Windows-x64.zip) · [Checksums](https://github.com/Majkey25/SeliaCam/releases/latest/download/SHA256SUMS.txt)

## First call

1. Install the APK on the phone. The minimum Android version is 5.0. The phone needs a usable Camera2 device and H.264 encoder.
2. Extract the Windows zip and run `Install.cmd` once as your usual user. It registers a DirectShow camera and audio source under your account. Restart apps that were open during setup. The Windows binaries are not Authenticode signed.
3. For the default USB connection, install [Android SDK Platform-Tools](https://developer.android.com/tools/releases/platform-tools) if needed. If you already have ADB on PATH, the installer finds it. Enable USB debugging, connect a data cable and authorize only a computer you trust. Use one connected USB phone.
4. Open SeliaCam on the phone. Choose **USB**, tap **Enable webcam** and allow camera access. In the Windows app, select **SeliaCam**. The first picture can take a few seconds. Mount the phone horizontally or use the rotation control.
5. The rear light stays on during capture by default. Tap **Light** for automatic low-light operation or to turn it off. Closing the PC camera releases the phone camera. **Stop** on the phone disables the connection completely.

The Windows helper normally launches with the video source and exits after a few seconds without viewers. If a restrictive app prevents launch, start `%LOCALAPPDATA%\SeliaCam\SeliaCam.exe` manually before opening the camera. The icon in the notification area shows the connection and frame rate.

## Other ways to connect

| Mode | Setup |
| --- | --- |
| Wi-Fi, paired over USB | Put both devices on the same local network. Select **Wi-Fi** and enable the webcam. With USB debugging connected, open the PC camera once. The receiver gets pairing information over the cable. The video travels over Wi-Fi. You can now unplug. |
| Wi-Fi without debugging | Choose **Wi-Fi** and enable the webcam. Tap **Pair without ADB**. Open the Windows helper manually and choose **Pair manually** from its tray menu. Enter the phone address and PIN. Compare the fingerprint on both screens before confirming. Then open the PC camera. |
| USB without debugging | Enable USB tethering in Android first. Choose **Tether** and follow the manual pairing steps above. This creates a network over USB and can also share the phone's mobile data. Availability depends on the device and carrier. |
| Wireless debugging | For an existing authorized wireless ADB connection, select **USB** on the phone, launch the helper manually and check **Use connected wireless ADB** in its tray menu. Open the PC camera. SeliaCam does not enable network debugging. |

Network pairing needs a private IPv4 address and TCP port 47562 reachable from the PC. Guest networks may isolate devices. Pair again if the address changes. The PC remembers one phone. Use **Forget paired computers** on Android to invalidate network access. The USB method trusts the phone's existing ADB authorizations separately.

## Camera and sound

- Tap the lens button for a specific camera or one of two presets. **Best quality** prioritizes video resolution and then uses supported frame rates, autofocus and sensor characteristics. **Highest FPS** prioritizes frame rate and prefers 720p on a tie to reduce encoder load. Both use the camera's advertised capabilities within the 1080p30 pipeline. They do not measure sharpness or benchmark every camera.
- The camera API can expose fewer lenses than the manufacturer's camera app. Some IDs are virtual combinations of sensors. Zoom, exposure compensation, focus lock, white balance lock and stabilization depend on hardware support.
- Choose 360p, 720p or 1080p, up to 30 fps and 1 to 16 Mb/s. Start with 720p at 6 Mb/s on older phones. The nearest supported encoder size may be used. The receiving app negotiates its own output resolution. Rotation and mirror apply to the transmitted image.
- Turn on **Mic** only if you want to send audio. Select **SeliaCam Audio** in a DirectShow client while the video camera is running. It supplies mono PCM at 48 kHz. Audio-only capture stays silent. Windows apps that require a system microphone or WASAPI need a separate microphone.
- The foreground notification lets you stop the webcam while using other apps. Disabling the preview saves display work. Android or a vendor power manager can still stop background applications. Other apps may require exclusive use of the camera.
- Choose a theme in **Video settings → Appearance**. The app includes English and Czech.

## How it works

The Android app sends Camera2 output to a MediaCodec input surface. It sends H.264 access units directly to the receiver. USB debugging uses an ADB connection to a local abstract socket restricted to the shell user. This mode opens no LAN listener. Network modes use TLS 1.2 with certificate pinning and a random client credential. The manual pairing PIN expires after two minutes or five attempts. Windows stores the credential with DPAPI for the current user.

Windows Media Foundation decodes the video to a shared NV12 buffer. An in-process DirectShow filter publishes YUY2 to each viewer. A separate bounded ring buffer carries optional PCM audio. Local applications in the same Windows account are within the trust boundary. SeliaCam has no cloud service, analytics or recording feature. A client preview counts as camera use.

This is a user-mode DirectShow source. It works with compatible x64 clients. Applications that only accept hardware UVC devices, 32-bit filters or Media Foundation camera sources may not list it. It does not replace the phone's USB firmware.

To remove the Windows component, close camera clients and the tray helper, run `%LOCALAPPDATA%\SeliaCam\Uninstall.cmd`, then delete that folder. You can revoke USB debugging authorizations in Android's developer options.

## Build and test

Use JDK 17, Android SDK 36 and the included Gradle wrapper. Build a debug APK with `gradlew.bat :app:assembleDebug` or run `./gradlew :app:assembleDebug` on Linux. For release builds, run `gradlew.bat :app:assembleRelease :app:lintRelease` and sign the unsigned APK with your own Android signing key.

On Windows, install the Visual Studio C++ desktop build tools, Windows SDK and .NET Framework 4.8. Run `windows\build.cmd` from the repository root. The output is in `build\windows`. The client uses Windows components at runtime. FFmpeg and Python 3 are needed only for the synthetic decoder tests.

Run `tests\verify.cmd` after building. It checks H.264 packet handling, both DirectShow filters, audio buffering, frame conversion, stale frame handling and decoded pixels at three resolutions. The tests use synthetic data. They do not register devices or open the phone camera.

The first release was tested with a Huawei YAL-L21 on Android 10 and Windows 11 x64. Live checks covered USB video and sound in FFmpeg, USB video in Chromium, TLS Wi-Fi video, background capture, and rear torch state while streaming. USB tethering, wireless ADB and Android 5 hardware still need real-device testing.

## License

SeliaCam source is under the [MIT license](LICENSE). The Gradle wrapper is distributed under [Apache 2.0](https://github.com/gradle/gradle/blob/v8.13.0/LICENSE). Android SDK Platform-Tools are not bundled.
