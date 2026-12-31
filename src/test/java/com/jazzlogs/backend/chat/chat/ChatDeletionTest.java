package com.jazzlogs.backend.chat.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.List;
import java.util.UUID;

import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.jazzlogs.backend.chat.chatexchange.ChatExchange;
import com.jazzlogs.backend.chat.chatexchange.ChatExchangeRepository;
import com.jazzlogs.backend.chat.chatexchange.ChatRecommendationMemory;
import com.jazzlogs.backend.chat.chatexchange.ChatRecommendationMemoryRepository;
import com.jazzlogs.backend.chat.chatexchange.ChatRecommendationMemoryService;
import com.jazzlogs.backend.user.User;
import com.jazzlogs.backend.user.UserRepository;

// Against the real database on purpose: a chat's exchanges and memory are
// removed by the foreign keys' ON DELETE CASCADE (V65), not by Java code, so a
// mocked repository would prove nothing.
@SpringBootTest
@Transactional
class ChatDeletionTest {

    @Autowired
    private ChatService chatService;

    @Autowired
    private ChatRecommendationMemoryService chatRecommendationMemoryService;

    @Autowired
    private ChatRepository chatRepository;

    @Autowired
    private ChatExchangeRepository chatExchangeRepository;

    @Autowired
    private ChatRecommendationMemoryRepository chatRecommendationMemoryRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private EntityManager entityManager;

    @Test
    void deleteChat_removesTheChatWithItsExchangesAndMemory() {
        User owner = persistUser();
        Chat chat = persistChatWithHistory(owner);

        chatService.deleteChat(chat.getId(), owner.getId());
        entityManager.clear();

        assertThat(chatRepository.findById(chat.getId())).isEmpty();
        assertThat(chatExchangeRepository.findTop3ByChatIdOrderByCreatedAtDesc(chat.getId())).isEmpty();
        assertThat(chatRecommendationMemoryRepository.findByChatId(chat.getId())).isEmpty();
    }

    @Test
    void deleteChat_someoneElsesChat_is404AndLeavesItUntouched() {
        User owner = persistUser();
        User stranger = persistUser();
        Chat chat = persistChatWithHistory(owner);

        ResponseStatusException ex = catchThrowableOfType(
            ResponseStatusException.class, () -> chatService.deleteChat(chat.getId(), stranger.getId())
        );
        entityManager.clear();

        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(chatRepository.findById(chat.getId())).isPresent();
        assertThat(chatExchangeRepository.findTop3ByChatIdOrderByCreatedAtDesc(chat.getId())).hasSize(1);
    }

    @Test
    void deleteChat_unknownChat_is404() {
        User owner = persistUser();

        ResponseStatusException ex = catchThrowableOfType(
            ResponseStatusException.class, () -> chatService.deleteChat(UUID.randomUUID(), owner.getId())
        );

        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    // The async memory update can land after the chat is gone; it must not
    // fail (and be retried forever) nor leave a memory row behind.
    @Test
    void memoryUpdateForADeletedChat_isSkipped() {
        UUID deletedChatId = UUID.randomUUID();

        chatRecommendationMemoryService.recordMemoryUpdate(deletedChatId, List.of(), "A summary.");

        assertThat(chatRecommendationMemoryRepository.findByChatId(deletedChatId)).isEmpty();
    }

    private User persistUser() {
        return userRepository.save(new User("user_" + UUID.randomUUID(), "chat-delete-" + UUID.randomUUID() + "@example.com"));
    }

    private Chat persistChatWithHistory(User owner) {
        Chat chat = chatRepository.save(new Chat(owner, "A chat"));
        chatExchangeRepository.save(new ChatExchange(chat, "Hi", "Hello!", List.of()));
        ChatRecommendationMemory memory = new ChatRecommendationMemory(chat.getId());
        memory.updateSessionSummary("They like ballads.");
        chatRecommendationMemoryRepository.save(memory);
        entityManager.flush();
        return chat;
    }
}
