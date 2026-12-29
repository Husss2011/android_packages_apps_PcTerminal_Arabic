/*
 * Google Antigravity bridge inside a container (README, "Antigravity"): loopback SSH on 127.0.0.1
 * authenticated only by Antigravity's public key, with the "droid" account alias and /mnt/shared storage.
 */
#pragma once
#include <stddef.h>

#include "session.h"

#define ANTIGRAVITY_PACKAGE "com.google.android.apps.antigravity"
#define ANTIGRAVITY_STATE_FILE "antigravity.json"
#define ANTIGRAVITY_SSH_PORT_DEFAULT 2222
#define ANTIGRAVITY_SSH_PORT ANTIGRAVITY_SSH_PORT_DEFAULT
#define ANTIGRAVITY_SSH_PORT_MIN 1024
#define ANTIGRAVITY_SSH_PORT_MAX 65535
#define ANTIGRAVITY_PUBKEY_MAX 8192
#define ANTIGRAVITY_DIR "var/lib/pc-containerd/antigravity"
#define ANTIGRAVITY_SSHD_CONF ANTIGRAVITY_DIR "/sshd_config"
#define ANTIGRAVITY_AUTH_KEYS ANTIGRAVITY_DIR "/authorized_keys"

struct antigravity_auth {
	int ssh_port;
	char ssh_key[ANTIGRAVITY_PUBKEY_MAX];
};

/* Trims trailing whitespace/CR/LF, checks OpenSSH key prefix and printable ASCII, writes one '\n'-terminated
 * line into out. 0 on success; -1 when empty, malformed or too large. */
int validate_antigravity_pubkey(const char *raw, char *out, size_t cap);
int is_valid_antigravity_port(long long port);

/* <data_root>/<user>/antigravity.json */
void build_antigravity_state_path(const struct sys_env *env, unsigned user, char *out, size_t cap);
void read_antigravity_auth(const struct sys_env *env, unsigned user, struct antigravity_auth *out);
int save_antigravity_auth(const struct sys_env *env, unsigned user, const struct antigravity_auth *auth);

/* Loopback-only sshd_config text for Antigravity (port <= 0 defaults to ANTIGRAVITY_SSH_PORT_DEFAULT). */
int build_antigravity_sshd_config(const char *user, int port, char *out, size_t cap);

/* Shell scripts run as container root by session.c to install SSH on demand, generate host keys and exec sshd / dropbear. */
int build_antigravity_sshd_script(const char *sshd_path, const char *keygen_path, char *out, size_t cap);
int build_antigravity_dropbear_script(const char *dropbear_path, const char *key_path, int port, char *out, size_t cap);
int build_antigravity_install_sshd_script(const char *distro, char *out, size_t cap);

/* Writes sshd_config, syncs authorized_keys from antigravity.json, and ensures the "droid" alias and
 * /home/droid symlink exist in t->root_fd. Safe to call on every start/exec of the Antigravity container. */
int prepare_antigravity_container(const struct session_target *t);

/* Stops the Antigravity sshd/dropbear instance inside a running container (by its pidfile in /run) when
 * Antigravity is switched off, moved to another container or moved to another port. */
void stop_antigravity_ssh(const struct session_target *t);
