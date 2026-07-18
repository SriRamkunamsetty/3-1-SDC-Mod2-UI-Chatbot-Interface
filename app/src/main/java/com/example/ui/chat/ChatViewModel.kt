package com.example.ui.chat

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.data.local.ChatDatabase
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.data.repository.ChatRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(
    application: Application,
    private val repository: ChatRepository
) : AndroidViewModel(application) {

    // List of all conversations
    val sessions: StateFlow<List<ChatSession>> = repository.allSessions
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    // Active session ID
    private val _currentSessionId = MutableStateFlow<Long?>(null)
    val currentSessionId: StateFlow<Long?> = _currentSessionId.asStateFlow()

    // Active session object
    private val _currentSession = MutableStateFlow<ChatSession?>(null)
    val currentSession: StateFlow<ChatSession?> = _currentSession.asStateFlow()

    // Reactive flow of messages for the selected session
    val currentMessages: StateFlow<List<ChatMessage>> = _currentSessionId
        .flatMapLatest { sessionId ->
            if (sessionId != null) {
                repository.getMessagesForSession(sessionId)
            } else {
                flowOf(emptyList())
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    // State of response generation
    private val _isGenerating = MutableStateFlow(false)
    val isGenerating: StateFlow<Boolean> = _isGenerating.asStateFlow()

    // Configurable model name
    private val _selectedModel = MutableStateFlow("gemini-3.5-flash")
    val selectedModel: StateFlow<String> = _selectedModel.asStateFlow()

    // API key check
    val apiKey: String = BuildConfig.GEMINI_API_KEY

    init {
        // Automatically select the latest session if available
        viewModelScope.launch {
            sessions.collectFirst { list ->
                if (list.isNotEmpty() && _currentSessionId.value == null) {
                    selectSession(list.first().id)
                }
            }
        }
    }

    fun selectSession(sessionId: Long) {
        _currentSessionId.value = sessionId
        viewModelScope.launch {
            _currentSession.value = repository.getSessionById(sessionId)
        }
    }

    fun createSession(title: String) {
        viewModelScope.launch {
            val newId = repository.createNewSession(title)
            selectSession(newId)
        }
    }

    fun deleteSession(sessionId: Long) {
        viewModelScope.launch {
            repository.deleteSession(sessionId)
            if (_currentSessionId.value == sessionId) {
                val remaining = sessions.value.filter { it.id != sessionId }
                if (remaining.isNotEmpty()) {
                    selectSession(remaining.first().id)
                } else {
                    _currentSessionId.value = null
                    _currentSession.value = null
                }
            }
        }
    }

    fun renameSession(sessionId: Long, newTitle: String) {
        viewModelScope.launch {
            repository.updateSessionTitle(sessionId, newTitle)
            if (_currentSessionId.value == sessionId) {
                _currentSession.value = _currentSession.value?.copy(title = newTitle)
            }
        }
    }

    fun selectModel(modelName: String) {
        _selectedModel.value = modelName
    }

    fun sendMessage(text: String) {
        val sessionId = _currentSessionId.value
        if (text.isBlank() || _isGenerating.value) return

        viewModelScope.launch {
            val activeSessionId = if (sessionId == null) {
                // If no active session, create a dynamic title based on first prompt
                val dynamicTitle = if (text.length > 20) text.take(18) + "..." else text
                val newId = repository.createNewSession(dynamicTitle)
                selectSession(newId)
                newId
            } else {
                sessionId
            }

            // Auto-update first message's session title if it was named "New Conversation"
            val currentTitle = _currentSession.value?.title
            if (currentTitle == "New Chat" || currentTitle == "New Conversation") {
                val dynamicTitle = if (text.length > 20) text.take(18) + "..." else text
                repository.updateSessionTitle(activeSessionId, dynamicTitle)
                _currentSession.value = _currentSession.value?.copy(title = dynamicTitle)
            }

            _isGenerating.value = true
            val history = currentMessages.value
            repository.sendChatMessage(
                sessionId = activeSessionId,
                userPrompt = text,
                apiKey = apiKey,
                modelName = _selectedModel.value,
                history = history
            )
            _isGenerating.value = false
        }
    }

    fun clearCurrentChat() {
        val sessionId = _currentSessionId.value ?: return
        viewModelScope.launch {
            repository.clearMessages(sessionId)
        }
    }

    fun deleteMessage(messageId: Long) {
        viewModelScope.launch {
            repository.deleteMessage(messageId)
        }
    }

    fun retryLastMessage() {
        val sessionId = _currentSessionId.value ?: return
        val messages = currentMessages.value
        if (messages.isEmpty()) return

        val lastUserMessage = messages.lastOrNull { it.sender == "user" } ?: return
        
        // Remove the trailing error message if present
        val lastMsg = messages.last()
        if (lastMsg.isError) {
            viewModelScope.launch {
                repository.deleteMessage(lastMsg.id)
                _isGenerating.value = true
                val history = currentMessages.value.filter { it.id != lastMsg.id }
                repository.sendChatMessage(
                    sessionId = sessionId,
                    userPrompt = lastUserMessage.text,
                    apiKey = apiKey,
                    modelName = _selectedModel.value,
                    history = history.filter { it.id != lastUserMessage.id } // exclude current retry message from history
                )
                _isGenerating.value = false
            }
        }
    }

    private suspend fun <T> Flow<T>.collectFirst(action: suspend (T) -> Unit) {
        take(1).collect(action)
    }

    // Factory helper
    class Factory(private val application: Application) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            val database = ChatDatabase.getDatabase(application)
            val repository = ChatRepository(database.chatDao())
            return ChatViewModel(application, repository) as T
        }
    }
}
