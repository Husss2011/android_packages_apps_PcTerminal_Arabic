/* Google Antigravity bridge inside pc-containerd (antigravity.h, switches.h, accounts.h, session.h). */
#define _GNU_SOURCE
#include <fcntl.h>
#include <stdlib.h>
#include <sys/stat.h>
#include <unistd.h>

#include "accounts.h"
#include "antigravity.h"
#include "check.h"
#include "container_files.h"
#include "fakesys.h"
#include "json.h"
#include "session.h"
#include "switches.h"

#define ID_BASE 2001000000u /* user 10 */
#define INIT_PID 5001

static char rootfs[128], cgroup_dir[128];
static char *const ENVP[] = { "HOME=/home/mateus", "PC_STORAGE=/home/mateus", NULL };

static const char *read_rel(const char *rel)
{
	static char text[4096];
	char path[512];
	snprintf(path, sizeof path, "%s/%s", rootfs, rel);
	FILE *f = fopen(path, "r");
	size_t n = f ? fread(text, 1, sizeof text - 1, f) : 0;
	if (f)
		fclose(f);
	text[n] = 0;
	return text;
}

static void features_round_trip_antigravity_container(void)
{
	struct pc_features f;
	init_features(&f);
	CHECK_STR(f.antigravity, "");
	CHECK(!is_antigravity_container(&f, "debian"));

	struct json *j = json_parse("{\"antigravity\":\"debian\"}");
	CHECK(!merge_features(&f, j));
	json_free(j);
	CHECK_STR(f.antigravity, "debian");
	CHECK(is_antigravity_container(&f, "debian"));
	CHECK(!is_antigravity_container(&f, "arch"));

	char path[256];
	build_features_path(&fake_env, 10, path, sizeof path);
	char cmd[512];
	snprintf(cmd, sizeof cmd, "mkdir -p %s/10", fake_env.data_root);
	CHECK(!system(cmd));
	CHECK(!save_features(path, &f));

	struct pc_features loaded;
	read_features(path, &loaded);
	CHECK_STR(loaded.antigravity, "debian");

	j = json_parse("{\"antigravity\":\"Bad Name\"}");
	CHECK(merge_features(&f, j) != 0);
	json_free(j);

	j = json_parse("{\"antigravity\":null}");
	CHECK(!merge_features(&f, j));
	json_free(j);
	CHECK_STR(f.antigravity, "");
}

static void reads_and_validates_antigravity_pubkey(void)
{
	char out[256];
	char key_path[512];
	snprintf(key_path, sizeof key_path, "%s/10/" ANTIGRAVITY_PUBKEY_REL, fake_env.app_data_root);
	CHECK(read_antigravity_pubkey(fake_env.app_data_root, 10, out, sizeof out) != 0);

	fake_write(key_path, "ssh-rsa AAAAB3NzaC1yc2EAAAADAQABAAABAQTest antigravity@android\r\n");
	CHECK(!read_antigravity_pubkey(fake_env.app_data_root, 10, out, sizeof out));
	CHECK_STR(out, "ssh-rsa AAAAB3NzaC1yc2EAAAADAQABAAABAQTest antigravity@android\n");

	/* Rejects multi-line injection or non-SSH content. */
	fake_write(key_path, "ssh-rsa AAAA\nssh-rsa BBBB\n");
	CHECK(read_antigravity_pubkey(fake_env.app_data_root, 10, out, sizeof out) != 0);
	fake_write(key_path, "not-a-key\n");
	CHECK(read_antigravity_pubkey(fake_env.app_data_root, 10, out, sizeof out) != 0);
}

static void builds_droid_alias_and_unlocked_shadow(void)
{
	char *p = build_antigravity_passwd("root:x:0:0::/root:/bin/sh\nmateus:x:1000:1000:mateus:/home/mateus:/bin/bash\n",
					   "mateus", "/bin/bash");
	CHECK_STR(p, "root:x:0:0::/root:/bin/sh\nmateus:x:1000:1000:mateus:/home/mateus:/bin/bash\n"
		     "droid:x:1000:1000:droid:/home/droid:/bin/bash\n");
	free(p);

	char *g = build_antigravity_group("sudo:x:27:mateus\nwheel:x:10:\n", "mateus");
	CHECK_STR(g, "sudo:x:27:mateus,droid\nwheel:x:10:droid\n");
	free(g);

	char *s = build_antigravity_shadow("root:*:1:0:::::\nmateus:!:19000:0:99999:7:::\ndroid:!:19000:0:99999:7:::\n");
	CHECK_STR(s, "root:*:1:0:::::\nmateus:!:19000:0:99999:7:::\ndroid:*:19000:0:99999:7:::\n");
	free(s);
}

