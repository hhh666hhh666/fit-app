-- 独立历史表 flyway_native_update_history，普通业务和日志迁移不扫描此目录。
CREATE TABLE native_update_grant (
    user_id BIGINT NOT NULL PRIMARY KEY,
    grant_id BINARY(16) NOT NULL UNIQUE,
    auth_epoch BINARY(16) NOT NULL,
    CONSTRAINT native_update_account FOREIGN KEY (user_id) REFERENCES `user` (id) ON DELETE CASCADE
) ENGINE=InnoDB;
