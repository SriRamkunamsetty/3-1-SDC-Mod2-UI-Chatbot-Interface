package com.example.data.repository

import com.example.data.local.ChatDao
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.data.remote.GeminiContent
import com.example.data.remote.GeminiPart
import com.example.data.remote.GeminiRequest
import com.example.data.remote.RetrofitClient
import kotlinx.coroutines.flow.Flow
import java.lang.Exception

class ChatRepository(private val chatDao: ChatDao) {

    val allSessions: Flow<List<ChatSession>> = chatDao.getAllSessions()

    fun getMessagesForSession(sessionId: Long): Flow<List<ChatMessage>> {
        return chatDao.getMessagesForSession(sessionId)
    }

    suspend fun getSessionById(sessionId: Long): ChatSession? {
        return chatDao.getSessionById(sessionId)
    }

    suspend fun createNewSession(title: String): Long {
        return chatDao.insertSession(ChatSession(title = title))
    }

    suspend fun insertMessage(message: ChatMessage): Long {
        return chatDao.insertMessage(message)
    }

    suspend fun updateSessionTitle(sessionId: Long, title: String) {
        chatDao.updateSessionTitle(sessionId, title)
    }

    suspend fun deleteSession(sessionId: Long) {
        chatDao.deleteSession(sessionId)
    }

    suspend fun clearMessages(sessionId: Long) {
        chatDao.clearSessionMessages(sessionId)
    }

    suspend fun deleteMessage(messageId: Long) {
        chatDao.deleteMessage(messageId)
    }

    suspend fun sendChatMessage(
        sessionId: Long,
        userPrompt: String,
        apiKey: String,
        modelName: String,
        history: List<ChatMessage>
    ): Result<String> {
        // Save user message to DB
        val userMsg = ChatMessage(sessionId = sessionId, sender = "user", text = userPrompt)
        chatDao.insertMessage(userMsg)

        // Map history to Gemini format (excluding any error messages)
        val validHistory = history.filter { !it.isError }
        val contents = mutableListOf<GeminiContent>()
        
        // Add historic messages
        validHistory.forEach { msg ->
            contents.add(
                GeminiContent(
                    role = msg.sender,
                    parts = listOf(GeminiPart(text = msg.text))
                )
            )
        }
        
        // Add the new user message
        contents.add(
            GeminiContent(
                role = "user",
                parts = listOf(GeminiPart(text = userPrompt))
            )
        )

        val request = GeminiRequest(
            contents = contents
        )

        return try {
            val response = RetrofitClient.service.generateContent(
                model = modelName,
                apiKey = apiKey,
                request = request
            )
            
            val responseText = response.candidates?.firstOrNull()?.content?.parts?.firstOrNull()?.text
                ?: "No response from model."

            // Save assistant message to DB
            val assistantMsg = ChatMessage(sessionId = sessionId, sender = "model", text = responseText)
            chatDao.insertMessage(assistantMsg)

            Result.success(responseText)
        } catch (e: Exception) {
            // Save an error message to DB for UI feedback
            val errorMsg = ChatMessage(
                sessionId = sessionId,
                sender = "model",
                text = "Failed to get response: ${e.localizedMessage ?: "Unknown error"}. Tap below to retry.",
                isError = true
            )
            chatDao.insertMessage(errorMsg)
            Result.failure(e)
        }
    }
}
