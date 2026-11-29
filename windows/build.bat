@echo off
chcp 65001 >nul
rem Локальная сборка IPTV Checker. Нужны Python 3.11+ и папка ffmpeg\ с ffmpeg.exe, ffprobe.exe, ffplay.exe.
if not exist ffmpeg\ffprobe.exe (
  echo Положите ffmpeg.exe, ffprobe.exe и ffplay.exe в папку ffmpeg\ рядом с этим файлом.
  echo Скачать: https://www.gyan.dev/ffmpeg/builds/ ^(ffmpeg-release-essentials.zip, папка bin^)
  pause
  exit /b 1
)
python -m pip install -r requirements.txt pyinstaller || goto err
python -m PyInstaller --noconfirm --clean --windowed --onedir --name IPTVChecker --add-data "ffmpeg;ffmpeg" run_app.py || goto err
echo.
echo Готово: dist\IPTVChecker\IPTVChecker.exe
pause
exit /b 0
:err
echo Ошибка сборки.
pause
exit /b 1
