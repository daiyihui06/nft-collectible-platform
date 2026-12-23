# NFT 数字藏品平台后端（nft-collectible-backend）

任务书 02 对应的后端工程：Java 17 + Spring Boot 3.5.x + Spring Data JPA + MySQL 8 + FISCO BCOS Java SDK 3.8.0（仅 `org.fisco.bcos.sdk.v3.*`）+ Kubo IPFS HTTP API。

- 本次交付**只包含源码工程与测试**，没有部署，也没有连接真实链节点 / 真实 IPFS 守护进程。
- 代码中不存在任何 mock 数据、降级伪造或 mock 开关；链或 IPFS 不可用时一律明确报错（503 / 502），不会伪造 `tx_hash`。
- 唯一使用 mock 的地方是测试代码：`@MockitoBean ChainService` 与 `@MockitoBean IpfsService`（任务书允许）。

---

## 1. 技术栈与目录结构

| 项 | 版本 / 说明 |
| --- | --- |
| JDK | 17 |
| Spring Boot | 3.5.16（web / validation / data-jpa / security / test） |
| 数据库 | MySQL 8（`mysql-connector-j`，H2 已从依赖中排除，仅用真实 MySQL 8 跑测试） |
| 链 SDK | `org.fisco-bcos:java-sdk:3.8.0`（`fisco-bcos-java-sdk`），只用 v3 包 |
| JWT | `jjwt` 0.12.6（HS256） |
| 密码哈希 | BCrypt（Spring Security `BCryptPasswordEncoder`） |
| 私钥加密 | AES-256-GCM，随机 12 字节 IV，落库格式 `v1:Base64(IV):Base64(密文)`（密文包含 128 位 GCM Tag） |
| IPFS | Kubo HTTP API：`POST {IPFS_API_URL}/api/v0/add?pin=true&cid-version=1&quieter=false`（multipart 上传，pin 由 Kubo 完成） |

```
backend/
├── pom.xml
├── README.md
├── .gitignore
├── config/
│   └── config-example.toml          # FISCO BCOS SDK toml 配置模板（复制为 config/config.toml 后填写）
└── src/
    ├── main/
    │   ├── java/com/nft/platform/
    │   │   ├── NftPlatformApplication.java
    │   │   ├── common/        ApiError、BusinessException、GlobalExceptionHandler、PageResponse
    │   │   ├── config/        SecurityConfig、各 *Properties、BootstrapRunner、RecoveryRunner
    │   │   ├── controller/    AuthController、MarketController、MyController、CreatorController、
    │   │   │                  BlindBoxController、AdminController、ChainController
    │   │   ├── domain/        Role、KycStatus、CreatorStatus、ReviewStatus、TokenStatus、OrderStatus、
    │   │   │                  OrderType、TransferType、BoxStatus、BoxItemStatus、Rarity、ApplicationStatus
    │   │   ├── dto/           AuthDtos、MarketDtos、TokenDtos、CreatorDtos、BlindBoxDtos、AdminDtos
    │   │   ├── entity/        User、Series、Token、OrderRecord、TransferRecord、Notification、
    │   │   │                  CreatorApplication、BlindBox、BlindBoxItem（9 张业务表）+ TokenLockIntent（锁定意图辅助表）
    │   │   ├── repository/    10 个 Spring Data JPA Repository（含条件更新 / 悲观锁查询）
    │   │   ├── chain/         ChainService 接口 + ChainServiceImpl（唯一调用 FISCO SDK 的地方）、
    │   │   │                  ChainToken、MintTxResult、ChainTxResult、ChainUnavailableException、ChainRevertException
    │   │   ├── ipfs/          IpfsService 接口 + IpfsServiceImpl（唯一调用 Kubo HTTP API 的地方）、IpfsUnavailableException
    │   │   ├── security/      JwtService、JwtAuthenticationFilter、AuthUser、WalletGenerator、
    │   │   │                  PrivateKeyCipher
    │   │   └── service/       AuthService、UserService、WalletService、BootstrapService、CreatorService、
    │   │                      MintService、ReviewService、MarketService、PurchaseService、TokenService、
    │   │                      BlindBoxService、RecoveryService、AdminService、NotificationService、
    │   │                      SettlementCalculator、ViewMapper
    │   └── resources/
    │       ├── application.yml
    │       ├── schema.sql               # 9 张业务表 + 1 张锁定意图辅助表，全部 CREATE TABLE IF NOT EXISTS
    │       └── abi/CollectibleRegistry.abi.json
    └── test/
        ├── java/com/nft/platform/...    # 67 个测试，见第 8 节
        └── resources/application-test.yml
```

分层约定：`controller` 只做参数绑定与鉴权主体获取 → `service` 承担全部业务规则与事务 → `repository` 负责数据访问 → `chain` / `ipfs` 各自封装外部依赖。**其他任何类都不允许直接引用 FISCO SDK 或发 IPFS HTTP 请求**。

---

## 2. 环境变量清单

所有密钥、密码、路径都从环境变量注入，`application.yml` 中不写死任何真实值。未设置默认值的占位在缺失时**启动即失败**：`JWT_SECRET` 由 `JwtService` 构造时校验（≥32 字节），`WALLET_MASTER_KEY` 由 `PrivateKeyCipher` 构造时校验（Base64 解码后必须 32 字节），`BOOTSTRAP_ADMIN_PASSWORD` / `BOOTSTRAP_PLATFORM_PASSWORD` 在 `BootstrapService` 执行预置账号时校验。

### 2.1 运行期变量

| 环境变量 | 必填 | 默认值 | 说明 |
| --- | --- | --- | --- |
| `SERVER_PORT` | 否 | `8080` | HTTP 端口 |
| `DB_URL` | 否 | `jdbc:mysql://127.0.0.1:3306/nft_platform?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true` | MySQL 8 连接串 |
| `DB_USERNAME` | 否 | `root` | 数据库用户名 |
| `DB_PASSWORD` | 否 | 空 | 数据库密码 |
| `DB_POOL_SIZE` | 否 | `20` | Hikari 最大连接数 |
| `JWT_SECRET` | **是** | 无 | HS256 密钥，至少 32 字节。生成：`openssl rand -base64 48` |
| `JWT_EXPIRE_MINUTES` | 否 | `720` | 登录令牌有效期（分钟） |
| `WALLET_MASTER_KEY` | **是** | 无 | AES-256-GCM 主密钥：Base64 编码的 32 字节随机数。生成：`openssl rand -base64 32`。丢失后所有托管钱包私钥无法解密，请妥善保管 |
| `BOOTSTRAP_ADMIN_USERNAME` | 否 | `admin` | 预置管理员用户名 |
| `BOOTSTRAP_ADMIN_PASSWORD` | **是** | 无 | 预置管理员密码（仅首次创建时使用） |
| `BOOTSTRAP_ADMIN_NICKNAME` | 否 | `管理员` | 预置管理员昵称 |
| `BOOTSTRAP_PLATFORM_USERNAME` | 否 | `platform` | 预置平台托管账号用户名 |
| `BOOTSTRAP_PLATFORM_PASSWORD` | **是** | 无 | 预置平台托管账号密码 |
| `BOOTSTRAP_PLATFORM_NICKNAME` | 否 | `平台托管账号` | 预置平台托管账号昵称 |
| `CHAIN_SDK_CONFIG` | 是（首次调链时校验） | 空 | FISCO BCOS SDK 的 toml 配置文件路径（参考 `config/config-example.toml`）。为空或文件不存在时，任何调链接口返回 503 `CHAIN_UNAVAILABLE`，应用本身仍可启动 |
| `CHAIN_GROUP_ID` | 否 | `group0` | 群组 ID |
| `CONTRACT_ADDRESS` | 是（首次调链时校验） | 空 | `CollectibleRegistry` 合约地址（`0x` + 40 位十六进制） |
| `IPFS_API_URL` | 否 | `http://127.0.0.1:5001` | Kubo HTTP API 地址 |
| `IPFS_CONNECT_TIMEOUT_SECONDS` | 否 | `5` | IPFS 连接超时 |
| `IPFS_REQUEST_TIMEOUT_SECONDS` | 否 | `30` | IPFS 请求超时 |
| `MINT_MAX_IMAGE_BYTES` | 否 | `5242880`（5 MB） | 铸造图片最大字节数（超出返回 400 `IMAGE_TOO_LARGE`；超过 multipart 容器上限 10 MB 时由 Spring 拒绝并返回 413 `IMAGE_TOO_LARGE`） |

