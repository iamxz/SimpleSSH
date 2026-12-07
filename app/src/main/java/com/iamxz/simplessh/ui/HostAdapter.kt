package com.iamxz.simplessh.ui

import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.iamxz.simplessh.R
import com.iamxz.simplessh.data.Host
import com.iamxz.simplessh.data.HostAuth
import com.iamxz.simplessh.databinding.ItemHostBinding
import com.iamxz.simplessh.session.TerminalSession

/**
 * One row per saved host. A host with a live session keeps its normal row and
 * shows the session state in the detail line instead of being listed a second
 * time under a separate section.
 */
class HostAdapter(
    private val onConnect: (Host) -> Unit,
    private val onHostMenu: (Host, View) -> Unit
) : RecyclerView.Adapter<HostAdapter.ViewHolder>() {

    private data class Row(val host: Host, val session: TerminalSession?)

    private var rows: List<Row> = emptyList()

    fun submit(hosts: List<Host>, sessions: List<TerminalSession>) {
        val byHost = sessions.filter { it.isActive }.associateBy { it.id }
        rows = hosts.map { Row(it, byHost[it.id]) }
        notifyDataSetChanged()
    }

    class ViewHolder(val binding: ItemHostBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemHostBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun getItemCount(): Int = rows.size

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val row = rows[position]
        bindHost(holder, row.host, row.session)
    }

    private fun bindHost(holder: ViewHolder, host: Host, session: TerminalSession?) {
        val context = holder.itemView.context
        val binding = holder.binding
        binding.avatar.text = context.getString(R.string.avatar_prompt)
        binding.hostName.text = host.displayName
        val authLabel = context.getString(
            if (host.auth == HostAuth.KEY) R.string.auth_key else R.string.auth_password
        )
        val details = context.getString(R.string.host_details, host.endpoint, authLabel)
        binding.hostDetails.text = if (session != null) {
            statusDetails(context, statusRes(session), details)
        } else {
            details
        }
        binding.itemMenu.visibility = View.VISIBLE
        binding.itemMenu.setOnClickListener { onHostMenu(host, it) }
        holder.itemView.setOnClickListener { onConnect(host) }
        holder.itemView.setOnLongClickListener {
            onHostMenu(host, it)
            true
        }
    }

    private fun statusRes(session: TerminalSession): Int = when (session.state) {
        TerminalSession.State.CONNECTING,
        TerminalSession.State.OPENING_SHELL -> R.string.session_connecting
        else -> R.string.session_in_progress
    }

    /** Prefixes a green dot plus a status label so live rows stand out. */
    private fun statusDetails(context: Context, statusRes: Int, detail: String): CharSequence {
        val builder = SpannableStringBuilder("●")
        builder.setSpan(
            ForegroundColorSpan(ContextCompat.getColor(context, R.color.terminal_green)),
            0,
            builder.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        builder.append(' ').append(context.getString(statusRes))
        if (detail.isNotEmpty()) builder.append(" · ").append(detail)
        return builder
    }
}
