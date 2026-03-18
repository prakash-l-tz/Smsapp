package com.example.smsapp

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * A single SMS message stored in the local Room database.
 *
 * [phoneNumber] is always the *other party's* number, regardless of direction.
 * [isSent]      true  → sent by the device owner
 *               false → received from the other party
 */
@Entity(tableName = "chat_messages")
data class ChatMessage(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val phoneNumber: String,
    val body: String,
    val timestamp: Long = System.currentTimeMillis(),
    val isSent: Boolean
)
