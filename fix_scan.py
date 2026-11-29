from pathlib import Path

p = Path("source/IPTV_Checker_Windows/iptv_checker/main.py")
s = p.read_text(encoding="utf-8")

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

# Add a live throughput indicator without touching scan execution.
progress_start = s.index("    def start_check(self):")
progress_end = s.index("    def run_checks(self):", progress_start)
start_block = s[progress_start:progress_end]
if "self._scan_started = time.monotonic()" not in start_block:
    start_block = start_block.replace(
        "        self.cancel_event.clear()",
        "        self._scan_started = time.monotonic()\n        self.cancel_event.clear()",
        1
    )
    s = s[:progress_start] + start_block + s[progress_end:]

progress_start = s.index("    def start_check(self):")
progress_end = s.index("    def run_checks(self):", progress_start)
start_block = s[progress_start:progress_end]
if "self._scan_started = time.monotonic()" not in start_block:
    start_block = start_block.replace(
        "        self.cancel_event.clear()",
        "        self._scan_started = time.monotonic()\\n        self.cancel_event.clear()",
        1
    )
    s = s[:progress_start] + start_block + s[progress_end:]

progress_start = s.index("    @Slot(int,int)\\n    def on_progress(self,done,total):")
progress_end = s.index("    @Slot()\\n    def on_finished(self):", progress_start)
new_progress = '''    @Slot(int,int)
    def on_progress(self,done,total):
        self.progress.setValue(done)
        elapsed = max(time.monotonic() - getattr(self, "_scan_started", time.monotonic()), 0.1)
        speed = done / elapsed
        percent = round(done / total * 100) if total else 0
        self.statusBar().showMessage(f"Проверено: {done} из {total} · {percent}% · {speed:.1f} канал/с")

'''
s = s[:progress_start] + new_progress + s[progress_end:]

p.write_text(s, encoding="utf-8")
print("Responsive scan and cancellation patch applied")
