@echo off
setlocal enabledelayedexpansion
REM ============================================================================
REM CleanYourTV Custom Pack — One-Click Installer untuk Windows
REM Cara pakai: install-to-tv.bat 192.168.18.20
REM ============================================================================

set "TV_IP=%~1"
if "%TV_IP%"=="" (
    set /p TV_IP=Masukkan alamat IP TV (contoh 192.168.18.20): 
)
if "%TV_IP%"=="" (
    echo [ERROR] IP TV kosong.
    pause
    exit /b 1
)

echo %TV_IP% | findstr ":" >nul && (set "TARGET=%TV_IP%") || (set "TARGET=%TV_IP%:5555")
set "DIR=%~dp0"

where adb >nul 2>&1 || (
    echo [ERROR] adb.exe tidak ditemukan. Pasang Android Platform-Tools lalu tambahkan ke PATH.
    pause
    exit /b 1
)

echo ==^> [1/6] Menghubungkan ke TV (%TARGET%)...
adb connect %TARGET%
timeout /t 2 /nobreak >nul

echo ==^> [2/6] Memasang Launcher & 4 Add-on...
for %%F in (cleanyourtv-launcher-custom.apk game-day.apk prayer-times.apk weather.apk sleep-timer.apk) do (
    echo     - Memasang %%F ...
    adb -s %TARGET% install -r "%DIR%apks\%%F"
)

echo ==^> [3/6] Memberikan izin fitur...
adb -s %TARGET% shell pm grant com.gathin.tvhome android.permission.READ_TV_LISTINGS
adb -s %TARGET% shell pm grant com.gathin.tvhome android.permission.ACCESS_FINE_LOCATION
adb -s %TARGET% shell pm grant com.gathin.tvhome android.permission.WRITE_SECURE_SETTINGS
adb -s %TARGET% shell cmd notification allow_listener com.gathin.tvhome/com.gathin.tvhome.GuardRevival
adb -s %TARGET% shell appops set com.gathin.tvhome SYSTEM_ALERT_WINDOW allow
adb -s %TARGET% shell appops set com.majnioui.tv.prayer SYSTEM_ALERT_WINDOW allow
adb -s %TARGET% shell appops set io.github.luyzfernando08.sleeptimer SYSTEM_ALERT_WINDOW allow
adb -s %TARGET% shell appops set io.github.justinnewman.gameday AUTO_START allow

echo ==^> [4/6] Menerapkan tema Apple TV (config.json)...
adb -s %TARGET% push "%DIR%config\config.json" /data/local/tmp/tv_config.json
adb -s %TARGET% shell "content write --uri content://com.gathin.tvhome.theme/config.json < /data/local/tmp/tv_config.json; rm -f /data/local/tmp/tv_config.json"

echo ==^> [5/6] Menyinkronkan 18 kalender olahraga Game Day...
adb -s %TARGET% push "%DIR%config\calendars.txt" /data/local/tmp/gameday-calendars.txt
adb -s %TARGET% shell "content write --uri content://io.github.justinnewman.gameday.files/calendars.txt < /data/local/tmp/gameday-calendars.txt; rm -f /data/local/tmp/gameday-calendars.txt"
timeout /t 15 /nobreak >nul

echo ==^> [6/6] Membuka CleanYourTV Launcher...
adb -s %TARGET% shell cmd package set-home-activity com.gathin.tvhome/.MainActivity
adb -s %TARGET% shell am force-stop com.gathin.tvhome
adb -s %TARGET% shell monkey -p com.gathin.tvhome -c android.intent.category.HOME 1

echo.
echo SELESAI! Silakan cek layar TV Anda.
pause
