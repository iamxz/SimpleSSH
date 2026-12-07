package com.sshterm.ssh

import com.sshterm.data.HostAuth

data class SshConfig(
    val host: String,
    val port: Int = 22,
    val username: String,
    val auth: HostAuth = HostAuth.PASSWORD,
    val password: String = "",
    val privateKey: String = "",
    val passphrase: String = ""
)
