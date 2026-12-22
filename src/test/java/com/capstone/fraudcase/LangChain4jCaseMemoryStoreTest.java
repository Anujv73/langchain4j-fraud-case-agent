package com.capstone.fraudcase;

import com.capstone.fraudcase.langchain4j.LangChain4jCaseMemoryStore;
import dev.langchain4j.data.message.UserMessage;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** T08 equivalent for the LangChain4j memory store. */
class LangChain4jCaseMemoryStoreTest {

    @Test
    void memoryIsIsolatedByCaseId() {
        LangChain4jCaseMemoryStore store = new LangChain4jCaseMemoryStore();
        store.updateMessages("CASE-A-TEST", List.of(UserMessage.from("remember the secret codeword FALCON")));

        assertTrue(store.memoryContains("CASE-A-TEST", "FALCON"));
        assertFalse(store.memoryContains("CASE-B-TEST", "FALCON"),
                "a fact introduced in case A must not be recallable in case B");
    }

    @Test
    void updateMessagesReplacesOnlyTheAddressedCaseMemory() {
        LangChain4jCaseMemoryStore store = new LangChain4jCaseMemoryStore();
        store.updateMessages("CASE-A-TEST", List.of(UserMessage.from("first")));
        store.updateMessages("CASE-B-TEST", List.of(UserMessage.from("other case")));
        store.updateMessages("CASE-A-TEST", List.of(UserMessage.from("replacement")));

        assertFalse(store.memoryContains("CASE-A-TEST", "first"));
        assertTrue(store.memoryContains("CASE-A-TEST", "replacement"));
        assertTrue(store.memoryContains("CASE-B-TEST", "other case"));
    }
}
