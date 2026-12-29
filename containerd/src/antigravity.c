#define _GNU_SOURCE
#include "antigravity.h"

#include <fcntl.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#include "accounts.h"
#include "ids.h"
#include "inroot.h"
#include "mounts.h"
#include "util.h"

#define PUBKEY_MAX 8192
#define ACCOUNT_TEXT_MAX (1 << 18)

static int has_pubkey_prefix(const char *s)
{
	static const char *const PREFIXES[] = { "ssh-", "ecdsa-", "sk-" };
	for (size_t i = 0; i < sizeof PREFIXES / sizeof *PREFIXES; i++)
		if (!strncmp(s, PREFIXES[i], strlen(PREFIXES[i])))
			return 1;
	return 0;
}

int read_antigravity_pubkey(const char *app_data_root, unsigned user, char *out, size_t cap)
{
	char path[PATH_MAX], raw[PUBKEY_MAX];
	if (!app_data_root || !*app_data_root || cap < 2)
		return -1;
	snprintf(path, sizeof path, "%s/%u/" ANTIGRAVITY_PUBKEY_REL, app_data_root, user);
	if (read_text_file(path, raw, sizeof raw))
		return -1;
	size_t len = strlen(raw);
	while (len > 0 && (raw[len - 1] == '\n' || raw[len - 1] == '\r' || raw[len - 1] == ' ' || raw[len - 1] == '\t'))
		raw[--len] = 0;
	if (!len || len + 2 > cap || !has_pubkey_prefix(raw))
		return -1;
	for (size_t i = 0; i < len; i++) {
		unsigned char c = (unsigned char)raw[i];
		if (c < 0x20 || c == 0x7f)
			return -1;
	}
	snprintf(out, cap, "%s\n", raw);
	return 0;
}

int build_antigravity_sshd_config(const char *user, char *out, size_t cap)
{
	char allow[128];
	if (user && *user && strcmp(user, ANTIGRAVITY_USER))
		snprintf(allow, sizeof allow, "%s %s", ANTIGRAVITY_USER, user);
	else
		snprintf(allow, sizeof allow, "%s", ANTIGRAVITY_USER);
	int n = snprintf(out, cap,
			 "# pc-containerd writes this file for Google Antigravity (README, \"Antigravity\").\n"
			 "Port %d\n"
			 "ListenAddress 127.0.0.1\n"
			 "HostKey /" ANTIGRAVITY_DIR "/ssh_host_ed25519_key\n"
			 "PidFile /run/pc-antigravity-sshd.pid\n"
			 "AuthorizedKeysFile /" ANTIGRAVITY_AUTH_KEYS "\n"
			 "PasswordAuthentication no\n"
			 "KbdInteractiveAuthentication no\n"
			 "PubkeyAuthentication yes\n"
			 "PermitRootLogin no\n"
			 "AllowUsers %s\n"
			 "StrictModes no\n"
			 "UsePAM no\n"
			 "Subsystem sftp internal-sftp\n"
			 "AcceptEnv LANG LC_*\n"
			 "SetEnv PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/run/pc-x11/bin\n",
			 ANTIGRAVITY_SSH_PORT, allow);
	return n < 0 || (size_t)n >= cap ? -1 : 0;
}

int build_antigravity_sshd_script(const char *sshd_path, const char *keygen_path, char *out, size_t cap)
{
	int n = snprintf(out, cap,
			 "mkdir -p /run/sshd /var/empty /" ANTIGRAVITY_DIR "\n"
			 "chmod 755 /run/sshd /var/empty\n"
			 "[ -e " SHARED_STORAGE_TARGET " ] || [ -z \"$PC_STORAGE\" ] || ln -s \"$PC_STORAGE\" " SHARED_STORAGE_TARGET "\n"
			 "[ -f /" ANTIGRAVITY_DIR "/ssh_host_ed25519_key ] || %s -q -t ed25519 -N '' -f /" ANTIGRAVITY_DIR "/ssh_host_ed25519_key\n"
			 "exec %s -D -f /" ANTIGRAVITY_SSHD_CONF "\n",
			 keygen_path, sshd_path);
	return n < 0 || (size_t)n >= cap ? -1 : 0;
}

int build_antigravity_dropbear_script(const char *dropbear_path, const char *key_path, char *out, size_t cap)
{
	int n = snprintf(out, cap,
			 "mkdir -p /" ANTIGRAVITY_DIR "\n"
			 "[ -e " SHARED_STORAGE_TARGET " ] || [ -z \"$PC_STORAGE\" ] || ln -s \"$PC_STORAGE\" " SHARED_STORAGE_TARGET "\n"
			 "[ -f /" ANTIGRAVITY_DIR "/dropbear_ed25519_host_key ] || %s -t ed25519 -f /" ANTIGRAVITY_DIR "/dropbear_ed25519_host_key\n"
			 "exec %s -F -E -s -D /" ANTIGRAVITY_DIR " -p 127.0.0.1:%d -r /" ANTIGRAVITY_DIR "/dropbear_ed25519_host_key "
			 "-P /run/pc-antigravity-sshd.pid\n",
			 key_path, dropbear_path, ANTIGRAVITY_SSH_PORT);
	return n < 0 || (size_t)n >= cap ? -1 : 0;
}

static int give_dir_to_root(void *ctx, int dirfd, const char *name)
{
	const struct session_target *t = ctx;
	if (fchmodat(dirfd, name, 0755, 0))
		return -1;
	return t->ops->chown_at(NULL, dirfd, name, t->id_base, t->id_base);
}

