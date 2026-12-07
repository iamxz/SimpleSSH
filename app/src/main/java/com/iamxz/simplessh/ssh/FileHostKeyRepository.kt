package com.iamxz.simplessh.ssh

import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.UserInfo
import com.iamxz.simplessh.util.Base64Codec
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * A small known_hosts implementation.
 *
 * JSch consults the repository before authenticating. Unknown or changed keys
 * are forwarded to [verifier] (which may block while UI is shown) and accepted
 * keys are persisted in OpenSSH known_hosts format.
 */
class FileHostKeyRepository(
    private val file: File,
    private val port: Int = 22,
    private val verifier: (HostKeyInfo) -> Boolean
) : HostKeyRepository {

    private data class Entry(val host: String, val type: String, val key: ByteArray)

    private val entries = mutableListOf<Entry>()

    init {
        load()
    }

    override fun check(host: String, key: ByteArray): Int {
        synchronized(this) {
            val canonical = canonicalHost(host)
            val type = keyType(key)
            val sameHost = entries.filter { matchesHost(it.host, canonical) }
            if (sameHost.any { it.type == type && it.key.contentEquals(key) }) {
                return HostKeyRepository.OK
            }
            val changed = sameHost.any { it.type == type }
            val accepted = try {
                verifier(
                    HostKeyInfo(
                        host = canonical,
                        keyType = type,
                        fingerprint = fingerprint(key),
                        changed = changed
                    )
                )
            } catch (t: Throwable) {
                false
            }
            return if (accepted) {
                addEntry(Entry(canonical, type, key.copyOf()))
                HostKeyRepository.OK
            } else if (changed) {
                HostKeyRepository.CHANGED
            } else {
                HostKeyRepository.NOT_INCLUDED
            }
        }
    }

    override fun add(hostkey: HostKey, ui: UserInfo?) {
        synchronized(this) {
            val key = Base64Codec.decode(hostkey.key) ?: return
            addEntry(Entry(canonicalHost(hostkey.host), hostkey.type, key))
        }
    }

    override fun remove(host: String, type: String?) {
        synchronized(this) {
            val canonical = canonicalHost(host)
            entries.removeAll { matchesHost(it.host, canonical) && (type == null || it.type == type) }
            persist()
        }
    }

    override fun remove(host: String, type: String?, key: ByteArray?) {
        synchronized(this) {
            val canonical = canonicalHost(host)
            entries.removeAll {
                matchesHost(it.host, canonical) &&
                    (type == null || it.type == type) &&
                    (key == null || it.key.contentEquals(key))
            }
            persist()
        }
    }

    override fun getKnownHostsRepositoryID(): String = file.absolutePath

    override fun getHostKey(): Array<HostKey> = synchronized(this) {
        entries.mapNotNull { entry ->
            try {
                HostKey(entry.host, entry.key)
            } catch (e: Exception) {
                null
            }
        }.toTypedArray()
    }

    override fun getHostKey(host: String, type: String?): Array<HostKey> = synchronized(this) {
        val canonical = canonicalHost(host)
        entries.filter {
            matchesHost(it.host, canonical) && (type == null || it.type == type)
        }.mapNotNull { entry ->
            try {
                HostKey(entry.host, entry.key)
            } catch (e: Exception) {
                null
            }
        }.toTypedArray()
    }

    fun storedEntries(): List<Pair<String, String>> = synchronized(this) {
        entries.map { it.host to it.type }
    }

    private fun canonicalHost(host: String): String {
        if (host.startsWith("[")) return host
        return if (port == 22) host else "[$host]:$port"
    }

    private fun matchesHost(entryHost: String, canonical: String): Boolean {
        if (entryHost == canonical) return true
        return entryHost.split(',').any { it.trim() == canonical }
    }

    private fun addEntry(entry: Entry) {
        val existing = entries.indexOfFirst {
            it.host == entry.host && it.type == entry.type && it.key.contentEquals(entry.key)
        }
        if (existing < 0) entries.add(entry)
        persist()
    }

    private fun load() {
        if (!file.exists()) return
        try {
            file.forEachLine { raw ->
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEachLine
                val parts = line.split(Regex("\\s+"))
                if (parts.size < 3) return@forEachLine
                val key = Base64Codec.decode(parts[2]) ?: return@forEachLine
                if (key.isEmpty()) return@forEachLine
                entries.add(Entry(parts[0], parts[1], key))
            }
        } catch (e: IOException) {
            // A corrupt known_hosts file simply behaves like an empty one.
            entries.clear()
        }
    }

    private fun persist() {
        try {
            file.parentFile?.mkdirs()
            val content = buildString {
                for (entry in entries) {
                    append(entry.host)
                    append(' ')
                    append(entry.type)
                    append(' ')
                    append(Base64Codec.encode(entry.key))
                    append('\n')
                }
            }
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeText(content)
            if (!temp.renameTo(file)) {
                file.writeText(content)
                temp.delete()
            }
        } catch (e: IOException) {
            // Persisting is best effort; the key still works for this session.
        }
    }

    companion object {
        /** Parses the algorithm name out of an SSH public key blob. */
        fun keyType(key: ByteArray): String {
            if (key.size < 4) return ""
            val length = ((key[0].toInt() and 0xFF) shl 24) or
                ((key[1].toInt() and 0xFF) shl 16) or
                ((key[2].toInt() and 0xFF) shl 8) or
                (key[3].toInt() and 0xFF)
            if (length <= 0 || 4 + length > key.size) return ""
            return String(key, 4, length, Charsets.US_ASCII)
        }

        /** OpenSSH style SHA256 fingerprint, without the trailing '=' padding. */
        fun fingerprint(key: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(key)
            return "SHA256:" + Base64Codec.encode(digest, padding = false)
        }
    }
}
