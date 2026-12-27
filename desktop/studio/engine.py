"""One latest frame per stage. Slow inference never holds up USB or presentation."""
import queue
import threading
import time
from pathlib import Path

from av.error import FFmpegError as av_error
from PIL.Image import DecompressionBombError as ImageError
import cv2 as cv
import numpy as np

from bridge import Publisher, frames
from effects import DARK, Dust, Media, align
from gestures import Gestures, Vision

MODELS = Path(__file__).resolve().parent / "models"


class Timeline:
    def __init__(self):
        self.key = self.last = ""
        self.since = 0
        self.manual = False

    def step(self, now, gesture, rules, button=None):
        fresh = gesture and gesture != self.last
        self.last = gesture
        if button is not None:
            self.key, self.since, self.manual = button, now, True
        elif self.key:
            mode = rules[self.key]["end"]
            if ((mode == "hold" and not self.manual and gesture != self.key)
                    or (mode == "timer" or self.manual and mode == "hold") and now - self.since >= 4):
                self.key = ""
        elif fresh and gesture in rules and rules[gesture]["effect"] != "off":
            self.key, self.since, self.manual = gesture, now, False
        return self.key


def read_room(path):
    if path.is_file():
        data = np.fromfile(path, dtype=np.uint8)
        return cv.imdecode(data, cv.IMREAD_COLOR) if data.size else None
    return None


def save_room(path, image):
    temp = path.with_suffix(".tmp")
    try:
        ok, data = cv.imencode(".png", image)
        if not ok:
            raise OSError("Could not encode the room")
        temp.write_bytes(data)
        temp.replace(path)
    finally:
        temp.unlink(missing_ok=True)


class Effect:
    def __init__(self):
        self.dust = self.plate = None
        self.target = None
        self.amount = 0.
        self.last = None

    def render(self, live, now, vanish, plate):
        dt = min(.12, now - self.last) if self.last is not None else 0
        self.last = now
        usable = plate is not None and plate.shape == live.shape
        if (vanish and self.dust is None) or (self.plate is not None and self.plate.shape != live.shape):
            self.plate = plate if usable else np.full_like(live, DARK)
            self.target = None
            self.dust = Dust(live, self.plate)
        if self.dust is None:
            return live
        self.amount = min(1., self.amount + dt / .95) if vanish else max(0., self.amount - dt / .70)
        if not self.amount:
            if not vanish:
                self.dust = self.plate = None
            return live
        if self.amount == 1 and usable and plate is not self.plate:
            if self.target is not plate:
                self.target, self.blend_start = plate, now
            blend = min(1., (now - self.blend_start) / .30)
            if blend < 1:
                return cv.addWeighted(self.plate, 1 - blend, self.target, blend, 0)
            self.plate, self.target = self.target, None
        return self.dust.draw(live, self.plate, self.amount)


