"""Synthetic Studio checks. No ADB device, microphone or camera is opened."""
import os
from pathlib import Path
import struct
import sys
import tempfile
import threading
import time
import unittest
from unittest.mock import patch

import cv2 as cv
import numpy as np
from PIL import Image

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from bridge import Publisher, nv12
from channel import STOP
from effects import align, DARK, Dust, Media
from engine import Effect, Session, Timeline, read_room, save_room
from gestures import Gestures, Sample


class StudioTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)

    def test_thumb_hold_and_release(self):
        g = Gestures()
        thumb = Sample("thumb", 1, .5)
        for t, pose, expected in [(0, thumb, ""), (.25, thumb, "thumb"), (1, thumb, "thumb"),
                                  (1.1, Sample(), "thumb"), (1.2, thumb, "thumb"),
                                  (1.6, Sample(), "")]:
            self.assertEqual(g.update(pose, t, {"thumb"}), expected)
        state = Timeline()
        rules = {"thumb": {"end": "hold", "effect": "file"}}
        self.assertEqual(state.step(0, "thumb", rules), "thumb")
        self.assertEqual(state.step(23, "thumb", rules), "thumb")
        self.assertEqual(state.step(24, "", rules), "")

    def test_snap_release_tracks_height_even_if_pose_changes(self):
        g = Gestures()
        for t, gap, y, expected in [(0, .1, .2, ""), (.1, .1, .2, ""), (.2, .8, .2, "snap"),
                                    (.35, -1, 1, "snap"), (.52, .9, .3, "snap"),
                                    (.87, .8, .9, "snap"), (1.1, .6, .9, "")]:
            self.assertEqual(g.update(Sample("palm", gap, y), t, {"snap", "palm"}), expected)
        g = Gestures()
        for t, gap in [(0, .1), (.15, .12), (1.4, .9)]:
            self.assertEqual(g.update(Sample("", gap, .3), t, {"snap"}), "")

    def test_fist_to_thumb_is_not_snap(self):
        for fist in (Sample("fist", .22, .45), Sample("", .21, .5, extended=False)):
            gates = Gestures()
            thumb = Sample("thumb", .9, .45)
            for t, pose, expected in [(0, fist, ""), (.1, fist, ""), (.2, thumb, ""), (.45, thumb, "thumb"),
                                      (.81, Sample("thumb", .94, .42, score=.5), "thumb")]:
                self.assertEqual(gates.update(pose, t, {"thumb", "snap"}), expected)

    def test_curled_release_and_rotated_wrist(self):
        gates = Gestures()
        for t in (0, .1):
            gates.update(Sample("", .15, .20), t, {"snap"})
        self.assertEqual(gates.update(Sample("", .81, .2, extended=False), .2, {"snap"}), "snap")
        for t in (.4, .7, 1.1):
            self.assertEqual(gates.update(Sample("", .8, .75), t, {"snap"}, 1), "snap")
        self.assertEqual(gates.update(Sample(), 1.8, {"snap"}, 1), "")

    def test_fist_cancels_pending_pinch_before_thumb(self):
        for fist in (Sample("fist", .22, .45), Sample("", .21, .5, extended=False)):
            gates = Gestures()
            pinch, thumb = Sample("", .1, .4), Sample("thumb", .9, .45)
            for t, pose in [(0, pinch), (.1, pinch), (.2, fist), (.3, thumb), (.55, thumb)]:
                self.assertEqual(gates.update(pose, t, {"thumb", "snap"}), "thumb" if t == .55 else "")

    def test_snap_low_in_frame_ends_at_bottom(self):
        gates = Gestures()
        for t in (0, .1):
            gates.update(Sample("", .15, .80), t, {"snap"})
        self.assertEqual(gates.update(Sample("", .8, .80), .2, {"snap"}), "snap")
        for t in (.4, .6, .8):
            result = gates.update(Sample("", .8, .98), t, {"snap"})
        self.assertEqual(result, "")

    def test_manual_return_discards_late_inference(self):
        session = Session("mock", {"thumb": {"effect": "file"}}, self.root / "room.png")
        session.latest = time.monotonic(), np.zeros((128, 128, 3), np.uint8), 0
        def delayed(*args):
            session.ignore_before = time.monotonic()
            session.stop.set()
            return Sample("thumb", 1, .6)
        with patch("engine.Vision") as model, patch("engine.Gestures.update", return_value="thumb"):
            model.return_value.read.side_effect = delayed
            session.recognize()
        self.assertEqual(session.gesture, "")
        session.stop.clear()
        session.gesture = "thumb"
        with patch("engine.Vision") as model:
            model.return_value.read.side_effect = delayed
            session.recognize()
        self.assertEqual(session.gesture, "thumb")

    def test_first_miss_after_reconnect_preserves_snap(self):
        session = Session("mock", {"snap": {"effect": "dust"}}, self.root / "room.png")
        session.latest = time.monotonic(), np.zeros((128, 128, 3), np.uint8), 0
        session.reconnecting.set()
        gates = Gestures()
        gates.active, gates.orientation = "snap", 0
        def miss(*args):
            session.stop.set()
            return Sample()
        with patch("engine.Vision") as model, patch("engine.Gestures", return_value=gates):
            model.return_value.read.side_effect = miss
            session.recognize()
        self.assertEqual(session.gesture, "snap")
        later = time.monotonic() + 1
        gates.resume(later)
        self.assertEqual(gates.update(Sample(), later, {"snap"}), "")

    def test_video_stall_without_disconnect_grants_one_grace_interval(self):
        image = np.zeros((128, 128, 3), np.uint8)
        def stream(*args):
            yield image, 0
        s = Session("mock", {"snap": {"effect": "dust"}}, self.root / "room.png", stream)
        s.latest = time.monotonic() - 1, image, 0
        s.camera()
        self.assertTrue(s.reconnecting.is_set())

    def test_return_cancels_pending_thumb_and_preserves_held_thumb(self):
        gates = Gestures()
        thumb = Sample("thumb", 1, .5)
        def update(t, sample):
            return gates.update(sample, t, {"thumb"}, ignore_before=1.1 if t < 2 else 2.1)
        gates.update(thumb, 1, {"thumb"})
        self.assertEqual(update(1.3, thumb), "")
        self.assertEqual(update(1.6, thumb), "")
        self.assertEqual(update(1.7, Sample()), "")
        self.assertEqual(update(1.75, thumb), "")
        self.assertEqual(update(1.99, thumb), "thumb")
        self.assertEqual(update(2.33, Sample()), "thumb")
        self.assertEqual(update(2.5, thumb), "thumb")
        self.assertEqual(update(2.9, Sample()), "")

    def test_timer_and_manual_do_not_retrigger(self):
        for end in ("timer", "manual"):
            rules = {"thumb": {"effect": "dust", "end": end}}
            state = Timeline()
            self.assertEqual(state.step(0, "thumb", rules), "thumb")
            self.assertEqual(state.step(1, "", rules), "thumb")
            self.assertEqual(state.step(5, "thumb", rules), "thumb" if end == "manual" else "")
            self.assertEqual(state.step(6, "thumb", rules, ""), "")
            self.assertEqual(state.step(8, "thumb", rules), "")

    def test_slow_negative_samples_release_gestures(self):
        g = Gestures()
        for key in ("thumb", "snap"):
            g.active, g.seen, g.last = key, 1, 1
            self.assertEqual(g.update(Sample(), 1.75, {key}), "")

    def test_held_snap_stays_opaque_after_rotation_and_updates_light(self):
        live = np.full((90, 160, 3), 255, np.uint8)
        effect = Effect()
        for i in range(13):
            effect.render(live, i / 10, True, None)
        rotated = np.ascontiguousarray(np.rot90(live))
        room = np.full_like(rotated, 81)
        self.assertTrue((effect.render(rotated, 1.3, True, None) == DARK).all())
        self.assertLess(effect.render(rotated, 1.4, True, room).max(), 100)
        self.assertTrue(np.array_equal(effect.render(rotated, 1.8, True, room), room))

    def test_media_and_opaque_padding(self):
        p = self.root / "image.png"
        Image.new("RGBA", (16, 8), (255, 0, 0, 0)).save(p)
        self.assertTrue((Media(p).frame(8, 320, 240) == DARK).all())
        Image.new("RGB", (16, 8), "red").save(p, "JPEG")
        result = Media(p).frame(3, 80, 80)
        self.assertEqual(tuple(result[0, 0]), DARK)
        self.assertGreater(result[40, 40, 2], 245)
        Image.new("RGB", (8, 8), "red").save(p, "GIF", save_all=True, duration=100,
                                              append_images=[Image.new("RGB", (8, 8), "blue")])
        gif = Media(p)
        self.assertEqual([gif.frame(t, 48, 48)[0, 0, 2] for t in (0, .12, 12.02)], [255, 0, 255])
        p.write_bytes(b"malformed")
        with self.assertRaises(OSError):
            Media(p)

    def test_alignment_and_no_live_content(self):
        room = np.random.default_rng(42).integers(15, 205, (360, 640, 3), dtype=np.uint8)
        frame = np.roll(room, (5, 9), (0, 1)) + 15
        frame[60:, 200:450] = 0
        fitted, ok = align(room, frame)
        self.assertIsNone(align(room, np.rot90(frame))[0])
        self.assertTrue(ok)
        self.assertLess(float(cv.absdiff(fitted, frame)[20:, 20:180].mean()), 10)
        self.assertGreater(fitted[120:300, 240:420].mean(), 85)
        disk = self.root / "room.png"
        save_room(disk, room)
        self.assertTrue(np.array_equal(read_room(disk), room))
        dust = Dust(frame, fitted)
        self.assertIs(dust.draw(frame, fitted, 0), frame)
        self.assertIs(dust.draw(frame, fitted, 1), fitted)
        self.assertTrue(np.any(dust.draw(frame, fitted, .6) != frame))
        effect = Effect()
        for i in range(31):
            shown = effect.render(frame, i * .1, True, fitted)
        self.assertIs(shown, fitted)
        for i in range(10):
            shown = effect.render(frame, 3.1 + i * .1, False, fitted)
        self.assertIs(shown, frame)

    def test_nv12_preserves_luma_and_interleaves_chroma(self):
        rng = np.random.default_rng(42)
        for h, w in [(2, 2), (22, 18), (160, 90), (1080, 1920)]:
            with self.subTest(height=h, width=w):
                image = rng.integers(0, 256, (h, w, 3), dtype=np.uint8)
                planar = cv.cvtColor(image, cv.COLOR_BGR2YUV_I420).ravel()
                packed = nv12(image)
                size = h * w
                self.assertEqual(packed.shape, planar.shape)
                self.assertTrue(packed.flags.c_contiguous)
                np.testing.assert_array_equal(packed[:size], planar[:size])
                np.testing.assert_array_equal(packed[size::2], planar[size:size + size // 4])
                np.testing.assert_array_equal(packed[size + 1::2], planar[size + size // 4:])

    def test_frame_channel(self):
        image = np.full((90, 160, 3), (33, 75, 120), np.uint8)
        packed = nv12(image)
        restored = cv.cvtColor(packed.reshape(135, 160), cv.COLOR_YUV2BGR_NV12)
        self.assertLess(cv.absdiff(image, restored).max(), 4)
        if sys.platform == "win32":
            ns = f"Lensvia.Test.{os.getpid()}"
            channel = Publisher(ns)
            import mmap
            with mmap.mmap(-1, STOP + 8, tagname="Local\\" + ns + ".v1") as reader:
                try:
                    with self.assertRaises(FileExistsError):
                        Publisher(ns)
                    self.assertFalse(channel.send(image))
                    struct.pack_into("<Q", reader, 0, channel.k.GetTickCount64())
                    self.assertFalse(channel.send(image, time.monotonic() - 3))
                    self.assertTrue(channel.send(image))
                    self.assertEqual(struct.unpack_from("<II", reader, 16), (160, 90))
                    self.assertEqual(reader[24:24+packed.size], packed.tobytes())
                finally:
                    channel.close()
                self.assertEqual(reader[:24], bytes(24))
                self.assertGreater(struct.unpack_from("<Q", reader, STOP)[0], 0)

    @unittest.skipUnless(sys.platform == "win32", "Windows channel")
    def test_guard_closes_if_owner_disappears(self):
        import mmap
        ns = f"Lensvia.Guard.{os.getpid()}"
        channel = Publisher(ns)
        with mmap.mmap(-1, STOP + 8, tagname="Local\\" + ns + ".v1") as reader:
            channel.mem.close()
            channel.release()
            channel.guard.communicate(timeout=4)
            self.assertEqual(channel.guard.returncode, 0)
            self.assertGreater(struct.unpack_from("<Q", reader, STOP)[0], 0)

    @unittest.skipUnless(sys.platform == "win32", "Windows channel")
    def test_stop_blocks_takeover_during_contention(self):
        ns = f"Lensvia.Busy.{os.getpid()}"
        channel = Publisher(ns)
        self.assertEqual(channel.k.WaitForSingleObject(channel.gate, 1000), 0)
        closer = threading.Thread(target=channel.close)
        closer.start()
        try:
            closer.join(1.1)
            self.assertTrue(closer.is_alive())
            with self.assertRaises(FileExistsError):
                Publisher(ns)
        finally:
            channel.k.ReleaseMutex(channel.gate)
            closer.join(2)
        self.assertFalse(closer.is_alive())

    def test_shutdown_and_no_room_capture_by_default(self):
        seen = []
        class Output:
            def send(self, image, acquired):
                seen.append(image[0, 0, 0])
            def close(self):
                seen.append("done")
        def stream(serial, stop):
            while not stop.wait(.01):
                yield np.full((128, 128, 3), 140, np.uint8), 0
        room = self.root / "room.png"
        s = Session("", {}, room, stream, Output)
        s.start()
        try:
            until = time.monotonic() + 2
            while not seen and time.monotonic() < until:
                time.sleep(.02)
        finally:
            s.stop.set()
            s.thread.join(3)
        self.assertEqual(seen[0], 140)
        self.assertEqual(seen[-1], "done")
        self.assertFalse(room.exists())

    def test_reconnect_keeps_channel_and_uses_same_phone(self):
        events = []
        class Output:
            def send(self, image, acquired):
                events.append("frame")
            def close(self):
                events.append("end")
        def stream(serial, stop):
            events.append(serial)
            if len(events) == 1:
                raise EOFError()
            yield np.zeros((128, 128, 3), np.uint8), 0
            stop.wait(.15)
        s = Session("phone", {}, self.root / "room.png", stream, Output)
        s.start()
        s.thread.join(4)
        self.assertEqual(events, ["phone", "phone", "frame", "end"])

    def test_window_starts_off(self):
        from studio import QApplication, Studio
        app = QApplication.instance() or QApplication([])
        with patch("studio.devices", return_value={"a": "Phone", "b": "Tablet"}), patch("studio.Session") as session:
            window = Studio(self.root)
            self.assertIsNone(window.device.currentData())
            self.assertFalse(window.timer.isActive())
            window.toggle_stream()
            session.assert_not_called()
            window.close()
        app.processEvents()


if __name__ == "__main__":
    unittest.main()
