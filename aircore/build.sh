#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"
go mod tidy
go get github.com/sagernet/gomobile/bind@v0.1.13
go install -v github.com/sagernet/gomobile/cmd/gomobile@v0.1.13
go install -v github.com/sagernet/gomobile/cmd/gobind@v0.1.13
export PATH="$(go env GOPATH)/bin:$PATH"
gomobile init

mkdir -p ../app/libs
# 16 KB ELF page alignment for Android 16/17 + 64-bit arm64 only + API 31+
export CGO_LDFLAGS="${CGO_LDFLAGS:-} -Wl,-z,max-page-size=16384"
gomobile bind -v   -target=android/arm64   -androidapi 31   -javapkg=com.air.core   -trimpath   -ldflags='-s -w -extldflags=-Wl,-z,max-page-size=16384'   -tags='with_gvisor,with_quic,with_wireguard,with_utls'   -o ../app/libs/aircore.aar .

rm -f ../app/libs/aircore-sources.jar
echo "Built ../app/libs/aircore.aar successfully"
