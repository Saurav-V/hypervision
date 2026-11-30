#!/usr/bin/env bash
# Boots the Google TV emulator, installs HyperVision and opens it.
#
#   ./run-emulator.sh           install the existing release APK (builds it if missing)
#   ./run-emulator.sh --build   rebuild the release APK first
#   ./run-emulator.sh --stop    shut the emulator down
set -euo pipefail

SDK="${ANDROID_SDK_ROOT:-/opt/homebrew/share/android-commandlinetools}"
export ANDROID_SDK_ROOT="$SDK"
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@17}"
ADB="$SDK/platform-tools/adb"
EMULATOR="$SDK/emulator/emulator"
AVD="gtv"
PKG="dev.iptvplayer"
PORT=8723
DIR="$(cd "$(dirname "$0")" && pwd)"
APK="$DIR/app/build/outputs/apk/release/app-release.apk"

running() { "$ADB" devices 2>/dev/null | grep -q '^emulator-.*device$'; }

if [[ "${1:-}" == "--stop" ]]; then
  "$ADB" emu kill >/dev/null 2>&1 && echo "Emulator stopped." || echo "Emulator isn't running."
  exit 0
fi

for f in "$ADB" "$EMULATOR"; do
  [[ -x "$f" ]] || { echo "Missing $f — is the Android SDK installed at $SDK?" >&2; exit 1; }
done
"$EMULATOR" -list-avds | grep -qx "$AVD" || { echo "No emulator named '$AVD'. Create it with avdmanager first." >&2; exit 1; }

# TV emulators have no touchscreen, so the Mac keyboard is the only way to drive them.
# avdmanager creates TV profiles with keyboard passthrough off; turn it on.
CONFIG="$HOME/.android/avd/$AVD.avd/config.ini"
if grep -q '^hw.keyboard=no' "$CONFIG" 2>/dev/null; then
  sed -i '' 's/^hw.keyboard=no/hw.keyboard=yes/' "$CONFIG"
  if running; then
    echo "Enabled keyboard input; restarting the emulator so it takes effect…"
    "$ADB" emu kill >/dev/null 2>&1 || true
    while running; do sleep 1; done
  fi
fi

if [[ "${1:-}" == "--build" || ! -f "$APK" ]]; then
  echo "Building release APK…"
  (cd "$DIR" && ./gradlew assembleRelease --console=plain -q)
fi

if running; then
  echo "Emulator already running."
else
  echo "Starting Google TV emulator (first boot takes about a minute)…"
  nohup "$EMULATOR" -avd "$AVD" -no-snapshot-save >/tmp/iptv-emulator.log 2>&1 &
  "$ADB" wait-for-device
fi

printf "Waiting for Android to finish booting"
for _ in $(seq 1 120); do
  [[ "$("$ADB" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == "1" ]] && break
  printf "."; sleep 2
done
echo
[[ "$("$ADB" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == "1" ]] || {
  echo "Emulator didn't finish booting. See /tmp/iptv-emulator.log" >&2; exit 1; }

echo "Installing app…"
"$ADB" install -r "$APK" >/dev/null

# Lets your Mac's browser reach the in-app setup page.
"$ADB" forward tcp:$PORT tcp:$PORT >/dev/null

"$ADB" shell am start -n "$PKG/.ui.MainActivity" >/dev/null
echo
echo "HyperVision is open in the emulator."
echo "  • Setup page (open while Settings is showing): http://localhost:$PORT"
echo "  • Controls: arrows = D-pad, Enter = OK (hold: favourite on a channel name, details on a programme), Esc = Back, 0–9 = channel number"
echo "  • Stop the emulator: ./run-emulator.sh --stop"
