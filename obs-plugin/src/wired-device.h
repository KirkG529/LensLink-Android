#pragma once

#include <stdbool.h>
#include <stdint.h>
#include "net-compat.h"

/* Stable serial for pinning; usbmuxd also needs its current attachment ID. */
struct wired_device {
	long id;
	char model[64];
	char udid[128];
};
