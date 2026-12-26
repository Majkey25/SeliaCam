"""Synthetic tests only. No system camera or audio device is opened."""
import base64
import contextlib
import socket
import sys
import unittest
import warnings
from types import SimpleNamespace
from unittest.mock import call, patch, MagicMock

import av
import numpy as np
import lensvia as sc


class ReceiverTest(unittest.TestCase):
    def test_wireless_adb_wrong_mode(self):
        args = SimpleNamespace(wifi=None, serial="test", name_only=False)
        name, video = MagicMock(), MagicMock()
        video.__enter__().recv.return_value = b""
        name.__enter__().recv.side_effect = [bytes([x]) for x in b"NAME U2VsaWFDYW0=\n"]
        with patch.object(sc, "adb", return_value=contextlib.nullcontext(("127.0.0.1", 1))), \
             patch("socket.create_connection", side_effect=[name, video]), \
             self.assertRaisesRegex(ValueError, "Choose USB"):
            with sc.connect(args):
                self.fail("An empty response must stop the connection")
        video.__enter__().sendall.assert_called_once_with(b"W")

    def test_wireless_adb_does_not_request_pairing(self):
        args = SimpleNamespace(wifi=None, serial="test", name_only=False)
        name, video = MagicMock(), MagicMock()
        with patch.object(sc, "adb", return_value=contextlib.nullcontext(("127.0.0.1", 1))), \
             patch("socket.create_connection", side_effect=[name, video]), \
             patch.object(sc, "line", side_effect=[b"NAME U2VsaWFDYW0=", b"USB"]):
            with sc.connect(args) as (label, sock):
                self.assertEqual(label, "SeliaCam")
                self.assertIs(sock, video.__enter__())
            name.__enter__().sendall.assert_called_once_with(b"N")
            video.__enter__().sendall.assert_called_once_with(b"W")

    def test_audio_cannot_keep_dead_video_alive(self):
        args = SimpleNamespace(audio_output=None)
        with patch.object(sc, "packets", return_value=[(None, b"\0\0")] * 2), \
             patch("time.monotonic", side_effect=[0, 5, 12]), self.assertRaises(TimeoutError):
            sc.stream(None, "Desk", args)

    def test_busy_audio_device_does_not_delay_video(self):
        sound = MagicMock()
        sink = sound.RawOutputStream.return_value.__enter__.return_value
        sink.write_available = 0
        sink.write.side_effect = AssertionError("Blocked reading video for audio")
        args = SimpleNamespace(audio_output="virtual", device=None)
        decoder = MagicMock()
        decoder.decode.return_value = []
        def traffic(*_):
            for _ in range(25):
                yield None, bytes(1920)
            yield 0, b"frame"
            sink.write_available = 2
            sink.write.side_effect = None
            yield None, b"\x01\x02\x03\x04"
            sink.write_available = 1
            yield None, b"\x05\x06\x07\x08"
        with patch.dict(sys.modules, sounddevice=sound), patch.object(sc, "av") as codec, \
                patch.object(sc, "packets", traffic):
            codec.CodecContext.create.return_value = decoder
            sc.stream(None, "Desk", args)
        decoder.decode.assert_called_once()
        self.assertEqual(sink.write.call_args_list, [call(b"\x01\x02\x03\x04"), call(b"\x07\x08")])

    def test_mobile_name(self):
        for name in ("Studio", "Žlutý stůl", "HUAWEI YAL-L21"):
            self.assertEqual(sc.label(b"NAME " + base64.b64encode(name.encode())), name)
        for value in (b"USB", b"NAME %", b"NAME IA==", b"NAME YQpi"):
            with self.assertRaises(ValueError):
                sc.label(value)

    def test_pairing(self):
        pin = bytes(range(32))
        token = base64.b64encode(pin[::-1])
        address = "192.168.10.2"
        response = b"PAIR " + address.encode() + b" " + base64.b64encode(pin) + b" " + token
        self.assertEqual(sc.pairing(response, address, pin), (address, pin, token))
        with self.assertRaises(ValueError):
            sc.pairing(response, address, pin[::-1])
        with self.assertRaises(ValueError):
            sc.private("127.0.0.1")

    def test_manual_pairing_requires_hidden_input(self):
        ip = "192.168.10.2"
        pin = bytes(range(32))
        fallback = MagicMock(side_effect=AssertionError("Attempted to read a visible PIN"))

        def prompt(_):
            warnings.warn("Cannot hide input", sc.getpass.GetPassWarning)
            return fallback()

        with patch.object(sc, "tls", return_value=contextlib.nullcontext((None, pin))) as tls, \
             patch("builtins.input", return_value="y"), patch("builtins.print"), \
             patch.object(sc.getpass, "getpass", side_effect=prompt), \
             self.assertRaisesRegex(RuntimeError, "hidden input"):
            sc.manual(ip)
        fallback.assert_not_called()
        tls.assert_called_once_with(ip, None)

    def test_manual_pairing_sends_pin_on_confirmed_connection(self):
        ip = "192.168.10.2"
        pin = bytes(range(32))
        token = base64.b64encode(pin[::-1])
        reply = b"PAIR " + ip.encode() + b" " + base64.b64encode(pin) + b" " + token
        sock = MagicMock()
        with patch.object(sc, "tls", side_effect=[contextlib.nullcontext((None, pin)),
                                                  contextlib.nullcontext((sock, pin))]) as tls, \
             patch("builtins.input", return_value="y"), patch("builtins.print"), \
             patch.object(sc.getpass, "getpass", return_value="01234567"), \
             patch.object(sc, "line", return_value=reply):
            self.assertEqual(sc.manual(ip), (ip, pin, token))
        self.assertEqual(tls.call_args_list, [call(ip, None), call(ip, pin)])
        sock.sendall.assert_called_once_with(b"!01234567")

    def test_manual_pairing_stops_on_certificate_change(self):
        first, second = MagicMock(), MagicMock()
        first.getpeercert.return_value = b"first test certificate"
        second.getpeercert.return_value = b"different test certificate"
        with patch.object(sc.socket, "create_connection"), patch.object(sc.ssl, "SSLContext") as context, \
             patch("builtins.input", return_value="y"), patch("builtins.print"), \
             patch.object(sc.getpass, "getpass", return_value="01234567"):
            context.return_value.wrap_socket.side_effect = [
                contextlib.nullcontext(first), contextlib.nullcontext(second)]
            with self.assertRaisesRegex(ValueError, "certificate changed"):
                sc.manual("192.168.10.2")
        first.sendall.assert_not_called()
        second.sendall.assert_not_called()

    def test_manual_pairing_cancelled_before_pin(self):
        ip = "192.168.10.2"
        with patch.object(sc, "tls", return_value=contextlib.nullcontext((None, bytes(32)))) as tls, \
             patch("builtins.input", return_value=""), patch("builtins.print"), \
             patch.object(sc.getpass, "getpass") as prompt, self.assertRaisesRegex(ValueError, "Cancelled"):
            sc.manual(ip)
        prompt.assert_not_called()
        tls.assert_called_once_with(ip, None)

    def test_orientation(self):
        raw = np.zeros((36, 64, 3), dtype=np.uint8)
        raw[:12, :14] = (255, 0, 0)
        frame = av.VideoFrame.from_ndarray(raw, format="rgb24")
        for flags in range(8):
            w, h = (36, 64) if flags & 1 else (64, 36)
            image = sc.picture(frame, flags, w, h)
            index = (flags & 3) ^ (1 if flags & 4 else 0)
            x, y = ((2, 2), (-3, 2), (-3, -3), (2, -3))[index]
            self.assertTrue(image.flags.c_contiguous)
            self.assertEqual(image[y, x, 0], 255)
        portrait = sc.picture(frame, 1, 64, 36)
        self.assertFalse(portrait[:, :20].any())
        self.assertTrue(portrait.any())

    def test_bad_packet(self):
        for size in (0, -3, -1922, 4194305):
            left, right = socket.socketpair()
            with left, right, self.assertRaises(ValueError):
                right.sendall(sc.HEADER.pack(size, 0, 0))
                next(sc.packets(left, lambda: float("inf")))

    def test_partial_frame_cannot_extend_heartbeats(self):
        sock = MagicMock()
        header = sc.HEADER.pack(200, 0, 0)
        def partial(buffer):
            if len(buffer) == len(header):
                buffer[:] = header
                return len(header)
            raise socket.timeout()
        sock.recv_into.side_effect = partial
        with patch("time.monotonic", side_effect=[1.0, 3.8, 4.0]), self.assertRaises(TimeoutError):
            next(sc.packets(sock, lambda: 4.0))
        self.assertEqual(sock.sendall.call_count, 2)

    def test_linux_label_and_cleanup(self):
        with patch.object(sys, "platform", "linux"), \
             patch("subprocess.check_output", return_value="/dev/video22\n") as add, \
             patch("subprocess.run") as remove:
            with sc.output("Ž" * 30, None) as output:
                self.assertEqual(output, ("v4l2loopback", "/dev/video22"))
            self.assertEqual(add.call_args.args[0][-1], "Ž" * 15)
            self.assertEqual(remove.call_args.args[0], ["v4l2loopback-ctl", "delete", "/dev/video22"])
            with sc.output("Desk", "/dev/video9"):
                pass
            remove.assert_called_once()

    def test_forward_cleanup_is_scoped_to_the_allocated_port(self):
        with patch("subprocess.check_output", return_value="32123\n"), \
             patch("subprocess.run") as remove, patch("sys.stderr") as errors:
            with self.assertRaisesRegex(ValueError, "stream ended"):
                with sc.adb("test-device") as address:
                    self.assertEqual(address, ("127.0.0.1", 32123))
                    raise ValueError("stream ended")
        remove.assert_called_once()
        self.assertEqual(remove.call_args.args[0],
                         ["adb", "-s", "test-device", "forward", "--remove", "tcp:32123"])
        errors.write.assert_not_called()

    def test_forward_cleanup_warns_without_hiding_stream_error(self):
        for error in (sc.subprocess.CalledProcessError(1, ["adb"]),
                      sc.subprocess.TimeoutExpired(["adb"], 5), FileNotFoundError()):
            with self.subTest(error=type(error)), patch("subprocess.check_output", return_value="32123"), \
                 patch("subprocess.run", side_effect=error) as remove, patch("sys.stderr") as errors:
                with self.assertRaisesRegex(ValueError, "stream ended"):
                    with sc.adb("test-device"):
                        raise ValueError("stream ended")
                remove.assert_called_once()
                self.assertTrue(remove.call_args.kwargs["check"])
                self.assertIn("tcp:32123", str(errors.write.call_args_list))
                self.assertNotIn("test-device", str(errors.write.call_args_list))

    def test_camera_cleanup_warns_only_for_owned_device(self):
        with patch.object(sys, "platform", "linux"), \
             patch("subprocess.check_output", return_value="/dev/video22\n"), \
             patch("subprocess.run", side_effect=FileNotFoundError()) as remove, patch("sys.stderr") as errors:
            with sc.output("Desk", "/dev/video9"):
                pass
            remove.assert_not_called()
            with sc.output("Desk", None):
                pass
            remove.assert_called_once()
            self.assertIn("/dev/video22", str(errors.write.call_args_list))

    def test_decode_to_virtual_sink(self):
        encoder = av.CodecContext.create("libx264", "w")
        encoder.width, encoder.height, encoder.pix_fmt = 320, 180, "yuv420p"
        encoder.options = {"tune": "zerolatency", "preset": "ultrafast"}
        from fractions import Fraction
        encoder.time_base = Fraction(1, 30)
        frame = av.VideoFrame.from_ndarray(np.full((180, 320, 3), 166, dtype=np.uint8), format="rgb24")
        units = list(encoder.encode(frame)) + list(encoder.encode(None))
        self.assertEqual(len(units), 1)
        data = bytes(units[0])
        left, right = socket.socketpair()
        camera = MagicMock(width=320, height=180, device="synthetic")
        args = SimpleNamespace(device=None, audio_output=None)
        with left, right, patch.object(sys, "platform", "darwin"), patch.object(sc.pyvirtualcam, "Camera") as factory:
            factory.return_value.__enter__.return_value = camera
            right.sendall(sc.HEADER.pack(-2, 0, 0) + b"\0\0" + sc.HEADER.pack(len(data), 0, 0) + data)
            right.shutdown(socket.SHUT_WR)
            with self.assertRaises(EOFError):
                sc.stream(left, "Desk", args)
            self.assertEqual(right.recv(1), b"\1")
            factory.assert_called_once_with(width=320, height=180, fps=30, backend="obs", device=None)
            camera.send.assert_called_once()
            self.assertLess(abs(camera.send.call_args.args[0].mean() - 166), 5)
            factory.return_value.__exit__.assert_called_once()


if __name__ == "__main__":
    unittest.main()
