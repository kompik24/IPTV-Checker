"""Lite Browser для Windows: вкладки, инкогнито, табло с крупными значками, выбор поисковика (Qt WebEngine)."""
from __future__ import annotations

import os
import sys
import threading
from typing import List, Optional, Set

from PySide6.QtCore import QCoreApplication, QObject, QRectF, QSize, Qt, QTimer, QUrl, Signal
from PySide6.QtGui import (QAction, QActionGroup, QColor, QCursor, QFont, QIcon, QKeySequence, QPainter,
                           QPainterPath, QPixmap, QShortcut)
from PySide6.QtWebEngineCore import QWebEnginePage, QWebEngineProfile, QWebEngineSettings
from PySide6.QtWebEngineWidgets import QWebEngineView
from PySide6.QtWidgets import (QApplication, QFileDialog, QHBoxLayout, QInputDialog, QLabel, QListWidget,
                               QListWidgetItem, QMainWindow, QMenu, QMessageBox, QProgressBar, QPushButton,
                               QStackedWidget, QTabWidget, QToolButton, QVBoxLayout, QWidget, QLineEdit)

from . import core

QCoreApplication.setAttribute(Qt.AA_ShareOpenGLContexts)

ICON = 96


def style(incognito: bool) -> str:
    bg = "#241A33" if incognito else "#111318"
    acc = "#B388FF" if incognito else "#FF8A24"
    return f"""
    QWidget {{ background:{bg}; color:#e6e9ee; font-size:13px; }}
    QLineEdit {{ background:#1b1f27; border:1px solid #2a2f3a; border-radius:16px; padding:6px 14px;
                 selection-background-color:{acc}; selection-color:#111318; }}
    QLineEdit:focus {{ border:1px solid {acc}; }}
    QToolButton, QPushButton {{ background:#2a2f3a; border:1px solid #2a2f3a; border-radius:8px; padding:6px 10px; font-size:15px; }}
    QToolButton:hover, QPushButton:hover {{ background:#3a4150; }}
    QToolButton:pressed, QPushButton:pressed {{ background:{acc}; color:#111318; }}
    QToolButton:disabled {{ color:#5a6270; }}
    QTabBar::tab {{ background:#1b1f27; padding:8px 14px; border-top-left-radius:8px; border-top-right-radius:8px;
                    margin-right:2px; max-width:200px; }}
    QTabBar::tab:selected {{ background:{bg}; border-bottom:2px solid {acc}; }}
    QTabWidget::pane {{ border:none; }}
    QProgressBar {{ border:none; background:transparent; }}
    QProgressBar::chunk {{ background:{acc}; }}
    QListWidget {{ border:none; outline:none; }}
    QListWidget::item {{ padding:6px; border-radius:12px; }}
    QListWidget::item:hover, QListWidget::item:selected {{ background:#2a2f3a; color:#e6e9ee; }}
    QMenu {{ background:#1b1f27; border:1px solid #2a2f3a; }}
    QMenu::item {{ padding:7px 22px; }}
    QMenu::item:selected {{ background:{acc}; color:#111318; }}
    """


class Bus(QObject):
    """Передаёт результаты фоновых потоков в главный поток Qt."""
    icon_ready = Signal(str)


