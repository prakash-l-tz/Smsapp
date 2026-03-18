package com.example.smsapp

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView

/**
 * Displays one row per conversation (the most recent message for each contact).
 *
 * NORMAL mode  — tap a row → opens ChatActivity for that number.
 *                long-press → enters SELECTION mode.
 *
 * SELECTION mode — tap toggles the checkbox.
 *                  checkboxes are visible.
 *                  [onSelectionChanged] is called with the current count so
 *                  MainActivity can show/hide the delete bar.
 *
 * Call [clearSelection] to exit selection mode (e.g. after deleting or Cancel).
 */
class ConversationAdapter(
    private val onItemClick:        (phone: String) -> Unit,
    private val onSelectionChanged: (selectedCount: Int) -> Unit
) : ListAdapter<ChatMessage, ConversationAdapter.ViewHolder>(DIFF_CALLBACK) {

    // Phones currently ticked by the user
    private val selectedPhones = mutableSetOf<String>()

    var isSelectionMode: Boolean = false
        private set

    // ── Public API ───────────────────────────────────────────────────────────

    fun clearSelection() {
        selectedPhones.clear()
        isSelectionMode = false
        notifyDataSetChanged()
    }

    /** Returns a snapshot of the currently selected phone numbers. */
    fun getSelectedPhones(): Set<String> = selectedPhones.toSet()

    // ── Adapter internals ────────────────────────────────────────────────────

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_conversation, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    // ── ViewHolder ───────────────────────────────────────────────────────────

    inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {

        private val checkBox:  CheckBox = view.findViewById(R.id.checkbox)
        private val tvAvatar:  TextView = view.findViewById(R.id.tvAvatar)
        private val tvPhone:   TextView = view.findViewById(R.id.tvPhone)
        private val tvPreview: TextView = view.findViewById(R.id.tvPreview)
        private val tvTime:    TextView = view.findViewById(R.id.tvTime)

        fun bind(msg: ChatMessage) {
            val phone = msg.phoneNumber

            // Avatar — first digit (or '?' for unknown)
            tvAvatar.text = phone.firstOrNull { it.isDigit() }?.toString() ?: "?"

            tvPhone.text   = phone
            tvPreview.text = if (msg.isSent) "You: ${msg.body}" else msg.body
            tvTime.text    = ChatAdapter.formatTime(msg.timestamp)

            // Show/hide checkbox based on mode
            checkBox.visibility = if (isSelectionMode) View.VISIBLE else View.GONE
            checkBox.isChecked  = phone in selectedPhones

            // Tint the background when selected
            itemView.isActivated = phone in selectedPhones

            itemView.setOnClickListener {
                if (isSelectionMode) {
                    toggle(phone)
                } else {
                    onItemClick(phone)
                }
            }

            itemView.setOnLongClickListener {
                if (!isSelectionMode) {
                    isSelectionMode = true
                    toggle(phone)
                }
                true   // consume the event
            }
        }

        private fun toggle(phone: String) {
            if (phone in selectedPhones) selectedPhones.remove(phone)
            else                         selectedPhones.add(phone)

            // If user deselected the last item, exit selection mode
            if (selectedPhones.isEmpty()) isSelectionMode = false

            notifyDataSetChanged()                  // refresh all rows (checkboxes)
            onSelectionChanged(selectedPhones.size) // tell MainActivity the count
        }
    }

    // ── DiffUtil ─────────────────────────────────────────────────────────────

    companion object {
        private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<ChatMessage>() {
            override fun areItemsTheSame(old: ChatMessage, new: ChatMessage) =
                old.phoneNumber == new.phoneNumber

            override fun areContentsTheSame(old: ChatMessage, new: ChatMessage) =
                old == new
        }
    }
}