-- ADR 0070：同次保存的加餐条目共用首条 ID，保留批次顺序。旧记录保留 NULL。
ALTER TABLE meal_log
    ADD COLUMN snack_batch_id BIGINT NULL COMMENT '同次加餐保存的批次号',
    ADD INDEX idx_meal_log_snack_batch (user_id, meal, snack_batch_id);
