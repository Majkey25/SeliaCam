"""USB input and the Windows frame channel defined in windows/shared.h."""
import ctypes as ct
from ctypes import wintypes as wt
import mmap
import re
import socket
import struct
import time

import av
import cv2 as cv
import numpy as np

from lensvia import line, packets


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
                    image = np.rot90(image, -(flags & 3))
                if flags & 4:
                    image = image[:, ::-1]
                yield np.ascontiguousarray(image)


def nv12(image):
    h, w = image.shape[:2]
    size = h * w
    if max(h, w) > 1920 or min(h, w) > 1080 or w % 2 or h % 2:
        raise ValueError("Invalid output size")
    yuv = cv.cvtColor(image, cv.COLOR_BGR2YUV_I420).reshape(-1)
    uv = yuv[size:].reshape(2, -1).T.copy()
    yuv[size:] = uv.ravel()
    return yuv


STOP = 24 + 1920 * 1080 * 3 // 2


class Publisher:
    """Exclude the tray receiver while live. Publish only to active virtual camera readers."""
    def __init__(self, namespace="SeliaCam"):
        self.k = k = ct.WinDLL("kernel32", use_last_error=True)
        for name, result, args in (
                ("CreateMutexW", wt.HANDLE, (ct.c_void_p, wt.BOOL, wt.LPCWSTR)),
                ("CreateEventW", wt.HANDLE, (ct.c_void_p, wt.BOOL, wt.BOOL, wt.LPCWSTR)),
                ("WaitForSingleObject", wt.DWORD, (wt.HANDLE, wt.DWORD)),
                ("ReleaseMutex", wt.BOOL, (wt.HANDLE,)), ("SetEvent", wt.BOOL, (wt.HANDLE,)),
                ("CloseHandle", wt.BOOL, (wt.HANDLE,)), ("GetTickCount64", ct.c_uint64, ())):
            fn = getattr(k, name)
            fn.restype, fn.argtypes = result, args
        key = "Local\\" + namespace
        self.owner = k.CreateMutexW(None, False, key + ".Receiver.v1")
        if not self.owner:
            raise OSError("Receiver mutex unavailable")
        if ct.get_last_error() == 183:
            k.CloseHandle(self.owner)
            raise FileExistsError("Another receiver is running")
        self.gate = k.CreateMutexW(None, False, key + ".Mutex.v1")
        self.event = k.CreateEventW(None, True, False, key + ".Published.v1")
        try:
            if not self.gate or not self.event:
                raise OSError("Frame channel unavailable")
            self.mem = mmap.mmap(-1, STOP + 8, tagname=key + ".v1")
        except Exception:
            self.release()
            raise

    def send(self, image):
        demand, = struct.unpack_from("<Q", self.mem)
        if not demand or not 0 <= self.k.GetTickCount64() - demand < 700:
            return False
        pixels = nv12(image)
        h, w = image.shape[:2]
        if self.k.WaitForSingleObject(self.gate, 5) not in (0, 128):
            return False
        try:
            self.mem[24:24 + pixels.size] = memoryview(pixels)
            struct.pack_into("<QII", self.mem, 8, self.k.GetTickCount64(), w, h)
            self.k.SetEvent(self.event)
            return True
        finally:
            self.k.ReleaseMutex(self.gate)

    def release(self):
        for handle in (self.event, self.gate, self.owner):
            if handle:
                self.k.CloseHandle(handle)

    def close(self):
        # End the current graphs so they cannot silently reopen raw video via --auto.
        if self.k.WaitForSingleObject(self.gate, 1000) in (0, 128):
            try:
                struct.pack_into("<Q", self.mem, STOP, self.k.GetTickCount64())
                self.mem[:STOP] = bytes(STOP)
            finally:
                self.k.ReleaseMutex(self.gate)
        self.mem.close()
        self.release()