class Shared:
    """Состояние, общее для всех обычных окон: настройки, поисковик, табло, постоянный профиль."""

    def __init__(self, folder: str) -> None:
        self.folder = folder
        self.icons = os.path.join(folder, "icons")
        os.makedirs(self.icons, exist_ok=True)
        self.settings = core.load_settings(folder)
        self.engines = core.default_engines()
        custom = self.settings.get("engine_custom")
        if isinstance(custom, dict) and core.valid_template(custom.get("template")):
            self.engines.append(core.SearchEngine(str(custom.get("name") or "Своя"), custom["template"]))
        name = self.settings.get("engine")
        self.engine = next((e for e in self.engines if e.name == name), self.engines[0])
        self.tiles: List[core.Tile] = core.tiles_from_json(self.settings.get("tiles")) or core.default_tiles()
        self.bus = Bus()
        self.windows: Set[QMainWindow] = set()
        self._profile: Optional[QWebEngineProfile] = None
        self._tried: Set[str] = set()

    def save(self) -> None:
        self.settings["engine"] = self.engine.name
        self.settings["tiles"] = core.tiles_to_json(self.tiles)
        core.save_settings(self.folder, self.settings)

    def profile(self) -> QWebEngineProfile:
        if self._profile is None:
            p = QWebEngineProfile("LiteBrowser")
            p.setPersistentStoragePath(os.path.join(self.folder, "profile"))
            p.setCachePath(os.path.join(self.folder, "cache"))
            p.setPersistentCookiesPolicy(QWebEngineProfile.PersistentCookiesPolicy.AllowPersistentCookies)
            p.downloadRequested.connect(lambda item: handle_download(item, QApplication.activeWindow()))
            self._profile = p
        return self._profile

    def fetch_missing_icons(self, tiles: List[core.Tile]) -> None:
        for t in tiles:
            h = core.host(t.url)
            path = core.icon_path(self.icons, t.url)
            if not h or not path or os.path.exists(path) or h in self._tried:
                continue
            self._tried.add(h)

            def work(tile=t) -> None:
                got = core.fetch_icon(self.icons, tile.url)
                if got:
                    try:
                        self.bus.icon_ready.emit(got)
                    except RuntimeError:
                        pass     # программа уже закрывается

            threading.Thread(target=work, daemon=True).start()


def handle_download(item, parent) -> None:
    from PySide6.QtCore import QStandardPaths
    folder = QStandardPaths.writableLocation(QStandardPaths.DownloadLocation) or os.path.expanduser("~")
    suggested = os.path.join(folder, item.downloadFileName() or "download")
    path, _ = QFileDialog.getSaveFileName(parent, "Сохранить файл", suggested)
    if not path:
        item.cancel()
        return
    item.setDownloadDirectory(os.path.dirname(path))
    item.setDownloadFileName(os.path.basename(path))
    item.accept()
    if isinstance(parent, QMainWindow):
        parent.statusBar().showMessage(f"Загрузка: {os.path.basename(path)}", 5000)

        def done() -> None:
            if item.isFinished():
                try:
                    parent.statusBar().showMessage(f"Скачано: {path}", 8000)
                except RuntimeError:
                    pass  # окно уже закрыто

        item.isFinishedChanged.connect(done)


