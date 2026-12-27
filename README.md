<p align="center">
  <img src="docs/media/icon.png" width="72" alt="">
</p>
<h1 align="center">Lensvia</h1>
<p align="center"><strong>Turn a spare Android phone into a webcam.</strong><br>
Use a USB cable or local Wi-Fi. Adjust the picture from your phone.</p>

<p align="center">
  <a href="https://github.com/Majkey25/SeliaCam/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/Majkey25/SeliaCam?color=086353&amp;label=release"></a>
  <a href="app/build.gradle"><img alt="Android 5.0 or later" src="https://img.shields.io/badge/Android-5.0%2B-086353?logo=android&amp;logoColor=white"></a>
  <a href="https://github.com/Majkey25/SeliaCam/actions/workflows/receiver.yml"><img alt="Linux and macOS receiver tests" src="https://github.com/Majkey25/SeliaCam/actions/workflows/receiver.yml/badge.svg?branch=main"></a>
  <a href="LICENSE"><img alt="MIT license" src="https://img.shields.io/badge/license-MIT-086353"></a>
</p>

<p align="center">
  <a href="https://github.com/Majkey25/SeliaCam/releases/latest/download/Lensvia.apk"><strong>Android APK</strong></a> ·
  <a href="https://github.com/Majkey25/SeliaCam/releases/latest/download/Lensvia-Windows-x64.zip"><strong>Windows x64</strong></a> ·
  <a href="https://github.com/Majkey25/SeliaCam/releases/latest/download/Lensvia-Studio-Windows.zip"><strong>Studio for Windows</strong></a> ·
  <a href="https://github.com/Majkey25/SeliaCam/releases/latest/download/Lensvia-Linux-macOS.zip"><strong>Linux &amp; macOS</strong></a> ·
  <a href="https://github.com/Majkey25/SeliaCam/releases/latest/download/SHA256SUMS.txt">Checksums</a>
</p>

<p align="center">
  <picture>
    <source media="(prefers-reduced-motion: reduce)" srcset="docs/media/preview.png">
    <img alt="A phone and monitor show the same animated lighthouse. Zoom and mirror change both views, and closing the PC camera returns the phone to standby." src="docs/media/demo.gif" width="960">
  </picture>
</p>

