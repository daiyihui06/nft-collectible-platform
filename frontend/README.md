# NFT 数字藏品平台前端（Vue 3 + Vite + Element Plus）

> 一句话定位：**橱窗加遥控器**——只负责展示与发请求，不保管真相。余额、归属、价格、审核权限最终以后端与链上为准。
>
> 后端工程：`../backend`（已验收，前端未修改任何后端代码或接口）。
> 本工程只使用后端实际提供的接口与字段，无 mock 数据、无假成功提示、无写死后端 IP、无公共 IPFS 网关冒充已部署。

---

## 1. 技术栈

| 项 | 版本 / 说明 |
| --- | --- |
| Node / npm | 自测环境 Node v22.23.4、npm 10.9.9（Vite 6 要求 Node ≥ 18） |
| 框架 | Vue 3（`<script setup>`）+ Vue Router 4 + Axios |
| 构建 | Vite 6 |
| UI | Element Plus 2.x + `@element-plus/icons-vue`，中文 locale |
| 状态 | 轻量响应式 `stores/auth.js`（JWT 存 localStorage） |
| 金额 | 后端 long 型整数「分」；前端以整数运算解析/格式化，不使用浮点参与金额计算 |

---

## 2. 启动方式与环境变量

### 2.1 本地开发

```bash
cd frontend
cp .env.example .env.local   # 按本机情况修改环境变量
npm install
npm run dev                  # Vite 默认 http://localhost:5173
```

开发时由 Vite `server.proxy` 把 `/api` 转发到 `VITE_API_PROXY_TARGET`，前端 Axios `baseURL` 固定为相对路径 `/api`，不写死后端地址。

### 2.2 构建与预览

```bash
npm run build                # 产物在 dist/
npm run preview
```

### 2.3 环境变量

| 变量 | 是否必填 | 默认值（本地占位） | 说明 |
| --- | --- | --- | --- |
| `VITE_API_PROXY_TARGET` | 否（仅开发代理） | `http://localhost:8080` | Vite 开发服务器 `/api` 代理目标，仅本地开发生效；集成阶段改后端实际地址/端口 |
| `VITE_IPFS_GATEWAY` | 否（有本地占位） | `http://127.0.0.1:8080/ipfs` | IPFS HTTP 网关地址（本地 Kubo 网关占位，需包含 `/ipfs`，末尾不带 `/`）。拼接方式：`${VITE_IPFS_GATEWAY}/${cid}`。集成阶段改为实际网关地址 |

> 说明：后端接口只返回 `imageCid` 等 CID 字段，图片由前端经 `VITE_IPFS_GATEWAY` 拼网关地址加载；未配置真实网关时显示「图片加载失败 + CID + 检查 VITE_IPFS_GATEWAY」占位，不伪造图片。Kubo 默认网关端口通常为 8080，与后端默认端口冲突时请通过后端端口或环境变量错开。

### 2.4 生产部署（Nginx 同源托管 + 反代 `/api`）

生产不依赖 Vite proxy：由 Nginx 托管 `dist/` 静态文件，并把同源 `/api` 反代到后端，因此无需修改后端 CORS。

```nginx
server {
    listen 80;
    server_name your-domain-or-host;

    root /path/to/frontend/dist;
    index index.html;

    location /api/ {
        proxy_pass http://backend-host:backend-port;  # 集成时替换为实际后端地址
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
    }

    location / {
        try_files $uri $uri/ /index.html;   # history 路由回退
    }
}
```

前端构建产物不包含后端地址；`VITE_IPFS_GATEWAY` 在构建时注入（也可在构建环境变量中指定）。

### 2.5 与后端联调前置条件

1. 后端已启动并连接 MySQL 8，已执行 `schema.sql`（启动自动建表）与预置账号初始化（`admin` / `platform` 由后端环境变量配置）。
2. 访问集市列表、盲盒列表、登录注册、个人中心、管理后台统计等页面不需要链节点。
3. 访问系列详情 / 藏品详情（`ownerOf`/`getToken` 实时校验）、链状态、购买、抽盲盒、铸造、盲盒入池需要**真实 FISCO BCOS 节点 + 已部署合约 + Kubo IPFS**；未配置时后端按设计返回 503/502 明确错误，前端原样显示，不会拿假数据或旧数据冒充成功。
4. 盲盒配置页「加载可入池藏品」依赖系列详情接口（需链可用）；链不可用时展示后端原始错误并提供重试，不显示假藏品。

---

## 3. 接口—请求字段—响应字段对照表（以 `../backend` 代码为准）

> 统一响应：成功直接返回 DTO JSON；错误统一 `{ code, message, path, timestamp }`。分页响应 `PageResponse`：`{ content, page, size, totalElements, totalPages }`。
> 鉴权：除公开接口外，请求头 `Authorization: Bearer <JWT>`；401 清令牌跳登录并带 `redirect`，403 `ACCOUNT_DISABLED` 同样清令牌并提示。

