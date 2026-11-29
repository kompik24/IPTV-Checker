from pathlib import Path

p = Path("source/IPTV_Checker_Windows/iptv_checker/main.py")
s = p.read_text(encoding="utf-8")

old = '''def run_cmd(args, timeout):
    creationflags = subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0
    return subprocess.run(args, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                          text=True, errors="replace", timeout=timeout,
                          creationflags=creationflags)
'''
new = '''class CheckCancelled(Exception):
    pass


def run_cmd(args, timeout, cancel_event=None):
    creationflags = subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0
    proc = subprocess.Popen(args, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                            text=True, errors="replace", creationflags=creationflags)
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
'''
assert old in s, "run_cmd source block not found"
s = s.replace(old, new, 1)

s = s.replace(
    "def check_channel(channel, ffmpeg, ffprobe, playback_seconds, timeout):",
    "def check_channel(channel, ffmpeg, ffprobe, playback_seconds, timeout, cancel_event=None):",
    1
)

old = '''        probe = run_cmd([ffprobe, "-v", "error", "-show_entries",
                         "stream=codec_type,codec_name,width,height",
                         "-show_entries", "format=duration",
                         "-of", "default=noprint_wrappers=1", channel.url], timeout)'''
new = '''        probe = run_cmd([ffprobe, "-v", "error", "-rw_timeout", str(int(timeout*1_000_000)),
                         "-probesize", "2M", "-analyzeduration", "3000000",
                         "-show_entries", "stream=codec_type,codec_name,width,height",
                         "-show_entries", "format=duration",
                         "-of", "default=noprint_wrappers=1", channel.url], timeout, cancel_event)'''
assert old in s, "ffprobe block not found"
s = s.replace(old, new, 1)

old = '''        decode = run_cmd([ffmpeg, "-hide_banner", "-loglevel", "error",
                          "-rw_timeout", str(int(timeout*1_000_000)),
                          "-i", channel.url, "-t", str(playback_seconds),'''
new = '''        decode = run_cmd([ffmpeg, "-nostdin", "-hide_banner", "-loglevel", "error",
                          "-rw_timeout", str(int(timeout*1_000_000)),
                          "-i", channel.url, "-t", str(playback_seconds),'''
assert old in s, "ffmpeg block not found"
s = s.replace(old, new, 1)

old = '''                          "-f", "null", "-"], timeout=max(timeout, playback_seconds+10))'''
new = '''                          "-f", "null", "-"], timeout=max(timeout, playback_seconds+10), cancel_event=cancel_event)'''
assert old in s, "ffmpeg timeout block not found"
s = s.replace(old, new, 1)

old = '''    except subprocess.TimeoutExpired:
        return "Тайм-аут", f"Ответ не получен за {timeout} сек.", "", time.time()-started'''
new = '''    except CheckCancelled:
        return "Остановлено", "Проверка отменена пользователем", "", time.time()-started
    except subprocess.TimeoutExpired:
        return "Тайм-аут", f"Ответ не получен за {timeout} сек.", "", time.time()-started'''
assert old in s, "timeout handler not found"
s = s.replace(old, new, 1)

old = '''        self.cancel_event.clear()
        self.results.clear()
        # Snapshot all UI values on the GUI thread; worker threads must not read widgets.
        self._check_channels = list(self.channels)
        self._check_playback = self.duration.value()
        self._check_timeout = self.timeout.value()
        self._check_workers = min(self.threads.value(), 8)
        self.progress.setRange(0, len(self.channels)); self.progress.setValue(0)
        self.progress.setFormat("Запуск проверки…")'''
new = '''        self.cancel_event.clear()
        self.results.clear()
        # Snapshot all UI values on the GUI thread; worker threads must not read widgets.
        self._check_channels = list(self.channels)
        self._check_playback = self.duration.value()
        self._check_timeout = self.timeout.value()
        self._check_workers = min(self.threads.value(), 8)
        self.progress.setMaximum(len(self.channels)); self.progress.setValue(0)
        self.progress.setFormat("Запуск проверки…")'''
assert old in s, "start_check setup block not found"
s = s.replace(old, new, 1)

old = '''        threading.Thread(target=self.run_checks,daemon=True).start()

    def run_checks(self):
        total = len(self.channels); done = 0
        with ThreadPoolExecutor(max_workers=self.threads.value()) as pool:
            futures = {pool.submit(check_channel,ch,self.ffmpeg,self.ffprobe,self.duration.value(),self.timeout.value()):i
                       for i,ch in enumerate(self.channels)}
            for future in as_completed(futures):
                if self.cancel_event.is_set():
                    for f in futures: f.cancel()
                    break
                i = futures[future]
                try: status,detail,resolution,elapsed = future.result()
                except Exception as e: status,detail,resolution,elapsed = "Ошибка",str(e),"",0
                self.signals.result.emit(i,status,detail,resolution,elapsed)
                done += 1; self.signals.progress.emit(done,total)
            self.signals.finished.emit()'''
new = '''        threading.Thread(target=self.run_checks, daemon=True).start()

    def run_checks(self):
        channels = self._check_channels
        total = len(channels)
        done = 0
        pool = ThreadPoolExecutor(max_workers=self._check_workers)
        futures = {
            pool.submit(check_channel, ch, self.ffmpeg, self.ffprobe,
                        self._check_playback, self._check_timeout, self.cancel_event): i
            for i, ch in enumerate(channels)
        }
        try:
            for future in as_completed(futures):
                if self.cancel_event.is_set():
                    break
                i = futures[future]
                try:
                    status, detail, resolution, elapsed = future.result()
                except Exception as e:
                    status, detail, resolution, elapsed = "Ошибка", str(e)[:220], "", 0
                self.signals.result.emit(i, status, detail, resolution, elapsed)
                done += 1
                self.signals.progress.emit(done, total)
        finally:
            for future in futures:
                future.cancel()
            pool.shutdown(wait=not self.cancel_event.is_set(), cancel_futures=True)
            self.signals.finished.emit()'''
assert old in s, "run_checks block not found"
s = s.replace(old, new, 1)

p.write_text(s, encoding="utf-8")
print("Responsive scan patch applied")
