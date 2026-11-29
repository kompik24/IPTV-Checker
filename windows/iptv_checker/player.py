"""Встроенный лёгкий плеер на QtMultimedia (бэкенд FFmpeg, входит в PySide6)."""
from __future__ import annotations

import os

# Явно выбираем FFmpeg-бэкенд: он понимает HLS, MPEG-TS, udp, rtsp.
os.environ.setdefault("QT_MEDIA_BACKEND", "ffmpeg")

from PySide6.QtCore import QTimer, QUrl, Qt, Signal  # noqa: E402
from PySide6.QtGui import QKeySequence, QShortcut  # noqa: E402
from PySide6.QtMultimedia import QAudioOutput, QMediaPlayer  # noqa: E402
from PySide6.QtMultimediaWidgets import QVideoWidget  # noqa: E402
from PySide6.QtWidgets import (QCheckBox, QHBoxLayout, QLabel, QPushButton, QSlider,  # noqa: E402
                               QVBoxLayout, QWidget)

NO_DATA_TIMEOUT_MS = 20_000
OK_COLOR = "#6dd58c"
BAD_COLOR = "#ff6b6b"
WAIT_COLOR = "#ffb15c"


def _fmt_time(ms: int) -> str:
    s = max(0, ms) // 1000
    return f"{s // 3600:d}:{s % 3600 // 60:02d}:{s % 60:02d}" if s >= 3600 else f"{s // 60:d}:{s % 60:02d}"