### 3.1 账号 / 个人中心

| 方法 | 路径 | 权限 | 请求参数 / 请求体 | 响应字段（实际 DTO） | 前端使用位置 |
| --- | --- | --- | --- | --- | --- |
| POST | `/api/auth/register` | 公开 | JSON `{ username, password, nickname }`（用户名 3–20 位字母/数字/下划线，密码 6–64，昵称 ≤30） | 201 `{ token, user: UserView }` | 注册页（成功后不存 token，提示赠送测试币并引导去登录） |
| POST | `/api/auth/login` | 公开 | JSON `{ username, password }` | `{ token, user: UserView }` | 登录页（保存 token 后再拉 `GET /api/me`） |
| GET | `/api/me` | 登录 | — | `UserView`：`id, username, nickname, role, creatorStatus, kycStatus, kycName, balanceCents, chainAddress, disabled, createdAt` | 顶栏、个人中心、创作者中心、路由守卫刷新用户状态 |
| POST | `/api/me/kyc` | 登录 | JSON `{ realName }`（≤50） | `UserView`（`kycStatus=PENDING`） | 个人中心-实名申请表单 |
| GET | `/api/me/notifications` | 登录 | — | `NotificationView[]`：`id, title, content, read, createdAt` | 个人中心-站内通知 |
| POST | `/api/me/notifications/read-all` | 登录 | —（无请求体） | `{ updated }` | 个人中心-全部已读 |

`UserView` 枚举：`role` ∈ `USER / ADMIN`；`creatorStatus` ∈ `NONE / PENDING / APPROVED / REJECTED`；`kycStatus` ∈ `NONE / PENDING / APPROVED / REJECTED`。

### 3.2 集市与藏品（公开）

| 方法 | 路径 | 请求参数 | 响应字段 | 前端使用位置 |
| --- | --- | --- | --- | --- |
| GET | `/api/market/series` | query：`keyword`（可选）、`category`（可选）、`sort`=`newest`(默认)`/price_asc/price_desc`、`page`（默认 0）、`size`（默认 12，上限 100） | `PageResponse<SeriesSummary>`；`SeriesSummary`：`id, name, category, description, imageCid, metadataCid, metadataHash, priceCents, editionCount, royaltyPercent, reviewStatus, creator:{id, username, nickname, chainAddress}, remainingCount, createdAt` | 集市首页列表（仅 APPROVED 系列由后端过滤） |
| GET | `/api/market/series/{id}` | 路径 `id` 为 series 主键 | `SeriesDetail`：系列同上字段 + `tokens:[TokenBrief]` + `chain:{ contractAddress, groupId, onChainTotalSupply, tokens:[{ tokenId, creator, owner, metadataHash, cid, mintedAt, exists }] }` + `transferHistory:[TransferRecordView]`；`TokenBrief`：`id, tokenId, status, ownerId, ownerUsername, ownerChainAddress, resalePriceCents`；`TransferRecordView`：`id, tokenId, fromUserId, fromUsername, toUserId, toUsername, recordType, txHash, blockNumber, createdAt` | 系列详情页（链不可用 503、数据与链不一致 409 均原样显示） |
| GET | `/api/market/tokens/{tokenId}` | 路径 `tokenId` 为**链上 tokenId** | `TokenDetail`：`id, tokenId, seriesId, seriesName, category, description, imageCid, metadataCid, metadataHash, royaltyPercent, primaryPriceCents, resalePriceCents, status, creator:CreatorBrief, owner:UserBrief, chainOwner, createdAt, updatedAt, transferHistory` | 藏品详情页（以后端 `ownerOf` 校验结果为准，不一致返回 409 `CHAIN_OWNER_MISMATCH`） |

> ID 约定：`/api/market/series/{id}` 的 `{id}` 为系列主键；`/api/market/tokens/{tokenId}` 的 `{tokenId}` 为链上编号。

### 3.3 我的藏品 / 订单 / 购买

