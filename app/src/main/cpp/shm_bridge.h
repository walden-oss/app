#pragma once

int shm_intercept(int channel);
int shm_receive(int socket);
int shm_handle(int listener, const char *socket_path, unsigned int uid);
