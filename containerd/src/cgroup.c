#define _GNU_SOURCE
#include "cgroup.h"

#include <dirent.h>
#include <fcntl.h>
#include <ftw.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#include "util.h"

#define PROCS_MAX 65536

void build_cgroup_dir(const char *cgroup_root, unsigned user, const char *name, char *out, size_t cap)
{
	snprintf(out, cap, "%s/pc-containers/u%u-%s", cgroup_root, user, name);
}

/* The number after "key " at the start of a line. */
static int find_keyed_number(const char *text, const char *key, unsigned long long *out)
{
	size_t len = strlen(key);
	for (const char *line = text; line; line = strchr(line, '\n'), line = line ? line + 1 : NULL) {
		if (strncmp(line, key, len) || (line[len] != ' ' && line[len] != '\t'))
			continue;
		char *end = NULL;
		*out = strtoull(line + len + 1, &end, 10);
		return end > line + len + 1 ? 0 : -1;
	}
	return -1;
}

int parse_cpu_usage(const char *text, unsigned long long *usec)
{
	return find_keyed_number(text, "usage_usec", usec);
}

int find_ns_pid(const char *proc, int pid)
{
	char path[PATH_MAX], text[4096];
	snprintf(path, sizeof path, "%s/%d/status", proc, pid);
	if (read_text_file(path, text, sizeof text))
		return -1;
	const char *line = strncmp(text, "NSpid:", 6) ? strstr(text, "\nNSpid:") : text;
	if (!line)
		return -1;
	line += *line == '\n';
	const char *end = strchr(line, '\n');
	const char *last = line + 6;
	for (const char *p = line + 6; *p && p != end; p++)
		last = *p == '\t' || *p == ' ' ? p + 1 : last;
	return atoi(last);
}

/* ---- memory ----------------------------------------------------------------------------- */

#define GIB (1024ULL * 1024 * 1024)
#define ANDROID_SHARE_MIN (3 * GIB / 2)
#define ANDROID_SHARE_MAX (4 * GIB)

void build_memory_limits(unsigned long long total_bytes, struct memory_limits *out)
{
	unsigned long long share = total_bytes / 4;
	share = share < ANDROID_SHARE_MIN ? ANDROID_SHARE_MIN : share > ANDROID_SHARE_MAX ? ANDROID_SHARE_MAX : share;
	int is_small = total_bytes <= share;
	out->high = is_small ? total_bytes / 2 : total_bytes - share;
	out->max = is_small ? total_bytes / 4 * 3 : total_bytes - share / 2;
}

int parse_mem_total(const char *meminfo, unsigned long long *bytes)
{
	unsigned long long kib = 0;
	if (find_keyed_number(meminfo, "MemTotal:", &kib) || !kib)
		return -1;
	*bytes = kib * 1024;
	return 0;
}

/* A control file of a group, written in place: cgroupfs takes no new files and no renames. */
static int write_control(const char *dir, const char *leaf, unsigned long long value)
{
	char path[PATH_MAX], text[32];
	snprintf(path, sizeof path, "%s/%s", dir, leaf);
	snprintf(text, sizeof text, "%llu\n", value);
	int fd = open(path, O_WRONLY | O_CLOEXEC | O_NOFOLLOW);
	if (fd < 0)
		return -1;
	int failed = write(fd, text, strlen(text)) != (ssize_t)strlen(text);
	close(fd);
	return failed ? -1 : 0;
}

void apply_memory_limits(const char *cgroup_dir, const char *proc)
{
	char path[PATH_MAX], text[4096];
	unsigned long long total = 0;
	struct memory_limits limits;
	snprintf(path, sizeof path, "%s/meminfo", proc);
	if (read_text_file(path, text, sizeof text) || parse_mem_total(text, &total))
		return;
	build_memory_limits(total, &limits);
	if (write_control(cgroup_dir, "memory.max", limits.max) | write_control(cgroup_dir, "memory.high", limits.high))
		fprintf(stderr, "pc-containerd: %s: no memory limits\n", cgroup_dir);
}

int set_oom_score_adj(int value)
{
	char text[16];
	snprintf(text, sizeof text, "%d\n", value);
	int fd = open("/proc/self/oom_score_adj", O_WRONLY | O_CLOEXEC);
	if (fd < 0)
		return -1;
	int failed = write(fd, text, strlen(text)) != (ssize_t)strlen(text);
	close(fd);
	return failed ? -1 : 0;
}

/* ---- processes ---------------------------------------------------------------------------- */

static int read_procs(const char *cgroup_dir, char *text, size_t cap)
{
	char path[PATH_MAX];
	snprintf(path, sizeof path, "%s/cgroup.procs", cgroup_dir);
	return read_text_file(path, text, cap);
}