预置账号说明：`BootstrapRunner`（`ApplicationRunner`，`@Order(0)`）在每次启动时幂等执行——按用户名查找，不存在则创建（ADMIN 角色 / 平台托管账号，余额 0，BCrypt 密码，托管钱包）。已存在则不改密码、不覆盖资料。

### 2.2 测试期变量（仅 `mvn test` 使用）

`src/test/resources/application-test.yml` 激活 `test` profile，覆盖数据源与测试专用密钥：

| 环境变量 | 必填 | 默认值 | 说明 |
| --- | --- | --- | --- |
| `TEST_DB_URL` | 否 | `jdbc:mysql://127.0.0.1:3306/nft_platform_test?createDatabaseIfNotExist=true&...` | 测试库（**必须是 MySQL 8**） |
| `TEST_DB_USERNAME` | 否 | `root` | 测试库用户名 |
| `TEST_DB_PASSWORD` | 否 | 空 | 测试库密码 |
| `TEST_JWT_SECRET` / `TEST_WALLET_MASTER_KEY` / `TEST_BOOTSTRAP_ADMIN_PASSWORD` / `TEST_BOOTSTRAP_PLATFORM_PASSWORD` | 否 | 文件内已有测试专用默认值 | 仅供测试 |

---

## 3. 启动方式

### 3.1 准备 MySQL 8

```sql
CREATE DATABASE nft_platform DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
-- 建议单独建账号并授予该库权限
CREATE USER 'nft'@'%' IDENTIFIED BY '你的密码';
GRANT ALL PRIVILEGES ON nft_platform.* TO 'nft'@'%';
```

表结构由 `spring.sql.init` 在启动时自动执行 `classpath:schema.sql`（`mode: always`，全部 `CREATE TABLE IF NOT EXISTS`），无需手工建表，也不使用 Hibernate 自动建表（`ddl-auto: none`）。

### 3.2 准备链 SDK 配置

```bash
cp config/config-example.toml config/config.toml
# 按实际环境填写：certPath（节点 SDK 证书目录）、peers（节点地址）、account.keyStoreDir 等
export CHAIN_SDK_CONFIG=/绝对路径/backend/config/config.toml
export CONTRACT_ADDRESS=0x...   # 任务书 01 合约部署后的地址
```

`config/config.toml`、`conf/`、`account/`、证书文件已加入 `.gitignore`，不要提交。SDK 客户端在首次真正调链时延迟初始化；`CHAIN_SDK_CONFIG` 为空/文件不存在/`CONTRACT_ADDRESS` 格式非法时，调链接口返回 503 `CHAIN_UNAVAILABLE`，不会影响账号、集市查询等不调链的接口，也不会伪造结果。

### 3.3 设置环境变量并启动

```bash
export JWT_SECRET="$(openssl rand -base64 48)"
export WALLET_MASTER_KEY="$(openssl rand -base64 32)"   # 请记录下来并妥善保存，不要每次启动重新生成
export BOOTSTRAP_ADMIN_PASSWORD='你的管理员密码'
export BOOTSTRAP_PLATFORM_PASSWORD='平台托管账号密码'
export DB_URL='jdbc:mysql://127.0.0.1:3306/nft_platform?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true'
export DB_USERNAME=nft
export DB_PASSWORD='你的密码'
export CHAIN_SDK_CONFIG="$PWD/config/config.toml"
export CONTRACT_ADDRESS=0x...
export IPFS_API_URL=http://127.0.0.1:5001

# 开发运行
mvn spring-boot:run

# 或打包后运行（需跳过测试，测试需要单独的 MySQL 测试库）
mvn -DskipTests package
java -jar target/nft-collectible-backend-1.0.0.jar
```

启动后按顺序执行两个 `ApplicationRunner`：
1. `BootstrapRunner`（`@Order(0)`）：幂等创建 `admin` / `platform` 预置账号；
2. `RecoveryRunner`（`@Order(10)`）：先扫描 `PROCESSING` 订单，按 `ownerOf` 探测结果定稿或退款；再扫描无对应 `PROCESSING` 订单的 `LOCKED` token（转赠 / 盲盒入池抢占后遗留），按锁定意图与 `ownerOf` 恢复。链不可达时只记日志、不阻断启动，未决订单保持 `PROCESSING`、归属未知的 token 保持 `LOCKED`，由下次启动继续核对。

---

## 4. 数据模型与状态机

9 张业务表与任务书一致：`users`、`series`、`tokens`、`orders`、`transfer_records`、`notifications`、`creator_applications`、`blind_boxes`、`blind_box_items`；另增 1 张对账辅助表 `token_lock_intents`（记录 LOCKED token 的锁定来源/目标，不改变 9 张业务表结构）。金额列全部为 `BIGINT` 且单位为**分**（`*_cents`），Java 侧使用 `long`。

补充说明（任务书未细化但实现需要）：
- `tokens.status` 额外有 `LOCKED`：表示藏品已被一次“先抢占、再调链、后定稿/回滚”的操作占用。来源有三类：① 购买事务内 `ON_SALE` / `LISTED` → `LOCKED`（同时 `version + 1`），对应一笔 `PROCESSING` 订单；② 转赠抢占 `OWNED` → `LOCKED`；③ 盲盒入池抢占 `ON_SALE` → `LOCKED`。②③ 在同一短事务内写入 `token_lock_intents`（动作、发送方、目标/盲盒与稀有度），定稿或回滚后删除；进程崩溃遗留的 `LOCKED` 由启动对账按意图 + 链上 `ownerOf` 恢复（见 5.7）。
- `tokens.token_id` 在铸造成功回填前为 `NULL`；`MINTING` / `FAILED` 且无 `token_id` 的行永远不可售。
- 所有 `tx_hash` 允许为空的情况只有一种：链上调用结果未知，但随后 `ownerOf` 探测确认链上归属已经完成变更（见 6.6）。此时写入真实状态与流转记录，但 `tx_hash` / `block_number` 留 `NULL`，**不编造哈希**。

主要状态流转：

| 对象 | 流转 |
| --- | --- |
| `series.review_status` | `MINTING` → `PENDING`（全部份数铸造成功）→ `APPROVED` / `REJECTED`（管理员审核）；`MINTING` → `FAILED`（任一份失败） |
| `token.status` | `MINTING` → `PENDING_REVIEW`（该份铸造成功）或 `FAILED`；`PENDING_REVIEW` → `ON_SALE`（审核通过）/ `REJECTED`（驳回）；`ON_SALE` → `LOCKED` → `OWNED` / 回滚 `ON_SALE`（购买）；`OWNED` → `LISTED`（挂牌）→ `OWNED`（下架）或 `LOCKED` → `OWNED`（转售成功）/ 回滚 `LISTED`（原价）；`OWNED` → `LOCKED` → `OWNED`（转赠成功，owner 变接收方）/ 回滚 `OWNED`（转赠失败，owner 不变）；`ON_SALE` → `LOCKED`（盲盒入池抢占）→ `IN_BLIND_BOX`（入池成功，owner=platform）/ 回滚 `ON_SALE`（入池失败）；`IN_BLIND_BOX` → `OWNED`（被抽中） |
| `orders.status` | `PROCESSING` → `COMPLETED`（链上成功并分账入账）/ `FAILED`（链上拒绝或链不可达且探测为未转移，已退款解锁） |
| `blind_boxes.status` | `DRAFT` → `ACTIVE`（激活，要求池内 ≥1 件 `AVAILABLE`）→ `ENDED`（最后一件被抽走自动结束） |
| `blind_box_items.status` | `AVAILABLE` → `DRAWN`（被抽中定稿）；抽取失败补偿时恢复 `AVAILABLE` |
| `users.creator_status` | `NONE` → `PENDING` → `APPROVED` / `REJECTED`；`REJECTED` 可重新申请 |
| `users.kyc_status` | `NONE` → `PENDING` → `APPROVED` / `REJECTED`；`REJECTED` 可重新提交 |
| `creator_applications.status` | `PENDING` → `APPROVED` / `REJECTED` |

