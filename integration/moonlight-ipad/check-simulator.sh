#!/usr/bin/env bash
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd -P)"
src=tools/moonlight-ipad-build-src
out="$RUNNER_TEMP/jr-simulator"
# On a cold macOS runner the compiler and the first CoreSimulator migration
# can each take minutes. Prepare both together in the job's setup step.
# The UI step still runs every check on the installed app from the same job.
ready="$RUNNER_TEMP/jr-simulator-ready"
prepare_simulator() {
# Cold CoreSimulator service discovery alone can take several minutes.
# Start the simulator binary before the first simctl command and overlap the
# native tests, dependency verification and device migration.
bash "$src/build-ios.sh" --simulator "$out" &
build_pid=$!
trap 'if [[ -n "$build_pid" ]]; then kill "$build_pid" 2>/dev/null || true; fi' EXIT
boot_device() {
udid=$(xcrun simctl list devices available -j | python3 -c '
import sys, json
devices = json.load(sys.stdin)["devices"]
for runtime in sorted(devices, reverse=True):
    if ".iOS-" not in runtime: continue
    candidates = [d for d in devices[runtime] if d["name"].startswith("iPad")]
    if candidates:
        print(next((d for d in candidates if "11-inch" in d["name"]), candidates[0])["udid"])
        break
')
if [[ -z "$udid" ]]; then
    echo "No iPad simulator installed."
    exit 1
fi
# Let first-boot migration run during the network archive and Xcode builds.
boot_log="$RUNNER_TEMP/jr-boot.log"
xcrun simctl bootstatus "$udid" -b > "$boot_log" 2>&1 || { tail -20 "$boot_log"; exit 1; }
printf '%s\n' "$udid" > "$RUNNER_TEMP/jr-booted-id"
}
boot_device &
boot_pid=$!
xcrun --sdk macosx clang -std=c11 -Wall -Wextra -Werror "$here/verification/pad_link_test.c" -o "$RUNNER_TEMP/gr-pad-link"
"$RUNNER_TEMP/gr-pad-link"
xcrun --sdk macosx clang -fobjc-arc -framework Foundation -framework CoreGraphics \
    -framework VideoToolbox -framework CoreMedia -framework CoreVideo \
    "$here/verification/display_test.m" -o "$RUNNER_TEMP/jr-display-test"
"$RUNNER_TEMP/jr-display-test"
xcrun --sdk macosx clang -std=c11 "$here/verification/quality_test.c" -o "$RUNNER_TEMP/jr-quality-test"
"$RUNNER_TEMP/jr-quality-test"
xcrun --sdk macosx clang -std=c11 -Wall -Wextra -Werror "$here/verification/viewport_fit_test.c" -o "$RUNNER_TEMP/jr-viewport-fit-test"
"$RUNNER_TEMP/jr-viewport-fit-test"
xcrun --sdk macosx clang -std=c11 -Wall -Wextra -Werror "$here/verification/clipboard_test.c" -o "$RUNNER_TEMP/jr-clipboard-test"
"$RUNNER_TEMP/jr-clipboard-test"
xcrun --sdk macosx clang -fobjc-arc -framework Foundation -framework CoreGraphics \
    "$here/verification/clipboard_protocol_test.m" -o "$RUNNER_TEMP/jr-clipboard-protocol"
"$RUNNER_TEMP/jr-clipboard-protocol"
xcrun --sdk macosx clang -std=c11 -Wall -Wextra -Werror "$here/verification/file_flow_test.c" -o "$RUNNER_TEMP/jr-file-flow"
"$RUNNER_TEMP/jr-file-flow"
xcrun --sdk macosx clang -fobjc-arc -framework Foundation \
    "$here/verification/file_protocol_test.m" -o "$RUNNER_TEMP/jr-file-protocol"
"$RUNNER_TEMP/jr-file-protocol"
xcrun --sdk macosx clang -fobjc-arc -framework Foundation \
    "$here/verification/file_storage_test.m" -o "$RUNNER_TEMP/jr-file-storage"
"$RUNNER_TEMP/jr-file-storage"
xcrun --sdk macosx clang -fobjc-arc -framework Foundation -framework Security \
    "$here/verification/file_proof_test.m" -o "$RUNNER_TEMP/jr-file-proof"
"$RUNNER_TEMP/jr-file-proof"
xcrun --sdk macosx clang -std=c11 -Wall -Wextra -Werror "$here/verification/tablet_test.c" -o "$RUNNER_TEMP/jr-tablet-test"
"$RUNNER_TEMP/jr-tablet-test"
wait "$build_pid"
build_pid=
app="$out/DerivedData/Build/Products/Release-iphonesimulator/giantsRemote.app"
wait "$boot_pid"
udid=$(cat "$RUNNER_TEMP/jr-booted-id")
echo "iPad simulator booted"
xcrun simctl install "$udid" "$app"
}

if [[ ${1:-} == --prepare ]]; then
    prepare_simulator
    printf '%s\n' "$udid" > "$ready"
    exit 0
elif [[ ${GITHUB_JOB:-} == simulator && -s "$ready" ]]; then
    udid=$(cat "$ready")
    [[ "$udid" =~ ^[0-9A-Fa-f-]{36}$ ]]
    [[ -x "$out/DerivedData/Build/Products/Release-iphonesimulator/giantsRemote.app/giantsRemote" ]]
    rm -f "$ready"
else
    prepare_simulator
fi
mkdir -p screenshots
bundle=io.javaremote.ipad.preview
for appearance in light dark; do
    xcrun simctl ui "$udid" appearance "$appearance"
    xcrun simctl launch --terminate-running-process "$udid" "$bundle" -AppleLanguages '(zh-Hans)' -AppleLocale zh_CN
    sleep 7
    xcrun simctl io "$udid" screenshot "screenshots/$appearance.png"
    xcrun simctl spawn "$udid" launchctl list | grep -F "$bundle"
    xcrun simctl launch --terminate-running-process "$udid" "$bundle" -AppleLanguages '(zh-Hans)' -AppleLocale zh_CN -jrShowQuality
    sleep 4
    xcrun simctl io "$udid" screenshot "screenshots/settings-$appearance.png"
done
python3 "$here/verification/pad_link_sim.py" "$udid" "$bundle"
data=$(xcrun simctl get_app_container "$udid" "$bundle" data)
result="$data/Library/Caches/gr-network-check.txt"
rm -f "$result"
xcrun simctl launch --terminate-running-process "$udid" "$bundle" -grPrivateNetworkFixture
for i in {1..30}; do
    [[ -f "$result" ]] && break
    sleep 1
done
[[ -s "$result" ]] || { echo "Network self-test timed out"; exit 1; }
if [[ "$(cat "$result")" != PASS ]]; then
    echo "Network self-test failed at $(cat "$result")"
    exit 1
fi
echo "PASS Tailscale owner validation and NSURLSession with authenticated proxy, RTSP socket pairs, video/audio/control datagrams and teardown"
python3 -c 'import sys, subprocess; sys.exit(subprocess.run(sys.argv[1:], timeout=45).returncode)' xcrun simctl spawn "$udid" log show --style compact --last 180s --predicate \
    'process == "giantsRemote" AND (eventMessage CONTAINS "Unable to simultaneously satisfy constraints" OR eventMessage CONTAINS "uncaught exception")' > "$out/layout.log"
if grep -E 'Unable to simultaneously satisfy constraints|uncaught exception' "$out/layout.log"; then exit 1; fi
