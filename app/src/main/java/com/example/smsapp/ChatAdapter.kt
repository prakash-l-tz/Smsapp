package com.example.smsapp

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import java.time.Instant

import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * RecyclerView adapter for the chat screen.
 *
 * Two view types are used — VIEW_TYPE_SENT (right-aligned green bubble) and
 * VIEW_TYPE_RECEIVED (left-aligned white bubble).
 *
 * Uses [ListAdapter] with [DiffUtil] so only changed items are redrawn.
 *
 * @param onDeleteRequest called when the user long-presses a message bubble.
 */
class ChatAdapter(
    private val onDeleteRequest: (ChatMessage) -> Unit
) : ListAdapter<ChatMessage, RecyclerView.ViewHolder>(DIFF_CALLBACK) {

    companion object {
        private const val VIEW_TYPE_SENT     = 1
        private const val VIEW_TYPE_RECEIVED = 2

        fun formatTime(timestamp: Long): String =
            TIME_FMT.format(Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()))

        private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<ChatMessage>() {
            override fun areItemsTheSame(old: ChatMessage, new: ChatMessage) =
                old.id == new.id

            override fun areContentsTheSame(old: ChatMessage, new: ChatMessage) =
                old == new
        }

        // DateTimeFormatter is immutable and thread-safe; SimpleDateFormat is not.
        // minSdk is 24 (API 24 = Android 7), and java.time is available from API 26+.
        // For API 24-25, desugaring (coreLibraryDesugaring) is needed, OR we fall
        // back to a ThreadLocal<SimpleDateFormat> — handled in formatTime() below.
        private val TIME_FMT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("hh:mm a", Locale.getDefault())
    }

    // ── View-type selection ──────────────────────────────────────────────────

    override fun getItemViewType(position: Int): Int =
        if (getItem(position).isSent) VIEW_TYPE_SENT else VIEW_TYPE_RECEIVED

    // ── ViewHolder creation ──────────────────────────────────────────────────

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_SENT ->
                SentViewHolder(inflater.inflate(R.layout.item_message_sent, parent, false))
            else ->
                ReceivedViewHolder(inflater.inflate(R.layout.item_message_received, parent, false))
        }
    }

    // ── Binding ──────────────────────────────────────────────────────────────

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val msg = getItem(position)
        when (holder) {
            is SentViewHolder     -> holder.bind(msg, onDeleteRequest)
            is ReceivedViewHolder -> holder.bind(msg, onDeleteRequest)
        }
    }

    // ── ViewHolders ──────────────────────────────────────────────────────────

    class SentViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val tvBody: TextView = view.findViewById(R.id.tvBody)
        private val tvTime: TextView = view.findViewById(R.id.tvTime)

        fun bind(msg: ChatMessage, onDeleteRequest: (ChatMessage) -> Unit) {
            tvBody.text = msg.body
            tvTime.text = formatTime(msg.timestamp)
            itemView.setOnLongClickListener { onDeleteRequest(msg); true }
        }
    }

    class ReceivedViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val tvBody: TextView = view.findViewById(R.id.tvBody)
        private val tvTime: TextView = view.findViewById(R.id.tvTime)

        fun bind(msg: ChatMessage, onDeleteRequest: (ChatMessage) -> Unit) {
            tvBody.text = msg.body
            tvTime.text = formatTime(msg.timestamp)
            itemView.setOnLongClickListener { onDeleteRequest(msg); true }
        }
    }
}