-- Lookmate 空库初始化，仅供当前服务端隔离开发验证。
-- MySQL 8.0.45，应用按 UTC 写入时间并在事务内校验关联。
SET NAMES utf8mb4;

CREATE TABLE `user` (
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    `username` VARCHAR(32) NULL COMMENT '小写登录名，由应用校验格式',
    `password_hash` VARCHAR(255) NULL COMMENT '密码哈希，含算法参数',
    `wechat_app_id` VARCHAR(64) NULL,
    `wechat_open_id` VARCHAR(128) NULL,
    `auth_version` BIGINT NOT NULL DEFAULT 0,
    `avatar_file_id` BIGINT NULL,
    `default_person_id` BIGINT NULL COMMENT '注册时与首个人物在同一事务内建立',
    `active_group_id` BIGINT NULL COMMENT '当前占用账号生成名额的设计组',
    `status` VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' COMMENT '账号状态',
    `display_name` VARCHAR(64) NULL COMMENT '显示名称',
    `version` BIGINT NOT NULL DEFAULT 0 COMMENT '用户编辑版本，不随后台控制字段变化递增',
    `created_at` DATETIME(3) NOT NULL COMMENT '创建时间，UTC',
    `updated_at` DATETIME(3) NOT NULL COMMENT '更新时间，UTC',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_user_wechat` (`wechat_app_id`, `wechat_open_id`),
    KEY `idx_user_avatar` (`avatar_file_id`),
    UNIQUE KEY `uk_user_username` (`username`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='用户账号';

CREATE TABLE `auth_ticket` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `ticket_key` VARCHAR(32) NOT NULL,
    `kind` VARCHAR(16) NOT NULL,
    `owner_hash` VARCHAR(64) NULL,
    `payload` TEXT NOT NULL,
    `status` VARCHAR(16) NOT NULL,
    `expires_at` DATETIME(3) NOT NULL,
    `created_at` DATETIME(3) NOT NULL,
    `updated_at` DATETIME(3) NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_auth_ticket_key` (`ticket_key`),
    KEY `idx_auth_ticket_owner` (`owner_hash`, `kind`, `status`),
    KEY `idx_auth_ticket_expiry` (`expires_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE `person` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL,
    `client_request_id` CHAR(36) NOT NULL,
    `create_hash` BINARY(32) NOT NULL,
    `name` VARCHAR(64) NOT NULL,
    `relationship` VARCHAR(32) NULL,
    `gender` VARCHAR(16) NULL,
    `birth_date` DATE NULL,
    `photo_consent_at` DATETIME(3) NULL COMMENT '首次确认照片使用授权的 UTC 时间',
    `status` VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    `version` BIGINT NOT NULL DEFAULT 0,
    `created_at` DATETIME(3) NOT NULL,
    `updated_at` DATETIME(3) NOT NULL,
    PRIMARY KEY (`id`),
    CONSTRAINT `chk_person_status` CHECK (`status` IN ('ACTIVE','ARCHIVED')),
    UNIQUE KEY `uk_person_request` (`user_id`, `client_request_id`),
    KEY `idx_person_status` (`user_id`, `status`, `created_at`, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='账号管理的真实人物档案';

CREATE TABLE `person_photo` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL,
    `person_id` BIGINT NOT NULL,
    `file_id` BIGINT NOT NULL,
    `angle` VARCHAR(32) NOT NULL,
    `position` INT NOT NULL,
    `created_at` DATETIME(3) NOT NULL,
    `updated_at` DATETIME(3) NOT NULL,
    PRIMARY KEY (`id`),
    CONSTRAINT `chk_person_photo_position` CHECK (`position` >= 1),
    UNIQUE KEY `uk_person_photo_position` (`user_id`, `person_id`, `angle`, `position`),
    UNIQUE KEY `uk_person_photo_file` (`user_id`, `person_id`, `file_id`),
    KEY `idx_person_photo_file` (`file_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='人物身份照片和角度';

CREATE TABLE `person_preference` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL,
    `person_id` BIGINT NOT NULL,
    `interests` JSON NULL,
    `styles` JSON NULL,
    `preferred_colors` JSON NULL,
    `avoided_colors` JSON NULL,
    `fits` JSON NULL,
    `hair_lengths` JSON NULL,
    `restrictions` JSON NULL,
    `dye_acceptance` VARCHAR(16) NULL,
    `perm_acceptance` VARCHAR(16) NULL,
    `grooming_effort` VARCHAR(16) NULL,
    `outfit_note` VARCHAR(500) NULL,
    `hair_note` VARCHAR(500) NULL,
    `restriction_note` VARCHAR(500) NULL,
    `created_at` DATETIME(3) NOT NULL,
    `updated_at` DATETIME(3) NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_person_preference` (`user_id`, `person_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='人物兴趣与偏好';

-- A6、A7 尚未切换的写入口暂不指定人物，0 只保留给这些入口，人物 ID 始终为正。
CREATE TABLE `body_measurement` (
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    `user_id` BIGINT NOT NULL COMMENT '所属用户 ID，代码维护关联',
    `person_id` BIGINT NOT NULL,
    `record_kind` VARCHAR(16) NOT NULL DEFAULT 'HISTORY' COMMENT 'HISTORY 快照或 CURRENT 当前尺寸',
    `current_person_id` BIGINT GENERATED ALWAYS AS (CASE WHEN `record_kind` = 'CURRENT' THEN `person_id` ELSE NULL END) STORED,
    `height` DECIMAL(6,2) NULL COMMENT '身高，厘米',
    `weight` DECIMAL(6,2) NULL COMMENT '体重，千克',
    `neck` DECIMAL(6,2) NULL COMMENT '颈围，厘米',
    `chest` DECIMAL(6,2) NULL COMMENT '胸围，厘米',
    `underbust` DECIMAL(6,2) NULL COMMENT '下胸围，厘米',
    `waist` DECIMAL(6,2) NULL COMMENT '腰围，厘米',
    `abdomen` DECIMAL(6,2) NULL COMMENT '腹围，厘米',
    `hip` DECIMAL(6,2) NULL COMMENT '臀围，厘米',
    `shoulder` DECIMAL(6,2) NULL COMMENT '肩宽，厘米',
    `back_width` DECIMAL(6,2) NULL COMMENT '背宽，厘米',
    `arm_length` DECIMAL(6,2) NULL COMMENT '臂长，厘米',
    `upper_arm` DECIMAL(6,2) NULL COMMENT '上臂围，厘米',
    `forearm` DECIMAL(6,2) NULL COMMENT '前臂围，厘米',
    `wrist` DECIMAL(6,2) NULL COMMENT '腕围，厘米',
    `front_waist_length` DECIMAL(6,2) NULL COMMENT '前腰节长，厘米',
    `back_waist_length` DECIMAL(6,2) NULL COMMENT '后腰节长，厘米',
    `inseam` DECIMAL(6,2) NULL COMMENT '内侧腿长，厘米',
    `outseam` DECIMAL(6,2) NULL COMMENT '外侧腿长，厘米',
    `thigh` DECIMAL(6,2) NULL COMMENT '大腿围，厘米',
    `knee` DECIMAL(6,2) NULL COMMENT '膝围，厘米',
    `calf` DECIMAL(6,2) NULL COMMENT '小腿围，厘米',
    `ankle` DECIMAL(6,2) NULL COMMENT '踝围，厘米',
    `head` DECIMAL(6,2) NULL COMMENT '头围，厘米',
    `left_foot_length` DECIMAL(6,2) NULL COMMENT '左脚长，厘米',
    `right_foot_length` DECIMAL(6,2) NULL COMMENT '右脚长，厘米',
    `left_foot_width` DECIMAL(6,2) NULL COMMENT '左脚宽，厘米',
    `right_foot_width` DECIMAL(6,2) NULL COMMENT '右脚宽，厘米',
    `created_at` DATETIME(3) NOT NULL COMMENT '创建时间，UTC',
    `updated_at` DATETIME(3) NOT NULL COMMENT '更新时间，UTC',
    PRIMARY KEY (`id`),
    CONSTRAINT `chk_measurement_kind` CHECK (`record_kind` IN ('CURRENT', 'HISTORY')),
    UNIQUE KEY `uk_measurement_current_person` (`user_id`, `current_person_id`),
    KEY `idx_measurement_history` (`user_id`, `person_id`, `record_kind`, `created_at`, `id`),
    KEY `idx_measurement_user_created` (`user_id`, `created_at`, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='身体尺寸当前值与历史快照';

CREATE TABLE `file_asset` (
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    `user_id` BIGINT NOT NULL COMMENT '所属用户 ID，代码维护关联',
    `scope` VARCHAR(32) NOT NULL DEFAULT 'ACCOUNT' COMMENT '申请上传时固定用途',
    `person_id` BIGINT NULL COMMENT '人物照片及衣物归属，账号级资源为空',
    `bucket` VARCHAR(128) NOT NULL COMMENT '七牛空间',
    `storage_key` VARCHAR(255) NOT NULL COMMENT '处理图预留目标键，不代表对象已存在',
    `original_key` VARCHAR(255) NULL COMMENT '直传原图键',
    `thumbnail_key` VARCHAR(255) NULL COMMENT '缩略图键',
    `original_name` VARCHAR(255) NULL COMMENT '原始文件名，仅用于展示',
    `mime_type` VARCHAR(64) NULL COMMENT '核验后的内容类型',
    `size_bytes` BIGINT NULL COMMENT '处理图字节数',
    `width` INT NULL COMMENT '处理图宽度',
    `height` INT NULL COMMENT '处理图高度',
    `status` VARCHAR(16) NOT NULL DEFAULT 'UPLOADING' COMMENT '文件生命周期状态',
    `expires_at` DATETIME(3) NULL COMMENT '临时上传从申请起 24 小时过期',
    `cleanup_after` DATETIME(3) NULL COMMENT '计划清理时间',
    `verification_token` VARCHAR(64) NULL COMMENT '核验执行权',
    `verification_lease_until` DATETIME(3) NULL COMMENT '核验租约期限',
    `validation_error` VARCHAR(1000) NULL COMMENT '安全核验错误摘要',
    `created_at` DATETIME(3) NOT NULL COMMENT '创建时间，UTC',
    `updated_at` DATETIME(3) NOT NULL COMMENT '更新时间，UTC',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_file_object` (`bucket`, `storage_key`),
    KEY `idx_file_user_created` (`user_id`, `created_at`, `id`),
    KEY `idx_file_expiry` (`status`, `expires_at`),
    KEY `idx_file_cleanup` (`status`, `cleanup_after`),
    KEY `idx_file_verify_lease` (`status`, `verification_lease_until`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='图片文件资产';

CREATE TABLE `file_reference` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL,
    `file_id` BIGINT NOT NULL,
    `owner_type` VARCHAR(32) NOT NULL,
    `owner_id` BIGINT NOT NULL,
    `role` VARCHAR(32) NOT NULL,
    `position` INT NOT NULL,
    `created_at` DATETIME(3) NOT NULL,
    `updated_at` DATETIME(3) NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_reference_slot` (`user_id`, `owner_type`, `owner_id`, `role`, `position`),
    KEY `idx_reference_owner` (`user_id`, `file_id`, `owner_type`, `owner_id`),
    KEY `idx_reference_file` (`file_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='业务记录持有的文件引用';

CREATE TABLE `dress_category` (
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    `code` VARCHAR(32) NOT NULL COMMENT '固定分类编码',
    `name` VARCHAR(32) NOT NULL COMMENT '分类名称',
    `sort_order` INT NOT NULL DEFAULT 0 COMMENT '显示顺序',
    `created_at` DATETIME(3) NOT NULL COMMENT '创建时间，UTC',
    `updated_at` DATETIME(3) NOT NULL COMMENT '更新时间，UTC',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_dress_category_code` (`code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='穿戴分类';

CREATE TABLE `dress` (
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    `user_id` BIGINT NOT NULL COMMENT '所属用户 ID',
    `person_id` BIGINT NOT NULL,
    `name` VARCHAR(100) NOT NULL COMMENT '用户拥有的单品名称',
    `category_id` BIGINT NOT NULL COMMENT '固定分类 ID',
    `color` VARCHAR(100) NULL COMMENT '用户填写的单品主色',
    `season_mask` TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '春夏秋冬为 1、2、4、8，0 表示不限',
    `notes` VARCHAR(1000) NULL COMMENT '用户备注',
    `image_revision` BIGINT NOT NULL DEFAULT 1 COMMENT '图片集合版本，新增删除替换或排序变化后递增',
    `version` BIGINT NOT NULL DEFAULT 0 COMMENT '单品内容版本',
    `created_at` DATETIME(3) NOT NULL COMMENT '创建时间，UTC',
    `updated_at` DATETIME(3) NOT NULL COMMENT '更新时间，UTC',
    PRIMARY KEY (`id`),
    KEY `idx_dress_user_created` (`user_id`, `person_id`, `created_at`, `id`),
    KEY `idx_dress_category` (`user_id`, `person_id`, `category_id`, `created_at`, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='用户衣橱实物单品';

CREATE TABLE `dress_image` (
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    `user_id` BIGINT NOT NULL COMMENT '所属用户 ID',
    `person_id` BIGINT NOT NULL,
    `dress_id` BIGINT NOT NULL COMMENT '衣橱单品 ID',
    `asset_id` BIGINT NOT NULL COMMENT '图片文件资产 ID，创建后不改；换图新建记录',
    `sort_order` INT NOT NULL COMMENT '图片顺序，从 0 开始，第一张为封面',
    `view_type` VARCHAR(16) NULL COMMENT 'AI 视角建议：FRONT/BACK/SIDE/DETAIL/OTHER',
    `description` TEXT NULL COMMENT 'AI 图片内容描述',
    `colors` JSON NULL COMMENT 'AI 识别的可见颜色数组',
    `pattern` VARCHAR(255) NULL COMMENT 'AI 可见图案描述',
    `style_tags` JSON NULL COMMENT 'AI 风格标签数组',
    `fit` VARCHAR(100) NULL COMMENT 'AI 可判断的版型',
    `material_description` VARCHAR(1000) NULL COMMENT 'AI 材质外观描述，不代表实际面料成分',
    `details` JSON NULL COMMENT 'AI 领口袖型口袋纽扣等细节对象',
    `recognition_id` BIGINT NULL COMMENT '上述 AI 特征的识别任务 ID',
    `manual_features` JSON NULL COMMENT '人工逐字段覆盖，显式 null 为用户清空',
    `version` BIGINT NOT NULL DEFAULT 0 COMMENT '图片人工编辑版本，AI 回写不递增',
    `created_at` DATETIME(3) NOT NULL COMMENT '创建时间，UTC',
    `updated_at` DATETIME(3) NOT NULL COMMENT '更新时间，UTC',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_dress_image_asset` (`dress_id`, `asset_id`),
    KEY `idx_dress_image_order` (`user_id`, `person_id`, `dress_id`, `sort_order`, `id`),
    KEY `idx_dress_image_asset` (`asset_id`),
    KEY `idx_dress_image_recognition` (`recognition_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='单品图片及图片级识别特征';

CREATE TABLE `dress_recognition` (
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    `user_id` BIGINT NOT NULL COMMENT '所属用户 ID',
    `person_id` BIGINT NOT NULL,
    `dress_id` BIGINT NOT NULL COMMENT '被识别的单品 ID',
    `image_revision` BIGINT NOT NULL COMMENT '识别时固定的图片集合版本',
    `attempt_no` INT NOT NULL COMMENT '同一单品同一图片集合的识别次数，从 1 开始',
    `status` VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/RUNNING/SUCCEEDED/FAILED/UNKNOWN/SUPERSEDED',
    `input_snapshot` JSON NOT NULL COMMENT '固定图片 ID、资产 ID、顺序及基础资料快照，含格式版本',
    `holds_input_assets` TINYINT NOT NULL DEFAULT 1 COMMENT '是否仍保留输入快照中资产的有效引用，0/1 由代码校验',
    `config_snapshot` JSON NOT NULL COMMENT '识别模型和提示词配置版本，不含密钥',
    `result_snapshot` JSON NULL COMMENT '按图片 ID 返回的结构化结果，保留历史不随人工修改',
    `current_call_id` BIGINT NULL COMMENT '当前阶段模型调用 ID，事务内绑定执行权并校验归属',
    `attempt_token` VARCHAR(64) NULL COMMENT '识别执行权，拒绝失效工作写回',
    `lease_until` DATETIME(3) NULL COMMENT '执行租约，超时先核实调用而非直接重发',
    `next_check_at` DATETIME(3) NULL COMMENT '未知调用下次核实时间',
    `started_at` DATETIME(3) NULL COMMENT '开始时间，UTC',
    `finished_at` DATETIME(3) NULL COMMENT '结束时间，UTC',
    `error_code` VARCHAR(64) NULL COMMENT '安全错误码',
    `error_message` VARCHAR(1000) NULL COMMENT '安全错误摘要',
    `created_at` DATETIME(3) NOT NULL COMMENT '创建时间，UTC',
    `updated_at` DATETIME(3) NOT NULL COMMENT '更新时间，UTC',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_dress_recognition_attempt` (`dress_id`, `image_revision`, `attempt_no`),
    KEY `idx_dress_recognition_owner` (`user_id`, `person_id`, `dress_id`, `created_at`, `id`),
    KEY `idx_dress_recognition_claim` (`status`, `created_at`, `id`),
    KEY `idx_dress_recognition_lease` (`status`, `lease_until`),
    KEY `idx_dress_recognition_check` (`status`, `next_check_at`),
    KEY `idx_dress_recognition_asset_hold` (`user_id`, `holds_input_assets`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='一次整组图片识别任务及历史结果';

CREATE TABLE `design_series` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL,
    `cover_shot_id` BIGINT NULL,
    `version` BIGINT NOT NULL DEFAULT 0,
    `created_at` DATETIME(3) NOT NULL,
    `updated_at` DATETIME(3) NOT NULL,
    PRIMARY KEY (`id`),
    KEY `idx_series_cover` (`user_id`, `cover_shot_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='同套穿搭的跨组作品与封面';

CREATE TABLE `design_group` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL,
    `client_request_id` CHAR(36) NOT NULL,
    `request_hash` BINARY(32) NOT NULL,
    `kind` VARCHAR(32) NOT NULL,
    `origin` VARCHAR(32) NOT NULL,
    `series_id` BIGINT NULL,
    `source_group_id` BIGINT NULL,
    `source_shot_id` BIGINT NULL,
    `status` VARCHAR(32) NOT NULL,
    `shot_count` INT NOT NULL COMMENT '文字评价为 0',
    `variation` VARCHAR(32) NULL,
    `input_snapshot` JSON NOT NULL,
    `plan_snapshot` JSON NULL,
    `config_snapshot` JSON NOT NULL,
    `outcome` JSON NULL,
    `hidden_at` DATETIME(3) NULL,
    `purge_after` DATETIME(3) NULL,
    `resume_request_id` CHAR(36) NULL,
    `resume_hash` BINARY(32) NULL,
    `attempt_token` CHAR(36) NULL,
    `lease_until` DATETIME(3) NULL,
    `next_check_at` DATETIME(3) NULL,
    `current_call_id` BIGINT NULL,
    `created_at` DATETIME(3) NOT NULL,
    `updated_at` DATETIME(3) NOT NULL,
    PRIMARY KEY (`id`),
    CONSTRAINT `chk_group_shot_count` CHECK (`shot_count` >= 0),
    UNIQUE KEY `uk_group_request` (`user_id`, `client_request_id`),
    KEY `idx_group_visible` (`user_id`, `hidden_at`, `created_at`, `id`),
    KEY `idx_group_series` (`user_id`, `series_id`, `created_at`, `id`),
    KEY `idx_group_check` (`status`, `next_check_at`, `id`),
    KEY `idx_group_lease` (`status`, `lease_until`, `id`),
    KEY `idx_group_source_group` (`source_group_id`),
    KEY `idx_group_source_shot` (`source_shot_id`),
    KEY `idx_group_purge` (`purge_after`, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='一次设计提交与共享规划';

CREATE TABLE `design_participant` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL,
    `group_id` BIGINT NOT NULL,
    `person_id` BIGINT NOT NULL,
    `role_key` VARCHAR(32) NOT NULL,
    `position` INT NOT NULL,
    `person_snapshot` JSON NOT NULL,
    `styling_snapshot` JSON NOT NULL,
    `plan_snapshot` JSON NULL,
    `created_at` DATETIME(3) NOT NULL,
    `updated_at` DATETIME(3) NOT NULL,
    PRIMARY KEY (`id`),
    CONSTRAINT `chk_participant_position` CHECK (`position` >= 1),
    UNIQUE KEY `uk_participant_person` (`group_id`, `person_id`),
    UNIQUE KEY `uk_participant_position` (`group_id`, `position`),
    UNIQUE KEY `uk_participant_role` (`group_id`, `role_key`),
    KEY `idx_participant_groups` (`user_id`, `person_id`, `group_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='出镜人物、造型与逐人方案快照';

CREATE TABLE `design_shot` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL,
    `group_id` BIGINT NOT NULL,
    `position` INT NOT NULL,
    `status` VARCHAR(32) NOT NULL,
    `source_shot_id` BIGINT NULL,
    `shot_plan` JSON NULL,
    `output_file_id` BIGINT NULL,
    `deleted_at` DATETIME(3) NULL,
    `outcome` JSON NULL,
    `attempt_token` CHAR(36) NULL,
    `lease_until` DATETIME(3) NULL,
    `next_check_at` DATETIME(3) NULL,
    `current_call_id` BIGINT NULL,
    `created_at` DATETIME(3) NOT NULL,
    `updated_at` DATETIME(3) NOT NULL,
    PRIMARY KEY (`id`),
    CONSTRAINT `chk_shot_position` CHECK (`position` >= 1),
    UNIQUE KEY `uk_shot_position` (`group_id`, `position`),
    KEY `idx_shot_group_status` (`user_id`, `group_id`, `status`),
    KEY `idx_shot_check` (`status`, `next_check_at`, `id`),
    KEY `idx_shot_lease` (`status`, `lease_until`, `id`),
    KEY `idx_shot_source` (`source_shot_id`),
    KEY `idx_shot_output` (`output_file_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='逐张生成、保存与恢复';

CREATE TABLE `model_call` (
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键，一次实际调用的编号',
    `user_id` BIGINT NOT NULL COMMENT '所属用户 ID',
    `group_id` BIGINT NULL,
    `shot_id` BIGINT NULL,
    `recognition_id` BIGINT NULL,
    `stage` VARCHAR(32) NOT NULL COMMENT 'RECOGNIZE / PLAN / IMAGE',
    `attempt_token` CHAR(36) NOT NULL,
    `state` VARCHAR(32) NOT NULL,
    `provider_request_id` VARCHAR(255) NULL,
    `recovery_ciphertext` BLOB NULL,
    `provider` VARCHAR(128) NOT NULL COMMENT '实际模型提供商',
    `model` VARCHAR(128) NOT NULL COMMENT '实际模型标识',
    `request_id` VARCHAR(255) NULL COMMENT '供应商请求编号，供核实结果',
    `status` VARCHAR(24) NOT NULL DEFAULT 'PREPARED' COMMENT 'PREPARED/SENT/SUCCEEDED/FAILED/UNKNOWN',
    `started_at` DATETIME(3) NULL COMMENT '调用开始时间，UTC',
    `finished_at` DATETIME(3) NULL COMMENT '调用结束时间，UTC',
    `error_code` VARCHAR(64) NULL COMMENT '安全错误码',
    `error_message` VARCHAR(1000) NULL COMMENT '安全错误摘要',
    `created_at` DATETIME(3) NOT NULL COMMENT '创建时间，UTC',
    `updated_at` DATETIME(3) NOT NULL COMMENT '更新时间，UTC',
    PRIMARY KEY (`id`),
    CONSTRAINT `chk_call_owner` CHECK (
        (`stage` = 'RECOGNIZE' AND `recognition_id` IS NOT NULL AND `group_id` IS NULL AND `shot_id` IS NULL)
        OR (`stage` = 'PLAN' AND `recognition_id` IS NULL AND `group_id` IS NOT NULL AND `shot_id` IS NULL)
        OR (`stage` = 'IMAGE' AND `recognition_id` IS NULL AND `group_id` IS NOT NULL AND `shot_id` IS NOT NULL)
    ),
    UNIQUE KEY `uk_call_token` (`attempt_token`),
    KEY `idx_call_design` (`user_id`, `group_id`, `shot_id`, `id`),
    KEY `idx_call_recognition` (`user_id`, `recognition_id`, `id`),
    KEY `idx_call_state` (`state`, `started_at`, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='模型调用记录';

CREATE TABLE `design_favorite` (
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    `user_id` BIGINT NOT NULL COMMENT '所属用户 ID，代码维护关联',
    `target_type` VARCHAR(32) NOT NULL COMMENT 'GROUP 或 SHOT',
    `target_id` BIGINT NOT NULL,
    `created_at` DATETIME(3) NOT NULL COMMENT '创建时间，UTC',
    `updated_at` DATETIME(3) NOT NULL COMMENT '更新时间，UTC',
    PRIMARY KEY (`id`),
    CONSTRAINT `chk_favorite_target` CHECK (`target_type` IN ('GROUP', 'SHOT')),
    UNIQUE KEY `uk_favorite_target` (`user_id`, `target_type`, `target_id`),
    KEY `idx_favorite_user_created` (`user_id`, `created_at`, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='设计收藏';

CREATE TABLE `favorite_folder` (
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    `user_id` BIGINT NOT NULL COMMENT '所属用户 ID，代码维护关联',
    `name` VARCHAR(64) NOT NULL COMMENT '去首尾空白、NFC 规范化后名称，区分大小写',
    `version` BIGINT NOT NULL DEFAULT 0 COMMENT '用户编辑版本，不随后台控制字段变化递增',
    `created_at` DATETIME(3) NOT NULL COMMENT '创建时间，UTC',
    `updated_at` DATETIME(3) NOT NULL COMMENT '更新时间，UTC',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_folder_name` (`user_id`, `name`),
    KEY `idx_folder_user_created` (`user_id`, `created_at`, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='收藏夹';

CREATE TABLE `favorite_folder_item` (
    `id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    `user_id` BIGINT NOT NULL COMMENT '所属用户 ID，代码维护关联',
    `favorite_folder_id` BIGINT NOT NULL COMMENT '收藏夹 ID',
    `design_favorite_id` BIGINT NOT NULL COMMENT '设计收藏 ID',
    `created_at` DATETIME(3) NOT NULL COMMENT '创建时间，UTC',
    `updated_at` DATETIME(3) NOT NULL COMMENT '更新时间，UTC',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_folder_item` (`favorite_folder_id`, `design_favorite_id`),
    KEY `idx_folder_item_favorite` (`design_favorite_id`),
    KEY `idx_folder_item_list` (`user_id`, `favorite_folder_id`, `created_at`, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='收藏夹归属';

CREATE TABLE `catalog_favorite` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL,
    `kind` VARCHAR(32) NOT NULL,
    `catalog_key` VARCHAR(64) NOT NULL,
    `display_snapshot` JSON NOT NULL,
    `created_at` DATETIME(3) NOT NULL,
    `updated_at` DATETIME(3) NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_catalog_favorite` (`user_id`, `kind`, `catalog_key`),
    KEY `idx_catalog_favorite_created` (`user_id`, `kind`, `created_at`, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='平台图库收藏与下架展示快照';

CREATE TABLE `outfit` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL,
    `person_id` BIGINT NOT NULL,
    `created_at` DATETIME(3) NOT NULL,
    `updated_at` DATETIME(3) NOT NULL,
    `name` VARCHAR(100) NOT NULL,
    `note` VARCHAR(2000) NULL,
    `pinned` BOOLEAN NOT NULL DEFAULT FALSE,
    `version` BIGINT NOT NULL DEFAULT 0,
    `revision` BIGINT NOT NULL DEFAULT 0,
    `source_design_id` BIGINT NULL,
    `source_shot_id` BIGINT NULL,
    `source_output_file_id` BIGINT NULL,
    PRIMARY KEY (`id`),
    KEY `idx_outfit_person` (`user_id`, `person_id`, `created_at`, `id`),
    KEY `idx_outfit_source_shot` (`source_shot_id`),
    KEY `idx_outfit_source_output_file` (`source_output_file_id`),
    KEY `idx_outfit_user_pinned` (`user_id`, `person_id`, `pinned`, `created_at`, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE `outfit_item` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL,
    `person_id` BIGINT NOT NULL,
    `created_at` DATETIME(3) NOT NULL,
    `updated_at` DATETIME(3) NOT NULL,
    `outfit_id` BIGINT NOT NULL,
    `dress_id` BIGINT NOT NULL,
    `position` INT NOT NULL,
    `snapshot` JSON NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_outfit_dress` (`outfit_id`, `dress_id`),
    KEY `idx_outfit_item_user` (`user_id`, `person_id`, `outfit_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE `outfit_item_asset` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL,
    `created_at` DATETIME(3) NOT NULL,
    `updated_at` DATETIME(3) NOT NULL,
    `outfit_id` BIGINT NOT NULL,
    `asset_id` BIGINT NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_outfit_asset` (`outfit_id`, `asset_id`),
    KEY `idx_outfit_asset_asset` (`asset_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE `outfit_group` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL,
    `person_id` BIGINT NOT NULL,
    `created_at` DATETIME(3) NOT NULL,
    `updated_at` DATETIME(3) NOT NULL,
    `name` VARCHAR(50) NOT NULL,
    `version` BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_outfit_group_name` (`user_id`, `person_id`, `name`),
    KEY `idx_outfit_group_user` (`user_id`, `person_id`, `created_at`, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE `outfit_group_member` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL,
    `person_id` BIGINT NOT NULL,
    `created_at` DATETIME(3) NOT NULL,
    `updated_at` DATETIME(3) NOT NULL,
    `outfit_id` BIGINT NOT NULL,
    `group_id` BIGINT NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_outfit_group_member` (`outfit_id`, `group_id`),
    KEY `idx_outfit_member_group` (`user_id`, `person_id`, `group_id`, `outfit_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE `outfit_scene` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL,
    `person_id` BIGINT NOT NULL,
    `outfit_id` BIGINT NOT NULL,
    `name` VARCHAR(20) NOT NULL,
    `created_at` DATETIME(3) NOT NULL,
    `updated_at` DATETIME(3) NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_outfit_scene` (`outfit_id`, `name`),
    KEY `idx_outfit_scene_user` (`user_id`, `person_id`, `name`, `outfit_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

CREATE TABLE `outfit_scene_option` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL,
    `person_id` BIGINT NOT NULL,
    `name` VARCHAR(20) NOT NULL,
    `created_at` DATETIME(3) NOT NULL,
    `updated_at` DATETIME(3) NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_outfit_scene_option` (`user_id`, `person_id`, `name`),
    KEY `idx_outfit_scene_option_order` (`user_id`, `person_id`, `created_at`, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

-- 初始衣橱分类。
INSERT INTO `dress_category` (`code`, `name`, `sort_order`, `created_at`, `updated_at`) VALUES
    ('TOP', '上装', 10, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
    ('BOTTOM', '下装', 20, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
    ('DRESS', '连衣裙', 30, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
    ('COAT', '外套', 40, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
    ('SHOE', '鞋', 50, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
    ('BAG', '包', 60, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3)),
    ('ACCESSORY', '配饰', 70, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3));
