/* OwlexAi isolation extension for PRoot (GPL-2.0-or-later, like PRoot).
 *
 * Keeps each Linux of the app apart from the phone and from the app's other Linuxes:
 *
 *   - processes: a program may only signal or inspect processes of its own Linux (the
 *     tracees of this PRoot).  Others look as if they did not exist: kill(2) and friends
 *     fail with ESRCH and /proc/<pid> of a foreign process is not found.  kill(-1, ...),
 *     which would reach every process of the app, is refused.
 *
 *   - local network: a connection to the phone itself (127.0.0.0/8, 0.0.0.0, ::1) only
 *     reaches ports this Linux listens on, and abstract Unix sockets only those it
 *     created: ports and sockets are written to a registry file shared by every PRoot of
 *     the same Linux (its terminals and the model's shell).
 *
 *   - private networks: the phone's Wi-Fi network and other private, link-local and
 *     multicast addresses cannot be reached.  The public internet can, so packages
 *     install as usual.
 *
 * Enabled with --owlex-isolate=REGISTRY_FILE.
 */

#include <errno.h>
#include <fcntl.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <netinet/in.h>
#include <talloc.h>

#include "extension/extension.h"
#include "syscall/sysnum.h"
#include "tracee/tracee.h"
#include "tracee/reg.h"
#include "tracee/mem.h"

typedef struct {
	char *registry;
} Config;

/* Whether @pid is a process of this Linux.  */
static bool is_ours(const Tracee *tracee, long pid)
{
	if (pid == tracee->pid)
		return true;
	return get_tracee(tracee, (pid_t) pid, false) != NULL;
}

/* Signals and process access: 0 if allowed, else -errno.  */
static int check_pid(const Tracee *tracee, long pid, bool group_allowed)
{
	if (pid == 0)
		return 0;			/* its own process group.  */
	if (pid == -1)
		return -EPERM;			/* every process of the app.  */
	if (pid < 0) {
		if (!group_allowed)
			return -ESRCH;
		pid = -pid;			/* a process group: its leader must be ours.  */
	}
	return is_ours(tracee, pid) ? 0 : -ESRCH;
}

/* ---- registry of what this Linux listens on ------------------------------------ */

static void key_of_port(char *out, size_t size, unsigned port)
{
	snprintf(out, size, "t:%u", port);
}

static void key_of_abstract(char *out, size_t size, const char *name, size_t length)
{
	size_t i, at = 2;
	out[0] = 'u'; out[1] = ':';
	for (i = 0; i < length && at + 3 < size; i++, at += 2)
		snprintf(out + at, 3, "%02x", (unsigned char) name[i]);
	out[at] = '\0';
}

static bool registry_has(const Config *config, const char *key)
{
	char line[256];
	bool found = false;
	FILE *file = fopen(config->registry, "re");
	if (file == NULL)
		return false;
	while (!found && fgets(line, sizeof(line), file) != NULL) {
		line[strcspn(line, "\n")] = '\0';
		found = strcmp(line, key) == 0;
	}
	fclose(file);
	return found;
}

static void registry_add(const Config *config, const char *key)
{
	char line[260];
	int fd;
	if (registry_has(config, key))
		return;
	fd = open(config->registry, O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC, 0600);
	if (fd < 0)
		return;
	snprintf(line, sizeof(line), "%s\n", key);
	if (write(fd, line, strlen(line)) < 0) { /* nothing more to do.  */ }
	close(fd);
}

/* ---- addresses -------------------------------------------------------------------- */

typedef enum { ADDR_OTHER, ADDR_LOCAL, ADDR_PRIVATE, ADDR_PUBLIC } AddrKind;

static AddrKind kind_of_ipv4(uint32_t host_order)
{
	uint8_t a = host_order >> 24, b = (host_order >> 16) & 0xff;
	if (a == 127 || host_order == 0)
		return ADDR_LOCAL;
	if (a == 0 || a == 10 || (a == 100 && (b & 0xc0) == 64) || (a == 169 && b == 254)
	    || (a == 172 && (b & 0xf0) == 16) || (a == 192 && b == 168) || a >= 224)
		return ADDR_PRIVATE;
	return ADDR_PUBLIC;
}

