package com.iamxz.simplessh.ssh

import com.iamxz.simplessh.data.HostAuth

data class SshConfig(
    val host: String,
    val port: Int = 22,
    val username: String,
    val auth: HostAuth = HostAuth.PASSWORD,
    val password: String = "",
    val privateKey: String = "",
    val passphrase: String = ""
)