def make_icon(tile: Optional[core.Tile], icons_dir: str) -> QIcon:
    """Крупный значок плитки: значок сайта на белом или цветная плитка с буквой. tile=None — кнопка «+»."""
    pm = QPixmap(ICON, ICON)
    pm.fill(Qt.transparent)
    p = QPainter(pm)
    p.setRenderHint(QPainter.Antialiasing)
    p.setRenderHint(QPainter.SmoothPixmapTransform)
    path = QPainterPath()
    path.addRoundedRect(QRectF(0, 0, ICON, ICON), 22, 22)
    site = None
    if tile is not None:
        ip = core.icon_path(icons_dir, tile.url)
        if ip and os.path.exists(ip):
            img = QPixmap(ip)
            site = img if not img.isNull() and img.width() >= 16 else None
    if tile is None:
        p.fillPath(path, QColor("#1b1f27"))
        p.setPen(QColor("#8a94a3"))
        font = QFont()
        font.setPixelSize(52)
        p.setFont(font)
        p.drawText(QRectF(0, 0, ICON, ICON), Qt.AlignCenter, "+")
    elif site is not None:
        p.fillPath(path, QColor("white"))
        scaled = site.scaled(ICON - 24, ICON - 24, Qt.KeepAspectRatio, Qt.SmoothTransformation)
        p.drawPixmap((ICON - scaled.width()) // 2, (ICON - scaled.height()) // 2, scaled)
    else:
        p.fillPath(path, QColor(core.tile_color(core.host(tile.url))))
        p.setPen(QColor("white"))
        font = QFont()
        font.setPixelSize(48)
        font.setBold(True)
        p.setFont(font)
        p.drawText(QRectF(0, 0, ICON, ICON), Qt.AlignCenter, core.tile_letter(tile.title))
    p.end()
    return QIcon(pm)


class AddressEdit(QLineEdit):
    def focusInEvent(self, e) -> None:  # noqa: N802 — при входе выделяем весь адрес
        super().focusInEvent(e)
        QTimer.singleShot(0, self.selectAll)


class HomePage(QWidget):
    """Табло: поисковик и крупные плитки сайтов."""

    def __init__(self, win: "BrowserWindow") -> None:
        super().__init__()
        self.win = win
        lay = QVBoxLayout(self)
        lay.setContentsMargins(24, 20, 24, 12)
        title = QLabel("Режим инкогнито" if win.incognito else "Lite Browser")
        title.setAlignment(Qt.AlignCenter)
        title.setStyleSheet("font-size:26px;font-weight:700;")
        lay.addWidget(title)
        if win.incognito:
            note = QLabel("История, куки и данные сайтов не сохраняются и удаляются при закрытии окна.\n"
                          "Скачанные файлы остаются на компьютере.")
            note.setAlignment(Qt.AlignCenter)
            note.setStyleSheet("color:#8a94a3;")
            lay.addWidget(note)
        self.engine_btn = QPushButton()
        self.engine_btn.clicked.connect(win.show_engine_menu)
        row = QHBoxLayout()
        row.addStretch(1)
        row.addWidget(self.engine_btn)
        row.addStretch(1)
        lay.addLayout(row)
        self.list = QListWidget()
        self.list.setViewMode(QListWidget.IconMode)
        self.list.setIconSize(QSize(ICON, ICON))
        self.list.setGridSize(QSize(150, 146))
        self.list.setSpacing(8)
        self.list.setMovement(QListWidget.Static)
        self.list.setResizeMode(QListWidget.Adjust)
        self.list.setUniformItemSizes(True)
        self.list.setWordWrap(True)
        self.list.setHorizontalScrollBarPolicy(Qt.ScrollBarAlwaysOff)
        self.list.itemClicked.connect(self._clicked)
        self.list.setContextMenuPolicy(Qt.CustomContextMenu)
        self.list.customContextMenuRequested.connect(self._menu)
        lay.addWidget(self.list, 1)
        self.refresh()

    def refresh(self) -> None:
        self.engine_btn.setText(f"Поиск: {self.win.engine.name}  ▾")
        self.list.clear()
        for i, t in enumerate(self.win.tiles):
            item = QListWidgetItem(make_icon(t, self.win.shared.icons), t.title)
            item.setData(Qt.UserRole, i)
            item.setTextAlignment(Qt.AlignHCenter | Qt.AlignTop)
            item.setToolTip(t.url)
            self.list.addItem(item)
        if not self.win.incognito:
            item = QListWidgetItem(make_icon(None, self.win.shared.icons), "Добавить")
            item.setData(Qt.UserRole, -1)
            item.setTextAlignment(Qt.AlignHCenter | Qt.AlignTop)
            self.list.addItem(item)

    def _clicked(self, item: QListWidgetItem) -> None:
        i = item.data(Qt.UserRole)
        if i == -1:
            self.win.edit_tile(-1)
        elif 0 <= i < len(self.win.tiles):
            self.win.load(self.win.tiles[i].url)

    def _menu(self, pos) -> None:
        item = self.list.itemAt(pos)
        if item is None or self.win.incognito or item.data(Qt.UserRole) < 0:
            return
        i = item.data(Qt.UserRole)
        m = QMenu(self)
        a_edit, a_del = m.addAction("Изменить…"), m.addAction("Удалить")
        chosen = m.exec(self.list.mapToGlobal(pos))
        if chosen is a_edit:
            self.win.edit_tile(i)
        elif chosen is a_del:
            del self.win.tiles[i]
            self.win.shared.save()
            self.win.refresh_homes()


class TabPage(QWebEnginePage):
    def __init__(self, profile, parent, win) -> None:
        super().__init__(profile, parent)
        self.win = win

    def createWindow(self, _type):  # noqa: N802 — окна, открытые страницей, становятся вкладками
        tab = self.win.new_tab()
        tab.ensure_view()
        return tab.view.page()


class Tab(QStackedWidget):
    def __init__(self, win: "BrowserWindow") -> None:
        super().__init__()
        self.win = win
        self.home = HomePage(win)
        self.addWidget(self.home)
        self.view: Optional[QWebEngineView] = None

    def ensure_view(self) -> QWebEngineView:
        if self.view is None:
            self.view = QWebEngineView()
            self.view.setPage(TabPage(self.win.profile, self.view, self.win))
            self.addWidget(self.view)
            self.win.hook_view(self, self.view)
        self.setCurrentWidget(self.view)
        return self.view

    def show_home(self) -> None:
        self.destroy_view()
        self.setCurrentWidget(self.home)
        self.home.refresh()

    def destroy_view(self) -> None:
        if self.view is None:
            return
        view, page = self.view, self.view.page()
        self.view = None
        self.removeWidget(view)
        view.deleteLater()
        page.deleteLater()      # страницу удаляем до профиля — иначе Qt ругается при выходе


class BrowserWindow(QMainWindow):
    def __init__(self, shared: Shared, incognito: bool = False) -> None:
        super().__init__()
        self.shared = shared
        self.incognito = incognito
        self.engine = shared.engine
        self.tiles = list(shared.tiles) if incognito else shared.tiles   # у инкогнито — своя копия
        if incognito:
            self.profile = QWebEngineProfile(self)           # без имени = «в памяти», ничего не пишется на диск
            self.profile.downloadRequested.connect(lambda item: handle_download(item, self))
        else:
            self.profile = shared.profile()
        self.setAttribute(Qt.WA_DeleteOnClose)
        self.setStyleSheet(style(incognito))
        self.setWindowTitle("Инкогнито — Lite Browser" if incognito else "Lite Browser")
        self.resize(1200, 780)
        self._build()
        shared.bus.icon_ready.connect(self._icon_ready)
        shared.windows.add(self)
        self.new_tab()

    # ------------------------------------------------------------------ интерфейс
    def _tool(self, text: str, tip: str, slot) -> QToolButton:
        b = QToolButton()
        b.setText(text)
        b.setToolTip(tip)
        b.setAutoRaise(False)
        b.setFixedSize(38, 34)
        b.clicked.connect(slot)
        return b

    def _build(self) -> None:
        self.back_btn = self._tool("←", "Назад (Alt+←)", lambda: self._nav("back"))
        self.fwd_btn = self._tool("→", "Вперёд (Alt+→)", lambda: self._nav("forward"))
        self.reload_btn = self._tool("⟳", "Обновить (F5)", lambda: self._nav("reload"))
        self.home_btn = self._tool("⌂", "Табло", self.go_home)
        self.address = AddressEdit()
        self.address.setFixedHeight(34)
        self.address.returnPressed.connect(self._enter)
        self.menu_btn = self._tool("☰", "Меню", self.show_menu)
        self.chrome = QWidget()
        row = QHBoxLayout(self.chrome)
        row.setContentsMargins(8, 6, 8, 4)
        for w in (self.back_btn, self.fwd_btn, self.reload_btn, self.home_btn):
            row.addWidget(w)
        row.addWidget(self.address, 1)
        row.addWidget(self.menu_btn)

        self.progress = QProgressBar()
        self.progress.setMaximumHeight(3)
        self.progress.setTextVisible(False)
        self.progress.setRange(0, 100)
        self.progress.hide()

        self.tabs = QTabWidget()
        self.tabs.setDocumentMode(True)
        self.tabs.setTabsClosable(True)
        self.tabs.setMovable(True)
        self.tabs.tabCloseRequested.connect(self.close_tab)
        self.tabs.currentChanged.connect(lambda _i: self._refresh_chrome())
        plus = QToolButton()
        plus.setText("+")
        plus.setToolTip("Новая вкладка (Ctrl+T)")
        plus.clicked.connect(lambda: self.new_tab())
        self.tabs.setCornerWidget(plus, Qt.TopRightCorner)

        central = QWidget()
        col = QVBoxLayout(central)
        col.setContentsMargins(0, 0, 0, 0)
        col.setSpacing(0)
        col.addWidget(self.chrome)
        col.addWidget(self.progress)
        col.addWidget(self.tabs, 1)
        self.setCentralWidget(central)

        def sc(keys: str, slot) -> None:
            QShortcut(QKeySequence(keys), self).activated.connect(slot)

        sc("Ctrl+T", lambda: self.new_tab())
        sc("Ctrl+W", lambda: self.close_tab(self.tabs.currentIndex()))
        sc("Ctrl+L", lambda: (self.address.setFocus(), self.address.selectAll()))
        sc("F5", lambda: self._nav("reload"))
        sc("Alt+Left", lambda: self._nav("back"))
        sc("Alt+Right", lambda: self._nav("forward"))
        sc("Ctrl+F", self.find_in_page)
        sc("Ctrl++", lambda: self._zoom(0.1))
        sc("Ctrl+=", lambda: self._zoom(0.1))
        sc("Ctrl+-", lambda: self._zoom(-0.1))
        sc("Ctrl+0", lambda: self._zoom(0))
        sc("F11", self.toggle_fullscreen)
        if not self.incognito:
            sc("Ctrl+Shift+N", self.open_incognito)

        self._engine_menu = QMenu(self)
        self._rebuild_engine_menu()

    # --------------------------------------------------------------------- вкладки
    def current_tab(self) -> Optional[Tab]:
        w = self.tabs.currentWidget()
        return w if isinstance(w, Tab) else None

    def new_tab(self, url: Optional[str] = None) -> Tab:
        tab = Tab(self)
        i = self.tabs.addTab(tab, "Табло")
        self.tabs.setCurrentIndex(i)
        if url:
            self.load(url)
        else:
            tab.home.refresh()
            self.shared.fetch_missing_icons(self.tiles) if not self.incognito else None
        self._refresh_chrome()
        return tab

    def close_tab(self, i: int) -> None:
        if i < 0 or i >= self.tabs.count():
            return
        tab = self.tabs.widget(i)
        if self.tabs.count() == 1:
            if self.incognito:
                self.close()
            else:
                tab.show_home()
                self._refresh_chrome()
            return
        self.tabs.removeTab(i)
        tab.destroy_view()
        tab.deleteLater()

    def go_home(self) -> None:
        tab = self.current_tab()
        if tab:
            tab.show_home()
            self._refresh_chrome()

    # --------------------------------------------------------------- навигация
    def load(self, text: str) -> None:
        url = core.resolve(text, self.engine)
        if not url:
            return
        tab = self.current_tab()
        if tab is None:
            return
        view = tab.ensure_view()
        view.setUrl(QUrl(url))
        self._refresh_chrome()

    def _enter(self) -> None:
        typed = self.address.text()          # читаем до смены фокуса и перерисовки строки
        self.load(typed)
        tab = self.current_tab()
        if tab and tab.view:
            tab.view.setFocus()

    def _nav(self, what: str) -> None:
        tab = self.current_tab()
        if not tab or not tab.view:
            return
        {"back": tab.view.back, "forward": tab.view.forward, "reload": tab.view.reload}[what]()

    def _zoom(self, delta: float) -> None:
        tab = self.current_tab()
        if tab and tab.view:
            tab.view.setZoomFactor(1.0 if delta == 0 else max(0.25, min(5.0, tab.view.zoomFactor() + delta)))

    def find_in_page(self) -> None:
        tab = self.current_tab()
        if not tab or not tab.view:
            return
        text, ok = QInputDialog.getText(self, "Найти на странице", "Текст:")
        if ok:
            tab.view.findText(text)

    def hook_view(self, tab: Tab, view: QWebEngineView) -> None:
        view.settings().setAttribute(QWebEngineSettings.WebAttribute.FullScreenSupportEnabled, True)
        view.titleChanged.connect(lambda t: self._set_title(tab, t))
        view.urlChanged.connect(lambda _u: self._on_url(tab))
        view.loadStarted.connect(lambda: self._set_loading(tab, True))
        view.loadFinished.connect(lambda _ok: self._set_loading(tab, False))
        view.loadProgress.connect(lambda p: self._on_progress(tab, p))
        view.iconChanged.connect(lambda ic: self._on_icon(tab, ic))
        view.page().fullScreenRequested.connect(self._on_fullscreen)

    def _index(self, tab: Tab) -> int:
        return self.tabs.indexOf(tab)

    def _set_title(self, tab: Tab, title: str) -> None:
        i = self._index(tab)
        if i >= 0:
            self.tabs.setTabText(i, (title or "Новая вкладка")[:28])
            self.tabs.setTabToolTip(i, title)
            if tab is self.current_tab():
                self._refresh_chrome()

    def _on_url(self, tab: Tab) -> None:
        if tab is self.current_tab():
            self._refresh_chrome()

    def _set_loading(self, tab: Tab, loading: bool) -> None:
        if tab is self.current_tab():
            self.progress.setVisible(loading)
            self.reload_btn.setText("✕" if loading else "⟳")
            self.reload_btn.setToolTip("Остановить" if loading else "Обновить (F5)")

    def _on_progress(self, tab: Tab, p: int) -> None:
        if tab is self.current_tab():
            self.progress.setValue(p)

    def _on_icon(self, tab: Tab, icon: QIcon) -> None:
        i = self._index(tab)
        if i >= 0:
            self.tabs.setTabIcon(i, icon)
        if self.incognito or tab.view is None:
            return
        h = core.host(tab.view.url().toString())
        for t in self.tiles:
            path = core.icon_path(self.shared.icons, t.url)
            if path and core.host(t.url) == h and not os.path.exists(path):
                pm = icon.pixmap(128, 128)
                if pm.width() >= 16 and pm.save(path, "PNG"):
                    self.refresh_homes()
                return

    def _icon_ready(self, path: str) -> None:
        if QPixmap(path).isNull():
            try:
                os.remove(path)      # скачалось, но это не картинка — останется буква
            except OSError:
                pass
            return
        self.refresh_homes()

    def refresh_homes(self) -> None:
        for i in range(self.tabs.count()):
            w = self.tabs.widget(i)
            if isinstance(w, Tab):
                w.home.refresh()

    def _refresh_chrome(self) -> None:
        tab = self.current_tab()
        view = tab.view if tab else None
        if not self.address.hasFocus():
            self.address.setText(view.url().toString() if view and view.url().isValid() else "")
        self.address.setPlaceholderText(f"Поиск в {self.engine.name} или адрес сайта")
        hist = view.history() if view else None
        self.back_btn.setEnabled(bool(hist and hist.canGoBack()))
        self.fwd_btn.setEnabled(bool(hist and hist.canGoForward()))
        if view is None:
            self.progress.hide()
            self.reload_btn.setText("⟳")
        title = self.tabs.tabText(self.tabs.currentIndex()) if view else ""
        base = "Инкогнито — Lite Browser" if self.incognito else "Lite Browser"
        self.setWindowTitle(f"{title} — {base}" if title and title != "Табло" else base)

    # ------------------------------------------------------------------- поисковик
    def _rebuild_engine_menu(self) -> None:
        self._engine_menu.clear()
        group = QActionGroup(self._engine_menu)
        group.setExclusive(True)
        for e in self.shared.engines:
            act = QAction(e.name, self._engine_menu, checkable=True)
            act.setChecked(e.name == self.engine.name)
            act.triggered.connect(lambda _c=False, eng=e: self.set_engine(eng))
            group.addAction(act)
            self._engine_menu.addAction(act)
        self._engine_menu.addSeparator()
        self._engine_menu.addAction("Своя поисковая система…", self.custom_engine)

    def show_engine_menu(self) -> None:
        self._engine_menu.exec(QCursor.pos())

    def set_engine(self, engine: core.SearchEngine) -> None:
        self.engine = engine
        if not self.incognito:
            self.shared.engine = engine
            self.shared.save()
        self._rebuild_engine_menu()
        self._refresh_chrome()
        self.refresh_homes()

    def custom_engine(self) -> None:
        cur = self.shared.settings.get("engine_custom") or {}
        name, ok = QInputDialog.getText(self, "Своя поисковая система", "Название:", text=str(cur.get("name", "")))
        if not ok:
            return
        tpl, ok = QInputDialog.getText(self, "Своя поисковая система",
                                       "Адрес поиска, вместо запроса поставьте %s:",
                                       text=str(cur.get("template", "https://")))
        if not ok:
            return
        tpl = tpl.strip()
        if not core.valid_template(tpl):
            QMessageBox.warning(self, "Lite Browser", "Адрес должен начинаться с http(s):// и содержать один %s")
            return
        name = name.strip() or core.host(tpl)
        eng = core.SearchEngine(name, tpl)
        # пользовательская система всегда последняя в списке
        self.shared.engines = core.default_engines() + [eng]
        if not self.incognito:
            self.shared.settings["engine_custom"] = {"name": name, "template": tpl}
        self.set_engine(eng)

    # ------------------------------------------------------------------- табло
    def edit_tile(self, index: int) -> None:
        old = self.tiles[index] if index >= 0 else None
        title, ok = QInputDialog.getText(self, "Плитка табло", "Название:", text=old.title if old else "")
        if not ok:
            return
        url, ok = QInputDialog.getText(self, "Плитка табло", "Адрес сайта:", text=old.url if old else "")
        url = core.normalize_url(url)
        if not ok or not url:
            return
        tile = core.Tile(title.strip() or core.host(url), url)
        if old:
            self.tiles[index] = tile
        else:
            self.tiles.append(tile)
        self.shared.save()
        self.shared.fetch_missing_icons([tile])
        self.refresh_homes()

    def add_current_to_dial(self) -> None:
        tab = self.current_tab()
        if not tab or not tab.view:
            QMessageBox.information(self, "Lite Browser", "Сначала откройте сайт")
            return
        url = tab.view.url().toString()
        if not url.startswith(("http://", "https://")):
            return
        self.tiles.append(core.Tile(tab.view.title() or core.host(url), url))
        self.shared.save()
        self.refresh_homes()
        self.statusBar().showMessage("Добавлено на табло", 4000)

    # ------------------------------------------------------------------- меню
    def show_menu(self) -> None:
        m = QMenu(self)
        m.addAction("Новая вкладка\tCtrl+T", lambda: self.new_tab())
        if not self.incognito:
            m.addAction("Новое окно инкогнито\tCtrl+Shift+N", self.open_incognito)
        m.addSeparator()
        sub = m.addMenu("Поисковая система")
        for act in self._engine_menu.actions():
            sub.addAction(act)
        if not self.incognito:
            m.addAction("Добавить сайт на табло", self.add_current_to_dial)
        m.addAction("Найти на странице\tCtrl+F", self.find_in_page)
        m.addAction("Копировать ссылку", self.copy_link)
        m.addAction("Полный экран\tF11", self.toggle_fullscreen)
        m.addSeparator()
        if self.incognito:
            m.addAction("Закрыть окно инкогнито", self.close)
        else:
            m.addAction("Очистить данные сайтов…", self.clear_data)
        m.exec(self.menu_btn.mapToGlobal(self.menu_btn.rect().bottomLeft()))

    def copy_link(self) -> None:
        tab = self.current_tab()
        if tab and tab.view:
            QApplication.clipboard().setText(tab.view.url().toString())
            self.statusBar().showMessage("Ссылка скопирована", 3000)

    def clear_data(self) -> None:
        if QMessageBox.question(self, "Очистить данные сайтов?",
                                "Будут удалены куки и кэш. Придётся заново входить на сайты.") != QMessageBox.Yes:
            return
        self.profile.clearHttpCache()
        self.profile.cookieStore().deleteAllCookies()
        self.profile.clearAllVisitedLinks()
        self.statusBar().showMessage("Данные сайтов удалены", 4000)

    def open_incognito(self) -> None:
        w = BrowserWindow(self.shared, incognito=True)
        w.destroyed.connect(lambda _o=None, ww=w: self.shared.windows.discard(ww))
        w.show()

    def toggle_fullscreen(self) -> None:
        self._set_fullscreen(not self.isFullScreen())

    def _set_fullscreen(self, on: bool) -> None:
        self.chrome.setVisible(not on)
        self.tabs.tabBar().setVisible(not on)
        self.showFullScreen() if on else self.showNormal()

    def _on_fullscreen(self, request) -> None:
        request.accept()
        self._set_fullscreen(request.toggleOn())

    # ---------------------------------------------------------------- закрытие
    def closeEvent(self, e) -> None:  # noqa: N802
        for i in range(self.tabs.count()):
            w = self.tabs.widget(i)
            if isinstance(w, Tab):
                w.destroy_view()
        if self.incognito:
            self.profile.deleteLater()    # профиль «в памяти» исчезает вместе со всеми данными
        self.shared.windows.discard(self)
        super().closeEvent(e)


def selftest(out_path: str) -> int:
    """Проверка собранной программы: поднимается ли движок и загружается ли страница. Результат пишется в файл."""
    import tempfile
    app = QApplication.instance() or QApplication(sys.argv)
    shared = Shared(tempfile.mkdtemp())
    win = BrowserWindow(shared)
    win.show()
    result = {"v": "TIMEOUT"}
    tab = win.current_tab()
    view = tab.ensure_view()

    def finish(ok: bool) -> None:
        if result["v"] == "TIMEOUT":
            result["v"] = "OK" if ok else "FAIL"
        app.quit()

    view.loadFinished.connect(finish)
    view.setHtml("<html><body><h1 id='t'>привет</h1></body></html>")
    QTimer.singleShot(45000, lambda: app.quit())
    app.exec()
    inc = BrowserWindow(shared, incognito=True)
    ok_profiles = inc.profile.isOffTheRecord() and not win.profile.isOffTheRecord()
    text = f"{result['v']} profiles={'OK' if ok_profiles else 'FAIL'}"
    with open(out_path, "w", encoding="utf-8") as f:
        f.write(text)
    return 0 if result["v"] == "OK" and ok_profiles else 1


def main(argv: Optional[List[str]] = None) -> int:
    argv = list(sys.argv if argv is None else argv)
    app = QApplication(argv)
    app.setApplicationName("Lite Browser")
    app.setStyle("Fusion")
    if "--selftest" in argv:
        i = argv.index("--selftest")
        code = selftest(argv[i + 1] if i + 1 < len(argv) else "selftest.txt")
        os._exit(code)      # движок при штатном выходе иногда долго закрывается — тут это не нужно
    shared = Shared(core.data_folder())
    win = BrowserWindow(shared)
    urls = [a for a in argv[1:] if a.startswith(("http://", "https://"))]
    for u in urls:
        win.new_tab(u)
    if urls and win.tabs.count() > 1:
        win.close_tab(0)     # убираем пустое табло, раз открыли ссылки
    win.show()
    return app.exec()
