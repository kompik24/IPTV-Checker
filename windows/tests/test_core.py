import http.server
import os
import subprocess
import sys
import tempfile
import threading
import time
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
from iptv_checker import core  # noqa: E402

TOOLS = core.locate_tools()
HAVE_FFMPEG = bool(TOOLS.ffprobe and TOOLS.ffmpeg)

PLAYLIST = '''﻿#EXTM3U
#EXTINF:-1 tvg-id="a" group-title="Новости, Россия" tvg-logo="x.png",Канал, Первый
#EXTVLCOPT:http-user-agent=TestAgent/1.0
#EXTVLCOPT:http-referrer=http://ref.example/
http://example.com/1.m3u8

#EXTINF:-1 group-title="Кино",Второй
rtsp://example.com/2
#EXTINF:-1,
udp://@239.0.0.1:1234
http://example.com/same.ts
http://example.com/same.ts
'''


class ParseTests(unittest.TestCase):
    def test_parse(self):
        ch = core.parse_m3u(PLAYLIST)
        self.assertEqual(len(ch), 5)
        self.assertEqual(ch[0].name, "Канал, Первый")          # запятая в названии
        self.assertEqual(ch[0].group, "Новости, Россия")        # запятая в группе
        self.assertEqual(ch[0].http_options(),
                         {"user_agent": "TestAgent/1.0", "referer": "http://ref.example/"})
        self.assertEqual(ch[1].url, "rtsp://example.com/2")     # rtsp сохраняется
        self.assertEqual(ch[2].url, "udp://@239.0.0.1:1234")    # udp сохраняется
        self.assertEqual(ch[2].name, "239.0.0.1:1234")                    # имя из адреса
        self.assertEqual(ch[3].url, ch[4].url)
        self.assertNotEqual(ch[3].id, ch[4].id)                 # дубликаты различимы

    def test_export_roundtrip(self):
        ch = core.parse_m3u(PLAYLIST)
        with tempfile.TemporaryDirectory() as d:
            p = os.path.join(d, "o.m3u")
            self.assertEqual(core.export_m3u(ch[:2], p), 2)
            again = core.parse_m3u(core.load_playlist(p))
            self.assertEqual([c.url for c in again], [c.url for c in ch[:2]])
            self.assertEqual(again[0].http_options(), ch[0].http_options())

    def test_probe_json(self):
        info = core.parse_probe_json({
            "streams": [
                {"codec_type": "video", "codec_name": "h264", "width": 1920, "height": 1080,
                 "avg_frame_rate": "25/1"},
                {"codec_type": "audio", "codec_name": "aac"}],
            "format": {"bit_rate": "4500000"}})
        self.assertEqual((info.resolution, info.quality, info.video_codec, info.audio_codec, info.fps),
                         ("1920×1080", "FHD", "H.264", "AAC", 25.0))
        self.assertEqual(info.bitrate_text, "4.5 Мбит/с")
        self.assertEqual(core.quality_tag(576), "SD")
        self.assertEqual(core.quality_tag(2160), "4K")

    def test_matches(self):
        c = core.Channel(0, "Первый канал", "http://a", "Новости")
        r = core.Result(core.WORKING, info=core.StreamInfo(width=1280, height=720))
        self.assertTrue(core.matches(c, r, "Рабочие", 720, "перв", "Новости"))
        self.assertFalse(core.matches(c, r, "Рабочие", 1080, "", ""))
        self.assertFalse(core.matches(c, r, "Не работают", 0, "", ""))
        self.assertTrue(core.matches(c, None, "Не проверены", 0, "", ""))
        self.assertFalse(core.matches(c, None, "Рабочие", 0, "", ""))
        self.assertFalse(core.matches(c, r, "Все", 0, "", "Кино"))

    def test_error_text(self):
        self.assertTrue(core._is_timeout("1/x: Error number -138 occurred"))
        self.assertTrue(core._is_timeout("Connection timed out"))
        self.assertFalse(core._is_timeout("Connection refused"))
        self.assertEqual(core._short_error("[tcp @ 0x1] Connection failed\nhttp://127.0.0.1:1/x: Connection refused"),
                         "Connection refused")
        self.assertEqual(core._short_error("Server returned 404 Not Found"), "HTTP 404")

    def test_mask(self):
        self.assertEqual(core.mask_url("http://u:secret@h/x?token=abc&a=1"), "http://u:***@h/x?token=***&a=1")


class _Handler(http.server.BaseHTTPRequestHandler):
    files = {}

    def log_message(self, *a):
        pass

    def do_GET(self):
        if self.path in self.files:
            with open(self.files[self.path], "rb") as fh:
                data = fh.read()
            self.send_response(200)
            self.send_header("Content-Type", "application/vnd.apple.mpegurl" if self.path.endswith(".m3u8") else "video/mp2t")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
        elif self.path == "/html":
            body = b"<html><body>not a stream</body></html>"
            self.send_response(200)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        elif self.path == "/slow":
            time.sleep(30)
        else:
            self.send_response(404)
            self.send_header("Content-Length", "0")
            self.end_headers()


