package com.capstone.fraudcase.langchain4j;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.store.memory.chat.ChatMemoryStore;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Case-scoped store backing LangChain4j {@code MessageWindowChatMemory}.
 * The memory id is always the case id. The implementation is intentionally
 * in-memory for the prototype, but isolates storage by memory id and exposes
 * inspection methods used by the cross-case leakage tests.
 */
@Component
public class LangChain4jCaseMemoryStore implements ChatMemoryStore {

    private final Map<Object, List<ChatMessage>> messagesByMemoryId = new ConcurrentHashMap<>();

    @Override
    public List<ChatMessage> getMessages(Object memoryId) {
        return new ArrayList<>(messagesByMemoryId.getOrDefault(memoryId, List.of()));
    }

    @Override
    public void updateMessages(Object memoryId, List<ChatMessage> messages) {
        messagesByMemoryId.put(memoryId, new ArrayList<>(messages));
    }

    @Override
    public void deleteMessages(Object memoryId) {
        messagesByMemoryId.remove(memoryId);
    }

    public boolean memoryContains(String caseId, String text) {
        return getMessages(caseId).stream()
                .map(LangChain4jCaseMemoryStore::textOf)
                .anyMatch(content -> content != null && content.contains(text));
    }

    public String conversationDigest(String caseId) {
        List<String> lines = new ArrayList<>();
        for (ChatMessage message : getMessages(caseId)) {
            lines.add(message.type() + ": " + textOf(message));
        }
        return String.join("\n", lines);
    }

    private static String textOf(ChatMessage message) {
        if (message instanceof UserMessage userMessage) {
            return userMessage.hasSingleText() ? userMessage.singleText() : userMessage.contents().toString();
        }
        if (message instanceof AiMessage aiMessage) {
            return aiMessage.text();
        }
        return message.toString();
    }
}
