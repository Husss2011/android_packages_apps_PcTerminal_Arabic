/* Containers on disk: <data_root>/<userId>/<name>/{rootfs,config.json} (PROTOCOL.md, "Container layout"). */
#pragma once
#include <stddef.h>

/*
 * The classes of host devices a container gets (README, "Devices"). Every class is on by default, so Linux programs
 * reach the hardware as Android's own do, but raw ALSA, whose cards Android's audio HAL holds (sound goes through
 * PipeWire and the compositor). Each can be turned off per container (container_devices, PROTOCOL.md).
 */
enum device_class {
	DEVICE_GPU,    /* /dev/dri: every GPU's card and render nodes */
	DEVICE_KFD,    /* /dev/kfd: ROCm on AMD GPUs */
	DEVICE_KVM,    /* /dev/kvm */
	DEVICE_USB,    /* /dev/bus/usb/BBB/DDD of every USB device but mass storage, plugged in and out */
	DEVICE_SERIAL, /* /dev/ttyUSBN, /dev/ttyACMN */
	DEVICE_HIDRAW, /* /dev/hidrawN: FIDO2 keys, controllers' gyroscopes, USB and Bluetooth */
	DEVICE_INPUT,  /* /dev/input/eventN and jsN of game controllers and wheels */
	DEVICE_UINPUT, /* /dev/uinput: virtual input devices */
	DEVICE_TUN,    /* /dev/net/tun (Android's /dev/tun) */
	DEVICE_CAMERA, /* /dev/videoN, /dev/mediaN, /dev/v4l-subdevN */
	DEVICE_ALSA,   /* every /dev/snd node: raw sound cards, off by default */
	DEVICE_CLASS_COUNT
};

struct device_classes {
	int is_on[DEVICE_CLASS_COUNT];
};

/* "gpu", "kfd", "kvm", "usb", "serial", "hidraw", "input", "uinput", "tun", "camera", "alsa": the keys of config.json's
 * "devices" and of the protocol. */
extern const char *const DEVICE_CLASS_NAMES[DEVICE_CLASS_COUNT];
void init_device_classes(struct device_classes *d);

struct container {
	char name[32];
	char distro[64];
	char release[64];
	char user[33];
	long long created;
	unsigned id_base;
	int own_home; /* /home/<user> is the container's own folder, not Android's storage (README, "Own home") */
	/* The person's choices for this container (container_options, PROTOCOL.md): */
	char microphone[8]; /* "allow" (the default), "ask" or "deny": the compositor's microphone for its apps */
	int use_systemd;    /* systemd is the container's init (README, "systemd"); off by default */
	struct device_classes devices;
};

#define MICROPHONE_ASK "ask"
/* Linux gets the microphone as Android's apps do (owner, 2026-12-29); the person can ask or deny per container. */
#define MICROPHONE_DEFAULT "allow"
/* "ask", "allow" or "deny". */
int is_microphone_choice(const char *s);

struct store {
	const char *data_root; /* /data/linux */
};

int save_container_config(const char *path, const struct container *c);
/* Fills every field but name; -1 when missing or not valid. */
int read_container_config(const char *path, struct container *c);

/* <data_root>/<user>/<name>/<leaf> ("" for the container folder). */
void build_container_path(const struct store *st, unsigned user, const char *name, const char *leaf, char *out, size_t cap);
/* Makes <user>/<name>/rootfs; -1 when the container folder already exists or the name is not valid. */
int add_container_dirs(const struct store *st, unsigned user, const char *name);
int save_container(const struct store *st, unsigned user, const struct container *c);
/* The containers with a readable config.json, sorted by name; at most max. */
int list_containers(const struct store *st, unsigned user, struct container *out, int max);
int find_container(const struct store *st, unsigned user, const char *name, struct container *out);
int rename_container(const struct store *st, unsigned user, const char *name, const char *new_name);
/* Removes the container folder; symbolic links are removed, never followed, and other mounts are not entered. */
int remove_container(const struct store *st, unsigned user, const char *name);

/* Puts the user's and the container's folders back to 0711 (crossable by the container's uids). */
int open_container_dirs(const struct store *st, unsigned user, const char *name);
