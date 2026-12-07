package com.iamxz.simplessh.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.iamxz.simplessh.R
import com.iamxz.simplessh.data.Host
import com.iamxz.simplessh.data.HostAuth
import com.iamxz.simplessh.databinding.ItemHostBinding

class HostAdapter(
    private val onLocal: () -> Unit,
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

    override fun getItemCount(): Int = hosts.size + 1

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val context = holder.itemView.context
        if (position == 0) {
            holder.binding.avatar.text = context.getString(R.string.avatar_prompt)
            holder.binding.hostName.text = context.getString(R.string.local_terminal)
            holder.binding.hostDetails.text = context.getString(R.string.local_terminal_details)
            holder.binding.itemMenu.visibility = View.GONE
            holder.itemView.setOnClickListener { onLocal() }
            holder.itemView.setOnLongClickListener(null)
            return
        }

        val host = hosts[position - 1]
        holder.binding.itemMenu.visibility = View.VISIBLE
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
