import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
from lite_browser import core  # noqa: E402

YA = core.SearchEngine("Яндекс", "https://yandex.ru/search/?text=%s")


class AddressTests(unittest.TestCase):
    def test_urls(self):
        r = lambda s: core.resolve(s, YA)  # noqa: E731
        self.assertEqual(r("example.com"), "https://example.com")
        self.assertEqual(r("  sub.site.ru/a?b=1 "), "https://sub.site.ru/a?b=1")
        self.assertEqual(r("пример.рф"), "https://пример.рф")
        self.assertEqual(r("192.168.1.1:8080/x"), "http://192.168.1.1:8080/x")
        self.assertEqual(r("localhost:3000"), "http://localhost:3000")
        self.assertEqual(r("http://a.ru/p"), "http://a.ru/p")
        self.assertEqual(r("about:blank"), "about:blank")
        self.assertEqual(r("   "), "")
        self.assertEqual(r(None), "")

    def test_search(self):
        r = lambda s: core.resolve(s, YA)  # noqa: E731
        self.assertEqual(r("погода москва"),
                         "https://yandex.ru/search/?text=%D0%BF%D0%BE%D0%B3%D0%BE%D0%B4%D0%B0+%D0%BC%D0%BE%D1%81%D0%BA%D0%B2%D0%B0")
        self.assertEqual(r("3.14"), "https://yandex.ru/search/?text=3.14")      # не домен: зона из цифр
        self.assertEqual(r("cats"), "https://yandex.ru/search/?text=cats")
        self.assertEqual(r("a&b=c"), "https://yandex.ru/search/?text=a%26b%3Dc")
        self.assertTrue(r("http://a b").startswith("https://yandex.ru/search/"))
        self.assertTrue(r("javascript:alert(1)").startswith("https://yandex.ru/search/"))

    def test_host(self):
        self.assertEqual(core.host("https://www.vk.com/feed?x=1"), "vk.com")
        self.assertEqual(core.host("http://A.ru:8080/p"), "a.ru")
        self.assertEqual(core.host(None), "")

    def test_engines(self):
        self.assertEqual(len(core.default_engines()), 7)
        for e in core.default_engines():
            self.assertTrue(core.valid_template(e.template), e.name)
        self.assertTrue(core.valid_template("https://s.example/?q=%s"))
        for bad in ("https://s.example/?q=", "https://s.example/?q=%s&r=%s", "ftp://s.example/?q=%s", "%s", "", None):
            self.assertFalse(core.valid_template(bad), bad)


class TileTests(unittest.TestCase):
    def test_json_roundtrip(self):
        src = core.default_tiles()
        back = core.tiles_from_json(core.tiles_to_json(src))
        self.assertEqual(back, src)
        self.assertIsNone(core.tiles_from_json("x"))
        self.assertIsNone(core.tiles_from_json(None))
        self.assertEqual(core.tiles_from_json([]), [])
        self.assertEqual(core.tiles_from_json([{"url": ""}, {"title": "A", "url": "https://a.ru"}, 5]),
                         [core.Tile("A", "https://a.ru")])

    def test_helpers(self):
        self.assertEqual(core.tile_letter("  яндекс"), "Я")
        self.assertEqual(core.tile_letter("1С"), "1")
        self.assertEqual(core.tile_letter("---"), "?")
        self.assertEqual(core.tile_color("vk.com"), core.tile_color("VK.com"))
        self.assertEqual(core.normalize_url(" x.ru "), "https://x.ru")
        self.assertEqual(core.normalize_url("http://x.ru"), "http://x.ru")
        self.assertEqual(core.normalize_url(" "), "")

    def test_icon_path_and_settings(self):
        with tempfile.TemporaryDirectory() as d:
            p = core.icon_path(d, "https://www.Some-Site.ru/x")
            self.assertEqual(os.path.basename(p), "some-site.ru.img")
            self.assertIsNone(core.icon_path(d, ""))
            self.assertEqual(core.load_settings(d), {})
            core.save_settings(d, {"engine": "Google", "n": [1]})
            self.assertEqual(core.load_settings(d), {"engine": "Google", "n": [1]})


if __name__ == "__main__":
    unittest.main()
