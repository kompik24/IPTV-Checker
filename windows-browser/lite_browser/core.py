"""Логика Lite Browser без зависимостей от Qt: адресная строка, поисковики, табло, настройки, значки сайтов."""
from __future__ import annotations

import json
import os
import re
import urllib.request
import zlib
from dataclasses import dataclass
from typing import List, Optional
from urllib.parse import quote_plus

# ----------------------------------------------------------------- поисковики


@dataclass(frozen=True)
class SearchEngine:
    name: str
    template: str            # содержит %s — туда подставляется запрос

    def url(self, query: str) -> str:
        return self.template.replace("%s", quote_plus(query))


def default_engines() -> List[SearchEngine]:
    return [
        SearchEngine("Яндекс", "https://yandex.ru/search/?text=%s"),
        SearchEngine("Google", "https://www.google.com/search?q=%s"),
        SearchEngine("DuckDuckGo", "https://duckduckgo.com/?q=%s"),
        SearchEngine("Bing", "https://www.bing.com/search?q=%s"),
        SearchEngine("Brave", "https://search.brave.com/search?q=%s"),
        SearchEngine("Ecosia", "https://www.ecosia.org/search?q=%s"),
        SearchEngine("Startpage", "https://www.startpage.com/do/search?q=%s"),
    ]


def valid_template(t: Optional[str]) -> bool:
    """Свой шаблон: адрес http(s), ровно один %s, без пробелов."""
    if not t:
        return False
    t = t.strip()
    if not t.startswith(("http://", "https://")) or " " in t:
        return False
    i = t.find("%s")
    return i > 0 and t.find("%s", i + 2) < 0


# ---------------------------------------------------------------- адресная строка
_DOMAIN = re.compile(r"^[^\s/?#:]+\.[a-zA-ZЀ-ӿ-]{2,}([:/?#].*)?$")
_IPV4 = re.compile(r"^\d{1,3}(\.\d{1,3}){3}([:/?#].*)?$")
_LOCAL = re.compile(r"^localhost([:/?#].*)?$", re.IGNORECASE)


def resolve(text: Optional[str], engine: SearchEngine) -> str:
    """Адрес сайта или поисковый запрос из введённого текста. Пустая строка — нечего открывать."""
    s = (text or "").strip()
    if not s:
        return ""
    low = s.lower()
    spaces = " " in s
    if low.startswith(("http://", "https://")):
        return engine.url(s) if spaces else s
    if low == "about:blank":
        return s
    if not spaces:
        if _IPV4.match(s) or _LOCAL.match(s):
            return "http://" + s
        if _DOMAIN.match(s):
            return "https://" + s
    return engine.url(s)


def host(url: Optional[str]) -> str:
    """Хост из адреса в нижнем регистре (без www.) или пустая строка."""
    if not url:
        return ""
    s = url.strip()
    i = s.find("://")
    if i >= 0:
        s = s[i + 3:]
    cut = len(s)
    for c in "/?#:":
        k = s.find(c)
        if 0 <= k < cut:
            cut = k
    s = s[:cut].lower()
    return s[4:] if s.startswith("www.") else s


# ------------------------------------------------------------------------ табло
@dataclass
class Tile:
    title: str
    url: str


_PALETTE = ["#E8710A", "#1E88E5", "#43A047", "#8E24AA", "#D81B60", "#00897B", "#5E35B1", "#F4511E"]


def default_tiles() -> List[Tile]:
    return [Tile("Яндекс", "https://yandex.ru"), Tile("Google", "https://www.google.com"),
            Tile("YouTube", "https://www.youtube.com"), Tile("Википедия", "https://ru.wikipedia.org"),
            Tile("ВКонтакте", "https://vk.com"), Tile("Почта Mail.ru", "https://e.mail.ru")]


def tiles_to_json(tiles: List[Tile]) -> list:
    return [{"title": t.title, "url": t.url} for t in tiles]


def tiles_from_json(data) -> Optional[List[Tile]]:
    """None — данных нет или они повреждены (тогда берём плитки по умолчанию)."""
    if not isinstance(data, list):
        return None
    out: List[Tile] = []
    for o in data:
        if isinstance(o, dict) and isinstance(o.get("url"), str) and o["url"]:
            out.append(Tile(str(o.get("title") or o["url"]), o["url"]))
    return out


def tile_letter(title: Optional[str]) -> str:
    for ch in (title or "").strip():
        if ch.isalnum():
            return ch.upper()
    return "?"


def tile_color(seed: Optional[str]) -> str:
    """Цвет плитки без значка: один и тот же для одного и того же сайта."""
    return _PALETTE[zlib.crc32((seed or "").lower().encode("utf-8")) % len(_PALETTE)]


def normalize_url(s: Optional[str]) -> str:
    s = (s or "").strip()
    if not s:
        return ""
    return s if "://" in s else "https://" + s


# ------------------------------------------------------------------ значки сайтов
USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) LiteBrowser/1.0"


def icon_path(folder: str, url: str) -> Optional[str]:
    h = host(url)
    if not h:
        return None
    return os.path.join(folder, re.sub(r"[^a-z0-9.-]", "_", h) + ".img")


def _download(address: str, limit: int = 1024 * 1024) -> Optional[bytes]:
    try:
        req = urllib.request.Request(address, headers={"User-Agent": USER_AGENT})
        with urllib.request.urlopen(req, timeout=8) as r:
            if r.status != 200:
                return None
            data = r.read(limit + 1)
            return data if 16 <= len(data) <= limit else None
    except Exception:  # noqa: BLE001 — значок необязателен, любая ошибка = «нет значка»
        return None


def fetch_icon(folder: str, url: str) -> Optional[str]:
    """Скачивает значок сайта (крупный apple-touch-icon, иначе favicon.ico). Возвращает путь или None.
    Годность картинки проверяет вызывающий код (Qt умеет её декодировать)."""
    h = host(url)
    path = icon_path(folder, url)
    if not h or not path:
        return None
    for cand in (f"https://{h}/apple-touch-icon.png", f"https://{h}/favicon.ico"):
        data = _download(cand)
        if data:
            os.makedirs(folder, exist_ok=True)
            with open(path, "wb") as f:
                f.write(data)
            return path
    return None


# ------------------------------------------------------------------- настройки
def data_folder() -> str:
    base = os.environ.get("APPDATA") or os.path.expanduser("~")
    folder = os.path.join(base, "LiteBrowser")
    os.makedirs(folder, exist_ok=True)
    return folder


def load_settings(folder: str) -> dict:
    try:
        with open(os.path.join(folder, "settings.json"), encoding="utf-8") as f:
            data = json.load(f)
        return data if isinstance(data, dict) else {}
    except (OSError, ValueError):
        return {}


def save_settings(folder: str, data: dict) -> None:
    try:
        tmp = os.path.join(folder, "settings.json.tmp")
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(data, f, ensure_ascii=False, indent=1)
        os.replace(tmp, os.path.join(folder, "settings.json"))
    except OSError:
        pass
