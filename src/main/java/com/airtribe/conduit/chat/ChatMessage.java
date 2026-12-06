package com.airtribe.conduit.chat;

// One message in a conversation, in the same shape OpenAI uses.
// role is who is speaking: "system" (instructions), "user" (the person), or "assistant" (the AI).
// A record is a short Java class that only holds data. Its fields are read-only.
public record ChatMessage(String role, String content) {
}