**Synthetic demo** · [Watch the 10-second MP4](https://github.com/Majkey25/SeliaCam/releases/latest/download/Lensvia-demo.mp4) · [View a still frame](docs/media/preview.png)

The phone and monitor are illustrations. Lensvia’s Windows decoder processed 300 generated H.264 frames of the lighthouse, including the mirrored sequence. No camera footage or microphone audio was used.

Lensvia was previously called SeliaCam. Install the update over your existing version. Camera names you chose and Wi-Fi pairings are kept. Windows keeps its original install directory and helper filenames for compatibility.

## Pick a receiver

Install the APK on an Android phone with Camera2 and a hardware H.264 encoder. The minimum Android version is 5.0. Choose a receiver for the computer running your video app.

| Computer | Camera in your video app | When the phone camera is active |
| --- | --- | --- |
| [Windows x64](#windows-setup) | **Lensvia** or your chosen name in a DirectShow app | While a camera client requests video, including a preview |
| [Linux](desktop/README.md#linux) | A new named v4l2loopback device or an existing loopback | While the receiver runs |
| [macOS](desktop/README.md#macos) | **OBS Virtual Camera** | While the receiver runs |

Video stays on the cable or local network. No account is needed. The microphone is off by default. When the rear camera has a light, it stays on during capture unless you choose **Auto in low light** or **Off**.

## Set up the phone

1. Open Lensvia and select **USB**, **Wi-Fi** or **Tether**. USB debugging is the default.
2. Tap **Rear** or **Front** to pick a lens. Choose **Best quality** for detail or **Highest FPS** for motion.
3. In **Video settings → Camera name**, type a name such as *Studio Cam*, choose the Android model or restore **Lensvia**. The app uses the manufacturer and model for the preset when available.
4. Tap **Enable webcam** and allow camera access. Follow the receiver instructions below. Tap **Stop** on the phone to end the connection.

[![Illustrated Lensvia screens showing live controls, video settings and the Android camera naming dialog](docs/media/android.png)](docs/media/android.png)

## Adjust the picture

Tap **Picture** below the camera controls. In **Presets**, choose **Modern** for a slightly cooler picture under warm indoor lights. It reduces yellow, lifts shadows and adds a little contrast and sharpness. **Original** keeps the camera colors. An upgrade keeps your selected look.

| What you want | What to change |
| --- | --- |
| Less yellow without cooling the whole picture | Start with **Original**. In **Adjust**, move **Yellow** to the left. Try −25 first. |
| A brighter face in a dim room | Try **Bright**, then adjust **Shadows** and **Highlights** in **Adjust**. |
| A film or tape look | Choose **35 mm**, **VHS** or **Old photo**. Set **Strength** to blend the whole look with the camera image. |
| Your own combination | In **Effects**, tap a name to toggle it or drag its slider. Try **Retro** at 60%, **Film grain** at 30% and **Vignette** at 25%. Add **VHS**, **Light leak** or **Glow** to taste. |
| Fine control | Open **Adjust** for saturation, warmth, tint, yellow, brightness, contrast, highlights, shadows and sharpness. |

Editing an effect or adjustment saves the whole combination in **Custom**. Try another preset and tap **Custom** to return. Editing another preset replaces that one saved combination. Tap a number to reset its control. **Clear effects** keeps your color and light adjustments.

Changes apply to both the live preview and the outgoing video. Opening **Picture** alone leaves the camera off. If the phone cannot apply filters at the selected resolution, Lensvia shows a warning and uses the original picture. Try 720p on older phones. The 1.2 desktop receivers work with these controls.

## Trigger live reactions

Open **Reactions** below **Picture**. Use **Vanish**, **Return**, **Clear** or a play button during a call. Opening the menu does not start the camera. The other participants see the same effect as the phone preview.

Automatic reactions start off. On Android 7 or later, switch them on and choose a preset or tap a gesture to assign an effect.

| Preset | Try this |
| --- | --- |
| Snap only | Hold your thumb against your middle fingertip for a moment, then separate them quickly. You dissolve into particles and reappear. The app uses the visible motion only. |
| Hands | Snap to vanish and hold an open palm to return. Try a fist, a V sign, a thumbs-up or the I-love-you sign. |
| Party | Try a smile, a deliberate wink or a surprised face with raised brows and an open mouth. This preset also maps the hand gestures. |

Keep the hand or face in good light. Set rotation so the preview is upright. Hold a pose for about half a second and release it before repeating it. To avoid accidental reactions, assign **Off** to any triggers you do not need. **Random** picks a temporary effect. **Clear** ends the current effect.

Choose **Your GIF** for a trigger and select an animated GIF up to 6 MiB and 1280 × 1280. It replaces the video for four seconds. The phone keeps a private copy for that trigger. Changing the assignment or resetting it deletes that copy. The original file stays in place.

### Run reactions on Windows

Use [Lensvia Studio](desktop/studio/README.md) to process gestures on the PC. It uses USB and the existing Windows virtual camera. Leave the Android microphone and automatic reactions off. In Studio, select the phone and start the camera **before** opening it in a meeting app.

Choose a GIF, JPG or PNG for a gesture. Hold a thumbs-up to show it until you release the gesture. Snap to disappear until you lower your hand. For a sharp background, move the chair away and take a clean room photo with the seven-second timer. The photo stays on this PC.

The phone estimates the background behind people from surrounding pixels. Edges can be visible, especially with fast motion. When there is no usable mask, the transition covers the whole image. The effect can include other people in view. **Stop the camera for privacy.**

The APK includes Google MediaPipe models for hand gestures, facial landmarks and person segmentation. Processing stays on the phone. The app does not store video frames or identify people. Recognition uses extra power. Turn off automatic reactions to use the buttons alone.

## Windows setup

1. For USB, install [Android SDK Platform-Tools](https://developer.android.com/tools/releases/platform-tools) first. Put ADB on PATH or use the standard Android SDK location. Enable USB debugging, connect a data cable and authorize only a computer you trust. Use one connected USB phone with the standard ADB shell.
2. Extract the Windows zip and run `Install.cmd` as your usual user. This registers a DirectShow camera and audio source for your account. If you installed ADB later, rerun `Install.cmd` so it finds ADB and restart name sync. Close active calls and the tray receiver before upgrading. The Windows binaries are not Authenticode signed.
3. Optionally run `AutoName.cmd` and press **L** to sync the camera name at login or **S** to start syncing now. Open Lensvia on the phone and save a name. The Windows list updates within a few seconds. Press **O** in the same script to turn off automatic sync and remove the login entry.
4. Choose **Lensvia** or the saved name in your video app. The first picture can take a few seconds. Mount the phone horizontally or use the rotation control.

### Choose the camera in Windows

Windows 11 has [settings for individual cameras](https://support.microsoft.com/en-au/windows/hardware/camera/manage-cameras-with-camera-settings-in-windows-11). It has [no single default camera selector for all apps](https://learn.microsoft.com/en-us/answers/questions/4001151/how-to-change-camera). Lensvia registers a per-user DirectShow source. It can appear in compatible 64-bit apps even when **Settings → Bluetooth & devices → Cameras** does not list it.

In Brave, open `brave://settings/content/camera` and select the name saved on Android. A meeting site can remember a separate choice. If an app still shows the previous name, fully quit and reopen it, then select the camera again. The audio source stays **Lensvia Audio**.

Automatic sync uses a separate USB connection that reads only the name. It needs one authorized USB phone with Lensvia open or the webcam enabled. It can start the configured ADB server once at launch. It never requests video or sound. While the tray receiver is running, it chooses the name from its own connection and automatic USB updates pause. The optional login entry applies to your Windows account only. The installer preserves this choice on upgrade.

For a one-time update, run `SyncName.cmd` or choose **Sync camera name** in the tray. With version 1.1 phones or paired network connections, enable the webcam on Android and end any active call first. The receiver also reads the name when you connect for video.

The Windows helper normally launches with the video source and exits after a few seconds without viewers. If a restrictive app prevents launch, start `%LOCALAPPDATA%\SeliaCam\SeliaCam.exe` manually before opening the camera. The icon in the notification area shows the connection and frame rate.

### Other Windows connections

| Mode | Setup |
| --- | --- |
| Wi-Fi, paired over USB | Put both devices on the same local network. Select **Wi-Fi** and enable the webcam. With USB debugging connected, open the PC camera once. The receiver gets pairing information over the cable. The video travels over Wi-Fi. You can now unplug. |
| Wi-Fi without debugging | Choose **Wi-Fi** and enable the webcam. Tap **Pair without ADB**. Open the Windows helper manually and choose **Pair manually** from its tray menu. Enter the phone address and PIN. Compare the fingerprint on both screens before confirming. Then open the PC camera. |
| USB without debugging | Enable USB tethering in Android first. Choose **Tether** and follow the manual pairing steps above. This creates a network over USB and can also share the phone's mobile data. Availability depends on the device and carrier. |
| Wireless debugging | For an existing authorized wireless ADB connection, select **USB** on the phone, launch the helper manually and check **Use connected wireless ADB** in its tray menu. Open the PC camera. Lensvia does not enable network debugging. |

Network pairing needs a private IPv4 address and TCP port 47562 reachable from the PC. Guest networks may isolate devices. Pair again if the address changes. The PC remembers one phone. Use **Forget paired computers** on Android to invalidate network access. The USB method trusts the phone's existing ADB authorizations separately.

## Camera and sound

- Tap the lens button for a specific camera or one of two presets. **Best quality** prioritizes video resolution and then uses supported frame rates, autofocus and sensor characteristics. **Highest FPS** prioritizes frame rate and prefers 720p on a tie to reduce encoder load. Both use the camera's advertised capabilities within the 1080p30 pipeline. They do not measure sharpness or benchmark every camera.
- The camera API can expose fewer lenses than the manufacturer's camera app. Some IDs are virtual combinations of sensors. Zoom, exposure compensation, focus lock, white balance lock and stabilization depend on hardware support.
- For a detailed picture over USB, try **1080p**, **30 fps** and **16 Mb/s**. Choose 720p at 6 Mb/s on older phones. The nearest supported encoder size may be used. Rotation and mirror apply to the transmitted image.
- While waiting, the phone shows the requested settings. After the first second of video it shows the encoded resolution, frame rate and measured video bitrate. These numbers describe the outgoing stream. A meeting app can request a smaller image or compress it again.
- On a congested link Lensvia can temporarily lower the encoder bitrate and gradually recover up to the configured target. This leaves your saved settings intact. Changing the bitrate during a call works in place on compatible encoders. Other encoders may need to reconnect.
- Turn on **Mic** only if you want to send audio. Select **Lensvia Audio** in a DirectShow client while the video camera is running. It supplies mono PCM at 48 kHz. Audio-only capture stays silent. Windows apps that require a system microphone or WASAPI need a separate microphone.
- The foreground notification lets you stop the webcam while using other apps. Disabling the preview saves display work. Android or a vendor power manager can still stop background applications. Other apps may require exclusive use of the camera.
- Choose a theme in **Video settings → Appearance**. The app includes English and Czech.

## How the Windows receiver works

The Android app processes Camera2 frames with OpenGL ES on the phone and draws them to a MediaCodec input surface and the optional preview. It sends H.264 access units directly to the receiver. USB debugging uses an ADB connection to a local abstract socket restricted to the shell user. This mode opens no LAN listener. Network modes use TLS 1.2 with certificate pinning and a random client credential. The manual pairing PIN expires after two minutes or five attempts. Windows stores the credential with DPAPI for the current user.

Windows Media Foundation decodes the video to a shared NV12 buffer. An in-process DirectShow filter publishes YUY2 to each viewer. A separate bounded ring buffer carries optional PCM audio. Local applications in the same Windows account are within the trust boundary. Lensvia has no cloud service, analytics or recording feature. A client preview counts as camera use.

Windows offers 1080p first when the client has no size preference. Clients can still pick 720p or 360p. For best detail match the phone and client resolutions. At native resolution the filter preserves luma and interpolates color between neighboring NV12 rows. It averages brightness and color when reducing between the three standard sizes. When enlarging the image it reuses scaled rows and rounds only at the final output. If the previous frame would repeat, it can wait up to 12 ms for the decoder within the current frame interval. It keeps only the latest image.

Android assembles each H.264 frame and its 13-byte header in one reusable buffer. The capture callback releases the codec buffer before writing the packet. The same wire format works over USB, Wi-Fi and tethering with existing receivers.

This is a user-mode DirectShow source. It works with compatible x64 clients. Applications that only accept hardware UVC devices, 32-bit filters or Media Foundation camera sources may not list it. It does not replace the phone's USB firmware.

To remove the Windows component, close camera clients and the tray helper, run `%LOCALAPPDATA%\SeliaCam\Uninstall.cmd`, then delete that folder. You can revoke USB debugging authorizations in Android's developer options.

## Build and test

Use JDK 17, Android SDK 36 and the included Gradle wrapper. Build a debug APK with `gradlew.bat :app:assembleDebug` or run `./gradlew :app:assembleDebug` on Linux.

The build downloads the versioned model files and verifies their SHA-256 values in [vision.gradle](app/vision.gradle). This script also replaces the statistics factory with MediaPipe’s no-op logger and excludes the transport library. Test builds use separate, checksum-verified MediaPipe test photos. Only the instrumentation APK includes these photos. The [third-party notices](app/src/main/assets/licenses/NOTICE.txt) ship with the Android app.

Before publishing an Android release, commit the version changes and start from a clean checkout of the commit you will tag. Run `gradlew.bat :app:clean :app:assembleRelease :app:lintRelease` and sign the unsigned APK with your own Android signing key. Keep the final APK and signing outputs outside the checkout. Run both checks on the file you will upload.

```bat
apksigner verify --verbose --print-certs ..\Lensvia.apk
python tests\verify_apk_revision.py ..\Lensvia.apk
```

Stop if either check fails or the signing certificate differs from the expected release certificate. The Python 3 check compares the embedded Git revision with the current commit. It cannot prove that the packaged code came from that commit.

To check the GPU and network connections on an Android test device, install the debug app and its test APK. Use a disposable debug installation. The tests clear debug reaction files. Synthetic color patches test orientation, selective yellow reduction, animated grain, stacked effects, strength and saved adjustments. The motion tests check gestures and an expression on test photos, person segmentation, a two-frame GIF and the outgoing video surface. A TLS test on the device's loopback interface checks pairing, name queries, login deadlines, concurrent connections, a synthetic video packet and revocation. The default tests do not open the camera or microphone.

```bat
gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest
adb -s SERIAL install -r -t app/build/outputs/apk/debug/app-debug.apk
adb -s SERIAL install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s SERIAL shell am instrument -w com.majkeylab.seliacam.debug.test/com.majkeylab.seliacam.PictureTest
```

On Windows, install the Visual Studio C++ desktop build tools, Windows SDK and .NET Framework 4.8. Run `windows\build.cmd` from the repository root. The output is in `build\windows`. The client uses Windows components at runtime. FFmpeg and Python 3 are needed only for the synthetic decoder tests.

Run `tests\verify.cmd` to rebuild Windows components and check USB name requests, expired video demand, H.264 packet handling, bitrate recovery, both DirectShow filters, audio buffering, scaling, frame notifications, stale frame handling and decoded pixels at three resolutions. The tests use synthetic data. They do not register devices or open the phone camera.

The [portable receiver tests](https://github.com/Majkey25/SeliaCam/actions/workflows/receiver.yml) run on Ubuntu and macOS with a synthetic H.264 source and simulated virtual camera. They check decoding, orientation, stalled reads, packet limits, pairing, name parsing and cleanup. Native OBS and v4l2loopback output still need hardware testing.

When updating Gradle, verify the distribution and wrapper JAR against the [Gradle checksums](https://gradle.org/release-checksums/). Update `distributionSha256Sum` with the distribution URL. For receiver CI, keep the full action commit IDs and release comments together. Update [.github/receiver-requirements.txt](.github/receiver-requirements.txt) with the PyPI SHA-256 values for the supported Python 3.12 wheels when changing test dependencies. The installer uses the wider ranges in [desktop/requirements.txt](desktop/requirements.txt).

For 1.2, we switched between **SeliaCam** and **HUAWEI YAL-L21** on a Huawei running Android 10 with the camera off. Windows 11 reported both changes in the DirectShow device list without a manual sync.

The first release was tested with a Huawei YAL-L21 on Android 10 and Windows 11 x64. Live checks covered USB video and sound in FFmpeg, USB video in Chromium, TLS Wi-Fi video, background capture, and rear torch state while streaming. USB tethering, wireless ADB and Android 5 hardware still need real-device testing.

## License

Lensvia source is under the [MIT license](LICENSE). The Gradle wrapper is distributed under [Apache 2.0](https://github.com/gradle/gradle/blob/v8.13.0/LICENSE). Android SDK Platform-Tools are not bundled.
