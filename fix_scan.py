from pathlib import Path

p = Path("source/IPTV_Checker_Windows/iptv_checker/main.py")
s = p.read_text(encoding="utf-8")

# Add a persistent, user-selectable VLC executable path.
s = s.replace(
    "from PySide6.QtCore import Qt, QObject, Signal, Slot",
    "from PySide6.QtCore import Qt, QObject, Signal, Slot, QSettings"
)
s = s.replace(
    "QTableWidget, QTableWidgetItem, QVBoxLayout, QWidget, QHeaderView",
    "QTableWidget, QTableWidgetItem, QVBoxLayout, QWidget, QHeaderView, QLineEdit"
)
init_old = "        self.ffmpeg = locate_ffmpeg()\\n        self.ffprobe = locate_ffprobe(self.ffmpeg)\\n"
init_new = init_old + "        self.settings = QSettings(\\\"Kompik\\\", \\\"IPTVChecker\\\")\\n        self.vlc_path = self.settings.value(\\\"vlc_path\\\", \\\"\\\", type=str)\\n"
if init_old not in s:
    raise SystemExit("VLC init insertion point not found")
s = s.replace(init_old, init_new, 1)

ui_old = "        top.addWidget(self.open_btn)\\n        layout.addLayout(top)\\n"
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
    raise SystemExit("VLC play_selected block not found")
s = s.replace(old_play, new_play, 1)


# Replace the command runner and channel checker as one stable section.
start = s.index("def run_cmd(args, timeout):")
end = s.index("class MainWindow(QMainWindow):")
replacement = r'''class CheckCancelled(Exception):
    pass


def run_cmd(args, timeout, cancel_event=None):
    creationflags = subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0
    proc = subprocess.Popen(
        args, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
        text=True, errors="replace", creationflags=creationflags
    )
    deadline = time.monotonic() + timeout
    while True:
        if cancel_event is not None and cancel_event.is_set():
            proc.kill()
            proc.communicate()
            raise CheckCancelled()
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            proc.kill()
            proc.communicate()
            raise subprocess.TimeoutExpired(args, timeout)
        try:
            out, err = proc.communicate(timeout=min(0.25, remaining))
            return subprocess.CompletedProcess(args, proc.returncode, out, err)
        except subprocess.TimeoutExpired:
            continue


def check_channel(channel, ffmpeg, ffprobe, playback_seconds, timeout, cancel_event=None):
    started = time.time()
    if not ffprobe:
        return "Ошибка", "Не найден FFprobe", "", time.time()-started
    try:
        probe = run_cmd([
            ffprobe, "-v", "error", "-rw_timeout", str(int(timeout*1_000_000)),
            "-probesize", "2M", "-analyzeduration", "3000000",
            "-show_entries", "stream=codec_type,codec_name,width,height",
            "-show_entries", "format=duration",
            "-of", "default=noprint_wrappers=1", channel.url
        ], timeout, cancel_event)
        if probe.returncode != 0:
            msg = (probe.stderr.strip().splitlines() or ["Поток недоступен"])[-1]
            return "Не работает", msg[:220], "", time.time()-started
        out = probe.stdout
        if "codec_type=" not in out:
            return "Не работает", "В потоке не обнаружены аудио/видео дорожки", "", time.time()-started
        codecs = ", ".join(re.findall(r"codec_name=([^\r\n]+)", out))
        resolution = ""
        w = re.search(r"width=(\d+)", out)
        h = re.search(r"height=(\d+)", out)
        if w and h:
            resolution = f"{w.group(1)}×{h.group(1)}"
        if not ffmpeg:
            return "Доступен", "Поток найден; FFmpeg не установлен — декодирование пропущено", resolution, time.time()-started
        decode = run_cmd([
            ffmpeg, "-nostdin", "-hide_banner", "-loglevel", "error",
            "-rw_timeout", str(int(timeout*1_000_000)),
            "-i", channel.url, "-t", str(playback_seconds),
            "-map", "0:v:0?", "-map", "0:a:0?", "-f", "null", "-"
        ], timeout=max(timeout, playback_seconds+10), cancel_event=cancel_event)
        if decode.returncode == 0:
            detail = "Декодирование успешно" + (f" ({codecs})" if codecs else "")
            return "Работает", detail, resolution, time.time()-started
        msg = (decode.stderr.strip().splitlines() or ["Ошибка декодирования"])[-1]
        return "Проблема", msg[:220], resolution, time.time()-started
    except CheckCancelled:
        return "Остановлено", "Проверка отменена пользователем", "", time.time()-started
    except subprocess.TimeoutExpired:
        return "Тайм-аут", f"Ответ не получен за {timeout} сек.", "", time.time()-started
    except Exception as e:
        return "Ошибка", str(e)[:220], "", time.time()-started


'''
s = s[:start] + replacement + s[end:]

