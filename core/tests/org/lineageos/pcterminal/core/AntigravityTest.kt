package org.lineageos.pcterminal.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun line(json: String) = listOf(json to null)

class AntigravityTest {
    @Test
    fun authorizesOnlyGoogleAntigravityWithTrustedCertificate() {
        assertTrue(Antigravity.isAuthorizedCaller("com.google.android.apps.antigravity", hasTrustedCertificate = true))
        assertFalse(Antigravity.isAuthorizedCaller("com.google.android.apps.antigravity", hasTrustedCertificate = false))
        assertFalse(Antigravity.isAuthorizedCaller("com.example.other", hasTrustedCertificate = true))
        assertFalse(Antigravity.isAuthorizedCaller(null, hasTrustedCertificate = true))
    }

    @Test
    fun validatesSshPublicKeys() {
        assertEquals(
            "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAItest user@host",
            Antigravity.validateSshPublicKey("  ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAItest user@host \n"),
        )
        assertEquals(
            "ecdsa-sha2-nistp256 AAAA test",
            Antigravity.validateSshPublicKey("ecdsa-sha2-nistp256 AAAA test"),
        )
        assertEquals(
            "sk-ssh-ed25519@openssh.com AAAA test",
            Antigravity.validateSshPublicKey("sk-ssh-ed25519@openssh.com AAAA test"),
        )
        assertNull(Antigravity.validateSshPublicKey("   "))
        assertNull(Antigravity.validateSshPublicKey("rsa-sha2 AAAA test"))
        assertNull(Antigravity.validateSshPublicKey("ssh-ed25519 AAAA\nssh-ed25519 BBBB"))
        assertNull(Antigravity.validateSshPublicKey("ssh-ed25519 AAAA\tcomment"))
        assertNull(Antigravity.validateSshPublicKey("ssh-ed25519 AAAA café"))
    }

    @Test
    fun validatesSshPorts() {
        assertTrue(Antigravity.isValidSshPort(1024))
        assertTrue(Antigravity.isValidSshPort(2222))
        assertTrue(Antigravity.isValidSshPort(65535))
        assertFalse(Antigravity.isValidSshPort(1023))
        assertFalse(Antigravity.isValidSshPort(0))
        assertFalse(Antigravity.isValidSshPort(-1))
        assertFalse(Antigravity.isValidSshPort(65536))
    }

    @Test
    fun parsesValidSetupScript() {
        val script = """
            #!/bin/bash
            SSH_PUB_KEY='ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAItest antigravity@android'
            SSH_PORT="2223"
        """.trimIndent()
        assertEquals(
            SetupScriptConfig("ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAItest antigravity@android", 2223),
            Antigravity.parseSetupScript(script),
        )
    }

    @Test
    fun parsesSetupScriptWithEscapedSingleQuote() {
        val script = """
            SSH_PUB_KEY='ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAItest user'\''s-phone'
            SSH_PORT="2222"
        """.trimIndent()
        assertEquals(
            SetupScriptConfig("ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAItest user's-phone", 2222),
            Antigravity.parseSetupScript(script),
        )
    }

    @Test
    fun parsesSetupScriptWithDefaultAndAlternativePortFormats() {
        val withoutPort = "SSH_PUB_KEY='ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAItest'"
        assertEquals(
            SetupScriptConfig("ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAItest", Antigravity.DEFAULT_SSH_PORT),
            Antigravity.parseSetupScript(withoutPort),
        )

        val unquotedPort = "SSH_PUB_KEY='ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAItest'\nSSH_PORT=2345"
        assertEquals(
            SetupScriptConfig("ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAItest", 2345),
            Antigravity.parseSetupScript(unquotedPort),
        )

        val singleQuotedPort = "SSH_PUB_KEY='ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAItest'\nSSH_PORT='2346'"
        assertEquals(
            SetupScriptConfig("ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAItest", 2346),
            Antigravity.parseSetupScript(singleQuotedPort),
        )
    }

