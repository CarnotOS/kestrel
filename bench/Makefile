# CarnotOS Kestrel - Native ARM64 Benchmark Helpers (mem_balloon & stress_burner)
# Auto-detects macOS / Linux Android NDK 28+ toolchain.

UNAME_S := $(shell uname -s)
ifeq ($(UNAME_S),Darwin)
HOST_TAG ?= darwin-x86_64
else
HOST_TAG ?= linux-x86_64
endif

ANDROID_HOME ?= $(HOME)/Library/Android/sdk
NDK_ROOT ?= $(shell ls -d $(ANDROID_HOME)/ndk/28.* $(ANDROID_HOME)/ndk/* 2>/dev/null | head -n 1)
CC := $(NDK_ROOT)/toolchains/llvm/prebuilt/$(HOST_TAG)/bin/aarch64-linux-android35-clang
STRIP := $(NDK_ROOT)/toolchains/llvm/prebuilt/$(HOST_TAG)/bin/llvm-strip

CFLAGS := -std=c11 -Os -Wall -Wextra -Werror -fPIE
LDFLAGS := -pie -pthread

.PHONY: all clean

all: mem_balloon stress_burner

mem_balloon: mem_balloon.c
	$(CC) $(CFLAGS) $< -o $@ -pie
	$(STRIP) --strip-all $@

stress_burner: stress_burner.c
	$(CC) $(CFLAGS) $< -o $@ $(LDFLAGS)
	$(STRIP) --strip-all $@

clean:
	rm -f stress_burner
