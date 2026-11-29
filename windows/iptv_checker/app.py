"""Графический интерфейс IPTV Checker (PySide6)."""
from __future__ import annotations

import os
import subprocess
import sys
import threading

from PySide6.QtCore import (QAbstractTableModel, QModelIndex, QObject, QSettings, QSortFilterProxyModel,
                            Qt, QTimer, Signal)
from PySide6.QtGui import QAction, QBrush, QColor, QGuiApplication, QPalette
from PySide6.QtWidgets import (QApplication, QCheckBox, QComboBox, QFileDialog, QFrame, QHBoxLayout, QHeaderView,
                               QLabel, QLineEdit, QMainWindow, QMenu, QMessageBox, QProgressBar, QPushButton,
                               QSpinBox, QSplitter, QTableView, QVBoxLayout, QWidget)

from . import core
from .player import PlayerPanel

APP_NAME = "IPTV Checker"
ACCENT = "#f28c18"
COLORS = {core.WORKING: "#6dd58c", core.FAILED: "#ff6b6b", core.TIMEOUT: "#ffb15c", core.ERROR: "#ffb15c"}

COLUMNS = ["Канал", "Группа", "Статус", "Разрешение", "Качество", "Битрейт", "Кодек", "FPS", "Отклик", "Комментарий"]
COL_NAME, COL_GROUP, COL_STATUS, COL_RES, COL_QUALITY, COL_BITRATE, COL_CODEC, COL_FPS, COL_PING, COL_NOTE = range(10)
SORT_ROLE = int(Qt.UserRole) + 1
CHANNEL_ROLE = int(Qt.UserRole) + 2


class ChannelModel(QAbstractTableModel):
    def __init__(self) -> None:
        super().__init__()
        self.channels: list = []
        self.results: dict = {}

    def set_channels(self, channels: list) -> None:
        self.beginResetModel()
        self.channels = channels
        self.results = {}
        self.endResetModel()

    def clear_results(self, ids=None) -> None:
        if ids is None:
            self.results = {}
        else:
            for i in ids:
                self.results.pop(i, None)
        if self.channels:
            self.dataChanged.emit(self.index(0, 0), self.index(len(self.channels) - 1, len(COLUMNS) - 1))

    def set_result(self, channel_id: int, result: core.Result) -> None:
        self.results[channel_id] = result
        if 0 <= channel_id < len(self.channels):
            self.dataChanged.emit(self.index(channel_id, 0), self.index(channel_id, len(COLUMNS) - 1))

    # --- модель
    def rowCount(self, parent=QModelIndex()) -> int:
        return 0 if parent.isValid() else len(self.channels)

    def columnCount(self, parent=QModelIndex()) -> int:
        return 0 if parent.isValid() else len(COLUMNS)

    def headerData(self, section, orientation, role=Qt.DisplayRole):
        if orientation == Qt.Horizontal and role == Qt.DisplayRole:
            return COLUMNS[section]
        return None

    def data(self, index: QModelIndex, role=Qt.DisplayRole):
        if not index.isValid():
            return None
        ch = self.channels[index.row()]
        r = self.results.get(ch.id)
        info = r.info if r else None
        col = index.column()
        if role == CHANNEL_ROLE:
            return ch
        if role == Qt.DisplayRole:
            if col == COL_NAME:
                return ch.name
            if col == COL_GROUP:
                return ch.group
            if col == COL_STATUS:
                return core.STATUS_LABELS.get(r.status, "") if r else ""
            if col == COL_RES:
                return info.resolution if info else ""
            if col == COL_QUALITY:
                return info.quality if info else ""
            if col == COL_BITRATE:
                return info.bitrate_text if info else ""
            if col == COL_CODEC:
                if not info:
                    return ""
                return " / ".join(x for x in (info.video_codec, info.audio_codec) if x)
            if col == COL_FPS:
                return f"{info.fps:g}" if info and info.fps else ""
            if col == COL_PING:
                return f"{r.elapsed_ms} мс" if r else ""
            if col == COL_NOTE:
                return r.detail if r else ""
        elif role == Qt.ForegroundRole and col == COL_STATUS and r:
            return QBrush(QColor(COLORS.get(r.status, "#ffffff")))
        elif role == Qt.ToolTipRole and col == COL_NAME:
            return ch.url if not any(k in ch.url.lower() for k in ("token=", "password=", "@")) else core.mask_url(ch.url)
        elif role == SORT_ROLE:
            if col == COL_RES:
                return info.height if info else 0
            if col == COL_BITRATE:
                return info.bitrate if info else 0
            if col == COL_FPS:
                return info.fps if info else 0.0
            if col == COL_PING:
                return r.elapsed_ms if r else 0
            if col == COL_QUALITY:
                return info.height if info else 0
            if col == COL_NAME:
                return ch.id  # исходный порядок плейлиста
            return str(self.data(index, Qt.DisplayRole) or "").lower()
        return None


