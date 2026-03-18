package com.example.smsapp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.telephony.SmsMessage
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Manifest-registered receiver for incoming SMS messages.
 *
 * Declared in AndroidManifest.xml with:
 *   android:permission="android.permission.BROADCAST_SMS"
 * so only the Android system (which holds that signature-level permission)
 * can deliver broadcasts here — prevents SMS spoofing from other apps.
 *
 * Flow:
 *  1. System delivers SMS_RECEIVED intent with PDU bundles.
 *  2. We parse PDUs → sender + body (handles multi-part SMS automatically).
 *  3. goAsync() keeps the process alive while we write to Room on a
 *     background thread (onReceive() must return quickly or ANR occurs).
 *  4. smsListener notifies the foreground Activity for an instant Toast.
 *     Room's Flow observer in ChatActivity handles the UI update.
 */
class SmsReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "SmsReceiver"

        /**
         * Set by ChatActivity.onStart(), cleared in ChatActivity.onStop().
         * Runs on the main thread when an SMS arrives while the chat is open.
         */
        var smsListener: ((sender: String, body: String) -> Unit)? = null
    }

    @Suppress("UNCHECKED_CAST")
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != "android.provider.Telephony.SMS_RECEIVED") return

        val bundle = intent.extras ?: return
        val pdus   = bundle["pdus"] as? Array<Any> ?: return
        val format = bundle.getString("format")

        // Reassemble multi-part message from PDUs into a single string.
        val smsMessages: List<SmsMessage> = pdus.mapNotNull { pdu ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                SmsMessage.createFromPdu(pdu as ByteArray, format)
            } else {
                @Suppress("DEPRECATION")
                SmsMessage.createFromPdu(pdu as ByteArray)
            }
        }

        if (smsMessages.isEmpty()) return

        val sender = smsMessages[0].originatingAddress ?: "Unknown"
        val body   = smsMessages.joinToString("") { it.messageBody ?: "" }

        // Normalize to last 10 digits so it matches however the user typed the
        // number in MainActivity (e.g. "+919876543210" → "9876543210").
        val normalizedSender = sender.filter { it.isDigit() }.takeLast(10)

        Log.d(TAG, "SMS received from $sender (normalized: $normalizedSender): \"${body.take(40)}${if (body.length > 40) "…" else ""}\"")

        // goAsync() prevents the system from killing our process before the
        // coroutine finishes writing to Room (BroadcastReceiver has ~10 s budget).
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                ChatDatabase.getInstance(context).chatDao().insert(
                    ChatMessage(
                        phoneNumber = normalizedSender,
                        body        = body,
                        isSent      = false
                    )
                )
                Log.d(TAG, "Message from $sender saved to Room")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to save message from $sender", e)
            } finally {
                // Always release — even on failure — or the wake-lock leaks.
                pendingResult.finish()
            }
        }

        // Notify the foreground chat screen immediately (does not wait for DB write).
        // Pass normalizedSender so ChatActivity's isSameContact() comparison works
        // regardless of how the user originally typed the number.
        smsListener?.invoke(normalizedSender, body)
    }
}