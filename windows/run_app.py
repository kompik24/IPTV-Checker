"""Точка входа для PyInstaller и запуска из исходников: python run_app.py"""
import sys


def _play_check(qt, media: str) -> str:
    """Встроенный плеер реально декодирует файл (проверяет, что плагины Qt Multimedia попали в сборку)."""
    import time
    from PySide6.QtCore import QUrl
    from PySide6.QtMultimedia import QMediaPlayer, QVideoSink
    player = QMediaPlayer()
    sink = QVideoSink()
    player.setVideoOutput(sink)
    frames, errors = [0], []
    sink.videoFrameChanged.connect(lambda f: frames.__setitem__(0, frames[0] + 1))
    player.errorOccurred.connect(lambda e, m: errors.append(m))
    player.setSource(QUrl.fromLocalFile(media))
    player.play()
    end = time.monotonic() + 25
    while time.monotonic() < end and frames[0] < 5 and not errors:
        qt.processEvents()
        time.sleep(0.02)
    player.stop()
    if errors or frames[0] < 5:
        raise RuntimeError(f"плеер не воспроизвёл файл: кадров={frames[0]}, ошибки={errors}")
    return f"player frames={frames[0]}"


def selftest(out_path: str, media: str = "") -> None:
    """Проверка собранной программы: окно создаётся, ffprobe найден и запускается."""
    import subprocess
    import traceback
    try:
        from PySide6.QtWidgets import QApplication
        from iptv_checker import app, core
        qt = QApplication([])
        app.MainWindow()
        tools = core.locate_tools()
        if not tools.ok:
            raise RuntimeError("ffprobe не найден")
        ver = subprocess.run([tools.ffprobe, "-version"], capture_output=True,
                             creationflags=core._CREATE_NO_WINDOW, timeout=30).stdout.split(b"\n")[0].decode()
        text = f"OK | {ver} | ffmpeg={bool(tools.ffmpeg)}"
        if media:
            text += " | " + _play_check(qt, media)
    except Exception:  # noqa: BLE001
        text = "FAIL\n" + traceback.format_exc()
    with open(out_path, "w", encoding="utf-8") as f:
        f.write(text)


if __name__ == "__main__":
    if len(sys.argv) >= 3 and sys.argv[1] == "--selftest":
        selftest(sys.argv[2], sys.argv[3] if len(sys.argv) > 3 else "")
        sys.exit(0)
    from iptv_checker.app import main
    sys.exit(main())
