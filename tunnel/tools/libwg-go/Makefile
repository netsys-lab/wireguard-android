# SPDX-License-Identifier: Apache-2.0
#
# Copyright © 2017-2023 WireGuard LLC. All Rights Reserved.

BUILDDIR ?= $(CURDIR)/build
DESTDIR ?= $(CURDIR)/out

NDK_GO_ARCH_MAP_x86 := 386
NDK_GO_ARCH_MAP_x86_64 := amd64
NDK_GO_ARCH_MAP_arm := arm
NDK_GO_ARCH_MAP_arm64 := arm64
NDK_GO_ARCH_MAP_mips := mipsx
NDK_GO_ARCH_MAP_mips64 := mips64x

comma := ,
CLANG_FLAGS := --target=$(TARGET) --sysroot=$(SYSROOT)
export CGO_CFLAGS := $(CLANG_FLAGS) $(subst -mthumb,-marm,$(CFLAGS))
export CGO_LDFLAGS := $(CLANG_FLAGS) $(patsubst -Wl$(comma)--build-id=%,-Wl$(comma)--build-id=none,$(LDFLAGS)) -Wl,-soname=libwg-go.so
export GOARCH := $(NDK_GO_ARCH_MAP_$(ANDROID_ARCH_NAME))
export GOOS := android
export CGO_ENABLED := 1

GO_VERSION := 1.26.4
UNAME_S := $(shell uname -s | tr '[:upper:]' '[:lower:]')
UNAME_M := $(shell uname -m)

# Map MSYS/MINGW to windows
ifeq ($(findstring msys_nt,$(UNAME_S)),msys_nt)
  GO_HOSTOS := windows
else ifeq ($(findstring mingw,$(UNAME_S)),mingw)
  GO_HOSTOS := windows
else
  GO_HOSTOS := $(UNAME_S)
endif

GO_PLATFORM := $(GO_HOSTOS)-$(NDK_GO_ARCH_MAP_$(UNAME_M))

# Use zip on windows, tar.gz elsewhere
ifeq ($(GO_HOSTOS),windows)
  GO_ARCHIVE := go$(GO_VERSION).$(GO_PLATFORM).zip
else
  GO_ARCHIVE := go$(GO_VERSION).$(GO_PLATFORM).tar.gz
endif
GO_HASH_darwin-amd64 := 05dc9b5f9997744520aaebb3d5deaa7c755371aebbfb7f97c2511a9f3367538d
GO_HASH_darwin-arm64 := b62ad2b6d7d2464f12a5bcad7ff47f19d08325773b5efd21610e445a05a9bf53
GO_HASH_linux-amd64 := 1153d3d50e0ac764b447adfe05c2bcf08e889d42a02e0fe0259bd47f6733ad7f
GO_HASH_windows-amd64 := 3ca8fb4630b07c419cbdd51f754e31363cfcfb83b3a5354d9e895c90be2cc345


default: $(DESTDIR)/libwg-go.so

$(GRADLE_USER_HOME)/caches/golang/$(GO_ARCHIVE):
	mkdir -p "$(dir $@)"
	flock "$@.lock" -c ' \
	[ -f "$@" ] && exit 0; \
	curl -o "$@.tmp" "https://dl.google.com/go/$(GO_ARCHIVE)" && \
	echo "$(GO_HASH_$(GO_PLATFORM))  $@.tmp" | sha256sum -c && \
	mv "$@.tmp" "$@"'

$(BUILDDIR)/go-$(GO_VERSION)/.prepared: $(GRADLE_USER_HOME)/caches/golang/$(GO_ARCHIVE)
	mkdir -p "$(dir $@)"
	flock "$@.lock" -c " \
		if [ -f \"$@\" ]; then exit 0; fi; \
		mkdir -p \"$(dir $@)\"; \
		if echo \"$(GO_PLATFORM)\" | grep -q '^windows-'; then \
			unzip -q \"$(GRADLE_USER_HOME)/caches/golang/$(GO_ARCHIVE)\" -d \"$(dir $@)\"; \
			if [ -d \"$(dir $@)/go\" ]; then \
				cp -a \"$(dir $@)/go/.\" \"$(dir $@)\"; \
				rm -rf \"$(dir $@)/go\"; \
			fi; \
		else \
			tar -C \"$(dir $@)\" --strip-components=1 -xzf \"$(GRADLE_USER_HOME)/caches/golang/$(GO_ARCHIVE)\"; \
		fi; \
		patch -p1 -f -N -r- -d \"$(dir $@)\" < goruntime-boottime-over-monotonic.diff || true; \
		touch \"$@\" \
	"

$(DESTDIR)/libwg-go.so: export PATH := $(BUILDDIR)/go-$(GO_VERSION)/bin/:$(PATH)
$(DESTDIR)/libwg-go.so: $(BUILDDIR)/go-$(GO_VERSION)/.prepared go.mod $(filter-out %_test.go,$(wildcard *.go)) jni.c $(wildcard wireguard-go/*.go wireguard-go/*/*.go wireguard-go/*/*/*.go)
	"$(BUILDDIR)/go-$(GO_VERSION)/bin/go" build -tags linux -ldflags="-X golang.zx2c4.com/wireguard/ipc.socketDirectory=/data/data/$(ANDROID_PACKAGE_NAME)/cache/wireguard -buildid=" -v -trimpath -buildvcs=false -o "$@" -buildmode c-shared

.DELETE_ON_ERROR:
