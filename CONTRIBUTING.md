# Contributing

欢迎一起改进这个 NFT 数字藏品平台（FISCO BCOS + IPFS + Spring Boot + Vue 3）。

- 提想法/报问题：开 Issue，写清场景与期望。
- 认领任务：看 `good first issue` 标签，留言认领再动手。
- 提代码：Fork 开分支，PR 说明改动与验证方式；后端改动请跑通测试（`mvn test`，需本地 MySQL）。
- 硬约束：链/IPFS 不可用必须明确报错，禁止 mock 成功、伪造 tx_hash、静默降级；密钥只走环境变量，不进代码。
