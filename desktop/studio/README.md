# Lensvia Studio for Windows

Studio is an optional USB receiver with local effects for Windows x64. It uses the same camera as the standard Windows receiver. All recognition runs on this PC. Studio does not send audio. Keep Mic and Automatic reactions off in the phone app.

## Install

1. Install the regular Lensvia Windows camera and Android app. Enable USB debugging and authorize the PC on the phone.
2. Install Python 3.12 x64 with the Python launcher. Extract the complete Lensvia-Studio-Windows.zip to a writable folder. Run Setup.cmd once with internet access to install the dependencies in that folder.
3. Run Lensvia Studio.cmd. If the device list is empty, make sure the Android platform tools are installed, run `adb devices`, then click **Obnovit**. Choose the USB device. Studio remembers it.

## Start a call

1. Close any previous call and exit the old tray receiver. Select **USB** in Lensvia on the phone and tap **Enable webcam**.
2. Click **Zapnout kameru** in Studio. Studio will stream the camera even if a meeting is not open. A configured phone light may turn on. **Zrcadlit náhled** mirrors only your own preview.
3. In the meeting app, select the existing virtual camera. Start Studio first. **Vypnout kameru** ends Studio capture. Stop the webcam on the phone when done. A new camera request outside Studio can still start the regular receiver.

## Set up the effects

- Choose a trigger in **Gesto**. Assign an image, a GIF, or **Rozpad na prach**. GIF, JPG and PNG files stay at the selected path. Keep each file under 16 MiB and 50 million decoded pixels across all frames. GIF playback supports up to 500 frames. Avoid large GIFs on low-memory PCs.
- **Kdy skončit** controls the end of the effect. Hold a thumbs-up to keep showing an image. For a snap, briefly touch your thumb to your middle fingertip, separate them quickly, then keep your hand raised. Lower the hand to return. You can also set a four-second timer or choose manual return. Tracking tolerates brief gaps. A prolonged loss of the hand can end the effect.
- **Přehrát reakci** tests a binding during capture. Manual previews of held gestures last four seconds. **Návrat** ends the current effect. Stop capture to edit assignments.
- To capture the empty room, start Studio before joining a meeting. Move your chair away. Click **Vyfotit za 7 s** and leave the shot. Studio stores one PNG on the PC. It estimates small position, exposure and color changes from the room edges. Check your framing and retake the photo after a large change. Without a photo, dust fades to a dark background. **Smazat** deletes the saved background while the camera is off.
- Effects are visual aids. They cannot guarantee privacy. Stop the camera to hide your room. Do not calibrate during a call. Other apps using the camera can see the countdown scene.

The UI is in Czech. Settings and room.png are in `%LOCALAPPDATA%\Lensvia\Studio`. The two MediaPipe models are bundled for offline use. See the included notices and licenses. No training or image upload is required.

## From source

Install the dependencies in requirements.txt. Run the Android Gradle task `:app:prepareModels` and copy the two .task files from app/build/vision/prepareModels to desktop/studio/models. Run `python desktop/studio/studio.py`. For the synthetic suite, run `python desktop/studio/test_studio.py`. Tests use an isolated virtual camera channel on Windows.