| 方法 | 路径 | 请求参数 / 请求体 | 响应字段 | 前端使用位置 |
| --- | --- | --- | --- | --- |
| GET | `/api/my/tokens` | — | `MyTokenView[]`：`id, tokenId, seriesId, seriesName, category, imageCid, status, resalePriceCents, primaryPriceCents, royaltyPercent, creatorNickname, updatedAt`（后端仅返回当前持有 `OWNED` / 挂牌中 `LISTED`） | 我的藏品页 |
| GET | `/api/my/orders` | query：`page`（默认 0）、`size`（默认 20） | `PageResponse<OrderView>`：`id, orderType, buyerId, buyerUsername, sellerId, sellerUsername, tokenId, seriesName, seriesImageCid, amountCents, feeCents, royaltyCents, sellerIncomeCents, status, idempotencyKey, txHash, blockNumber, createdAt, updatedAt` | 我的订单页（包含失败/处理中订单） |
| POST | `/api/my/tokens/{id}/gift` | `{ id` 为 tokens 主键；JSON `{ toUsername }` | `GiftResponse`：`id, tokenId, fromUsername, toUsername, recordType: "GIFT", txHash, blockNumber, status` | 我的藏品-转赠弹窗 |
| POST | `/api/my/tokens/{id}/list` | `{ id` 为 tokens 主键；JSON `{ priceCents }`（整数分，>0） | `MyTokenView`（状态 `LISTED`） | 我的藏品-挂牌弹窗（页面输入元→整数分） |
| POST | `/api/my/tokens/{id}/unlist` | `{ id` 为 tokens 主键；无请求体 | `MyTokenView`（状态 `OWNED`） | 我的藏品-下架操作 |
| POST | `/api/orders/purchase` | JSON `{ tokenId, idempotencyKey }`；`tokenId` 为链上编号，`idempotencyKey` ≤80 字符唯一 | `PurchaseResult`：`orderId, status, orderType, tokenId, amountCents, feeCents, royaltyCents, sellerIncomeCents, txHash, blockNumber, message` | 系列详情 / 藏品详情购买按钮 |

> `OrderView` 枚举：`orderType` ∈ `PRIMARY / RESALE / BLIND_BOX`；`status` ∈ `PROCESSING / COMPLETED / FAILED`。
> `tokenStatus` 枚举：`MINTING / PENDING_REVIEW / ON_SALE / OWNED / LISTED / IN_BLIND_BOX / LOCKED / REJECTED / FAILED`（`LOCKED` 前端译为「处理中」）。

### 3.4 创作者中心

| 方法 | 路径 | 请求参数 / 请求体 | 响应字段 | 前端使用位置 |
| --- | --- | --- | --- | --- |
| POST | `/api/creator/apply` | JSON `{ reason }`（≤500） | 201 `ApplicationView`：`id, userId, username, nickname, reason, status, createdAt, reviewedAt` | 创作者中心-申请表单 |
| POST | `/api/creator/mint` | `multipart/form-data`：`image`（文件）、`name`、`category`、`description`、`priceCents`（整数分 long）、`editionCount`（1–10）、`royaltyPercent`（0–20） | 201 `CreatorSeriesView`：`id, name, category, description, imageCid, metadataCid, metadataHash, priceCents, editionCount, royaltyPercent, reviewStatus, createdAt, tokens:[TokenBrief]` | 创作者中心-铸造表单（仅 `creatorStatus=APPROVED` 显示） |
| GET | `/api/creator/series` | — | `CreatorSeriesView[]` | 创作者中心-我的系列 |
| GET | `/api/creator/sales` | — | `{ totalIncomeCents, sales: CreatorSaleView[] }`；`CreatorSaleView`：`orderId, orderType, tokenId, seriesName, buyerId, buyerUsername, amountCents, feeCents, royaltyCents, sellerIncomeCents, creatorIncomeCents, status, createdAt` | 创作者中心-销售记录 |

`ApplicationStatus` ∈ `PENDING / APPROVED / REJECTED`；`reviewStatus` ∈ `MINTING / PENDING / APPROVED / REJECTED / FAILED`。

### 3.5 盲盒

| 方法 | 路径 | 权限 | 请求参数 / 请求体 | 响应字段 | 前端使用位置 |
| --- | --- | --- | --- | --- | --- |
| GET | `/api/blind-boxes` | 公开 | — | `BoxView[]`：`id, name, priceCents, status, totalItems, remainingItems, createdAt`（仅 `ACTIVE`/`ENDED`） | 集市首页盲盒专区、管理后台公开活动列表 |
| GET | `/api/blind-boxes/{id}` | 公开 | — | `BoxDetailView`：`id, name, priceCents, status, totalItems, remainingItems, pool:[{ rarity, total, remaining }], items:[{ tokenId, rarity, status }], createdAt`（`DRAFT` 返回 404） | 盲盒详情页、抽取后刷新 |
| POST | `/api/blind-boxes/{id}/draw` | 登录且实名 | JSON `{ idempotencyKey }`（可选，≤80；前端**必须传**稳定幂等键） | `DrawResponse`：`orderId, boxId, tokenId, seriesId, seriesName, imageCid, rarity, amountCents, feeCents, royaltyCents, sellerIncomeCents, status, txHash, blockNumber, remainingItems, boxStatus` | 盲盒详情页-抽一次 |

`boxStatus` ∈ `DRAFT / ACTIVE / ENDED`；`boxItemStatus` ∈ `AVAILABLE / DRAWN`；`rarity` ∈ `COMMON / RARE / HIDDEN`。

### 3.6 管理后台（仅 `ROLE_ADMIN`）

