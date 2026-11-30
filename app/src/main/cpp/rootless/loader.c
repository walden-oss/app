// SPDX-License-Identifier: GPL-2.0-or-later
// Freestanding AArch64 ELF entry point. This runs in Linux guest address space.
#include "elf_abi.h"
#include <elf.h>
#include <linux/auxvec.h>
#include <linux/fcntl.h>
#include <linux/mman.h>
#include <linux/prctl.h>
#include <linux/types.h>
#include <stdint.h>
#include <stddef.h>
#include <sys/syscall.h>

struct entry {
    uintptr_t pc, sp;
};
struct image {
    uintptr_t entry, phdr, bias;
    unsigned int phnum, phent;
    char interpreter[4096];
};

__attribute__((visibility("hidden"))) struct entry walden_load(uintptr_t *stack);

__asm__(
    ".text\n"
    ".global _start\n"
    ".type _start,%function\n"
    "_start:\n"
    "mov x0, sp\n"
    "bl walden_load\n"
    "mov x9, x0\n"
    "mov sp, x1\n"
    "mov x0, xzr\n"
    "mov x29, xzr\n"
    "mov x30, xzr\n"
    "br x9\n"
    ".size _start, .-_start\n"
);

static long kernel(long nr, long a, long b, long c, long d, long e, long f)
{
    register long x8 __asm__("x8") = nr;
    register long x0 __asm__("x0") = a;
    register long x1 __asm__("x1") = b;
    register long x2 __asm__("x2") = c;
    register long x3 __asm__("x3") = d;
    register long x4 __asm__("x4") = e;
    register long x5 __asm__("x5") = f;
    __asm__ volatile("svc 0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2), "r"(x3), "r"(x4), "r"(x5) : "memory");
    return x0;
}

static size_t length(const char *text)
{
    size_t n = 0;
    while (text[n]) ++n;
    return n;
}

static void fail(const char *reason)
{
    kernel(SYS_write, 2, (long)reason, length(reason), 0, 0, 0);
    kernel(SYS_exit_group, 126, 0, 0, 0, 0, 0);
    __builtin_unreachable();
}

static int exact(int fd, void *data, size_t size, uint64_t off)
{
    while (size) {
        long n = kernel(SYS_pread64, fd, (long)data, size, off, 0, 0);
        if (n == -4) continue;
        if (n <= 0) return 0;
        off += (uint64_t)n;
        size -= (size_t)n;
        data = (char *)data + n;
    }
    return 1;
}

static uintptr_t align_down(uintptr_t value, uintptr_t page)
{
    return value & ~(page - 1);
}

static uintptr_t align_up(uintptr_t value, uintptr_t page)
{
    return (value + page - 1) & ~(page - 1);
}

static uintptr_t map(uintptr_t address, size_t span, int permissions, int flags, int fd, uint64_t offset)
{
    long mapped = kernel(SYS_mmap, (long)address, (long)span, permissions, flags, fd, (long)offset);
    if (mapped < 0 && mapped > -4096) fail("Walden loader: could not map ELF segment\n");
    return (uintptr_t)mapped;
}

static void load(const char *path, struct image *image, uintptr_t page, int is_interpreter)
{
    long fd = kernel(SYS_openat, AT_FDCWD, (long)path, O_RDONLY | O_CLOEXEC, 0, 0, 0);
    if (fd < 0) fail("Walden loader: could not open ELF image\n");
    Elf64_Ehdr header;
    if (!exact((int)fd, &header, sizeof(header), 0) ||
        header.e_ident[0] != 0x7f || header.e_ident[1] != 'E' ||
        header.e_ident[2] != 'L' || header.e_ident[3] != 'F' ||
        header.e_ident[EI_CLASS] != ELFCLASS64 || header.e_ident[EI_DATA] != ELFDATA2LSB ||
        header.e_machine != EM_AARCH64 || (header.e_type != ET_EXEC && header.e_type != ET_DYN) ||
        header.e_phoff > INT64_MAX - 512 * sizeof(Elf64_Phdr) ||
        !header.e_phnum || header.e_phnum > 512 || header.e_phentsize != sizeof(Elf64_Phdr))
        fail("Walden loader: invalid AArch64 ELF image\n");
    Elf64_Phdr segments[512];
    size_t phsize = header.e_phnum * sizeof(*segments);
    if (!exact((int)fd, segments, phsize, header.e_phoff))
        fail("Walden loader: truncated ELF headers\n");
    uintptr_t low = UINTPTR_MAX, high = 0, alignment = page;
    image->interpreter[0] = 0;
    image->phdr = 0;
    for (unsigned int i = 0; i < header.e_phnum; ++i) {
        const Elf64_Phdr *segment = &segments[i];
        if (segment->p_type == PT_INTERP) {
            size_t size = segment->p_filesz;
            if (is_interpreter || !size || size > sizeof(image->interpreter) ||
                !exact((int)fd, image->interpreter, size, segment->p_offset) ||
                image->interpreter[0] != '/' || image->interpreter[size - 1] != 0)
                fail("Walden loader: invalid ELF interpreter\n");
        }
        if (segment->p_type == PT_PHDR) image->phdr = segment->p_vaddr;
        if (segment->p_type != PT_LOAD) continue;
        if (segment->p_filesz > segment->p_memsz || (segment->p_vaddr ^ segment->p_offset) & (page - 1) ||
            segment->p_memsz > UINTPTR_MAX - page || segment->p_offset > INT64_MAX ||
            segment->p_vaddr > UINTPTR_MAX - segment->p_memsz - page ||
            segment->p_align > 1024 * 1024 || (segment->p_align && (segment->p_align & (segment->p_align - 1))))
            fail("Walden loader: invalid segment bounds\n");
        uintptr_t start = align_down(segment->p_vaddr, page);
        uintptr_t end = align_up(segment->p_vaddr + segment->p_memsz, page);
        if (start < low) low = start;
        if (end > high) high = end;
        if (segment->p_align > alignment) alignment = segment->p_align;
        if (!image->phdr && segment->p_offset <= header.e_phoff &&
            header.e_phoff - segment->p_offset <= segment->p_filesz &&
            phsize <= segment->p_filesz - (header.e_phoff - segment->p_offset))
            image->phdr = segment->p_vaddr + (header.e_phoff - segment->p_offset);
    }
    if (low >= high || high - low > 4ULL * 1024 * 1024 * 1024 || !image->phdr ||
        header.e_entry < low || header.e_entry >= high)
        fail("Walden loader: missing mapped ELF headers\n");
    uintptr_t bias = 0;
    if (header.e_type == ET_DYN) {
        uintptr_t reserve = map(0, high - low + alignment, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
        uintptr_t base = align_up(reserve, alignment) + (low & (alignment - 1));
        if (base - reserve >= alignment) base -= alignment;
        if (reserve < base) kernel(SYS_munmap, reserve, base - reserve, 0, 0, 0, 0);
        uintptr_t end = base + high - low;
        if (end < reserve + high - low + alignment)
            kernel(SYS_munmap, end, reserve + high - low + alignment - end, 0, 0, 0, 0);
        bias = base - low;
    } else {
        map(low, high - low, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED_NOREPLACE, -1, 0);
    }
    for (unsigned int i = 0; i < header.e_phnum; ++i) {
        const Elf64_Phdr *segment = &segments[i];
        if (segment->p_type != PT_LOAD || !segment->p_memsz) continue;
        uintptr_t start = bias + align_down(segment->p_vaddr, page);
        uintptr_t file_end = bias + segment->p_vaddr + segment->p_filesz;
        uintptr_t memory_end = bias + segment->p_vaddr + segment->p_memsz;
        uintptr_t rounded_file = segment->p_filesz ? align_up(file_end, page) : start;
        uintptr_t rounded_mem = align_up(memory_end, page);
        int permissions = (segment->p_flags & PF_R ? PROT_READ : 0) |
            (segment->p_flags & PF_W ? PROT_WRITE : 0) | (segment->p_flags & PF_X ? PROT_EXEC : 0);
        if (rounded_file > start) {
            int tail = (memory_end > file_end && file_end < rounded_file) ? PROT_WRITE : 0;
            map(start, rounded_file - start, permissions | tail, MAP_PRIVATE | MAP_FIXED,
                (int)fd, align_down(segment->p_offset, page));
            if (tail) {
                uintptr_t end = rounded_file < memory_end ? rounded_file : memory_end;
                for (uintptr_t at = file_end; at < end; ++at) *(volatile unsigned char *)at = 0;
                if (!(permissions & PROT_WRITE) &&
                    kernel(SYS_mprotect, start, rounded_file - start, permissions, 0, 0, 0) < 0)
                    fail("Walden loader: could not restore segment permissions\n");
            }
        }
        if (rounded_file < rounded_mem)
            map(rounded_file, rounded_mem - rounded_file, permissions, MAP_PRIVATE | MAP_FIXED | MAP_ANONYMOUS, -1, 0);
    }
    kernel(SYS_close, fd, 0, 0, 0, 0, 0);
    image->bias = bias;
    image->phdr += bias;
    image->entry = header.e_entry + bias;
    image->phnum = header.e_phnum;
    image->phent = header.e_phentsize;
}

struct entry walden_load(uintptr_t *stack)
{
    const uintptr_t argc = stack[0];
    if (argc < 3 || argc > 1 << 20) fail("Walden loader: missing executable or argument list\n");
    uintptr_t *argv = stack + 1;
    const char *executable = (const char *)argv[1];
    uintptr_t *env = argv + argc + 1;
    uintptr_t *aux = env;
    while (*aux) ++aux;
    ++aux;
    uintptr_t page = 0;
    for (uintptr_t *entry = aux; entry[0] != AT_NULL; entry += 2)
        if (entry[0] == AT_PAGESZ) page = entry[1];
    if (page < 4096 || page > 65536 || (page & (page - 1)))
        fail("Walden loader: unexpected page size\n");

    struct image executable_image, interpreter;
    load(executable, &executable_image, page, 0);
    uintptr_t pc = executable_image.entry, base = 0;
    if (executable_image.interpreter[0]) {
        load(executable_image.interpreter, &interpreter, page, 1);
        pc = interpreter.entry;
        base = interpreter.bias;
    }
    uintptr_t *item = aux;
    for (; item[0] != AT_NULL; item += 2) {
        switch (item[0]) {
        case AT_PHDR: item[1] = executable_image.phdr; break;
        case AT_PHENT: item[1] = executable_image.phent; break;
        case AT_PHNUM: item[1] = executable_image.phnum; break;
        case AT_ENTRY: item[1] = executable_image.entry; break;
        case AT_BASE: item[1] = base; break;
        case AT_EXECFN: item[1] = (uintptr_t)executable; break;
        case AT_UID: item[1] = kernel(SYS_getuid, 0, 0, 0, 0, 0, 0); break;
        case AT_EUID: item[1] = kernel(SYS_geteuid, 0, 0, 0, 0, 0, 0); break;
        case AT_GID: item[1] = kernel(SYS_getgid, 0, 0, 0, 0, 0, 0); break;
        case AT_EGID: item[1] = kernel(SYS_getegid, 0, 0, 0, 0, 0, 0); break;
        }
    }
    // Dropping the two loader arguments retains the original 16-byte stack alignment.
    stack[2] = argc - 2;
    const char *basename = executable;
    for (const char *q = executable; *q; ++q) if (*q == '/') basename = q + 1;
    kernel(SYS_prctl, PR_SET_NAME, (long)basename, (long)aux,
        (item + 2 - aux) * sizeof(*aux), WALDEN_AUXV_TAG, 0);
    return (struct entry){pc, (uintptr_t)(stack + 2)};
}
