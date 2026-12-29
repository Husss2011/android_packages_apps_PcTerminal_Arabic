/*
 * The applications/ folders of running containers, watched with inotify for watch_apps (PROTOCOL.md): the folders the
 * apps request reads (desktop.h, list_app_dirs). Each folder is opened as apps opens it, through the rootfs or the home
 * (inroot.h), and the watch is put on that open folder (/proc/self/fd/N), so a link in a container never makes the
 * daemon watch a host folder. A folder that does not exist yet is waited for on its nearest parent that does.
 *
 * Containers that share a folder (the home of every container without an own home is Android's storage) share its
 * inotify watch: the kernel gives one watch per folder, and every container that has it hears of a change.
 */
#pragma once
#include "desktop.h"

#define APP_WATCH_SLOTS 64
#define APP_WATCH_ENTRIES (APP_WATCH_SLOTS * APP_DIRS_MAX)

struct app_watch_entry {
	int wd;
	int slot;
	int is_target; /* the applications/ folder itself; else the nearest parent of a missing one */
};

struct app_watch {
	int fd; /* the inotify instance */
	char names[APP_WATCH_SLOTS][32]; /* the container of each slot, "" when free */
	int targets[APP_WATCH_SLOTS];    /* applications/ folders that exist and are watched */
	struct app_watch_entry entries[APP_WATCH_ENTRIES];
	int entry_count;
};

/* -1 when inotify cannot be had. */
int app_watch_init(struct app_watch *w);
void app_watch_close(struct app_watch *w);
/* The slot of the container, -1 when it is not watched. */
int app_watch_find(const struct app_watch *w, const char *name);
/* Watches the container's folders, again from scratch when it has a slot (after a folder came or went); the slot,
 * -1 when every slot is taken. */
int app_watch_add(struct app_watch *w, const char *name, const struct app_places *places);
void app_watch_remove(struct app_watch *w, int slot);
/* Reads what inotify has: changed[slot] is set for a container whose apps may have changed (a .desktop file came, went
 * or was written, or an applications/ folder went away), rearm[slot] for one whose folders came or went (call
 * app_watch_add again; when targets grew, its apps may have changed too). Both arrays have APP_WATCH_SLOTS items. */
void app_watch_read(struct app_watch *w, int *changed, int *rearm);
