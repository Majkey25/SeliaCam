"""Lensvia Studio for Windows. Opening the application never requests video."""
import json
import os
from pathlib import Path
import sys
import time

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import cv2 as cv
from PySide6.QtCore import Qt, QTimer, QSize
from PySide6.QtGui import QImage, QPixmap, QIcon, QPainter, QColor, QPen
from PySide6.QtWidgets import (QApplication, QWidget, QLabel, QPushButton, QComboBox,
                               QVBoxLayout, QHBoxLayout, QFileDialog, QCheckBox,
                               QMessageBox, QSizePolicy)

from bridge import devices
from engine import Session
from effects import Media

ROOT = Path(os.environ["LOCALAPPDATA"]) / "Lensvia" / "Studio"
LABELS = {"thumb": "Palec nahoru", "snap": "Lusknutí", "palm": "Otevřená dlaň",
          "victory": "Vítězství", "heart": "Miluji tě", "fist": "Pěst",
          "smile": "Úsměv", "wink": "Mrknutí", "surprise": "Překvapení"}
DURATION = {"hold": "Dokud držím gesto", "timer": "Po 4 sekundách", "manual": "Až kliknu na Návrat"}
TYPES = {"off": "Bez reakce", "dust": "Rozpad na prach", "file": "Obrázek nebo GIF"}
STYLE = """
QWidget { background: #101515; color: #eef5f2; font: 14px 'Segoe UI'; }
QLabel { background: transparent; }
QLabel#brand { font-size: 20px; font-weight: 650; letter-spacing: -0.5px; }
QLabel#muted { color: #a7b9b4; font-size: 13px; }
QLabel#section { color: #7ce5bf; font-size: 15px; font-weight: 620; }
QLabel#status { color: #c1d5ce; }
QPushButton, QComboBox { padding: 8px 12px; background: #202a29; border: 1px solid #33413f;
                         border-radius: 9px; min-height: 20px; }
QPushButton { font-weight: 600; }
QPushButton:hover, QComboBox:hover { background: #2b3937; border-color: #63877f; }
QPushButton:focus, QComboBox:focus { border-color: #72e0ba; }
QPushButton:disabled, QComboBox:disabled { color: #82938f; background: #19201f; border-color: #28322f; }
QPushButton#primary { background: #72e0ba; color: #0c2621; border: none; padding: 10px 24px; }
QPushButton#primary:hover { background: #91efcf; }
QPushButton#stop { background: #ae423d; color: white; border: none; padding: 10px 24px; }
QComboBox QAbstractItemView { selection-background-color: #275b4d; padding: 5px; }
QCheckBox { spacing: 8px; }
QCheckBox::indicator { width: 17px; height: 17px; }
"""


def read_settings(folder):
    try:
        data = json.loads((folder / "settings.json").read_text(encoding="utf-8"))
        if not isinstance(data, dict) or not isinstance(data.get("rules"), dict):
            raise ValueError()
    except (OSError, ValueError):
        data = {"rules": {}}
    rules = {}
    for key in LABELS:
        rule = data["rules"].get(key, {})
        if not isinstance(rule, dict):
            rule = {}
        effect = rule.get("effect", "dust" if key == "snap" else "off")
        end = rule.get("end", "hold")
        rules[key] = {"effect": effect if effect in TYPES else "off",
                      "end": end if end in DURATION else "hold", "path": str(rule.get("path", ""))}
    return rules, str(data.get("serial", ""))


def label(text, name="muted"):
    item = QLabel(text)
    item.setTextFormat(Qt.TextFormat.PlainText)
    item.setObjectName(name)
    return item


def button(text, fn):
    btn = QPushButton(text)
    btn.clicked.connect(fn)
    return btn


def combo(options):
    box = QComboBox()
    for key, name in options.items():
        box.addItem(name, key)
    return box


