/*
 * Host devices that follow the container's device classes and the person's switches into running containers (README,
 * "Devices"): the game controllers' /dev/input/eventN and /dev/input/jsN, /dev/kvm, /dev/kfd, /dev/uinput,
 * /dev/net/tun (Android's /dev/tun), every USB device but mass storage, the serial ports, the HID raw nodes, the
 * cameras' V4L2 and media nodes, and the raw sound card nodes when that class is on. They are attached like the USB
 * nodes (sysops.h, sync_nodes: an id-mapped clone of the node, so the container's user owns it), appear and
 * disappear with the host's devices, and go away when the switch is turned off.
 */
#pragma once
#include "devices.h"
#include "store.h"
#include "switches.h"

/* Whether a sysfs "capabilities/key" text (hexadecimal words, the highest first) has the key or button bit. */
int has_key_bit(const char *caps, unsigned bit);
/* The keys of a game controller: any button of BTN_JOYSTICK (0x120) to BTN_GAMEPAD's end (0x13f). */
int is_gamepad_keys(const char *caps);
/* "/dev/input/event5", "/dev/input/js0", the nodes of the switches ("/dev/kvm", "/dev/kfd", "/dev/uinput",
 * "/dev/net/tun"), "/dev/bus/usb/001/004", "/dev/ttyUSB0", "/dev/hidraw1", "/dev/video0", "/dev/media0",
 * "/dev/v4l-subdev2" and "/dev/snd/pcmC0D0p": the nodes this module manages. */
int is_host_node(const char *path);

/* The nodes of the game controllers the host has now (events and joystick), as paths inside the container. */
int list_gamepad_nodes(const struct sys_env *env, struct node_set *out);
int has_host_kvm(const struct sys_env *env);
/* The host has /dev/kfd (an AMD GPU with ROCm's compute driver). */
int has_host_kfd(const struct sys_env *env);
/* The nodes this module attaches, in a mountinfo text. */
void read_host_node_mounts(const char *mountinfo, struct node_set *out);

/* Brings the device nodes of one running container up to date with its classes, the switches and the host. */
void sync_host_devices(const struct sys_env *env, const struct sys_ops *ops, int init_pid, unsigned id_base, const struct pc_features *f,
		       const struct device_classes *d);
