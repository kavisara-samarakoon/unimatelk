ALTER TABLE users
  ADD COLUMN roommate_seeking TINYINT(1) NOT NULL DEFAULT 1,
  ADD CONSTRAINT ck_users_roommate_seeking
    CHECK (roommate_seeking IN (0, 1));

UPDATE users
SET roommate_seeking = 0
WHERE CAST(status AS BINARY) = 'DELETED';

ALTER TABLE users
  ADD CONSTRAINT ck_users_deleted_roommate_seeking
    CHECK (CAST(status AS BINARY) <> 'DELETED' OR roommate_seeking = 0);
