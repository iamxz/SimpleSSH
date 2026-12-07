package com.iamxz.simplessh.ui

import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import com.iamxz.simplessh.R
import com.iamxz.simplessh.data.Host
import com.iamxz.simplessh.data.HostAuth
import com.iamxz.simplessh.data.HostStore
import com.iamxz.simplessh.databinding.ActivityHostEditBinding
import com.iamxz.simplessh.util.applySystemBarAndImeInsets
import java.util.UUID

class HostEditActivity : AppCompatActivity() {

    private lateinit var binding: ActivityHostEditBinding
    private lateinit var store: HostStore
    private var existing: Host? = null

    private val openKeyDocument = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importKey(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityHostEditBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.root.applySystemBarAndImeInsets()

        store = HostStore(this)
        existing = intent.getStringExtra(EXTRA_HOST_ID)?.let { store.find(it) }
        supportActionBar?.title = getString(
            if (existing == null) R.string.add_host else R.string.edit_host
        )

        binding.authGroup.setOnCheckedChangeListener { _, checkedId ->
            updateAuthVisibility(checkedId == R.id.authKey)
        }
        binding.importKey.setOnClickListener { openKeyDocument.launch(arrayOf("*/*")) }
        binding.saveButton.setOnClickListener { save() }

        existing?.let { populate(it) }
    }

    private fun populate(host: Host) {
        binding.label.setText(host.label)
        binding.host.setText(host.host)
        binding.port.setText(host.port.toString())
        binding.username.setText(host.username)
        binding.password.setText(host.password)
        binding.privateKey.setText(host.privateKey)
        binding.passphrase.setText(host.passphrase)
        if (host.auth == HostAuth.KEY) {
            binding.authKey.isChecked = true
            updateAuthVisibility(true)
        } else {
            binding.authPassword.isChecked = true
            updateAuthVisibility(false)
        }
    }

    private fun updateAuthVisibility(keyAuth: Boolean) {
        binding.passwordGroup.visibility = if (keyAuth) android.view.View.GONE else android.view.View.VISIBLE
        binding.keyGroup.visibility = if (keyAuth) android.view.View.VISIBLE else android.view.View.GONE
    }

    private fun importKey(uri: Uri) {
        try {
            val text = contentResolver.openInputStream(uri)?.use { stream ->
                stream.bufferedReader().readText()
            }
            when {
                text.isNullOrBlank() -> toast(R.string.key_read_failed)
                text.length > MAX_KEY_LENGTH -> toast(R.string.key_too_large)
                else -> {
                    binding.privateKey.setText(text.trim())
                    binding.privateKey.error = null
                }
            }
        } catch (e: Exception) {
            toast(R.string.key_read_failed)
        }
    }

    private fun save() {
        clearErrors()
        val hostAddress = binding.host.text?.toString()?.trim().orEmpty()
        val username = binding.username.text?.toString()?.trim().orEmpty()
        val port = binding.port.text?.toString()?.trim()?.toIntOrNull()
        val keyAuth = binding.authKey.isChecked
        val password = binding.password.text?.toString().orEmpty()
        val privateKey = binding.privateKey.text?.toString()?.trim().orEmpty()

        if (hostAddress.isEmpty()) {
            binding.host.error = getString(R.string.host_required)
            binding.host.requestFocus()
            return
        }
        if (username.isEmpty()) {
            binding.username.error = getString(R.string.username_required)
            binding.username.requestFocus()
            return
        }
        if (port == null || port !in 1..65535) {
            binding.port.error = getString(R.string.invalid_port)
            binding.port.requestFocus()
            return
        }
        if (!keyAuth && password.isEmpty()) {
            binding.password.error = getString(R.string.password_required)
            binding.password.requestFocus()
            return
        }
        if (keyAuth && privateKey.isEmpty()) {
            binding.privateKey.error = getString(R.string.key_required)
            binding.privateKey.requestFocus()
            return
        }

        val host = Host(
            id = existing?.id ?: UUID.randomUUID().toString(),
            label = binding.label.text?.toString()?.trim().orEmpty(),
            host = hostAddress,
            port = port,
            username = username,
            auth = if (keyAuth) HostAuth.KEY else HostAuth.PASSWORD,
            password = password,
            privateKey = privateKey,
            passphrase = binding.passphrase.text?.toString().orEmpty()
        )
        store.save(host)
        Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun clearErrors() {
        binding.host.error = null
        binding.username.error = null
        binding.port.error = null
        binding.password.error = null
        binding.privateKey.error = null
    }

    private fun toast(messageRes: Int) {
        Toast.makeText(this, messageRes, Toast.LENGTH_SHORT).show()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    companion object {
        const val EXTRA_HOST_ID = "extra_host_id"
        private const val MAX_KEY_LENGTH = 100_000
    }
}
