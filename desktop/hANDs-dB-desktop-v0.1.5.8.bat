@echo off
rem hANDs#dB desktop 0.1.5.8 launcher (Windows)
rem Needs: JDK/JRE 17+ (java in PATH) and ffmpeg in PATH for export/audio decode.
chcp 65001 >nul
where java >nul 2>nul
if errorlevel 1 (
  echo [hANDs#dB] 没找到 Java，请先装 JDK/JRE 17+ 并加入 PATH：https://adoptium.net
  pause
  exit /b 1
)
where ffmpeg >nul 2>nul
if errorlevel 1 echo [hANDs#dB] 提示：没找到 ffmpeg，导出和音频解码需要它：https://ffmpeg.org/download.html
java -Xmx4g -jar "%~dp0hANDs-dB-desktop-v0.1.5.8.jar" %*
if errorlevel 1 pause
