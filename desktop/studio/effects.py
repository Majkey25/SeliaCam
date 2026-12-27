"""Local replacement media and full-resolution clean plates. Frames are BGR."""
from bisect import bisect_right
from io import BytesIO
from pathlib import Path
import math

import cv2 as cv
import numpy as np
from PIL import Image, ImageOps

DARK = (29, 22, 16)


class Media:
    """Bound decoded animation memory. Transparent pixels never reveal the camera."""
    def __init__(self, path, budget=256 * 1024**2):
        with Path(path).open("rb") as stream:
            data = stream.read(16 * 1024**2 + 1)
        if len(data) > 16 * 1024**2:
            raise ValueError("File exceeds 16 MiB")
        self.frames, self.ends = [], []
        self.scaled = None
        elapsed = pixels = 0
        with Image.open(BytesIO(data), formats=["GIF", "JPEG", "PNG"]) as source:
            if source.width * source.height > 50_000_000 or max(source.size) > 16384:
                raise ValueError("Image too large")
            for i in range(501):
                try:
                    source.seek(i)
                except EOFError:
                    break
                pixels += source.width * source.height
                if i == 500 or pixels > 50_000_000:
                    raise ValueError("Animation too large")
                if source.format == "JPEG":
                    source.draft("RGB", (1920, 1080))
                frame = ImageOps.exif_transpose(source)
                frame.thumbnail((1920, 1920), Image.Resampling.LANCZOS)
                budget -= frame.width * frame.height * 3
                if budget < 0:
                    raise ValueError("Reaction images exceed memory budget")
                rgba = frame.convert("RGBA")
                image = Image.new("RGB", rgba.size, DARK[::-1])
                image.paste(rgba, mask=rgba.getchannel("A"))
                self.frames.append(cv.cvtColor(np.asarray(image), cv.COLOR_RGB2BGR))
                elapsed += max(25, int(source.info.get("duration") or 100))
                self.ends.append(elapsed)
                if source.format != "GIF":
                    break

    def frame(self, elapsed, w, h):
        index = bisect_right(self.ends, int(elapsed * 1000) % self.ends[-1])
        key = (index, w, h)
        if not self.scaled or self.scaled[0] != key:
            image = self.frames[index]
            ih, iw = image.shape[:2]
            scale = min(w / iw, h / ih)
            tw, th = max(1, round(iw * scale)), max(1, round(ih * scale))
            x, y = (w - tw) // 2, (h - th) // 2
            resized = cv.resize(image, (tw, th), interpolation=cv.INTER_AREA if scale < 1 else cv.INTER_CUBIC)
            out = cv.copyMakeBorder(resized, y, h - th - y, x, w - tw - x, cv.BORDER_CONSTANT, value=DARK)
            self.scaled = key, out
        return self.scaled[1]


