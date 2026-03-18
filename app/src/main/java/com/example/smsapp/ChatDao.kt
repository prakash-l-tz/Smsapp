package com.example.smsapp

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ChatDao {

    /**
     * Returns a Flow that re-emits the full message list every time the table changes.
     * Room delivers updates on the main thread when collected with lifecycleScope.
     */
    @Query("SELECT * FROM chat_messages WHERE phoneNumber = :phone ORDER BY timestamp ASC")
    fun getMessages(phone: String): Flow<List<ChatMessage>>

    /** One-shot (non-Flow) read — used to check what's already in Room before importing. */
    @Query("SELECT * FROM chat_messages WHERE phoneNumber = :phone ORDER BY timestamp ASC")
    suspend fun getMessagesOnce(phone: String): List<ChatMessage>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(message: ChatMessage)

    /** Delete a single message (long-press to delete). */
    @Delete
    suspend fun delete(message: ChatMessage)

    /** Wipe the entire conversation with a contact. */
    @Query("DELETE FROM chat_messages WHERE phoneNumber = :phone")
    suspend fun deleteAllForPhone(phone: String)

    /**
     * Returns one row per unique phoneNumber — the most recent message for
     * each conversation — ordered newest first.  Used by MainActivity to
     * display the conversation list.
     */
    @Query("""
        SELECT * FROM chat_messages
        WHERE id IN (
            SELECT MAX(id) FROM chat_messages GROUP BY phoneNumber
        )
        ORDER BY timestamp DESC
    """)
    fun getConversations(): Flow<List<ChatMessage>>
}