package com.sharewave.app.adapters

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.sharewave.app.R
import com.sharewave.app.databinding.ItemTransferBinding
import com.sharewave.app.models.TransferInfo
import com.sharewave.app.models.TransferStatus

class TransferAdapter(
    private val onItemClick: (TransferInfo) -> Unit
) : ListAdapter<TransferInfo, TransferAdapter.TransferViewHolder>(DiffCallback()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TransferViewHolder {
        val binding = ItemTransferBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return TransferViewHolder(binding)
    }

    override fun onBindViewHolder(holder: TransferViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class TransferViewHolder(private val binding: ItemTransferBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(info: TransferInfo) {
            binding.tvFileName.text = info.fileItem.name
            binding.tvFileSize.text = info.fileItem.formattedSize()
            binding.tvPeerName.text = if (info.isSending) "→ ${info.peerName}" else "← ${info.peerName}"
            binding.progressBar.progress = info.progress
            binding.tvProgress.text = "${info.progress}%"

            val ctx = binding.root.context
            when (info.status) {
                TransferStatus.PENDING -> {
                    binding.tvStatus.text = "Pending"
                    binding.tvStatus.setTextColor(ctx.getColor(R.color.status_connecting))
                    binding.progressBar.visibility = View.VISIBLE
                    binding.progressBar.isIndeterminate = true
                }
                TransferStatus.IN_PROGRESS -> {
                    binding.tvStatus.text = if (info.isSending) "Sending" else "Receiving"
                    binding.tvStatus.setTextColor(ctx.getColor(R.color.status_connected))
                    binding.progressBar.visibility = View.VISIBLE
                    binding.progressBar.isIndeterminate = false
                }
                TransferStatus.COMPLETED -> {
                    binding.tvStatus.text = "✓ Done"
                    binding.tvStatus.setTextColor(ctx.getColor(R.color.status_host))
                    binding.progressBar.visibility = View.GONE
                    binding.tvProgress.text = "100%"
                }
                TransferStatus.FAILED -> {
                    binding.tvStatus.text = "✗ Failed"
                    binding.tvStatus.setTextColor(ctx.getColor(R.color.error_red))
                    binding.progressBar.visibility = View.GONE
                }
                TransferStatus.CANCELLED -> {
                    binding.tvStatus.text = "Cancelled"
                    binding.tvStatus.setTextColor(ctx.getColor(R.color.status_disconnected))
                    binding.progressBar.visibility = View.GONE
                }
            }

            // File type icon
            binding.ivFileType.setImageResource(
                when {
                    info.fileItem.isImage -> R.drawable.ic_image
                    info.fileItem.isVideo -> R.drawable.ic_video
                    info.fileItem.isAudio -> R.drawable.ic_audio
                    else -> R.drawable.ic_file
                }
            )

            binding.root.setOnClickListener { onItemClick(info) }
        }
    }

    class DiffCallback : DiffUtil.ItemCallback<TransferInfo>() {
        override fun areItemsTheSame(a: TransferInfo, b: TransferInfo) =
            a.transferId == b.transferId
        override fun areContentsTheSame(a: TransferInfo, b: TransferInfo) =
            a.status == b.status && a.progress == b.progress && a.errorMessage == b.errorMessage
    }
}
