package com.sharewave.app.adapters

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.sharewave.app.databinding.ItemPeerBinding
import com.sharewave.app.models.Peer

class PeerAdapter(
    private val onPeerClick: (Peer) -> Unit
) : ListAdapter<Peer, PeerAdapter.PeerViewHolder>(DiffCallback()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PeerViewHolder {
        val binding = ItemPeerBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return PeerViewHolder(binding)
    }

    override fun onBindViewHolder(holder: PeerViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class PeerViewHolder(private val binding: ItemPeerBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(peer: Peer) {
            binding.tvPeerName.text = peer.name
            binding.tvPeerIp.text = if (peer.isHost) "HOST" else peer.ip.takeLast(7)
            binding.tvPeerInitial.text = peer.name.firstOrNull()?.uppercaseChar()?.toString() ?: "?"

            // Color by position for visual variety
            val colors = listOf(
                0xFF6C63FF.toInt(), 0xFF00BFA5.toInt(), 0xFFFF6584.toInt(),
                0xFF43A047.toInt(), 0xFFFF8F00.toInt(), 0xFF1565C0.toInt()
            )
            binding.cvAvatar.setCardBackgroundColor(colors[adapterPosition % colors.size])

            binding.ivHostBadge.visibility = if (peer.isHost)
                android.view.View.VISIBLE else android.view.View.GONE

            binding.root.setOnClickListener { onPeerClick(peer) }
        }
    }

    class DiffCallback : DiffUtil.ItemCallback<Peer>() {
        override fun areItemsTheSame(old: Peer, new: Peer) = old.id == new.id
        override fun areContentsTheSame(old: Peer, new: Peer) = old == new
    }
}
