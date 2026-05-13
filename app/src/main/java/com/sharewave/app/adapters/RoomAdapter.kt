package com.sharewave.app.adapters

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.sharewave.app.databinding.ItemRoomBinding
import com.sharewave.app.models.Room

class RoomAdapter(
    private val onRoomClick: (Room) -> Unit
) : ListAdapter<Room, RoomAdapter.RoomViewHolder>(DiffCallback()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RoomViewHolder {
        val binding = ItemRoomBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return RoomViewHolder(binding)
    }

    override fun onBindViewHolder(holder: RoomViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class RoomViewHolder(private val binding: ItemRoomBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(room: Room) {
            binding.tvRoomName.text = room.name
            binding.tvRoomInitial.text = room.name.firstOrNull()?.uppercaseChar()?.toString() ?: "R"
            // Show full IP:port
            binding.tvRoomHost.text = "Host: ${room.hostIp}:${room.port}"
            val count = room.participantCount
            binding.tvParticipantCount.text = "$count participant${if (count != 1) "s" else ""}"
            binding.root.setOnClickListener { onRoomClick(room) }
        }
    }

    class DiffCallback : DiffUtil.ItemCallback<Room>() {
        override fun areItemsTheSame(old: Room, new: Room) = old.id == new.id
        override fun areContentsTheSame(old: Room, new: Room) = old == new
    }
}