class Monitor(QWidget):
    def __init__(self):
        super().__init__()
        self.pixmap = None
        self.setMinimumSize(420, 272)
        self.setSizePolicy(QSizePolicy.Policy.Expanding, QSizePolicy.Policy.Expanding)

    def show_frame(self, frame, mirror):
        if frame is None:
            self.pixmap = None
        else:
            h, w = frame.shape[:2]
            scale = min(1., self.width()/w, self.height()/h)
            if scale < .99:
                frame = cv.resize(frame, (round(w*scale), round(h*scale)))
            if mirror:
                frame = cv.flip(frame, 1)
            h, w = frame.shape[:2]
            image = QImage(frame.data, w, h, frame.strides[0], QImage.Format.Format_BGR888)
            self.pixmap = QPixmap.fromImage(image)
        self.update()

    def paintEvent(self, event):
        p = QPainter(self)
        p.setRenderHint(QPainter.RenderHint.Antialiasing)
        p.setPen(Qt.PenStyle.NoPen)
        p.setBrush(QColor("#080d0e"))
        p.drawRoundedRect(self.rect(), 14, 14)
        x, y = self.width() // 2, self.height() // 2
        if self.pixmap is not None:
            p.drawPixmap(x - self.pixmap.width()//2, y - self.pixmap.height()//2, self.pixmap)
        else:
            p.setPen(QPen(QColor("#80dabe"), 3, Qt.PenStyle.SolidLine, Qt.PenCapStyle.RoundCap))
            p.drawRoundedRect(x-25, y-44, 37, 28, 6, 6)
            p.drawLine(x+12, y-35, x+25, y-43)
            p.drawLine(x+25, y-43, x+25, y-17)
            p.drawLine(x+25, y-17, x+12, y-24)
            p.drawLine(x-28, y-55, x+26, y-5)
            p.setPen(QColor("#dae7e3"))
            p.drawText(0, y+8, self.width(), 30, Qt.AlignmentFlag.AlignCenter, "Kamera je vypnutá")
        p.end()


class Studio(QWidget):
    def __init__(self, folder=ROOT):
        super().__init__()
        self.folder = folder
        folder.mkdir(parents=True, exist_ok=True)
        self.room = folder / "room.png"
        self.rules, self.serial = read_settings(folder)
        self.session = self.last = None
        self.setWindowTitle("Lensvia Studio")
        icon = Path(__file__).with_name("camera.ico")
        self.setWindowIcon(QIcon(str(icon if icon.exists() else icon.parents[2] / "windows/camera.ico")))
        self.resize(1110, 705)
        main = QVBoxLayout(self)
        main.setContentsMargins(22, 16, 22, 18)
        main.setSpacing(15)
        header = QHBoxLayout()
        logo = label("")
        logo.setPixmap(self.windowIcon().pixmap(QSize(30, 30)))
        header.addWidget(logo)
        header.addWidget(label("Lensvia Studio", "brand"))
        header.addStretch()
        header.addWidget(label("USB"))
        self.device = QComboBox()
        self.device.setMinimumWidth(195)
        header.addWidget(self.device)
        self.refresh = button("Obnovit", self.reload)
        header.addWidget(self.refresh)
        main.addLayout(header)
        middle = QHBoxLayout()
        middle.setSpacing(22)
        main.addLayout(middle, 1)
        left = QVBoxLayout()
        left.setSpacing(12)
        middle.addLayout(left, 1)
        self.monitor = Monitor()
        left.addWidget(self.monitor, 1)
        self.status = label("Na telefonu zvol USB a zapni webkameru. Mikrofon i reakce v telefonu nech vypnuté.", "status")
        self.status.setWordWrap(True)
        self.status.setMinimumHeight(40)
        left.addWidget(self.status)
        actions = QHBoxLayout()
        self.toggle = button("Zapnout kameru", self.toggle_stream)
        self.toggle.setObjectName("primary")
        actions.addWidget(self.toggle)
        self.clear = button("Návrat", lambda: self.play(""))
        self.clear.setEnabled(False)
        actions.addWidget(self.clear)
        actions.addStretch()
        self.mirror = QCheckBox("Zrcadlit náhled")
        self.mirror.setChecked(True)
        actions.addWidget(self.mirror)
        left.addLayout(actions)
        side = QVBoxLayout()
        side.setSpacing(7)
        panel = QWidget()
        panel.setFixedWidth(296)
        panel.setLayout(side)
        side.setContentsMargins(0, 2, 0, 0)
        middle.addWidget(panel)
        first = QHBoxLayout()
        first.addWidget(label("Reakce", "section"))
        first.addStretch()
        self.auto = QCheckBox("Rozpoznávat gesta")
        self.auto.setChecked(True)
        self.auto.toggled.connect(self.set_auto)
        first.addWidget(self.auto)
        side.addLayout(first)
        self.trigger, self.kind, self.end = combo(LABELS), combo(TYPES), combo(DURATION)
        self.choose = button("Vybrat GIF, JPG nebo PNG", self.pick)
        self.choose.setMinimumWidth(1)
        self.test = button("Přehrát reakci", lambda: self.play(self.trigger.currentData()))
        for title, field in (("Gesto", self.trigger), ("Efekt", self.kind)):
            side.addWidget(label(title))
            side.addWidget(field)
        side.addWidget(self.choose)
        side.addWidget(label("Kdy skončit"))
        side.addWidget(self.end)
        side.addWidget(self.test)
        self.hint = label("")
        self.hint.setWordWrap(True)
        self.hint.setMinimumHeight(38)
        side.addWidget(self.hint)
        side.addStretch()
        side.addWidget(label("Prázdný pokoj", "section"))
        self.explain = label("")
        self.explain.setWordWrap(True)
        side.addWidget(self.explain)
        self.capture = button("Vyfotit za 7 s", self.countdown)
        self.forget = button("Smazat", self.delete_room)
        room_actions = QHBoxLayout()
        room_actions.addWidget(self.capture, 1)
        room_actions.addWidget(self.forget)
        side.addLayout(room_actions)
        side.addWidget(label("Mikrofon je ve Studiu vždy vypnutý."))
        self.trigger.currentIndexChanged.connect(self.sync)
        self.kind.currentIndexChanged.connect(self.changed)
        self.end.currentIndexChanged.connect(self.changed)
        self.timer = QTimer(self)
        self.timer.timeout.connect(self.tick)
        self.closing = False
        self.display_key = None
        self.reload()
        self.sync()

    def reload(self):
        try:
            available = devices()
        except (OSError, ValueError):
            available = {}
            self.status.setText("ADB neběží. Spusť adb start-server a klikni na Obnovit.")
        self.device.clear()
        for serial, model in available.items():
            self.device.addItem(model, serial)
            self.device.setItemData(self.device.count() - 1, serial, Qt.ItemDataRole.ToolTipRole)
        if self.serial in available:
            self.device.setCurrentIndex(list(available).index(self.serial))
        elif len(available) != 1 or self.serial:
            self.device.insertItem(0, "Vyber telefon" if available else "Připoj telefon", None)
            self.device.setCurrentIndex(0)

    def save(self):
        data = {"serial": self.device.currentData() or self.serial, "rules": self.rules}
        tmp = self.folder / "settings.tmp"
        try:
            tmp.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
            tmp.replace(self.folder / "settings.json")
        except OSError:
            self.status.setText("Nastavení se nepodařilo uložit.")

    def changed(self):
        rule = self.rules[self.trigger.currentData()]
        if self.kind.currentData() == "file" and not rule["path"]:
            self.pick()
            return
        rule.update(effect=self.kind.currentData(), end=self.end.currentData())
        self.save()
        self.sync()

    def pick(self):
        path, _ = QFileDialog.getOpenFileName(self, "Vybrat reakci", "", "Obrázky (*.gif *.jpg *.jpeg *.png)")
        if path:
            try:
                Media(path)
            except Exception:
                QMessageBox.warning(self, "Lensvia", "Vyber platný GIF, JPG nebo PNG do 16 MB a 50 milionů pixelů celkem.")
            else:
                self.rules[self.trigger.currentData()].update(effect="file", path=path)
                self.save()
        self.sync()

    def sync(self):
        key = self.trigger.currentData()
        rule = self.rules[key]
        live = self.session is not None
        for box, value in ((self.kind, rule["effect"]), (self.end, rule["end"])):
            box.blockSignals(True)
            box.setCurrentIndex(box.findData(value))
            box.blockSignals(False)
        self.end.setItemText(0, "Dokud je ruka nahoře" if key == "snap" else "Dokud držím gesto")
        self.end.setEnabled(not live and rule["effect"] != "off")
        self.choose.setText(self.choose.fontMetrics().elidedText(Path(rule["path"]).name,
                            Qt.TextElideMode.ElideMiddle, 244) if rule["effect"] == "file" else "Vybrat GIF, JPG nebo PNG")
        self.choose.setToolTip(rule["path"] if rule["effect"] == "file" else "GIF, JPG, PNG")
        self.hint.setText("Nastavení můžeš změnit po vypnutí kamery." if live else
                          "Spoj palec s prostředníkem a rychle je odděl. Pro návrat spusť ruku." if key == "snap"
                          else "Obrázek zmizí, když palec sklopíš." if key == "thumb" and rule["effect"] == "file" and rule["end"] == "hold"
                          else "Při ručním spuštění trvá držené gesto 4 sekundy.")
        self.explain.setText("Pozadí je uložené v počítači. Při větší změně záběru ho vyfoť znovu."
                             if self.room.exists() else
                             "Odsuň židli a odejdi ze záběru. Bez fotky se použije tmavé pozadí.")
        self.forget.setEnabled(not live and self.room.exists())
        for control in (self.kind, self.choose, self.device, self.refresh):
            control.setEnabled(not live)
        self.clear.setEnabled(live)
        self.test.setEnabled(live and rule["effect"] != "off")
        self.capture.setEnabled(live)
        self.toggle.setText("Vypnout kameru" if live else "Zapnout kameru")
        self.toggle.setObjectName("stop" if live else "primary")
        self.toggle.style().unpolish(self.toggle)
        self.toggle.style().polish(self.toggle)

    def play(self, key):
        if self.session:
            self.session.buttons.put(key)

    def set_auto(self, enabled):
        if self.session:
            self.session.automatic = enabled

    def delete_room(self):
        if QMessageBox.question(self, "Lensvia", "Smazat uložené pozadí?") == QMessageBox.StandardButton.Yes:
            try:
                self.room.unlink(missing_ok=True)
            except OSError:
                self.status.setText("Pozadí se nepodařilo smazat.")
            self.sync()

    def countdown(self):
        if self.session:
            self.session.record_at = 0 if self.session.record_at else time.monotonic() + 7

    def toggle_stream(self):
        if self.session:
            self.session.stop.set()
            self.toggle.setEnabled(False)
            self.status.setText("Vypínám kameru…")
            self.monitor.show_frame(None, False)
            return
        if not self.device.currentData():
            self.status.setText("Připoj telefon přes USB, povol ladění a klikni na Obnovit.")
            return
        self.serial = self.device.currentData()
        self.save()
        self.session = Session(self.serial, self.rules, self.room)
        self.session.automatic = self.auto.isChecked()
        self.session.start()
        self.status.setText("Připojuji telefon…")
        self.sync()
        self.timer.start(33)

    def tick(self):
        s = self.session
        if not s.thread.is_alive():
            self.status.setText(s.error or "Kamera je vypnutá. Po opětovném zapnutí ji v hovoru vyber znovu.")
            self.timer.stop()
            self.session = self.last = None
            self.monitor.show_frame(None, False)
            self.toggle.setEnabled(True)
            self.capture.setText("Vyfotit za 7 s")
            self.sync()
            if self.closing:
                self.close()
            return
        if s.stop.is_set():
            return
        if s.connection:
            self.status.setText(s.connection)
            if self.last is not None:
                self.last = None
                self.monitor.show_frame(None, False)
            return
        frame = s.preview
        if frame is None:
            return
        display_key = (self.monitor.size(), self.mirror.isChecked())
        if frame is not self.last or display_key != self.display_key:
            self.display_key = display_key
            self.last = frame
            self.monitor.show_frame(frame, self.mirror.isChecked())
        left = max(0, int(s.record_at - time.monotonic() + .99))
        self.capture.setText(f"Zrušit focení ({left} s)" if left else "Vyfotit za 7 s")
        self.status.setText("   ·   ".join(filter(None, (f"{frame.shape[1]} × {frame.shape[0]}",
                        f"{s.fps} fps" if s.fps else "", LABELS.get(s.effect, ""), s.warning,
                        "Odejdi ze záběru i se židlí" if left else s.room_state))))
        if self.room.exists() and not self.explain.text().startswith("Pozadí je"):
            self.sync()

    def closeEvent(self, event):
        if self.session:
            self.closing = True
            self.session.stop.set()
            self.monitor.show_frame(None, False)
            self.status.setText("Ukončuji přenos…")
            event.ignore()
            return
        event.accept()


if __name__ == "__main__":
    cv.setNumThreads(2)
    app = QApplication(sys.argv)
    app.setStyle("Fusion")
    app.setStyleSheet(STYLE)
    window = Studio()
    window.show()
    sys.exit(app.exec())
