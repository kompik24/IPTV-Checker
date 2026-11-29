"""Ядро IPTV Checker: разбор плейлистов, проверка потоков через ffprobe/ffmpeg,
фильтрация и экспорт. Не зависит от Qt — тестируется отдельно."""
from __future__ import annotations

import csv
import json
import os
import re
import shutil
import subprocess
import sys
import threading
import time
import urllib.request
from dataclasses import dataclass, field
from typing import Callable, Iterable, Optional

USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) IPTVChecker/2.0"

# Статусы проверки
WORKING = "working"      # поток открылся, есть аудио/видео
FAILED = "failed"        # сервер ответил ошибкой / не поток / нет дорожек
TIMEOUT = "timeout"      # не ответил вовремя
ERROR = "error"          # не удалось запустить проверку (нет ffprobe и т.п.)

STATUS_LABELS = {
    WORKING: "Работает",
    FAILED: "Не работает",
    TIMEOUT: "Тайм-аут",
    ERROR: "Ошибка",
}
UNCLEAR = (TIMEOUT, ERROR)

_ATTR_RE = re.compile(r'([\w-]+)="([^"]*)"')
_CREATE_NO_WINDOW = 0x08000000 if os.name == "nt" else 0


# ---------------------------------------------------------------------------
# Плейлист
# ---------------------------------------------------------------------------
@dataclass
class Channel:
    id: int
    name: str
    url: str
    group: str = ""
    extinf: str = ""
    extra: list = field(default_factory=list)  # строки #EXTVLCOPT и т.п.

    def http_options(self) -> dict:
        """User-Agent / Referer из #EXTVLCOPT."""
        opts = {}
        for line in self.extra:
            low = line.lower()
            if low.startswith("#extvlcopt:http-user-agent="):
                opts["user_agent"] = line.split("=", 1)[1].strip()
            elif low.startswith("#extvlcopt:http-referrer=") or low.startswith("#extvlcopt:http-referer="):
                opts["referer"] = line.split("=", 1)[1].strip()
        return opts


def decode_bytes(data: bytes) -> str:
    for enc in ("utf-8-sig", "cp1251"):
        try:
            return data.decode(enc)
        except UnicodeDecodeError:
            pass
    return data.decode("latin-1")


def parse_m3u(text: str) -> list:
    """Разбирает M3U/M3U8. Сохраняет все протоколы и служебные строки."""
    channels: list = []
    extinf = name = group = ""
    extra: list = []
    for raw in text.lstrip("﻿").splitlines():
        line = raw.strip()
        if not line:
            continue
        if line.upper().startswith("#EXTINF"):
            extinf = line
            # Название — после запятой, следующей за последней кавычкой атрибутов:
            # запятая внутри group-title="A, B" не ломает имя.
            q = line.rfind('"')
            comma = line.find(",", q if q >= 0 else 0)
            name = line[comma + 1:].strip() if comma >= 0 else ""
            attrs = {k.lower(): v for k, v in _ATTR_RE.findall(line)}
            if not name:
                name = attrs.get("tvg-name", "")
            group = attrs.get("group-title", "")
        elif line.startswith("#"):
            if extinf and not line.upper().startswith("#EXTM3U"):
                extra.append(line)
        elif "://" in line:
            final_name = name or line.rstrip("/").rsplit("/", 1)[-1].lstrip("@") or "Без названия"
            channels.append(Channel(
                id=len(channels), name=final_name, url=line, group=group,
                extinf=extinf or f"#EXTINF:-1,{final_name}", extra=list(extra)))
            extinf = name = group = ""
            extra = []
    return channels


def load_playlist(source: str, timeout: float = 20.0) -> str:
    """Загружает плейлист по ссылке (с редиректами) или из файла."""
    source = source.strip().strip('"')
    if re.match(r"^https?://", source, re.I):
        req = urllib.request.Request(source, headers={"User-Agent": USER_AGENT})
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return decode_bytes(r.read())
    with open(source, "rb") as f:
        return decode_bytes(f.read())


def export_m3u(channels: Iterable[Channel], path: str) -> int:
    n = 0
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write("#EXTM3U\n")
        for c in channels:
            f.write(c.extinf + "\n")
            for x in c.extra:
                f.write(x + "\n")
            f.write(c.url + "\n")
            n += 1
    return n


