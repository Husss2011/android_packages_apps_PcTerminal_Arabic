/*
 * Google Antigravity bridge inside a container (README, "Antigravity"): loopback SSH on 127.0.0.1:2222
 * authenticated only by Antigravity's public key, with the "droid" account alias and /mnt/shared storage.
 */
#pragma once
#include <stddef.h>

#include "session.h"

#define ANTIGRAVITY_PACKAGE "com.google.android.apps.antigravity"
#define ANTIGRAVITY_SSH_PORT 2222
#define ANTIGRAVITY_DIR "var/lib/pc-containerd/antigravity"
#define ANTIGRAVITY_SSHD_CONF ANTIGRAVITY_DIR "/sshd_config"
#define ANTIGRAVITY_AUTH_KEYS ANTIGRAVITY_DIR "/authorized_keys"
#define ANTIGRAVITY_PUBKEY_REL ANTIGRAVITY_PACKAGE "/files/vm_ssh_id_rsa.pub"

/* Reads <app_data_root>/<user>/com.google.android.apps.antigravity/files/vm_ssh_id_rsa.pub as one validated
 * OpenSSH key line ending in '\n'. 0 on success; -1 when missing, empty or malformed. */
int read_antigravity_pubkey(const char *app_data_root, unsigned user, char *out, size_t cap);

/* Loopback-only sshd_config text for Antigravity (port 2222, pubkey-only, AllowUsers droid [user]). */
int build_antigravity_sshd_config(const char *user, char *out, size_t cap);

/* Shell scripts run as container root by session.c to generate the host key once and exec sshd / dropbear. */
int build_antigravity_sshd_script(const char *sshd_path, const char *keygen_path, char *out, size_t cap);
int build_antigravity_dropbear_script(const char *dropbear_path, const char *key_path, char *out, size_t cap);

/* Writes sshd_config, syncs authorized_keys from Android's app data, and ensures the "droid" alias and
 * /home/droid symlink exist in t->root_fd. Safe to call on every start/exec of the Antigravity container. */
int prepare_antigravity_container(const struct session_target *t);

/* Stops the Antigravity sshd/dropbear instance inside a running container (by its pidfile in /run) when
 * Antigravity is switched off or moved to another container, freeing 127.0.0.1:2222. */
void stop_antigravity_ssh(const struct session_target *t);
