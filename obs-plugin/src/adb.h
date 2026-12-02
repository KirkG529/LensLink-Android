/* Local ADB server transport for an already authorized Android USB device. */
#pragma once
#include "wired-device.h"

int adb_list_devices(struct wired_device *out, int max);
socket_t adb_connect_device(const char *serial, uint16_t device_port);
