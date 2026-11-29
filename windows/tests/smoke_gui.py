"""Дымовой тест интерфейса без экрана: QT_QPA_PLATFORM=offscreen python tests/smoke_gui.py"""
import os
import subprocess
import sys
import tempfile
import threading
import time
import http.server

sys.stdout.reconfigure(encoding="utf-8", errors="replace")
sys.stderr.reconfigure(encoding="utf-8", errors="replace")
os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, ".."))
sys.path.insert(0, HERE)

from PySide6.QtCore import Qt  # noqa: E402
from PySide6.QtWidgets import QApplication  # noqa: E402

import test_core  # noqa: E402
from iptv_checker import app as gui, core  # noqa: E402

qt = QApplication([])
gui.apply_dark_theme(qt)
win = gui.MainWindow()
win.settings.clear()
win.show()


def pump(seconds=0.0, until=None, limit=90.0):
    end = time.monotonic() + (limit if until else seconds)
    while time.monotonic() < end:
        qt.processEvents()
        if until and until():
            return True
        time.sleep(0.01)
    return not until


def check(cond, msg):
    if not cond:
        raise AssertionError(msg)
    print("ok:", msg)


# --- 1. модель, фильтры, сортировка на синтетических данных
chs = core.parse_m3u(test_core.PLAYLIST)
win.set_channels(chs, "test.m3u")
check(win.model.rowCount() == 5, "плейлист загружен")
check(win.f_group.count() == 3, "список групп заполнен")
win.model.set_result(0, core.Result(core.WORKING, "", core.StreamInfo(1920, 1080, 4_500_000, "H.264", "AAC", 25.0), 120))
win.model.set_result(1, core.Result(core.FAILED, "HTTP 404", None, 30))
win.model.set_result(2, core.Result(core.TIMEOUT, "нет ответа", None, 10000))
for row in range(win.model.rowCount()):
    for col in range(len(gui.COLUMNS)):
        for role in (Qt.DisplayRole, Qt.ForegroundRole, Qt.ToolTipRole, gui.SORT_ROLE):
            win.model.index(row, col).data(role)
check(win.model.index(0, gui.COL_BITRATE).data() == "4.5 Мбит/с", "битрейт в таблице")
check(win.model.index(0, gui.COL_QUALITY).data() == "FHD", "качество в таблице")
for i, name in enumerate(core.STATUS_FILTERS):
    win.f_status.setCurrentIndex(i)
    n = win.proxy.rowCount()
    expected = {"Все": 5, "Рабочие": 1, "Не работают": 1, "Неясно": 1, "Не проверены": 2}[name]
    check(n == expected, f"фильтр «{name}» -> {n}")
win.f_status.setCurrentIndex(0)
win.f_quality.setCurrentIndex(2)
check(win.proxy.rowCount() == 1, "фильтр качества FHD")
win.f_quality.setCurrentIndex(0)
win.f_search.setText("кино")
check(win.proxy.rowCount() == 1, "поиск")
win.f_search.setText("")
for col in range(len(gui.COLUMNS)):
    win.table.sortByColumn(col, Qt.AscendingOrder)
    win.table.sortByColumn(col, Qt.DescendingOrder)
win.table.sortByColumn(0, Qt.AscendingOrder)
win.table.selectAll()
check(len(win._selected_channels()) == 5, "выделение")
win.copy_urls()
with tempfile.TemporaryDirectory() as d:
    p = os.path.join(d, "r.csv")
    rows = [(win.model.channels[win.proxy.mapToSource(win.proxy.index(i, 0)).row()], None) for i in range(win.proxy.rowCount())]
    check(core.export_csv(rows, p) == 5, "экспорт CSV")

