-- 严格留期下单独授权，现有事件键和指纹不变。
ALTER TABLE log_error_event
  MODIFY event_key VARCHAR(64) NOT NULL,
  MODIFY error_type VARCHAR(24) NOT NULL,
  ADD actions VARCHAR(200);

CREATE TABLE log_audit (
  event_key CHAR(32) PRIMARY KEY,
  user_id BIGINT NOT NULL,
  action VARCHAR(24) NOT NULL,
  result VARCHAR(16) NOT NULL,
  started_ms BIGINT NOT NULL,
  written_ms BIGINT NOT NULL,
  expires_ms BIGINT NOT NULL,
  INDEX (user_id),
  INDEX (expires_ms, event_key)
) ENGINE=InnoDB DEFAULT CHARSET=ascii COLLATE=ascii_bin;
