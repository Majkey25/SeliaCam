"""Run with Python 3, FFmpeg and the x64 MSVC developer environment."""
import ctypes
import mmap
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import uuid
from pathlib import Path


def ffmpeg(*args, data=b""):
    return subprocess.check_output(["ffmpeg", "-v", "error", *args, "pipe:1"], input=data)


def exercise(dll, name):
    decoder = ctypes.CDLL(dll)
    ptr, num = ctypes.c_void_p, ctypes.c_int
    decoder.decoderOpen.restype = ptr
    decoder.decoderFeed.argtypes = [ptr, ptr, num, ctypes.c_int64, num, num]
    decoder.decoderClose.argtypes = [ptr]
    decoder.decoderClose.restype = None
    context = decoder.decoderOpen()
    assert context, "decoderOpen failed"
    kernel = ctypes.WinDLL("kernel32")
    kernel.OpenEventW.argtypes = [ctypes.c_ulong, num, ctypes.c_wchar_p]
    kernel.OpenEventW.restype = ptr
    kernel.WaitForSingleObject.argtypes = [ptr, ctypes.c_ulong]
    kernel.ResetEvent.argtypes = kernel.CloseHandle.argtypes = [ptr]
    published = kernel.OpenEventW(0x00100002, False, name[:-3] + ".Published.v1")
    assert published
    memory = mmap.mmap(-1, 32 + 1920 * 1080 * 3 // 2, tagname=name)
    struct.pack_into("<Q", memory, 0, 123)
    try:
        assert decoder.decoderFeed(context, b"x", 1, 0, 45, 0) < 0
        pts = 0
        for width, height in [(640, 360), (1280, 720), (1920, 1080)]:
            data = ffmpeg("-f", "lavfi", "-i", f"testsrc2=s={width}x{height}:r=30",
                          "-frames:v", "12", "-c:v", "libx264", "-preset", "ultrafast",
                          "-tune", "zerolatency", "-x264-params", "aud=1", "-f", "h264")
            units = re.split(rb"(?=\x00\x00\x00\x01\x09)", data)[1:]
            assert len(units) == 12
            size = width * height * 3 // 2
            seen = set()
            for index, unit in enumerate(units):
                rot = (index % 4) * 90
                mirror = (index // 4) % 2
                assert kernel.ResetEvent(published)
                n = decoder.decoderFeed(context, unit, len(unit), pts, rot, mirror)
                assert kernel.WaitForSingleObject(published, 0) == 0
                pts += 33333
                assert n == 1, (width, index, hex(n & 0xFFFFFFFF))
                demand, frame, w, h = struct.unpack_from("<QQII", memory)
                assert (w, h) == ((height, width) if rot % 180 else (width, height))
                assert demand == 123 and frame
                transform = ["null", "transpose=clock", "hflip,vflip", "transpose=cclock"][rot//90]
                if mirror:
                    transform += ",hflip"
                reference = ffmpeg("-f", "h264", "-i", "pipe:0", "-frames:v", "1",
                                   "-vf", f"trim=start_frame={index},{transform}",
                                   "-pix_fmt", "nv12", "-f", "rawvideo", data=data)
                assert memory[24:24+size] == reference, (width, index, rot, mirror)
                seen.add((rot, mirror))
            assert len(seen) == 8
            print(f"{width}x{height}: {len(units)} frames matched, including rotations and flips")
        # A frame larger than the fixed shared buffer must fail without writing.
        oversized = ffmpeg("-f", "lavfi", "-i", "color=s=2048x1080",
                           "-frames:v", "1", "-c:v", "libx264", "-tune", "zerolatency",
                           "-f", "h264")
        before = memory[:]
        assert decoder.decoderFeed(context, oversized, len(oversized), pts, 0, 0) < 0
        assert memory[:] == before
    finally:
        kernel.CloseHandle(published)
        decoder.decoderClose(context)
    assert struct.unpack_from("<Q", memory)[0] == 123 and not any(memory[8:])
    memory.close()


def run():
    here = Path(__file__).resolve().parent
    with tempfile.TemporaryDirectory(dir=here) as folder:
        # Isolate all tests from the real camera and any receiver already running.
        root = Path(folder)
        name = "SeliaCamTest" + uuid.uuid4().hex
        header = (here.parent / "shared.h").read_text().replace("SeliaCam", name)
        (root / "shared.h").write_text(header)
        src = root / "decoder"
        src.mkdir()
        for file in ("decoder.cpp", "build.cmd"):
            shutil.copyfile(here / file, src / file)
        subprocess.run([str(src / "build.cmd"), folder], check=True)
        subprocess.run([sys.executable, __file__, str(root / "SeliaDecode.dll"),
                        "Local\\" + name + ".v1"], check=True)


if __name__ == "__main__":
    if len(sys.argv) > 1:
        exercise(*sys.argv[1:])
    else:
        run()