static void builds_loopback_only_sshd_config(void)
{
	char conf[2048];
	CHECK(!build_antigravity_sshd_config("mateus", conf, sizeof conf));
	CHECK(strstr(conf, "Port 2222\n") != NULL);
	CHECK(strstr(conf, "ListenAddress 127.0.0.1\n") != NULL);
	CHECK(strstr(conf, "PasswordAuthentication no\n") != NULL);
	CHECK(strstr(conf, "PubkeyAuthentication yes\n") != NULL);
	CHECK(strstr(conf, "AllowUsers droid mateus\n") != NULL);
	CHECK(strstr(conf, "AuthorizedKeysFile /var/lib/pc-containerd/antigravity/authorized_keys\n") != NULL);
	CHECK(strstr(conf, "Subsystem sftp internal-sftp\n") != NULL);
}

static void starts_sshd_only_for_chosen_antigravity_container(void)
{
	char cmd[4096], path[512], procs[256];
	snprintf(cmd, sizeof cmd,
		 "rm -rf %s %s && mkdir -p %s/usr/bin %s/usr/sbin %s/etc/sudoers.d %s/home %s && "
		 "printf 'root:x:0:0::/root:/bin/sh\\nmateus:x:1000:1000:mateus:/home/mateus:/bin/sh\\n' > %s/etc/passwd && "
		 "printf 'sudo:x:27:mateus\\n' > %s/etc/group && printf 'mateus:!:19000:0:99999:7:::\\n' > %s/etc/shadow && "
		 "printf '#!/bin/sh\\n' > %s/usr/bin/sh && chmod 755 %s/usr/bin/sh && "
		 "printf '#!/bin/sh\\n' > %s/usr/sbin/sshd && chmod 755 %s/usr/sbin/sshd && "
		 "printf '#!/bin/sh\\n' > %s/usr/bin/ssh-keygen && chmod 755 %s/usr/bin/ssh-keygen",
		 rootfs, cgroup_dir, rootfs, rootfs, rootfs, rootfs, cgroup_dir, rootfs, rootfs, rootfs, rootfs, rootfs, rootfs,
		 rootfs, rootfs, rootfs);
	CHECK(!system(cmd));
	snprintf(procs, sizeof procs, "%s/cgroup.procs", cgroup_dir);
	fake_write(procs, "");
	fake_add_process(cgroup_dir, INIT_PID, "pc-init");

	snprintf(path, sizeof path, "%s/10/" ANTIGRAVITY_PUBKEY_REL, fake_env.app_data_root);
	fake_write(path, "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAITest antigravity\n");

	/* Off by default: sshd does not start. */
	struct pc_features f;
	init_features(&f);
	build_features_path(&fake_env, 10, path, sizeof path);
	save_features(path, &f);
	fake.execs = 0;
	int root = open(rootfs, O_RDONLY | O_DIRECTORY | O_CLOEXEC);
	struct session_target t = { &fake_env, &fake_ops, root, cgroup_dir, INIT_PID, ID_BASE, ENVP, "/home/mateus", "debian", NULL, NULL,
				    "mateus" };
	CHECK(start_session(&t) == 0 && fake.execs == 0);

	/* Enable for "debian": writes sshd_config, authorized_keys, droid alias, and launches sshd as root. */
	snprintf(f.antigravity, sizeof f.antigravity, "debian");
	save_features(path, &f);
	CHECK(start_session(&t) == 1 && fake.execs == 1);
	CHECK(fake.last_uid == 0 && fake.last_gid == 0);
	CHECK(strstr(fake.exec_log[0], "/usr/sbin/sshd -D -f /var/lib/pc-containerd/antigravity/sshd_config") != NULL);
	CHECK_STR(read_rel(ANTIGRAVITY_AUTH_KEYS), "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAITest antigravity\n");
	CHECK(strstr(read_rel("etc/passwd"), "droid:x:1000:1000:droid:/home/droid:/bin/sh\n") != NULL);
	CHECK(strstr(read_rel("etc/shadow"), "droid:*:19000:0:99999:7:::\n") != NULL);
	CHECK(strstr(read_rel("etc/sudoers.d/pc-containerd"), "droid ALL=(ALL:ALL) NOPASSWD: ALL\n") != NULL);

	/* When sshd is already running, a second start still refreshes authorized_keys without starting another sshd. */
	fake_add_process(cgroup_dir, 7009, "/usr/sbin/sshd");
	snprintf(path, sizeof path, "%s/10/" ANTIGRAVITY_PUBKEY_REL, fake_env.app_data_root);
	fake_write(path, "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIRotated antigravity\n");
	fake.execs = 0;
	CHECK(start_session(&t) == 0 && fake.execs == 0);
	CHECK_STR(read_rel(ANTIGRAVITY_AUTH_KEYS), "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIRotated antigravity\n");

	close(root);
}

int main(void)
{
	fake_setup();
	snprintf(rootfs, sizeof rootfs, "%s/rootfs", fake_root);
	snprintf(cgroup_dir, sizeof cgroup_dir, "%s/cgroup/pc-containers/u10-debian", fake_root);
	RUN(features_round_trip_antigravity_container);
	RUN(reads_and_validates_antigravity_pubkey);
	RUN(builds_droid_alias_and_unlocked_shadow);
	RUN(builds_loopback_only_sshd_config);
	RUN(starts_sshd_only_for_chosen_antigravity_container);
	fake_cleanup();
	return CHECK_DONE();
}
