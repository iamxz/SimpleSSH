package com.iamxz.simplessh.data

enum class HostAuth { PASSWORD, KEY }

data class Host(
    val id: String,
    val label: String = "",
    val host: String = "",
    val port: Int = 22,
    val username: String = "",
    val auth: HostAuth = HostAuth.PASSWORD,
    val password: String = "",
    val privateKey: String = "",
    val passphrase: String = ""
) {
    val displayName: String
        get() = label.ifBlank { "$username@$host" }

    val endpoint: String
        get() = if (port == 22) "$username@$host" else "$username@$host:$port"
}
