"""Проверка без экрана: окно создаётся, плейлист и телепрограмма попадают в список."""
import os
import sys
import tempfile
from datetime import datetime

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from PySide6.QtWidgets import QApplication  # noqa: E402

from iptv_lite import core  # noqa: E402
from iptv_lite.app import STYLE, MainWindow  # noqa: E402

app = QApplication([])
app.setStyleSheet(STYLE)
with tempfile.TemporaryDirectory() as d:
    w = MainWindow(folder=d, autoload=False)
    w._on_playlist('#EXTM3U\n#EXTINF:-1 tvg-id="a" group-title="Кино",Один\nhttp://127.0.0.1:9/1\n'
                   '#EXTINF:-1 group-title="Спорт",Два\nhttp://127.0.0.1:9/2\n', "тест")
    assert w.list.count() == 2, w.list.count()
    w.query = "два"
    w.refilter()
    assert w.list.count() == 1
    w.query = ""
    w.group = "Кино"
    w.refilter()
    assert w.list.count() == 1 and w.shown[0].name == "Один"
    now = datetime.now().astimezone()
    xml = ("<tv><programme start='%s' stop='%s' channel='a'><title>Передача</title></programme></tv>" % (
        (now.replace(hour=0, minute=0, second=0)).strftime("%Y%m%d%H%M%S %z"),
        (now.replace(hour=0, minute=0, second=0).replace(year=now.year + 1)).strftime("%Y%m%d%H%M%S %z")))
    w._on_epg(core.parse_xmltv(xml.encode(), now))
    assert "Передача" in w.list.item(0).text(), w.list.item(0).text()
    w.favs.add(w.shown[0].url)
    w._save()
    assert core.load_settings(d)["fav"]
    w.volume.setValue(40)
    assert abs(w.audio.volume() - 0.4) < 0.01
    w.change_volume(-100)
    assert w.volume.value() == 0
    w.change_volume(5)
    w.toggle_mute()
    assert w.audio.isMuted() and core.load_settings(d)["muted"] is True
    w.toggle_mute()
    assert not w.audio.isMuted() and core.load_settings(d)["volume"] == 5
    w.close()
print("SMOKE OK")