class PlayerPanel(QWidget):
    """Панель просмотра канала: видео, пауза, громкость, переход к соседним каналам."""

    closed = Signal()
    prev_requested = Signal()
    next_requested = Signal()

    def __init__(self, parent: QWidget | None = None) -> None:
        super().__init__(parent)
        self.setMinimumWidth(360)
        self._url = ""
        self._error = False

        self.player = QMediaPlayer(self)
        self.audio = QAudioOutput(self)
        self.audio.setVolume(0.7)
        self.player.setAudioOutput(self.audio)
        self.video = QVideoWidget()
        self.video.setMinimumSize(320, 180)
        self.video.setStyleSheet("background:#000;")
        self.player.setVideoOutput(self.video)

        lay = QVBoxLayout(self)
        lay.setContentsMargins(8, 0, 0, 0)
        lay.setSpacing(6)

        head = QHBoxLayout()
        self.title = QLabel("Плеер")
        self.title.setStyleSheet("font-size:15px;font-weight:700;color:#e6e9ee;")
        self.title.setTextInteractionFlags(Qt.NoTextInteraction)
        btn_close = QPushButton("✕")
        btn_close.setFixedWidth(34)
        btn_close.setToolTip("Закрыть плеер")
        btn_close.clicked.connect(self.close_panel)
        head.addWidget(self.title, 1)
        head.addWidget(btn_close)
        lay.addLayout(head)

        self.info = QLabel("")
        self.info.setStyleSheet("color:#8fb8e8;")
        self.info.setWordWrap(True)
        lay.addWidget(self.info)

        lay.addWidget(self.video, 1)

        self.status = QLabel("")
        self.status.setWordWrap(True)
        lay.addWidget(self.status)

        ctl = QHBoxLayout()
        self.btn_prev = QPushButton("◀ Назад")
        self.btn_play = QPushButton("Пауза")
        self.btn_next = QPushButton("Далее ▶")
        self.btn_prev.setToolTip("Предыдущий рабочий канал (P)")
        self.btn_next.setToolTip("Следующий рабочий канал (N)")
        self.btn_play.setToolTip("Пауза / продолжить (Пробел)")
        self.btn_prev.clicked.connect(self.prev_requested)
        self.btn_next.clicked.connect(self.next_requested)
        self.btn_play.clicked.connect(self.toggle_pause)
        for b in (self.btn_prev, self.btn_play, self.btn_next):
            ctl.addWidget(b)
        lay.addLayout(ctl)

        snd = QHBoxLayout()
        self.mute = QCheckBox("Без звука")
        self.mute.toggled.connect(self.audio.setMuted)
        self.volume = QSlider(Qt.Horizontal)
        self.volume.setRange(0, 100)
        self.volume.setValue(70)
        self.volume.valueChanged.connect(lambda v: self.audio.setVolume(v / 100.0))
        btn_full = QPushButton("На весь экран")
        btn_full.setToolTip("Esc — выйти из полноэкранного режима (F)")
        btn_full.clicked.connect(self.toggle_fullscreen)
        snd.addWidget(QLabel("Громкость"))
        snd.addWidget(self.volume, 1)
        snd.addWidget(self.mute)
        snd.addWidget(btn_full)
        lay.addLayout(snd)

        # Таймер: если данные не пошли — сообщаем, а не висим молча.
        self._no_data = QTimer(self)
        self._no_data.setSingleShot(True)
        self._no_data.setInterval(NO_DATA_TIMEOUT_MS)
        self._no_data.timeout.connect(self._on_no_data)

        self.player.errorOccurred.connect(self._on_error)
        self.player.mediaStatusChanged.connect(self._on_media_status)
        self.player.playbackStateChanged.connect(self._on_state)
        self.player.positionChanged.connect(self._on_position)

        for key, fn in ((Qt.Key_Space, self.toggle_pause), (Qt.Key_F, self.toggle_fullscreen),
                        (Qt.Key_N, self.next_requested.emit), (Qt.Key_P, self.prev_requested.emit)):
            sc = QShortcut(QKeySequence(key), self)
            sc.setContext(Qt.WidgetWithChildrenShortcut)
            sc.activated.connect(fn)

    # ------------------------------------------------------------ public
    @property
    def url(self) -> str:
        return self._url

    def play(self, name: str, url: str, info: str = "") -> None:
        """Запускает канал. Предыдущий поток освобождается."""
        self.player.stop()
        self._url = url
        self._error = False
        self.title.setText(name)
        self.title.setToolTip(name)
        self.info.setText(info)
        self._set_status("Подключение…", WAIT_COLOR)
        self.player.setSource(QUrl(url))
        self.player.play()
        self._no_data.start()

    def toggle_pause(self) -> None:
        if self.player.playbackState() == QMediaPlayer.PlayingState:
            self.player.pause()
        elif self._url:
            self.player.play()

    def toggle_fullscreen(self) -> None:
        self.video.setFullScreen(not self.video.isFullScreen())

    def stop(self) -> None:
        self._no_data.stop()
        self.player.stop()
        self.player.setSource(QUrl())
        self._url = ""

    def close_panel(self) -> None:
        self.stop()
        self.hide()
        self.closed.emit()

    # ----------------------------------------------------------- handlers
    def _set_status(self, text: str, color: str) -> None:
        self.status.setText(text)
        self.status.setStyleSheet(f"color:{color};")

    def _on_state(self, state) -> None:
        self.btn_play.setText("Пауза" if state == QMediaPlayer.PlayingState else "Играть")

    def _on_position(self, pos: int) -> None:
        if pos > 0 and self.player.playbackState() == QMediaPlayer.PlayingState:
            # Поток мог оказаться просто медленным: после «нет данных» сообщение снимается.
            self._no_data.stop()
            self._error = False
            self._set_status(f"Воспроизводится · {_fmt_time(pos)}", OK_COLOR)

    def _on_media_status(self, status) -> None:
        S = QMediaPlayer
        if self._error:
            return
        if status in (S.LoadingMedia, S.StalledMedia, S.BufferingMedia):
            text = "Буферизация…" if status != S.LoadingMedia else "Подключение…"
            self._set_status(text, WAIT_COLOR)
        elif status == S.EndOfMedia:
            self._no_data.stop()
            self._set_status("Поток завершился", WAIT_COLOR)
        elif status == S.InvalidMedia:
            self._on_error(QMediaPlayer.FormatError, "формат потока не поддерживается")

    def _on_error(self, error, message: str = "") -> None:
        self._no_data.stop()
        self._error = True
        reason = message or "ошибка воспроизведения"
        self._set_status(f"Не удалось воспроизвести: {reason}. Попробуйте открыть во VLC "
                         "(некоторые каналы требуют особые заголовки).", BAD_COLOR)

    def _on_no_data(self) -> None:
        if self.player.position() <= 0 and not self._error:
            self._error = True
            self._set_status("Нет данных за 20 секунд. Канал может быть недоступен или требует "
                             "особые заголовки — попробуйте открыть во VLC.", BAD_COLOR)