def align(reference, current):
    """Fit the stationary room outside the chair. Never fill gaps with live pixels."""
    h, w = current.shape[:2]
    if abs(reference.shape[1] / reference.shape[0] * h / w - 1) > .025:
        return None, False
    base = cv.resize(reference, (w, h)) if current.shape != reference.shape else reference
    scale = min(1., 720 / max(w, h))
    size = (round(w * scale), round(h * scale))
    a, b = [cv.resize(x, size, interpolation=cv.INTER_AREA) for x in (base, current)]
    height, width = a.shape[:2]
    border = np.full((height, width), 255, np.uint8)
    border[height // 5:, width // 4:3 * width // 4] = 0
    orb = cv.ORB_create(nfeatures=1100, fastThreshold=10, edgeThreshold=15)
    p, q = [orb.detectAndCompute(cv.cvtColor(x, cv.COLOR_BGR2GRAY), border) for x in (a, b)]
    matched = False
    if p[1] is not None and q[1] is not None:
        pairs = cv.BFMatcher(cv.NORM_HAMMING).knnMatch(p[1], q[1], k=2)
        good = [row[0] for row in pairs if len(row) == 2 and row[0].distance < .76 * row[1].distance]
        if len(good) >= 10:
            src = np.float32([p[0][m.queryIdx].pt for m in good])
            dst = np.float32([q[0][m.trainIdx].pt for m in good])
            mat, inliers = cv.estimateAffinePartial2D(src, dst, ransacReprojThreshold=2.5)
            if mat is not None and inliers.sum() >= max(9, len(good) * .45):
                extent = np.ptp(src[inliers.ravel() > 0], axis=0)
                zoom = math.hypot(*mat[0, :2])
                matched = (extent[0] > width * .27 and extent[1] > height * .15 and
                           .91 < zoom < 1.10 and abs(mat[0, 1]) < .12 and mat[0, 0] > 0 and
                           abs(mat[0, 2]) < width * .15 and abs(mat[1, 2]) < height * .15)
                if matched:
                    mat[:, 2] /= scale
                    if np.max(np.abs(mat[:, 2])) > .6 or abs(mat[0, 1]) > .001 or abs(1 - zoom) > .001:
                        base = cv.warpAffine(base, mat, (w, h), flags=cv.INTER_CUBIC,
                                             borderMode=cv.BORDER_REFLECT_101)
                        a = cv.resize(base, size, interpolation=cv.INTER_AREA)
    # Use robust samples around the perimeter, excluding people and moved objects.
    sample = border[::4, ::4] > 0
    src = a[::4, ::4][sample].astype(np.float32)
    dst = b[::4, ::4][sample].astype(np.float32)
    delta = dst - src
    center = np.median(delta, axis=0)
    keep = (np.max(np.abs(delta - center), axis=1) < 24)
    if not matched and (keep.mean() < .58 or np.max(np.abs(center)) > 60):
        return None, False
    if keep.mean() > .35:
        src, dst = src[keep], dst[keep]
        spread = src - src.mean(0)
        gain = np.clip((spread * (dst - dst.mean(0))).mean(0) /
                       np.maximum(1, (spread * spread).mean(0)), .76, 1.30)
        gain[src.std(0) < 14] = 1
        off = np.clip(np.median(dst - src * gain, axis=0), -42, 42)
        lut = np.clip(np.arange(256)[:, None] * gain + off + .5, 0, 255).astype(np.uint8)
        base = cv.LUT(base, lut[None, :, :])
    return base, bool(matched)


class Dust:
    """A coherent, noisy moving edge and particles sampled from the disappearing subject."""
    def __init__(self, live, plate):
        h, w = live.shape[:2]
        rng = np.random.default_rng(42)
        y, x = np.mgrid[:h:4, :w:4]
        level = .15 + .46 * (1 - y / h) + .21 * x / w
        for period, weight in ((130, .16), (39, .09), (9, .06)):
            level += weight * cv.resize(rng.uniform(-1, 1, (max(2, h // period), max(2, w // period))),
                                        (x.shape[1], x.shape[0]), interpolation=cv.INTER_CUBIC)
        edge = np.clip(level * 255, 8, 226).astype(np.uint8)
        self.field = cv.resize(edge, (w, h))
        # Moving objects, including the chair, disappear with the person.
        changed = cv.cvtColor(cv.absdiff(live, plate), cv.COLOR_BGR2GRAY)
        points = np.argwhere(changed[::3, ::3] > 32)
        if len(points) > 14500:
            points = points[rng.choice(len(points), 14500, replace=False)]
        self.y, self.x = (points * 3).T
        self.t0 = self.field[self.y, self.x].astype(np.float32) / 255
        self.colors = live[self.y, self.x].astype(np.float32)
        self.dx = rng.normal(.26, .12, len(points)).astype(np.float32) * w
        self.dy = rng.normal(-.19, .16, len(points)).astype(np.float32) * h
        self.seed = rng.uniform(0, math.tau, len(points)).astype(np.float32)

    def draw(self, live, plate, t):
        if t <= 0:
            return live
        if t >= 1:
            return plate
        h, w = live.shape[:2]
        output = live.copy()
        cv.copyTo(plate, cv.compare(self.field, int(t * 255), cv.CMP_LE), output)
        age = t - self.t0
        x = (self.x + age * (self.dx + w * .045 * np.sin(self.seed + age * 10))).astype(int)
        y = (self.y + age * (self.dy + h * .06 * np.cos(self.seed + age * 12))).astype(int)
        keep = (age > 0) & (age < .31) & (x >= 0) & (y >= 0) & (x < w - 1) & (y < h - 1)
        x, y = x[keep], y[keep]
        opacity = np.minimum(1 - age[keep] / .31, (1 - t) * 7)[:, None]
        mixed = (self.colors[keep] + (10, 23, 38)) * opacity + plate[y, x] * (1 - opacity)
        color = np.minimum(mixed, 255).astype(np.uint8)
        output[y, x] = output[y + 1, x] = output[y, x + 1] = color
        return output