| 方法 | 路径 | 请求参数 / 请求体 | 响应字段 | 前端使用位置 |
| --- | --- | --- | --- | --- |
| GET | `/api/admin/creator-applications` | query：`status`（可选 `PENDING/APPROVED/REJECTED`） | `ApplicationView[]` | 管理员-创作者申请审核 |
| POST | `/api/admin/creator-applications` | JSON `{ applicationId, approved, reason? }` | `ApplicationView` | 同上（通过/驳回） |
| GET | `/api/admin/kyc` | query：`status`（可选 `NONE/PENDING/APPROVED/REJECTED`） | `UserView[]` | 管理员-实名审核 |
| POST | `/api/admin/kyc` | JSON `{ userId, approved, reason? }` | `UserView` | 同上 |
| GET | `/api/admin/series/review` | query：`status`（可选，不传返回全部） | `CreatorSeriesView[]` | 管理员-藏品审核 |
| POST | `/api/admin/series/review` | JSON `{ seriesId, approved, reason? }` | `CreatorSeriesView` | 同上 |
| GET | `/api/admin/users` | query：`keyword`（可选）、`page`、`size` | `PageResponse<UserView>` | 管理员-用户管理 |
| POST | `/api/admin/users/{id}/disable` | JSON `{ disabled: true/false }` | `UserView`；管理员/platform/自己被拒 409 | 管理员-用户禁用/启用 |
| GET | `/api/admin/orders` | query：`status`（可选）、`type`（可选）、`page`、`size` | `PageResponse<OrderView>` | 管理员-订单管理 |
| GET | `/api/admin/stats` | — | `StatsView`：`totalUsers, approvedCreators, pendingCreatorApplications, pendingKyc, seriesByStatus:Map, tokensByStatus:Map, totalOrders, processingOrders, completedOrders, failedOrders, ordersByType:Map, completedVolumeCents, completedFeeCents, completedRoyaltyCents, completedSellerIncomeCents, blindBoxCount` | 管理员-统计数据 |
| POST | `/api/admin/blind-boxes` | JSON `{ name, priceCents }`（>0） | 201 `BoxView`（DRAFT） | 管理员-盲盒配置-新建 |
| POST | `/api/admin/blind-boxes/{id}/items` | JSON `{ items: [{ tokenId, rarity }] }`（1–50 件） | `BoxDetailView`；部分失败：409/502/503 `BLIND_BOX_ADD_ITEMS_FAILED`（错误信息列出失败件与已成功件） | 管理员-盲盒配置-入池 |
| POST | `/api/admin/blind-boxes/{id}/activate` | 无请求体 | `BoxDetailView`（`ACTIVE`）；空池 409 `BOX_EMPTY` | 管理员-盲盒配置-激活 |

### 3.7 链状态（公开）

| 方法 | 路径 | 响应字段 | 前端使用位置 |
| --- | --- | --- | --- |
| GET | `/api/chain/status` | `{ blockNumber, nodeCount, contractAddress, totalSupply, groupId }`；链不可用 503 `CHAIN_UNAVAILABLE` | 链状态页（5 秒自动刷新） |

### 3.8 统一错误格式

```json
{ "code": "TOKEN_ALREADY_SOLD", "message": "该藏品已被其他买家抢先买走", "path": "/api/orders/purchase", "timestamp": "..." }
```

- 前端 Axios 响应拦截器统一提取 `response.data.message` 与 `code`/HTTP 状态；所有错误弹窗/内联提示展示后端原始 `message`，并附带错误码与 HTTP 状态。
- 409（已被买走/状态冲突/重复幂等键/权限保护冲突）、502（链上拒绝）、503（链不可用/结果未知）均明确显示，不吞错、不改成成功。
- 401（非登录/注册接口）清 localStorage 令牌跳 `/login?redirect=...`；403 `ACCOUNT_DISABLED` 同样清令牌并提示。

---

## 4. 页面与路由

