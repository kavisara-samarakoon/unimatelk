CREATE TABLE user_notification (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    event_key BINARY(32) NOT NULL UNIQUE,
    recipient_id BIGINT NOT NULL,
    peer_id BIGINT NULL,
    request_id BIGINT NULL,
    kind ENUM('ROOMMATE_REQUEST','SOCIAL_REQUEST','ROOMMATE_REOPENED','SOCIAL_REOPENED',
              'REQUEST_ACCEPTED','REQUEST_DECLINED','REPORT_RESOLVED','ACCOUNT_RESTRICTED','ACCOUNT_RESTORED') NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT (UTC_TIMESTAMP(6)),
    read_at DATETIME(6) NULL,
    retired_at DATETIME(6) NULL,
    CONSTRAINT fk_notification_recipient FOREIGN KEY (recipient_id) REFERENCES users(id),
    CONSTRAINT fk_notification_peer FOREIGN KEY (peer_id) REFERENCES users(id),
    INDEX ix_notification_recipient (recipient_id, retired_at, id),
    INDEX ix_notification_unread (recipient_id, retired_at, read_at, created_at),
    INDEX ix_notification_peer (peer_id),
    INDEX ix_notification_request (request_id, retired_at),
    INDEX ix_notification_retention (created_at)
) ENGINE=InnoDB;
