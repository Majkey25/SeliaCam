"""USB input and the Windows frame channel defined in windows/shared.h."""
from pathlib import Path
import subprocess
import sys
import re
import socket
import struct
import time

import av
import cv2 as cv
import numpy as np

from lensvia import line, packets
from channel import Channel


def command(sock, msg):
    data = msg.encode("ascii")
    sock.sendall(f"{len(data):04x}".encode() + data)
    if b"".join(sock.recv(1) for _ in range(4)) != b"OKAY":
        raise ConnectionError("Open Lensvia and enable the USB webcam")


def devices():
    with socket.create_connection(("127.0.0.1", 5037), timeout=.6) as sock:
        command(sock, "host:devices-l")
        with sock.makefile("rb") as f:
            data = f.read(int(f.read(4), 16)).decode("ascii")
    result = {}
    for row in data.splitlines():
        parts = row.split()
        if len(parts) < 2 or parts[1] != "device":
            continue
        serial = parts[0]
        if not re.fullmatch(r"[a-zA-Z0-9_-]+", serial) or serial.startswith("emulator-"):
            continue
        model = next((p[6:].replace("_", " ") for p in parts if p.startswith("model:")), serial)
        result[serial] = model
    return result


def frames(serial, stopped):
    if not re.fullmatch(r"[a-zA-Z0-9_-]+", serial):
        raise ValueError("Select one USB phone")
    with socket.create_connection(("127.0.0.1", 5037), timeout=2) as sock:
        command(sock, "host:transport:" + serial)
        command(sock, "localabstract:com.majkeylab.seliacam.v1")
        if stopped.is_set():
            return
        sock.sendall(b"S")
        if line(sock) != b"USB":
            raise ValueError("Switch the phone to USB")
        decoder = av.CodecContext.create("h264", "r")
        decoder.thread_count = 1
        decoder.options = {"max_pixels": str(1920 * 1088)}
        deadline = time.monotonic() + 10
        for flags, data in packets(sock, lambda: 0 if stopped.is_set() else deadline):
            if flags is None:
                raise ValueError("Turn off Mic in Lensvia")
            for frame in decoder.decode(av.Packet(data)):
                if frame.width > 1920 or frame.height > 1080 or frame.width % 2 or frame.height % 2:
                    raise ValueError("Invalid video dimensions")
                deadline = time.monotonic() + 4
                image = frame.to_ndarray(format="bgr24")
                if flags & 3:
                    image = cv.rotate(image, (cv.ROTATE_90_CLOCKWISE, cv.ROTATE_180,
                                             cv.ROTATE_90_COUNTERCLOCKWISE)[(flags & 3) - 1])
                if flags & 4:
                    image = cv.flip(image, 1)
                yield image, flags


def nv12(image):
    h, w = image.shape[:2]
    size = h * w
    if max(h, w) > 1920 or min(h, w) > 1080 or w % 2 or h % 2:
        raise ValueError("Invalid output size")
    yuv = cv.cvtColor(image, cv.COLOR_BGR2YUV_I420).reshape(-1)
    # Interleave the two planar chroma channels with OpenCV's packed merge.
    u, v = yuv[size:].reshape(2, h // 2, w // 2)
    yuv[size:] = cv.merge((u, v)).ravel()
    return yuv


class Publisher(Channel):
    def __init__(self, namespace="SeliaCam"):
        super().__init__(namespace)
        try:
            self.guard = subprocess.Popen(
                [str(Path(sys.executable).with_name("python.exe")), "-I", "-B",
                 str(Path(__file__).with_name("channel.py")), namespace],
                stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                creationflags=subprocess.CREATE_NO_WINDOW)
            if self.guard.stdout.read(1) != b"1":
                self.guard.communicate()
                raise OSError("Unable to protect the virtual camera")
        except Exception:
            super().close()
            raise

    def send(self, image, acquired=None):
        if acquired is None:
            acquired = time.monotonic()
        demand, = struct.unpack_from("<Q", self.mem)
        if not demand or not 0 <= self.k.GetTickCount64() - demand < 700:
            return False
        pixels = nv12(image)
        h, w = image.shape[:2]
        if self.k.WaitForSingleObject(self.gate, 5) not in (0, 128):
            return False
        try:
            age = max(0, round((time.monotonic() - acquired) * 1000))
            if age > 250:
                return False
            self.mem[24:24 + pixels.size] = memoryview(pixels)
            struct.pack_into("<QII", self.mem, 8, self.k.GetTickCount64() - age, w, h)
            self.k.SetEvent(self.event)
            return True
        finally:
            self.k.ReleaseMutex(self.gate)

    def close(self):
        try:
            super().close()
        finally:
            self.guard.communicate(b"1")
