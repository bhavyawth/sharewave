package com.sharewave.app.adapters

import android.graphics.BitmapFactory
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.sharewave.app.databinding.ItemPeerBinding
import com.sharewave.app.models.Peer
import java.io.File

class PeerAdapter(
    private val selfId: String = "",
    private val isHost: Boolean = false,
    private val onPeerClick: (Peer) -> Unit,
    private val onKickClick: ((Peer) -> Unit)? = null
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

            // Show full IP for self, last segment for others; show HOST label for host
            binding.tvPeerIp.text = when {
                peer.isHost -> "HOST"
                peer.id == selfId -> peer.ip
                else -> if (peer.ip.isNotEmpty()) peer.ip else "…"
            }

            // Profile picture or initial avatar
            val picPath = peer.profilePicturePath
            if (!picPath.isNullOrEmpty()) {
                val file = File(picPath)
                if (file.exists()) {
                    try {
                        val bmp = BitmapFactory.decodeFile(file.absolutePath)
                        if (bmp != null) {
                            binding.ivProfilePic.setImageBitmap(bmp)
                            binding.ivProfilePic.visibility = android.view.View.VISIBLE
                            binding.tvPeerInitial.visibility = android.view.View.GONE
                        } else {
                            showInitial(peer)
                        }
                    } catch (e: Exception) {
                        showInitial(peer)
                    }
                } else {
                    showInitial(peer)
                }
            } else {
                showInitial(peer)
            }

            val colors = listOf(
                0xFF6C63FF.toInt(), 0xFF00BFA5.toInt(), 0xFFFF6584.toInt(),
                0xFF43A047.toInt(), 0xFFFF8F00.toInt(), 0xFF1565C0.toInt()
            )
            val pos = bindingAdapterPosition.takeIf { it >= 0 } ?: 0
            binding.cvAvatar.setCardBackgroundColor(colors[pos % colors.size])

            binding.ivHostBadge.visibility =
                if (peer.isHost) android.view.View.VISIBLE else android.view.View.GONE

            // Show kick button only for host, and only for non-self peers
            if (isHost && peer.id != selfId && !peer.isHost) {
                binding.btnKick.visibility = android.view.View.VISIBLE
                binding.btnKick.setOnClickListener { onKickClick?.invoke(peer) }
            } else {
                binding.btnKick.visibility = android.view.View.GONE
            }

            binding.root.setOnClickListener { onPeerClick(peer) }
        }

        private fun showInitial(peer: Peer) {
            binding.ivProfilePic.visibility = android.view.View.GONE
            binding.tvPeerInitial.visibility = android.view.View.VISIBLE
            binding.tvPeerInitial.text = peer.name.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
        }
    }

    class DiffCallback : DiffUtil.ItemCallback<Peer>() {
        override fun areItemsTheSame(old: Peer, new: Peer) = old.id == new.id
        override fun areContentsTheSame(old: Peer, new: Peer) = old == new
    }
}
