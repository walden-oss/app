#pragma once

#define WORKSPACE_MEMFD_REOPEN_DIRFD (-4096)
#define WORKSPACE_CLIENT_MEMFD_NAME "workspace-client"

int shm_intercept(int channel);
int shm_receive(int socket);
int shm_handle(int listener, const char *socket_path, unsigned int app_uid, unsigned int guest_uid);
