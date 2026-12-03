// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once

#include <stdbool.h>

bool mount_proc_view(int fuse, const char *target);
void serve_proc_view(int fuse, int proc, int group, const char *cgroup, const char *rootfs, int root);
