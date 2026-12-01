"""IPTV Lite для Windows: список каналов + встроенный плеер (QtMultimedia, FFmpeg-бэкенд)."""
from __future__ import annotations

import os
import sys
import threading
import time
from datetime import datetime
from typing import List, Optional

os.environ.setdefault("QT_MEDIA_BACKEND", "ffmpeg")

from PySide6.QtCore import QObject, Qt, QTimer, QUrl, Signal  # noqa: E402
from PySide6.QtGui import QAction, QKeySequence, QShortcut  # noqa: E402
from PySide6.QtMultimedia import QAudioOutput, QMediaPlayer  # noqa: E402
from PySide6.QtMultimediaWidgets import QVideoWidget  # noqa: E402
from PySide6.QtWidgets import (QApplication, QFileDialog, QHBoxLayout, QInputDialog, QLabel,  # noqa: E402
                               QListWidget, QListWidgetItem, QMainWindow, QMenu, QMessageBox,
                               QPushButton, QSlider, QSplitter, QVBoxLayout, QWidget)

from . import core  # noqa: E402

STYLE = """
QWidget { background:#111318; color:#e6e9ee; font-size:13px; }
QListWidget { border:none; }
QListWidget::item { padding:7px 8px; }
QListWidget::item:selected, QListWidget::item:hover { background:#2a2f3a; }
QListWidget::item:selected { border-left:3px solid #ff8a24; }
QPushButton { background:#2a2f3a; border:1px solid #2a2f3a; border-radius:8px; padding:7px 14px; }
QPushButton:hover { background:#3a4150; }
QPushButton:focus { border:1px solid #ff8a24; }
QPushButton:pressed { background:#ff8a24; color:#111318; }
QPushButton::menu-indicator { image:none; }
QMenu { background:#1b1f27; border:1px solid #2a2f3a; }
QMenu::item { padding:8px 22px; }
QMenu::item:selected { background:#ff8a24; color:#111318; }
"""
EPG_MAX_AGE = 12 * 3600


class _Bus(QObject):
    """Передаёт результаты фоновых потоков в главный поток Qt."""
    playlist = Signal(str, str)      # text, label
    epg = Signal(object)
    message = Signal(str)


