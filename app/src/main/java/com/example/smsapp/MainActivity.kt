package com.example.smsapp

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.ContactsContract
import android.provider.Telephony
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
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
 *  • Tap the contacts icon to pick a number from saved contacts.
 *  • Tap a conversation row to open it.
 *  • Long-press → multi-select mode → tick rows → Delete or Cancel.
 *  • Back button exits multi-select before closing the activity.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var toolbar:          MaterialToolbar
    private lateinit var etPhone:          EditText
    private lateinit var btnOpenChat:      Button
    private lateinit var btnPickContact:   ImageButton
    private lateinit var deleteBar:        LinearLayout
    private lateinit var tvSelectedCount:  TextView
    private lateinit var btnCancelSelect:  Button
    private lateinit var btnDelete:        Button
    private lateinit var tvEmpty:          TextView
    private lateinit var recyclerView:     RecyclerView
    private lateinit var adapter:          ConversationAdapter
    private lateinit var dao:              ChatDao

    // ── Contact picker launcher ───────────────────────────────────────────────

    private val contactPickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            result.data?.data?.let { uri ->
                contentResolver.query(
                    uri,
                    arrayOf(
                        ContactsContract.CommonDataKinds.Phone.NUMBER,
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
                    ),
                    null, null, null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val rawNumber = cursor.getString(0) ?: return@use
                        // Strip non-digit characters and keep the number clean
                        val cleaned = rawNumber.filter { it.isDigit() || it == '+' }
                        etPhone.setText(cleaned)
                        etPhone.setSelection(cleaned.length)
                    }
                }
            }
        }
    }

    // ── Permission launcher for READ_CONTACTS ─────────────────────────────────

    private val requestContactsPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) launchContactPicker()
        else Toast.makeText(this, "Contact permission denied", Toast.LENGTH_SHORT).show()
    }

    // ── Lifecycle ─────────────────────────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        toolbar         = findViewById(R.id.toolbar)
        etPhone         = findViewById(R.id.etNumber)
        btnOpenChat     = findViewById(R.id.btnOpenChat)
        btnPickContact  = findViewById(R.id.btnPickContact)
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

        // Open contact picker when the person icon is tapped
        btnPickContact.setOnClickListener { pickContact() }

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

    // ── Contact picker ────────────────────────────────────────────────────────

    private fun pickContact() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS)
            == PackageManager.PERMISSION_GRANTED
        ) {
            launchContactPicker()
        } else {
            requestContactsPermission.launch(Manifest.permission.READ_CONTACTS)
        }
    }

    private fun launchContactPicker() {
        val intent = Intent(Intent.ACTION_PICK).apply {
            type = ContactsContract.CommonDataKinds.Phone.CONTENT_TYPE
        }
        contactPickerLauncher.launch(intent)
    }

    // ── Observe conversations (Room + device SMS merged) ──────────────────────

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

    private fun readDeviceConversations(): List<ChatMessage> {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_SMS)
            != PackageManager.PERMISSION_GRANTED
        ) return emptyList()

        val result = mutableListOf<ChatMessage>()
        val seen   = mutableSetOf<String>()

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

    private fun mergeConversations(
        room:   List<ChatMessage>,
        device: List<ChatMessage>
    ): List<ChatMessage> {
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