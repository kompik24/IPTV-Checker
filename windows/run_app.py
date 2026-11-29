"""Точка входа для PyInstaller и запуска из исходников: python run_app.py"""
import sys


def selftest(out_path: str) -> None:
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
        text = f"OK | {ver} | ffmpeg={bool(tools.ffmpeg)} ffplay={bool(tools.ffplay)}"
    except Exception:  # noqa: BLE001
        text = "FAIL\n" + traceback.format_exc()
    with open(out_path, "w", encoding="utf-8") as f:
        f.write(text)


if __name__ == "__main__":
    if len(sys.argv) >= 3 and sys.argv[1] == "--selftest":
        selftest(sys.argv[2])
        sys.exit(0)
    from iptv_checker.app import main
    sys.exit(main())
