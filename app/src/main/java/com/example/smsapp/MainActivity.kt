package com.example.smsapp

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Telephony
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Home screen — shows all conversations and lets the user:
 *
 *  • See all existing SMS conversations from the device automatically.
 *  • Type any phone number and tap "Open" to open (or start) that chat.
 *  • Tap a conversation row to open it.
 *  • Long-press → multi-select mode → tick rows → Delete or Cancel.
 *  • Back button exits multi-select before closing the activity.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var toolbar:          MaterialToolbar
    private lateinit var etPhone:          EditText
    private lateinit var btnOpenChat:      Button
    private lateinit var deleteBar:        LinearLayout
    private lateinit var tvSelectedCount:  TextView
    private lateinit var btnCancelSelect:  Button
    private lateinit var btnDelete:        Button
    private lateinit var tvEmpty:          TextView
    private lateinit var recyclerView:     RecyclerView
    private lateinit var adapter:          ConversationAdapter
    private lateinit var dao:              ChatDao

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        toolbar         = findViewById(R.id.toolbar)
        etPhone         = findViewById(R.id.etNumber)
        btnOpenChat     = findViewById(R.id.btnOpenChat)
        deleteBar       = findViewById(R.id.deleteBar)
        tvSelectedCount = findViewById(R.id.tvSelectedCount)
        btnCancelSelect = findViewById(R.id.btnCancelSelect)
        btnDelete       = findViewById(R.id.btnDelete)
        tvEmpty         = findViewById(R.id.tvEmpty)
        recyclerView    = findViewById(R.id.recyclerConversations)

        setSupportActionBar(toolbar)

        dao = ChatDatabase.getInstance(this).chatDao()

        adapter = ConversationAdapter(
            onItemClick        = { phone -> openChat(phone) },
            onSelectionChanged = { count -> updateSelectionUi(count) }
        )
        recyclerView.adapter = adapter
        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.addItemDecoration(
            DividerItemDecoration(this, DividerItemDecoration.VERTICAL)
        )

        btnOpenChat.setOnClickListener { openFromInput() }
        etPhone.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO) { openFromInput(); true } else false
        }

        btnCancelSelect.setOnClickListener {
            adapter.clearSelection()
            updateSelectionUi(0)
        }
        btnDelete.setOnClickListener { confirmDelete() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (adapter.isSelectionMode) {
                    adapter.clearSelection()
                    updateSelectionUi(0)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        observeConversations()
    }

    // ── Observe conversations (Room + device SMS merged) ──────────────────────

    /**
     * Every time Room changes (new message sent, received, or deleted), we:
     *  1. Collect the updated Room list.
     *  2. Read device SMS conversations from the content provider on IO.
     *  3. Merge the two lists — one row per unique phone number, newest first.
     *
     * This means all existing SMS on the phone appear automatically, not just
     * messages sent/received through this app.
     */
    private fun observeConversations() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                dao.getConversations().collect { roomConversations ->
                    val deviceConversations = withContext(Dispatchers.IO) {
                        readDeviceConversations()
                    }
                    val merged = mergeConversations(roomConversations, deviceConversations)
                    adapter.submitList(merged)
                    tvEmpty.visibility = if (merged.isEmpty()) View.VISIBLE else View.GONE
                }
            }
        }
    }

    // ── Read device SMS content provider ──────────────────────────────────────

    /**
     * Queries the system SMS content provider and returns one [ChatMessage] per
     * unique (normalized) phone number — the most recent message for each.
     *
     * Returns an empty list if READ_SMS permission has not been granted yet.
     */
    private fun readDeviceConversations(): List<ChatMessage> {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_SMS)
            != PackageManager.PERMISSION_GRANTED
        ) return emptyList()

        val result = mutableListOf<ChatMessage>()
        val seen   = mutableSetOf<String>()   // normalized phone numbers already added

        // Query all SMS newest-first so the first hit per address IS the latest.
        val cursor = contentResolver.query(
            Telephony.Sms.CONTENT_URI,
            arrayOf(
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE,
                Telephony.Sms.TYPE
            ),
            null, null,
            "${Telephony.Sms.DATE} DESC"
        ) ?: return result

        cursor.use { c ->
            val idxAddress = c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
            val idxBody    = c.getColumnIndexOrThrow(Telephony.Sms.BODY)
            val idxDate    = c.getColumnIndexOrThrow(Telephony.Sms.DATE)
            val idxType    = c.getColumnIndexOrThrow(Telephony.Sms.TYPE)

            while (c.moveToNext()) {
                val address    = c.getString(idxAddress) ?: continue
                val normalized = address.filter { it.isDigit() }.takeLast(10)
                if (normalized.isEmpty() || normalized in seen) continue
                seen.add(normalized)

                result.add(
                    ChatMessage(
                        phoneNumber = normalized,
                        body        = c.getString(idxBody) ?: "",
                        timestamp   = c.getLong(idxDate),
                        isSent      = c.getInt(idxType) == Telephony.Sms.MESSAGE_TYPE_SENT
                    )
                )
            }
        }

        return result
    }

    // ── Merge Room + device conversations ────────────────────────────────────

    /**
     * Combines Room and device-SMS conversations into a single list.
     *
     * Strategy:
     *  - Start with the device list (has full history).
     *  - For any phone number also found in Room, keep whichever entry has the
     *    more recent timestamp (Room wins for messages just sent through the app
     *    because they appear in Room before the content provider catches up).
     *  - Sort the final map by timestamp descending.
     */
    private fun mergeConversations(
        room:   List<ChatMessage>,
        device: List<ChatMessage>
    ): List<ChatMessage> {
        // phone (normalized) → latest ChatMessage
        val map = LinkedHashMap<String, ChatMessage>()

        device.forEach { map[it.phoneNumber] = it }

        room.forEach { msg ->
            val current = map[msg.phoneNumber]
            if (current == null || msg.timestamp > current.timestamp) {
                map[msg.phoneNumber] = msg
            }
        }

        return map.values.sortedByDescending { it.timestamp }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private fun openFromInput() {
        val phone = etPhone.text.toString().trim()
        if (phone.isEmpty()) {
            Toast.makeText(this, "Enter a phone number", Toast.LENGTH_SHORT).show()
            return
        }
        etPhone.text.clear()
        openChat(phone)
    }

    private fun openChat(phone: String) {
        startActivity(
            Intent(this, ChatActivity::class.java)
                .putExtra(ChatActivity.EXTRA_PHONE, phone)
        )
    }

    private fun updateSelectionUi(count: Int) {
        if (count == 0) {
            deleteBar.visibility    = View.GONE
            supportActionBar?.title = "Messages"
        } else {
            deleteBar.visibility    = View.VISIBLE
            tvSelectedCount.text    = "$count selected"
            supportActionBar?.title = "$count selected"
        }
    }

    private fun confirmDelete() {
        val selected = adapter.getSelectedPhones()
        if (selected.isEmpty()) return

        val label = if (selected.size == 1) "1 conversation" else "${selected.size} conversations"
        AlertDialog.Builder(this)
            .setTitle("Delete")
            .setMessage("Delete $label? This cannot be undone.")
            .setPositiveButton("Delete") { _, _ ->
                lifecycleScope.launch {
                    selected.forEach { phone -> dao.deleteAllForPhone(phone) }
                    adapter.clearSelection()
                    updateSelectionUi(0)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}