| # | 页面 | 路由 | 文件 | 说明 |
| --- | --- | --- | --- | --- |
| 1 | 集市首页（含盲盒专区） | `/` | `views/MarketHome.vue` | `GET /api/market/series` 搜索/分类/排序/分页 + `GET /api/blind-boxes` 活动卡片；未登录可浏览 |
| 2 | 系列详情 | `/market/series/:id` | `views/SeriesDetail.vue` | 图片、介绍、创作者、价格、版税、剩余/发行、链上合约地址/群组/totalSupply、每份 tokenId/状态/持有者/挂牌价、购买按钮（`ON_SALE`/`LISTED`）、流转历史时间线 |
| 2b | 单份藏品详情 | `/market/tokens/:tokenId` | `views/TokenDetail.vue` | `GET /api/market/tokens/{tokenId}`，以链上 `ownerOf` 为准；不一致时显示后端 409 错误 |
| 3 | 盲盒详情与抽取 | `/blind-boxes/:id` | `views/BlindBoxDetail.vue` | 稀有度总量/剩余/剩余概率（剩余÷当前总剩余）；抽一次必须传幂等键；等待禁用按钮；成功才揭晓，失败不揭晓 |
| 4 | 登录 / 注册 | `/login`、`/register` | `views/LoginView.vue`、`RegisterView.vue` | 登录后 `GET /api/me`；注册成功提示赠送测试余额并跳登录 |
| 5 | 我的藏品 | `/my/tokens` | `views/MyTokens.vue` | `OWNED` 显示转赠/挂牌，`LISTED` 显示下架，其余状态无操作按钮；转赠/挂牌二次确认含对方用户名/价格；金额元→整数分 |
| 6 | 我的订单 | `/my/orders` | `views/MyOrders.vue` | 订单表格含类型、藏品、买卖双方、成交额、手续费、版税、卖家所得、状态、txHash 可复制、区块号、时间；失败/处理中不隐藏 |
| 7 | 创作者中心 | `/creator` | `views/CreatorCenter.vue` | 未申请/驳回显示申请表单；审核中提示；已通过显示铸造表单（图片预览 + 发行量 1–10/版税 0–20 前端拦截 + multipart）；下方我的系列与销售记录 |
| 8 | 管理后台 | `/admin` | `views/AdminView.vue` + `views/admin/*.vue` | 仅 ADMIN：创作者申请审核、实名审核、藏品审核、用户管理（禁用/启用）、订单管理、统计卡片、盲盒配置（建活动/从在售藏品勾选入池标稀有度/激活） |
| 9 | 链状态 | `/chain` | `views/ChainStatus.vue` | 区块高度、节点数、合约地址、totalSupply、groupId；每 5 秒刷新；失败清空旧数据并显示「链状态获取失败」+ 后端错误 |
| 10 | 个人中心 | `/me` | `views/ProfileView.vue` | 账号/角色/状态/余额/链上地址可复制；未实名/被驳回显示实名表单；通知列表未读高亮 + 全部已读 |

路由守卫（`src/router/index.js`）：`requiresAuth` 未登录跳 `/login?redirect=<原路径>`；`requiresAdmin` 非 `ADMIN` 弹「无权访问管理后台」并拦回 `/`（后端 `/api/admin/**` 仍会 403 双拦）；路由切换后页面标题更新。

---

## 5. 关键前端实现说明

1. **JWT 与拦截器**（`api/http.js`、`stores/auth.js`、`utils/storage.js`）
   - localStorage key：`nft_platform_jwt`；每个请求自动带 `Authorization: Bearer <token>`。
   - 登录：`POST /api/auth/login` 返回 token → 保存 → 再调用 `GET /api/me` 存角色/状态/余额。
   - 401（登录/注册接口除外）或 403 `ACCOUNT_DISABLED`：清令牌并跳登录页带回跳地址；不吞请求错误。
2. **金额（`utils/money.js`）**
   - 显示：`formatYuan(cents)` 用整数除法/取余拼两位小数并加千分位，不直接 `cents / 100` 参与计算展示（无浮点误差）。
   - 输入：`parseYuanToCents(str)` 用正则校验并逐位解析为整数分，禁止浮点乘法；适用于挂牌价、盲盒抽取价、铸造价。
3. **图片（`components/CidImage.vue`、`utils/format.js`）**
   - 仅使用后端 `imageCid`，地址为 `${VITE_IPFS_GATEWAY}/${cid}`；加载失败显示占位与 CID，不伪装成功、不硬编码公共网关。
4. **幂等键与防连点（`components/PurchaseAction.vue`、`views/BlindBoxDetail.vue`）**
   - 购买：每次尝试生成 `purchase-<UUID>`；请求成功或后端明确返回错误后，下一次点击生成新 key；**网络超时/断连（未收到后端响应）时保留同一 key 并显示「重试本次购买（沿用同一幂等键）」**。
   - 抽盲盒：每次抽取传 `{ idempotencyKey: 'draw-<UUID>' }`；同一尝试重试复用同一 key，成功后换新；等待期间按钮 `loading + disabled` 防连点；失败不揭晓。
   - 同键重试入口保护：存在待同键重试的未确认请求（网络无响应/超时）期间，**主购买/抽取按钮禁用**，只保留「重试本次购买/抽取（沿用同一幂等键）」入口；处理函数内也有防御判断，不会通过生成新 key 绕过。重试得到后端明确响应（成功或业务错误）后才清理待重试键并恢复主按钮，下一次操作生成新幂等键。
   - 铸造：上传/上链期间禁用提交按钮并显示等待提示；不发送重复提交。
5. **列表/详情三态**
   - `components/StateBlock.vue` 统一提供加载中（骨架）、请求失败（后端原始错误 + 错误码/HTTP 状态 + 重新加载按钮）、空状态；所有列表与详情页均使用。
6. **中文枚举与未知值兜底（`utils/format.js`、`components/StatusTag.vue`）**
   - 全部状态枚举映射中文标签；未知枚举原样显示 `String(value)`，不崩溃、不隐藏。
