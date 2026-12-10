/* Droide's opt-in storage namespace for local user shells. See binding.c.
 * SPDX-License-Identifier: GPL-2.0-or-later */
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>

struct droide_volume {
	struct droide_volume *next;
	bool canonical;
	char path[];
};

static struct {
	bool initialized;
	char locations[PATH_MAX];
	char index[PATH_MAX];
	int descriptor;
	struct stat identity;
	struct droide_volume *volumes;
	struct droide_volume *primary;
	Binding result;
	Binding denied;
} storage = { .descriptor = -1 };

static bool path_under(const char *path, const char *root)
{
	size_t n = strlen(root);
	return strncmp(path, root, n) == 0 && (path[n] == '\0' || path[n] == '/');
}

static bool volume_root(const char *path)
{
	const char *component;
	if (strncmp(path, "/storage/", 9) != 0 || path_under(path, "/storage/self") ||
			strcmp(path, "/storage/emulated") == 0)
		return false;
	for (component = path + 9; ; ) {
		size_t length = strcspn(component, "/");
		if (length == 0 || (length == 1 && component[0] == '.') ||
				(length == 2 && !strncmp(component, "..", 2)))
			return false;
		for (size_t i = 0; i < length; i++) {
			unsigned char c = component[i];
			if (c < ' ' || c == ':' || c == '\\') return false;
		}
		if (!component[length]) return true;
		component += length + 1;
	}
}

static void clear_storage(void)
{
	while (storage.volumes != NULL) {
		struct droide_volume *old = storage.volumes;
		storage.volumes = old->next;
		free(old);
	}
	storage.primary = NULL;
	if (storage.descriptor >= 0) close(storage.descriptor);
	storage.descriptor = -1;
}

/* Writers atomically rename an immutable file. Holding its descriptor prevents
 * inode reuse. Missing, malformed and unreadable publications all revoke access. */
static void refresh_storage(void)
{
	struct stat state;
	FILE *file;
	char line[PATH_MAX + 4];
	if (lstat(storage.locations, &state) < 0 || !S_ISREG(state.st_mode)) {
		clear_storage();
		return;
	}
	if (storage.descriptor >= 0 && state.st_dev == storage.identity.st_dev &&
			state.st_ino == storage.identity.st_ino)
		return;
	clear_storage();
	int fd = open(storage.locations, O_RDONLY | O_NONBLOCK | O_NOFOLLOW | O_CLOEXEC);
	if (fd < 0) return;
	if (fstat(fd, &storage.identity) < 0 || !S_ISREG(storage.identity.st_mode) ||
			(file = fdopen(fd, "r")) == NULL) {
		close(fd);
		return;
	}
	while (fgets(line, sizeof(line), file) != NULL) {
		size_t len = strlen(line);
		if (len < 4 || line[len - 1] != '\n' || line[1] != '\t' ||
				(line[0] != 'S' && line[0] != 'P')) goto invalid;
		line[--len] = '\0';
		const char *path = &line[2];
		if (len - 2 >= PATH_MAX || !volume_root(path)) goto invalid;
		struct droide_volume *v = malloc(sizeof(*v) + strlen(path) + 1);
		if (!v) goto invalid;
		v->canonical = false;
		strcpy(v->path, path);
		v->next = storage.volumes;
		storage.volumes = v;
		if (line[0] == 'P') {
			if (storage.primary) goto invalid;
			storage.primary = v;
		}
	}
	if (ferror(file)) goto invalid;
	storage.descriptor = fcntl(fd, F_DUPFD_CLOEXEC, 0);
	if (storage.descriptor < 0) goto invalid;
	fclose(file);
	return;
invalid:
	fclose(file);
	clear_storage();
}

static Binding *storage_mapping(const char *guest, const char *host)
{
	Binding *b = &storage.result;
	strcpy(b->guest.path, guest);
	b->guest.length = strlen(guest);
	strcpy(b->host.path, host);
	b->host.length = strlen(host);
	b->need_substitution = strcmp(guest, host) != 0;
	return b;
}

/* Android owns the namespace above each mounted volume. Verify the actual
 * root before first admission. A volume which is still mounting can succeed
 * on a later lookup, without rebuilding the manifest or restarting its CLI. */
static Binding *storage_volume(const char *guest, struct droide_volume *volume)
{
	if (!volume) return &storage.denied;
	if (!volume->canonical) {
		char canonical[PATH_MAX];
		if (!realpath(volume->path, canonical) || strcmp(volume->path, canonical))
			return &storage.denied;
		volume->canonical = true;
	}
	return storage_mapping(guest, volume->path);
}

/* PRoot translates path components on its single tracer thread. Mark a lookup
 * as handled even on denial, so it cannot fall back to the guest rootfs or a
 * synthetic directory and report a successful write to the wrong place. */
static Binding *droide_storage_binding(Side side, const char *path)
{
	static const char *const aliases[] = { "/sdcard", "/mnt/sdcard", "/storage/self/primary" };
	if (!storage.initialized) {
		const char *portal = getenv("PROOT_DROIDE_STORAGE_PORTAL");
		storage.initialized = true;
		if (portal && portal[0] == '/' && strlen(portal) + sizeof("/locations") <= PATH_MAX) {
			snprintf(storage.locations, PATH_MAX, "%s/locations", portal);
			snprintf(storage.index, PATH_MAX, "%s/index", portal);
		}
	}
	if (!storage.locations[0]) return NULL;
	if (side == GUEST && path[1] != 's' && path[1] != 'm') return NULL;
	const char *alias = NULL;
	bool device = path_under(path, "/storage");
	if (side == GUEST) {
		for (size_t i = 0; i < sizeof(aliases)/sizeof(*aliases); i++)
			if (path_under(path, aliases[i])) { alias = aliases[i]; break; }
		if (!device && !alias) return NULL;
	} else if (side != HOST || (!device && !path_under(path, storage.index))) {
		return NULL;
	}

	refresh_storage();
	if (alias) return storage_volume(alias, storage.primary);
	if (!device) return storage_mapping("/storage", storage.index);

	struct droide_volume *match = NULL;
	bool ancestor = !strcmp(path, "/storage") ||
			(storage.primary && !strcmp(path, "/storage/self"));
	for (struct droide_volume *v = storage.volumes; v; v = v->next) {
		if (path_under(path, v->path) && (!match || strlen(v->path) > strlen(match->path)))
			match = v;
		if (path_under(v->path, path)) ancestor = true;
	}
	if (match) return storage_volume(match->path, match);
	if (side == GUEST && ancestor) return storage_mapping("/storage", storage.index);
	return &storage.denied;
}