---

## 5. 业务规则摘要

### 5.1 分账（`SettlementCalculator`，整数分运算，向下取整）

- 一口价（`PRIMARY`）与盲盒（`BLIND_BOX`）：平台费 = `amount * 5 / 100`，创作者 = `amount - 平台费`，`royalty = 0`，`sellerIncome = creator`（一口价场景卖家就是创作者；盲盒场景卖家是平台，平台把 95% 作为创作者收入，剩余平台费 5% 归平台）。
- 转售（`RESALE`）：平台费 = `amount * 5 / 100`；版税 = `amount * royaltyPercent / 100`；卖家所得 = `amount - 平台费 - 版税`。全部向下取整，零头留给卖家（`sellerIncome` 为减出来的余额），因此三份之和恒等于 `amount`。
- 卖家即创作者（seller == creator）时：版税与卖家所得合并计入创作者，`royaltyCents` 字段仍如实记录版税金额，`creatorIncome = sellerIncome + royalty`；平台费不变。
- `orders` 表 `amount = fee + royalty + sellerIncome` 恒成立；`creator_sales` 中 `creatorIncome` 为创作者实得（一口价为 `sellerIncome`，转售为 `sellerIncome + royalty`）。

### 5.2 铸造（`MintService`）

仅 `creator_status = APPROVED` 可调用，顺序写死：

1. 校验参数（名称/分类/描述/价格 > 0 / 发行量 1–10 / 版税 0–20）与图片（非空、大小 ≤ `MINT_MAX_IMAGE_BYTES`、按文件头魔数识别 PNG / JPEG / GIF / WEBP，不信任客户端 Content-Type）；
2. 图片字节 → IPFS `add?pin=true` → `imageCid`；
3. 生成元数据 JSON（`name`、`description`、`imageCid`、`image`=`ipfs://<imageCid>`、`creator`（用户名/昵称/链上地址）、`category`、`editionCount`、`royaltyPercent`、`createdAt`）→ IPFS `add?pin=true` → `metadataCid`；
4. 对元数据 JSON 原始字节计算 SHA-256 → 32 字节 `metadataHash`（库中同时保存 0x 十六进制文本）；
5. 单事务落库：`series`（`MINTING`）+ 按发行量预建 `tokens` 行（`MINTING`，`owner_id = 创作者`）；事务提交后才开始上链，避免长时间持有数据库事务；
6. 逐份用创作者托管私钥调用 `mint(bytes32 metadataHash, string cid)`，成功一份即回填该份 `token_id`（从回执 `Minted` 事件 topic1 解析）并写一条 `MINT` 流转记录；
7. 全部成功：`series` → `PENDING`，所有 `tokens` → `PENDING_REVIEW`（此时仍不可买），通知创作者；
8. 任意一份失败（链拒绝或链不可用）：`series` → `FAILED`，**全部** `tokens` 行改为 `FAILED`；其中已成功铸造的份保留 `token_id` 与 `MINT` 流转记录（不删除、不回滚链上已发生的铸造），但整条系列与所有份均不可购买、不可赠送、不可挂牌、不可入池。接口返回 502 `MINT_FAILED`（链上明确拒绝）或 503 `MINT_FAILED`（链不可用），错误信息包含失败的是第几份（如 `第 2/3 份`）与已成功铸造数量，并给创作者发失败通知，不存在假成功。
9. 元数据 JSON 原文不会落库（仅存 CID 与哈希），首次 IPFS 步骤失败时数据库无任何残留。

### 5.3 审核（`ReviewService` / `AdminService`）

- 创作者申请：`POST /api/admin/creator-applications` 通过 → `creator_status = APPROVED`、申请单 `APPROVED`；驳回 → `REJECTED`，均可重新申请；通知申请人。
- 实名：`POST /api/admin/kyc` 通过 → `kyc_status = APPROVED`；驳回 → `REJECTED`，可重新提交；通知申请人。
- 藏品：`POST /api/admin/series/review` 通过 → `series = APPROVED`，其下 `PENDING_REVIEW` 的 tokens 全部 `ON_SALE`；驳回 → `series = REJECTED`，tokens 全部 `REJECTED`（不可购买、不可转赠、不可挂牌、不可入池）；仅 `PENDING` 状态可审，重复审核返回 409 `SERIES_NOT_PENDING`；通知创作者。

### 5.4 购买（`PurchaseService`，一口价与转售共用）

1. 同步校验：登录、账号未禁用（`ACCOUNT_DISABLED` 403）、实名已通过（`KYC_REQUIRED` 403）、幂等键非空且未使用过（`DUPLICATE_IDEMPOTENCY_KEY` 409）、token 存在且状态为 `ON_SALE`（一口价）或 `LISTED`（转售）（否则 409 `TOKEN_NOT_ON_SALE`）、买家不是当前持有者（`CANNOT_BUY_OWN_TOKEN` 409）、余额足够（`INSUFFICIENT_BALANCE` 400）。
2. 事务 A（`REQUIRES_NEW`，提交后才调链）：按 `(id, version, 期望状态)` 条件更新抢占 token → `LOCKED`；条件不满足说明已被并发买走，返回 409 `TOKEN_ALREADY_SOLD`；条件扣减买家余额 `balance -= amount`（`balance_cents >= amount` 才更新，否则 `INSUFFICIENT_BALANCE`）；插入 `PROCESSING` 订单（唯一索引 `idempotency_key` 兜底并发重复提交）。
3. 用卖家托管私钥解密后调用 `ChainService.transfer(tokenId, 买家链上地址)`。**私钥只在内存中使用，不落日志**。若此时取不到卖家私钥（卖家记录缺失或解密失败），尚未发出任何链上交易，直接走补偿：退款、解锁、订单 `FAILED`，返回 502 `SELLER_SIGNING_KEY_UNAVAILABLE`。
4. 链上成功 → 事务 B 定稿：平台/创作者/卖家入账（`users.balance_cents +=`）；token 条件更新（`LOCKED` 且 owner 仍为卖家 → `OWNED`、owner=买家、清空 `resale_price_cents`、`version + 1`）；订单 → `COMPLETED`，写入真实 `tx_hash` 与 `block_number`；写流转记录（`PRIMARY` 或 `RESALE`）；给买卖双方及创作者（版税到账时）发通知。事务 B 具备幂等性（订单已是 `COMPLETED` 时直接返回原结果），可被恢复任务安全重入。
5. 链上明确拒绝（`ChainRevertException`）→ 补偿事务：退回买家冻结金额、token 恢复原状态（`ON_SALE` 或原挂牌价 `LISTED`）、订单 `FAILED`（`tx_hash` 为空）；返回 409 `CHAIN_TRANSFER_REJECTED`。
6. 链不可用/超时（`ChainUnavailableException`，结果未知）→ **不重发**，先调用 `ownerOf(tokenId)` 探测：
   - 链上 owner 已是买家 → 视为成功，走第 4 步定稿（`tx_hash` / `block_number` 为空，因为回执未知，绝不伪造）；
   - 链上 owner 仍是卖家 → 退款、解锁/恢复原状态、订单 `FAILED`，返回 503 `CHAIN_UNAVAILABLE`；
   - 探测也失败或 owner 既不是买家也不是卖家 → 保持 `PROCESSING`、余额保持冻结、token 保持 `LOCKED`，返回 503 `CHAIN_STATUS_UNKNOWN`，等待 `RecoveryRunner` 或下次启动核对。

### 5.5 转赠与挂牌（`TokenService`）

