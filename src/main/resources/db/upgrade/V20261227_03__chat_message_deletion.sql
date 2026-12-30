CREATE TABLE chat_message_hides (
    message_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    hidden_at TIMESTAMP(3) NOT NULL,
    PRIMARY KEY (message_id, user_id),
    CONSTRAINT fk_chat_hide_message FOREIGN KEY (message_id) REFERENCES messages(id) ON DELETE CASCADE,
    CONSTRAINT fk_chat_hide_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB;

ALTER TABLE chat_members
    ADD COLUMN message_revision BIGINT NOT NULL DEFAULT 0;

-- Keep originals out of the serving entity. The attachment key points to existing private storage.
-- No application endpoint reads this table. The worker selects metadata only.
CREATE TABLE chat_message_retention (
    message_id BIGINT NOT NULL,
    room_id BIGINT NOT NULL,
    original_type VARCHAR(20) NOT NULL,
    original_content VARCHAR(2000) NULL,
    attachment_url VARCHAR(600) NULL,
    expires_at TIMESTAMP(3) NOT NULL,
    retry_after TIMESTAMP(3) NOT NULL,
    PRIMARY KEY (message_id),
    INDEX idx_chat_retention_due (retry_after, message_id),
    INDEX idx_chat_retention_attachment (attachment_url)
) ENGINE=InnoDB;