# --- 2. настоящая проверка через интерфейс (нужен ffmpeg)
if test_core.HAVE_FFMPEG:
    test_core.ProbeTests.setUpClass()
    base = test_core.ProbeTests.base
    text = "#EXTM3U\n" + "".join(
        f"#EXTINF:-1 group-title=\"G{i % 2}\",Канал {i}\n{base}{'/ok.ts' if i % 2 == 0 else '/missing'}\n" for i in range(10))
    win.set_channels(core.parse_m3u(text), "live.m3u")
    win.workers.setValue(5)
    win.timeout.setValue(8)
    win.start_scan(None)
    check(pump(until=lambda: win.scanner is None), "проверка завершилась")
    check(win.counts[core.WORKING] == 5 and win.counts[core.FAILED] == 5, f"итоги: {win.counts}")
    check(win.progress.value() == 10, "прогресс 100%")
    win.f_status.setCurrentIndex(1)
    check(win.proxy.rowCount() == 5, "в таблице только рабочие")
    win.f_status.setCurrentIndex(0)

    # перепроверка выбранных
    win.table.selectRow(0)
    win.start_scan(win._selected_channels())
    check(pump(until=lambda: win.scanner is None), "перепроверка завершилась")
    check(win.done == 10 and win.counts[core.WORKING] + win.counts[core.FAILED] == 10, f"счётчики после перепроверки: {win.counts}, done={win.done}")

    # --- 3. встроенный плеер: TS по http, переход по рабочим, HLS
    win.f_status.setCurrentIndex(0)
    win.table.sortByColumn(0, Qt.AscendingOrder)
    win.table.selectRow(0)
    win.watch_selected()
    check(win.player.isVisible(), "панель плеера открыта")
    pump(until=lambda: win.player.player.position() > 500 or win.player._error, limit=45)
    check(not win.player._error, "плеер без ошибок: " + win.player.status.text())
    check(win.player.player.position() > 500, f"видео идёт: {win.player.player.position()} мс")
    first = win._playing_id
    win._step(1)
    check(win._playing_id != first and win.model.results[win._playing_id].status == core.WORKING,
          "«Далее» выбирает следующий рабочий канал")
    win._step(-1)
    check(win._playing_id == first, "«Назад» возвращает к предыдущему")
    hls_dir = tempfile.mkdtemp()
    subprocess.run([test_core.TOOLS.ffmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc=size=320x240:rate=25",
                    "-f", "lavfi", "-i", "sine=frequency=440", "-t", "6", "-c:v", "libx264", "-g", "25",
                    "-c:a", "aac", "-f", "hls", "-hls_time", "2", "-hls_playlist_type", "vod",
                    "-hls_segment_filename", os.path.join(hls_dir, "seg%d.ts"), os.path.join(hls_dir, "index.m3u8")],
                   check=True)
    for fn in os.listdir(hls_dir):
        test_core._Handler.files["/hls/" + fn] = os.path.join(hls_dir, fn)
    win.player.play("HLS", base + "/hls/index.m3u8")
    pump(until=lambda: win.player.player.position() > 500 or win.player._error, limit=45)
    check(not win.player._error, "HLS без ошибок: " + win.player.status.text())
    check(win.player.player.position() > 500, f"HLS идёт: {win.player.player.position()} мс")
    win.player.close_panel()
    check(not win.player.isVisible() and win._playing_id == -1, "плеер закрывается")

    # остановка на зависших каналах
    slow = "#EXTM3U\n" + "".join(f"#EXTINF:-1,S{i}\n{base}/slow\n" for i in range(8))
    win.set_channels(core.parse_m3u(slow), "slow.m3u")
    win.workers.setValue(8)
    win.timeout.setValue(30)
    win.start_scan(None)
    pump(1.5)
    t0 = time.monotonic()
    win.stop_scan()
    check(pump(until=lambda: win.scanner is None, limit=8), "остановка сработала")
    check(time.monotonic() - t0 < 4, "остановка быстрая")
    test_core.ProbeTests.tearDownClass()
else:
    print("ffmpeg не найден — живая проверка пропущена")

win.close()
print("SMOKE OK")