# ---------------------------------------------------------------------------
# Результат проверки
# ---------------------------------------------------------------------------
@dataclass
class StreamInfo:
    width: int = 0
    height: int = 0
    bitrate: int = 0          # бит/с, 0 — неизвестно
    video_codec: str = ""
    audio_codec: str = ""
    fps: float = 0.0
    has_video: bool = True
    has_audio: bool = True

    @property
    def resolution(self) -> str:
        return f"{self.width}×{self.height}" if self.height > 0 else ""

    @property
    def quality(self) -> str:
        return quality_tag(self.height)

    @property
    def bitrate_text(self) -> str:
        if self.bitrate <= 0:
            return ""
        if self.bitrate >= 1_000_000:
            return f"{self.bitrate / 1_000_000:.1f} Мбит/с"
        return f"{self.bitrate // 1000} кбит/с"


def quality_tag(height: int) -> str:
    if height >= 2160:
        return "4K"
    if height >= 1080:
        return "FHD"
    if height >= 720:
        return "HD"
    if height > 0:
        return "SD"
    return ""


@dataclass
class Result:
    status: str
    detail: str = ""
    info: Optional[StreamInfo] = None
    elapsed_ms: int = 0


def _fraction(value: str) -> float:
    try:
        a, _, b = value.partition("/")
        return float(a) / float(b) if b else float(a)
    except (ValueError, ZeroDivisionError):
        return 0.0


def _to_int(v) -> int:
    try:
        return int(float(v))
    except (TypeError, ValueError):
        return 0


_CODEC_NAMES = {"h264": "H.264", "hevc": "H.265", "av1": "AV1", "vp9": "VP9",
                "mpeg2video": "MPEG-2", "mpeg4": "MPEG-4", "aac": "AAC", "mp3": "MP3",
                "ac3": "AC-3", "eac3": "E-AC-3", "mp2": "MP2", "opus": "Opus"}


def parse_probe_json(data: dict) -> StreamInfo:
    """Разбирает вывод `ffprobe -print_format json -show_streams -show_format`."""
    streams = data.get("streams", []) or []
    video = next((s for s in streams if s.get("codec_type") == "video"
                  and s.get("disposition", {}).get("attached_pic", 0) != 1), None)
    audio = next((s for s in streams if s.get("codec_type") == "audio"), None)
    info = StreamInfo(has_video=video is not None, has_audio=audio is not None)
    if video:
        info.width = _to_int(video.get("width"))
        info.height = _to_int(video.get("height"))
        info.fps = round(_fraction(video.get("avg_frame_rate", "0")) or
                         _fraction(video.get("r_frame_rate", "0")), 2)
        codec = video.get("codec_name", "")
        info.video_codec = _CODEC_NAMES.get(codec, codec.upper())
    if audio:
        codec = audio.get("codec_name", "")
        info.audio_codec = _CODEC_NAMES.get(codec, codec.upper())
    bitrate = _to_int((data.get("format") or {}).get("bit_rate"))
    if bitrate <= 0:
        bitrate = sum(_to_int(s.get("bit_rate")) for s in streams)
    info.bitrate = bitrate
    return info


# ---------------------------------------------------------------------------
# Инструменты ffmpeg
# ---------------------------------------------------------------------------
@dataclass
class Tools:
    ffprobe: str = ""
    ffmpeg: str = ""
    ffplay: str = ""

    @property
    def ok(self) -> bool:
        return bool(self.ffprobe)


def locate_tools() -> Tools:
    """Ищет ffprobe/ffmpeg/ffplay: рядом с программой, в папке ffmpeg/, затем в PATH."""
    exe = ".exe" if os.name == "nt" else ""
    dirs = []
    if getattr(sys, "frozen", False):
        base = getattr(sys, "_MEIPASS", os.path.dirname(sys.executable))
        dirs += [os.path.join(base, "ffmpeg"), os.path.join(os.path.dirname(sys.executable), "ffmpeg"),
                 os.path.dirname(sys.executable)]
    else:
        here = os.path.dirname(os.path.abspath(__file__))
        dirs += [os.path.join(here, "..", "ffmpeg"), os.path.join(here, "..")]

    def find(name: str) -> str:
        for d in dirs:
            p = os.path.abspath(os.path.join(d, name + exe))
            if os.path.isfile(p):
                return p
        return shutil.which(name) or ""

    return Tools(find("ffprobe"), find("ffmpeg"), find("ffplay"))


# ---------------------------------------------------------------------------
# Проверка канала
# ---------------------------------------------------------------------------
_HTTP_ERR_RE = re.compile(r"(?:HTTP error|Server returned)\s*(\d{3})|\b(40[0-9]|410|5\d\d)\s+(?:Not Found|Forbidden|Unauthorized|Bad Gateway|Service Unavailable)",
                          re.I)


# Windows (UCRT): ETIMEDOUT = 138, ffmpeg печатает его как «Error number -138 occurred».
_TIMEOUT_RE = re.compile(r"timed out|timeout|error number -138\b", re.I)


