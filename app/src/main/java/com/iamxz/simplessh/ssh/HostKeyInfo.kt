package com.iamxz.simplessh.ssh

/** Information shown to the user when a host key is unknown or has changed. */
data class HostKeyInfo(
    val host: String,
    val keyType: String,
    val fingerprint: String,
    val changed: Boolean
)
