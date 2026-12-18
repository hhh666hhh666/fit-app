-- 北京时间。VIEW 为用户端浏览，API 为已匹配的接口，BLOCK 为被黑名单拦截。
CREATE TABLE traffic_event (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    happened DATETIME(3) NOT NULL,
    kind VARCHAR(8) NOT NULL,
    ip VARCHAR(45) NOT NULL,
    user_id BIGINT NULL,
    action VARCHAR(180) NOT NULL,
    result_code INT NOT NULL,
    elapsed_ms INT NOT NULL DEFAULT 0,
    visitor CHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
    source_name VARCHAR(80) NULL,
    device VARCHAR(20) NULL,
    zone_name VARCHAR(64) NULL,
    last_seen DATETIME(3) NULL,
    target_ip VARCHAR(45) NULL,
    INDEX by_time (happened),
    INDEX by_kind (kind, happened),
    INDEX by_ip (ip, happened),
    INDEX by_account (user_id, happened),
    INDEX by_visitor (visitor, id),
    INDEX by_online (last_seen),
    CONSTRAINT traffic_account FOREIGN KEY (user_id) REFERENCES `user` (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE ip_block (
    ip VARCHAR(45) PRIMARY KEY,
    created_at DATETIME(3) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
