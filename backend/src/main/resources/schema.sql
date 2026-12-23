-- =====================================================================
-- NFT 数字藏品平台 数据库结构（MySQL 8，9 张业务表 + 1 张锁定意图辅助表）
-- 金额统一使用 BIGINT 存“分”，禁止浮点。
-- 应用启动时由 spring.sql.init 自动执行本文件（全部为 CREATE TABLE IF NOT EXISTS，可重复执行）。
-- =====================================================================

-- 1. 用户表：普通用户 / 管理员；创作者与实名状态在同一行上维护
CREATE TABLE IF NOT EXISTS users (
    id                    BIGINT       NOT NULL AUTO_INCREMENT,
    username              VARCHAR(50)  NOT NULL COMMENT '登录名，唯一',
    password_hash         VARCHAR(100) NOT NULL COMMENT 'BCrypt 密码哈希',
    nickname              VARCHAR(50)  NOT NULL COMMENT '昵称',
    role                  VARCHAR(10)  NOT NULL DEFAULT 'USER' COMMENT 'USER / ADMIN',
    creator_status        VARCHAR(10)  NOT NULL DEFAULT 'NONE' COMMENT 'NONE / PENDING / APPROVED / REJECTED',
    kyc_status            VARCHAR(10)  NOT NULL DEFAULT 'NONE' COMMENT 'NONE / PENDING / APPROVED / REJECTED',
    kyc_name              VARCHAR(50)  NULL COMMENT '实名姓名',
    balance_cents         BIGINT       NOT NULL DEFAULT 0 COMMENT '余额（分）',
    chain_address         VARCHAR(42)  NOT NULL COMMENT '托管钱包链上地址 0x + 40 hex',
    encrypted_private_key VARCHAR(255) NOT NULL COMMENT 'AES-256-GCM 加密后的私钥（v1:Base64(IV):Base64(密文)）',
    disabled              TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '是否禁用',
    created_at            DATETIME(3)  NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_users_username (username),
    UNIQUE KEY uk_users_chain_address (chain_address)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '用户表';

-- 2. 系列表：一次铸造请求对应一个系列（1–10 份）
CREATE TABLE IF NOT EXISTS series (
    id              BIGINT        NOT NULL AUTO_INCREMENT,
    creator_id      BIGINT        NOT NULL COMMENT '创作者 users.id',
    name            VARCHAR(100)  NOT NULL,
    category        VARCHAR(50)   NOT NULL,
    description     VARCHAR(1000) NOT NULL,
    image_cid       VARCHAR(100)  NOT NULL COMMENT '图片 IPFS CID',
    metadata_cid    VARCHAR(100)  NOT NULL COMMENT '元数据 JSON 的 IPFS CID',
    metadata_hash   VARCHAR(66)   NOT NULL COMMENT '元数据 SHA-256（0x + 64 hex）',
    price_cents     BIGINT        NOT NULL COMMENT '一口价（分）',
    edition_count   INT           NOT NULL COMMENT '发行量 1–10',
    royalty_percent INT           NOT NULL COMMENT '版税比例 0–20',
    review_status   VARCHAR(20)   NOT NULL COMMENT 'MINTING / PENDING / APPROVED / REJECTED / FAILED',
    created_at      DATETIME(3)   NOT NULL,
    PRIMARY KEY (id),
    KEY idx_series_creator (creator_id),
    KEY idx_series_review_status (review_status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '藏品系列表';

-- 3. 藏品表：每份藏品一行；token_id 为链上编号，铸造成功后回填
CREATE TABLE IF NOT EXISTS tokens (
    id                 BIGINT       NOT NULL AUTO_INCREMENT,
    series_id          BIGINT       NOT NULL COMMENT '所属系列 series.id',
    token_id           BIGINT       NULL COMMENT '链上 tokenId，铸造成功后回填',
    owner_id           BIGINT       NOT NULL COMMENT '当前持有者 users.id（链下镜像）',
    status             VARCHAR(20)  NOT NULL COMMENT 'MINTING / PENDING_REVIEW / ON_SALE / OWNED / LISTED / LOCKED（购买处理中锁定）/ IN_BLIND_BOX / REJECTED / FAILED',
    resale_price_cents BIGINT       NULL COMMENT '挂牌转售价（分），仅 LISTED 时有值',
    version            INT          NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    created_at         DATETIME(3)  NOT NULL,
    updated_at         DATETIME(3)  NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_tokens_token_id (token_id),
    KEY idx_tokens_series (series_id),
    KEY idx_tokens_owner_status (owner_id, status),
    KEY idx_tokens_status (status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '藏品表';

-- 4. 订单表：首购 / 转售 / 盲盒抽取共用；token_id 为链上 tokenId
CREATE TABLE IF NOT EXISTS orders (
    id                 BIGINT       NOT NULL AUTO_INCREMENT,
    order_type         VARCHAR(20)  NOT NULL COMMENT 'PRIMARY / RESALE / BLIND_BOX',
    buyer_id           BIGINT       NOT NULL,
    seller_id          BIGINT       NOT NULL COMMENT '首购为创作者；转售为挂牌卖家；盲盒为平台托管账号',
    token_id           BIGINT       NOT NULL COMMENT '链上 tokenId',
    amount_cents       BIGINT       NOT NULL,
    fee_cents          BIGINT       NOT NULL COMMENT '平台手续费（5%，向下取整）',
    royalty_cents      BIGINT       NOT NULL COMMENT '创作者版税（向下取整）；首购/盲盒为 0',
    seller_income_cents BIGINT      NOT NULL COMMENT '卖家所得；盲盒时为创作者所得（成交额 - 手续费）',
    status             VARCHAR(20)  NOT NULL COMMENT 'PROCESSING / COMPLETED / FAILED',
    idempotency_key    VARCHAR(80)  NOT NULL,
    tx_hash            VARCHAR(66)  NULL,
    block_number       BIGINT       NULL,
    created_at         DATETIME(3)  NOT NULL,
    updated_at         DATETIME(3)  NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_orders_idempotency_key (idempotency_key),
    KEY idx_orders_buyer (buyer_id),
    KEY idx_orders_seller (seller_id),
    KEY idx_orders_token_status (token_id, status),
    KEY idx_orders_status (status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '订单表';

-- 5. 流转记录表：每次链上所有权变更成功后写入一条；token_id 为链上 tokenId
CREATE TABLE IF NOT EXISTS transfer_records (
    id           BIGINT      NOT NULL AUTO_INCREMENT,
    token_id     BIGINT      NOT NULL COMMENT '链上 tokenId',
    from_user_id BIGINT      NULL COMMENT '转出方 users.id；MINT 时为空',
    to_user_id   BIGINT      NOT NULL COMMENT '转入方 users.id',
    record_type  VARCHAR(20) NOT NULL COMMENT 'MINT / PRIMARY / RESALE / GIFT / BLIND_BOX_IN / BLIND_BOX_DRAW',
    tx_hash      VARCHAR(66) NULL COMMENT '链上交易哈希；崩溃恢复补定稿时可能为空（不伪造）',
    block_number BIGINT      NULL,
    created_at   DATETIME(3) NOT NULL,
    PRIMARY KEY (id),
    KEY idx_transfer_token (token_id),
    KEY idx_transfer_to (to_user_id),
    KEY idx_transfer_from (from_user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '流转记录表';

-- 6. 站内通知表
CREATE TABLE IF NOT EXISTS notifications (
    id         BIGINT       NOT NULL AUTO_INCREMENT,
    user_id    BIGINT       NOT NULL,
    title      VARCHAR(100) NOT NULL,
    content    VARCHAR(1000) NOT NULL,
    is_read    TINYINT(1)   NOT NULL DEFAULT 0,
    created_at DATETIME(3)  NOT NULL,
    PRIMARY KEY (id),
    KEY idx_notifications_user (user_id, is_read)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '站内通知表';

-- 7. 创作者申请审核记录表
CREATE TABLE IF NOT EXISTS creator_applications (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    user_id     BIGINT       NOT NULL,
    reason      VARCHAR(500) NOT NULL,
    status      VARCHAR(20)  NOT NULL COMMENT 'PENDING / APPROVED / REJECTED',
    created_at  DATETIME(3)  NOT NULL,
    reviewed_at DATETIME(3)  NULL,
    PRIMARY KEY (id),
    KEY idx_creator_app_user (user_id),
    KEY idx_creator_app_status (status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '创作者申请审核表';

-- 8. 盲盒活动表
CREATE TABLE IF NOT EXISTS blind_boxes (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    name        VARCHAR(100) NOT NULL,
    price_cents BIGINT       NOT NULL COMMENT '抽取价格（分）',
    status      VARCHAR(20)  NOT NULL COMMENT 'DRAFT / ACTIVE / ENDED',
    created_at  DATETIME(3)  NOT NULL,
    PRIMARY KEY (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '盲盒活动表';

-- 9. 盲盒奖池表：token_id 为链上 tokenId，全表唯一（同一份藏品只能进入一个盲盒）
CREATE TABLE IF NOT EXISTS blind_box_items (
    id        BIGINT      NOT NULL AUTO_INCREMENT,
    box_id    BIGINT      NOT NULL,
    token_id  BIGINT      NOT NULL COMMENT '链上 tokenId',
    rarity    VARCHAR(20) NOT NULL COMMENT 'COMMON / RARE / HIDDEN',
    status    VARCHAR(20) NOT NULL COMMENT 'AVAILABLE / DRAWN',
    drawn_by  BIGINT      NULL COMMENT '抽取人 users.id',
    drawn_at  DATETIME(3) NULL,
    version   INT         NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    PRIMARY KEY (id),
    UNIQUE KEY uk_box_items_token (token_id),
    KEY idx_box_items_box_status (box_id, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '盲盒奖池表';

-- 10. 锁定意图表（辅助表）：记录转赠 / 盲盒入池抢占为 LOCKED 的来源与目标，供启动对账恢复；
--     与条件抢占同一短事务写入，定稿或回滚后删除。不是业务实体表。
CREATE TABLE IF NOT EXISTS token_lock_intents (
    token_pk     BIGINT      NOT NULL COMMENT 'tokens.id',
    action       VARCHAR(20) NOT NULL COMMENT 'GIFT / BOX_IN',
    sender_id    BIGINT      NOT NULL COMMENT '锁定前持有者 users.id',
    recipient_id BIGINT      NULL COMMENT '目标持有者 users.id（转赠接收方 / 平台托管账号）',
    box_id       BIGINT      NULL COMMENT '盲盒入池的 blind_boxes.id',
    rarity       VARCHAR(20) NULL COMMENT '盲盒入池稀有度',
    created_at   DATETIME(3) NOT NULL,
    PRIMARY KEY (token_pk)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'LOCKED 藏品锁定意图表（对账用）';
