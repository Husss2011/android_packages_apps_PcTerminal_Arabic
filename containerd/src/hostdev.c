#define _GNU_SOURCE
#include "hostdev.h"

#include <dirent.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "media.h"
#include "nodes.h"
#include "util.h"

#define BTN_JOYSTICK_FIRST 0x120u
#define BTN_GAMEPAD_LAST 0x13fu
#define INPUT_PREFIX "/dev/input/"
#define KVM_PATH "/dev/kvm"
#define KFD_PATH "/dev/kfd"
#define CAPS_MAX 512
#define ATTACH_BATCH 24 /* one sync_nodes batch holds 32 */
#define SOURCE_MAX 256
#define CLASS_NAME_MAX 24

/* A switch of the person's (features, per Android user) and the container's class (container_devices) both on. */
static int wants_kvm(const struct pc_features *f, const struct device_classes *d) { return f->kvm && d->is_on[DEVICE_KVM]; }
static int wants_kfd(const struct pc_features *f, const struct device_classes *d) { return f->kfd && d->is_on[DEVICE_KFD]; }
static int wants_uinput(const struct pc_features *f, const struct device_classes *d) { return f->uinput && d->is_on[DEVICE_UINPUT]; }
static int wants_tun(const struct pc_features *f, const struct device_classes *d) { return f->tun && d->is_on[DEVICE_TUN]; }

/* One node per switch: where the container shows it, where the host has it (below env->dev), and the switch. ueventd
 * names a misc device after its sysfs folder, so Android's TUN node is /dev/tun, while programs open /dev/net/tun. */
static const struct {
	const char *target;
	const char *source;
	int (*is_wanted)(const struct pc_features *f, const struct device_classes *d);
} SWITCH_NODES[] = {
	{ KVM_PATH, "/kvm", wants_kvm },
	{ KFD_PATH, "/kfd", wants_kfd },
	{ "/dev/uinput", "/uinput", wants_uinput },
	{ "/dev/net/tun", "/tun", wants_tun },
};
#define SWITCH_NODE_COUNT (sizeof SWITCH_NODES / sizeof *SWITCH_NODES)

static int is_switch_node(const char *path)
{
	for (size_t i = 0; i < SWITCH_NODE_COUNT; i++)
		if (!strcmp(path, SWITCH_NODES[i].target))
			return 1;
	return 0;
}

/* The classes whose nodes are every entry of a sysfs folder with one of these names (README, "Devices"): the node
 * is <dev_prefix><name>. A V4L2 camera has its video and media controller nodes, libcamera's sensors their subdevs. */
static const struct {
	enum device_class device_class;
	const char *sysfs; /* below env->sys */
	const char *dev_prefix;
	const char *names[5];
} CLASS_DIRS[] = {
	{ DEVICE_HIDRAW, "class/hidraw", "/dev/", { "hidraw" } },
	{ DEVICE_SERIAL, "class/tty", "/dev/", { "ttyUSB", "ttyACM" } },
	{ DEVICE_CAMERA, "class/video4linux", "/dev/", { "video", "v4l-subdev" } },
	{ DEVICE_CAMERA, "bus/media/devices", "/dev/", { "media" } },
	{ DEVICE_ALSA, "class/sound", "/dev/snd/", { "controlC", "pcmC", "hwC", "timer", "seq" } },
};
#define CLASS_DIR_COUNT (sizeof CLASS_DIRS / sizeof *CLASS_DIRS)

/* One of the names, then letters and digits only ("pcmC0D3p", "hidraw2", "timer"). */
static int is_class_name(const char *const *names, const char *name)
{
	size_t len = strlen(name);
	if (len >= CLASS_NAME_MAX)
		return 0;
	for (size_t i = 0; i < 5 && names[i]; i++) {
		size_t n = strlen(names[i]);
		if (!strncmp(name, names[i], n) && strspn(name + n, "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789") == len - n)
			return 1;
	}
	return 0;
}

static int is_class_node(const char *path)
{
	for (size_t i = 0; i < CLASS_DIR_COUNT; i++) {
		size_t n = strlen(CLASS_DIRS[i].dev_prefix);
		if (!strncmp(path, CLASS_DIRS[i].dev_prefix, n) && is_class_name(CLASS_DIRS[i].names, path + n))
			return 1;
	}
	return 0;
}

int has_key_bit(const char *caps, unsigned bit)
{
	unsigned per_word = (unsigned)sizeof(unsigned long) * 8, from_right = bit / per_word, words = 1;
	for (const char *p = caps; *p; p++)
		words += *p == ' ';
	if (from_right >= words)
		return 0;
	const char *word = caps;
	for (unsigned skip = words - 1 - from_right; skip && word; skip--) {
		word = strchr(word, ' ');
		word = word ? word + 1 : NULL;
	}
	return word && (strtoul(word, NULL, 16) >> (bit % per_word) & 1);
}

