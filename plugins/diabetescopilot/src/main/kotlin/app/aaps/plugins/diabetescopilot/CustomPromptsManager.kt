package app.aaps.plugins.diabetescopilot

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/**
 * Manager class for handling custom prompts storage and retrieval.
 * Prompts are stored in SharedPreferences as JSON.
 */
class CustomPromptsManager(context: Context) {

    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()

    companion object {
        private const val PREFS_NAME = "diabetes_copilot_custom_prompts"
        private const val KEY_PROMPTS = "saved_prompts"
    }

    /**
     * Data class representing a custom prompt
     */
    data class CustomPrompt(
        val name: String,
        val content: String,
        val createdAt: Long = System.currentTimeMillis()
    )

    /**
     * Save a new prompt or update an existing one
     */
    fun savePrompt(name: String, content: String): Boolean {
        if (name.isBlank() || content.isBlank()) return false
        
        val prompts = getAllPrompts().toMutableMap()
        prompts[name] = CustomPrompt(name, content)
        
        return savePromptsToPrefs(prompts)
    }

    /**
     * Get a specific prompt by name
     */
    fun getPrompt(name: String): CustomPrompt? {
        return getAllPrompts()[name]
    }

    /**
     * Get all saved prompts
     */
    fun getAllPrompts(): Map<String, CustomPrompt> {
        val json = prefs.getString(KEY_PROMPTS, null) ?: return emptyMap()
        return try {
            val type = object : TypeToken<Map<String, CustomPrompt>>() {}.type
            gson.fromJson(json, type) ?: emptyMap()
        } catch (e: Exception) {
            emptyMap()
        }
    }

    /**
     * Get all prompt names as a list
     */
    fun getPromptNames(): List<String> {
        return getAllPrompts().keys.toList().sorted()
    }

    /**
     * Delete a prompt by name
     */
    fun deletePrompt(name: String): Boolean {
        val prompts = getAllPrompts().toMutableMap()
        if (prompts.remove(name) != null) {
            return savePromptsToPrefs(prompts)
        }
        return false
    }

    /**
     * Check if a prompt with the given name exists
     */
    fun promptExists(name: String): Boolean {
        return getAllPrompts().containsKey(name)
    }

    /**
     * Clear all saved prompts
     */
    fun clearAllPrompts(): Boolean {
        return prefs.edit().remove(KEY_PROMPTS).commit()
    }

    private fun savePromptsToPrefs(prompts: Map<String, CustomPrompt>): Boolean {
        val json = gson.toJson(prompts)
        return prefs.edit().putString(KEY_PROMPTS, json).commit()
    }
}