/* The kind of address in @addr and, for IP, its port.  */
static AddrKind kind_of(const struct sockaddr_storage *addr, socklen_t length, unsigned *port)
{
	*port = 0;
	if (addr->ss_family == AF_INET && length >= sizeof(struct sockaddr_in)) {
		const struct sockaddr_in *in = (const struct sockaddr_in *) addr;
		*port = ntohs(in->sin_port);
		return kind_of_ipv4(ntohl(in->sin_addr.s_addr));
	}
	if (addr->ss_family == AF_INET6 && length >= sizeof(struct sockaddr_in6)) {
		const struct sockaddr_in6 *in6 = (const struct sockaddr_in6 *) addr;
		const uint8_t *b = in6->sin6_addr.s6_addr;
		static const uint8_t zero[16];
		static const uint8_t mapped[12] = { 0,0,0,0,0,0,0,0,0,0,0xff,0xff };
		*port = ntohs(in6->sin6_port);
		if (memcmp(b, zero, 15) == 0 && (b[15] == 1 || b[15] == 0))
			return ADDR_LOCAL;		/* ::1 and :: */
		if (memcmp(b, mapped, 12) == 0)
			return kind_of_ipv4(((uint32_t) b[12] << 24) | (b[13] << 16) | (b[14] << 8) | b[15]);
		if ((b[0] & 0xfe) == 0xfc || (b[0] == 0xfe && (b[1] & 0xc0) == 0x80) || b[0] == 0xff)
			return ADDR_PRIVATE;		/* fc00::/7, fe80::/10, multicast.  */
		return ADDR_PUBLIC;
	}
	return ADDR_OTHER;
}

/* Reads the socket address of the current syscall: @addr_reg holds its pointer and
 * @length_reg its length.  Returns false when there is none.  */
static bool read_sockaddr(const Tracee *tracee, Reg addr_reg, Reg length_reg,
			  struct sockaddr_storage *addr, socklen_t *length)
{
	word_t pointer = peek_reg(tracee, ORIGINAL, addr_reg);
	word_t size = peek_reg(tracee, ORIGINAL, length_reg);
	if (pointer == 0 || size < sizeof(sa_family_t))
		return false;
	if (size > sizeof(*addr))
		size = sizeof(*addr);
	memset(addr, 0, sizeof(*addr));
	if (read_data(tracee, addr, pointer, size) < 0)
		return false;
	*length = size;
	return true;
}

/* Whether this Linux may reach @addr: 0, or -errno.  */
static int check_destination(const Config *config, const struct sockaddr_storage *addr, socklen_t length)
{
	char key[256];
	unsigned port;

	if (addr->ss_family == AF_UNIX) {
		const struct sockaddr_un *un = (const struct sockaddr_un *) addr;
		size_t name_length = length - offsetof(struct sockaddr_un, sun_path);
		if (length > offsetof(struct sockaddr_un, sun_path) && un->sun_path[0] == '\0') {
			key_of_abstract(key, sizeof(key), un->sun_path + 1, name_length - 1);
			return registry_has(config, key) ? 0 : -ECONNREFUSED;
		}
		return 0;	/* a path: PRoot keeps it inside this Linux.  */
	}

	switch (kind_of(addr, length, &port)) {
	case ADDR_LOCAL:
		key_of_port(key, sizeof(key), port);
		return registry_has(config, key) ? 0 : -ECONNREFUSED;
	case ADDR_PRIVATE:
		return -ENETUNREACH;
	default:
		return 0;
	}
}

/* After a successful bind(2): note what this Linux now listens on.  */
static void note_bound(const Config *config, const struct sockaddr_storage *addr, socklen_t length)
{
	char key[256];
	unsigned port;

	if (addr->ss_family == AF_UNIX) {
		const struct sockaddr_un *un = (const struct sockaddr_un *) addr;
		size_t name_length = length - offsetof(struct sockaddr_un, sun_path);
		if (length > offsetof(struct sockaddr_un, sun_path) && un->sun_path[0] == '\0') {
			key_of_abstract(key, sizeof(key), un->sun_path + 1, name_length - 1);
			registry_add(config, key);
		}
		return;
	}
	if (kind_of(addr, length, &port) != ADDR_OTHER && port != 0) {
		key_of_port(key, sizeof(key), port);
		registry_add(config, key);
	}
}

/* ---- syscalls --------------------------------------------------------------------- */

