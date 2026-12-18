-- DELETE /chats/{id} deletes the chat row directly and lets Postgres take its
-- exchanges and memory with it. chat_recommendation_memory never had a foreign
-- key at all; checked that no row points at a missing chat before adding it.
ALTER TABLE chat_exchanges DROP CONSTRAINT fk69353pcli31utppsbt6qd18ur;
ALTER TABLE chat_exchanges ADD CONSTRAINT fk_chat_exchanges_chat
    FOREIGN KEY (chat_id) REFERENCES chats(id) ON DELETE CASCADE;

ALTER TABLE chat_recommendation_memory ADD CONSTRAINT fk_chat_recommendation_memory_chat
    FOREIGN KEY (chat_id) REFERENCES chats(id) ON DELETE CASCADE;
