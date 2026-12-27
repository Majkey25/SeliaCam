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
        elif fresh and rules.get(gesture, {}).get("effect") != "off" and gesture in rules:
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
        self.amount = 0.
        self.last = None

    def render(self, live, now, vanish, plate):
        dt = min(.12, now - self.last) if self.last is not None else 0
        self.last = now
        if vanish and self.dust is None:
            self.plate = plate if plate is not None and plate.shape == live.shape else np.full_like(live, DARK)
            self.dust = Dust(live, self.plate)
        if self.dust is None:
            return live
        self.amount = min(1., self.amount + dt / .95) if vanish else max(0., self.amount - dt / .70)
        if not self.amount:
            if not vanish:
                self.dust = self.plate = None
            return live
        return self.dust.draw(live, self.plate, self.amount)


class Session:
    def __init__(self, serial, rules, room, source=frames, output=Publisher):
        self.serial, self.rules, self.room = serial, rules, room
        self.source, self.output = source, output
        self.stop = threading.Event()
        self.buttons = queue.SimpleQueue()
        self.latest = self.preview = self.plate = None
        self.gesture = self.effect = self.error = self.warning = ""
        self.room_state = ""
        self.fps = 0
        self.record_at = 0
        self.automatic = True
        self.version = 0
        self.thread = threading.Thread(target=self.run, name="Lensvia USB")

    def start(self):
        self.thread.start()

    def camera(self):
        try:
            for image in self.source(self.serial, self.stop):
                if self.stop.is_set():
                    break
                self.latest = image
        except (OSError, EOFError, ValueError, av_error):
            if not self.stop.is_set():
                self.error = "Zkontroluj USB, zapni webkameru na telefonu a vypni v něm mikrofon."
        finally:
            self.stop.set()

    def recognize(self):
        vision, gates = None, Gestures()
        last = None
        enabled = {k for k, rule in self.rules.items() if rule["effect"] != "off"}
        try:
            while not self.stop.is_set():
                image = self.latest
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
                self.gesture = gates.update(sample, start, enabled) if self.automatic else ""
                self.stop.wait(max(.005, .072 - (time.monotonic() - start)))
        except Exception:
            self.warning = "Gesta nejsou dostupná. Použij ruční ovládání."
        finally:
            if vision:
                vision.close()

    def background(self):
        revision = -1
        try:
            while not self.stop.is_set():
                if revision != self.version:
                    revision = self.version
                    room = read_room(self.room)
                    self.plate = None
                image = self.latest
                if image is not None and room is not None:
                    fitted, matched = align(room, image)
                    if revision == self.version:
                        self.plate = fitted
                        self.room_state = "Pozadí zarovnáno" if matched else "Zkontroluj polohu kamery a pozadí"
                self.stop.wait(1.25)
        except (cv.error, OSError, ValueError):
            self.room_state = "Pořiď nový snímek pokoje."

    def render(self, publisher):
        timeline, effect = Timeline(), Effect()
        media = {}
        for key, rule in self.rules.items():
            if rule["effect"] == "file":
                try:
                    media[key] = Media(rule["path"])
                except (OSError, ValueError, ImageError, EOFError, SyntaxError):
                    self.warning = "Obrázek nelze načíst. Vyber jiný soubor."
        last = None
        count, mark = 0, time.monotonic()
        while not self.stop.is_set():
            live = self.latest
            if live is last:
                self.stop.wait(.002)
                continue
            if last is not None and last.shape != live.shape:
                effect = Effect()
            last = live
            now = time.monotonic()
            if self.record_at and now >= self.record_at:
                self.record_at = 0
                try:
                    save_room(self.room, live)
                    self.version += 1
                    self.plate = live
                    self.room_state = "Pozadí uloženo"
                except (OSError, cv.error):
                    self.warning = "Pozadí se nepodařilo uložit."
            try:
                button = self.buttons.get_nowait()
            except queue.Empty:
                button = None
            key = timeline.step(now, self.gesture, self.rules, button)
            self.effect = key
            rule = self.rules.get(key, {})
            out = effect.render(live, now, rule.get("effect") == "dust", self.plate)
            if rule.get("effect") == "file":
                h, w = live.shape[:2]
                out = media[key].frame(now - timeline.since, w, h) if key in media else np.full_like(live, DARK)
            if not self.stop.is_set():
                publisher.send(out)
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
            self.preview = self.latest = self.plate = None