7. **二次确认**
   - 购买、抽盲盒、转赠（文案含接收方用户名与「不可撤销」）、挂牌、下架、审核通过/驳回（驳回要求填写原因）、禁用/启用用户、新建活动、入池（提示部分失败不回滚）、激活活动均二次确认或防连点。
8. **错误展示**
   - 所有写操作失败在页面内保留可读的错误区域（`el-alert` 展示后端 `message` 原文 + 错误码/HTTP 状态），并配合消息提示；不静默、不改写成成功。
9. **盲盒部分失败的界面语义（管理员-盲盒配置）**
   - 入池失败时用 `ElMessageBox.alert` + 持久 `el-alert` 完整展示后端逐条错误（含失败件与已成功件/txHash）；明确提示「已成功的件不会回滚」，不假设整批回滚；随后刷新可入池藏品列表（已入池的 `IN_BLIND_BOX` 不再显示为 `ON_SALE`）。
   - 入池与激活的目标活动 ID 来自创建/操作接口返回，或由管理员手动输入；刷新页面不会伪造草稿列表。

---

## 6. 接口对不上 / 后端缺口清单（未改后端，未自编字段）

1. **缺少管理端草稿盲盒列表接口**
   - 现状：后端仅有 `GET /api/blind-boxes`（只返回 `ACTIVE`/`ENDED`）与 `GET /api/blind-boxes/{id}`（`DRAFT` 返回 404）；没有 `/api/admin/blind-boxes` 列表接口。
   - 前端处理：管理后台「盲盒配置」保留最近创建/操作接口返回的 `BoxView`/`BoxDetailView` 草稿信息在页面状态中，并提供「活动 ID」输入框手动指定草稿活动；刷新页面后无法列出草稿，需从创建响应或人工记录获取活动 ID。页面顶部与 README 均明确提示，不伪造草稿列表。
2. **缺少管理端在售藏品/全部藏品列表接口**
   - 现状：管理员接口里没有 token 列表；`GET /api/market/series` 列表也不直接带 tokens。
   - 前端处理：「加载可入池藏品」通过公开接口遍历 `GET /api/market/series` 分页，再逐个请求 `GET /api/market/series/{id}`，筛选 `tokens[].status === 'ON_SALE' && tokenId != null` 供勾选并设置稀有度。系列详情依赖链可用；部分系列详情失败会在页面列出失败系列与后端错误（警告，不静默忽略），链不可用时提示并允许重试。
3. **后端部分注释/旧文档与实现不一致（仅记录，未改后端）**
   - 例如 `AdminController.addItems` 与 `BlindBoxDtos.AddItemsRequest` 的注释仍写「任一失败整批回滚」，而当前 `BlindBoxService.addItems` 实际实现为逐件抢占、逐件独立落库、部分失败不回滚已成功件并列出失败/成功明细。前端按**实际接口行为与错误响应**展示，入池失败不显示「已全部回滚」。
4. **管理员审核驳回原因**
   - 后端 `reason` 为可选字段（最长 500）；前端驳回时要求必填以符合「驳回填原因若接口支持」，并在请求体以 `reason` 发送，已与 DTO 字段一致。
5. 其余字段、分页参数（`page` 从 0 开始、`size`）与错误结构均按后端代码逐项核对，未发现前端需要但后端缺失的字段；未新增或猜测任何字段。

---

## 7. 自测记录与验收清单（如实标注）

### 7.1 构建

```
$ npm run build
✓ 1738 modules transformed.
✓ built in 6.06s
（仅有 Element Plus 全量引入导致主 chunk > 500 kB 的 Vite 体积提示，无报错）
```

状态：**已实测通过**。

### 7.2 运行环境

- Node v22.23.4 / npm 10.9.9；Edge 159.0.4402.72（headless，经 CDP 自动化）。
- 本地后端：`spring-boot:run` 启动在 `127.0.0.1:18080`，连接本地便携 MySQL 8.0.40 独立库 `nft_platform_e2e`（真实建表、真实注册/登录/审核/统计等接口）；**未配置真实 FISCO BCOS 节点与真实 Kubo IPFS**（链与 IPFS 均不可用，因此链相关接口真实返回 503）。
- 前端：Vite dev server `127.0.0.1:5173`，实际通过 Vite proxy 访问后端 `/api`。

### 7.3 验收清单对照