int is_gamepad_keys(const char *caps)
{
	for (unsigned bit = BTN_JOYSTICK_FIRST; bit <= BTN_GAMEPAD_LAST; bit++)
		if (has_key_bit(caps, bit))
			return 1;
	return 0;
}

static int is_digits(const char *s)
{
	size_t n = strspn(s, "0123456789");
	return n >= 1 && n <= 3 && !s[n];
}

/* "event" or "js" followed by one to three digits. */
static int is_input_leaf(const char *name)
{
	return (!strncmp(name, "event", 5) && is_digits(name + 5)) || (!strncmp(name, "js", 2) && is_digits(name + 2));
}

int is_host_node(const char *path)
{
	return is_switch_node(path) || is_class_node(path) || is_usb_node_path(path) ||
	       (!strncmp(path, INPUT_PREFIX, strlen(INPUT_PREFIX)) && is_input_leaf(path + strlen(INPUT_PREFIX)));
}

/* ---- the host ---------------------------------------------------------------------------- */

static void add_node(struct node_set *set, const char *path)
{
	if (set->count < NODES_MAX && strlen(path) < NODE_PATH_MAX)
		snprintf(set->paths[set->count++], NODE_PATH_MAX, "%s", path);
}

static int has_node(const struct node_set *set, const char *path)
{
	for (int i = 0; i < set->count; i++)
		if (!strcmp(set->paths[i], path))
			return 1;
	return 0;
}

/* The host's node of a path inside the container: the same below /dev, but for the switches' own names. */
static void build_source(const struct sys_env *env, const char *path, char *out, size_t cap)
{
	for (size_t i = 0; i < SWITCH_NODE_COUNT; i++)
		if (!strcmp(path, SWITCH_NODES[i].target)) {
			snprintf(out, cap, "%s%s", env->dev, SWITCH_NODES[i].source);
			return;
		}
	snprintf(out, cap, "%s%s", env->dev, path + 4);
}

static int has_host_node(const struct sys_env *env, const char *path)
{
	char source[SOURCE_MAX];
	build_source(env, path, source, sizeof source);
	return !access(source, F_OK);
}

static int has_gamepad_keys(const char *dir)
{
	char path[PATH_MAX], caps[CAPS_MAX];
	snprintf(path, sizeof path, "%s/capabilities/key", dir);
	return !read_text_file(path, caps, sizeof caps) && is_gamepad_keys(caps);
}

/* The event and joystick nodes below one input device's folder that exist in the host's /dev. */
static void add_device_nodes(const struct sys_env *env, const char *dir, struct node_set *out)
{
	char path[NODE_PATH_MAX], source[SOURCE_MAX];
	DIR *d = opendir(dir);
	for (struct dirent *e; d && (e = readdir(d));) {
		if (!is_input_leaf(e->d_name))
			continue;
		snprintf(path, sizeof path, INPUT_PREFIX "%s", e->d_name);
		build_source(env, path, source, sizeof source);
		if (!access(source, F_OK))
			add_node(out, path);
	}
	if (d)
		closedir(d);
}

int list_gamepad_nodes(const struct sys_env *env, struct node_set *out)
{
	char base[PATH_MAX], dir[PATH_MAX + 300];
	out->count = 0;
	if (!env->sys)
		return 0;
	snprintf(base, sizeof base, "%s/class/input", env->sys);
	DIR *d = opendir(base);
	for (struct dirent *e; d && (e = readdir(d));) {
		if (strncmp(e->d_name, "input", 5) || !is_digits(e->d_name + 5))
			continue;
		snprintf(dir, sizeof dir, "%s/%s", base, e->d_name);
		if (has_gamepad_keys(dir))
			add_device_nodes(env, dir, out);
	}
	if (d)
		closedir(d);
	return out->count;
}

int has_host_kvm(const struct sys_env *env) { return has_host_node(env, KVM_PATH); }

int has_host_kfd(const struct sys_env *env) { return has_host_node(env, KFD_PATH); }

void read_host_node_mounts(const char *mountinfo, struct node_set *out)
{
	out->count = 0;
	for (const char *line = mountinfo; line && *line; line = strchr(line, '\n'), line = line ? line + 1 : NULL) {
		const char *end = NULL;
		const char *point = find_mount_point(line, &end);
		char path[NODE_PATH_MAX];
		if (!point || (size_t)(end - point) >= sizeof path)
			continue;
		snprintf(path, sizeof path, "%.*s", (int)(end - point), point);
		if (is_host_node(path) && !has_node(out, path))
			add_node(out, path);
	}
}

/* ---- the container ----------------------------------------------------------------------- */

struct host_plan {
	struct node_spec attach[NODES_MAX];
	char sources[NODES_MAX][SOURCE_MAX];
	const char *detach[NODES_MAX];
	int attach_count, detach_count;
};

