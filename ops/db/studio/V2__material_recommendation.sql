-- 不改动原有生活兴趣及人物资料版本。所有时间均由应用写入 UTC。
ALTER TABLE `person_preference`
    ADD COLUMN `profile_saved` TINYINT NOT NULL DEFAULT 1 COMMENT '已保存人物资料，只有推荐记录时写 0',
    ADD COLUMN `followed_channels` JSON NULL,
    ADD COLUMN `channel_version` BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN `rank_revision` BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN `rank_batch` BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN `rank_release` VARCHAR(64) NULL,
    ADD COLUMN `rank_due_at` DATETIME(3) NULL,
    ADD KEY `idx_preference_rank_due` (`rank_due_at`, `id`);

CREATE TABLE `catalog_material` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `release_key` VARCHAR(64) NOT NULL,
    `kind` VARCHAR(8) NOT NULL,
    `catalog_key` VARCHAR(64) NOT NULL,
    `catalog_version` VARCHAR(32) NOT NULL,
    `category` VARCHAR(32) NOT NULL,
    `default_order` INT NOT NULL,
    `participants` JSON NOT NULL,
    `styles` JSON NOT NULL,
    `channels` JSON NOT NULL,
    `bangs` VARCHAR(32) NULL,
    `texture` VARCHAR(32) NULL,
    `occasions` JSON NOT NULL,
    `scene_tiers` JSON NULL COMMENT '仅动作，保存 _default 和各例外场景的匹配等级',
    `featured` TINYINT NOT NULL,
    `created_at` DATETIME(3) NOT NULL,
    `updated_at` DATETIME(3) NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_material` (`release_key`, `kind`, `catalog_key`),
    CONSTRAINT `chk_material_kind` CHECK (`kind` IN ('SCENE','POSE','HAIR','OUTFIT','TEMPLATE')),
    CONSTRAINT `chk_material_featured` CHECK (`featured` IN (0,1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='已发布的素材筛选信息和默认精选';

CREATE TABLE `person_material_use` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL,
    `person_id` BIGINT NOT NULL,
    `event_id` CHAR(36) NOT NULL,
    `material_id` BIGINT NOT NULL,
    `created_at` DATETIME(3) NOT NULL,
    `updated_at` DATETIME(3) NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_material_use` (`user_id`, `person_id`, `event_id`, `material_id`),
    KEY `idx_use_history` (`user_id`, `person_id`, `created_at`, `id`),
    KEY `idx_use_expire` (`created_at`, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='人物确认选用的素材';

CREATE TABLE `person_material_rank` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL,
    `person_id` BIGINT NOT NULL,
    `batch_no` BIGINT NOT NULL,
    `material_id` BIGINT NOT NULL,
    `person_rank` INT NOT NULL,
    `featured` TINYINT NOT NULL,
    `expires_at` DATETIME(3) NULL,
    `created_at` DATETIME(3) NOT NULL,
    `updated_at` DATETIME(3) NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_material_rank` (`user_id`, `person_id`, `batch_no`, `material_id`),
    KEY `idx_rank_expire` (`expires_at`, `id`),
    CONSTRAINT `chk_person_rank` CHECK (`person_rank` > 0),
    CONSTRAINT `chk_rank_featured` CHECK (`featured` IN (0,1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='按人物和批次发布的推荐序号与精选标记';
