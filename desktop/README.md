# SeliaCam for Linux and macOS

Use an Android phone running SeliaCam 1.1 or later. Set the lens, zoom, light, video quality, rotation, mirroring, microphone and preferred camera name on the phone. The computer needs a virtual camera driver and this receiver.

**Starting the receiver requests video immediately.** The rear light defaults to on during capture. Closing the meeting alone does not stop this receiver. Press Ctrl+C in the terminal or tap **Stop** on the phone. To check the name alone, use `python seliacam.py --name-only`.

## Install the receiver

Extract [the portable zip](https://github.com/Majkey25/SeliaCam/releases/latest/download/SeliaCam-Linux-macOS.zip) and open a terminal in the folder containing `seliacam.py`. Use Python 3.12 with pip and venv. For USB or wireless debugging, also install [Android SDK Platform-Tools](https://developer.android.com/tools/releases/platform-tools) and put `adb` on PATH.

```sh
python3.12 -m venv .venv
. .venv/bin/activate
python -m pip install --only-binary=:all: -r requirements.txt
```

Activate the environment again with `. .venv/bin/activate` in a new terminal. Install the virtual camera once for your operating system.

## Linux

Install the [v4l2loopback module and utilities](https://github.com/v4l2loopback/v4l2loopback) for your current kernel. On Debian or Ubuntu with matching kernel headers, use the following commands.

```sh
sudo apt install v4l2loopback-dkms v4l2loopback-utils
sudo modprobe v4l2loopback
```

By default, the receiver asks `v4l2loopback-ctl` to create a device with the name from Android. It needs permission to use the control device and video node. The driver accepts up to 31 UTF-8 bytes for the label. The receiver requests removal of its own temporary device on exit. Close video clients first so they release it.

If creation is restricted, an administrator can create a persistent loopback for the current session. Use the actual path printed by the first command in place of `/dev/video10`.

```sh
sudo v4l2loopback-ctl add -x 1 -n SeliaCam
python seliacam.py --device /dev/video10
```

An existing device keeps its own name. Only use a loopback you control. Run the receiver as your normal user.

## macOS

On macOS 13 or later, install [OBS Studio 30 or later](https://obsproject.com/). In OBS, start the virtual camera once, [approve its camera extension](https://obsproject.com/kb/virtual-camera-troubleshooting) if prompted, then stop it and quit OBS. The receiver sends frames directly to this extension using [pyvirtualcam](https://github.com/letmaik/pyvirtualcam). Select **OBS Virtual Camera** in your video app. macOS uses the extension’s fixed name.

## Connect

Open SeliaCam on Android, choose a connection and tap **Enable webcam**. Start the receiver using one option below. Wait for the virtual camera to appear before opening your video app. If a hardware setting causes Android to restart the stream, restart the receiver. A new session also picks up changes to the camera name.

| Connection | Steps |
| --- | --- |
| USB debugging | Choose **USB**. Connect one phone with a data cable, authorize your computer and run `python seliacam.py`. |
| Wi-Fi with USB pairing | Choose **Wi-Fi**. With both devices on the same LAN, connect authorized USB and run `python seliacam.py`. Disconnect the cable when the stream is live. |
| Wi-Fi without debugging | Choose **Wi-Fi** and **Pair without ADB**. Run `python seliacam.py --wifi 192.168.1.23` with the phone’s actual IP. Verify the displayed fingerprint against Android before entering the one-time PIN. |
| USB tethering | Enable tethering, choose **Tether** and follow the same PIN pairing steps, using the tether address. Tethering may share mobile data. |
| Wireless debugging | For an existing authorized wireless ADB connection, choose **USB** on Android and run `python seliacam.py --serial SERIAL` with the exact transport from `adb devices`. |

Use a terminal that can hide your PIN for manual pairing. If the terminal cannot hide what you type, SeliaCam stops before reading the PIN.

Network pairing uses TLS with a pinned certificate. Allow TCP port 47562 between the two devices on a trusted local network. Credentials stay in memory for the session. Pair again on the next launch.

## Optional audio

Enable **Mic** on the phone and route PCM to a virtual audio output connected to your meeting input, such as a configured PipeWire sink or BlackHole. Install PortAudio for your platform if needed, then run `python -m pip install sounddevice`. Use `python -m sounddevice` to identify a virtual output that accepts 48 kHz mono. Add `--audio-output "OUTPUT NAME"` to your receiver command. Avoid selecting speakers to prevent feedback. Audio is discarded by default.

## Verify without opening a camera

Run `python test_receiver.py -v`. The tests use generated frames, loopback sockets and simulated camera outputs. They do not open physical capture devices, install drivers or use ADB.
