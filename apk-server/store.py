"""Хранилище каталога: категории, приложения, файлы. Без зависимостей, потокобезопасно."""
from __future__ import annotations

import json
import os
import re
import threading
import time
import uuid
from typing import Dict, List, Optional


class StoreError(ValueError):
    """Ошибка пользователя (показывается в веб-панели как есть)."""


def _clean(s: object, limit: int) -> str:
    return str(s or "").strip()[:limit]


class Store:
    def __init__(self, folder: str) -> None:
        self.folder = folder
        self.files = os.path.join(folder, "files")
        os.makedirs(self.files, exist_ok=True)
        self.path = os.path.join(folder, "catalog.json")
        self.lock = threading.RLock()
        self.categories: List[Dict[str, str]] = []
        self.apps: List[Dict[str, object]] = []
        self._load()

    # ------------------------------------------------------------ сохранение
    def _load(self) -> None:
        try:
            with open(self.path, encoding="utf-8") as f:
                data = json.load(f)
            self.categories = list(data.get("categories", []))
            self.apps = list(data.get("apps", []))
        except (OSError, ValueError):
            self.categories, self.apps = [], []

    def _save(self) -> None:
        tmp = self.path + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump({"categories": self.categories, "apps": self.apps}, f, ensure_ascii=False, indent=1)
        os.replace(tmp, self.path)

    def file_path(self, app_id: str) -> str:
        if not re.fullmatch(r"[0-9a-f]{32}", app_id):
            raise StoreError("неверный идентификатор")
        return os.path.join(self.files, app_id + ".apk")

    # ------------------------------------------------------------ чтение
    def snapshot(self) -> Dict[str, object]:
        with self.lock:
            return {"categories": [dict(c) for c in self.categories], "apps": [dict(a) for a in self.apps]}

    def get_app(self, app_id: str) -> Optional[Dict[str, object]]:
        with self.lock:
            return next((dict(a) for a in self.apps if a["id"] == app_id), None)

    # ------------------------------------------------------------ категории
    def add_category(self, name: str) -> Dict[str, str]:
        name = _clean(name, 60)
        if not name:
            raise StoreError("введите название категории")
        with self.lock:
            if any(c["name"].lower() == name.lower() for c in self.categories):
                raise StoreError("такая категория уже есть")
            cat = {"id": uuid.uuid4().hex[:12], "name": name}
            self.categories.append(cat)
            self._save()
            return dict(cat)

    def rename_category(self, cat_id: str, name: str) -> None:
        name = _clean(name, 60)
        if not name:
            raise StoreError("введите название категории")
        with self.lock:
            cat = self._cat(cat_id)
            if any(c["name"].lower() == name.lower() and c["id"] != cat_id for c in self.categories):
                raise StoreError("такая категория уже есть")
            cat["name"] = name
            self._save()

    def delete_category(self, cat_id: str) -> int:
        """Удаляет категорию; её приложения переходят в «Без категории». Возвращает число перенесённых."""
        with self.lock:
            cat = self._cat(cat_id)
            moved = 0
            for a in self.apps:
                if a["category"] == cat_id:
                    a["category"] = ""
                    moved += 1
            self.categories.remove(cat)
            self._save()
            return moved

    def _cat(self, cat_id: str) -> Dict[str, str]:
        for c in self.categories:
            if c["id"] == cat_id:
                return c
        raise StoreError("категория не найдена")

    # ------------------------------------------------------------ приложения
    @staticmethod
    def _key(app: Dict[str, object]) -> str:
        return str(app.get("package") or app.get("name", "")).lower()

    def add_app(self, app_id: str, *, name: str, package: str, version: str, version_code: int,
                category: str, notes: str, filename: str, size: int, sha256: str,
                replace_old: bool) -> Dict[str, object]:
        """Регистрирует уже сохранённый файл files/<app_id>.apk."""
        with self.lock:
            if category and not any(c["id"] == category for c in self.categories):
                raise StoreError("категория не найдена")
            app = {
                "id": app_id, "name": _clean(name, 80) or package or filename,
                "package": package, "version": _clean(version, 40), "version_code": int(version_code),
                "category": category, "notes": _clean(notes, 500), "filename": _clean(filename, 120) or "app.apk",
                "size": int(size), "sha256": sha256, "added": int(time.time()),
            }
            self.apps.append(app)
            removed = 0
            if replace_old:
                removed = self._drop_older(app)
            self._save()
            out = dict(app)
            out["removed_old"] = removed
            return out

    def update_app(self, app_id: str, fields: Dict[str, object]) -> None:
        with self.lock:
            app = self._app(app_id)
            if "name" in fields:
                name = _clean(fields["name"], 80)
                if not name:
                    raise StoreError("название не может быть пустым")
                app["name"] = name
            if "version" in fields:
                app["version"] = _clean(fields["version"], 40)
            if "notes" in fields:
                app["notes"] = _clean(fields["notes"], 500)
            if "category" in fields:
                cat = _clean(fields["category"], 40)
                if cat and not any(c["id"] == cat for c in self.categories):
                    raise StoreError("категория не найдена")
                app["category"] = cat
            self._save()

    def delete_app(self, app_id: str) -> None:
        with self.lock:
            app = self._app(app_id)
            self.apps.remove(app)
            self._save()
            self._remove_file(app_id)

    def cleanup_old(self) -> int:
        """Оставляет у каждого приложения только самую новую версию. Возвращает число удалённых."""
        with self.lock:
            removed = 0
            newest: Dict[str, Dict[str, object]] = {}
            for a in self.apps:
                k = self._key(a)
                if k not in newest or self._rank(a) > self._rank(newest[k]):
                    newest[k] = a
            for a in list(self.apps):
                if newest[self._key(a)] is not a:
                    self.apps.remove(a)
                    self._remove_file(str(a["id"]))
                    removed += 1
            if removed:
                self._save()
            return removed

    def _drop_older(self, fresh: Dict[str, object]) -> int:
        removed = 0
        for a in list(self.apps):
            if a is not fresh and self._key(a) == self._key(fresh) and self._rank(a) <= self._rank(fresh):
                self.apps.remove(a)
                self._remove_file(str(a["id"]))
                removed += 1
        return removed

    @staticmethod
    def _rank(app: Dict[str, object]) -> tuple:
        return (int(app.get("version_code") or 0), int(app.get("added") or 0))

    def _app(self, app_id: str) -> Dict[str, object]:
        for a in self.apps:
            if a["id"] == app_id:
                return a
        raise StoreError("приложение не найдено")

    def _remove_file(self, app_id: str) -> None:
        try:
            os.remove(os.path.join(self.files, app_id + ".apk"))
        except OSError:
            pass
