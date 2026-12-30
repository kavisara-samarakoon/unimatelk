ALTER TABLE messages
    ADD COLUMN reply_to_message_id BIGINT NULL,
    ADD CONSTRAINT fk_message_reply FOREIGN KEY (reply_to_message_id) REFERENCES messages(id) ON DELETE SET NULL;