/* The groups right below dir, each as a path, until visit returns non-zero (which is returned). */
static int visit_subgroups(const char *dir, int depth, int (*visit)(const char *dir, int depth, void *ctx), void *ctx)
{
	char path[PATH_MAX];
	int found = 0;
	DIR *d = depth < SUBGROUP_DEPTH_MAX ? opendir(dir) : NULL;
	for (struct dirent *e; d && !found && (e = readdir(d));) {
		if (e->d_type != DT_DIR || e->d_name[0] == '.')
			continue;
		snprintf(path, sizeof path, "%s/%.200s", dir, e->d_name);
		found = visit(path, depth + 1, ctx);
	}
	if (d)
		closedir(d);
	return found;
}

static int find_init_in(const char *dir, int depth, void *ctx)
{
	static char text[PROCS_MAX];
	const char *proc = ctx;
	if (read_procs(dir, text, sizeof text))
		return 0;
	for (char *save = NULL, *tok = strtok_r(text, "\n", &save); tok; tok = strtok_r(NULL, "\n", &save))
		if (find_ns_pid(proc, atoi(tok)) == 1)
			return atoi(tok);
	return visit_subgroups(dir, depth, find_init_in, ctx);
}

int find_init_pid(const char *cgroup_dir, const char *proc)
{
	int pid = find_init_in(cgroup_dir, 0, (void *)proc);
	return pid > 0 ? pid : -1;
}

int delegate_cgroup(const char *cgroup_dir, unsigned id_base)
{
	static const char *const FILES[] = { "", "/cgroup.procs", "/cgroup.subtree_control", "/cgroup.threads" };
	char path[PATH_MAX];
	int failed = 0;
	for (size_t i = 0; i < sizeof FILES / sizeof *FILES; i++) {
		snprintf(path, sizeof path, "%s%s", cgroup_dir, FILES[i]);
		failed |= chown(path, id_base, id_base);
	}
	return failed ? -1 : 0;
}

static int remove_subgroup(const char *dir, int depth, void *ctx)
{
	(void)ctx;
	visit_subgroups(dir, depth, remove_subgroup, NULL);
	rmdir(dir);
	return 0;
}

int remove_group_tree(const char *cgroup_dir)
{
	visit_subgroups(cgroup_dir, 0, remove_subgroup, NULL);
	return rmdir(cgroup_dir);
}

int is_group_empty(const char *cgroup_dir)
{
	char path[PATH_MAX], text[256];
	snprintf(path, sizeof path, "%s/cgroup.events", cgroup_dir);
	if (!read_text_file(path, text, sizeof text)) {
		const char *populated = strstr(text, "populated ");
		return populated && populated[10] == '0';
	}
	snprintf(path, sizeof path, "%s/cgroup.procs", cgroup_dir);
	return read_text_file(path, text, sizeof text) || !*text;
}

/* argv[0]'s base name of a process; "" when it ended or has none (a kernel thread). */
static void read_program(const char *proc, const char *pid, char *out, size_t cap)
{
	char path[PATH_MAX], cmdline[PATH_MAX];
	snprintf(path, sizeof path, "%s/%s/cmdline", proc, pid);
	*out = 0;
	if (read_text_file(path, cmdline, sizeof cmdline))
		return;
	const char *slash = strrchr(cmdline, '/');
	snprintf(out, cap, "%s", slash ? slash + 1 : cmdline);
}

struct program_list {
	const char *proc;
	char *out;
	size_t cap, used;
	int count;
};

static int add_group_programs(const char *dir, int depth, void *ctx)
{
	static char text[PROCS_MAX];
	char name[NAME_MAX + 1];
	struct program_list *l = ctx;
	if (read_procs(dir, text, sizeof text))
		return 0;
	for (char *save = NULL, *tok = strtok_r(text, "\n", &save); tok; tok = strtok_r(NULL, "\n", &save)) {
		read_program(l->proc, tok, name, sizeof name);
		size_t len = strlen(name);
		if (!len || l->used + len + 2 > l->cap)
			continue;
		l->used += (size_t)snprintf(l->out + l->used, l->cap - l->used, "%s\n", name);
		l->count++;
	}
	return visit_subgroups(dir, depth, add_group_programs, ctx);
}

struct program_search {
	const char *proc;
	const char *program;
	const char *const *excluded; /* NULL ends it */
};

/* An argument that ends with one of the excluded words ("--system", "/system.conf"). */
static int is_excluded_arg(const char *arg, const char *const *excluded)
{
	size_t n = strlen(arg);
	for (const char *const *w = excluded; *w; w++) {
		size_t m = strlen(*w);
		if (n >= m && !strcmp(arg + n - m, *w))
			return 1;
	}
	return 0;
}

