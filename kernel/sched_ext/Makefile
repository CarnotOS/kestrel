# CarnotOS Kestrel - Linux 6.12+ sched_ext eBPF Mobile Scheduler Build
#
# Usage:
#   1. Real Linux 6.12+ kernel build (ARM64 Android GKI / Linux host):
#        make KDIR=/path/to/linux-6.12 VMLINUX_H=/path/to/vmlinux.h
#      For Linux 6.13+ kfunc names (scx_bpf_dsq_insert / scx_bpf_dsq_move_to_local):
#        make KDIR=/path/to/linux-6.13 VMLINUX_H=/path/to/vmlinux.h SCX_API=613
#
#   2. Standalone BPF bytecode compile & syntax check (no kernel tree needed):
#        make syntax-check

CLANG       ?= clang
BPFTOOL     ?= bpftool
ARCH        ?= arm64
TARGET_ARCH ?= __TARGET_ARCH_$(ARCH)

KDIR        ?= ../src/common
SCX_INC     ?= $(KDIR)/tools/sched_ext/include
LIBBPF_INC  ?= /usr/include
VMLINUX_H   ?= $(KDIR)/vmlinux.h
SCX_API     ?= 612

BPF_CFLAGS_COMMON := -target bpf -O2 -g -Wall -Wextra -Werror \
                     -D$(TARGET_ARCH) \
                     -fno-stack-protector

ifeq ($(SCX_API),613)
BPF_CFLAGS_COMMON += -DCARNOT_SCX_613
endif

BPF_OBJ     := carnot_sched.bpf.o
BPF_SRC     := carnot_sched.bpf.c

.PHONY: all vmlinux syntax-check clean

all: $(BPF_OBJ)

vmlinux:
	@if [ ! -f "$(VMLINUX_H)" ]; then \
		echo "[carnot-scx] Generating $(VMLINUX_H) via $(BPFTOOL)..."; \
		$(BPFTOOL) btf dump file /sys/kernel/btf/vmlinux format c > "$(VMLINUX_H)"; \
	fi

$(BPF_OBJ): $(BPF_SRC)
	$(CLANG) $(BPF_CFLAGS_COMMON) \
		-I$(dir $(VMLINUX_H)) \
		-I$(SCX_INC) \
		-I$(LIBBPF_INC) \
		-c $< -o $@
	@echo "[carnot-scx] Built $@ (SCX_API=$(SCX_API), ARCH=$(ARCH))"

syntax-check: $(BPF_SRC) include/carnot_scx_stub.h
	$(CLANG) $(BPF_CFLAGS_COMMON) \
		-ffreestanding -nostdinc \
		-DCARNOT_BPF_SYNTAX_CHECK \
		-I. \
		-c $(BPF_SRC) -o $(BPF_OBJ).check
	@rm -f $(BPF_OBJ).check
	@echo "[carnot-scx] PASS: BPF bytecode & C syntax check clean (SCX_API=$(SCX_API))"

clean:
	rm -f $(BPF_OBJ) $(BPF_OBJ).check