static int on_enter(Tracee *tracee, const Config *config)
{
	struct sockaddr_storage addr;
	socklen_t length;

	switch (get_sysnum(tracee, ORIGINAL)) {
	case PR_kill:
		return check_pid(tracee, (long) (int) peek_reg(tracee, ORIGINAL, SYSARG_1), true);
	case PR_tkill:
	case PR_pidfd_open:
	case PR_process_vm_readv:
	case PR_process_vm_writev:
	case PR_kcmp:
		return check_pid(tracee, (long) (int) peek_reg(tracee, ORIGINAL, SYSARG_1), false);
	case PR_tgkill:
		return check_pid(tracee, (long) (int) peek_reg(tracee, ORIGINAL, SYSARG_1), false);
	case PR_rt_sigqueueinfo:
	case PR_rt_tgsigqueueinfo:
		return check_pid(tracee, (long) (int) peek_reg(tracee, ORIGINAL, SYSARG_1), false);

	case PR_connect:
		if (read_sockaddr(tracee, SYSARG_2, SYSARG_3, &addr, &length))
			return check_destination(config, &addr, length);
		return 0;
	case PR_sendto:
		if (read_sockaddr(tracee, SYSARG_5, SYSARG_6, &addr, &length))
			return check_destination(config, &addr, length);
		return 0;
	case PR_sendmsg: {
		/* struct msghdr starts with msg_name and msg_namelen.  */
		struct { word_t name; uint32_t name_length; } header;
		word_t pointer = peek_reg(tracee, ORIGINAL, SYSARG_2);
		if (pointer == 0 || read_data(tracee, &header, pointer, sizeof(header)) < 0)
			return 0;
		if (header.name == 0 || header.name_length < sizeof(sa_family_t))
			return 0;
		length = header.name_length > sizeof(addr) ? sizeof(addr) : header.name_length;
		memset(&addr, 0, sizeof(addr));
		if (read_data(tracee, &addr, header.name, length) < 0)
			return 0;
		return check_destination(config, &addr, length);
	}
	default:
		return 0;
	}
}

static void on_exit_syscall(Tracee *tracee, const Config *config)
{
	struct sockaddr_storage addr;
	socklen_t length;

	if (get_sysnum(tracee, ORIGINAL) != PR_bind)
		return;
	if ((int) peek_reg(tracee, CURRENT, SYSARG_RESULT) != 0)
		return;
	if (read_sockaddr(tracee, SYSARG_2, SYSARG_3, &addr, &length))
		note_bound(config, &addr, length);
}

/* /proc/<pid> of a process that is not of this Linux: not found.  */
static int check_proc_path(const Tracee *tracee, const char *path)
{
	const char *rest;
	char *end;
	long pid;

	if (strncmp(path, "/proc/", 6) != 0)
		return 0;
	rest = path + 6;
	if (*rest < '0' || *rest > '9')
		return 0;
	pid = strtol(rest, &end, 10);
	if (*end != '\0' && *end != '/')
		return 0;
	return is_ours(tracee, pid) ? 0 : -ENOENT;
}

int owlex_isolate_callback(Extension *extension, ExtensionEvent event, intptr_t data1, intptr_t data2 UNUSED)
{
	switch (event) {
	case INITIALIZATION: {
		static FilteredSysnum filtered_sysnums[] = {
			{ PR_kill,		0 },
			{ PR_tkill,		0 },
			{ PR_tgkill,		0 },
			{ PR_rt_sigqueueinfo,	0 },
			{ PR_rt_tgsigqueueinfo,	0 },
			{ PR_pidfd_open,	0 },
			{ PR_process_vm_readv,	0 },
			{ PR_process_vm_writev,	0 },
			{ PR_kcmp,		0 },
			{ PR_connect,		0 },
			{ PR_sendto,		0 },
			{ PR_sendmsg,		0 },
			{ PR_bind,		FILTER_SYSEXIT },
			FILTERED_SYSNUM_END,
		};
		Config *config;
		const char *registry = (const char *) data1;

		if (registry == NULL || registry[0] == '\0')
			return -1;
		config = talloc_zero(extension, Config);
		if (config == NULL)
			return -1;
		config->registry = talloc_strdup(config, registry);
		extension->config = config;
		extension->filtered_sysnums = filtered_sysnums;
		return 0;
	}

	case INHERIT_PARENT:
		return 0;	/* children share the configuration.  */

	case SYSCALL_ENTER_END: {
		Tracee *tracee = TRACEE(extension);
		return on_enter(tracee, talloc_get_type_abort(extension->config, Config));
	}

	case SYSCALL_EXIT_END: {
		Tracee *tracee = TRACEE(extension);
		on_exit_syscall(tracee, talloc_get_type_abort(extension->config, Config));
		return 0;
	}

	case TRANSLATED_PATH: {
		Tracee *tracee = TRACEE(extension);
		return check_proc_path(tracee, (const char *) data1);
	}

	default:
		return 0;
	}
}