class MainWindow(QMainWindow):
    def __init__(self, folder: Optional[str] = None, autoload: bool = True) -> None:
        super().__init__()
        self.setWindowTitle("IPTV Lite")
        self.resize(1100, 640)
        self.folder = folder or core.settings_path()
        self.settings = core.load_settings(self.folder)
        self.all: List[core.Channel] = []
        self.shown: List[core.Channel] = []
        self.group: Optional[str] = None
        self.fav_only = False
        self.query = ""
        self.epg: Optional[core.Epg] = None
        self.header_epg: Optional[str] = None
        self.favs = set(self.settings.get("fav", []))
        self.pos = -1

        self.bus = _Bus()
        self.bus.playlist.connect(self._on_playlist)
        self.bus.epg.connect(self._on_epg)
        self.bus.message.connect(self._status)

        # --- плеер
        self.player = QMediaPlayer(self)
        self.audio = QAudioOutput(self)
        self.audio.setVolume(self.settings.get("volume", 70) / 100.0)
        self.audio.setMuted(bool(self.settings.get("muted", False)))
        self.player.setAudioOutput(self.audio)
        self.video = QVideoWidget()
        self.player.setVideoOutput(self.video)
        self.player.errorOccurred.connect(self._on_error)

        # --- левая панель
        left = QWidget()
        lv = QVBoxLayout(left)
        lv.setContentsMargins(8, 8, 4, 8)
        bar = QHBoxLayout()
        title = QLabel("IPTV Lite")
        title.setStyleSheet("font-size:18px;font-weight:700;")
        self.menu_btn = QPushButton("☰  Меню")
        self.menu_btn.setMenu(self._build_menu())
        bar.addWidget(title, 1)
        bar.addWidget(self.menu_btn)
        self.status = QLabel("Откройте меню и добавьте плейлист")
        self.status.setStyleSheet("color:#8a94a3;font-size:12px;")
        self.status.setWordWrap(True)
        self.list = QListWidget()
        self.list.itemActivated.connect(lambda it: self.play(self.list.row(it)))
        self.list.itemClicked.connect(lambda it: self.play(self.list.row(it)))
        self.list.setContextMenuPolicy(Qt.CustomContextMenu)
        self.list.customContextMenuRequested.connect(self._list_menu)
        lv.addLayout(bar)
        lv.addWidget(self.status)
        lv.addWidget(self.list, 1)

        # --- правая панель
        right = QWidget()
        rv = QVBoxLayout(right)
        rv.setContentsMargins(4, 8, 8, 8)
        self.now_title = QLabel("")
        self.now_title.setStyleSheet("font-size:16px;font-weight:700;")
        self.now_epg = QLabel("")
        self.now_epg.setStyleSheet("color:#ffd9b0;")
        rv.addWidget(self.now_title)
        rv.addWidget(self.now_epg)
        rv.addWidget(self.video, 1)
        snd = QHBoxLayout()
        self.mute_btn = QPushButton()
        self.mute_btn.setFixedWidth(48)
        self.mute_btn.setToolTip("Без звука (M)")
        self.mute_btn.clicked.connect(self.toggle_mute)
        self.volume = QSlider(Qt.Horizontal)
        self.volume.setRange(0, 100)
        self.volume.setValue(int(self.settings.get("volume", 70)))
        self.volume.setToolTip("Громкость (↑ ↓ или колесо мыши)")
        self.volume.valueChanged.connect(self._on_volume)
        self.vol_label = QLabel()
        self.vol_label.setFixedWidth(40)
        snd.addWidget(self.mute_btn)
        snd.addWidget(self.volume, 1)
        snd.addWidget(self.vol_label)
        rv.addLayout(snd)
        self._show_volume()

        split = QSplitter()
        split.addWidget(left)
        split.addWidget(right)
        split.setStretchFactor(1, 1)
        split.setSizes([360, 740])
        self.setCentralWidget(split)

        for key, fn in ((Qt.Key_Space, self.toggle_pause), (Qt.Key_F, self.toggle_fullscreen),
                        (Qt.Key_Escape, self.exit_fullscreen), (Qt.Key_PageDown, lambda: self.step(1)),
                        (Qt.Key_PageUp, lambda: self.step(-1)),
                        (Qt.Key_Up, lambda: self.change_volume(5)), (Qt.Key_Down, lambda: self.change_volume(-5)),
                        (Qt.Key_M, self.toggle_mute)):
            QShortcut(QKeySequence(key), self).activated.connect(fn)
        self._tick = QTimer(self)
        self._tick.timeout.connect(self._refresh_epg_view)
        self._tick.start(30_000)

        if autoload:
            self._autostart()

    # ----------------------------------------------------------------- меню
    def _build_menu(self) -> QMenu:
        m = QMenu(self)
        for text, fn in (("Плейлист по ссылке…", self.ask_url), ("Открыть файл…", self.pick_file),
                         ("Группы и избранное…", self.choose_group), ("Поиск…", self.ask_search),
                         ("Телепрограмма (XMLTV)…", self.ask_epg)):
            act = QAction(text, self)
            act.triggered.connect(fn)
            m.addAction(act)
        return m

    def _list_menu(self, point) -> None:
        item = self.list.itemAt(point)
        if not item:
            return
        ch = self.shown[self.list.row(item)]
        m = QMenu(self)
        act = m.addAction("Убрать из избранного" if ch.url in self.favs else "★ В избранное")
        if m.exec(self.list.mapToGlobal(point)) is act:
            self.favs ^= {ch.url}
            self._save()
            self.refilter()

    # ------------------------------------------------------------ загрузка
    def _status(self, text: str) -> None:
        self.status.setText(text)

    def ask_url(self) -> None:
        url, ok = QInputDialog.getText(self, "Ссылка на плейлист", "M3U / M3U8:", text=self.settings.get("url", ""))
        if ok and url.strip():
            self.load_url(url.strip())

    def load_url(self, url: str) -> None:
        if "://" not in url:
            url = "http://" + url
        self._status("Загрузка…")

        def work() -> None:
            try:
                text = core.decode_bytes(core.fetch(url))
                self.settings["url"] = url
                self.bus.playlist.emit(text, "Загружено")
            except Exception as e:  # noqa: BLE001 — показываем причину пользователю
                self.bus.message.emit(f"Не удалось загрузить: {e}")

        threading.Thread(target=work, daemon=True).start()

    def pick_file(self) -> None:
        path, _ = QFileDialog.getOpenFileName(self, "Плейлист", "", "Плейлисты (*.m3u *.m3u8);;Все файлы (*)")
        if path:
            with open(path, "rb") as f:
                self._on_playlist(core.decode_bytes(f.read()), os.path.basename(path))

    def _on_playlist(self, text: str, label: str) -> None:
        chs = core.parse_m3u(text)
        if not chs:
            self._status("Каналы не найдены")
            return
        self.header_epg = core.epg_url_from_header(text)
        try:
            with open(os.path.join(self.folder, "playlist.m3u"), "w", encoding="utf-8") as f:
                f.write(text)
        except OSError:
            pass
        self._save()
        self.all, self.group, self.fav_only, self.query = chs, None, False, ""
        self.refilter()
        self._status(f"{label} · каналов: {len(chs)}")
        if not self.settings.get("epg") and self.header_epg:
            self.load_epg(self.header_epg, force=False)

    def _autostart(self) -> None:
        path = os.path.join(self.folder, "playlist.m3u")
        if os.path.exists(path):
            with open(path, "rb") as f:
                self._on_playlist(core.decode_bytes(f.read()), "Из памяти")
            last = self.settings.get("last")
            for i, ch in enumerate(self.shown):     # последний просмотренный канал включается сразу
                if ch.url == last:
                    self.play(i)
                    break
        if self.settings.get("epg"):
            self.load_epg(self.settings["epg"], force=False)

    # --------------------------------------------------------- телепрограмма
    def ask_epg(self) -> None:
        cur = self.settings.get("epg") or self.header_epg or ""
        state = f"Загружена: каналов {len(self.epg.by_id)}." if self.epg else "Не загружена."
        url, ok = QInputDialog.getText(self, "Телепрограмма (XMLTV)",
                                       f"{state}\nСсылка на .xml или .xml.gz (пусто — убрать):", text=cur)
        if not ok:
            return
        url = url.strip()
        if not url:
            self.settings.pop("epg", None)
            self.epg = None
            self._save()
            self.refilter()
            return
        if "://" not in url:
            url = "http://" + url
        self.settings["epg"] = url
        self._save()
        self.load_epg(url, force=True)

    def load_epg(self, url: str, force: bool) -> None:
        cache = os.path.join(self.folder, "epg.bin")

        def work() -> None:
            try:
                fresh = os.path.exists(cache) and time.time() - os.path.getmtime(cache) < EPG_MAX_AGE
                if force or not fresh:
                    with open(cache, "wb") as f:
                        f.write(core.fetch(url, timeout=60))
                with open(cache, "rb") as f:
                    self.bus.epg.emit(core.parse_xmltv(f.read(), datetime.now().astimezone()))
            except Exception as e:  # noqa: BLE001
                self.bus.message.emit(f"Телепрограмма не загружена: {e}")

        threading.Thread(target=work, daemon=True).start()

    def _on_epg(self, epg) -> None:
        self.epg = epg
        self._status(f"Телепрограмма: каналов {len(epg.by_id)}")
        self.refilter()
        self._refresh_epg_view()

    # ------------------------------------------------------------- фильтры
    def choose_group(self) -> None:
        if not self.all:
            return
        groups = sorted({c.group for c in self.all if c.group})
        items = ["Все группы", "★ Избранное"] + groups
        item, ok = QInputDialog.getItem(self, "Группа", "Показать:", items, 0, False)
        if ok:
            self.fav_only = item == "★ Избранное"
            self.group = item if item in groups else None
            self.refilter()

    def ask_search(self) -> None:
        q, ok = QInputDialog.getText(self, "Поиск", "Название или группа (пусто — сбросить):", text=self.query)
        if ok:
            self.query = q.strip()
            self.refilter()

    def refilter(self) -> None:
        q = self.query.lower()
        self.shown = [c for c in self.all
                      if (not self.fav_only or c.url in self.favs)
                      and (self.group is None or c.group == self.group)
                      and (not q or q in c.key)]
        self.list.clear()
        now = datetime.now().astimezone()
        for c in self.shown:
            sub = c.group
            if self.epg:
                p = self.epg.current(c, now)
                if p:
                    sub = f"{p.start.astimezone():%H:%M} {p.title}" + (f"  ·  {sub}" if sub else "")
            text = ("★ " if c.url in self.favs else "") + c.name + (f"\n{sub}" if sub else "")
            self.list.addItem(QListWidgetItem(text))
        if self.all:
            self._status(f"Показано {len(self.shown)} из {len(self.all)}"
                         + (" · избранное" if self.fav_only else f" · {self.group}" if self.group else "")
                         + (f" · поиск «{self.query}»" if q else ""))

    # --------------------------------------------------------------- плеер
    def play(self, row: int) -> None:
        if not 0 <= row < len(self.shown):
            return
        self.pos = row
        ch = self.shown[row]
        self.settings["last"] = ch.url
        self._save()
        self.list.setCurrentRow(row)
        self.now_title.setText(ch.name)
        self.player.stop()
        self.player.setSource(QUrl(ch.url))
        self.player.play()
        self._refresh_epg_view()

    def step(self, d: int) -> None:
        if self.shown:
            self.play((max(self.pos, 0) + d) % len(self.shown))

    def toggle_pause(self) -> None:
        if self.player.playbackState() == QMediaPlayer.PlayingState:
            self.player.pause()
        else:
            self.player.play()

    def _show_volume(self) -> None:
        muted = self.audio.isMuted() or self.volume.value() == 0
        self.mute_btn.setText("🔇" if muted else "🔊")
        self.vol_label.setText("0%" if muted and self.audio.isMuted() else f"{self.volume.value()}%")

    def _on_volume(self, v: int) -> None:
        self.audio.setVolume(v / 100.0)
        if v > 0 and self.audio.isMuted():
            self.audio.setMuted(False)
        self.settings["volume"], self.settings["muted"] = v, self.audio.isMuted()
        self._show_volume()
        self._save()

    def change_volume(self, delta: int) -> None:
        self.volume.setValue(max(0, min(100, self.volume.value() + delta)))

    def toggle_mute(self) -> None:
        self.audio.setMuted(not self.audio.isMuted())
        self.settings["muted"] = self.audio.isMuted()
        self._show_volume()
        self._save()

    def wheelEvent(self, e) -> None:  # noqa: N802 — колесо мыши над окном меняет громкость
        if self.video.underMouse():
            self.change_volume(5 if e.angleDelta().y() > 0 else -5)
            e.accept()
        else:
            super().wheelEvent(e)

    def toggle_fullscreen(self) -> None:
        self.video.setFullScreen(not self.video.isFullScreen())

    def exit_fullscreen(self) -> None:
        if self.video.isFullScreen():
            self.video.setFullScreen(False)

    def _on_error(self, _err, message: str = "") -> None:
        self.now_epg.setText(f"Не удалось воспроизвести: {message or 'ошибка'}")

    def _refresh_epg_view(self) -> None:
        if not (self.epg and 0 <= self.pos < len(self.shown)):
            return
        ch, now = self.shown[self.pos], datetime.now().astimezone()
        lines = []
        p = self.epg.current(ch, now)
        if p:
            lines.append(f"Сейчас: {p.start.astimezone():%H:%M}–{p.stop.astimezone():%H:%M}  {p.title}")
        n = self.epg.next(ch, now)
        if n:
            lines.append(f"Далее: {n.start.astimezone():%H:%M}  {n.title}")
        self.now_epg.setText("\n".join(lines))

    def _save(self) -> None:
        self.settings["fav"] = sorted(self.favs)
        core.save_settings(self.folder, self.settings)

    def closeEvent(self, e) -> None:  # noqa: N802
        self.player.stop()
        super().closeEvent(e)


def main() -> int:
    app = QApplication(sys.argv)
    app.setStyleSheet(STYLE)
    win = MainWindow()
    win.show()
    return app.exec()
