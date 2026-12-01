#!/usr/bin/env python3
"""Сервер каталога APK: веб-панель для загрузки и управления + JSON API для приложения APK Store.

Запуск:  python3 server.py --port 8080 --data ./data
Пароль панели: переменная APK_ADMIN_PASSWORD или файл data/admin_password.txt (создаётся при первом запуске).
Ключ доступа для приложения (необязательно): APK_ACCESS_KEY.
"""
from __future__ import annotations

import argparse
import hashlib
import hmac
import http.cookies
import json
import os
import secrets
import sys
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, quote, urlparse

import axml
from store import Store, StoreError

HERE = os.path.dirname(os.path.abspath(__file__))
MAX_UPLOAD = int(os.environ.get("APK_MAX_UPLOAD_MB", "1024")) * 1024 * 1024
APK_MIME = "application/vnd.android.package-archive"


class App:
    def __init__(self, data_dir: str, password: str, access_key: str = "") -> None:
        self.store = Store(data_dir)
        self.password = password
        self.access_key = access_key
        self.token = hmac.new(password.encode(), b"apk-catalog-session", hashlib.sha256).hexdigest()
        with open(os.path.join(HERE, "admin.html"), encoding="utf-8") as f:
            self.admin_html = f.read()


def load_password(data_dir: str) -> str:
    env = os.environ.get("APK_ADMIN_PASSWORD", "").strip()
    if env:
        return env
    path = os.path.join(data_dir, "admin_password.txt")
    try:
        with open(path, encoding="utf-8") as f:
            pw = f.read().strip()
        if pw:
            return pw
    except OSError:
        pass
    pw = secrets.token_urlsafe(9)
    os.makedirs(data_dir, exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        f.write(pw + "\n")
    print(f"Создан пароль панели: {pw}  (сохранён в {path})", flush=True)
    return pw


def make_handler(app: App):
    class Handler(BaseHTTPRequestHandler):
        server_version = "ApkCatalog/1.0"
        protocol_version = "HTTP/1.1"

        def log_message(self, fmt, *args):  # тише по умолчанию
            if os.environ.get("APK_VERBOSE"):
                super().log_message(fmt, *args)

        # ---------------------------------------------------------- утилиты
        def _send(self, code, body=b"", ctype="application/json; charset=utf-8", extra=None):
            if isinstance(body, (dict, list)):
                body = json.dumps(body, ensure_ascii=False).encode("utf-8")
            elif isinstance(body, str):
                body = body.encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", ctype)
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            for k, v in (extra or {}).items():
                self.send_header(k, v)
            self.end_headers()
            if self.command != "HEAD":
                self.wfile.write(body)

        def _error(self, code, msg):
            self._send(code, {"error": msg})

        def _is_admin(self) -> bool:
            c = http.cookies.SimpleCookie(self.headers.get("Cookie", ""))
            m = c.get("s")
            return bool(m) and hmac.compare_digest(m.value, app.token)

        def _can_read(self, query) -> bool:
            if not app.access_key or self._is_admin():
                return True
            given = self.headers.get("X-Access-Key") or (query.get("key") or [""])[0]
            return hmac.compare_digest(given, app.access_key)

        def _json_body(self):
            n = int(self.headers.get("Content-Length") or 0)
            if n > 1_000_000:
                raise StoreError("слишком большой запрос")
            try:
                data = json.loads(self.rfile.read(n) or b"{}")
            except ValueError:
                raise StoreError("неверный JSON")
            if not isinstance(data, dict):
                raise StoreError("неверный JSON")
            return data

        # ---------------------------------------------------------- GET
        def do_HEAD(self):  # noqa: N802
            self.do_GET()

        def do_GET(self):  # noqa: N802
            url = urlparse(self.path)
            query = parse_qs(url.query)
            path = url.path
            if path == "/health":
                return self._send(200, {"ok": True})
            if path == "/":
                return self._send(200, app.admin_html, "text/html; charset=utf-8")
            if path == "/api/me":
                return self._send(200, {"admin": self._is_admin(), "key_required": bool(app.access_key)})
            if path == "/api/catalog":
                if not self._can_read(query):
                    return self._error(401, "нужен ключ доступа")
                snap = app.store.snapshot()
                for a in snap["apps"]:
                    a["url"] = "/files/" + str(a["id"])
                snap["apps"].sort(key=lambda a: (str(a["name"]).lower(), -int(a.get("version_code") or 0)))
                return self._send(200, snap)
            if path.startswith("/files/"):
                if not self._can_read(query):
                    return self._error(401, "нужен ключ доступа")
                return self._serve_file(path[len("/files/"):])
            self._error(404, "не найдено")

        def _serve_file(self, app_id):
            try:
                meta = app.store.get_app(app_id)
                fpath = app.store.file_path(app_id)
            except StoreError:
                return self._error(404, "не найдено")
            if not meta or not os.path.exists(fpath):
                return self._error(404, "не найдено")
            size = os.path.getsize(fpath)
            start, end, code = 0, size - 1, 200
            rng = self.headers.get("Range", "")
            if rng.startswith("bytes=") and size > 0:
                try:
                    a, _, b = rng[6:].partition("-")
                    start = int(a) if a else max(size - int(b), 0)
                    end = int(b) if (a and b) else size - 1
                    end = min(end, size - 1)
                    if start > end:
                        raise ValueError
                    code = 206
                except ValueError:
                    self.send_response(416)
                    self.send_header("Content-Range", f"bytes */{size}")
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                    return
            length = end - start + 1 if size else 0
            self.send_response(code)
            self.send_header("Content-Type", APK_MIME)
            self.send_header("Content-Length", str(length))
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("ETag", '"%s"' % meta["sha256"])
            self.send_header("Content-Disposition", "attachment; filename*=UTF-8''" + quote(str(meta["filename"])))
            if code == 206:
                self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
            self.end_headers()
            if self.command == "HEAD":
                return
            with open(fpath, "rb") as f:
                f.seek(start)
                left = length
                while left > 0:
                    chunk = f.read(min(256 * 1024, left))
                    if not chunk:
                        break
                    try:
                        self.wfile.write(chunk)
                    except (BrokenPipeError, ConnectionResetError):
                        return
                    left -= len(chunk)

        # ---------------------------------------------------------- POST
        def do_POST(self):  # noqa: N802
            url = urlparse(self.path)
            path = url.path
            try:
                if path == "/login":
                    data = self._json_body()
                    if hmac.compare_digest(str(data.get("password", "")), app.password):
                        cookie = f"s={app.token}; Path=/; HttpOnly; SameSite=Strict; Max-Age=2592000"
                        return self._send(200, {"ok": True}, extra={"Set-Cookie": cookie})
                    time.sleep(1)
                    return self._error(403, "неверный пароль")
                if path == "/logout":
                    return self._send(200, {"ok": True}, extra={"Set-Cookie": "s=; Path=/; Max-Age=0"})
                if not path.startswith("/admin/"):
                    return self._error(404, "не найдено")
                if not self._is_admin():
                    return self._error(401, "войдите в панель")
                if path == "/admin/upload":
                    return self._upload(parse_qs(url.query))
                data = self._json_body()
                st = app.store
                if path == "/admin/category":
                    return self._send(200, st.add_category(data.get("name", "")))
                if path == "/admin/category/rename":
                    st.rename_category(str(data.get("id", "")), data.get("name", ""))
                    return self._send(200, {"ok": True})
                if path == "/admin/category/delete":
                    return self._send(200, {"moved": st.delete_category(str(data.get("id", "")))})
                if path == "/admin/app/update":
                    st.update_app(str(data.get("id", "")), data)
                    return self._send(200, {"ok": True})
                if path == "/admin/app/delete":
                    st.delete_app(str(data.get("id", "")))
                    return self._send(200, {"ok": True})
                if path == "/admin/cleanup":
                    return self._send(200, {"removed": st.cleanup_old()})
                self._error(404, "не найдено")
            except StoreError as e:
                self._error(400, str(e))

        def _upload(self, q):
            def one(name, default=""):
                return (q.get(name) or [default])[0]

            try:
                length = int(self.headers.get("Content-Length") or -1)
            except ValueError:
                length = -1
            if length <= 0:
                return self._error(411, "нет размера файла")
            if length > MAX_UPLOAD:
                self.close_connection = True
                return self._error(413, f"файл больше {MAX_UPLOAD // 1048576} МБ")
            app_id = uuid.uuid4().hex
            final = app.store.file_path(app_id)
            part = final + ".part"
            sha = hashlib.sha256()
            got = 0
            try:
                with open(part, "wb") as f:
                    while got < length:
                        chunk = self.rfile.read(min(256 * 1024, length - got))
                        if not chunk:
                            raise StoreError("загрузка прервана")
                        f.write(chunk)
                        sha.update(chunk)
                        got += len(chunk)
                try:
                    info = axml.read_apk(part)
                except axml.NotApk as e:
                    raise StoreError(str(e))
                replace = one("replace") == "1"
                snap = app.store.snapshot()
                same = [a for a in snap["apps"] if a["package"] == info["package"]
                        and int(a["version_code"]) == int(info["version_code"])]
                if same and not replace:
                    raise StoreError("эта версия уже загружена (включите «заменить старые версии»)")
                os.replace(part, final)
                name = one("name").strip() or str(info["label"]) or str(info["package"])
                result = app.store.add_app(
                    app_id, name=name, package=str(info["package"]),
                    version=one("version").strip() or str(info["version_name"]),
                    version_code=int(info["version_code"]), category=one("category"),
                    notes=one("notes"), filename=os.path.basename(one("filename", "app.apk")),
                    size=got, sha256=sha.hexdigest(), replace_old=replace)
                return self._send(200, result)
            except StoreError as e:
                for p in (part, final):
                    try:
                        os.remove(p)
                    except OSError:
                        pass
                # тело запроса не дочитано — соединение закрываем
                if got < length:
                    self.close_connection = True
                return self._error(400, str(e))

    return Handler


def serve(host: str, port: int, data_dir: str, password: str, access_key: str = ""):
    app = App(data_dir, password, access_key)
    httpd = ThreadingHTTPServer((host, port), make_handler(app))
    httpd.daemon_threads = True
    return httpd, app


def main() -> int:
    ap = argparse.ArgumentParser(description="Сервер каталога APK")
    ap.add_argument("--host", default=os.environ.get("APK_HOST", "0.0.0.0"))
    ap.add_argument("--port", type=int, default=int(os.environ.get("APK_PORT", "8080")))
    ap.add_argument("--data", default=os.environ.get("APK_DATA", os.path.join(HERE, "data")))
    args = ap.parse_args()
    password = load_password(args.data)
    httpd, _app = serve(args.host, args.port, args.data, password, os.environ.get("APK_ACCESS_KEY", ""))
    print(f"Каталог APK: http://{args.host}:{args.port}/  (данные: {args.data})", flush=True)
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass
    return 0


if __name__ == "__main__":
    sys.exit(main())
