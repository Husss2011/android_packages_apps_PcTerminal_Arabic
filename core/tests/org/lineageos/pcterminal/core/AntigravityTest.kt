package org.lineageos.pcterminal.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private fun line(json: String) = listOf(json to null)

class AntigravityTest {
    @Test
    fun authorizesOnlyGoogleAntigravity() {
        assertTrue(Antigravity.isAuthorizedCaller("com.google.android.apps.antigravity"))
        assertFalse(Antigravity.isAuthorizedCaller("com.example.other"))
        assertFalse(Antigravity.isAuthorizedCaller(null))
    }

    @Test
    fun authorizesInternalCallers() {
        assertTrue(Antigravity.isAuthorizedInternalCaller("com.android.virtualization.terminal", isSystemApp = true))
        assertFalse(Antigravity.isAuthorizedInternalCaller("com.android.virtualization.terminal", isSystemApp = false))
        assertTrue(Antigravity.isAuthorizedInternalCaller("com.google.android.apps.antigravity", isSystemApp = false))
        assertFalse(Antigravity.isAuthorizedInternalCaller("com.example.other", isSystemApp = true))
        assertFalse(Antigravity.isAuthorizedInternalCaller(null, isSystemApp = true))
    }

    @Test
    fun authorizesNotifyCaller() {
        assertTrue(Antigravity.isAuthorizedNotifyCaller("org.lineageos.pcterminal", isSystemApp = true))
        assertFalse(Antigravity.isAuthorizedNotifyCaller("org.lineageos.pcterminal", isSystemApp = false))
        assertFalse(Antigravity.isAuthorizedNotifyCaller("com.google.android.apps.antigravity", isSystemApp = true))
        assertFalse(Antigravity.isAuthorizedNotifyCaller(null, isSystemApp = true))
    }

    @Test
    fun reportsAbsentWhenFeatureIsOff() {
        val transport = ScriptedTransport(
            line("""{"id":1,"ok":true,"gamepads":true,"kvm":true,"screen_reader":false,"vpn":"follow","antigravity":null,"kvm_available":true,"gamepad_nodes":0}"""),
        )
        val status = AntigravityBridge.queryVmStatus(ContainerClient(transport), emptyList(), VpnNetwork.NONE)
        assertEquals(VmStatus.ABSENT, status)
        assertEquals(1, transport.sent.size)
    }

    @Test
    fun startsChosenContainerAndReportsRunning() {
        val transport = ScriptedTransport(
            line("""{"id":1,"ok":true,"gamepads":true,"kvm":true,"screen_reader":false,"vpn":"follow","antigravity":"debian","kvm_available":true,"gamepad_nodes":0}"""),
            line("""{"id":2,"ok":true,"containers":[{"name":"debian","distro":"debian","release":"trixie","created":1,"user":"mateus","state":"stopped"}]}"""),
            line("""{"id":3,"ok":true,"state":"running"}"""),
        )
        val status = AntigravityBridge.queryVmStatus(ContainerClient(transport), listOf("1.1.1.1"), VpnNetwork.NONE)
        assertEquals(VmStatus(isInstalled = true, isRunning = true), status)
        assertEquals("""{"id":3,"cmd":"start","name":"debian","dns":["1.1.1.1"],"vpn_net_id":0,"vpn_dns":[]}""" + "\n", transport.sent[2].first)
    }

    @Test
    fun reportsInstalledNotRunningWhenStartFails() {
        val transport = ScriptedTransport(
            line("""{"id":1,"ok":true,"gamepads":true,"kvm":true,"screen_reader":false,"vpn":"follow","antigravity":"debian","kvm_available":true,"gamepad_nodes":0}"""),
            line("""{"id":2,"ok":true,"containers":[{"name":"debian","distro":"debian","release":"trixie","created":1,"user":"mateus","state":"stopped"}]}"""),
            line("""{"id":3,"ok":false,"error":"start_failed"}"""),
        )
        val status = AntigravityBridge.queryVmStatus(ContainerClient(transport), emptyList(), null)
        assertEquals(VmStatus(isInstalled = true, isRunning = false), status)
    }

    @Test
    fun directoryShareRequiresInstalledRunningContainer() {
        val transport = ScriptedTransport(
            line("""{"id":1,"ok":true,"gamepads":true,"kvm":true,"screen_reader":false,"vpn":"follow","antigravity":"debian","kvm_available":true,"gamepad_nodes":0}"""),
            line("""{"id":2,"ok":true,"containers":[{"name":"debian","distro":"debian","release":"trixie","created":1,"user":"mateus","state":"running"}]}"""),
            line("""{"id":3,"ok":true,"state":"running"}"""),
        )
        assertTrue(AntigravityBridge.prepareDirectoryShare(ContainerClient(transport), emptyList(), null))
    }
}
