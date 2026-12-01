"""Чтение AndroidManifest.xml из APK (бинарный XML) без внешних библиотек: пакет, версия, название."""
from __future__ import annotations

import struct
import zipfile
from typing import Dict, List, Optional


class NotApk(ValueError):
    pass


def _read_string(data: bytes, pos: int, utf8: bool) -> str:
    if utf8:
        n = data[pos]
        pos += 1
        if n & 0x80:                       # длина в символах занимает 2 байта
            pos += 1
        blen = data[pos]
        pos += 1
        if blen & 0x80:
            blen = ((blen & 0x7F) << 8) | data[pos]
            pos += 1
        return data[pos:pos + blen].decode("utf-8", errors="replace")
    n = struct.unpack_from("<H", data, pos)[0]
    pos += 2
    if n & 0x8000:
        n = ((n & 0x7FFF) << 16) | struct.unpack_from("<H", data, pos)[0]
        pos += 2
    return data[pos:pos + n * 2].decode("utf-16-le", errors="replace")


def parse_manifest(data: bytes) -> Dict[str, object]:
    """Возвращает package, version_name, version_code, label (label — только если это строка, не ресурс)."""
    if len(data) < 8 or struct.unpack_from("<H", data, 0)[0] != 0x0003:
        raise NotApk("AndroidManifest.xml не в бинарном формате")
    strings: List[str] = []
    result: Dict[str, object] = {"package": "", "version_name": "", "version_code": 0, "label": ""}
    pos = 8
    while pos + 8 <= len(data):
        ctype, _hsize, csize = struct.unpack_from("<HHI", data, pos)
        if csize <= 0:
            break
        if ctype == 0x0001:                # пул строк
            count, _styles, flags, str_start, _style_start = struct.unpack_from("<5I", data, pos + 8)
            utf8 = bool(flags & (1 << 8))
            offsets = struct.unpack_from("<%dI" % count, data, pos + 28)
            base = pos + str_start
            strings = [_read_string(data, base + o, utf8) for o in offsets]
        elif ctype == 0x0102 and strings:  # начало элемента
            _ns, name, attr_start, attr_size, attr_count = struct.unpack_from("<iiHHH", data, pos + 16)
            tag = strings[name] if 0 <= name < len(strings) else ""
            if tag in ("manifest", "application"):
                first = pos + 16 + attr_start
                for i in range(attr_count):
                    _ans, aname, araw, _sz, dtype, ddata = struct.unpack_from("<iiiHxBi", data, first + i * attr_size)
                    key = strings[aname] if 0 <= aname < len(strings) else ""
                    if dtype == 0x03 and 0 <= araw < len(strings):
                        value: object = strings[araw]
                    else:
                        value = ddata
                    if tag == "manifest":
                        if key == "package" and isinstance(value, str):
                            result["package"] = value
                        elif key == "versionName" and isinstance(value, str):
                            result["version_name"] = value
                        elif key == "versionCode" and isinstance(value, int):
                            result["version_code"] = value & 0xFFFFFFFF
                    elif key == "label" and isinstance(value, str):
                        result["label"] = value
                if tag == "application":
                    break
        pos += csize
    if not result["package"]:
        raise NotApk("в манифесте нет имени пакета")
    return result


def read_apk(path: str) -> Dict[str, object]:
    try:
        with zipfile.ZipFile(path) as z:
            data = z.read("AndroidManifest.xml")
    except (zipfile.BadZipFile, KeyError, OSError) as e:
        raise NotApk("это не APK-файл") from e
    return parse_manifest(data)
