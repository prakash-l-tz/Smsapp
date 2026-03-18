package com.example.smsapp

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Telephony
import android.telephony.SmsManager
import android.util.Log
import android.widget.EditText
import android.widget.ImageButton
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Full-screen SMS chat with a single contact.
 *
 * SENDING:
 *   Uses SmsManager with two PendingIntents:
 *     • SMS_SENT      — fires when the radio layer accepts or rejects the message.
 *     • SMS_DELIVERED — fires when the recipient's device acknowledges receipt.
 *   Both are handled by dynamic BroadcastReceivers registered in onStart()
 *   and unregistered in onStop() so we never leak the Activity.
 *
 * RECEIVING:
 *   SmsReceiver (manifest-registered) parses incoming PDUs, saves them to
 *   Room, and calls smsListener to show a Toast while the Activity is visible.
 *   Room's Flow then automatically refreshes the RecyclerView.
 *
 * PERMISSIONS:
 *   Requested at runtime using the Activity Result API (API 23+).
 *   Sending is blocked with a clear error message if SEND_SMS is denied.
 */
class ChatActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PHONE = "extra_phone"

        // Action strings for the delivery-status PendingIntents.
        // Including package name makes them unique to this app.
        private const val ACTION_SMS_SENT      = "com.example.smsapp.SMS_SENT"
        private const val ACTION_SMS_DELIVERED = "com.example.smsapp.SMS_DELIVERED"

        private const val TAG = "ChatActivity"
    }

    private lateinit var recyclerView: RecyclerView
    private lateinit var etInput:      EditText
    private lateinit var btnSend:      ImageButton
    private lateinit var adapter:      ChatAdapter
    private lateinit var dao:          ChatDao
    private lateinit var phoneNumber:  String

    // ── Permission launcher ───────────────────────────────────────────────────

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val denied = results.filterValues { !it }.keys
        if (denied.isNotEmpty()) {
            Toast.makeText(
                this,
                "Denied: ${denied.joinToString { it.substringAfterLast('.') }}",
                Toast.LENGTH_LONG
            ).show()
            Log.w(TAG, "Permissions denied: $denied")
        } else {
            Log.d(TAG, "All SMS permissions granted")
        }
    }

    // ── Dynamic receivers for send/delivery status ────────────────────────────

    /**
     * Fires after the radio layer processes the send request.
     * resultCode tells us whether the network accepted the message.
     */
    private val sentReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val partIndex = intent.getIntExtra("partIndex", 0)
            when (resultCode) {
                Activity.RESULT_OK -> {
                    val msg = "SMS sent (part ${partIndex + 1})"
                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                    Log.d(TAG, msg)
                }
                SmsManager.RESULT_ERROR_GENERIC_FAILURE -> {
                    val msg = "Send failed: generic error"
                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                    Log.e(TAG, msg)
                }
                SmsManager.RESULT_ERROR_NO_SERVICE -> {
                    val msg = "Send failed: no service"
                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                    Log.e(TAG, msg)
                }
                SmsManager.RESULT_ERROR_NULL_PDU -> {
                    val msg = "Send failed: null PDU"
                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                    Log.e(TAG, msg)
                }
                SmsManager.RESULT_ERROR_RADIO_OFF -> {
                    val msg = "Send failed: radio is off (airplane mode?)"
                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                    Log.e(TAG, msg)
                }
                else -> {
                    val msg = "Send failed: unknown error (code $resultCode)"
                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                    Log.e(TAG, msg)
                }
            }
        }
    }

    /**
     * Fires when the recipient's handset sends back a delivery acknowledgement.
     * Note: delivery reports are carrier-dependent — not all carriers support them.
     */
    private val deliveredReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val partIndex = intent.getIntExtra("partIndex", 0)
            when (resultCode) {
                Activity.RESULT_OK -> {
                    val msg = "SMS delivered (part ${partIndex + 1})"
                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                    Log.d(TAG, msg)
                }
                Activity.RESULT_CANCELED -> {
                    val msg = "SMS not delivered (part ${partIndex + 1})"
                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                    Log.w(TAG, msg)
                }
            }
        }
    }

    // ── Lifecycle ────────────────────────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_chat)

        val rawPhone = intent.getStringExtra(EXTRA_PHONE) ?: run { finish(); return }
        // Normalize to last 10 digits so it always matches the form stored in Room.
        // Example: "+91 98765 43210" → "9876543210"
        phoneNumber = rawPhone.filter { it.isDigit() }.takeLast(10)

        val toolbar: MaterialToolbar = findViewById(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.apply {
            title = rawPhone          // show the number as the user typed it
            setDisplayHomeAsUpEnabled(true)
        }

        dao = ChatDatabase.getInstance(this).chatDao()

        recyclerView = findViewById(R.id.recyclerView)
        etInput      = findViewById(R.id.etInput)
        btnSend      = findViewById(R.id.btnSend)

        adapter = ChatAdapter { msg -> showDeleteDialog(msg) }
        recyclerView.adapter = adapter
        recyclerView.layoutManager = LinearLayoutManager(this).apply {
            stackFromEnd = true
        }

        requestSmsPermissionsIfNeeded()

        // Pull existing messages for this number from the device SMS store into
        // Room so the full conversation history is visible immediately.
        importDeviceSmsToRoom()

        observeMessages()

        btnSend.setOnClickListener {
            val text = etInput.text.toString().trim()
            if (text.isNotEmpty()) sendSms(text)
            else Toast.makeText(this, "Type a message first", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onStart() {
        super.onStart()

        // Register delivery-status receivers while the Activity is visible.
        // FLAG_RECEIVER_NOT_EXPORTED: only this app can deliver these broadcasts.
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            Context.RECEIVER_NOT_EXPORTED else 0

        registerReceiver(sentReceiver,     IntentFilter(ACTION_SMS_SENT),     flags)
        registerReceiver(deliveredReceiver, IntentFilter(ACTION_SMS_DELIVERED), flags)

        // Show a Toast whenever a new message arrives from this contact.
        SmsReceiver.smsListener = { sender, _ ->
            if (isSameContact(sender, phoneNumber)) {
                runOnUiThread {
                    Toast.makeText(this, "New message from $sender", Toast.LENGTH_SHORT).show()
                    Log.d(TAG, "Incoming SMS from $sender")
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        unregisterReceiver(sentReceiver)
        unregisterReceiver(deliveredReceiver)
        SmsReceiver.smsListener = null  // prevent Activity leak
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    // ── Import existing device SMS into Room ──────────────────────────────────

    /**
     * Reads all SMS for [phoneNumber] from the system content provider and
     * inserts any that are not already in Room.
     *
     * Why this is needed:
     *   Room only knows about messages sent/received while this app was running.
     *   The device may have existing SMS history for this number that Room has
     *   never seen.  This one-time import makes the full history visible.
     *
     * Deduplication:
     *   We compare each device message by (body + timestamp rounded to the
     *   nearest minute).  This tolerates small clock differences while still
     *   blocking exact duplicates.
     *
     * Runs entirely on [Dispatchers.IO] — no UI work happens here.
     */
    private fun importDeviceSmsToRoom() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_SMS)
            != PackageManager.PERMISSION_GRANTED
        ) return

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                // Build a set of keys for messages already in Room so we can
                // skip anything we've already stored.
                val existing = dao.getMessagesOnce(phoneNumber)
                val existingKeys = existing
                    .map { "${it.body}|${it.timestamp / 60_000}" }
                    .toSet()

                // Query the system SMS content provider for every message whose
                // address normalises to the same last-10 digits as phoneNumber.
                val cursor = contentResolver.query(
                    Telephony.Sms.CONTENT_URI,
                    arrayOf(
                        Telephony.Sms.ADDRESS,
                        Telephony.Sms.BODY,
                        Telephony.Sms.DATE,
                        Telephony.Sms.TYPE
                    ),
                    null, null,
                    "${Telephony.Sms.DATE} ASC"   // oldest first → Room preserves order
                ) ?: return@launch

                cursor.use { c ->
                    val idxAddress = c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
                    val idxBody    = c.getColumnIndexOrThrow(Telephony.Sms.BODY)
                    val idxDate    = c.getColumnIndexOrThrow(Telephony.Sms.DATE)
                    val idxType    = c.getColumnIndexOrThrow(Telephony.Sms.TYPE)

                    while (c.moveToNext()) {
                        val address    = c.getString(idxAddress) ?: continue
                        val normalized = address.filter { it.isDigit() }.takeLast(10)
                        // Skip messages that belong to a different contact.
                        if (normalized != phoneNumber) continue

                        val body      = c.getString(idxBody) ?: ""
                        val timestamp = c.getLong(idxDate)
                        val isSent    = c.getInt(idxType) == Telephony.Sms.MESSAGE_TYPE_SENT

                        // Skip if we already have this message.
                        val key = "$body|${timestamp / 60_000}"
                        if (key in existingKeys) continue

                        dao.insert(
                            ChatMessage(
                                phoneNumber = phoneNumber,
                                body        = body,
                                timestamp   = timestamp,
                                isSent      = isSent
                            )
                        )
                    }
                }

                Log.d(TAG, "Device SMS import complete for $phoneNumber")
            } catch (e: Exception) {
                Log.e(TAG, "Device SMS import failed", e)
            }
        }
    }

    // ── Room observer ─────────────────────────────────────────────────────────

    /**
     * Collects the Room Flow and hands each new list to the adapter.
     * repeatOnLifecycle(STARTED) pauses collection when the app is backgrounded
     * and resumes it when the Activity returns — no wasted work.
     */
    private fun observeMessages() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                dao.getMessages(phoneNumber).collect { messages ->
                    adapter.submitList(messages) {
                        if (adapter.itemCount > 0)
                            recyclerView.smoothScrollToPosition(adapter.itemCount - 1)
                    }
                }
            }
        }
    }

    // ── Send SMS ──────────────────────────────────────────────────────────────

    private fun sendSms(text: String) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Toast.makeText(this, "SEND_SMS permission not granted", Toast.LENGTH_SHORT).show()
            return
        }

        val smsManager: SmsManager =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            }

        // Split messages longer than 160 GSM-7 characters into parts.
        val parts = smsManager.divideMessage(text)
        val isSinglePart = parts.size == 1

        if (isSinglePart) {
            // ── Single-part message ──────────────────────────────────────────
            val sentPI      = makePendingIntent(ACTION_SMS_SENT,      partIndex = 0)
            val deliveredPI = makePendingIntent(ACTION_SMS_DELIVERED,  partIndex = 0)

            smsManager.sendTextMessage(phoneNumber, null, text, sentPI, deliveredPI)
            Log.d(TAG, "Sending single-part SMS to $phoneNumber")

        } else {
            // ── Multi-part message ───────────────────────────────────────────
            // Each part needs its own PendingIntent (different requestCode so
            // Android doesn't replace them with each other).
            val sentIntents      = ArrayList<PendingIntent>()
            val deliveredIntents = ArrayList<PendingIntent>()

            parts.forEachIndexed { index, _ ->
                sentIntents.add(makePendingIntent(ACTION_SMS_SENT,      partIndex = index))
                deliveredIntents.add(makePendingIntent(ACTION_SMS_DELIVERED, partIndex = index))
            }

            smsManager.sendMultipartTextMessage(
                phoneNumber, null, parts, sentIntents, deliveredIntents
            )
            Log.d(TAG, "Sending ${parts.size}-part SMS to $phoneNumber")
        }

        // Save to Room immediately so the bubble appears right away.
        lifecycleScope.launch {
            dao.insert(ChatMessage(phoneNumber = phoneNumber, body = text, isSent = true))
        }

        etInput.text.clear()
    }

    /**
     * Creates a PendingIntent for a delivery-status broadcast.
     *
     * @param action     The broadcast action (ACTION_SMS_SENT or ACTION_SMS_DELIVERED).
     * @param partIndex  Which part of a multi-part message this covers.
     *
     * Each part gets a unique requestCode so Android treats them as separate
     * intents instead of overwriting the previous one.
     */
    private fun makePendingIntent(action: String, partIndex: Int): PendingIntent {
        val intent = Intent(action).putExtra("partIndex", partIndex)
        // FLAG_IMMUTABLE is required on API 31+.
        // FLAG_UPDATE_CURRENT replaces any stale intent with the same requestCode.
        return PendingIntent.getBroadcast(
            this,
            partIndex,                               // unique requestCode per part
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    // ── Delete message ────────────────────────────────────────────────────────

    private fun showDeleteDialog(msg: ChatMessage) {
        AlertDialog.Builder(this)
            .setTitle("Delete message")
            .setMessage("Remove this message from your chat history?")
            .setPositiveButton("Delete") { _, _ ->
                lifecycleScope.launch { dao.delete(msg) }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private fun requestSmsPermissionsIfNeeded() {
        val required = arrayOf(
            Manifest.permission.SEND_SMS,
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_SMS
        )
        val missing = required.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            Log.d(TAG, "Requesting missing permissions: $missing")
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    /**
     * Compares the last 10 digits of two phone numbers so that numbers with
     * different country-code prefixes (+1-555 vs 555) still match.
     */
    private fun isSameContact(a: String, b: String): Boolean {
        val digits = { s: String -> s.filter { it.isDigit() }.takeLast(10) }
        return digits(a) == digits(b)
    }
}