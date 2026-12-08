CREATE TABLE chat_message_reads (
    member_id BIGINT NOT NULL,
    message_id BIGINT NOT NULL,
    PRIMARY KEY (member_id, message_id),
    INDEX idx_chat_read_message (message_id),
    CONSTRAINT fk_chat_read_member FOREIGN KEY (member_id) REFERENCES chat_members(id) ON DELETE CASCADE,
    CONSTRAINT fk_chat_read_message FOREIGN KEY (message_id) REFERENCES messages(id) ON DELETE CASCADE
) ENGINE=InnoDB;

-- Run with all message writers quiesced. History present at cutover starts without unread indicators.
INSERT INTO chat_message_reads (member_id, message_id)
SELECT member.id, message.id
FROM chat_members member
JOIN messages message ON message.room_id = member.room_id AND message.sender_user_id <> member.user_id;
