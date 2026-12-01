"""Логика IPTV Lite для Windows без зависимостей от Qt: плейлист M3U, телепрограмма XMLTV, настройки."""
from __future__ import annotations

import gzip
import io
import json
import os
import re
import urllib.request
import xml.etree.ElementTree as ET
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone
from typing import Dict, List, Optional

USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) IPTVLite/1.0"
PLAYABLE = ("http://", "https://", "udp://", "rtsp://", "rtmp://")

_GROUP = re.compile(r'group-title="([^"]*)"', re.I)
_TVG_ID = re.compile(r'tvg-id="([^"]*)"', re.I)
_TVG_NAME = re.compile(r'tvg-name="([^"]*)"', re.I)
_EPG_URL = re.compile(r'(?:url-tvg|x-tvg-url)="([^"]*)"', re.I)


@dataclass
class Channel:
    name: str
    url: str
    group: str = ""
    tvg_id: str = ""
    user_agent: Optional[str] = None
    referrer: Optional[str] = None

    @property
    def key(self) -> str:
        return (self.name + "\n" + self.group).lower()


def decode_bytes(data: bytes) -> str:
    if data.startswith(b"\xef\xbb\xbf"):
        data = data[3:]
    try:
        return data.decode("utf-8")
    except UnicodeDecodeError:
        return data.decode("cp1251", errors="replace")


def parse_m3u(text: str) -> List[Channel]:
    out: List[Channel] = []
    name = group = extgrp = tvg_id = ""
    ua = ref = None
    for raw in text.lstrip("﻿").splitlines():
        line = raw.strip()
        if not line:
            continue
        low = line.lower()
        if low.startswith("#extinf"):
            q = line.rfind('"')
            comma = line.find(",", max(q, 0))
            name = line[comma + 1:].strip() if comma >= 0 else ""
            g = _GROUP.search(line)
            group = g.group(1).strip() if g else ""
            if not group:
                group = extgrp
            i = _TVG_ID.search(line)
            tvg_id = i.group(1).strip() if i else ""
            if not name:
                t = _TVG_NAME.search(line)
                if t:
                    name = t.group(1).strip()
        elif line.startswith("#"):
            if low.startswith("#extvlcopt:http-user-agent="):
                ua = line.split("=", 1)[1].strip()
            elif low.startswith(("#extvlcopt:http-referrer=", "#extvlcopt:http-referer=")):
                ref = line.split("=", 1)[1].strip()
            elif low.startswith("#extgrp:"):
                extgrp = line[8:].strip()
                if not group:
                    group = extgrp
        elif low.startswith(PLAYABLE):
            if not name:
                tail = line.split("?", 1)[0].rstrip("/")
                name = tail.rsplit("/", 1)[-1].replace("@", "") or "Без названия"
            out.append(Channel(name, line, group, tvg_id, ua, ref))
            name = group = extgrp = tvg_id = ""
            ua = ref = None
    return out


def epg_url_from_header(text: str) -> Optional[str]:
    head = text.lstrip("﻿").split("\n", 1)[0]
    m = _EPG_URL.search(head)
    if not m:
        return None
    v = m.group(1).split(",")[0].strip()
    return v or None


def fetch(url: str, timeout: float = 30.0) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read()


# ------------------------------------------------------------------ телепрограмма
def norm(s: str) -> str:
    return "".join(ch.lower() for ch in s if ch.isalnum())


def parse_xmltv_time(s: Optional[str]) -> Optional[datetime]:
    """«20261201101500 +0300»; без пояса — UTC. Возвращает aware datetime или None."""
    if not s:
        return None
    s = s.strip()
    if len(s) < 14 or not s[:14].isdigit():
        return None
    zone = s[14:].strip().replace(":", "") or "+0000"
    try:
        sign = -1 if zone[0] == "-" else 1
        hh, mm = int(zone[1:3]), int(zone[3:5])
        tz = timezone(sign * timedelta(hours=hh, minutes=mm))
        return datetime.strptime(s[:14], "%Y%m%d%H%M%S").replace(tzinfo=tz)
    except (ValueError, IndexError):
        return None


@dataclass
class Prog:
    start: datetime
    stop: datetime
    title: str


@dataclass
class Epg:
    by_id: Dict[str, List[Prog]] = field(default_factory=dict)
    name_to_id: Dict[str, str] = field(default_factory=dict)

    def _list(self, ch: Channel) -> Optional[List[Prog]]:
        if ch.tvg_id and ch.tvg_id.lower() in self.by_id:
            return self.by_id[ch.tvg_id.lower()]
        key = norm(ch.name)
        cid = self.name_to_id.get(key)
        return self.by_id.get(cid) if cid else self.by_id.get(key)

    def current(self, ch: Channel, now: datetime) -> Optional[Prog]:
        for p in self._list(ch) or []:
            if p.start <= now < p.stop:
                return p
        return None

    def next(self, ch: Channel, now: datetime) -> Optional[Prog]:
        for p in self._list(ch) or []:
            if p.start > now:
                return p
        return None


def parse_xmltv(data: bytes, now: datetime) -> Epg:
    if data[:2] == b"\x1f\x8b":
        data = gzip.decompress(data)
    epg = Epg()
    past, ahead = now - timedelta(hours=2), now + timedelta(hours=36)
    for _, el in ET.iterparse(io.BytesIO(data), events=("end",)):
        if el.tag == "channel":
            cid = (el.get("id") or "").strip().lower()
            for dn in el.findall("display-name"):
                if dn.text and norm(dn.text) not in epg.name_to_id:
                    epg.name_to_id[norm(dn.text)] = cid
            el.clear()
        elif el.tag == "programme":
            start, stop = parse_xmltv_time(el.get("start")), parse_xmltv_time(el.get("stop"))
            title_el = el.find("title")
            cid = (el.get("channel") or "").strip().lower()
            if (start and stop and stop > start and cid and title_el is not None and title_el.text
                    and stop > past and start < ahead):
                epg.by_id.setdefault(cid, []).append(Prog(start, stop, title_el.text.strip()))
            el.clear()
    for lst in epg.by_id.values():
        lst.sort(key=lambda p: p.start)
    return epg


# ------------------------------------------------------------------- настройки
def settings_path() -> str:
    base = os.environ.get("APPDATA") or os.path.expanduser("~")
    folder = os.path.join(base, "IPTVLite")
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
        with open(os.path.join(folder, "settings.json"), "w", encoding="utf-8") as f:
            json.dump(data, f, ensure_ascii=False)
    except OSError:
        pass
