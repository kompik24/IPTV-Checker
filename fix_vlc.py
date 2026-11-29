from pathlib import Path

p = Path("source/IPTV_Checker_Windows/iptv_checker/main.py")
s = p.read_text(encoding="utf-8")

# This patch is intentionally limited to VLC settings and playback UI.
s = s.replace(
    "from PySide6.QtCore import Qt, QObject, Signal, Slot",
    "from PySide6.QtCore import Qt, QObject, Signal, Slot, QSettings",
    1
)
s = s.replace(
    "QTableWidget, QTableWidgetItem, QVBoxLayout, QWidget, QHeaderView",
    "QTableWidget, QTableWidgetItem, QVBoxLayout, QWidget, QHeaderView, QLineEdit",
    1
)

init_old = "        self.ffmpeg = locate_ffmpeg()\n        self.ffprobe = locate_ffprobe(self.ffmpeg)\n"
init_new = init_old + '        self.settings = QSettings("Kompik", "IPTVChecker")\n        self.vlc_path = self.settings.value("vlc_path", "", type=str)\n'
if init_old not in s:
    raise SystemExit("VLC settings insertion point not found")
s = s.replace(init_old, init_new, 1)

ui_old = "        top.addWidget(self.open_btn)\n        layout.addLayout(top)\n"
ui_new = ui_old + """
        vlc_row = QHBoxLayout()
        vlc_row.addWidget(QLabel("Путь к VLC:"))
        self.vlc_path_edit = QLineEdit(self.vlc_path)
        self.vlc_path_edit.setPlaceholderText("Выберите или вставьте путь к vlc.exe")
        self.vlc_path_edit.setClearButtonEnabled(True)
        self.vlc_path_edit.editingFinished.connect(self.save_vlc_path)
        vlc_row.addWidget(self.vlc_path_edit, 1)
        self.vlc_browse_btn = QPushButton("Обзор…")
        self.vlc_browse_btn.setObjectName("secondary")
        self.vlc_browse_btn.clicked.connect(self.browse_vlc)
        vlc_row.addWidget(self.vlc_browse_btn)
        layout.addLayout(vlc_row)
"""
if ui_old not in s:
    raise SystemExit("VLC UI insertion point not found")
s = s.replace(ui_old, ui_new, 1)

old_play = '''    def play_selected(self):
        row = self.table.currentRow()
        if row < 0: return
        url = self.channels[row].url
        vlc = shutil.which("vlc") or shutil.which("vlc.exe")
        if not vlc:
            QMessageBox.warning(self,"VLC не найден","Установите VLC Media Player или добавьте vlc.exe в PATH.")
            return
        try: subprocess.Popen([vlc,url])
        except Exception as e: QMessageBox.critical(self,"Ошибка запуска VLC",str(e))
'''
new_play = '''    def save_vlc_path(self):
        path = self.vlc_path_edit.text().strip().strip('"')
        self.vlc_path = path
        self.settings.setValue("vlc_path", path)

    def browse_vlc(self):
        start_dir = str(Path(self.vlc_path).parent) if self.vlc_path and Path(self.vlc_path).exists() else ""
        path, _ = QFileDialog.getOpenFileName(
            self, "Выберите VLC Media Player", start_dir,
            "VLC (vlc.exe);;Все файлы (*.*)"
        )
        if path:
            self.vlc_path_edit.setText(path)
            self.save_vlc_path()

    def play_selected(self):
        row = self.table.currentRow()
        if row < 0:
            QMessageBox.information(self, "Канал не выбран", "Сначала выберите канал в таблице.")
            return
        url = self.channels[row].url
        self.save_vlc_path()
        vlc = self.vlc_path.strip().strip('"')
        if not vlc:
            vlc = shutil.which("vlc") or shutil.which("vlc.exe") or ""
        if not vlc or not Path(vlc).is_file():
            QMessageBox.warning(
                self, "VLC не найден",
                "Укажите путь к vlc.exe в поле «Путь к VLC» или установите VLC Media Player."
            )
            return
        try:
            subprocess.Popen([vlc, url])
        except Exception as e:
            QMessageBox.critical(self, "Ошибка запуска VLC", str(e))
'''
if old_play not in s:
    raise SystemExit("Original VLC playback method not found")
s = s.replace(old_play, new_play, 1)

p.write_text(s, encoding="utf-8")
print("VLC path UI patch applied; scanning code was not modified")
