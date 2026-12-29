#define _GNU_SOURCE
#include "appwatch.h"

#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <sys/inotify.h>
#include <unistd.h>

/* In an applications/ folder: a .desktop file came (a link, as Flatpak exports them, or a rename, as dpkg puts
 * them in place), went or was written. */
#define NAME_EVENTS (IN_CREATE | IN_DELETE | IN_MOVED_FROM | IN_MOVED_TO | IN_CLOSE_WRITE)
/* In the parent of a missing folder: a folder came, maybe the next step down to it. */
#define FOLDER_IN_EVENTS (IN_CREATE | IN_MOVED_TO)
/* The watched folder itself went away (IN_IGNORED follows, and the kernel has dropped the watch). */
#define SELF_EVENTS (IN_DELETE_SELF | IN_MOVE_SELF | IN_IGNORED)
/* IN_MASK_ADD: a folder two containers watch keeps both masks (they are the same anyway). */
#define WATCH_MASK (NAME_EVENTS | IN_DELETE_SELF | IN_MOVE_SELF | IN_ONLYDIR | IN_MASK_ADD)
#define EVENT_BUFFER 16384

int app_watch_init(struct app_watch *w)
{
	memset(w, 0, sizeof *w);
	w->fd = inotify_init1(IN_NONBLOCK | IN_CLOEXEC);
	return w->fd < 0 ? -1 : 0;
}

/* Closing the instance drops every watch. */
void app_watch_close(struct app_watch *w)
{
	if (w->fd >= 0)
		close(w->fd);
	w->fd = -1;
}

int app_watch_find(const struct app_watch *w, const char *name)
{
	for (int i = 0; i < APP_WATCH_SLOTS; i++)
		if (*w->names[i] && !strcmp(w->names[i], name))
			return i;
	return -1;
}

static int find_free_slot(const struct app_watch *w)
{
	for (int i = 0; i < APP_WATCH_SLOTS; i++)
		if (!*w->names[i])
			return i;
	return -1;
}

static int is_wd_shared(const struct app_watch *w, int wd, int slot)
{
	for (int i = 0; i < w->entry_count; i++)
		if (w->entries[i].wd == wd && w->entries[i].slot != slot)
			return 1;
	return 0;
}

/* Takes the slot's entries out; a watch no other container holds leaves inotify too. Entries between kept and i are
 * either the slot's own (skipped by is_wd_shared) or copies of other slots' entries still in the list, so the
 * check sees the truth while the list shrinks. */
static void drop_entries(struct app_watch *w, int slot)
{
	int kept = 0;
	for (int i = 0; i < w->entry_count; i++) {
		struct app_watch_entry e = w->entries[i];
		if (e.slot != slot) {
			w->entries[kept++] = e;
			continue;
		}
		if (!is_wd_shared(w, e.wd, slot))
			inotify_rm_watch(w->fd, e.wd);
	}
	w->entry_count = kept;
	w->targets[slot] = 0;
}

/* path's last component off ("/a/b" -> "/a", "/a" -> "/"); false at the root. */
static int strip_last(char *path)
{
	char *slash = strrchr(path, '/');
	if (!slash || (slash == path && !path[1]))
		return 0;
	slash[slash == path] = 0;
	return 1;
}

/* The folder at path as an O_PATH fd, or else its nearest parent that exists (is_target then false). */
static int open_nearest(const struct app_places *p, const char *path, int *is_target)
{
	char at[APP_DIR_MAX];
	snprintf(at, sizeof at, "%s", path);
	*is_target = 1;
	for (;;) {
		int fd = open_app_place(p, at, O_PATH | O_DIRECTORY);
		if (fd >= 0 || errno != ENOENT || !strip_last(at))
			return fd;
		*is_target = 0;
	}
}

/* The watch goes on the folder that fd holds, whatever path led there. */
static int watch_open_folder(const struct app_watch *w, int fd)
{
	char proc[64];
	snprintf(proc, sizeof proc, "/proc/self/fd/%d", fd);
	return inotify_add_watch(w->fd, proc, WATCH_MASK);
}

static void add_entry(struct app_watch *w, int slot, int wd, int is_target)
{
	if (wd < 0 || w->entry_count >= APP_WATCH_ENTRIES)
		return;
	w->entries[w->entry_count++] = (struct app_watch_entry){ wd, slot, is_target };
	w->targets[slot] += is_target;
}

int app_watch_add(struct app_watch *w, const char *name, const struct app_places *places)
{
	static char dirs[APP_DIRS_MAX][APP_DIR_MAX];
	int slot = app_watch_find(w, name);
	if (slot < 0)
		slot = find_free_slot(w);
	if (slot < 0)
		return -1;
	drop_entries(w, slot);
	snprintf(w->names[slot], sizeof w->names[slot], "%s", name);
	int n = list_app_dirs(places, dirs, APP_DIRS_MAX);
	for (int i = 0; i < n; i++) {
		int is_target = 0;
		int fd = open_nearest(places, dirs[i], &is_target);
		if (fd < 0)
			continue;
		add_entry(w, slot, watch_open_folder(w, fd), is_target);
		close(fd);
	}
	return slot;
}

void app_watch_remove(struct app_watch *w, int slot)
{
	drop_entries(w, slot);
	*w->names[slot] = 0;
}

static int is_desktop_name(const struct inotify_event *e)
{
	size_t n = e->len ? strlen(e->name) : 0;
	return n > 8 && !strcmp(e->name + n - 8, ".desktop");
}

/* The queue overflowed: anything may have happened to any folder. */
static void mark_all(const struct app_watch *w, int *changed, int *rearm)
{
	for (int i = 0; i < APP_WATCH_SLOTS; i++) {
		changed[i] |= *w->names[i] != 0;
		rearm[i] |= *w->names[i] != 0;
	}
}

/* What one event means for every container that holds its watch. */
static void apply_event(const struct app_watch *w, const struct inotify_event *e, int *changed, int *rearm)
{
	int is_self = (e->mask & SELF_EVENTS) != 0;
	int is_folder_in = (e->mask & FOLDER_IN_EVENTS) && (e->mask & IN_ISDIR);
	for (int i = 0; i < w->entry_count; i++) {
		const struct app_watch_entry *x = &w->entries[i];
		if (x->wd != e->wd)
			continue;
		rearm[x->slot] |= is_self || (!x->is_target && is_folder_in);
		changed[x->slot] |= x->is_target && (is_self || is_desktop_name(e));
	}
}

void app_watch_read(struct app_watch *w, int *changed, int *rearm)
{
	static char buf[EVENT_BUFFER] __attribute__((aligned(__alignof__(struct inotify_event))));
	ssize_t n;
	while ((n = read(w->fd, buf, sizeof buf)) > 0) {
		for (char *p = buf; p + sizeof(struct inotify_event) <= buf + n;) {
			const struct inotify_event *e = (const struct inotify_event *)p;
			if (e->mask & IN_Q_OVERFLOW)
				mark_all(w, changed, rearm);
			else
				apply_event(w, e, changed, rearm);
			p += sizeof *e + e->len;
		}
	}
}