# Replace the GUI start/worker methods. Widget values are read only on the GUI thread.
start = s.index("    def start_check(self):")
end = s.index("    @Slot(int,str,str,str,float)", start)
replacement = '''    def start_check(self):
        if not self.channels: return
        if not self.ffprobe:
            QMessageBox.warning(self,"Не найден FFmpeg","Для проверки потоков требуется FFmpeg и FFprobe. Поместите ffmpeg.exe и ffprobe.exe рядом с программой либо добавьте их в PATH.")
            return
        self.cancel_event.clear()
        self.results.clear()
        self._check_channels = list(self.channels)
        self._check_playback = self.duration.value()
        self._check_timeout = self.timeout.value()
        self._check_workers = min(self.threads.value(), 8)
        self.progress.setRange(0, len(self.channels))
        self.progress.setValue(0)
        # Do not touch every table row here: playlists can contain tens of thousands
        # of entries, and mass QTableWidget updates freeze the GUI at scan start.
        self.statusBar().showMessage(f"Проверка запущена · каналов: {len(self._check_channels)}")
        self.start_btn.setEnabled(False); self.stop_btn.setEnabled(True); self.open_btn.setEnabled(False)
        threading.Thread(target=self.run_checks, daemon=True).start()

    def run_checks(self):
        channels = self._check_channels
        total = len(channels)
        done = 0
        pool = ThreadPoolExecutor(max_workers=self._check_workers)
        try:
            # Keep only a small batch of futures queued at once. This limits
            # memory use for very large playlists and makes cancellation prompt.
            batch_size = max(self._check_workers * 4, 16)
            for offset in range(0, total, batch_size):
                if self.cancel_event.is_set():
                    break
                batch = channels[offset:offset + batch_size]
                futures = {
                    pool.submit(
                        check_channel, ch, self.ffmpeg, self.ffprobe,
                        self._check_playback, self._check_timeout, self.cancel_event
                    ): offset + j for j, ch in enumerate(batch)
                }
                for future in as_completed(futures):
                    if self.cancel_event.is_set():
                        for pending in futures:
                            pending.cancel()
                        break
                    i = futures[future]
                    try:
                        status, detail, resolution, elapsed = future.result()
                    except Exception as e:
                        status, detail, resolution, elapsed = "Ошибка", str(e)[:220], "", 0
                    self.signals.result.emit(i, status, detail, resolution, elapsed)
                    done += 1
                    self.signals.progress.emit(done, total)
                if self.cancel_event.is_set():
                    break
        finally:
            # This runs on the worker thread, not the GUI thread. Active FFmpeg
            # processes observe cancel_event and are killed by run_cmd promptly.
            pool.shutdown(wait=True, cancel_futures=True)
            self.signals.finished.emit()

'''
s = s[:start] + replacement + s[end:]

# Make completion text accurately distinguish a user-cancelled partial scan.
start = s.index("    @Slot()\n    def on_finished(self):")
end = s.index("    def stop_check(self):", start)
replacement = '''    @Slot()
    def on_finished(self):
        self.start_btn.setEnabled(bool(self.channels)); self.stop_btn.setEnabled(False); self.open_btn.setEnabled(True)
        if self.cancel_event.is_set():
            self.statusBar().showMessage(f"Проверка остановлена. Сохранено результатов: {len(self.results)} из {len(self.channels)}")
        else:
            self.statusBar().showMessage(f"Проверка завершена. Результатов: {len(self.results)} из {len(self.channels)}")

'''
s = s[:start] + replacement + s[end:]

p.write_text(s, encoding="utf-8")
print("Responsive scan and cancellation patch applied")