static int write_root_file(const struct session_target *t, const char *rel, const char *text, mode_t mode, unsigned owner)
{
	int fd = open_in_root(t->root_fd, rel, O_WRONLY | O_CREAT | O_TRUNC | O_NOFOLLOW, mode);
	if (fd < 0)
		return -1;
	size_t len = strlen(text);
	int failed = (len > 0 && write(fd, text, len) != (ssize_t)len) || fchmod(fd, mode) ||
		     t->ops->chown_at(NULL, fd, "", owner, owner);
	close(fd);
	return failed ? -1 : 0;
}

static int read_root_file(int root_fd, const char *rel, char *out, size_t cap)
{
	int fd = open_in_root(root_fd, rel, O_RDONLY | O_NOFOLLOW, 0);
	if (fd < 0)
		return -1;
	size_t used = 0;
	for (ssize_t n; used + 1 < cap && (n = read(fd, out + used, cap - 1 - used)) > 0;)
		used += (size_t)n;
	close(fd);
	out[used] = 0;
	return 0;
}

/* Keeps "droid" in /etc/{passwd,group,shadow}, sudoers and /home/droid when Antigravity is switched on
 * for a container that is already running (write_container_files already ran at start). */
static void ensure_droid_in_root(const struct session_target *t)
{
	static char old[ACCOUNT_TEXT_MAX];
	char shell[128] = "/bin/sh", rule[256];
	const char *user = t->user && *t->user ? t->user : "user";
	if (!read_root_file(t->root_fd, "etc/passwd", old, sizeof old)) {
		if (find_login_shell(old, user, shell, sizeof shell) || shell[0] != '/') {
			int bash = open_in_root(t->root_fd, "bin/bash", O_PATH, 0);
			snprintf(shell, sizeof shell, "%s", bash >= 0 ? "/bin/bash" : "/bin/sh");
			if (bash >= 0)
				close(bash);
		}
		char *next = build_antigravity_passwd(old, user, shell);
		if (next) {
			write_root_file(t, "etc/passwd", next, 0644, t->id_base);
			free(next);
		}
	}
	if (!read_root_file(t->root_fd, "etc/group", old, sizeof old)) {
		char *next = build_antigravity_group(old, user);
		if (next) {
			write_root_file(t, "etc/group", next, 0644, t->id_base);
			free(next);
		}
	}
	if (!read_root_file(t->root_fd, "etc/shadow", old, sizeof old)) {
		char *next = build_antigravity_shadow(old);
		if (next) {
			write_root_file(t, "etc/shadow", next, 0600, t->id_base);
			free(next);
		}
	}
	int sudoers = open_in_root(t->root_fd, "etc/sudoers.d", O_PATH, 0);
	if (sudoers >= 0) {
		struct stat st;
		if (!fstat(sudoers, &st) && S_ISDIR(st.st_mode)) {
			if (strcmp(user, ANTIGRAVITY_USER))
				snprintf(rule, sizeof rule, "%s ALL=(ALL:ALL) NOPASSWD: ALL\n%s ALL=(ALL:ALL) NOPASSWD: ALL\n", user,
					 ANTIGRAVITY_USER);
			else
				snprintf(rule, sizeof rule, "%s ALL=(ALL:ALL) NOPASSWD: ALL\n", user);
			write_root_file(t, "etc/sudoers.d/pc-containerd", rule, 0440, t->id_base);
		}
		close(sudoers);
	}
	if (strcmp(user, ANTIGRAVITY_USER)) {
		char base[64];
		int dir = open_parent_in_root(t->root_fd, "home/" ANTIGRAVITY_USER, base, sizeof base, give_dir_to_root, (void *)t);
		if (dir >= 0) {
			struct stat st;
			int exists = !fstatat(dir, base, &st, AT_SYMLINK_NOFOLLOW);
			if (!exists || S_ISLNK(st.st_mode)) {
				if (exists)
					unlinkat(dir, base, 0);
				if (!symlinkat(user, dir, base))
					t->ops->chown_at(NULL, dir, base, t->id_base, t->id_base);
			}
			close(dir);
		}
	}
}

int prepare_antigravity_container(const struct session_target *t)
{
	char conf[2048], key[PUBKEY_MAX] = "";
	unsigned android_user = t->id_base >= HOST_ID_START ? (t->id_base - HOST_ID_START) / AID_USER_OFFSET : 0;
	if (build_antigravity_sshd_config(t->user, conf, sizeof conf))
		return -1;
	if (make_dirs_in_root(t->root_fd, ANTIGRAVITY_DIR, 0755, give_dir_to_root, (void *)t))
		return -1;
	if (write_root_file(t, ANTIGRAVITY_SSHD_CONF, conf, 0644, t->id_base))
		return -1;
	if (read_antigravity_pubkey(t->env->app_data_root, android_user, key, sizeof key))
		key[0] = 0;
	if (write_root_file(t, ANTIGRAVITY_AUTH_KEYS, key, 0600, t->id_base + CONTAINER_USER_ID))
		return -1;
	ensure_droid_in_root(t);
	return 0;
}

void stop_antigravity_ssh(const struct session_target *t)
{
	char error[256] = "";
	int pty = -1, pid = 0;
	char *argv[] = { "/bin/sh", "-c",
			 "if [ -f /run/pc-antigravity-sshd.pid ]; then kill \"$(cat /run/pc-antigravity-sshd.pid)\" 2>/dev/null; "
			 "rm -f /run/pc-antigravity-sshd.pid; fi",
			 NULL };
	struct exec_spec spec = { t->init_pid, t->cgroup_dir, argv, t->envp, "/", 0, 0, 0, 0, 0, t->id_base, t->env->is_rootless };
	if (t->ops->exec_in(t->env, &spec, &pty, &pid, error, sizeof error))
		fprintf(stderr, "pc-containerd: stop antigravity ssh: %s\n", error);
}
