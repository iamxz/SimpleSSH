package com.sshterm.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.sshterm.R
import com.sshterm.data.Host
import com.sshterm.data.HostAuth
import com.sshterm.databinding.ItemHostBinding

class HostAdapter(
    private val onConnect: (Host) -> Unit,
    private val onMenu: (Host, View) -> Unit
) : RecyclerView.Adapter<HostAdapter.ViewHolder>() {

    private val hosts = mutableListOf<Host>()

    fun submit(newHosts: List<Host>) {
        hosts.clear()
        hosts.addAll(newHosts)
        notifyDataSetChanged()
    }

    class ViewHolder(val binding: ItemHostBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemHostBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun getItemCount(): Int = hosts.size

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val host = hosts[position]
        val context = holder.itemView.context
        holder.binding.hostName.text = host.displayName
        val authLabel = context.getString(
            if (host.auth == HostAuth.KEY) R.string.auth_key else R.string.auth_password
        )
        holder.binding.hostDetails.text = context.getString(R.string.host_details, host.endpoint, authLabel)

        holder.itemView.setOnClickListener { onConnect(host) }
        holder.itemView.setOnLongClickListener {
            onMenu(host, it)
            true
        }
        holder.binding.itemMenu.setOnClickListener { onMenu(host, it) }
    }
}
