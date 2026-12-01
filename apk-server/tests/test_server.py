import io
import json
import os
import shutil
import sys
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
import zipfile

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
import axml  # noqa: E402
import server  # noqa: E402
from store import Store, StoreError  # noqa: E402

FIX = os.path.join(os.path.dirname(__file__), "fixtures", "AndroidManifest.bin")
with open(FIX, "rb") as _f:
    MANIFEST = _f.read()


def fake_apk(manifest: bytes = MANIFEST) -> bytes:
    """APK-подобный архив с настоящим скомпилированным манифестом (его версия — 3)."""
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as z:
        z.writestr("AndroidManifest.xml", manifest)
        z.writestr("classes.dex", b"dex")
    return buf.getvalue()


class AxmlTests(unittest.TestCase):
    def test_real_manifest(self):
        info = axml.parse_manifest(MANIFEST)
        self.assertEqual(info["package"], "com.kompik.iptvplayer")
        self.assertEqual(info["version_name"], "1.1.1")
        self.assertEqual(info["version_code"], 3)

    def test_rejects_garbage(self):
        with self.assertRaises(axml.NotApk):
            axml.parse_manifest(b"<manifest/>")
        with tempfile.NamedTemporaryFile(suffix=".apk") as f:
            f.write(b"not a zip")
            f.flush()
            with self.assertRaises(axml.NotApk):
                axml.read_apk(f.name)


