# CarnotOS Kestrel — Multi-ABI ARM64 + ARM32 Android NDK Build
# Many real 2 GB budget phones (Redmi A-series, Unisoc SC9863A, Helio A22)
# run 32-bit Android userspace (armeabi-v7a) on 64-bit or 32-bit kernels.
# Building both ABIs ensures carnot-memd runs on virtually every real budget phone.

NDK_ROOT ?= $(HOME)/Library/Android/sdk/ndk/28.2.13676358
UNAME_S  := $(shell uname -s)
ifeq ($(UNAME_S),Linux)
  HOST_TAG ?= linux-x86_64
else
  HOST_TAG ?= darwin-x86_64
endif

TOOLCHAIN := $(NDK_ROOT)/toolchains/llvm/prebuilt/$(HOST_TAG)/bin
# Target API 29 (Android 10+) for broad compatibility with real older budget phones
CC_ARM64  := $(TOOLCHAIN)/aarch64-linux-android29-clang
CC_ARM32  := $(TOOLCHAIN)/armv7a-linux-androideabi29-clang
STRIP     := $(TOOLCHAIN)/llvm-strip
HOST_CC   ?= cc

CFLAGS    := -std=c11 -Oz -flto -Wall -Wextra -Werror \
             -fno-asynchronous-unwind-tables -fno-unwind-tables \
             -fmerge-all-constants -ffunction-sections -fdata-sections -fPIE
LDFLAGS   := -flto -pie -Wl,--gc-sections -Wl,--icf=all -s

OUT_DIR   := build
BIN_ARM64 := $(OUT_DIR)/arm64-v8a/carnot-memd
BIN_ARM32 := $(OUT_DIR)/armeabi-v7a/carnot-memd
BIN_TEST  := $(OUT_DIR)/test_memd

all: carnot-memd $(BIN_ARM64) $(BIN_ARM32)

# Convenience symlink/copy at root for local simulator scripts
carnot-memd: $(BIN_ARM64)
	cp $(BIN_ARM64) $@

$(BIN_ARM64): carnot_memd.c
	@mkdir -p $(dir $@)
	$(CC_ARM64) $(CFLAGS) $< -o $@ $(LDFLAGS)
	$(STRIP) --strip-all -R .comment $@
	@ls -lh $@

$(BIN_ARM32): carnot_memd.c
	@mkdir -p $(dir $@)
	$(CC_ARM32) $(CFLAGS) -march=armv7-a -mthumb $< -o $@ $(LDFLAGS)
	$(STRIP) --strip-all -R .comment $@
	@ls -lh $@

test: $(BIN_TEST)
	./$(BIN_TEST)

$(BIN_TEST): test_memd.c carnot_memd.c
	@mkdir -p $(dir $@)
	$(HOST_CC) -std=c11 -O2 -Wall -Wextra -Werror test_memd.c -o $@

clean:
	rm -rf $(OUT_DIR) carnot-memd

.PHONY: all clean test
