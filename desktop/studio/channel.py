"""The shared channel guard owns no camera, socket or image processing code."""
import ctypes as ct
from ctypes import wintypes as wt
import mmap
import struct
import sys

STOP = 24 + 1920 * 1080 * 3 // 2


class Channel:
    """Exclude the tray receiver while live. Publish only to active virtual camera readers."""
    def __init__(self, namespace="SeliaCam", *, watch=False):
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
        if (ct.get_last_error() == 183) != watch:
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

    def release(self):
        for handle in (self.event, self.gate, self.owner):
            if handle:
                self.k.CloseHandle(handle)

    def close(self):
        # End the current graphs so they cannot silently reopen raw video via --auto.
        # A timeout must not hand the active graphs to the automatic receiver.
        status = self.k.WaitForSingleObject(self.gate, 0xFFFFFFFF)
        if status not in (0, 128):
            raise OSError("Cannot close the virtual camera channel")
        try:
            struct.pack_into("<Q", self.mem, STOP, self.k.GetTickCount64())
            self.mem[:STOP] = bytes(STOP)
        finally:
            self.k.ReleaseMutex(self.gate)
        self.mem.close()
        self.release()


if __name__ == "__main__":
    # On a Studio crash, the pipe closes. Mark the stream stopped before the
    # last receiver mutex handle is released and DirectShow can auto-start.
    channel = Channel(sys.argv[1], watch=True)
    try:
        sys.stdout.buffer.write(b"1")
        sys.stdout.buffer.flush()
        if sys.stdin.buffer.read(1) != b"1":
            channel.close()
        else:
            channel.mem.close()
            channel.release()
    except (BrokenPipeError, OSError):
        channel.close()
