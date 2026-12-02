#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "adb.h"

/* A smart socket becomes an ordinary bidirectional stream after the server
 * accepts the transport and tcp service requests. No global port forward. */
static socket_t server_open(void)
{
	socket_t fd = socket(AF_INET, SOCK_STREAM, 0);
	if (fd == OBSC_INVALID_SOCKET)
		return fd;
	struct sockaddr_in addr = {0};
	addr.sin_family = AF_INET;
	addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
	addr.sin_port = htons(5037);
	if (!net_set_nonblocking(fd))
		goto fail;
	if (connect(fd, (struct sockaddr *)&addr, sizeof(addr)) != 0) {
		if (net_wait(fd, NET_WAIT_WRITE, 180) <= 0)
			goto fail;
		int err = 0;
#ifdef _WIN32
		int length = sizeof(err);
#else
		socklen_t length = sizeof(err);
#endif
		if (getsockopt(fd, SOL_SOCKET, SO_ERROR, (char *)&err, &length) != 0 || err)
			goto fail;
	}
	if (!net_set_blocking(fd))
		goto fail;
	net_set_timeouts(fd, 1);
#ifdef SO_NOSIGPIPE
	int on = 1;
	setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &on, sizeof(on));
#endif
	return fd;
fail:
	net_close(fd);
	return OBSC_INVALID_SOCKET;
}

static bool read_exact(socket_t fd, char *out, int length)
{
	while (length > 0) {
		int n = (int)recv(fd, out, length, 0);
		if (n <= 0)
			return false;
		out += n;
		length -= n;
	}
	return true;
}

static bool request(socket_t fd, const char *service)
{
	char message[256], status[4];
	int length = snprintf(message, sizeof(message), "%04x%s",
			      (unsigned)strlen(service), service);
	if (length < 0 || length >= (int)sizeof(message))
		return false;
	int done = 0, flags = 0;
#ifdef MSG_NOSIGNAL
	flags = MSG_NOSIGNAL;
#endif
	while (done < length) {
		int n = (int)send(fd, message + done, length - done, flags);
		if (n <= 0)
			return false;
		done += n;
	}
	return read_exact(fd, status, 4) && memcmp(status, "OKAY", 4) == 0;
}

static bool usb_serial(const char *serial)
{
	/* TCP transports use host:port. Wireless discovery uses an mDNS
	 * service name, emulators use emulator-PORT. Windows ADB omits the
	 * usb: path even for physical USB devices. */
	return *serial && !strchr(serial, ':') && strncmp(serial, "emulator-", 9) != 0 &&
	       !strstr(serial, "._tcp") && strlen(serial) < sizeof(((struct wired_device *)0)->udid);
}

static bool parse_device(char *row, struct wired_device *out)
{
	char *end = strpbrk(row, " \t");
	if (!end)
		return false;
	*end++ = 0;
	const char *state = end + strspn(end, " \t");
	if (!usb_serial(row) || strncmp(state, "device", 6) ||
	    (state[6] && state[6] != ' ' && state[6] != '\t'))
		return false;
	memset(out, 0, sizeof(*out));
	snprintf(out->udid, sizeof(out->udid), "%s", row);
	const char *model = strstr(state, " model:");
	if (model) {
		model += 7;
		size_t n = strcspn(model, " \t");
		if (n >= sizeof(out->model))
			n = sizeof(out->model)-1;
		memcpy(out->model, model, n);
	}
	return true;
}

int adb_list_devices(struct wired_device *out, int max)
{
	if (max <= 0)
		return 0;
	socket_t fd = server_open();
	if (fd == OBSC_INVALID_SOCKET)
		return 0;
	int count = 0;
	char size[5] = {0};
	if (request(fd, "host:devices-l") && read_exact(fd, size, 4) &&
	    strspn(size, "0123456789abcdefABCDEF") == 4) {
		int length = (int)strtol(size, NULL, 16);
		char *list = malloc((size_t)length + 1);
		if (list && read_exact(fd, list, length)) {
			list[length] = 0;
			char *row = list;
			while (*row && count < max) {
				char *next = strchr(row, '\n');
				if (next)
					*next++ = 0;
				row[strcspn(row, "\r")] = 0;
				if (parse_device(row, &out[count]))
					++count;
				if (!next)
					break;
				row = next;
			}
		}
		free(list);
	}
	net_close(fd);
	return count;
}

socket_t adb_connect_device(const char *serial, uint16_t device_port)
{
	if (!usb_serial(serial))
		return OBSC_INVALID_SOCKET;
	socket_t fd = server_open();
	if (fd == OBSC_INVALID_SOCKET)
		return fd;
	char transport[192], service[32];
	snprintf(transport, sizeof(transport), "host:transport:%s", serial);
	snprintf(service, sizeof(service), "tcp:%u", (unsigned)device_port);
	if (request(fd, transport) && request(fd, service) && net_set_nonblocking(fd))
		return fd;
	net_close(fd);
	return OBSC_INVALID_SOCKET;
}
