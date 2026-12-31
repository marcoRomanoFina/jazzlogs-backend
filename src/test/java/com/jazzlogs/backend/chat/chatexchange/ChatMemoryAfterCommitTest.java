package com.jazzlogs.backend.chat.chatexchange;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import com.jazzlogs.backend.chat.chat.Chat;
import com.jazzlogs.backend.chat.chat.ChatRepository;
import com.jazzlogs.backend.user.User;
import com.jazzlogs.backend.user.UserRepository;

// Deliberately not @Transactional: the bug only shows with a real commit. The
// memory update runs on another thread, and fired before the commit it found
// no chat yet, took the brand-new chat for a deleted one, and dropped the
// first turn's memory. Cleans up after itself instead of rolling back.
@SpringBootTest
class ChatMemoryAfterCommitTest {

    @Autowired
    private ChatExchangeService chatExchangeService;

    @Autowired
    private ChatRecommendationMemoryRepository chatRecommendationMemoryRepository;

    @Autowired
    private ChatRepository chatRepository;

    @Autowired
    private UserRepository userRepository;

    private User user;
    private UUID chatId;

    @AfterEach
    void cleanUp() {
        if (chatId != null) {
            chatRepository.deleteById(chatId);
        }
        if (user != null) {
            userRepository.delete(user);
        }
    }

    @Test
    void aBrandNewChatsFirstTurn_isRemembered() throws InterruptedException {
        user = userRepository.save(new User("user_" + UUID.randomUUID(), "memory-commit-" + UUID.randomUUID() + "@example.com"));
        Chat brandNew = new Chat(user, null);

        chatId = chatExchangeService.persist(brandNew, "Hi", "Hello!", null, "First hello", "They said hi.").chatId();

        assertThat(awaitMemory(chatId)).hasValueSatisfying(memory ->
            assertThat(memory.getSessionSummary()).isEqualTo("They said hi."));
    }

    /** The update is asynchronous: give it a few seconds to land. */
    private Optional<ChatRecommendationMemory> awaitMemory(UUID chatId) throws InterruptedException {
        for (int attempt = 0; attempt < 50; attempt++) {
            Optional<ChatRecommendationMemory> memory = chatRecommendationMemoryRepository.findByChatId(chatId);
            if (memory.isPresent()) {
                return memory;
            }
            Thread.sleep(100);
        }
        return Optional.empty();
    }
}
