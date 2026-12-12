-- 保留已有画质。旧客户端与历史照片没有上传快照。
ALTER TABLE user_setting
    ALTER COLUMN photo_quality SET DEFAULT 'high',
    ADD COLUMN small_photo_original TINYINT(1) NOT NULL DEFAULT 1,
    ADD COLUMN small_photo_mb DECIMAL(4,2) NOT NULL DEFAULT 2.00;

ALTER TABLE meal_photo ADD COLUMN upload_info JSON NULL;
ALTER TABLE diary_photo ADD COLUMN upload_info JSON NULL;
