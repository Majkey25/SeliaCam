"""One gesture timeline. All thresholds are in seconds, independent of capture FPS."""
from dataclasses import dataclass
from math import hypot
from pathlib import Path

HANDS = ("snap", "thumb", "palm", "victory", "heart", "fist")
FACES = ("smile", "wink", "surprise")
POSES = {"Thumb_Up": "thumb", "Open_Palm": "palm", "Victory": "victory",
         "ILoveYou": "heart", "Closed_Fist": "fist"}


@dataclass(frozen=True)
class Sample:
    pose: str = ""
    gap: float = -1
    wrist: float = 1
    face: str = ""
    extended: bool = True
    score: float = 1.


class Gestures:
    """Snap is an edge, followed by a raised wrist. A thumb is a continuous pose."""
    def __init__(self):
        self.pinch = self.last_close = self.last = None
        self.candidate = self.active = self.suppressed = ""
        self.since = self.seen = 0
        self.wrist = 0
        self.orientation = None
        self.missing = False

    def resume(self, now):
        # A long video gap earns one grace interval, until we see the hand again.
        if self.active and not self.missing:
            self.seen = now

    def update(self, s, now, enabled, orientation=0, ignore_before=0.):
        if ignore_before and self.last is not None and self.last <= ignore_before:
            self.pinch = self.last_close = None
            if self.active:
                self.seen = max(self.seen, ignore_before)
            elif self.candidate:
                self.suppressed, self.candidate = self.candidate, ""
        if self.suppressed and self.suppressed not in (s.pose, s.face):
            self.suppressed = ""
        if orientation != self.orientation:
            self.pinch = self.last_close = None
            self.candidate = ""
            self.orientation = orientation
            if self.active == "snap":
                self.wrist = None
                self.seen = now
        if self.last is not None and now - self.last > .6:
            self.pinch = self.last_close = None
            self.candidate = ""
        self.last = now
        if self.active:
            if self.active == "snap":
                if self.wrist is None and s.gap >= 0:
                    self.wrist = s.wrist
                # Near the lower edge there may be less than a full drop left in view.
                held = s.gap >= 0 and s.wrist < max(self.wrist + .08, min(.92, self.wrist + .24))
            else:
                held = self.active in (s.pose, s.face)
            if held:
                self.seen = now
            elif now - self.seen >= (.52 if self.active == "snap" else .28):
                self.active = self.candidate = ""
            self.missing = bool(self.active) and not held
            return self.active

        # A curled finger is valid on release, never to arm a snap from a fist.
        if "snap" in enabled and 0 <= s.gap < .30 and s.pose != "fist" and s.extended:
            if self.last_close is None or now - self.last_close > .32:
                self.pinch = now
            self.last_close = now
            self.candidate = ""
            return ""
        if self.last_close is not None:
            if now - self.last_close > .42 or 0 <= s.gap < .30:
                self.last_close = None
            elif s.gap > .55:
                armed = self.last_close - self.pinch >= .06
                self.last_close = None
                if armed and s.wrist < .90:
                    self.active, self.seen, self.wrist = "snap", now, s.wrist
                    return self.active

        pose = s.pose if s.pose in enabled and s.score >= .62 else s.face if s.face in enabled else ""
        if pose == self.suppressed:
            pose = ""
        if pose != self.candidate:
            self.candidate, self.since = pose, now
        if pose and now - self.since >= (.11 if pose == "wink" else .21):
            self.active, self.seen = pose, now
        return self.active


class Vision:
    """Use the same bundled MediaPipe models as the Android app, on the raw input."""
    def __init__(self, models: Path):
        import mediapipe as mp
        self.mp, self.models = mp, models
        self.hand = self.face = None

    def options(self, name):
        return self.mp.tasks.BaseOptions(model_asset_buffer=(self.models / name).read_bytes())

    def read(self, rgb, stamp, enabled):
        mp = self.mp
        image = mp.Image(image_format=mp.ImageFormat.SRGB, data=rgb)
        api = mp.tasks.vision
        mode = api.RunningMode.VIDEO
        pose = face = ""
        gap, wrist = -1, 1
        extended, confidence = False, 0
        if enabled.intersection(HANDS):
            if self.hand is None:
                self.hand = api.GestureRecognizer.create_from_options(api.GestureRecognizerOptions(
                    base_options=self.options("gesture_recognizer.task"), running_mode=mode))
            result = self.hand.recognize_for_video(image, stamp)
            if result.hand_landmarks:
                p = result.hand_landmarks[0]
                h, w = rgb.shape[:2]

                def distance(i, j):
                    return hypot((p[i].x - p[j].x) * w, (p[i].y - p[j].y) * h)

                span = max(distance(0, 9), distance(5, 17))
                if span >= 10:
                    gap, wrist = distance(4, 12) / span, p[0].y
                    extended = distance(0, 12) > distance(0, 9)
                if result.gestures and result.gestures[0]:
                    best = result.gestures[0][0]
                    confidence = best.score
                    if confidence >= .45:
                        pose = POSES.get(best.category_name, "")
        if enabled.intersection(FACES):
            if self.face is None:
                self.face = api.FaceLandmarker.create_from_options(api.FaceLandmarkerOptions(
                    base_options=self.options("face_landmarker.task"), running_mode=mode,
                    output_face_blendshapes=True))
            result = self.face.detect_for_video(image, stamp)
            if result.face_blendshapes:
                scores = {c.category_name: c.score for c in result.face_blendshapes[0]}
                left, right = scores["eyeBlinkLeft"], scores["eyeBlinkRight"]
                if "wink" in enabled and max(left, right) > .67 and min(left, right) < .24:
                    face = "wink"
                elif "surprise" in enabled and scores["jawOpen"] > .42 and max(
                        scores["browInnerUp"], scores["browOuterUpRight"]) > .32:
                    face = "surprise"
                elif (scores["mouthSmileLeft"] + scores["mouthSmileRight"]) / 2 > .66:
                    face = "smile"
        return Sample(pose, gap, wrist, face, extended, confidence)

    def close(self):
        for model in (self.hand, self.face):
            if model is not None:
                model.close()
