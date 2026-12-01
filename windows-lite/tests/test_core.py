import gzip
import os
import sys
import tempfile
import unittest
from datetime import timedelta

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
from iptv_lite import core  # noqa: E402

NOW = core.parse_xmltv_time("20261201120000 +0300")
XML = ("<?xml version='1.0' encoding='UTF-8'?><tv>"
       "<channel id='first.ru'><display-name>Первый канал</display-name></channel>"
       "<channel id='x2'><display-name>Матч ТВ HD</display-name></channel>"
       "<programme start='20261201110000 +0300' stop='20261201130000 +0300' channel='first.ru'><title>Новости</title></programme>"
       "<programme start='20261201130000 +0300' stop='20261201140000 +0300' channel='first.ru'><title>Фильм</title></programme>"
       "<programme start='20261201110000 +0300' stop='20261201130000 +0300' channel='x2'><title>Футбол</title></programme>"
       "<programme start='20251201110000 +0300' stop='20251201130000 +0300' channel='x2'><title>Старое</title></programme>"
       "</tv>").encode("utf-8")


class ParseTests(unittest.TestCase):
    def test_playlist(self):
        text = ('﻿#EXTM3U url-tvg="http://e/x.xml.gz,http://b"\n'
                '#EXTINF:-1 tvg-id="a" group-title="Новости, Россия",Канал, Первый\n'
                '#EXTVLCOPT:http-user-agent=UA\nhttp://e/1.m3u8\n'
                '#EXTGRP:Музыка\n#EXTINF:-1,Радио\nhttps://e/r?t=1\n'
                '#EXTINF:-1,\nudp://@239.0.0.1:1234\n')
        chs = core.parse_m3u(text)
        self.assertEqual([c.name for c in chs], ["Канал, Первый", "Радио", "239.0.0.1:1234"])
        self.assertEqual(chs[0].group, "Новости, Россия")
        self.assertEqual(chs[0].tvg_id, "a")
        self.assertEqual(chs[0].user_agent, "UA")
        self.assertEqual(chs[1].group, "Музыка")
        self.assertEqual(core.epg_url_from_header(text), "http://e/x.xml.gz")
        self.assertIsNone(core.epg_url_from_header("#EXTM3U\n"))

    def test_decode_cp1251(self):
        self.assertEqual(core.decode_bytes("Привет".encode("cp1251")), "Привет")
        self.assertEqual(core.decode_bytes(b"\xef\xbb\xbfabc"), "abc")


class EpgTests(unittest.TestCase):
    def test_time(self):
        self.assertEqual(core.parse_xmltv_time("20261201090000 +0000"), NOW)
        self.assertEqual(core.parse_xmltv_time("20261201090000"), NOW)
        self.assertEqual(core.parse_xmltv_time("20261201120000 +03:00"), NOW)
        self.assertIsNone(core.parse_xmltv_time("bad"))

    def test_match_by_id_and_name(self):
        epg = core.parse_xmltv(XML, NOW)
        a = core.Channel("Любое", "http://a", tvg_id="First.RU")
        self.assertEqual(epg.current(a, NOW).title, "Новости")
        self.assertEqual(epg.next(a, NOW).title, "Фильм")
        b = core.Channel("Матч ТВ HD", "http://b")
        self.assertEqual(epg.current(b, NOW).title, "Футбол")
        self.assertIsNone(epg.next(b, NOW))
        self.assertIsNone(epg.current(core.Channel("Нет", "http://c"), NOW))
        self.assertIsNone(epg.current(a, NOW + timedelta(days=3)))

    def test_gzip(self):
        epg = core.parse_xmltv(gzip.compress(XML), NOW)
        self.assertEqual(epg.current(core.Channel("Первый канал", "http://a"), NOW).title, "Новости")

    def test_settings_roundtrip(self):
        with tempfile.TemporaryDirectory() as d:
            self.assertEqual(core.load_settings(d), {})
            core.save_settings(d, {"last": "http://x", "n": 1})
            self.assertEqual(core.load_settings(d), {"last": "http://x", "n": 1})


if __name__ == "__main__":
    unittest.main()