def _is_timeout(stderr: str) -> bool:
    return bool(_TIMEOUT_RE.search(stderr or ""))


def _short_error(stderr: str) -> str:
    text = (stderr or "").strip()
    if not text:
        return "нет данных"
    if _is_timeout(text):
        return "тайм-аут соединения"
    m = _HTTP_ERR_RE.search(text)
    if m:
        return "HTTP " + (m.group(1) or m.group(2))
    last = text.splitlines()[-1].strip()
    # Убираем префикс с адресом: «http://...: Connection refused» -> «Connection refused»
    last = re.sub(r"^\S+://\S*?:\s+", "", last)
    return last[:120]


class Runner:
    """Запускает внешние процессы так, чтобы их можно было мгновенно прервать."""

    def __init__(self) -> None:
        self.stop_event = threading.Event()
        self._procs: set = set()
        self._lock = threading.Lock()

    def run(self, cmd: list, timeout: float):
        """Возвращает (returncode, stdout, stderr, timed_out)."""
        if self.stop_event.is_set():
            return -1, "", "", False
        try:
            proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                    stdin=subprocess.DEVNULL, creationflags=_CREATE_NO_WINDOW)
        except OSError as e:
            return -2, "", str(e), False
        with self._lock:
            self._procs.add(proc)
        try:
            out, err = proc.communicate(timeout=timeout)
            return proc.returncode, out.decode("utf-8", "replace"), err.decode("utf-8", "replace"), False
        except subprocess.TimeoutExpired:
            proc.kill()
            out, err = proc.communicate()
            return -1, out.decode("utf-8", "replace"), err.decode("utf-8", "replace"), True
        finally:
            with self._lock:
                self._procs.discard(proc)

    def kill_all(self) -> None:
        self.stop_event.set()
        with self._lock:
            procs = list(self._procs)
        for p in procs:
            try:
                p.kill()
            except OSError:
                pass


def _net_args(channel: Channel, timeout: float) -> list:
    scheme = channel.url.split("://", 1)[0].lower()
    args = ["-rw_timeout", str(int(timeout * 1_000_000))]
    if scheme in ("http", "https", "rtsp"):
        opts = channel.http_options()
        args += ["-user_agent", opts.get("user_agent", USER_AGENT)]
        if scheme in ("http", "https") and opts.get("referer"):
            args += ["-referer", opts["referer"]]
    return args


def probe_channel(channel: Channel, tools: Tools, runner: Runner, timeout: float = 10.0,
                  deep_seconds: float = 0.0) -> Result:
    """Проверяет канал. deep_seconds > 0 — дополнительно декодирует поток столько секунд."""
    if not tools.ok:
        return Result(ERROR, "ffprobe не найден")
    started = time.monotonic()

    def elapsed() -> int:
        return int((time.monotonic() - started) * 1000)

    cmd = [tools.ffprobe, "-v", "error", "-print_format", "json", "-show_streams", "-show_format",
           "-analyzeduration", "4000000", "-probesize", "3000000",
           *_net_args(channel, timeout), channel.url]
    code, out, err, timed_out = runner.run(cmd, timeout + 4)
    if runner.stop_event.is_set():
        return Result(ERROR, "остановлено", elapsed_ms=elapsed())
    if timed_out:
        return Result(TIMEOUT, "нет ответа", elapsed_ms=elapsed())
    if code == -2:
        return Result(ERROR, f"не удалось запустить ffprobe: {err}", elapsed_ms=elapsed())
    if code != 0:
        if _is_timeout(err):
            return Result(TIMEOUT, "нет ответа", elapsed_ms=elapsed())
        return Result(FAILED, _short_error(err), elapsed_ms=elapsed())
    try:
        info = parse_probe_json(json.loads(out or "{}"))
    except json.JSONDecodeError:
        return Result(FAILED, "некорректный ответ ffprobe", elapsed_ms=elapsed())
    if not info.has_video and not info.has_audio:
        return Result(FAILED, "нет аудио/видео дорожек", elapsed_ms=elapsed())

    detail = "" if info.has_video else "только аудио"
    if deep_seconds > 0 and tools.ffmpeg:
        stream_map = "0:v:0" if info.has_video else "0:a:0"
        flags = ["-an"] if info.has_video else ["-vn"]
        dcmd = [tools.ffmpeg, "-v", "error", "-nostdin", *_net_args(channel, timeout),
                "-t", f"{deep_seconds:g}", "-i", channel.url, "-map", stream_map, *flags,
                "-sn", "-f", "null", "-"]
        dcode, _, derr, dto = runner.run(dcmd, deep_seconds + timeout + 4)
        if runner.stop_event.is_set():
            return Result(ERROR, "остановлено", elapsed_ms=elapsed())
        if dto:
            return Result(TIMEOUT, "поток завис при декодировании", info, elapsed())
        if dcode != 0:
            return Result(FAILED, "ошибка декодирования: " + _short_error(derr), info, elapsed())
        errors = [l for l in derr.splitlines() if l.strip()]
        if errors:
            detail = f"предупреждений декодера: {len(errors)}"
    return Result(WORKING, detail, info, elapsed())