class StoreTests(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.st = Store(self.dir)

    def tearDown(self):
        shutil.rmtree(self.dir, ignore_errors=True)

    def add(self, name, code, pkg="p.a", cat="", replace=False, aid=None):
        aid = aid or os.urandom(16).hex()
        with open(self.st.file_path(aid), "wb") as f:
            f.write(b"x")
        return self.st.add_app(aid, name=name, package=pkg, version=f"v{code}", version_code=code, category=cat,
                               notes="", filename="a.apk", size=1, sha256="0", replace_old=replace)

    def test_categories(self):
        c = self.st.add_category("  Игры ")
        self.assertEqual(c["name"], "Игры")
        with self.assertRaises(StoreError):
            self.st.add_category("игры")
        with self.assertRaises(StoreError):
            self.st.add_category("  ")
        self.st.rename_category(c["id"], "ТВ")
        self.assertEqual(self.st.snapshot()["categories"][0]["name"], "ТВ")

    def test_delete_category_moves_apps(self):
        c = self.st.add_category("ТВ")
        a = self.add("A", 1, cat=c["id"])
        self.assertEqual(self.st.delete_category(c["id"]), 1)
        self.assertEqual(self.st.get_app(a["id"])["category"], "")
        self.assertEqual(self.st.snapshot()["categories"], [])

    def test_unknown_category_rejected(self):
        with self.assertRaises(StoreError):
            self.add("A", 1, cat="nope")

    def test_replace_old_removes_files(self):
        a1 = self.add("A", 1)
        a2 = self.add("A", 2, replace=True)
        self.assertEqual(a2["removed_old"], 1)
        self.assertIsNone(self.st.get_app(a1["id"]))
        self.assertFalse(os.path.exists(self.st.file_path(a1["id"])))
        self.assertTrue(os.path.exists(self.st.file_path(a2["id"])))

    def test_replace_does_not_remove_newer_or_other_apps(self):
        newer = self.add("A", 5)
        other = self.add("B", 1, pkg="p.b")
        self.add("A", 2, replace=True)          # старее существующей — её не трогаем
        self.assertIsNotNone(self.st.get_app(newer["id"]))
        self.assertIsNotNone(self.st.get_app(other["id"]))

    def test_cleanup_old_keeps_newest_per_package(self):
        self.add("A", 1)
        self.add("A", 3)
        self.add("A", 2)
        self.add("B", 1, pkg="p.b")
        self.assertEqual(self.st.cleanup_old(), 2)
        apps = self.st.snapshot()["apps"]
        self.assertEqual(sorted((a["package"], a["version_code"]) for a in apps), [("p.a", 3), ("p.b", 1)])
        self.assertEqual(len(os.listdir(self.st.files)), 2)

    def test_persists(self):
        c = self.st.add_category("X")
        self.add("A", 1, cat=c["id"])
        again = Store(self.dir)
        self.assertEqual(len(again.snapshot()["apps"]), 1)
        self.assertEqual(again.snapshot()["categories"][0]["name"], "X")

    def test_file_path_rejects_traversal(self):
        with self.assertRaises(StoreError):
            self.st.file_path("../../etc/passwd")


class ServerTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.dir = tempfile.mkdtemp()
        cls.httpd, _ = server.serve("127.0.0.1", 0, cls.dir, "secret", access_key="k1")
        cls.base = f"http://127.0.0.1:{cls.httpd.server_address[1]}"
        threading.Thread(target=cls.httpd.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.httpd.shutdown()
        shutil.rmtree(cls.dir, ignore_errors=True)

    def call(self, path, body=None, raw=None, headers=None, method=None):
        h = dict(headers or {})
        data = raw
        if body is not None:
            data = json.dumps(body).encode()
            h["Content-Type"] = "application/json"
        req = urllib.request.Request(self.base + path, data=data, headers=h, method=method)
        try:
            with urllib.request.urlopen(req) as r:
                return r.status, r.read(), dict(r.headers)
        except urllib.error.HTTPError as e:
            return e.code, e.read(), dict(e.headers)

    def login(self):
        code, _, hdr = self.call("/login", {"password": "secret"})
        self.assertEqual(code, 200)
        return {"Cookie": hdr["Set-Cookie"].split(";")[0]}

    def test_flow(self):
        # без входа нельзя
        self.assertEqual(self.call("/admin/category", {"name": "X"})[0], 401)
        self.assertEqual(self.call("/login", {"password": "bad"})[0], 403)
        adm = self.login()

        # без ключа каталог закрыт, с ключом или после входа — открыт
        self.assertEqual(self.call("/api/catalog")[0], 401)
        self.assertEqual(self.call("/api/catalog", headers={"X-Access-Key": "k1"})[0], 200)

        code, body, _ = self.call("/admin/category", {"name": "ТВ"}, headers=adm)
        self.assertEqual(code, 200)
        cat = json.loads(body)["id"]

        apk = fake_apk()
        code, body, _ = self.call(f"/admin/upload?filename=lite.apk&category={cat}&replace=1&notes=hi",
                                  raw=apk, headers=adm)
        self.assertEqual(code, 200, body)
        added = json.loads(body)
        self.assertEqual(added["package"], "com.kompik.iptvplayer")
        self.assertEqual(added["version"], "1.1.1")
        self.assertEqual(added["size"], len(apk))

        # повторная загрузка той же версии без замены — отказ
        code, body, _ = self.call("/admin/upload?filename=lite.apk&replace=0", raw=apk, headers=adm)
        self.assertEqual(code, 400)
        self.assertIn("уже загружена", json.loads(body)["error"])

        # не APK
        code, body, _ = self.call("/admin/upload?filename=x.apk", raw=b"hello", headers=adm)
        self.assertEqual(code, 400)
        self.assertEqual(os.listdir(os.path.join(self.dir, "files")).count(added["id"] + ".apk"), 1)
        self.assertFalse([f for f in os.listdir(os.path.join(self.dir, "files")) if f.endswith(".part")])

        code, body, _ = self.call("/api/catalog", headers={"X-Access-Key": "k1"})
        apps = json.loads(body)["apps"]
        self.assertEqual(len(apps), 1)
        self.assertEqual(apps[0]["category"], cat)
        self.assertEqual(apps[0]["url"], "/files/" + added["id"])

        # скачивание целиком и по диапазону (докачка)
        code, body, hdr = self.call(apps[0]["url"] + "?key=k1")
        self.assertEqual((code, body), (200, apk))
        self.assertEqual(hdr["Content-Type"], "application/vnd.android.package-archive")
        code, body, hdr = self.call(apps[0]["url"], headers={"X-Access-Key": "k1", "Range": "bytes=10-19"})
        self.assertEqual((code, body), (206, apk[10:20]))
        self.assertEqual(hdr["Content-Range"], f"bytes 10-{19}/{len(apk)}")
        self.assertEqual(self.call(apps[0]["url"])[0], 401)

        # удаление категории переносит приложение; удаление приложения убирает файл
        self.assertEqual(json.loads(self.call("/admin/category/delete", {"id": cat}, headers=adm)[1])["moved"], 1)
        self.assertEqual(self.call("/admin/app/delete", {"id": added["id"]}, headers=adm)[0], 200)
        self.assertFalse(os.path.exists(os.path.join(self.dir, "files", added["id"] + ".apk")))
        self.assertEqual(self.call("/files/" + added["id"] + "?key=k1")[0], 404)

    def test_panel_and_health(self):
        self.assertEqual(self.call("/health")[0], 200)
        code, body, _ = self.call("/")
        self.assertEqual(code, 200)
        self.assertIn("Каталог APK".encode(), body)


if __name__ == "__main__":
    unittest.main()
