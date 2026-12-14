-- 独立 Flyway 历史。业务迁移路径不能自动建表。
CREATE TABLE log_error_group (
  fingerprint CHAR(64) PRIMARY KEY,
  occurrences BIGINT NOT NULL DEFAULT 0,
  first_ms BIGINT NOT NULL,
  last_ms BIGINT NOT NULL,
  state ENUM('PENDING','RESOLVED','IGNORED') NOT NULL DEFAULT 'PENDING',
  revision BIGINT NOT NULL DEFAULT 0,
  empty_ms BIGINT,
  INDEX (empty_ms)
) ENGINE=InnoDB DEFAULT CHARSET=ascii COLLATE=ascii_bin;

CREATE TABLE log_error_event (
  event_key CHAR(32) PRIMARY KEY,
  fingerprint CHAR(64) NOT NULL,
  started_ms BIGINT NOT NULL,
  terminal_ms BIGINT NOT NULL,
  written_ms BIGINT NOT NULL,
  expires_ms BIGINT NOT NULL,
  source VARCHAR(8) NOT NULL,
  route_key VARCHAR(96) NOT NULL,
  site_key VARCHAR(64) NOT NULL,
  error_type VARCHAR(16) NOT NULL,
  reason_code VARCHAR(16) NOT NULL,
  server_version VARCHAR(32),
  client_version VARCHAR(32),
  http_status INT,
  biz_code INT,
  duration_ms BIGINT,
  frames VARCHAR(128),
  error_id CHAR(32),
  trace_id CHAR(32),
  operation_id CHAR(32),
  FOREIGN KEY (fingerprint) REFERENCES log_error_group(fingerprint),
  INDEX (expires_ms, event_key),
  INDEX (written_ms, event_key),
  INDEX (terminal_ms)
) ENGINE=InnoDB DEFAULT CHARSET=ascii COLLATE=ascii_bin;
