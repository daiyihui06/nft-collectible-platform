# NFT 数字藏品平台（岭南数字藏品平台）

基于 FISCO BCOS 联盟链 + IPFS 的 NFT 数字藏品平台课程项目。创作者铸造上链、管理员审核上架、用户用模拟余额购买 / 转赠 / 挂牌转售、盲盒抽取，所有权变化在链上留痕，图片与元数据存 IPFS，业务数据存 MySQL。

## 功能

- 三种角色：普通用户、创作者（申请后管理员审核开通）、管理员
- 集市浏览、搜索、分类筛选、价格排序；藏品详情展示 tokenId、合约地址、CID、元数据哈希、链上持有者（`ownerOf` 实时校验）与流转历史
- 铸造：图片与元数据进 IPFS，每份藏品链上独立 tokenId，审核通过才上架
- 购买 / 转售分账：平台 5% 手续费、原创作者版税、卖家得剩余；金额全程整数「分」
- 盲盒：奖池构成与剩余公开，概率即剩余占比，链上转移成功后揭晓
- 一致性设计：抢占锁定 → 冻结货款 → 链上转移 → 分账定稿；链中断时订单冻结，恢复后启动对账自动退款或发货，不钱货两失；购买与抽盒支持幂等键防重复扣款
- 链状态页：节点数、区块高度、合约地址、总发行量实时刷新

## 技术栈

| 层 | 技术 |
| --- | --- |
| 合约 | Solidity 0.8.11，`CollectibleRegistry`（只管所有权：mint / transfer / ownerOf / getToken / totalSupply） |
| 链 | FISCO BCOS 3.16.4（四节点联盟链），Java SDK 3.8.0 |
| 后端 | Java 17、Spring Boot 3.5.16、Spring Data JPA、MySQL 8、JWT、BCrypt、AES-256-GCM 私钥加密 |
| 前端 | Vue 3、Vite、Vue Router、Axios、Element Plus（中文） |
| 存储 | IPFS Kubo（图片与元数据），MySQL（业务数据） |

## 目录

```
contracts/   智能合约 CollectibleRegistry.sol
backend/     Spring Boot 后端（含 67 个测试，见 backend/README.md）
frontend/    Vue 3 前端（见 frontend/README.md）
```

## 运行说明

需要自备 FISCO BCOS 3.x 链、Kubo IPFS、MySQL 8。部署合约后把合约地址与各密钥通过环境变量注入后端（模板见 `backend/src/main/resources/application.yml` 与 `backend/config/config-example.toml`），前端按 `frontend/.env.example` 配置。密钥切勿写进代码或提交到仓库。

## 说明

课程演示项目：余额为模拟测试币，不涉及真实货币；用户链上私钥由后端加密托管（真实产品应由用户自管私钥）。不含真实支付、真人脸实名、提现等功能。
