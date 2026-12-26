#!/bin/bash
# Usage: adb-tap.sh <adb-connect-port-on-phone> <x> <y>
set -euo pipefail
PHONE_PORT=${1:?phone adb port}; X=${2:?x}; Y=${3:?y}; LOCAL=$((10000 + PHONE_PORT % 20000))
nohup python3 "$(dirname "$0")/tunnel.py" 100.110.253.41 "$PHONE_PORT" "$LOCAL" >/tmp/s22-adb-tunnel.log 2>&1 &
sleep 1
ADB="$(dirname "$0")/../tools/android-sdk/platform-tools/adb"
"$ADB" connect "127.0.0.1:$LOCAL"
"$ADB" -s "127.0.0.1:$LOCAL" shell input tap "$X" "$Y"