@unittest.skipUnless(HAVE_FFMPEG, "нужны ffmpeg и ffprobe")
class ProbeTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        video = os.path.join(cls.tmp.name, "v.ts")
        audio = os.path.join(cls.tmp.name, "a.ts")
        subprocess.run([TOOLS.ffmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc=size=640x360:rate=25",
                        "-f", "lavfi", "-i", "sine=frequency=440", "-t", "3", "-c:v", "libx264", "-c:a", "aac",
                        "-f", "mpegts", video], check=True)
        subprocess.run([TOOLS.ffmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", "sine=frequency=440",
                        "-t", "2", "-c:a", "aac", "-f", "mpegts", audio], check=True)
        _Handler.files = {"/ok.ts": video, "/audio.ts": audio}
        cls.srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), _Handler)
        cls.srv.daemon_threads = True
        cls.base = f"http://127.0.0.1:{cls.srv.server_address[1]}"
        threading.Thread(target=cls.srv.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.srv.shutdown()
        cls.tmp.cleanup()

    def probe(self, path, **kw):
        ch = core.Channel(0, "t", self.base + path)
        return core.probe_channel(ch, TOOLS, core.Runner(), timeout=kw.pop("timeout", 8), **kw)

    def test_working(self):
        r = self.probe("/ok.ts")
        self.assertEqual(r.status, core.WORKING, r.detail)
        self.assertEqual((r.info.width, r.info.height), (640, 360))
        self.assertEqual(r.info.video_codec, "H.264")
        self.assertEqual(r.info.audio_codec, "AAC")
        self.assertEqual(r.info.quality, "SD")
        self.assertAlmostEqual(r.info.fps, 25.0, delta=0.5)
        self.assertGreater(r.info.bitrate, 0)

    def test_audio_only(self):
        r = self.probe("/audio.ts")
        self.assertEqual(r.status, core.WORKING, r.detail)
        self.assertFalse(r.info.has_video)
        self.assertEqual(r.detail, "только аудио")

    def test_deep(self):
        r = self.probe("/ok.ts", deep_seconds=2)
        self.assertEqual(r.status, core.WORKING, r.detail)

    def test_404(self):
        r = self.probe("/missing")
        self.assertEqual(r.status, core.FAILED)
        self.assertIn("404", r.detail)

    def test_html(self):
        r = self.probe("/html")
        self.assertEqual(r.status, core.FAILED)

    def test_timeout(self):
        t0 = time.monotonic()
        r = self.probe("/slow", timeout=2)
        self.assertEqual(r.status, core.TIMEOUT)
        self.assertLess(time.monotonic() - t0, 10)

    def test_refused(self):
        ch = core.Channel(0, "t", "http://127.0.0.1:1/x")
        r = core.probe_channel(ch, TOOLS, core.Runner(), timeout=5)
        # Linux сразу отвечает «Connection refused», Windows — тайм-аутом соединения.
        self.assertIn(r.status, (core.FAILED, core.TIMEOUT))
        self.assertTrue(r.detail)

    def test_scanner_and_fast_stop(self):
        chans = [core.Channel(i, f"c{i}", self.base + ("/ok.ts" if i % 2 == 0 else "/missing")) for i in range(8)]
        results, done = {}, threading.Event()
        sc = core.Scanner(TOOLS, workers=4, timeout=8, on_result=lambda c, r: results.__setitem__(c.id, r.status),
                          on_done=lambda stopped: done.set())
        sc.start(chans)
        self.assertTrue(done.wait(60))
        self.assertEqual([results[i] for i in range(8)], [core.WORKING, core.FAILED] * 4)

        # остановка при зависших каналах должна быть мгновенной
        slow = [core.Channel(i, "s", self.base + "/slow") for i in range(6)]
        stopped_flag = []
        done2 = threading.Event()
        sc2 = core.Scanner(TOOLS, workers=6, timeout=20, on_done=lambda s: (stopped_flag.append(s), done2.set()))
        sc2.start(slow)
        time.sleep(1.5)
        t0 = time.monotonic()
        sc2.stop()
        self.assertTrue(done2.wait(5), "сканер не остановился")
        self.assertLess(time.monotonic() - t0, 3)
        self.assertEqual(stopped_flag, [True])

    def test_csv(self):
        ch = core.Channel(0, "Тест", "http://u:p@h/x?token=zzz", "Гр")
        r = self.probe("/ok.ts")
        with tempfile.TemporaryDirectory() as d:
            p = os.path.join(d, "r.csv")
            self.assertEqual(core.export_csv([(ch, r), (core.Channel(1, "N", "http://n"), None)], p), 2)
            with open(p, encoding="utf-8-sig") as fh:
                text = fh.read()
            self.assertIn("640×360", text)
            self.assertIn("token=***", text)
            self.assertNotIn("zzz", text)


if __name__ == "__main__":
    unittest.main()
