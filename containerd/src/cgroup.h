/*
 * A container's cgroup v2 group, <cgroup root>/pc-containers/u<userId>-<name>: it holds every process of
 * the container, so it is also how the daemon knows a container runs and finds its init.
 */
#pragma once
#include <stddef.h>

struct cgroup_stats {
	int has_memory, has_cpu, has_pids;
	unsigned long long memory_bytes, cpu_usec, pids;
};

/*
 * Who goes first when memory runs out (README, "Memory"). Every process of a container gets this oom_score_adj, the
 * one of Android's background services (SERVICE_B_ADJ): the kernel's OOM killer takes Linux programs before Android's
 * previous, home, perceptible and visible apps, and after its cached ones. Without it they inherit init's -1000 and
 * are never chosen, so Android's own apps and the compositor die in their place.
 */
#define CONTAINER_OOM_SCORE_ADJ 800

/* memory.high (above it the group's programs are slowed down and reclaimed) and memory.max (above it the kernel kills
 * the group's biggest program) for the containers. */
struct memory_limits {
	unsigned long long high, max;
};

/* Linux programs together may use the RAM but what Android keeps: a quarter of it, at least 1.5 GiB and at most 4 GiB,
 * before memory.high; half of that before memory.max. A machine with less than that keeps half and three quarters. */
void build_memory_limits(unsigned long long total_bytes, struct memory_limits *out);
/* MemTotal of a /proc/meminfo text, in bytes; -1 when it has none. */
int parse_mem_total(const char *meminfo, unsigned long long *bytes);
/* memory.high and memory.max of the group, from the RAM in <proc>/meminfo. Only into a real cgroup: nothing is made
 * where the files do not exist (host trials, a kernel without the memory controller). */
void apply_memory_limits(const char *cgroup_dir, const char *proc);
/* The calling process's oom_score_adj (its children inherit it); -1 when it cannot be written. */
int set_oom_score_adj(int value);

/* A container whose init is systemd (README, "systemd") owns its group (delegation) and makes groups below it;
 * systemd moves itself to init.scope, and the processes the daemon starts go to this group of their own. */
#define SESSION_SUBGROUP "pc-session"
#define SUBGROUP_DEPTH_MAX 4

void build_cgroup_dir(const char *cgroup_root, unsigned user, const char *name, char *out, size_t cap);
/* Gives the group to the container's root (id_base), as systemd's delegation asks: the folder, cgroup.procs,
 * cgroup.subtree_control and cgroup.threads. -1 when one could not be given. */
int delegate_cgroup(const char *cgroup_dir, unsigned id_base);
/* Whether the group and the groups below it have no process: cgroup.events' populated, else cgroup.procs. */
int is_group_empty(const char *cgroup_dir);
/* rmdir of the groups below the group (deepest first) and of the group; rmdir's result for the group itself. */
int remove_group_tree(const char *cgroup_dir);
/* usage_usec of a cpu.stat text. */
int parse_cpu_usage(const char *text, unsigned long long *usec);
/* The group's process whose pid inside its pid namespace is 1, looked for in the groups below it too (systemd's
 * init.scope); -1 when none (the container is stopped). */
int find_init_pid(const char *cgroup_dir, const char *proc);
/* The base name of argv[0] of each process of the group and the groups below it (cgroup.procs order), each followed
 * by '\n', into out; the number of names, or -1 when the group cannot be read. Names that do not fit are left out. */
int list_group_programs(const char *cgroup_dir, const char *proc, char *out, size_t cap);
/* Whether a process of the group or the groups below it runs program (argv[0]'s base name) with no argument that
 * ends with one of excluded (NULL-ended): a session dbus-daemon, not the system's (--system). */
int has_group_program_without(const char *cgroup_dir, const char *proc, const char *program, const char *const *excluded);
/* The pid of a host process inside its own pid namespace (last NSpid field); -1 when unknown. */
int find_ns_pid(const char *proc, int pid);
void read_cgroup_stats(const char *cgroup_dir, struct cgroup_stats *s);
/* Bytes of disk the files below dir use (allocated blocks), hard links counted once, links not followed. */
unsigned long long find_disk_usage(const char *dir);
