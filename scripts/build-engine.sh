#!/usr/bin/env bash
# يبني محرك Go كمكتبة Android. يحتاج ANDROID_HOME وNDK وGo.
set -euo pipefail
cd "$(dirname "$0")/../engine"
export PATH="$PATH:$(go env GOPATH)/bin:${GOBIN:-}"
command -v gomobile >/dev/null || go install golang.org/x/mobile/cmd/gomobile golang.org/x/mobile/cmd/gobind
mkdir -p ../android/app/libs
gomobile bind -target="${TARGETS:-android/arm64,android/arm,android/amd64}" -androidapi 29 -javapkg com.rawafid.go -trimpath -ldflags="-s -w" -o ../android/app/libs/engine.aar ./mobile
