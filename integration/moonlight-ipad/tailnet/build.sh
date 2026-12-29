#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
sdk="$1"
out="$2"
case "$sdk" in
    iphoneos) target=arm64-apple-ios15.0 ;;
    iphonesimulator) target=arm64-apple-ios15.0-simulator ;;
    *) exit 2 ;;
esac
export GOWORK=off GOFLAGS="-buildvcs=false -mod=readonly" GOTOOLCHAIN=local
if ! command -v go >/dev/null || [[ "$(go env GOVERSION)" != go1.27.4 ]]; then
    case "$(uname -m)" in
        arm64) arch=arm64; digest=91a44a2b8a716600ad94a4f143e156116620db8828086a6e3602291be9bd0bb4 ;;
        x86_64) arch=amd64; digest=2b799377704ef12db39bd254995d5c348c9cc8d86562ca817724390e56c38f43 ;;
        *) exit 2 ;;
    esac
    echo "Downloading pinned Go toolchain for $arch"
    curl -fsSL --connect-timeout 12 --speed-limit 196608 --speed-time 20 --retry 2 \
        --proto '=https' --proto-redir '=https' \
        "https://dl.google.com/go/go1.27.4.darwin-$arch.tar.gz" -o "$out/toolchain.tar.gz" ||
        curl -fsSL --retry 2 --proto '=https' --proto-redir '=https' \
        "https://go.dev/dl/go1.27.4.darwin-$arch.tar.gz" -o "$out/toolchain.tar.gz"
    (cd "$out" && echo "$digest  toolchain.tar.gz" | shasum -a 256 -c - && tar -xzf toolchain.tar.gz)
    export GOROOT="$out/go"
    export PATH="$GOROOT/bin:$PATH"
fi
go version
set --
if [[ "$sdk" == iphoneos ]]; then
    # Run the native macOS transport tests once per build pair. The simulator
    # job also exercises these paths through UIKit and the iOS C archive.
    go test -trimpath -timeout 45s -count=1 -v .
else
    # This is the same native transport, exercised by the iOS simulator.
    # Disable optimization and inlining only
    # for this test target on cold, time-limited macOS runners.
    export GOFLAGS="$GOFLAGS -tags=gr_simulator"
    set -- "-gcflags=all=-N -l"
fi
export GOOS=ios GOARCH=arm64 CGO_ENABLED=1
export SDKROOT="$(xcrun --sdk "$sdk" --show-sdk-path)"
export CC="$(xcrun --sdk "$sdk" -f clang)"
export CXX="$(xcrun --sdk "$sdk" -f clang++)"
export CGO_CFLAGS="-isysroot $SDKROOT -target $target"
export CGO_CXXFLAGS="$CGO_CFLAGS" CGO_LDFLAGS="$CGO_CFLAGS"
go build "$@" -trimpath -buildmode=c-archive -ldflags="-s -w -buildid=" -o "$out/libGRNetwork.a" .
go mod verify
python3 notices.py "$out/GRNetwork-LICENSE.txt"
test -s "$out/libGRNetwork.a"
