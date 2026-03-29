package app.aaps.plugins.diabetescopilot

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.Spinner
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.plugins.diabetescopilot.databinding.DiabetescopilotFragmentBinding
import com.google.android.material.textfield.TextInputEditText
import dagger.android.support.DaggerFragment
import javax.inject.Inject

class DiabetesCopilotFragment : DaggerFragment() {

    @Inject lateinit var aapsLogger: AAPSLogger
    @Inject lateinit var rh: ResourceHelper
    @Inject lateinit var diabetesCopilotService: DiabetesCopilotService

    private var _binding: DiabetescopilotFragmentBinding? = null
    private val binding get() = _binding!!

    private val chatMessages = mutableListOf<ChatMessage>()
    private lateinit var chatAdapter: ChatAdapter
    private var sessionId: String? = null
    private lateinit var customPromptsManager: CustomPromptsManager

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = DiabetescopilotFragmentBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // Initialize custom prompts manager
        customPromptsManager = CustomPromptsManager(requireContext())

        // Apply backend URL from preferences
        val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
        val backendUrl = prefs.getString("diabetes_copilot_backend_url", "") ?: ""
        if (backendUrl.isNotEmpty()) {
            diabetesCopilotService.setBaseUrl(backendUrl)
        }

        // Setup RecyclerView
        chatAdapter = ChatAdapter(chatMessages)
        binding.chatRecyclerView.apply {
            layoutManager = LinearLayoutManager(context)
            adapter = chatAdapter
        }

        // Setup send button
        binding.sendButton.setOnClickListener {
            val query = binding.queryInput.text.toString().trim()
            if (query.isNotEmpty()) {
                sendQuery(query)
            } else {
                Toast.makeText(context, "Please enter a query", Toast.LENGTH_SHORT).show()
            }
        }

        // Setup cancel button
        binding.cancelButton.setOnClickListener {
            cancelRequest()
        }

        // Setup clear button
        binding.clearButton.setOnClickListener {
            clearChat()
        }

        // Setup custom prompts button
        binding.customPromptsButton.setOnClickListener {
            showCustomPromptsDialog()
        }