    @Test
    fun rejectsSetupScriptWithMissingKeyOrBadPort() {
        assertNull(Antigravity.parseSetupScript("SSH_PORT=\"2222\""))
        assertNull(Antigravity.parseSetupScript("SSH_PUB_KEY='not-a-key'\nSSH_PORT=\"2222\""))
        assertNull(Antigravity.parseSetupScript("SSH_PUB_KEY='ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAItest'\nSSH_PORT=\"80\""))
        assertNull(Antigravity.parseSetupScript("SSH_PUB_KEY='ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAItest'\nSSH_PORT=\"abc\""))
        assertNull(Antigravity.parseSetupScript("SSH_PUB_KEY='ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAItest'\nSSH_PORT=\"\""))
    }

    @Test
    fun reportsAbsentWhenFeatureIsOff() {
        val transport = ScriptedTransport(
            line("""{"id":1,"ok":true,"gamepads":true,"kvm":true,"screen_reader":false,"vpn":"follow","antigravity":null,"kvm_available":true,"gamepad_nodes":0}"""),
        )
        val status = AntigravityBridge.queryVmStatus(ContainerClient(transport))
        assertEquals(VmStatus.ABSENT, status)
        assertEquals(1, transport.sent.size)
    }

    @Test
    fun queryVmStatusIsReadOnlyWhenStoppedOrRunning() {
        val stoppedTransport = ScriptedTransport(
            line("""{"id":1,"ok":true,"gamepads":true,"kvm":true,"screen_reader":false,"vpn":"follow","antigravity":"debian","kvm_available":true,"gamepad_nodes":0}"""),
            line("""{"id":2,"ok":true,"containers":[{"name":"debian","distro":"debian","release":"trixie","created":1,"user":"mateus","state":"stopped"}]}"""),
        )
        val stopped = AntigravityBridge.queryVmStatus(ContainerClient(stoppedTransport))
        assertEquals(VmStatus(isInstalled = true, isRunning = false), stopped)
        assertEquals(2, stoppedTransport.sent.size)
        assertFalse(stoppedTransport.sent.any { it.first.contains("\"start\"") || it.first.contains("\"antigravity\"") })

        val runningTransport = ScriptedTransport(
            line("""{"id":1,"ok":true,"gamepads":true,"kvm":true,"screen_reader":false,"vpn":"follow","antigravity":"debian","kvm_available":true,"gamepad_nodes":0}"""),
            line("""{"id":2,"ok":true,"containers":[{"name":"debian","distro":"debian","release":"trixie","created":1,"user":"mateus","state":"running"}]}"""),
        )
        val running = AntigravityBridge.queryVmStatus(ContainerClient(runningTransport))
        assertEquals(VmStatus(isInstalled = true, isRunning = true), running)
        assertEquals(2, runningTransport.sent.size)
        assertFalse(runningTransport.sent.any { it.first.contains("\"start\"") || it.first.contains("\"antigravity\"") })
    }

    @Test
    fun startVmSendsAntigravityCommandWithKeyAndPort() {
        val transport = ScriptedTransport(
            line("""{"id":1,"ok":true,"name":"debian"}"""),
        )
        val started = AntigravityBridge.startVm(
            ContainerClient(transport),
            listOf("1.1.1.1"),
            VpnNetwork.NONE,
            sshKey = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAItest",
            sshPort = 2223,
        )
        assertTrue(started)
        assertEquals(
            """{"id":1,"cmd":"antigravity","ssh_key":"ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAItest","ssh_port":2223,"dns":["1.1.1.1"],"vpn_net_id":0,"vpn_dns":[]}""" + "\n",
            transport.sent.single().first,
        )
    }

    @Test
    fun prepareDirectoryShareSendsAntigravityCommand() {
        val okTransport = ScriptedTransport(line("""{"id":1,"ok":true,"name":"debian"}"""))
        assertTrue(AntigravityBridge.prepareDirectoryShare(ContainerClient(okTransport), emptyList(), null))
        assertEquals("""{"id":1,"cmd":"antigravity"}""" + "\n", okTransport.sent.single().first)

        val failTransport = ScriptedTransport(line("""{"id":1,"ok":false,"error":"start_failed"}"""))
        assertFalse(AntigravityBridge.prepareDirectoryShare(ContainerClient(failTransport), emptyList(), null))
    }
}