| # | 验收项 | 自测方式与结果 | 状态 |
| --- | --- | --- | --- |
| 1 | `npm run build` 成功，无报错 | 执行 `npm run build`，`built in 6.06s`，退出码 0 | **已实测通过** |
| 2 | 未登录能看集市和盲盒，进我的藏品被拦到登录 | 浏览器实测：打开 `/` 正常渲染集市/盲盒空态；直接访问 `/my/tokens` 被路由守卫重定向至 `/login?redirect=/my/tokens` | **已实测通过**（盲盒有奖池数据卡片仅代码走查，因无真链无法入池造数据） |
| 3 | 注册→登录→顶栏余额与角色正确；未实名购买被后端拒绝且错误可见 | 浏览器实测：注册成功提示赠送余额并跳 `/login?username=...&registered=1`；登录后跳首页顶栏显示昵称/角色「普通用户」/余额 `¥10,000.00`；直接访问 `/admin` 被拦回 `/`；个人中心显示 `GET /api/me` 数据。**未实名购买**：因无链上可购藏品（系列详情需链，实测返回 503），购买按钮实际点击路径未联调，后端返回的 403 `KYC_REQUIRED` 展示由 `PurchaseAction` 的统一错误 alert 代码保证（404/503 错误展示页面已实测） | **部分实测**（购买非实名拒绝页面未实测，代码走查） |
| 4 | 铸造表单发行量填 11、版税填 21 被前端拦下；合法提交走 multipart | 浏览器实测（已通过创作者审核账号）：填 `editionCount=11`、`royaltyPercent=21` 点击提交，未发请求，页面同时显示两条前端校验错误「发行量必须为 1–10 的整数…」「版税比例必须为 0–20 的整数…」；合法提交代码走查为 `FormData` 字段 `image/name/category/description/priceCents/editionCount/royaltyPercent`（未实测成功铸造，因 IPFS/链不可用） | **前端拦截已实测通过；合法铸造成功未实测** |
| 5 | 购买连点只发一次请求；模拟超时重试复用同一 idempotency_key | `PurchaseAction.vue` 代码走查：确认前 `confirming` 标志 + 请求中 `busy` 标志双重防连点；网络无响应时保留 `pendingAttempt.key` 显示「重试本次购买（沿用同一幂等键）」，后端明确响应后清空。未在真实可购藏品上做网络超时注入实测（无真链数据） | **代码走查，未实测**（如实标注） |
| 6 | 抽盲盒等待期按钮禁用，失败不揭晓，成功才揭晓 | `BlindBoxDetail.vue` 代码走查：`drawing || confirming` 禁用/加载；`result` 仅在接口成功返回后赋值，失败/重试不赋值且清空本次结果；成功后刷新奖池。因无可抽盲盒（无真链入池），页面未带真实奖品联调 | **代码走查，未实测**（如实标注） |
| 7 | LISTED 藏品无转赠按钮；转赠二次确认文案含对方用户名 | 浏览器实测（本地库写入 OWNED/LISTED 两条测试藏品）：`/my/tokens` 中 LISTED 行仅显示「下架」，OWNED 行显示「转赠」「挂牌」；点击转赠填入 `platform` 后弹确认框「确认将《联调测试系列》第 9001 号藏品转赠给用户「platform」？转出后不可撤销。」；未执行最终转赠（需链） | **列表与确认文案已实测通过；链上转赠成功未实测** |
| 8 | 非管理员直达管理后台路由被拦；管理员能进 | 浏览器实测：普通用户直达 `/admin` 被守卫拦回 `/` 并弹错误提示；管理员登录后顶栏出现「管理后台」入口，进入 `/admin` 正常显示 7 个页签，统计/用户/盲盒配置页签加载真实接口数据 | **已实测通过** |
| 9 | 链状态页自动刷新，断开后端时显示失败而非旧数据 | 浏览器实测（后端可达但链未配置）：`/chain` 显示「链状态获取失败」+ 后端原始错误「合约地址未配置或格式非法…」+ `HTTP 503 · 错误码 CHAIN_UNAVAILABLE`，不显示旧数据；5 秒轮询与失败清空旧数据代码走查。**未做真实链正常状态与断开后端进程的动态切换实测** | **失败展示已实测通过；链正常/断开后端切换未实测** |
| 10 | 全站无 mock 数据、无写死 IP、无假成功提示（grep 自查并写进情况说明） | 执行 grep：`src/` 中仅 `utils/format.js` 的本地 Kubo 网关占位 `http://127.0.0.1:8080/ipfs`；无 `mock/fake/模拟数据/假数据` 业务数据（仅统计页说明文案「非模拟数据」）；无 `console.log/TODO`；`vite.config.js` 仅 `localhost:8080` 开发代理默认值（可由 `VITE_API_PROXY_TARGET` 覆盖）；所有成功提示均在接口成功返回后触发，失败显示后端原文 | **已自查通过** |
| 11 | 未连真后端/真链的部分如实标注「未实测」 | 见 7.4 | **已如实标注** |

### 7.4 未实测边界（如实标注）