/* cmdline holds n bytes of NUL-separated arguments, the last one ended too. */
static int is_wanted_cmdline(const char *cmdline, size_t n, const struct program_search *s)
{
	const char *slash = strrchr(cmdline, '/');
	if (strcmp(slash ? slash + 1 : cmdline, s->program))
		return 0;
	for (const char *a = cmdline + strlen(cmdline) + 1; a < cmdline + n; a += strlen(a) + 1)
		if (is_excluded_arg(a, s->excluded))
			return 0;
	return 1;
}

static int find_wanted_program(const char *dir, int depth, void *ctx)
{
	static char text[PROCS_MAX];
	char path[PATH_MAX], cmdline[4096];
	const struct program_search *s = ctx;
	if (read_procs(dir, text, sizeof text))
		return 0;
	for (char *save = NULL, *tok = strtok_r(text, "\n", &save); tok; tok = strtok_r(NULL, "\n", &save)) {
		snprintf(path, sizeof path, "%s/%s/cmdline", s->proc, tok);
		int fd = open(path, O_RDONLY | O_CLOEXEC);
		ssize_t n = fd >= 0 ? read(fd, cmdline, sizeof cmdline - 1) : -1;
		if (fd >= 0)
			close(fd);
		if (n <= 0)
			continue;
		cmdline[n] = 0;
		if (is_wanted_cmdline(cmdline, (size_t)n, s))
			return 1;
	}
	return visit_subgroups(dir, depth, find_wanted_program, ctx);
}

int has_group_program_without(const char *cgroup_dir, const char *proc, const char *program, const char *const *excluded)
{
	struct program_search s = { proc, program, excluded };
	return find_wanted_program(cgroup_dir, 0, &s) > 0;
}

int list_group_programs(const char *cgroup_dir, const char *proc, char *out, size_t cap)
{
	static char text[PROCS_MAX];
	struct program_list l = { proc, out, cap, 0, 0 };
	if (read_procs(cgroup_dir, text, sizeof text) || !cap)
		return -1;
	*out = 0;
	add_group_programs(cgroup_dir, 0, &l);
	return l.count;
}

static int read_number_file(const char *dir, const char *leaf, unsigned long long *out)
{
	char path[PATH_MAX], text[64], *end = NULL;
	snprintf(path, sizeof path, "%s/%s", dir, leaf);
	if (read_text_file(path, text, sizeof text))
		return -1;
	*out = strtoull(text, &end, 10);
	return end > text ? 0 : -1;
}

static int count_procs(const char *cgroup_dir, unsigned long long *out)
{
	static char text[PROCS_MAX];
	if (read_procs(cgroup_dir, text, sizeof text))
		return -1;
	*out = 0;
	for (const char *p = text; *p; p++)
		*out += *p == '\n';
	return 0;
}

void read_cgroup_stats(const char *cgroup_dir, struct cgroup_stats *s)
{
	char path[PATH_MAX], text[4096];
	*s = (struct cgroup_stats){ 0 };
	s->has_memory = !read_number_file(cgroup_dir, "memory.current", &s->memory_bytes);
	snprintf(path, sizeof path, "%s/cpu.stat", cgroup_dir);
	s->has_cpu = !read_text_file(path, text, sizeof text) && !parse_cpu_usage(text, &s->cpu_usec);
	s->has_pids = !read_number_file(cgroup_dir, "pids.current", &s->pids) || !count_procs(cgroup_dir, &s->pids);
}

/* ---- disk usage ----------------------------------------------------------------------- */

#define SEEN_MAX 65536

static struct {
	unsigned long long bytes;
	struct {
		dev_t dev;
		ino_t ino;
	} seen[SEEN_MAX];
	size_t count;
} usage;

static int is_seen(const struct stat *st)
{
	for (size_t i = 0; i < usage.count; i++)
		if (usage.seen[i].dev == st->st_dev && usage.seen[i].ino == st->st_ino)
			return 1;
	if (usage.count < SEEN_MAX) {
		usage.seen[usage.count].dev = st->st_dev;
		usage.seen[usage.count++].ino = st->st_ino;
	}
	return 0;
}

static int add_usage(const char *path, const struct stat *st, int type, struct FTW *ftw)
{
	(void)path, (void)type, (void)ftw;
	if (st->st_nlink > 1 && !S_ISDIR(st->st_mode) && is_seen(st))
		return 0;
	usage.bytes += (unsigned long long)st->st_blocks * 512;
	return 0;
}

unsigned long long find_disk_usage(const char *dir)
{
	usage.bytes = 0;
	usage.count = 0;
	nftw(dir, add_usage, 32, FTW_PHYS | FTW_MOUNT);
	return usage.bytes;
}
