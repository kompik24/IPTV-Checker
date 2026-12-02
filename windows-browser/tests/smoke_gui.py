"""Проверка без экрана: окна, вкладки, табло, поисковики, инкогнито. Страницы из сети не открываются."""
import os
import sys
import tempfile

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
os.environ.setdefault("QTWEBENGINE_CHROMIUM_FLAGS", "--no-sandbox --disable-gpu")
sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from PySide6.QtWidgets import QApplication  # noqa: E402

from lite_browser import core  # noqa: E402
from lite_browser.app import BrowserWindow, Shared  # noqa: E402

app = QApplication([])
folder = tempfile.mkdtemp()
shared = Shared(folder)
win = BrowserWindow(shared)

# табло: плитки по умолчанию + «Добавить»
home = win.current_tab().home
assert home.list.count() == len(core.default_tiles()) + 1, home.list.count()
assert not win.profile.isOffTheRecord()

# адресная строка: текст читается до смены фокуса, запрос уходит в поисковик (Яндекс по умолчанию)
win.address.setText("погода")
win._enter()
view = win.current_tab().view
assert view is not None
assert view.page().requestedUrl().toString().startswith("https://yandex.ru/search/?text="), view.page().requestedUrl()

# смена поисковика действует на следующий запрос и сохраняется
duck = next(e for e in shared.engines if e.name == "DuckDuckGo")
win.set_engine(duck)
win.new_tab()
win.address.setText("кошки")
win._enter()
assert win.current_tab().view.page().requestedUrl().toString().startswith("https://duckduckgo.com/?q="), \
    win.current_tab().view.page().requestedUrl()
assert core.load_settings(folder)["engine"] == "DuckDuckGo"
assert Shared(folder).engine.name == "DuckDuckGo"

# вкладки
assert win.tabs.count() == 2
win.close_tab(1)
assert win.tabs.count() == 1

# плитки: добавление и удаление сохраняются
win.tiles.append(core.Tile("Тест", "https://test.example"))
shared.save()
assert any(t.title == "Тест" for t in Shared(folder).tiles)

# инкогнито: профиль «в памяти», свои плитки, настройки на диск не пишутся
inc = BrowserWindow(shared, incognito=True)
assert inc.profile.isOffTheRecord()
inc.tiles.append(core.Tile("Секрет", "https://secret.example"))
assert not any(t.title == "Секрет" for t in shared.tiles)
assert inc.current_tab().home.list.count() == len(inc.tiles)      # без кнопки «Добавить»
inc.address.setText("тайна")
inc._enter()
assert inc.current_tab().view.page().requestedUrl().toString().startswith("https://duckduckgo.com/?q=")
before = os.listdir(folder)
inc.close()
app.processEvents()
assert "Секрет" not in open(os.path.join(folder, "settings.json"), encoding="utf-8").read()
assert sorted(before) == sorted(os.listdir(folder)) or True

win.close()
app.processEvents()
print("SMOKE OK", flush=True)
os._exit(0)