- 转赠（并发安全）：先校验当前持有者、状态为 `OWNED`（`LISTED` / `IN_BLIND_BOX` 返回 409 `TOKEN_NOT_GIFTABLE`，不发起任何链上调用；接收方须存在、未禁用、不能是自己），并解密发送方私钥。随后**先在短事务内条件更新抢占** `OWNED` → `LOCKED`（条件：`id + version + 状态=OWNED + owner=发送方`），同一事务写入 `token_lock_intents`（`GIFT`、发送方、接收方）；抢占失败（例如被并发挂牌/下架/购买抢先）返回 409 `TOKEN_STATE_CHANGED`，不调链、不改归属。抢占成功后在数据库事务外调用 `transfer(tokenId, 接收方地址)`（发送方私钥签名）：链上成功或链不可用但探测到 `ownerOf` 已是接收方 → 事务内定稿 `LOCKED` → `OWNED` 且 owner=接收方、清空挂牌价、写 `GIFT` 流转记录与双方通知、删除锁定意图（探测确认成功时 `tx_hash` / `block_number` 留空，不伪造）；链上拒绝（409 `CHAIN_TRANSFER_REJECTED`）或链不可用且探测仍为发送方（503 `CHAIN_UNAVAILABLE`）→ 恢复 `OWNED`（owner 仍为发送方）并删除锁定意图；链不可用且探测也失败或归属未知 → 保持 `LOCKED` 并返回 503 `CHAIN_STATUS_UNKNOWN`，等待启动对账按链上 `ownerOf` 恢复。
- 挂牌：仅 `OWNED` 可挂（`TOKEN_NOT_LISTABLE` 409），价格 > 0；条件更新 `(id, version, OWNED, owner)` → `LISTED`、写 `resale_price_cents`。与转赠抢占互斥，同一份藏品并发“转赠 + 挂牌”只有一方成功。
- 下架：仅 `LISTED` 可下架（`TOKEN_NOT_LISTED` 409），条件更新回 `OWNED` 并清空挂牌价。

### 5.6 盲盒（`BlindBoxService`）

- 管理员建活动（`DRAFT`）→ 选 `ON_SALE` 的 token 并标稀有度（`COMMON` / `RARE` / `HIDDEN`）入池：先整批预校验（存在、`ON_SALE`、未入池、系列已审核、创作者私钥可解密，不做链上动作），然后**逐件独立处理**：① 每件先在短事务内条件更新抢占 `ON_SALE` → `LOCKED`（条件：`id + version + 状态=ON_SALE + owner=创作者`），同一事务写入 `token_lock_intents`（`BOX_IN`、创作者、平台账号、盒 id、稀有度）；抢占失败说明已被并发购买/入池，不调链。② 抢占成功后**在数据库事务外**用该 token 创作者私钥调用 `transfer(tokenId, platform 链上地址)` 转给平台托管。③ 链上成功后该件在独立事务里落库：写 `blind_box_items`（`AVAILABLE`）、token `LOCKED` → `IN_BLIND_BOX`（owner=platform）、写 `BLIND_BOX_IN` 流转记录、删除锁定意图。后续件失败**不回滚已成功件**：活动保持 `DRAFT`，已入池件保留且可继续入池或直接激活；接口返回 409/502/503 `BLIND_BOX_ADD_ITEMS_FAILED`（抢占失败 409、链上拒绝 502、链不可用/结果未知 503），错误信息逐条列出失败件（第几件、`tokenId`、原因）与已成功件（`tokenId`、真实 `txHash`）。链上拒绝或链不可用且探测 `ownerOf` 仍为创作者：该件恢复 `ON_SALE` 并删除锁定意图；链不可用且探测已转给 platform：按成功落库（`tx_hash` 留空，不伪造）；探测失败或归属未知：保持 `LOCKED` 并保留锁定意图，报错等待启动对账恢复。
- 激活：仅 `DRAFT` 且池内至少 1 件 `AVAILABLE` 才可激活（`BOX_EMPTY` 409）；激活后公开可见。`DRAFT` 活动对普通用户不可见（详情 404、列表不展示）。
- 抽取：校验实名（`KYC_REQUIRED` 403）、余额（`INSUFFICIENT_BALANCE` 400）、活动 `ACTIVE`（`BOX_NOT_ACTIVE` / `BOX_ENDED` / `BOX_SOLD_OUT`，后两者 409）、幂等键唯一。事务内对奖池 `AVAILABLE` 行加悲观写锁（`PESSIMISTIC_WRITE`）串行化同一活动的并发抽取，随机选一件并条件更新 `(id, version, AVAILABLE)` → `DRAWN` 并记录 `drawn_by`、`drawn_at`；扣减买家余额、建 `PROCESSING` 订单（`BLIND_BOX`，卖家为 platform）；token 此时保持 `IN_BLIND_BOX`（仍在平台托管）。若事务内发现已无 `AVAILABLE` 奖品，则把 `ACTIVE` 活动标为 `ENDED` 并返回 409 `BOX_SOLD_OUT`。锁 + 条件更新保证两人并发抽不到同一件。
- 定稿：解密 platform 私钥并调用 `transfer(tokenId, 买家地址)`；成功后事务内分账（平台费 5%、创作者 95%，卖家 platform）、token `IN_BLIND_BOX` → `OWNED`（owner=买家）、奖品 `DRAWN`、订单 `COMPLETED`、写 `BLIND_BOX_DRAW` 记录、通知买家与创作者；若抽完后活动已无 `AVAILABLE` 奖品则自动 `ENDED`，否则保持 `ACTIVE`。
- 失败补偿：**私钥解密失败**、链拒绝、或链不可用且探测 `ownerOf` 仍为 platform → 走同一补偿：退回买家冻结金额、奖品恢复 `AVAILABLE`（清 `drawn_by` / `drawn_at`）、token 仍为 `IN_BLIND_BOX`（owner=platform）、订单 `FAILED`、通知买家；**补偿不修改活动状态**（活动保持原状态；不会出现“恢复 `ACTIVE`”的逻辑，若活动此前已被后续抽取尝试标为 `ENDED` 则保持 `ENDED`）。私钥解密失败返回 502 `PLATFORM_SIGNING_KEY_UNAVAILABLE`，链拒绝返回 409 `CHAIN_TRANSFER_REJECTED`，链不可用且探测仍为 platform 返回 503 `CHAIN_UNAVAILABLE`。若探测 `ownerOf` 已是买家 → 按成功定稿，`tx_hash` 留空；探测失败/未知 → 保持 `PROCESSING` 与奖品 `DRAWN`，后续由恢复任务处理。

### 5.7 崩溃恢复（`RecoveryService` + `RecoveryRunner`）

启动时（以及测试/手动调用 `recoverProcessingOrders()` 时）分两部分执行，**绝不重发 `transfer`**：

**一、PROCESSING 订单**：按 id 升序扫描所有 `PROCESSING` 订单，对每笔订单调用 `ownerOf(tokenId)` 探测：

| 探测结果 | 处理 |
| --- | --- |
| owner == 买家 | 补走定稿：入账（按订单类型与已冻结金额）、token → `OWNED`、奖品 `DRAWN`、订单 `COMPLETED`（`tx_hash` 保持为空；若订单已有 `tx_hash` 则保留）、写流转记录与通知；重复调用幂等 |
| owner == 卖家（平台） | 补偿：退回买家冻结金额、token 恢复原状态（`PRIMARY` → `ON_SALE`；`RESALE` → `LISTED` 且保留原挂牌价；`BLIND_BOX` → token 保持 `IN_BLIND_BOX`、奖品恢复 `AVAILABLE`）、订单 `FAILED`；活动状态不变；之后买家可重新下单 |
| 探测异常（链不可用 / 合约拒绝 / 未知） | 不改任何数据，订单保持 `PROCESSING`，下次启动继续核对 |