class FilterProxy(QSortFilterProxyModel):
    def __init__(self) -> None:
        super().__init__()
        self.status_filter = "Все"
        self.min_height = 0
        self.query = ""
        self.group = ""
        self.setSortRole(SORT_ROLE)

    def set_filters(self, status: str, min_height: int, query: str, group: str) -> None:
        self.status_filter, self.min_height, self.query, self.group = status, min_height, query, group
        self.invalidateFilter()

    def filterAcceptsRow(self, row: int, parent: QModelIndex) -> bool:
        m: ChannelModel = self.sourceModel()
        ch = m.channels[row]
        return core.matches(ch, m.results.get(ch.id), self.status_filter, self.min_height, self.query, self.group)


class Bridge(QObject):
    """Передаёт события из рабочих потоков в поток интерфейса."""
    result = Signal(object, object)
    finished = Signal(bool)


class Tile(QFrame):
    def __init__(self, title: str, color: str = "#ffffff") -> None:
        super().__init__()
        self.setObjectName("tile")
        lay = QVBoxLayout(self)
        lay.setContentsMargins(12, 8, 12, 8)
        lay.setSpacing(0)
        self.value = QLabel("0")
        self.value.setStyleSheet(f"font-size:22px;font-weight:700;color:{color};")
        self.value.setAlignment(Qt.AlignCenter)
        cap = QLabel(title)
        cap.setStyleSheet("color:#aab2bd;font-size:11px;")
        cap.setAlignment(Qt.AlignCenter)
        lay.addWidget(self.value)
        lay.addWidget(cap)

    def set(self, v) -> None:
        self.value.setText(str(v))


STYLE = f"""
QWidget {{ font-size: 13px; }}
QFrame#tile {{ background:#202630; border-radius:10px; }}
QPushButton {{ background:#2a323d; border:1px solid #3a4452; border-radius:6px; padding:6px 14px; }}
QPushButton:hover {{ background:#344050; }}
QPushButton:disabled {{ color:#7b8590; background:#232a33; }}
QPushButton#primary {{ background:{ACCENT}; color:#111318; font-weight:700; border:0; }}
QPushButton#primary:disabled {{ background:#6b4a1f; color:#222; }}
QProgressBar {{ background:#2a323d; border:1px solid #3a4452; border-radius:7px; text-align:center; height:22px; color:white; font-weight:600; }}
QProgressBar::chunk {{ background:{ACCENT}; border-radius:6px; }}
QTableView {{ background:#1b1f26; alternate-background-color:#202630; gridline-color:#2a323d; selection-background-color:#3b4a5e; }}
QHeaderView::section {{ background:#2a323d; color:#e6e9ee; padding:5px; border:0; border-right:1px solid #3a4452; }}
QLineEdit, QComboBox, QSpinBox {{ background:#1b1f26; border:1px solid #3a4452; border-radius:5px; padding:4px 6px; }}
"""