# ---------------------------------------------------------------------------
# Пакетная проверка
# ---------------------------------------------------------------------------
class Scanner:
    """Проверяет список каналов в нескольких потоках. Остановка мгновенная."""

    def __init__(self, tools: Tools, workers: int = 16, timeout: float = 10.0,
                 deep_seconds: float = 0.0,
                 on_result: Optional[Callable[[Channel, Result], None]] = None,
                 on_done: Optional[Callable[[bool], None]] = None) -> None:
        self.tools = tools
        self.workers = max(1, workers)
        self.timeout = timeout
        self.deep_seconds = deep_seconds
        self.on_result = on_result or (lambda c, r: None)
        self.on_done = on_done or (lambda stopped: None)
        self.runner = Runner()
        self._threads: list = []

    def start(self, channels: list) -> None:
        pending = list(reversed(channels))
        lock = threading.Lock()

        def worker() -> None:
            while not self.runner.stop_event.is_set():
                with lock:
                    if not pending:
                        return
                    channel = pending.pop()
                result = probe_channel(channel, self.tools, self.runner, self.timeout, self.deep_seconds)
                if self.runner.stop_event.is_set():
                    return  # результат прерванной проверки не показываем
                try:
                    self.on_result(channel, result)
                except Exception:  # ошибка в обработчике не должна ронять поток
                    pass

        def coordinator() -> None:
            n = min(self.workers, max(1, len(channels)))
            self._threads = [threading.Thread(target=worker, daemon=True) for _ in range(n)]
            for t in self._threads:
                t.start()
            for t in self._threads:
                t.join()
            self.on_done(self.runner.stop_event.is_set())

        threading.Thread(target=coordinator, daemon=True).start()

    def stop(self) -> None:
        self.runner.kill_all()


# ---------------------------------------------------------------------------
# Фильтры и экспорт отчёта
# ---------------------------------------------------------------------------
STATUS_FILTERS = ["Все", "Рабочие", "Не работают", "Неясно", "Не проверены"]
QUALITY_FILTERS = [("Любое", 0), ("HD 720+", 720), ("FHD 1080+", 1080), ("4K", 2160)]


def matches(channel: Channel, result: Optional[Result], status_filter: str,
            min_height: int, query: str, group: str) -> bool:
    status = result.status if result else None
    if status_filter == "Рабочие" and status != WORKING:
        return False
    if status_filter == "Не работают" and status != FAILED:
        return False
    if status_filter == "Неясно" and status not in UNCLEAR:
        return False
    if status_filter == "Не проверены" and status is not None:
        return False
    if min_height > 0:
        height = result.info.height if result and result.info else 0
        if height < min_height:
            return False
    if group and channel.group != group:
        return False
    q = query.strip().lower()
    if q and q not in channel.name.lower() and q not in channel.group.lower():
        return False
    return True


def export_csv(rows: Iterable, path: str, mask_secrets: bool = True) -> int:
    """rows: (Channel, Result|None). Пароли/токены в URL по умолчанию маскируются."""
    n = 0
    with open(path, "w", encoding="utf-8-sig", newline="") as f:
        w = csv.writer(f, delimiter=";")
        w.writerow(["Канал", "Группа", "Статус", "Разрешение", "Качество", "Битрейт, кбит/с",
                    "Видео", "Аудио", "FPS", "Отклик, мс", "Комментарий", "URL"])
        for ch, r in rows:
            info = r.info if r and r.info else None
            w.writerow([
                ch.name, ch.group, STATUS_LABELS.get(r.status, "") if r else "Не проверен",
                info.resolution if info else "", info.quality if info else "",
                info.bitrate // 1000 if info and info.bitrate else "",
                info.video_codec if info else "", info.audio_codec if info else "",
                info.fps if info and info.fps else "", r.elapsed_ms if r else "",
                r.detail if r else "", mask_url(ch.url) if mask_secrets else ch.url])
            n += 1
    return n


_SECRET_PARAM_RE = re.compile(r"((?:token|password|passwd|pass|key|auth|sign|signature)=)[^&]+", re.I)


def mask_url(url: str) -> str:
    url = re.sub(r"(://[^/@:]+:)[^@/]+@", r"\1***@", url)
    return _SECRET_PARAM_RE.sub(r"\1***", url)
