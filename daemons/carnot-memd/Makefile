# CarnotOS 0.1 "Kestrel" — carnot-memd ARM64 NDK Build
NDK_ROOT ?= $(HOME)/Library/Android/sdk/ndk/28.2.13676358
HOST_TAG ?= darwin-x86_64
CC       := $(NDK_ROOT)/toolchains/llvm/prebuilt/$(HOST_TAG)/bin/aarch64-linux-android35-clang

CFLAGS   := -std=c11 -Os -flto -Wall -Wextra -Werror \
            -ffunction-sections -fdata-sections -fPIE
LDFLAGS  := -flto -pie -Wl,--gc-sections -s

TARGET   := carnot-memd

all: $(TARGET)

$(TARGET): carnot_memd.c
	$(CC) $(CFLAGS) $< -o $@ $(LDFLAGS)
	@ls -lh $@

clean:
	rm -f $(TARGET)

.PHONY: all clean