        // Initialize session
        initializeSession()
    }

    private fun sendQuery(query: String) {
        // Add user message to chat
        chatMessages.add(ChatMessage(query, true))
        chatAdapter.notifyItemInserted(chatMessages.size - 1)
        binding.chatRecyclerView.scrollToPosition(chatMessages.size - 1)
        
        // Clear input
        binding.queryInput.text?.clear()
        
        // Show loading and cancel button
        binding.sendButton.isEnabled = false
        binding.sendButton.visibility = View.GONE
        binding.cancelButton.visibility = View.VISIBLE
        binding.progressBar.visibility = View.VISIBLE
        
        val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
        val selectedModelId = prefs.getString("diabetes_copilot_llm_model", "gpt-5-mini")

        aapsLogger.info(LTag.CORE, "Sending query to DiabetesCopilot: $query (using model: $selectedModelId)")

        diabetesCopilotService.sendQueryWithReadinessCheck(query, selectedModelId, object : DiabetesCopilotService.QueryCallback {
            override fun onSuccess(response: String, statusCode: Int) {
                activity?.runOnUiThread {
                    val bindingRef = _binding ?: return@runOnUiThread
                    val safeContext = context ?: return@runOnUiThread
                    aapsLogger.info(LTag.CORE, "DiabetesCopilot response (status $statusCode): $response")
                    
                    // Add bot response to chat
                    chatMessages.add(ChatMessage(response, false))
                    chatAdapter.notifyItemInserted(chatMessages.size - 1)
                    bindingRef.chatRecyclerView.scrollToPosition(chatMessages.size - 1)
                    
                    // Hide loading and restore send button
                    bindingRef.sendButton.isEnabled = true
                    bindingRef.sendButton.visibility = View.VISIBLE
                    bindingRef.cancelButton.visibility = View.GONE
                    bindingRef.progressBar.visibility = View.GONE
                    
                    Toast.makeText(safeContext, "Response received (Status: $statusCode)", Toast.LENGTH_SHORT).show()
                }
            }

            override fun onFailure(error: String, statusCode: Int?) {
                activity?.runOnUiThread {
                    val bindingRef = _binding ?: return@runOnUiThread
                    val safeContext = context ?: return@runOnUiThread
                    aapsLogger.error(LTag.CORE, "DiabetesCopilot error: $error")
                    
                    // Don't show cancelled requests as errors in chat
                    if (error != "Request cancelled") {
                        // Add error message to chat
                        val errorMessage = if (statusCode != null) {
                            "Error (Status $statusCode): $error"
                        } else {
                            "Error: $error"
                        }
                        chatMessages.add(ChatMessage(errorMessage, false))
                        chatAdapter.notifyItemInserted(chatMessages.size - 1)
                        bindingRef.chatRecyclerView.scrollToPosition(chatMessages.size - 1)
                        
                        Toast.makeText(safeContext, "Request failed", Toast.LENGTH_LONG).show()
                    } else {
                        Toast.makeText(safeContext, "Request cancelled", Toast.LENGTH_SHORT).show()
                    }
                    
                    // Hide loading and restore send button
                    bindingRef.sendButton.isEnabled = true
                    bindingRef.sendButton.visibility = View.VISIBLE
                    bindingRef.cancelButton.visibility = View.GONE
                    bindingRef.progressBar.visibility = View.GONE
                }
            }
        })
    }

    private fun clearChat() {
        chatMessages.clear()
        chatAdapter.notifyDataSetChanged()
        
        // Delete session from server and start fresh
        diabetesCopilotService.deleteSession(object : DiabetesCopilotService.QueryCallback {
            override fun onSuccess(response: String, statusCode: Int) {
                activity?.runOnUiThread {
                    sessionId = null
                    diabetesCopilotService.clearSession()
                    initializeSession()
                    Toast.makeText(context, "Chat cleared", Toast.LENGTH_SHORT).show()
                    aapsLogger.info(LTag.CORE, "DiabetesCopilot chat cleared and session deleted from server")
                }
            }

            override fun onFailure(error: String, statusCode: Int?) {
                activity?.runOnUiThread {
                    // Even if server deletion fails, clear local session
                    sessionId = null
                    diabetesCopilotService.clearSession()
                    initializeSession()
                    Toast.makeText(context, "Chat cleared (session cleanup failed)", Toast.LENGTH_SHORT).show()
                    aapsLogger.warn(LTag.CORE, "DiabetesCopilot chat cleared but session deletion failed: $error")
                }
            }
        })
    }

    private fun cancelRequest() {
        val wasCancelled = diabetesCopilotService.cancelCurrentRequest()
        if (wasCancelled) {
            aapsLogger.info(LTag.CORE, "DiabetesCopilot request cancelled by user")
        }
        // UI updates will happen in the onFailure callback
    }

    private fun initializeSession() {
        // Check if service already has a session
        val existingSessionId = diabetesCopilotService.getSessionId()
        if (existingSessionId != null) {
            this.sessionId = existingSessionId
            aapsLogger.info(LTag.CORE, "Resuming existing session: $existingSessionId")
            loadSessionHistory()
            return
        }

        if (sessionId == null) {
            diabetesCopilotService.createSession(object : DiabetesCopilotService.SessionCallback {
                override fun onSessionCreated(sessionId: String) {
                    activity?.runOnUiThread {
                        this@DiabetesCopilotFragment.sessionId = sessionId
                        aapsLogger.info(LTag.CORE, "Session created: $sessionId")
                        // Load session history if available
                        loadSessionHistory()
                    }
                }

                override fun onSessionError(error: String) {
                    activity?.runOnUiThread {
                        aapsLogger.error(LTag.CORE, "Session creation failed: $error")
                        Toast.makeText(context, "Session creation failed: $error", Toast.LENGTH_LONG).show()
                    }
                }
            })
        }
    }

    private fun loadSessionHistory() {
        diabetesCopilotService.getSessionHistory(object : DiabetesCopilotService.SessionHistoryCallback {
            override fun onHistoryRetrieved(messages: List<SessionMessage>) {
                activity?.runOnUiThread {
                    // Clear current messages and load from session
                    chatMessages.clear()
                    messages.forEach { sessionMessage ->
                        val isUser = sessionMessage.role == "user"
                        chatMessages.add(ChatMessage(sessionMessage.content, isUser))
                    }
                    chatAdapter.notifyDataSetChanged()
                    if (chatMessages.isNotEmpty()) {
                        binding.chatRecyclerView.scrollToPosition(chatMessages.size - 1)
                    }
                    aapsLogger.info(LTag.CORE, "Loaded ${messages.size} messages from session history")
                }
            }

            override fun onHistoryError(error: String) {
                activity?.runOnUiThread {
                    aapsLogger.warn(LTag.CORE, "Failed to load session history: $error")
                    // Don't show error to user as this is not critical
                }
            }
        })
    }

    private fun showCustomPromptsDialog() {
        val dialogView = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_custom_prompts, null)
        
        val promptNameInput = dialogView.findViewById<TextInputEditText>(R.id.promptNameInput)
        val promptContentInput = dialogView.findViewById<TextInputEditText>(R.id.promptContentInput)
        val saveButton = dialogView.findViewById<Button>(R.id.savePromptButton)
        val newButton = dialogView.findViewById<Button>(R.id.newPromptButton)
        val loadButton = dialogView.findViewById<Button>(R.id.loadPromptButton)
        val deleteButton = dialogView.findViewById<Button>(R.id.deletePromptButton)
        val promptsSpinner = dialogView.findViewById<Spinner>(R.id.promptsSpinner)

        // Function to refresh the spinner with saved prompts
        fun refreshPromptsList() {
            val promptNames = customPromptsManager.getPromptNames()
            val displayList = if (promptNames.isEmpty()) {
                listOf(rh.gs(R.string.no_saved_prompts))
            } else {
                promptNames
            }
            val adapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item, displayList)
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            promptsSpinner.adapter = adapter
        }

        // Initial load of prompts
        refreshPromptsList()

        val dialog = AlertDialog.Builder(requireContext())
            .setView(dialogView)
            .setNegativeButton(R.string.close, null)
            .create()

        // Save button click handler
        saveButton.setOnClickListener {
            val name = promptNameInput.text?.toString()?.trim() ?: ""
            val content = promptContentInput.text?.toString()?.trim() ?: ""

            when {
                name.isEmpty() -> {
                    Toast.makeText(context, R.string.prompt_name_required, Toast.LENGTH_SHORT).show()
                }
                content.isEmpty() -> {
                    Toast.makeText(context, R.string.prompt_content_required, Toast.LENGTH_SHORT).show()
                }
                else -> {
                    if (customPromptsManager.savePrompt(name, content)) {
                        Toast.makeText(context, R.string.prompt_saved, Toast.LENGTH_SHORT).show()
                        refreshPromptsList()
                        aapsLogger.info(LTag.CORE, "Custom prompt saved: $name")
                    }
                }
            }
        }

        // New button click handler - clears the input fields
        newButton.setOnClickListener {
            promptNameInput.text?.clear()
            promptContentInput.text?.clear()
            promptNameInput.requestFocus()
        }

        // Load button click handler
        loadButton.setOnClickListener {
            val promptNames = customPromptsManager.getPromptNames()
            if (promptNames.isEmpty()) {
                Toast.makeText(context, R.string.no_saved_prompts, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val selectedPosition = promptsSpinner.selectedItemPosition
            if (selectedPosition >= 0 && selectedPosition < promptNames.size) {
                val selectedName = promptNames[selectedPosition]
                val prompt = customPromptsManager.getPrompt(selectedName)
                if (prompt != null) {
                    // Load prompt content into the main query input
                    binding.queryInput.setText(prompt.content)
                    Toast.makeText(context, R.string.prompt_loaded, Toast.LENGTH_SHORT).show()
                    aapsLogger.info(LTag.CORE, "Custom prompt loaded: $selectedName")
                    dialog.dismiss()
                }
            }
        }

        // Delete button click handler
        deleteButton.setOnClickListener {
            val promptNames = customPromptsManager.getPromptNames()
            if (promptNames.isEmpty()) {
                Toast.makeText(context, R.string.no_saved_prompts, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val selectedPosition = promptsSpinner.selectedItemPosition
            if (selectedPosition >= 0 && selectedPosition < promptNames.size) {
                val selectedName = promptNames[selectedPosition]
                
                // Confirm deletion
                AlertDialog.Builder(requireContext())
                    .setTitle(R.string.delete_prompt)
                    .setMessage("Delete prompt \"$selectedName\"?")
                    .setPositiveButton(R.string.delete_prompt) { _, _ ->
                        if (customPromptsManager.deletePrompt(selectedName)) {
                            Toast.makeText(context, R.string.prompt_deleted, Toast.LENGTH_SHORT).show()
                            refreshPromptsList()
                            // Clear input fields if they showed the deleted prompt
                            if (promptNameInput.text?.toString() == selectedName) {
                                promptNameInput.text?.clear()
                                promptContentInput.text?.clear()
                            }
                            aapsLogger.info(LTag.CORE, "Custom prompt deleted: $selectedName")
                        }
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }

        dialog.show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}

data class ChatMessage(
    val message: String,
    val isUser: Boolean
)