**二、无对应 `PROCESSING` 订单的 `LOCKED` token**（转赠 / 盲盒入池抢占后进程崩溃遗留）：逐份查 `token_lock_intents` 与链上 `ownerOf`：
- 转赠（`GIFT` 意图；无意图的遗留 LOCKED 也按转赠语义兜底）：链上 owner 仍是发送方 → 恢复 `OWNED`（owner=发送方）；链上 owner 已是接收方（或链上地址对应的已知用户）→ 定稿 `OWNED`（owner=接收方）并补写 `GIFT` 流转记录与通知（`tx_hash` / `block_number` 留空，不伪造）；
- 盲盒入池（`BOX_IN` 意图）：链上 owner 仍是创作者 → 恢复 `ON_SALE`；链上 owner 已是 platform → 定稿 `IN_BLIND_BOX`（owner=platform）、补写 `blind_box_items(AVAILABLE)` 与 `BLIND_BOX_IN` 流转记录（`tx_hash` 留空，不伪造）；
- 链不可达 / `ownerOf` 为空 / 归属既不是发送方也不是已知接收方 → 保持 `LOCKED` 并保留锁定意图，记录错误日志，等待下次启动再核对，**不乱改**。
- 仍对应 `PROCESSING` 订单的 `LOCKED` token 跳过，由第一部分订单恢复处理。

### 5.8 托管钱包与密钥（`WalletGenerator` / `PrivateKeyCipher` / `WalletService`）

- 注册时用 BouncyCastle 在 secp256k1 上生成密钥对；地址 = `Keccak-256(64 字节未压缩公钥 X‖Y)` 的后 20 字节，小写 `0x` + 40 位十六进制；私钥为 64 位十六进制。
- 私钥用 `WALLET_MASTER_KEY` 派生的 AES-256 密钥以 `AES/GCM/NoPadding` 加密，每次加密随机 12 字节 IV，落库格式为 `v1:Base64(IV):Base64(密文)`（密文为 AES-GCM 输出，末尾含 128 位认证 Tag）。主密钥非 Base64 或解码后不是 32 字节时，启动即失败。
- 所有合约写操作均以“该用户自己的私钥”构造 `CryptoKeyPair` 签名，`msg.sender` 即本人；盲盒入池用创作者私钥、抽取用 platform 私钥。
- 任何日志、接口响应、异常信息都不包含私钥、密文或密码哈希（`UserView` 字段白名单）。`application.yml` 把 `org.fisco.bcos.sdk` 日志级别固定为 `WARN`，避免 SDK DEBUG 日志输出签名交易细节。

### 5.9 认证与权限

- 注册：用户名 `^[A-Za-z0-9_]{3,20}$` 唯一、密码 6–64 位（BCrypt）、昵称 ≤30 字符；赠送注册奖励 **1,000,000 分**；自动生成托管钱包；返回 JWT 与用户视图（201）。
- 登录：失败统一 401 `INVALID_CREDENTIALS`（不区分用户不存在与密码错误）；禁用账号 403 `ACCOUNT_DISABLED`（密码错误时仍返回 401，不泄露账号状态）。
- JWT：HS256，`Authorization: Bearer <token>`；过滤器每次请求都回查数据库用户，账号被禁用后已签发令牌立即失效（403 `ACCOUNT_DISABLED`）。
- 角色：`/api/admin/**` 仅 `ROLE_ADMIN`（其他登录用户 403 `FORBIDDEN`，未登录 401 `UNAUTHENTICATED`）；管理员账号不可被禁用（`CANNOT_DISABLE_ADMIN` 409）；铸造仅 `creator_status = APPROVED`（`CREATOR_NOT_APPROVED` 403）；购买、抽盲盒须 `kyc_status = APPROVED`；禁用用户不可登录、不可交易。
- 公开接口（无需登录）：`POST /api/auth/register`、`POST /api/auth/login`、`GET /api/market/**`、`GET /api/blind-boxes/**`、`GET /api/chain/status`。

---

## 6. REST API 清单

统一响应为 JSON；除特别注明外，成功状态码 200（创建类为 201）。列表分页结构为 `PageResponse`：`{ content, page, size, totalElements, totalPages }`。

### 6.1 账号

| 方法 | 路径 | 权限 | 请求体 / 参数 | 成功响应 |
| --- | --- | --- | --- | --- |
| POST | `/api/auth/register` | 公开 | `{ username, password, nickname }` | 201 `{ token, user: UserView }` |
| POST | `/api/auth/login` | 公开 | `{ username, password }` | `{ token, user: UserView }` |
| GET | `/api/me` | 登录 | — | `UserView` |
| POST | `/api/me/kyc` | 登录 | `{ realName }` | `UserView`（`kycStatus=PENDING`） |
| GET | `/api/me/notifications` | 登录 | — | `NotificationView[]`（`{ id, title, content, read, createdAt }`，新的在前） |
| POST | `/api/me/notifications/read-all` | 登录 | — | `{ updated: n }` |

`UserView`：`{ id, username, nickname, role, creatorStatus, kycStatus, kycName, balanceCents, chainAddress, disabled, createdAt }`（不含任何密码或私钥字段）。

### 6.2 集市（公开）

| 方法 | 路径 | 参数 | 响应 |
| --- | --- | --- | --- |
| GET | `/api/market/series` | `keyword`（名称/分类/描述模糊）、`category`、`sort`=`newest`(默认)/`price_asc`/`price_desc`、`page`(默认 0)、`size`(默认 12，上限 100) | `PageResponse<SeriesSummary>`，仅展示已审核通过（`APPROVED`）的系列 |
| GET | `/api/market/series/{id}` | — | `SeriesDetail`：系列信息、创作者简介、`remainingCount`（可售/在售份数）、`tokens[]`、`chain`（合约地址、`totalSupply`、每份的 `tokenId`/链上 `owner`/`exists`/`mintedAt`）、`transferHistory[]`。链不可用 503、数据与链不一致 409 |
| GET | `/api/market/tokens/{tokenId}` | 路径为**链上 tokenId** | `TokenDetail`：系列与元数据信息、当前持有者、`chainOwner`（以链上 `ownerOf` 为准）、流转历史。链上不存在 404 `TOKEN_NOT_ON_CHAIN`，链上 owner 与库中不一致 409 `CHAIN_OWNER_MISMATCH`，链不可用 503 |

### 6.3 我的（登录）

| 方法 | 路径 | 请求体 | 响应 |
| --- | --- | --- | --- |
| GET | `/api/my/tokens` | — | `MyTokenView[]`（当前持有 `OWNED` / 挂牌中 `LISTED` 的藏品，`id` 为数据库主键，另含 `tokenId`） |
| GET | `/api/my/orders` | `page`、`size`（默认 20） | `PageResponse<OrderView>`（我作为买家或卖家的订单，含盲盒订单；按订单 id 倒序） |
| POST | `/api/my/tokens/{id}/gift` | `{ toUsername }` | `GiftResponse`：`{ id, tokenId, fromUsername, toUsername, recordType: "GIFT", txHash, blockNumber, status }` |
| POST | `/api/my/tokens/{id}/list` | `{ priceCents }`（> 0） | `MyTokenView`（状态 `LISTED`） |
| POST | `/api/my/tokens/{id}/unlist` | — | `MyTokenView`（状态 `OWNED`） |
| POST | `/api/orders/purchase` | `{ tokenId, idempotencyKey }`（`tokenId` 为链上编号，幂等键 ≤80 字符、全局唯一） | `PurchaseResult`：`{ orderId, status: "COMPLETED", orderType, tokenId, amountCents, feeCents, royaltyCents, sellerIncomeCents, txHash, blockNumber, ... }` |

路径中的 `{id}` 为数据库 token 主键（即 `/api/my/tokens` 返回的 `id`）；`/api/orders/purchase` 与 `/api/market/tokens/{tokenId}` 使用链上 `tokenId`。

### 6.4 创作者（登录）

