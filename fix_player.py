from pathlib import Path

p = Path("source/IPTV_Checker_Windows/iptv_checker/main.py")
s = p.read_text(encoding="utf-8")

# Add Qt Multimedia imports.
needle = "from PySide6.QtGui import QAction, QFont\n"
if needle not in s:
    raise SystemExit("Не найдена строка импорта QtGui")
s = s.replace(
    needle,
    needle + "from PySide6.QtCore import QUrl\nfrom PySide6.QtMultimedia import QMediaPlayer, QAudioOutput\nfrom PySide6.QtMultimediaWidgets import QVideoWidget\n",
    1
)
s = s.replace(
    "    QTableWidget, QTableWidgetItem, QVBoxLayout, QWidget, QHeaderView\n",
    "    QTableWidget, QTableWidgetItem, QVBoxLayout, QWidget, QHeaderView,\n    QSlider, QSplitter\n",
    1
)

# Replace the former external VLC action with an embedded player.
old = '        self.play_btn = QPushButton("Открыть в VLC"); self.play_btn.setObjectName("secondary"); self.play_btn.clicked.connect(self.play_selected)\n        controls.addWidget(self.start_btn); controls.addWidget(self.stop_btn); controls.addWidget(self.csv_btn); controls.addWidget(self.play_btn)\n'
new = '        self.play_btn = QPushButton("▶ Смотреть выбранный"); self.play_btn.setObjectName("secondary"); self.play_btn.clicked.connect(self.play_selected)\n        controls.addWidget(self.start_btn); controls.addWidget(self.stop_btn); controls.addWidget(self.csv_btn); controls.addWidget(self.play_btn)\n'
if old not in s:
    raise SystemExit("Не найдены кнопки VLC в интерфейсе")
s = s.replace(old, new, 1)

old = '        layout.addWidget(self.table,1)\n        self.setCentralWidget(central)\n        self.statusBar().showMessage("Откройте M3U/M3U8-плейлист для начала работы.")\n'
new = '''        # Embedded playback area. It is independent from the scan worker.
        self.player = QMediaPlayer(self)
        self.audio_output = QAudioOutput(self)
        self.player.setAudioOutput(self.audio_output)
        self.video_widget = QVideoWidget()
        self.video_widget.setMinimumHeight(190)
        self.video_widget.setStyleSheet("background:#080a0c;border:1px solid #414850;border-radius:8px;")
        self.player.setVideoOutput(self.video_widget)
        self.player.errorOccurred.connect(self.on_player_error)

        player_panel = QFrame()
        player_panel.setObjectName("tile")
        player_layout = QVBoxLayout(player_panel)
        player_layout.setContentsMargins(12,10,12,10)
        player_header = QHBoxLayout()
        self.player_title = QLabel("Встроенный плеер · выберите канал")
        self.player_title.setStyleSheet("font-weight:700;color:#ffbd70;")
        player_header.addWidget(self.player_title)
        player_header.addStretch()
        self.player_state = QLabel("Ожидание")
        self.player_state.setStyleSheet("color:#aeb6bd;")
        player_header.addWidget(self.player_state)
        player_layout.addLayout(player_header)
        player_layout.addWidget(self.video_widget, 1)

        player_controls = QHBoxLayout()
        self.player_play_btn = QPushButton("▶"); self.player_play_btn.setObjectName("secondary")
        self.player_play_btn.setToolTip("Продолжить воспроизведение")
        self.player_play_btn.clicked.connect(self.player.play)
        self.player_pause_btn = QPushButton("Ⅱ"); self.player_pause_btn.setObjectName("secondary")
        self.player_pause_btn.setToolTip("Пауза")
        self.player_pause_btn.clicked.connect(self.player.pause)
        self.player_stop_btn = QPushButton("■"); self.player_stop_btn.setObjectName("secondary")
        self.player_stop_btn.setToolTip("Остановить")
        self.player_stop_btn.clicked.connect(self.stop_player)
        self.fullscreen_btn = QPushButton("⛶"); self.fullscreen_btn.setObjectName("secondary")
        self.fullscreen_btn.setToolTip("Полный экран")
        self.fullscreen_btn.clicked.connect(self.toggle_player_fullscreen)
        self.volume_label = QLabel("Громкость")
        self.volume_slider = QSlider(Qt.Orientation.Horizontal)
        self.volume_slider.setRange(0,100)
        self.volume_slider.setValue(70)
        self.volume_slider.setMaximumWidth(130)
        self.volume_slider.valueChanged.connect(lambda value: self.audio_output.setVolume(value / 100.0))
        self.audio_output.setVolume(0.7)
        for widget in (self.player_play_btn, self.player_pause_btn, self.player_stop_btn):
            widget.setFixedWidth(42)
        player_controls.addWidget(self.player_play_btn)
        player_controls.addWidget(self.player_pause_btn)
        player_controls.addWidget(self.player_stop_btn)
        player_controls.addSpacing(12)
        player_controls.addWidget(self.volume_label)
        player_controls.addWidget(self.volume_slider)
        player_controls.addStretch()
        player_controls.addWidget(self.fullscreen_btn)
        player_layout.addLayout(player_controls)

        content_splitter = QSplitter(Qt.Orientation.Vertical)
        content_splitter.addWidget(self.table)
        content_splitter.addWidget(player_panel)
        content_splitter.setStretchFactor(0, 3)
        content_splitter.setStretchFactor(1, 2)
        content_splitter.setSizes([430, 260])
        layout.addWidget(content_splitter, 1)
        self.table.cellClicked.connect(self.play_selected)
        self.player.mediaStatusChanged.connect(self.on_player_status)
        self.setCentralWidget(central)
        self.statusBar().showMessage("Откройте M3U/M3U8-плейлист для начала работы.")
'''
if old not in s:
    raise SystemExit("Не найдена точка вставки встроенного плеера")
