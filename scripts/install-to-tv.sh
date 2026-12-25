#!/usr/bin/env bash
# ==============================================================================
# CleanYourTV Custom Pack — One-Click Installer untuk Android TV / Google TV / STB
# Usage:
#   bash install-to-tv.sh <IP_TV>
#   contoh: bash install-to-tv.sh 192.168.18.20
# ==============================================================================
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
TV_IP="${1:-}"

if [ -z "$TV_IP" ]; then
  echo "Cara pakai: bash $0 <IP_TV>"
  echo "Contoh:     bash $0 192.168.18.20"
  exit 1
fi

case "$TV_IP" in
  *:*) TARGET="$TV_IP" ;;
  *)   TARGET="${TV_IP}:5555" ;;
esac

command -v adb >/dev/null 2>&1 || { echo "[ERROR] adb tidak ditemukan di PATH."; exit 1; }

echo "==> [1/6] Menghubungkan ke TV ($TARGET)..."
adb connect "$TARGET"
sleep 1
adb -s "$TARGET" get-state >/dev/null 2>&1 || {
  echo "[ERROR] TV belum terhubung / belum disetujui. Pastikan USB/Network Debugging aktif dan klik 'Izinkan' di layar TV."
  exit 1
}

echo "==> [2/6] Memasang Launcher & 4 Add-on..."
for apk in \
  "$DIR/apks/cleanyourtv-launcher-custom.apk" \
  "$DIR/apks/game-day.apk" \
  "$DIR/apks/prayer-times.apk" \
  "$DIR/apks/weather.apk" \
  "$DIR/apks/sleep-timer.apk"
do
  name="$(basename "$apk")"
  echo "    - Memasang $name ..."
  adb -s "$TARGET" push "$apk" "/data/local/tmp/$name" >/dev/null
  adb -s "$TARGET" shell "pm install -r /data/local/tmp/$name && rm -f /data/local/tmp/$name"
done

echo "==> [3/6] Memberikan izin fitur (Channel TV, Now Playing, Wi-Fi, Sholat, Sleep Timer)..."
adb -s "$TARGET" shell '
  pm grant com.gathin.tvhome android.permission.READ_TV_LISTINGS 2>/dev/null || true
  pm grant com.gathin.tvhome android.permission.ACCESS_FINE_LOCATION 2>/dev/null || true
  pm grant com.gathin.tvhome android.permission.WRITE_SECURE_SETTINGS 2>/dev/null || true
  pm grant com.gathin.tvhome android.permission.READ_EXTERNAL_STORAGE 2>/dev/null || true
  pm grant com.gathin.tvhome android.permission.WRITE_EXTERNAL_STORAGE 2>/dev/null || true
  cmd notification allow_listener com.gathin.tvhome/com.gathin.tvhome.GuardRevival 2>/dev/null || true

  # Izin overlay untuk pengingat adzan (Prayer Times), Pengingat Tayangan TV & Sleep Timer
  appops set com.gathin.tvhome SYSTEM_ALERT_WINDOW allow 2>/dev/null || true
  appops set com.majnioui.tv.prayer SYSTEM_ALERT_WINDOW allow 2>/dev/null || true
  appops set io.github.luyzfernando08.sleeptimer SYSTEM_ALERT_WINDOW allow 2>/dev/null || true

  # Aktifkan AUTO_START untuk Game Day (khusus TV TCL/Hisense)
  appops set io.github.justinnewman.gameday AUTO_START allow 2>/dev/null || true
'

echo "==> [4/6] Menerapkan tema Apple TV (config.json)..."
adb -s "$TARGET" push "$DIR/config/config.json" /data/local/tmp/tv_config.json >/dev/null
adb -s "$TARGET" shell '
  content write --uri content://com.gathin.tvhome.theme/config.json < /data/local/tmp/tv_config.json 2>/dev/null || {
    mkdir -p /sdcard/Android/data/com.gathin.tvhome/files
    cp /data/local/tmp/tv_config.json /sdcard/Android/data/com.gathin.tvhome/files/config.json
  }
  rm -f /data/local/tmp/tv_config.json
'

echo "==> [5/6] Menyinkronkan 18 kalender olahraga Game Day (Timnas, Liga 1 & 2, dll.)..."
adb -s "$TARGET" push "$DIR/config/calendars.txt" /data/local/tmp/gameday-calendars.txt >/dev/null
adb -s "$TARGET" shell "content write --uri content://io.github.justinnewman.gameday.files/calendars.txt < /data/local/tmp/gameday-calendars.txt && rm -f /data/local/tmp/gameday-calendars.txt"

echo "    Menunggu TV mengunduh jadwal olahraga..."
RESULT=""
for _ in $(seq 1 35); do
  sleep 2
  RESULT="$(adb -s "$TARGET" shell "content read --uri content://io.github.justinnewman.gameday.files/result.txt 2>/dev/null" | tr -d '\r' || true)"
  if printf '%s\n' "$RESULT" | tail -n 1 | grep -qx "done"; then
    break
  fi
done
printf '%s\n' "$RESULT" | grep -E '^(ok|fail)\|' | sed 's/^/    /' || true

echo "==> [6/6] Inisialisasi Cuaca, Jadwal Sholat, dan membuka Launcher..."
adb -s "$TARGET" shell '
  # Buka singkat Weather & Prayer Times agar langsung menarik data awal
  monkey -p com.gathin.weather 1 >/dev/null 2>&1 || true
  sleep 2
  monkey -p com.majnioui.tv.prayer 1 >/dev/null 2>&1 || true
  sleep 2
  # Set CleanYourTV sebagai default Home jika didukung, lalu buka Home
  cmd package set-home-activity com.gathin.tvhome/.MainActivity 2>/dev/null || true
  am force-stop com.gathin.tvhome
  sleep 1
  monkey -p com.gathin.tvhome -c android.intent.category.HOME 1 >/dev/null 2>&1
  sleep 1
  # Aktifkan aksesibilitas SETELAH force-stop agar tidak ter-reset oleh Android
  for SVC in \
    "io.github.luyzfernando08.sleeptimer/io.github.luyzfernando08.sleeptimer.SleepService" \
    "com.gathin.tvhome/com.gathin.tvhome.HomeKeyService"; do
    CUR="$(settings get secure enabled_accessibility_services 2>/dev/null | tr -d "\r")"
    if [ "$CUR" = "null" ] || [ -z "$CUR" ]; then
      settings put secure enabled_accessibility_services "$SVC" 2>/dev/null || true
    elif ! echo "$CUR" | grep -Fq "$SVC"; then
      settings put secure enabled_accessibility_services "$CUR:$SVC" 2>/dev/null || true
    fi
  done
  settings put secure accessibility_enabled 1 2>/dev/null || true
'

echo ""
echo "SELESAI! CleanYourTV Custom Pack sudah terpasang di $TARGET."
echo "Tips:"
echo "  - Untuk ubah kota Jadwal Sholat / Cuaca: buka aplikasi 'Prayer Times' & 'Weather' di TV."
echo "  - Untuk ubah durasi rotasi Game Day (default 30s -> 10s): buka aplikasi 'Game Day' di TV."
echo "  - Jika tombol Home remote masih balik ke launcher bawaan, atur default launcher di Setelan TV"
echo "    atau jalankan: adb -s $TARGET shell cmd package set-home-activity com.gathin.tvhome/.MainActivity"
