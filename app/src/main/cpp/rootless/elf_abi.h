// SPDX-License-Identifier: GPL-2.0-or-later
#ifndef WALDEN_ELF_ABI_H
#define WALDEN_ELF_ABI_H

#define WALDEN_AUXV_TAG 0x57414c4441555856ULL
#define WALDEN_AUXV_WORDS 128
#ifndef PR_GET_AUXV
#define PR_GET_AUXV 0x41555856
#endif

#endif
