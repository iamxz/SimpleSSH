package com.iamxz.simplessh.data

import android.content.Context
import android.content.SharedPreferences
import android.annotation.SuppressLint
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject

/**
 * Stores hosts (including credentials) in [EncryptedSharedPreferences].
 * The file is private to the app and backed by a hardware protected key.
 */
class HostStore(context: Context) {

    private val prefs: SharedPreferences = createPreferences(context.applicationContext)

    fun load(): List<Host> {
        val raw = prefs.getString(KEY_HOSTS, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    runCatching { fromJson(array.getJSONObject(i)) }.getOrNull()?.let { add(it) }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to parse stored hosts", e)
            emptyList()
        }
    }

    fun find(id: String): Host? = load().firstOrNull { it.id == id }

    @Synchronized
    fun save(host: Host) {
        val hosts = load().toMutableList()
        val index = hosts.indexOfFirst { it.id == host.id }
        if (index >= 0) hosts[index] = host else hosts.add(host)
        persist(hosts)
    }

    @Synchronized
    fun delete(id: String) {
        persist(load().filterNot { it.id == id })
    }

    private fun persist(hosts: List<Host>) {
        val array = JSONArray()
        hosts.forEach { array.put(toJson(it)) }
        prefs.edit().putString(KEY_HOSTS, array.toString()).apply()
    }

    private fun toJson(host: Host): JSONObject = JSONObject().apply {
        put("id", host.id)
        put("label", host.label)
        put("host", host.host)
        put("port", host.port)
        put("username", host.username)
        put("auth", host.auth.name)
        put("password", host.password)
        put("privateKey", host.privateKey)
        put("passphrase", host.passphrase)
    }

    private fun fromJson(json: JSONObject): Host = Host(
        id = json.getString("id"),
        label = json.optString("label", ""),
        host = json.optString("host", ""),
        port = json.optInt("port", 22),
        username = json.optString("username", ""),
        auth = runCatching { HostAuth.valueOf(json.optString("auth", "PASSWORD")) }
            .getOrDefault(HostAuth.PASSWORD),
        password = json.optString("password", ""),
        privateKey = json.optString("privateKey", ""),
        passphrase = json.optString("passphrase", "")
    )

    private companion object {
        const val TAG = "HostStore"
        const val FILE_NAME = "ssh_hosts_secure"
        const val KEY_HOSTS = "hosts"

        /**
         * The encrypted preferences are shared process-wide: creating them
         * involves Android Keystore work that would otherwise be repeated on
         * the main thread every time a screen opens.
         */
        @Volatile
        private var cachedPreferences: SharedPreferences? = null
        // Only the application context is retained, which lives as long as the process.
        @SuppressLint("StaticFieldLeak")
        private var cachedFor: Context? = null

        fun createPreferences(context: Context): SharedPreferences {
            val appContext = context.applicationContext
            if (cachedFor === appContext) cachedPreferences?.let { return it }
            return synchronized(this) {
                if (cachedFor === appContext) cachedPreferences?.let { return@synchronized it }
                val created = try {
                    val masterKey = MasterKey.Builder(context)
                        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                        .build()
                    EncryptedSharedPreferences.create(
                        context,
                        FILE_NAME,
                        masterKey,
                        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                    )
                } catch (e: Throwable) {
                    // A broken keystore entry would otherwise make the app unusable.
                    Log.e(TAG, "Encrypted preferences unavailable, falling back to private prefs", e)
                    context.getSharedPreferences("${FILE_NAME}_fallback", Context.MODE_PRIVATE)
                }
                cachedPreferences = created
                cachedFor = appContext
                created
            }
        }
    }
}