def apply_dark_theme(app: QApplication) -> None:
    app.setStyle("Fusion")
    p = QPalette()
    p.setColor(QPalette.Window, QColor("#111318"))
    p.setColor(QPalette.WindowText, QColor("#e6e9ee"))
    p.setColor(QPalette.Base, QColor("#1b1f26"))
    p.setColor(QPalette.AlternateBase, QColor("#202630"))
    p.setColor(QPalette.Text, QColor("#e6e9ee"))
    p.setColor(QPalette.Button, QColor("#2a323d"))
    p.setColor(QPalette.ButtonText, QColor("#e6e9ee"))
    p.setColor(QPalette.Highlight, QColor(ACCENT))
    p.setColor(QPalette.HighlightedText, QColor("#111318"))
    p.setColor(QPalette.ToolTipBase, QColor("#202630"))
    p.setColor(QPalette.ToolTipText, QColor("#e6e9ee"))
    app.setPalette(p)
    app.setStyleSheet(STYLE)


class MainWindow(QMainWindow):
    def __init__(self) -> None:
        super().__init__()
        self.setWindowTitle(APP_NAME)
        self.resize(1280, 780)
        self.settings = QSettings("IPTVChecker", "IPTVChecker")
        self.tools = core.locate_tools()
        self.model = ChannelModel()
        self.proxy = FilterProxy()
        self.proxy.setSourceModel(self.model)
        self.scanner: core.Scanner | None = None
        self.bridge = Bridge()
        self.bridge.result.connect(self._on_result)
        self.bridge.finished.connect(self._on_finished)
        self.done = 0
        self.total = 0
        self.counts = {core.WORKING: 0, core.FAILED: 0, "unclear": 0}
        self._build_ui()
        self._load_settings()
        self._refresh_stats()
        if not self.tools.ok:
            QTimer.singleShot(300, self._warn_no_tools)

    # ------------------------------------------------------------------ UI
    def _build_ui(self) -> None:
        root = QWidget()
        self.setCentralWidget(root)
        v = QVBoxLayout(root)
        v.setContentsMargins(14, 12, 14, 12)
        v.setSpacing(10)

        title = QLabel(f'<span style="font-size:22px;font-weight:700;color:{ACCENT}">IPTV Checker</span>'
                       '<span style="color:#aab2bd"> — проверка плейлистов M3U / M3U8</span>')
        v.addWidget(title)

        row = QHBoxLayout()
        self.source = QLineEdit()
        self.source.setPlaceholderText("Ссылка на плейлист или путь к файлу")
        self.source.returnPressed.connect(self.load_source)
        b_load = QPushButton("Загрузить")
        b_load.clicked.connect(self.load_source)
        b_file = QPushButton("Файл…")
        b_file.clicked.connect(self.open_file)
        row.addWidget(self.source, 1)
        row.addWidget(b_load)
        row.addWidget(b_file)
        v.addLayout(row)

        opts = QHBoxLayout()
        self.workers = QSpinBox(); self.workers.setRange(1, 100); self.workers.setValue(16)
        self.timeout = QSpinBox(); self.timeout.setRange(2, 120); self.timeout.setValue(10); self.timeout.setSuffix(" с")
        self.deep = QCheckBox("Проверять декодирование")
        self.deep.setToolTip("Дополнительно декодировать поток несколько секунд (медленнее, но надёжнее)")
        self.deep_sec = QSpinBox(); self.deep_sec.setRange(1, 60); self.deep_sec.setValue(5); self.deep_sec.setSuffix(" с")
        self.deep_sec.setEnabled(False)
        self.deep.toggled.connect(self.deep_sec.setEnabled)
        for w in (QLabel("Потоков:"), self.workers, QLabel("Тайм-аут:"), self.timeout, self.deep, self.deep_sec):
            opts.addWidget(w)
        opts.addStretch(1)
        self.btn_start = QPushButton("Проверить")
        self.btn_start.setObjectName("primary")
        self.btn_start.clicked.connect(lambda: self.start_scan(None))
        self.btn_stop = QPushButton("Остановить")
        self.btn_stop.setEnabled(False)
        self.btn_stop.clicked.connect(self.stop_scan)
        opts.addWidget(self.btn_start)
        opts.addWidget(self.btn_stop)
        v.addLayout(opts)

        tiles = QHBoxLayout()
        self.t_total, self.t_done = Tile("Всего"), Tile("Проверено")
        self.t_ok, self.t_fail, self.t_unclear = Tile("Работают", COLORS[core.WORKING]), Tile("Не работают", COLORS[core.FAILED]), Tile("Неясно", COLORS[core.TIMEOUT])
        for t in (self.t_total, self.t_done, self.t_ok, self.t_fail, self.t_unclear):
            tiles.addWidget(t)
        v.addLayout(tiles)

        self.progress = QProgressBar()
        self.progress.setRange(0, 100)
        self.progress.setFormat("Ожидание проверки")
        v.addWidget(self.progress)

        flt = QHBoxLayout()
        self.f_status = QComboBox(); self.f_status.addItems(core.STATUS_FILTERS)
        self.f_quality = QComboBox(); self.f_quality.addItems([q for q, _ in core.QUALITY_FILTERS])
        self.f_group = QComboBox(); self.f_group.addItem("Все группы")
        self.f_group.setMinimumWidth(160)
        self.f_search = QLineEdit(); self.f_search.setPlaceholderText("Поиск по названию или группе")
        self.f_search.setClearButtonEnabled(True)
        for w in (QLabel("Статус:"), self.f_status, QLabel("Качество:"), self.f_quality, QLabel("Группа:"), self.f_group):
            flt.addWidget(w)
        flt.addWidget(self.f_search, 1)
        v.addLayout(flt)
        self.f_status.currentIndexChanged.connect(self._apply_filters)
        self.f_quality.currentIndexChanged.connect(self._apply_filters)
        self.f_group.currentIndexChanged.connect(self._apply_filters)
        self.f_search.textChanged.connect(self._apply_filters)

        self.table = QTableView()
        self.table.setModel(self.proxy)
        self.table.setSortingEnabled(True)
        self.table.setAlternatingRowColors(True)
        self.table.setSelectionBehavior(QTableView.SelectRows)
        self.table.setSelectionMode(QTableView.ExtendedSelection)
        self.table.setEditTriggers(QTableView.NoEditTriggers)
        self.table.verticalHeader().setVisible(False)
        self.table.verticalHeader().setDefaultSectionSize(26)
        hdr = self.table.horizontalHeader()
        hdr.setSectionResizeMode(QHeaderView.Interactive)
        hdr.setStretchLastSection(True)
        for i, w in enumerate((300, 150, 100, 100, 80, 100, 110, 55, 80, 220)):
            self.table.setColumnWidth(i, w)
        self.table.setContextMenuPolicy(Qt.CustomContextMenu)
        self.table.customContextMenuRequested.connect(self._context_menu)
        self.table.doubleClicked.connect(lambda _i: self.watch_selected())
        self.player = PlayerPanel()
        self.player.hide()
        self.player.closed.connect(self._on_player_closed)
        self.player.prev_requested.connect(lambda: self._step(-1))
        self.player.next_requested.connect(lambda: self._step(1))
        self._playing_id = -1
        self.splitter = QSplitter(Qt.Horizontal)
        self.splitter.setChildrenCollapsible(False)
        self.splitter.addWidget(self.table)
        self.splitter.addWidget(self.player)
        self.splitter.setStretchFactor(0, 1)
        self.splitter.setStretchFactor(1, 0)
        v.addWidget(self.splitter, 1)

        bottom = QHBoxLayout()
        self.status_label = QLabel("Загрузите плейлист")
        self.status_label.setStyleSheet("color:#aab2bd;")
        self.shown_label = QLabel("")
        self.shown_label.setStyleSheet("color:#7b8590;")
        b_m3u = QPushButton("Сохранить рабочие (.m3u)")
        b_m3u.clicked.connect(self.export_working)
        b_csv = QPushButton("Отчёт CSV")
        b_csv.clicked.connect(lambda: self.export_report(True))
        bottom.addWidget(self.status_label, 1)
        bottom.addWidget(self.shown_label)
        bottom.addWidget(b_m3u)
        bottom.addWidget(b_csv)
        v.addLayout(bottom)

        # меню «Файл»
        m = self.menuBar().addMenu("Файл")
        for text, fn in (("Открыть файл…", self.open_file), ("Сохранить рабочие (.m3u)…", self.export_working),
                         ("Отчёт CSV…", lambda: self.export_report(True)),
                         ("Отчёт CSV с полными ссылками…", lambda: self.export_report(False))):
            a = QAction(text, self)
            a.triggered.connect(fn)
            m.addAction(a)
        m.addSeparator()
        q = QAction("Выход", self)
        q.triggered.connect(self.close)
        m.addAction(q)

    def _warn_no_tools(self) -> None:
        QMessageBox.warning(self, APP_NAME, "Не найден ffprobe (часть FFmpeg).\n\n"
                            "Положите ffmpeg.exe и ffprobe.exe в папку «ffmpeg» рядом с программой "
                            "или добавьте FFmpeg в PATH. Без него проверка работать не будет.")

    # ------------------------------------------------------------- settings
    def _load_settings(self) -> None:
        s = self.settings
        self.workers.setValue(int(s.value("workers", 16)))
        self.timeout.setValue(int(s.value("timeout", 10)))
        self.deep_sec.setValue(int(s.value("deep_sec", 5)))
        self.deep.setChecked(str(s.value("deep", "false")).lower() == "true")
        self.source.setText(str(s.value("source", "")))
        geo = s.value("geometry")
        if geo:
            self.restoreGeometry(geo)

    def closeEvent(self, e) -> None:
        s = self.settings
        s.setValue("workers", self.workers.value())
        s.setValue("timeout", self.timeout.value())
        s.setValue("deep_sec", self.deep_sec.value())
        s.setValue("deep", self.deep.isChecked())
        s.setValue("source", self.source.text())
        s.setValue("geometry", self.saveGeometry())
        if self.scanner:
            self.scanner.stop()
        self.player.stop()
        super().closeEvent(e)

    # -------------------------------------------------------------- loading
    def open_file(self) -> None:
        path, _ = QFileDialog.getOpenFileName(self, "Плейлист", "", "Плейлисты (*.m3u *.m3u8 *.txt);;Все файлы (*)")
        if path:
            self.source.setText(path)
            self.load_source()

    def load_source(self) -> None:
        src = self.source.text().strip()
        if not src:
            return
        if self.scanner:
            QMessageBox.information(self, APP_NAME, "Сначала остановите проверку.")
            return
        self.status_label.setText("Загрузка…")
        QGuiApplication.setOverrideCursor(Qt.WaitCursor)
        result: dict = {}

        def work() -> None:
            try:
                result["channels"] = core.parse_m3u(core.load_playlist(src))
            except Exception as e:  # noqa: BLE001
                result["error"] = str(e)

        t = threading.Thread(target=work, daemon=True)
        t.start()
        # Ждём без блокировки интерфейса.
        timer = QTimer(self)

        def poll() -> None:
            if t.is_alive():
                return
            timer.stop()
            QGuiApplication.restoreOverrideCursor()
            if "error" in result:
                self.status_label.setText("Не удалось загрузить: " + result["error"])
                QMessageBox.warning(self, APP_NAME, "Не удалось загрузить плейлист:\n" + result["error"])
            else:
                self.set_channels(result["channels"], src)

        timer.timeout.connect(poll)
        timer.start(100)

    def set_channels(self, channels: list, label: str = "") -> None:
        self.model.set_channels(channels)
        groups = sorted({c.group for c in channels if c.group})
        self.f_group.blockSignals(True)
        self.f_group.clear()
        self.f_group.addItem("Все группы")
        self.f_group.addItems(groups)
        self.f_group.blockSignals(False)
        self.done = 0
        self.total = len(channels)
        self.counts = {core.WORKING: 0, core.FAILED: 0, "unclear": 0}
        self.progress.setValue(0)
        self.progress.setFormat("Ожидание проверки")
        self._apply_filters()
        self._refresh_stats()
        name = os.path.basename(label) if label and not label.lower().startswith("http") else label
        self.status_label.setText(f"{name} · каналов: {len(channels)}" if channels else "Каналы не найдены")

    # ---------------------------------------------------------------- scan
    def start_scan(self, channels) -> None:
        if self.scanner:
            return
        if not self.tools.ok:
            self._warn_no_tools()
            return
        everything = channels is None
        targets = list(self.model.channels) if everything else list(channels)
        if not targets:
            return
        if everything:
            self.model.clear_results()
            self.counts = {core.WORKING: 0, core.FAILED: 0, "unclear": 0}
            self.done = 0
            self.total = len(targets)
        else:
            # повторная проверка выбранных: вычитаем их старые результаты из счётчиков
            for c in targets:
                old = self.model.results.get(c.id)
                if old:
                    self.counts[self._bucket(old.status)] -= 1
                    self.done -= 1
            self.model.clear_results([c.id for c in targets])
            self.total = len(self.model.channels)
        self._scan_target = len(targets)
        self._scan_done = 0
        self.scanner = core.Scanner(
            self.tools, workers=self.workers.value(), timeout=float(self.timeout.value()),
            deep_seconds=float(self.deep_sec.value()) if self.deep.isChecked() else 0.0,
            on_result=lambda c, r: self.bridge.result.emit(c, r),
            on_done=lambda stopped: self.bridge.finished.emit(stopped))
        self.btn_start.setEnabled(False)
        self.btn_stop.setEnabled(True)
        self.status_label.setText("Проверка выполняется…")
        self._update_progress()
        self.scanner.start(targets)

    def stop_scan(self) -> None:
        if self.scanner:
            self.status_label.setText("Останавливаю проверку…")
            self.btn_stop.setEnabled(False)
            self.scanner.stop()

    @staticmethod
    def _bucket(status: str) -> str:
        return status if status in (core.WORKING, core.FAILED) else "unclear"

    def _on_result(self, channel, result) -> None:
        if not self.scanner:
            return
        self.model.set_result(channel.id, result)
        self.counts[self._bucket(result.status)] += 1
        self.done += 1
        self._scan_done += 1
        self._update_progress()
        self._refresh_stats()

    def _on_finished(self, stopped: bool) -> None:
        self.scanner = None
        self.btn_start.setEnabled(True)
        self.btn_stop.setEnabled(False)
        w = self.counts[core.WORKING]
        if stopped:
            self.status_label.setText(f"Проверка остановлена · проверено {self.done} из {self.total}")
        else:
            self.status_label.setText(f"Проверка завершена · работают {w} из {self.total}")
        self._update_progress()
        self._apply_filters()

    def _update_progress(self) -> None:
        target = max(1, getattr(self, "_scan_target", 1))
        done = getattr(self, "_scan_done", 0)
        self.progress.setRange(0, target)
        self.progress.setValue(done)
        self.progress.setFormat(f"Проверено {done} из {target} · {round(done / target * 100)}%")

    def _refresh_stats(self) -> None:
        self.t_total.set(self.total)
        self.t_done.set(self.done)
        self.t_ok.set(self.counts[core.WORKING])
        self.t_fail.set(self.counts[core.FAILED])
        self.t_unclear.set(self.counts["unclear"])

    # -------------------------------------------------------------- filters
    def _apply_filters(self) -> None:
        min_h = core.QUALITY_FILTERS[self.f_quality.currentIndex()][1]
        group = "" if self.f_group.currentIndex() <= 0 else self.f_group.currentText()
        self.proxy.set_filters(self.f_status.currentText(), min_h, self.f_search.text(), group)
        self.shown_label.setText(f"Показано {self.proxy.rowCount()} из {len(self.model.channels)}")

    # ------------------------------------------------------------ selection
    def _selected_channels(self) -> list:
        rows = {self.proxy.mapToSource(i).row() for i in self.table.selectionModel().selectedRows()}
        return [self.model.channels[r] for r in sorted(rows)]

    def _context_menu(self, pos) -> None:
        sel = self._selected_channels()
        if not sel:
            return
        menu = QMenu(self)
        menu.addAction("Смотреть во встроенном плеере", self.watch_selected)
        menu.addAction("Открыть во VLC", self.open_vlc)
        menu.addSeparator()
        menu.addAction("Копировать ссылку", self.copy_urls)
        menu.addAction(f"Перепроверить выбранные ({len(sel)})", lambda: self.start_scan(sel))
        menu.exec(self.table.viewport().mapToGlobal(pos))

    def copy_urls(self) -> None:
        sel = self._selected_channels()
        if sel:
            QGuiApplication.clipboard().setText("\n".join(c.url for c in sel))
            self.status_label.setText(f"Скопировано ссылок: {len(sel)}")

    def watch_selected(self) -> None:
        sel = self._selected_channels()
        if sel:
            self._play_channel(sel[0])

    def _play_channel(self, ch: core.Channel) -> None:
        if not self.player.isVisible():
            self.player.show()
            total = max(self.splitter.width(), 900)
            self.splitter.setSizes([total - 470, 470])
        self._playing_id = ch.id
        r = self.model.results.get(ch.id)
        info = ""
        if r and r.info:
            info = " · ".join(x for x in (r.info.resolution, r.info.quality, r.info.bitrate_text,
                                          r.info.video_codec, r.info.audio_codec) if x)
        self.player.play(ch.name, ch.url, info)

    def _on_player_closed(self) -> None:
        self._playing_id = -1

    def _step(self, direction: int) -> None:
        """Переход к соседнему каналу в таблице. После проверки — только по рабочим."""
        checked = bool(self.model.results)
        rows = []  # (строка прокси, канал)
        for i in range(self.proxy.rowCount()):
            src = self.proxy.mapToSource(self.proxy.index(i, 0)).row()
            ch = self.model.channels[src]
            r = self.model.results.get(ch.id)
            if not checked or (r and r.status == core.WORKING):
                rows.append((i, ch))
        if not rows:
            self.status_label.setText("Нет рабочих каналов в текущем списке")
            return
        pos = next((k for k, (_, ch) in enumerate(rows) if ch.id == self._playing_id), None)
        if pos is None:
            k = 0 if direction > 0 else len(rows) - 1
        else:
            k = (pos + direction) % len(rows)
        row, ch = rows[k]
        self.table.selectRow(row)
        self.table.scrollTo(self.proxy.index(row, 0))
        self._play_channel(ch)

    def open_vlc(self) -> None:
        sel = self._selected_channels()
        if not sel:
            return
        candidates = [os.path.join(os.environ.get(k, ""), "VideoLAN", "VLC", "vlc.exe")
                      for k in ("ProgramFiles", "ProgramFiles(x86)")]
        vlc = next((p for p in candidates if os.path.isfile(p)), "")
        if not vlc:
            QMessageBox.information(self, APP_NAME, "VLC не найден. Установите его или используйте встроенный плеер (двойной клик по каналу).")
            return
        subprocess.Popen([vlc, sel[0].url])

    # --------------------------------------------------------------- export
    def export_working(self) -> None:
        good = [c for c in self.model.channels
                if (r := self.model.results.get(c.id)) and r.status == core.WORKING]
        if not good:
            QMessageBox.information(self, APP_NAME, "Нет рабочих каналов для сохранения.")
            return
        path, _ = QFileDialog.getSaveFileName(self, "Сохранить рабочие каналы", "working.m3u", "M3U (*.m3u)")
        if path:
            n = core.export_m3u(good, path)
            self.status_label.setText(f"Сохранено каналов: {n}")

    def export_report(self, mask: bool) -> None:
        rows = []
        for i in range(self.proxy.rowCount()):  # то, что видно в таблице, в порядке сортировки
            ch = self.proxy.mapToSource(self.proxy.index(i, 0)).row()
            c = self.model.channels[ch]
            rows.append((c, self.model.results.get(c.id)))
        if not rows:
            QMessageBox.information(self, APP_NAME, "Нет данных для отчёта.")
            return
        path, _ = QFileDialog.getSaveFileName(self, "Сохранить отчёт", "report.csv", "CSV (*.csv)")
        if path:
            n = core.export_csv(rows, path, mask_secrets=mask)
            self.status_label.setText(f"Отчёт сохранён: {n} строк" + (" (пароли и токены скрыты)" if mask else ""))


def main() -> int:
    app = QApplication(sys.argv)
    app.setApplicationName(APP_NAME)
    apply_dark_theme(app)
    win = MainWindow()
    win.show()
    return app.exec()
