package app.aaps.plugins.diabetescopilot

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import app.aaps.plugins.diabetescopilot.databinding.ChatMessageItemBinding

class ChatAdapter(private val messages: List<ChatMessage>) : 
    RecyclerView.Adapter<ChatAdapter.ChatViewHolder>() {

    inner class ChatViewHolder(private val binding: ChatMessageItemBinding) : 
        RecyclerView.ViewHolder(binding.root) {
        
        fun bind(message: ChatMessage) {
            binding.messageText.text = message.message
            
            // Style based on whether it's user or bot message
            if (message.isUser) {
                binding.messageCard.alpha = 1.0f
                binding.messageText.textAlignment = android.view.View.TEXT_ALIGNMENT_TEXT_START
            } else {
                binding.messageCard.alpha = 0.9f
                binding.messageText.textAlignment = android.view.View.TEXT_ALIGNMENT_TEXT_START
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ChatViewHolder {
        val binding = ChatMessageItemBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ChatViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ChatViewHolder, position: Int) {
        holder.bind(messages[position])
    }

    override fun getItemCount(): Int = messages.size
}
