"""Lensvia receiver for Linux and macOS. No recording or network listener."""
import argparse
import base64
import contextlib
import getpass
import hashlib
import hmac
import ipaddress
import re
import socket
import ssl
import struct
import subprocess
import sys
import time
import unicodedata
import warnings

import av
import numpy as np

PRIVATE = tuple(map(ipaddress.ip_network, ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")))
HEADER = struct.Struct(">iqB")


def line(sock):
    data = bytearray()
    while len(data) < 270:
        b = sock.recv(1)
        if b == b"\n":
            return bytes(data)
        if not b or not 32 <= b[0] <= 126:
            break
        data.extend(b)
    raise ValueError("Invalid response. Enable Lensvia on Android.")


def label(reply):
    if not reply.startswith(b"NAME "):
        raise ValueError("Missing camera name")
    name = base64.b64decode(reply[5:], validate=True).decode()
    if (not name.replace("\u200d", "").strip() or len(name.encode("utf-16-le")) > 126 or
            any(unicodedata.category(c) in ("Cc", "Cf", "Zl", "Zp") for c in name if c != "\u200d")):
        raise ValueError("Invalid camera name")
    return name


def remove_temporary(command, resource):
    # A disconnected phone may already have released its forward. Warn only
    # about the resource we allocated and preserve any original stream error.
    try:
        subprocess.run(command, timeout=5, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    except (OSError, subprocess.SubprocessError):
        print(f"Lensvia could not confirm removal of {resource}. Check whether it is still active.",
              file=sys.stderr)


@contextlib.contextmanager
def adb(serial):
    args = ["adb", "-s", serial] if serial else ["adb", "-d"]
    port = subprocess.check_output(args + ["forward", "tcp:0", "localabstract:com.majkeylab.seliacam.v1"],
                                   timeout=10, text=True).strip()
    if not port.isdecimal() or not 0 < int(port) <= 65535:
        raise ValueError("ADB did not allocate a port")
    try:
        yield ("127.0.0.1", int(port))
    finally:
        remove_temporary(args + ["forward", "--remove", "tcp:" + port], "ADB forward tcp:" + port)


def private(address):
    ip = ipaddress.IPv4Address(address)
    if not any(ip in block for block in PRIVATE):
        raise ValueError("Use the phone's private IPv4 address")
    return str(ip)


@contextlib.contextmanager
def tls(ip, pin):
    # Android uses a self-signed certificate. Pin the exact DER certificate before sending secrets.
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE
    with socket.create_connection((private(ip), 47562), 4) as raw, ctx.wrap_socket(raw) as sock:
        actual = hashlib.sha256(sock.getpeercert(binary_form=True)).digest()
        if pin is not None and not hmac.compare_digest(actual, pin):
            raise ValueError("Phone certificate changed. Pair again.")
        yield sock, actual


def pairing(reply, expected_ip=None, expected_pin=None):
    if len(reply.split()) != 4:
        raise ValueError("Pairing failed")
    prefix, ip, encoded, token = reply.split()
    ip = private(ip.decode("ascii"))
    pin = base64.b64decode(encoded, validate=True)
    if (prefix != b"PAIR" or len(pin) != 32 or len(token) != 44 or
            len(base64.b64decode(token, validate=True)) != 32 or
            expected_ip is not None and (expected_ip != ip or pin != expected_pin)):
        raise ValueError("Phone pairing details did not match")
    return ip, pin, token


def manual(ip):
    ip = private(ip)
    with tls(ip, None) as (_, pin):
        print("Phone fingerprint", pin[:8].hex(" ", 2).upper())
    if input("Does this match the phone exactly? [y/N] ").strip().lower() != "y":
        raise ValueError("Cancelled")
    # getpass can fall back to echoed stdin. Stop before it reads the PIN.
    with warnings.catch_warnings():
        warnings.simplefilter("error", getpass.GetPassWarning)
        try:
            code = getpass.getpass("Phone PIN (8 digits) ")
        except getpass.GetPassWarning:
            raise RuntimeError("Pairing requires a terminal with hidden input. Open a terminal and retry.") from None
    if not re.fullmatch("[0-9]{8}", code):
        raise ValueError("Invalid PIN")
    with tls(ip, pin) as (sock, _):
        sock.sendall(b"!" + code.encode("ascii"))
        return pairing(line(sock), ip, pin)


@contextlib.contextmanager
def connect(args):
    with contextlib.ExitStack() as stack:
        if args.wifi:
            credentials = manual(args.wifi)
        else:
            local = stack.enter_context(adb(args.serial))
            with socket.create_connection(local, 4) as sock:
                sock.sendall(b"N")
                name = label(line(sock))
            if args.name_only:
                yield name, None
                return
            sock = stack.enter_context(socket.create_connection(local, 4))
            # W never requests pairing credentials over a wireless ADB transport.
            sock.sendall(b"W" if args.serial else b"S")
            try:
                reply = line(sock)
            except ValueError as exc:
                if args.serial:
                    raise ValueError("Choose USB on Android for wireless debugging") from exc
                raise
            if reply == b"USB":
                yield name, sock
                return
            if args.serial:
                raise ValueError("Choose USB on Android for wireless debugging")
            credentials = pairing(reply)
            stack.close()  # The ADB forward is no longer needed, even if USB is disconnected.
        ip, pin, token = credentials
        with tls(ip, pin) as (sock, _):
            sock.sendall(b"?" + token)
            name = label(line(sock))
        if args.name_only:
            yield name, None
            return
        with tls(ip, pin) as (sock, _):
            sock.sendall(token)
            if line(sock) not in (b"WIFI", b"TETHER"):
                raise ValueError("Unexpected network mode")
            yield name, sock


def packets(sock, video_deadline):
    # Keep both TLS directions on one thread. Never queue old frames behind a slow consumer.
    sock.settimeout(0.18)
    next_beat = 0

    def read(size):
        nonlocal next_beat
        buf = bytearray(size)
        pos = 0
        while pos < size:
            now = time.monotonic()
            if now >= video_deadline():
                raise TimeoutError("Phone stopped sending frames")
            if now >= next_beat:
                sock.sendall(b"\x01")
                next_beat = now + .23
            try:
                n = sock.recv_into(memoryview(buf)[pos:])
            except socket.timeout:
                continue
            if not n:
                raise EOFError("Phone disconnected or stream settings changed")
            pos += n
        return buf

    while True:
        size, pts, flags = HEADER.unpack(read(HEADER.size))
        if -1920 <= size < 0 and size % 2 == 0:
            yield None, read(-size)
        elif 0 < size <= 4 * 1024 * 1024 and flags < 8 and pts >= 0:
            yield flags, read(size)
        else:
            raise ValueError("Invalid frame header")


def picture(frame, flags, width, height):
    if frame.width > 1920 or frame.height > 1080:
        raise ValueError("Unsupported resolution")
    w, h = (frame.height, frame.width) if flags & 1 else (frame.width, frame.height)
    scale = min(width / w, height / h)
    w, h = round(w * scale), round(h * scale)
    rgb = frame.reformat(width=h if flags & 1 else w, height=w if flags & 1 else h,
                         format="rgb24").to_ndarray()
    image = np.rot90(rgb, -(flags & 3))
    if flags & 4:
        image = image[:, ::-1]
    if (w, h) == (width, height):
        return np.ascontiguousarray(image)
    result = np.zeros((height, width, 3), dtype=np.uint8)
    x, y = (width - w) // 2, (height - h) // 2
    result[y:y+h, x:x+w] = image
    return result


@contextlib.contextmanager
def output(name, device):
    if sys.platform == "darwin":
        if device:
            raise ValueError("--device is only for Linux")
        yield "obs", None
    elif sys.platform.startswith("linux"):
        if device:
            if not re.fullmatch(r"/dev/video[0-9]+", device):
                raise ValueError("Expected a v4l2loopback device path")
            yield "v4l2loopback", device
            return
        short = name.encode()[:31].decode(errors="ignore").strip() or "Lensvia"
        try:
            path = subprocess.check_output(["v4l2loopback-ctl", "add", "-x", "1", "-n", short],
                                           timeout=5, text=True).strip()
        except (OSError, subprocess.SubprocessError) as exc:
            raise RuntimeError("Cannot create loopback camera. Check v4l2loopback permissions "
                               "or pass --device /dev/videoN for an existing loopback.") from exc
        if not re.fullmatch(r"/dev/video[0-9]+", path):
            raise ValueError("Could not identify the new loopback device")
        try:
            yield "v4l2loopback", path
        finally:
            remove_temporary(["v4l2loopback-ctl", "delete", path], "temporary camera " + path)
    else:
        raise ValueError("Use the native receiver on Windows")


def stream(sock, name, args):
    import pyvirtualcam

    decoder = av.CodecContext.create("h264", "r")
    decoder.thread_count = 1
    decoder.options = {"max_pixels": str(1920 * 1088)}
    camera = audio = None
    deadline = time.monotonic() + 11
    with contextlib.ExitStack() as stack:
        for flags, data in packets(sock, lambda: deadline):
            if time.monotonic() >= deadline:
                raise TimeoutError("Phone stopped sending decodable video")
            if flags is None:
                if args.audio_output:
                    if audio is None:
                        import sounddevice as sd
                        audio = stack.enter_context(sd.RawOutputStream(
                            device=args.audio_output, channels=1, samplerate=48000, dtype="int16",
                            blocksize=960))
                    # The same thread reads video and sends heartbeats. Keep only
                    # the newest mono PCM16 samples the device can accept now.
                    capacity = audio.write_available * 2
                    if capacity > 0:
                        audio.write(data[-capacity:])
                continue
            for frame in decoder.decode(av.Packet(data)):
                if camera is None:
                    backend, device = stack.enter_context(output(name, args.device))
                    camera = stack.enter_context(pyvirtualcam.Camera(
                        width=frame.width, height=frame.height, fps=30, backend=backend, device=device))
                    print("Virtual camera ready:", camera.device, flush=True)
                camera.send(picture(frame, flags, camera.width, camera.height))
                deadline = time.monotonic() + 4


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--wifi", metavar="IP", help="pair using the PIN on Android")
    mode.add_argument("--serial", help="select one already authorized ADB transport")
    parser.add_argument("--name-only", action="store_true", help="read only the phone's label")
    parser.add_argument("--device", help="use an existing Linux loopback device such as /dev/video10")
    parser.add_argument("--audio-output", help="send optional microphone audio to this virtual audio output")
    args = parser.parse_args()
    if args.audio_output and not args.name_only:
        try:
            import sounddevice as sd
            sd.check_output_settings(device=args.audio_output, channels=1, samplerate=48000, dtype="int16")
        except (ImportError, OSError, ValueError, RuntimeError) as exc:
            parser.error(f"Install sounddevice and select a 48 kHz virtual audio output. {exc}")
    with connect(args) as (name, sock):
        print("Android camera name:", name, flush=True)
        if sock is not None:
            stream(sock, name, args)


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        pass
    except (OSError, EOFError, ValueError, RuntimeError, subprocess.SubprocessError, av.FFmpegError) as error:
        sys.exit(f"Lensvia stopped. {error}")