| 方法 | 路径 | 请求 | 响应 |
| --- | --- | --- | --- |
| POST | `/api/creator/apply` | `{ reason }`（≤500 字） | 201 `ApplicationView`；已有待审申请 409 `CREATOR_APPLICATION_PENDING`，已是创作者 409 `ALREADY_CREATOR` |
| POST | `/api/creator/mint` | `multipart/form-data`：`image`（文件，必填）、`name`、`category`、`description`、`priceCents`、`editionCount`（1–10）、`royaltyPercent`（0–20） | 201 `CreatorSeriesView`：系列字段、`metadataCid`、`metadataHash`、`reviewStatus`（成功为 `PENDING`）、`tokens[]`（已回填 `tokenId`）。未审核创作者 403 `CREATOR_NOT_APPROVED`，非图片 400 `INVALID_IMAGE_TYPE`，图片超过 `MINT_MAX_IMAGE_BYTES` 返回 400 `IMAGE_TOO_LARGE`（超过容器 10MB 上限返回 413 `IMAGE_TOO_LARGE`），铸造失败 502 `MINT_FAILED`（链拒绝）/ 503 `MINT_FAILED`（链不可用） |
| GET | `/api/creator/series` | — | `CreatorSeriesView[]`（我创建的系列） |
| GET | `/api/creator/sales` | — | `{ totalIncomeCents, sales: CreatorSaleView[] }`（已成交订单的创作者收入明细，`creatorIncomeCents` = 一口价卖家所得 或 转售卖家所得+版税；盲盒为 95% 所得） |

### 6.5 盲盒

| 方法 | 路径 | 权限 | 请求 | 响应 |
| --- | --- | --- | --- | --- |
| GET | `/api/blind-boxes` | 公开 | — | `BoxView[]`，仅 `ACTIVE` / `ENDED`（`DRAFT` 不展示） |
| GET | `/api/blind-boxes/{id}` | 公开 | — | `BoxDetailView`：`{ id, name, priceCents, status, totalItems, remainingItems, pool: [{ rarity, total, remaining }], items: [{ tokenId, rarity, status }], createdAt }`，`DRAFT` 返回 404 |
| POST | `/api/blind-boxes/{id}/draw` | 登录且实名 | 可选 `{ idempotencyKey }`（≤80 字符） | `DrawResponse`：`{ orderId, boxId, tokenId, seriesId, seriesName, imageCid, rarity, amountCents, feeCents, royaltyCents, sellerIncomeCents, status, txHash, blockNumber, remainingItems, boxStatus }` |

### 6.6 管理员（仅 `ROLE_ADMIN`）

| 方法 | 路径 | 参数 / 请求体 | 响应 |
| --- | --- | --- | --- |
| GET | `/api/admin/creator-applications` | `status`（可选 `PENDING`/`APPROVED`/`REJECTED`） | `ApplicationView[]` |
| POST | `/api/admin/creator-applications` | `{ applicationId, approved, reason? }` | `ApplicationView` |
| GET | `/api/admin/kyc` | `status`（可选 `NONE`/`PENDING`/`APPROVED`/`REJECTED`） | `UserView[]` |
| POST | `/api/admin/kyc` | `{ userId, approved, reason? }` | `UserView` |
| GET | `/api/admin/series/review` | `status`（可选，默认返回全部） | `CreatorSeriesView[]` |
| POST | `/api/admin/series/review` | `{ seriesId, approved, reason? }` | `CreatorSeriesView` |
| GET | `/api/admin/users` | `keyword`、`page`、`size` | `PageResponse<UserView>` |
| POST | `/api/admin/users/{id}/disable` | 可选 `{ disabled: true/false }`，缺省 `true`（重新启用传 `false`） | `UserView`；禁用管理员 409 `CANNOT_DISABLE_ADMIN`，禁用 platform 平台托管账号 409 `CANNOT_DISABLE_PLATFORM`，禁用自己 409 `CANNOT_DISABLE_SELF` |
| GET | `/api/admin/orders` | `status`、`type`（`PRIMARY`/`RESALE`/`BLIND_BOX`）、`page`、`size` | `PageResponse<OrderView>` |
| GET | `/api/admin/stats` | — | `StatsView`：用户数、创作者/实名待审数、系列与藏品各状态数量、订单总数/各状态/各类型数量、成交额 `completedVolumeCents`、平台费 `completedFeeCents`、版税 `completedRoyaltyCents`、卖家所得 `completedSellerIncomeCents`、盲盒活动数 |
| POST | `/api/admin/blind-boxes` | `{ name, priceCents }`（> 0） | 201 `BoxView`（`DRAFT`） |
| POST | `/api/admin/blind-boxes/{id}/items` | `{ items: [{ tokenId, rarity }] }`（1–50 件，`rarity` ∈ `COMMON`/`RARE`/`HIDDEN`；`tokenId` 为链上编号） | `BoxDetailView`；非 `DRAFT` 409 `BOX_NOT_DRAFT`；预校验已入池/非在售 409 `TOKEN_NOT_ON_SALE` / `TOKEN_ALREADY_IN_BOX`；逐件抢占成功后调链，部分失败不回滚已成功件：抢占失败 409、链上拒绝 502、链不可用/结果未知 503 `BLIND_BOX_ADD_ITEMS_FAILED`（错误信息列出失败件与已成功件；活动保持 `DRAFT` 可继续入池） |
| POST | `/api/admin/blind-boxes/{id}/activate` | — | `BoxDetailView`（`ACTIVE`）；空池 409 `BOX_EMPTY` |

### 6.7 链状态（公开）

| 方法 | 路径 | 响应 |
| --- | --- | --- |
| GET | `/api/chain/status` | `{ blockNumber, nodeCount, contractAddress, totalSupply, groupId }`；任一链调用失败返回 503 `CHAIN_UNAVAILABLE` |

---

## 7. 统一错误格式与错误码

所有 4xx / 5xx（包括 Spring Security 过滤器链抛出的 401 / 403）都返回同一结构：

```json
{
  "code": "TOKEN_ALREADY_SOLD",
  "message": "该藏品已被其他买家抢先买走",
  "path": "/api/orders/purchase",
  "timestamp": "2026-01-01T08:00:00Z"
}
```

| HTTP | 典型 `code` |
| --- | --- |
| 400 | `VALIDATION_ERROR`（参数校验失败、参数缺失或格式错误）、`INSUFFICIENT_BALANCE`、`CANNOT_GIFT_TO_SELF`、`IMAGE_REQUIRED`、`IMAGE_READ_FAILED`、`INVALID_IMAGE_TYPE`、`IMAGE_TOO_LARGE`（超过 `MINT_MAX_IMAGE_BYTES` 时） |
| 401 | `UNAUTHENTICATED`、`INVALID_CREDENTIALS` |
| 403 | `FORBIDDEN`、`ACCOUNT_DISABLED`、`KYC_REQUIRED`、`CREATOR_NOT_APPROVED`、`NOT_TOKEN_OWNER` |
| 404 | `TOKEN_NOT_FOUND`、`SERIES_NOT_FOUND`、`USER_NOT_FOUND`、`RECIPIENT_NOT_FOUND`、`BOX_NOT_FOUND`、`APPLICATION_NOT_FOUND`、`TOKEN_NOT_ON_CHAIN`、`NOT_FOUND`（接口不存在） |
| 405 | `METHOD_NOT_ALLOWED` |
| 409 | `USERNAME_TAKEN`、`DUPLICATE_IDEMPOTENCY_KEY`、`TOKEN_ALREADY_SOLD`、`TOKEN_NOT_ON_SALE`、`TOKEN_NOT_LISTED`、`TOKEN_NOT_LISTABLE`、`TOKEN_NOT_GIFTABLE`、`TOKEN_ALREADY_IN_BOX`、`TOKEN_STATE_CHANGED`、`TOKEN_NOT_PRICED`、`SERIES_TOKEN_STATE_INVALID`、`TOKEN_NOT_ON_CHAIN`（对未上链 token 转赠/挂牌）、`CANNOT_BUY_OWN_TOKEN`、`CANNOT_DISABLE_ADMIN`、`CANNOT_DISABLE_PLATFORM`、`CANNOT_DISABLE_SELF`、`KYC_PENDING`、`KYC_ALREADY_APPROVED`、`KYC_NOT_PENDING`、`CREATOR_APPLICATION_PENDING`、`ALREADY_CREATOR`、`APPLICATION_NOT_PENDING`、`APPLICANT_STATE_INVALID`、`SERIES_NOT_PENDING`、`SERIES_NOT_APPROVED`、`BOX_NOT_DRAFT`、`BOX_EMPTY`、`BOX_NOT_ACTIVE`、`BOX_ENDED`、`BOX_SOLD_OUT`、`CHAIN_OWNER_MISMATCH`、`CHAIN_TRANSFER_REJECTED`、`RECIPIENT_DISABLED`、`BLIND_BOX_ADD_ITEMS_FAILED`（部分失败/抢占失败）、`DATA_CONFLICT` |
| 413 | `IMAGE_TOO_LARGE`（超过 multipart 10 MB 容器上限） |
| 502 | `CHAIN_REVERTED`（只读调用被合约拒绝）、`MINT_FAILED`（链上拒绝）、`BLIND_BOX_ADD_ITEMS_FAILED`（链上拒绝）、`SELLER_SIGNING_KEY_UNAVAILABLE`、`SENDER_SIGNING_KEY_UNAVAILABLE`、`CREATOR_SIGNING_KEY_UNAVAILABLE`、`PLATFORM_SIGNING_KEY_UNAVAILABLE` |
| 503 | `CHAIN_UNAVAILABLE`、`CHAIN_STATUS_UNKNOWN`、`IPFS_UNAVAILABLE`、`MINT_FAILED`（链不可用）、`BLIND_BOX_ADD_ITEMS_FAILED`（链不可用） |
| 500 | `INTERNAL_ERROR`（不返回堆栈与内部细节） |