/* Every node of one class folder that the host's /dev has. */
static void add_class_nodes(const struct sys_env *env, size_t index, struct node_set *want)
{
	char dir[PATH_MAX], path[NODE_PATH_MAX];
	snprintf(dir, sizeof dir, "%s/%s", env->sys, CLASS_DIRS[index].sysfs);
	DIR *d = opendir(dir);
	for (struct dirent *e; d && (e = readdir(d));) {
		if (!is_class_name(CLASS_DIRS[index].names, e->d_name))
			continue;
		snprintf(path, sizeof path, "%s%.23s", CLASS_DIRS[index].dev_prefix, e->d_name);
		if (has_host_node(env, path) && !has_node(want, path))
			add_node(want, path);
	}
	if (d)
		closedir(d);
}

/* Every USB device but mass storage, whose disks are Android's volumes or go whole with disk_share; a storage device the
 * person shared by hand (usb_share) stays while the class is on. */
static void add_usb_nodes(const struct sys_env *env, const struct node_set *have, struct node_set *want)
{
	static struct usb_device devices[USB_DEVICES_MAX];
	char path[NODE_PATH_MAX];
	int n = list_usb_devices(env, devices, USB_DEVICES_MAX);
	for (int i = 0; i < n; i++) {
		build_usb_node_path(devices[i].bus, devices[i].dev, path, sizeof path);
		int is_kept = !devices[i].is_storage || has_node(have, path);
		if (is_kept && has_host_node(env, path))
			add_node(want, path);
	}
}

static void build_want(const struct sys_env *env, const struct pc_features *f, const struct device_classes *d, const struct node_set *have,
		       struct node_set *want)
{
	want->count = 0;
	if (f->gamepads && d->is_on[DEVICE_INPUT])
		list_gamepad_nodes(env, want);
	for (size_t i = 0; i < SWITCH_NODE_COUNT; i++)
		if (SWITCH_NODES[i].is_wanted(f, d) && has_host_node(env, SWITCH_NODES[i].target))
			add_node(want, SWITCH_NODES[i].target);
	for (size_t i = 0; i < CLASS_DIR_COUNT; i++)
		if (d->is_on[CLASS_DIRS[i].device_class])
			add_class_nodes(env, i, want);
	if (d->is_on[DEVICE_USB])
		add_usb_nodes(env, have, want);
}

/* A node the container shows that the host removed is detached; one the person wants and the container lacks
 * (or shows gone) is attached after it, which is the order sync_nodes works in. */
static void plan_sync(const struct sys_env *env, int init_pid, const struct node_set *want, const struct node_set *have, struct host_plan *p)
{
	for (int i = 0; i < have->count && p->detach_count < NODES_MAX; i++) {
		int is_wanted = has_node(want, have->paths[i]);
		if (!is_wanted || is_node_gone(env, init_pid, have->paths[i]))
			p->detach[p->detach_count++] = have->paths[i];
	}
	for (int i = 0; i < want->count && p->attach_count < NODES_MAX; i++) {
		int is_held = has_node(have, want->paths[i]), is_gone = is_held && is_node_gone(env, init_pid, want->paths[i]);
		if (is_held && !is_gone)
			continue;
		build_source(env, want->paths[i], p->sources[p->attach_count], SOURCE_MAX);
		p->attach[p->attach_count] = (struct node_spec){ p->sources[p->attach_count], want->paths[i] };
		p->attach_count++;
	}
}

void sync_host_devices(const struct sys_env *env, const struct sys_ops *ops, int init_pid, unsigned id_base, const struct pc_features *f,
		       const struct device_classes *d)
{
	static char guest[MOUNTINFO_MAX];
	static struct host_plan plan;
	static struct node_set want, have;
	if (!env->sys || env->is_rootless)
		return;
	int lock = lock_nodes(env);
	if (lock < 0)
		return;
	plan.attach_count = plan.detach_count = 0;
	if (!read_guest_mountinfo(env, init_pid, guest, sizeof guest)) {
		read_host_node_mounts(guest, &have);
		build_want(env, f, d, &have, &want);
		plan_sync(env, init_pid, &want, &have, &plan);
	}
	struct media_spec spec = { init_pid, id_base };
	/* The detaches go with the first batch; the attaches in batches sync_nodes takes. */
	for (int from = 0; from < plan.attach_count || (!from && plan.detach_count); from += ATTACH_BATCH) {
		int count = plan.attach_count - from < ATTACH_BATCH ? plan.attach_count - from : ATTACH_BATCH;
		ops->sync_nodes(env, &spec, plan.attach + from, count > 0 ? count : 0, from ? NULL : plan.detach, from ? 0 : plan.detach_count);
	}
	close(lock);
}