| 项目 | 状态 | 说明 |
| --- | --- | --- |
| 前端构建与本地 dev 代理联调 | **已实测** | Vite build 成功；dev proxy 访问本地后端真实接口 |
| 真实 MySQL 8 后端接口联调（注册/登录/me/通知/创作者申请/管理员统计与用户列表/盲盒建活动等） | **已实测** | 本地 Spring Boot + MySQL 8.0.40，浏览器自动化验证 |
| 管理员各审核页签、订单管理、盲盒入池/激活成功路径 | **未实测（代码走查）** | 业务数据依赖铸造/真实链与 IPFS，未构造；空态/接口真实返回已测（申请审核数据用接口准备并列表展示已测） |
| 真实 FISCO BCOS 链节点、合约 `ownerOf/getToken/totalSupply`、购买/抽盒/铸造/入池上链成功路径 | **未实测** | 本机无链节点与已部署合约；后端按设计返回 503/502，前端已实测展示这些真实错误 |
| 真实 Kubo IPFS 图片与元数据上传/网关加载 | **未实测** | 未启动真实 Kubo；图片组件在网关不可达时显示「图片加载失败 + CID」占位（已实测） |
| 购买/抽盒网络超时重试的同 key 实测 | **未实测** | 需要真实可购/可抽链上数据；逻辑代码走查，后端幂等测试已由后端测试套件覆盖 |
| 管理员真实驳回/通过操作、入池部分失败长错误完整展示 | **未实测（代码走查）** | 依赖链上数据；错误框为持久 `el-alert` + `ElMessageBox.alert` 完整展示后端原文 |
| 生产 Nginx 同源部署 | **未实测** | 仅提供配置示例；未部署到服务器/虚拟机（按任务要求） |
| 高并发/多浏览器兼容/移动端真机 | **未实测** | 响应式布局按 CSS 适配，仅桌面 headless Edge 截图检查 |

### 7.5 临时测试数据说明

自测过程中在**本地临时联调库** `nft_platform_e2e` 写入过测试账号/测试系列/测试盲盒草稿用于页面验证；这些不是前端工程文件的一部分，工程代码中不存在任何 mock/种子数据。前端工程交付不依赖该库。

---

## 8. 目录结构

```
frontend/
├── .env.example
├── .gitignore
├── index.html
├── package.json
├── vite.config.js
├── README.md
└── src/
    ├── main.js
    ├── App.vue
    ├── api/http.js                  # Axios 实例、JWT 注入、401/禁用处理、错误归一化
    ├── api/index.js                 # 各模块接口封装（字段与后端 DTO 一致）
    ├── components/
    │   ├── AppHeader.vue            # 顶栏（昵称/角色/余额/权限入口）
    │   ├── CidImage.vue             # IPFS 图片 + 失败占位
    │   ├── CopyText.vue             # 可复制文本
    │   ├── PurchaseAction.vue       # 购买按钮 + 幂等键 + 重试 + 错误展示
    │   ├── StateBlock.vue           # 加载/错误重试/空状态
    │   └── StatusTag.vue            # 中文枚举标签（未知原样显示）
    ├── router/index.js              # 路由、标题、登录/管理员守卫
    ├── stores/auth.js               # token / 当前用户
    ├── styles/main.css
    ├── utils/
    │   ├── error.js                 # 错误信息归一化
    │   ├── format.js                # 枚举标签、时间、IPFS URL、幂等键
    │   ├── money.js                 # 整数分与元转换/格式化
    │   └── storage.js               # localStorage token
    └── views/
        ├── MarketHome.vue
        ├── SeriesDetail.vue
        ├── TokenDetail.vue
        ├── BlindBoxDetail.vue
        ├── LoginView.vue / RegisterView.vue
        ├── MyTokens.vue / MyOrders.vue
        ├── CreatorCenter.vue
        ├── ChainStatus.vue
        ├── ProfileView.vue
        ├── NotFound.vue
        ├── AdminView.vue
        └── admin/
            ├── AdminCreatorApps.vue
            ├── AdminKyc.vue
            ├── AdminSeriesReview.vue
            ├── AdminUsers.vue
            ├── AdminOrders.vue
            ├── AdminStats.vue
            └── AdminBlindBoxes.vue
```

---

## 演示环境与界面润色（任务书05）

- 演示数据全部经真实接口流程产生（注册→实名审核→创作者审核→铸造上链→审核上架→入池激活→购买/转赠/挂牌转售/抽盒），未改动任何业务逻辑与合约。
- 文案润色：首页横幅、登录/注册副标题、系列/藏品/链状态/管理后台副标题改为正式站口吻；页脚增加平台名与「FISCO BCOS 联盟链 + IPFS」说明；「测试币」作为演示环境币种说明保留，「课程演示版」等非正式字样已移除。
- 样式润色：首页 hero 增加渐变光晕装饰与窄屏排版（≤720px 标题 22px、操作按钮等宽），系列卡片封面改为 1:1 完整展示方形封面。
- 移动端：375×812 视口下全部页面 `scrollWidth == innerWidth`（无页面级横向溢出），宽表格在表格组件内部横向滚动。
- 本次仅改文案与样式（`App.vue`、`MarketHome.vue`、`LoginView.vue`、`RegisterView.vue` 及若干页面副标题），接口调用、路由、幂等键与购买/抽取逻辑未变。