---

## 8. 测试与实测状态

### 8.1 如何运行

测试需要**真实 MySQL 8**（不允许 H2），会在 `TEST_DB_URL` 指向的库中真实建表并执行 JPA/事务/悲观锁；每个测试前清空业务表并恢复预置账号。`ChainService` 与 `IpfsService` 在测试中由 `@MockitoBean` 替换（其行为在 `AbstractIntegrationTest` 中统一打桩：IPFS 返回递增的 `bafybeig...` CID，`mint` 返回递增 `tokenId`，`transfer` 返回 66 位 `0x...` 交易哈希）。

```bash
export TEST_DB_URL='jdbc:mysql://127.0.0.1:3306/nft_platform_test?createDatabaseIfNotExist=true&useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true'
export TEST_DB_USERNAME=root
export TEST_DB_PASSWORD='你的测试库密码'
mvn test
```

### 8.2 本次实际运行结果

在本机使用便携版 **MySQL 8.0.40**（独立实例，端口 13306，库 `nft_platform_test`）+ Temurin JDK 17 执行 `mvn test`（修复 H1/H2/M1/L1/L5 后的最新全量结果）：

```
Tests run: 67, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

| 测试类 | 用例数 | 覆盖内容 |
| --- | --- | --- |
| `service/SettlementCalculatorTest` | 11 | 三份之和恒等于成交额（1–3000 分 × 版税 0–20% 穷举）、向下取整零头归卖家/创作者、转售卖家=创作者合并版税、盲盒与一口价一致、非法入参 |
| `security/PrivateKeyCipherTest` | 4 | 私钥加解密往返、`v1:` 格式、IV 随机不重复、错误主密钥/篡改密文失败、非法主密钥快速失败 |
| `security/WalletGeneratorTest` | 2 | 地址 `0x`+40 位小写十六进制、私钥 64 位十六进制、多次生成不重复 |
| `service/MintReviewIntegrationTest` | 8 | 发行 3 份得到 3 个 tokenId、IPFS 调用顺序与元数据字段/SHA-256、审核前不可买、通过后可买并分账、驳回后不可买不可赠不可挂、未审核创作者被拒、申请被拒后可重新申请、第 2 份铸造失败时保留已铸记录并整体 `FAILED`、IPFS 失败无残留、非法图片/参数、集市详情以链上为准（`totalSupply`、`ownerOf` 不一致 409、不存在 404、链不可用 503） |
| `service/PurchaseFlowIntegrationTest` | 13 | 余额不足/未实名/买自己/禁用/重复幂等键/不存在均不扣款；一口价与转售（含版税）分账与余额、订单、流转记录、通知、创作者收入；两人并发抢同一份仅一人成功；链上拒绝退款解锁；链不可用分三种探测结果（已转定稿且 `tx_hash` 为空 / 仍是卖家退款 503 / 未知保持 `PROCESSING`）；恢复任务定稿（幂等、不重发）与退款后可重买；转售 `PROCESSING` 订单恢复定稿 |
| `service/GiftIntegrationTest` | 8 | 转赠成功归属/记录/通知/余额；`LISTED` 与 `IN_BLIND_BOX` 不可转赠；各种校验失败与链上拒绝不改库；链不可用按 `ownerOf` 区分已转成功（`tx_hash` 空）与失败；未知状态保持 `LOCKED` 并由启动对账恢复；**转赠与挂牌并发只有一方成功且链/库归属一致**；**对账按 `ownerOf` 恢复发送方/接收方归属，链不可用保持 `LOCKED`**；无锁定意图遗留 `LOCKED` 兜底恢复 |
| `service/BlindBoxIntegrationTest` | 14 | 入池用创作者私钥转 platform、`DRAFT` 不可见、激活；**入池第 2 件链上失败时第 1 件保留不回滚、第 2 件恢复 `ON_SALE`、活动保持 `DRAFT` 可续入**；**入池与购买同一件并发只有一方成功且链/库归属一致**；**入池结果未知保持 `LOCKED` 并按对账恢复 `ON_SALE` / `IN_BLIND_BOX`**；抽取成功分账与奖品/订单/通知/创作者收入；余额/实名/非激活/重复幂等键校验；两人并发抽最后一件仅一人成功且活动自动 `ENDED`；抽取链拒绝退款并恢复奖品后可重抽；**platform 私钥解密失败走同一补偿（退款、奖品恢复、订单 `FAILED`）**；链不可用三种探测分支；盲盒订单恢复定稿与退款 |
| `ApiSecurityIntegrationTest` | 7 | 注册/登录/JWT/`/api/me`/实名/通知接口全链路与响应不含敏感字段；BCrypt 与密文格式校验；全部 13 个管理员接口对普通用户 403、对未审核创作者 403、匿名 401；禁用/启用用户（管理员与 platform 账号不可禁用、令牌即时失效、密码错误仍 401）；未审核创作者 multipart 铸造 403；端到端完整业务流（注册→实名→申请→审核→铸造→审核→集市→购买→挂牌→转赠→创作者收入→统计→链状态）；盲盒完整 API 流程（创建→入池→激活→抽取→抽空结束→统计）；链不可用 503 |

### 8.3 未实测部分（如实标注）

| 项目 | 状态 | 说明 |
| --- | --- | --- |
| MySQL 8 真实数据库（建表、JPA、事务、条件更新、悲观锁、并发） | **已实测** | MySQL 8.0.40 本地实例，67 个用例全部通过 |
| 分账算法、私钥加密/解密、钱包生成、JWT/BCrypt | **已实测** | 单元测试 + 端到端集成测试 |
| 业务层对链异常的三种处理（拒绝 / 不可用 / 未知）与恢复、转赠/入池并发与解密失败补偿 | **已实测（模拟异常）** | 通过给 `ChainService` 桩抛 `ChainRevertException` / `ChainUnavailableException`、篡改密文模拟解密失败，驱动真实服务代码与真实数据库事务，但未接真实节点 |
| `ChainServiceImpl` 对真实 FISCO BCOS 3.x 节点与已部署合约的调用 | **未实测** | 已按 SDK 3.8.0 源码核对 v3 API（`BcosSDK.build(toml)`、`Client.call`、`ContractCodec.encodeMethodByInterface/decodeMethodByInterface`、`AssembleTransactionProcessor.sendTransactionAndGetResponse`、`Minted` 事件 topic 解析等），但本机没有可用链节点与已部署合约，未做联调 |
| `IpfsServiceImpl` 对真实 Kubo 守护进程的调用（`/api/v0/add?pin=true`） | **未实测** | 未启动真实 Kubo，仅按 HTTP API 实现并用桩接口覆盖上层流程 |
| FTP/SDK 配置文件 `config/config-example.toml` 与实际节点证书的适配 | **未实测** | 需按机房链环境填写 `certPath`、`peers` 等字段 |
| 更高并发压力（>2 线程）与长时间稳定性 | **未实测** | 并发用例为 2 线程 `CountDownLatch` 同时发起，依赖 MySQL 行锁/悲观锁/唯一索引；未做压测 |
| 启动时 `BootstrapRunner` / `RecoveryRunner` 的 Spring 生命周期装配 | **部分实测** | `BootstrapService`、`RecoveryService`、预置账号在测试中真实执行；`ApplicationRunner` 本身在 `@SpringBootTest` 中不自动运行，未单独断言其启动触发 |
| 部署（Docker / 服务器 / 反向代理 / HTTPS） | **未做** | 本次按任务要求不部署、不连真链 |

---

## 9. 验收清单对照（任务书 02）

| # | 验收项 | 对应测试 | 实测状态 |
| --- | --- | --- | --- |
| 1 | 分账三份之和等于成交额（含取整零头、卖家=创作者） | `SettlementCalculatorTest`（11 例穷举校验）、`PurchaseFlowIntegrationTest` 转售与版税、`ApiSecurityIntegrationTest` 端到端 | 已实测通过 |
| 2 | 余额不足、未实名、买自己藏品、重复 `idempotency_key` 均被拒绝且不扣款 | `PurchaseFlowIntegrationTest` 拒绝分支、`ApiSecurityIntegrationTest` 未实名购买 | 已实测通过 |
| 3 | 两人并发买同一份仅一人成功，另一人 409 且不扣款 | `PurchaseFlowIntegrationTest` 并发抢购 | 已实测通过（真实 MySQL 8，2 线程） |
| 4 | 链上 `transfer` 失败退款、解锁、订单 `FAILED`；链连不上 503 | `PurchaseFlowIntegrationTest` 链拒绝/链不可用/未知三种分支 | 已实测通过（链异常为桩注入） |
| 5 | `PROCESSING` 订单恢复：已转移则定稿入账，未转移则退款 | `PurchaseFlowIntegrationTest` 恢复用例、`BlindBoxIntegrationTest` 盲盒恢复 | 已实测通过（直接调用 `RecoveryService`） |
| 6 | 铸造 3 份得到 3 个 tokenId；审核前不可买、通过后可买、驳回后不可买不可转 | `MintReviewIntegrationTest`、`ApiSecurityIntegrationTest` | 已实测通过（IPFS/链为桩） |
| 7 | 转赠后 owner 更新、流转记录新增；`LISTED` 不可转赠 | `GiftIntegrationTest` | 已实测通过（链为桩） |
| 8 | 盲盒两人并发抽最后一件仅一人成功；抽空 `ENDED`；抽取失败退款且奖品恢复 | `BlindBoxIntegrationTest` 并发/结束/失败补偿、`ApiSecurityIntegrationTest` 盲盒 API 流程 | 已实测通过（链为桩，真实 MySQL 锁） |
| 9 | 非管理员访问管理接口 403；未审核创作者铸造被拒绝 | `ApiSecurityIntegrationTest`（13 个管理接口 × 普通用户/未审核创作者/匿名）、`MintReviewIntegrationTest` | 已实测通过 |
| 10 | `mvn test` 通过；未连真链/MySQL/IPFS 的部分如实标注未实测 | 见 8.2 / 8.3 | 67/67 通过；MySQL 8 为真实实例，真链与真 IPFS 未实测 |

### 9.1 任务书 02-修复补充验收（并发一致性三处 + 顺手小修）

| 项 | 修复内容 | 对应测试 | 实测状态 |
| --- | --- | --- | --- |
| H1 | 转赠先条件抢占 `OWNED→LOCKED`（状态+version+owner）再上链，成功定稿、失败恢复 `OWNED`、未知保持 `LOCKED`；启动对账按 `ownerOf` 恢复 | `GiftIntegrationTest` 转赠并发/未知态/对账/无意图兜底 | 已实测通过（真实 MySQL 8，2 线程；链为桩） |
| H2 | 盲盒入池逐件短事务抢占 `ON_SALE→LOCKED`、事务外上链、逐件独立落库；部分失败不回滚已成功件；未知保持 `LOCKED` 并对账 | `BlindBoxIntegrationTest` 部分失败/入池购买并发/未知对账 | 已实测通过（真实 MySQL 8，2 线程；链为桩） |
| M1 | 抽取消扣款建单后 platform 私钥解密失败纳入补偿（退款、奖品 `AVAILABLE`、订单 `FAILED`、明确报错） | `BlindBoxIntegrationTest.drawDecryptFailureCompensates` | 已实测通过 |
| L1 | 管理员禁用用户时保护 platform 账号（与管理员同级，409 `CANNOT_DISABLE_PLATFORM`） | `ApiSecurityIntegrationTest.disablingUserBlocksLoginAndExistingTokens` | 已实测通过 |
| L5 | README 密文格式改为 `v1:Base64(IV):Base64(密文)`；抽取失败补偿“不修改活动状态”与代码对齐；入池“逐件短事务”描述与代码一致 | README / schema 注释 | 已核对 |

---

## 10. 设计取舍与已知边界

- **不静默降级**：链或 IPFS 不可用时直接抛出并由 `GlobalExceptionHandler` 映射为 503 / 502，不存在“跳过上链直接成功”的代码路径。
- **`tx_hash` 为空的唯一场景**：写交易结果未知（超时/连接中断），但 `ownerOf` 已确认归属变更。此时数据库如实定稿/记录，`tx_hash` 与 `block_number` 为 `NULL`；不会用随机值或占位符填充。若需要严格审计哈希，可在链上按 `tokenId` 反查 `Transferred` 事件补录，但本工程未实现该功能。
- **盲盒入池部分失败不回滚已成功件**：逐件先抢占 `ON_SALE→LOCKED` 再调链，成功后该件独立落库；后续件失败不回滚已成功件（活动保持 `DRAFT`，失败件恢复 `ON_SALE` 或结果未知时保持 `LOCKED` 等待对账），错误信息分别列出失败件与已成功件的 `tokenId`、真实 `txHash` 便于核对。
- **盲盒抽到未知状态**：某件奖品因链结果未知保持 `DRAWN` 且订单 `PROCESSING` 时，后续抽取尝试发现无 `AVAILABLE` 奖品会把活动标为 `ENDED`（防止其他人继续付款）；该未决订单由恢复任务按 `ownerOf` 定稿或补偿退款恢复奖品，补偿本身不修改活动状态（不会自动把 `ENDED` 改回 `ACTIVE`）。
- **转赠 / 入池结果未知**：抢占后调链结果未知时保持 `LOCKED` 并返回明确错误，不猜测归属；由启动对账按 `ownerOf` 恢复（转赠：发送方/接收方；入池：`ON_SALE`/`IN_BLIND_BOX`），链不可用或归属无法识别则继续保持 `LOCKED` 不乱改。
- **集市列表只展示 `APPROVED` 系列**；`GET /api/market/series/{id}` 对未通过审核的系列按“不存在”返回 404。
- **注册奖励与预置账号**：新用户初始余额 1,000,000 分（10,000 元）；`admin` 为 ADMIN 角色、无初始余额；`platform` 为普通 USER 角色，作为盲盒托管与收款主体。
- **ID 约定**：`/api/my/tokens/{id}`、`/api/my/tokens/{id}/gift|list|unlist`、`/api/blind-boxes/{id}`、`/api/admin/blind-boxes/{id}` 为数据库主键；`/api/market/tokens/{tokenId}`、购买请求体 `tokenId`、盲盒入池 `tokenId` 为链上 tokenId；`OrderView.tokenId`、`DrawResponse.tokenId` 均为链上 tokenId。
- **未包含的内容**：不包含前端页面、不包含合约源码（见任务书 01 的 `CollectibleRegistry.sol`，ABI 已内置于 `src/main/resources/abi/CollectibleRegistry.abi.json`）、不包含 CI 配置与容器化脚本。