s = s.replace(old, new, 1)

# Replace the VLC subprocess method with embedded playback handlers.
start = s.index("    def play_selected(self):")
end = s.index("\ndef main():", start)
replacement = '''    def play_selected(self, *_):
        row = self.table.currentRow()
        if row < 0 or row >= len(self.channels):
            return
        channel = self.channels[row]
        self.player_title.setText(channel.name)
        self.player_state.setText("Подключение…")
        self.player.stop()
        self.player.setSource(QUrl(channel.url))
        self.player.play()

    def stop_player(self):
        self.player.stop()
        self.player_state.setText("Остановлено")

    def on_player_status(self, status):
        if status == QMediaPlayer.MediaStatus.LoadingMedia:
            self.player_state.setText("Загрузка потока…")
        elif status == QMediaPlayer.MediaStatus.BufferingMedia:
            self.player_state.setText("Буферизация…")
        elif status == QMediaPlayer.MediaStatus.BufferedMedia:
            self.player_state.setText("Готово")
        elif status == QMediaPlayer.MediaStatus.StalledMedia:
            self.player_state.setText("Ожидание данных…")
        elif status == QMediaPlayer.MediaStatus.EndOfMedia:
            self.player_state.setText("Поток завершён")
        elif status == QMediaPlayer.MediaStatus.NoMedia:
            self.player_state.setText("Ожидание")

    def on_player_error(self, error, error_string):
        if error != QMediaPlayer.Error.NoError:
            self.player_state.setText("Ошибка воспроизведения")
            self.statusBar().showMessage(f"Плеер: {error_string or 'не удалось открыть поток'}")

    def toggle_player_fullscreen(self):
        self.video_widget.setFullScreen(not self.video_widget.isFullScreen())

'''
s = s[:start] + replacement + s[end:]

p.write_text(s, encoding="utf-8")
print("Embedded Qt Multimedia player patch applied")