class Session:
    def __init__(self, serial, rules, room, source=frames, output=Publisher):
        self.serial, self.rules, self.room = serial, rules, room
        self.source, self.output = source, output
        self.stop = threading.Event()
        self.ready = threading.Event()
        self.reconnecting = threading.Event()
        self.buttons = queue.SimpleQueue()
        self.latest = self.preview = self.plate = None
        self.gesture = self.effect = self.error = self.warning = self.connection = ""
        self.room_state = ""
        self.fps = 0
        self.record_at = 0
        self.snapshot = None
        self.automatic = True
        self.ignore_before = 0.
        self.decisions = threading.Lock()
        self.thread = threading.Thread(target=self.run, name="Lensvia USB")

    def start(self):
        self.thread.start()

    def camera(self):
        try:
            while not self.stop.is_set():
                try:
                    for image, orientation in self.source(self.serial, self.stop):
                        if self.stop.is_set():
                            return
                        acquired = time.monotonic()
                        if self.latest is not None and acquired - self.latest[0] > .55:
                            self.reconnecting.set()
                        self.connection = ""
                        self.latest = acquired, image, orientation
                        self.ready.set()
                    break
                except (ValueError, av_error):
                    self.error = "Zkontroluj režim USB a vypni mikrofon na telefonu."
                    break
                except (OSError, EOFError):
                    self.connection = "Čekám na USB. Na telefonu zapni webkameru a vypni mikrofon."
                    self.preview = self.latest = None
                    self.reconnecting.set()
                    self.record_at = 0
                    self.stop.wait(.8)
        finally:
            self.stop.set()
            self.ready.set()

    def recognize(self):
        vision, gates = None, Gestures()
        last = None
        enabled = {k for k, rule in self.rules.items() if rule["effect"] != "off"}
        try:
            while not self.stop.is_set():
                sample_frame = self.latest
                image = sample_frame[1] if sample_frame else None
                if image is None or image is last or not enabled or not self.automatic:
                    if not self.automatic:
                        gates, self.gesture = Gestures(), ""
                    self.stop.wait(.04)
                    continue
                last = image
                if vision is None:
                    vision = Vision(MODELS)
                start = time.monotonic()
                scale = 480 / max(image.shape[:2])
                small = cv.resize(image, None, fx=scale, fy=scale, interpolation=cv.INTER_LINEAR)
                sample = vision.read(cv.cvtColor(small, cv.COLOR_BGR2RGB), int(start * 1000), enabled)
                acquired, _, orientation = sample_frame
                # Only serialize the decision with Return, never the model inference.
                with self.decisions:
                    if not self.automatic:
                        gates, self.gesture = Gestures(), ""
                    elif acquired > self.ignore_before and time.monotonic() - acquired <= .55 and not self.connection:
                        if self.reconnecting.is_set():
                            self.reconnecting.clear()
                            gates.resume(acquired)
                        self.gesture = gates.update(sample, acquired, enabled, orientation, self.ignore_before)
                self.stop.wait(max(.005, .072 - (time.monotonic() - start)))
        except Exception:
            self.gesture = ""
            self.warning = "Gesta nejsou dostupná. Použij ruční ovládání."
        finally:
            if vision:
                vision.close()

    def background(self):
        try:
            room = read_room(self.room)
            while not self.stop.is_set():
                if self.snapshot is not None:
                    snap, self.snapshot = self.snapshot, None
                    try:
                        save_room(self.room, snap)
                        room = snap
                        self.room_state = "Pozadí uloženo"
                    except (OSError, cv.error):
                        self.warning = "Pozadí se nepodařilo uložit."
                sample_frame = self.latest
                image = sample_frame[1] if sample_frame else None
                if image is not None and room is not None:
                    fitted, matched = align(room, image)
                    self.plate = fitted
                    self.room_state = ("Pozadí zarovnáno" if matched else "Vyfoť nové pozadí" if fitted is None
                                       else "Zkontroluj polohu kamery a pozadí")
                for _ in range(25):
                    if self.snapshot is not None or self.stop.wait(.05):
                        break
        except (cv.error, OSError, ValueError):
            self.room_state = "Pořiď nový snímek pokoje."

    def render(self, publisher):
        timeline, effect = Timeline(), Effect()
        media = {}
        by_path = {}
        remaining = 256 * 1024**2
        for key, rule in self.rules.items():
            if rule["effect"] == "file":
                try:
                    path = rule["path"]
                    if path not in by_path:
                        asset = Media(path, remaining)
                        remaining -= sum(frame.nbytes for frame in asset.frames)
                        by_path[path] = asset
                    media[key] = by_path[path]
                except (OSError, ValueError, ImageError, EOFError, SyntaxError):
                    self.warning = "Obrázek nelze načíst. Vyber jiný soubor."
        last = None
        count, mark = 0, time.monotonic()
        while not self.stop.is_set():
            self.ready.wait(.15)
            self.ready.clear()
            sample_frame = self.latest
            if sample_frame is None or sample_frame is last:
                continue
            last = sample_frame
            acquired, live, _ = sample_frame
            now = time.monotonic()
            if now - acquired > .25:
                continue
            if self.record_at and acquired >= self.record_at:
                self.record_at = 0
                self.snapshot = live
            try:
                button = self.buttons.get_nowait()
            except queue.Empty:
                button = None
            with self.decisions:
                if button is not None:
                    self.ignore_before = time.monotonic()
                key = timeline.step(now, self.gesture, self.rules, button)
            self.effect = key
            rule = self.rules.get(key, {})
            out = effect.render(live, now, rule.get("effect") == "dust", self.plate)
            if rule.get("effect") == "file":
                h, w = live.shape[:2]
                out = media[key].frame(now - timeline.since, w, h) if key in media else np.full_like(live, DARK)
            if not self.stop.is_set() and time.monotonic() - acquired <= .25:
                publisher.send(out, acquired)
                self.preview = out
                count += 1
            if now - mark >= 1:
                self.fps = round(count / (now - mark))
                count, mark = 0, now

    def run(self):
        workers = []
        publisher = None
        try:
            publisher = self.output()
            for fn in (self.camera, self.recognize, self.background):
                worker = threading.Thread(target=fn, name="Lensvia " + fn.__name__)
                worker.start()
                workers.append(worker)
            self.render(publisher)
        except FileExistsError:
            self.error = "Zavři ostatní přijímače Lensvia a zkus to znovu."
        except Exception:
            self.error = "Přenos skončil. Zkontroluj obrázky a připojení."
        finally:
            self.stop.set()
            if publisher is not None:
                publisher.close()
            for worker in workers:
                worker.join()
            self.preview = self.latest = self.plate = self.snapshot = None
