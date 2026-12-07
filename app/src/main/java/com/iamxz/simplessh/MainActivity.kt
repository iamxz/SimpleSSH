package com.iamxz.simplessh

import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.PopupMenu
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.iamxz.simplessh.data.Host
import com.iamxz.simplessh.data.HostStore
import com.iamxz.simplessh.databinding.ActivityMainBinding
import com.iamxz.simplessh.session.TerminalSession
import com.iamxz.simplessh.session.TerminalSessionManager
import com.iamxz.simplessh.terminal.TerminalActivity
import com.iamxz.simplessh.ui.HostAdapter
import com.iamxz.simplessh.ui.HostEditActivity
import com.iamxz.simplessh.ui.SettingsActivity
import com.iamxz.simplessh.util.applySystemBarAndImeInsets

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var store: HostStore
    private lateinit var adapter: HostAdapter

    private val sessionsListener = TerminalSessionManager.Listener { reloadHosts() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        binding.root.applySystemBarAndImeInsets()

        store = HostStore(this)
        adapter = HostAdapter(
            onConnect = { openTerminal(it) },
            onHostMenu = { host, anchor -> showHostMenu(host, anchor) }
        )
        binding.hostList.layoutManager = LinearLayoutManager(this)
        binding.hostList.adapter = adapter
        binding.addButton.setOnClickListener { openEditor(null) }
    }

    override fun onStart() {
        super.onStart()
        TerminalSessionManager.addListener(sessionsListener)
        reloadHosts()
    }

    override fun onStop() {
        TerminalSessionManager.removeListener(sessionsListener)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        reloadHosts()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main_menu, menu)
        val icon = menu.findItem(R.id.action_settings)?.icon
        if (icon != null) {
            icon.setTint(
                MaterialColors.getColor(
                    binding.toolbar,
                    com.google.android.material.R.attr.colorOnSurface
                )
            )
        }
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_settings -> {
                startActivity(Intent(this, SettingsActivity::class.java))
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun reloadHosts() {
        adapter.submit(store.load(), TerminalSessionManager.activeSessions())
    }

    private fun openEditor(hostId: String?) {
        startActivity(
            Intent(this, HostEditActivity::class.java).apply {
                if (hostId != null) putExtra(HostEditActivity.EXTRA_HOST_ID, hostId)
            }
        )
    }

    private fun openTerminal(host: Host) {
        startActivity(
            Intent(this, TerminalActivity::class.java)
                .putExtra(TerminalActivity.EXTRA_HOST_ID, host.id)
        )
    }

    private fun showHostMenu(host: Host, anchor: View) {
        val liveSession = TerminalSessionManager.find(host.id)
        val popup = PopupMenu(this, anchor)
        popup.menuInflater.inflate(R.menu.host_item_menu, popup.menu)
        popup.menu.findItem(R.id.action_disconnect)?.isVisible = liveSession != null
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_connect -> {
                    openTerminal(host)
                    true
                }
                R.id.action_disconnect -> {
                    liveSession?.let { confirmDisconnectSession(it) }
                    true
                }
                R.id.action_edit -> {
                    openEditor(host.id)
                    true
                }
                R.id.action_delete -> {
                    confirmDelete(host)
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun confirmDisconnectSession(session: TerminalSession) {
        val name = session.host?.displayName ?: session.title
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.session_disconnect_title)
            .setMessage(getString(R.string.session_disconnect_message, name))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.disconnect) { _, _ -> session.disconnect() }
            .show()
    }

    private fun confirmDelete(host: Host) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_host_title)
            .setMessage(getString(R.string.delete_host_message, host.displayName))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                store.delete(host.id)
                reloadHosts()
            }
            .show()
    }
}
