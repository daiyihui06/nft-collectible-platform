package com.nft.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.nft.platform.chain.ChainUnavailableException;
import com.nft.platform.domain.BoxStatus;
import com.nft.platform.domain.OrderStatus;
import com.nft.platform.domain.ReviewStatus;
import com.nft.platform.domain.TokenStatus;
import com.nft.platform.entity.Series;
import com.nft.platform.entity.Token;
import com.nft.platform.entity.User;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * REST 接口与权限集成测试（MockMvc + 真实 MySQL 8 + mock ChainService/IpfsService）：
 * <ul>
 *   <li>账号：注册 / 登录 / JWT / 实名 / 通知；统一错误格式；</li>
 *   <li>验收项 9：非管理员访问全部管理接口 403（未登录 401），未审核创作者铸造被拒；</li>
 *   <li>禁用用户不可登录与交易（已签发令牌立即失效）；</li>
 *   <li>端到端：注册 → 实名 → 申请创作者 → 审核 → 铸造 → 审核 → 集市 → 购买 → 挂牌/下架/转赠 → 统计；</li>
 *   <li>盲盒接口：建活动 → 入池 → 激活 → 公开列表/详情 → 抽取 → 抽空 ENDED。</li>
 * </ul>
 */
class ApiSecurityIntegrationTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "Passw0rd!";

    // ------------------------------------------------------------------
    // 辅助方法
    // ------------------------------------------------------------------

    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private String body(Object value) throws Exception {
        return objectMapper.writeValueAsString(value);
    }

    private String registerForToken(String username) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("username", username, "password", PASSWORD, "nickname", "昵称" + username))))
                .andExpect(status().isCreated())
                .andReturn();
        return json(result).get("token").asText();
    }

    private String loginForToken(String username, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("username", username, "password", password))))
                .andExpect(status().isOk())
                .andReturn();
        return json(result).get("token").asText();
    }

    private String adminToken() throws Exception {
        return loginForToken(bootstrapProperties.getAdminUsername(), bootstrapProperties.getAdminPassword());
    }

    private MockHttpServletRequestBuilder auth(MockHttpServletRequestBuilder builder, String token) {
        return token == null ? builder : builder.header("Authorization", "Bearer " + token);
    }

    private MvcResult getJson(String url, String token) throws Exception {
        return mockMvc.perform(auth(get(url), token)).andReturn();
    }

    private MvcResult postJson(String url, String token, Object payload) throws Exception {
        MockHttpServletRequestBuilder builder = post(url).contentType(MediaType.APPLICATION_JSON)
                .content(payload == null ? "{}" : body(payload));
        return mockMvc.perform(auth(builder, token)).andReturn();
    }

    private JsonNode okJson(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as("响应状态异常: %s", result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .isEqualTo(200);
        return json(result);
    }

    private JsonNode errorJson(MvcResult result, int expectedStatus, String expectedCode) throws Exception {
        assertThat(result.getResponse().getStatus()).isEqualTo(expectedStatus);
        JsonNode node = json(result);
        assertThat(node.get("code").asText()).isEqualTo(expectedCode);
        assertThat(node.get("message").asText()).isNotBlank();
        assertThat(node.get("timestamp").asText()).isNotBlank();
        return node;
    }

    // ------------------------------------------------------------------
    // 账号、JWT、统一错误格式
    // ------------------------------------------------------------------

    @Test
    @DisplayName("注册：返回 JWT 与用户信息（赠送 1,000,000 分、生成链上地址），响应不含密码与私钥，库内为 BCrypt 与 AES-GCM 密文")
    void registerReturnsTokenAndNeverLeaksSecrets() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("username", "alice", "password", PASSWORD, "nickname", "爱丽丝"))))
                .andExpect(status().isCreated())
                .andReturn();
        String raw = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(raw).doesNotContain("passwordHash").doesNotContain("password_hash")
                .doesNotContain("encryptedPrivateKey").doesNotContain("encrypted_private_key")
                .doesNotContain(PASSWORD);

        JsonNode node = json(result);
        assertThat(node.get("token").asText()).isNotBlank();
        JsonNode user = node.get("user");
        assertThat(user.get("username").asText()).isEqualTo("alice");
        assertThat(user.get("nickname").asText()).isEqualTo("爱丽丝");
        assertThat(user.get("role").asText()).isEqualTo("USER");
        assertThat(user.get("creatorStatus").asText()).isEqualTo("NONE");
        assertThat(user.get("kycStatus").asText()).isEqualTo("NONE");
        assertThat(user.get("balanceCents").asLong()).isEqualTo(1_000_000L);
        assertThat(user.get("chainAddress").asText()).matches("^0x[0-9a-f]{40}$");
        assertThat(user.get("disabled").asBoolean()).isFalse();

        // 数据库：密码为 BCrypt 哈希，私钥为 v1:AES-GCM 密文且不包含明文私钥
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT password_hash, encrypted_private_key, chain_address, balance_cents FROM users WHERE username = 'alice'");
        String passwordHash = (String) row.get("password_hash");
        String encryptedKey = (String) row.get("encrypted_private_key");
        assertThat(passwordHash).startsWith("$2").hasSize(60).isNotEqualTo(PASSWORD);
        assertThat(encryptedKey).startsWith("v1:").doesNotContain("4c0883a6");
        assertThat(((Number) row.get("balance_cents")).longValue()).isEqualTo(1_000_000L);
        assertThat(row.get("chain_address")).isEqualTo(user.get("chainAddress").asText());
        // BCrypt 每次加盐不同：相同密码两次哈希不同
        User second = register("alice2");
        String hash2 = jdbcTemplate.queryForObject("SELECT password_hash FROM users WHERE id = ?", String.class, second.getId());
        assertThat(hash2).isNotEqualTo(passwordHash).startsWith("$2");

        // 用户名重复 → 409 USERNAME_TAKEN，统一错误格式
        MvcResult duplicate = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("username", "alice", "password", PASSWORD, "nickname", "冒名者"))))
                .andExpect(status().isConflict())
                .andReturn();
        JsonNode err = errorJson(duplicate, 409, "USERNAME_TAKEN");
        assertThat(err.get("path").asText()).isEqualTo("/api/auth/register");

        // 参数校验失败 → 400 VALIDATION_ERROR
        MvcResult invalid = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("username", "a", "password", "123", "nickname", ""))))
                .andExpect(status().isBadRequest())
                .andReturn();
        errorJson(invalid, 400, "VALIDATION_ERROR");
        // 非法 JSON → 400 VALIDATION_ERROR
        MvcResult badJson = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON).content("{not-json"))
                .andExpect(status().isBadRequest())
                .andReturn();
        errorJson(badJson, 400, "VALIDATION_ERROR");
    }

    @Test
    @DisplayName("登录、/api/me、JWT 校验、实名提交与通知：密码错误 401（不泄露账号是否存在）、未登录 401、伪造令牌 401")
    void loginMeKycAndNotifications() throws Exception {
        String token = registerForToken("bob");

        // 密码错误与账号不存在返回同样的 401
        errorJson(postJson("/api/auth/login", null, Map.of("username", "bob", "password", "wrong-pass")), 401, "INVALID_CREDENTIALS");
        errorJson(postJson("/api/auth/login", null, Map.of("username", "ghost", "password", "whatever")), 401, "INVALID_CREDENTIALS");

        // 正确登录
        String freshToken = loginForToken("bob", PASSWORD);
        assertThat(freshToken).isNotBlank();

        // /api/me：带令牌 200
        JsonNode me = okJson(getJson("/api/me", freshToken));
        assertThat(me.get("username").asText()).isEqualTo("bob");
        assertThat(me.get("balanceCents").asLong()).isEqualTo(1_000_000L);
        assertThat(me.has("passwordHash")).isFalse();
        assertThat(me.has("encryptedPrivateKey")).isFalse();

        // 未登录、伪造令牌、篡改令牌 → 401 UNAUTHENTICATED
        errorJson(getJson("/api/me", null), 401, "UNAUTHENTICATED");
        errorJson(getJson("/api/me", token + "x"), 401, "UNAUTHENTICATED");
        errorJson(getJson("/api/me", "not.a.jwt"), 401, "UNAUTHENTICATED");
        // 公开接口无需登录
        mockMvc.perform(get("/api/market/series")).andExpect(status().isOk());
        mockMvc.perform(get("/api/blind-boxes")).andExpect(status().isOk());

        // 实名提交：NONE → PENDING，重复提交 409
        long bobId = me.get("id").asLong();
        JsonNode kyc = okJson(postJson("/api/me/kyc", freshToken, Map.of("realName", "鲍勃")));
        assertThat(kyc.get("kycStatus").asText()).isEqualTo("PENDING");
        assertThat(kyc.get("kycName").asText()).isEqualTo("鲍勃");
        errorJson(postJson("/api/me/kyc", freshToken, Map.of("realName", "鲍勃")), 409, "KYC_PENDING");
        errorJson(postJson("/api/me/kyc", freshToken, Map.of("realName", "")), 400, "VALIDATION_ERROR");
        // 实名未通过前不能购买（业务校验返回 403）
        Series series = mintApprovedSeries(approvedCreator("creator"), 10_000L, 1, 10);
        long tokenId = tokensOf(series).get(0).getTokenId();
        errorJson(postJson("/api/orders/purchase", freshToken, Map.of("tokenId", tokenId, "idempotencyKey", "kyc-not-approved")),
                403, "KYC_REQUIRED");

        // 通知：提交实名产生 1 条未读；全部已读后 read=true
        JsonNode notifications = okJson(getJson("/api/me/notifications", freshToken));
        assertThat(notifications).hasSize(1);
        assertThat(notifications.get(0).get("read").asBoolean()).isFalse();
        assertThat(notifications.get(0).get("title").asText()).contains("实名");
        JsonNode readAll = okJson(postJson("/api/me/notifications/read-all", freshToken, null));
        assertThat(readAll.get("updated").asInt()).isEqualTo(1);
        JsonNode afterRead = okJson(getJson("/api/me/notifications", freshToken));
        assertThat(afterRead.get(0).get("read").asBoolean()).isTrue();
        assertThat(okJson(postJson("/api/me/notifications/read-all", freshToken, null)).get("updated").asInt()).isZero();

        // 管理员审核实名：通过后余额与状态正确，通知申请人
        String admin = adminToken();
        JsonNode pendingKyc = okJson(getJson("/api/admin/kyc?status=PENDING", admin));
        assertThat(pendingKyc).anySatisfy(u -> {
            assertThat(u.get("id").asLong()).isEqualTo(bobId);
            assertThat(u.get("kycName").asText()).isEqualTo("鲍勃");
        });
        JsonNode reviewed = okJson(postJson("/api/admin/kyc", admin, Map.of("userId", bobId, "approved", true, "reason", "证件清晰")));
        assertThat(reviewed.get("kycStatus").asText()).isEqualTo("APPROVED");
        errorJson(postJson("/api/admin/kyc", admin, Map.of("userId", bobId, "approved", false)), 409, "KYC_NOT_PENDING");
        // 通过后购买接口不再返回 KYC_REQUIRED（这里用不存在的 token 验证已通过实名前置校验）
        errorJson(postJson("/api/orders/purchase", freshToken, Map.of("tokenId", 999_999L, "idempotencyKey", "after-kyc")),
                404, "TOKEN_NOT_FOUND");
    }

    // ------------------------------------------------------------------
    // 验收项 9：管理接口仅 ADMIN；未审核创作者不可铸造
    // ------------------------------------------------------------------

    @Test
    @DisplayName("非管理员（普通用户 / 已通过审核的创作者）访问全部管理接口均 403，未登录 401，且不产生任何数据变更")
    void adminEndpointsRequireAdminRole() throws Exception {
        String userToken = registerForToken("normaluser");
        User creator = approvedCreator("creatoruser");
        String creatorToken = loginForToken("creatoruser", PASSWORD);

        List<String[]> adminEndpoints = List.of(
                new String[]{"GET", "/api/admin/creator-applications", null},
                new String[]{"POST", "/api/admin/creator-applications", "{\"applicationId\":1,\"approved\":true}"},
                new String[]{"GET", "/api/admin/kyc", null},
                new String[]{"POST", "/api/admin/kyc", "{\"userId\":1,\"approved\":true}"},
                new String[]{"GET", "/api/admin/series/review", null},
                new String[]{"POST", "/api/admin/series/review", "{\"seriesId\":1,\"approved\":true}"},
                new String[]{"GET", "/api/admin/users", null},
                new String[]{"POST", "/api/admin/users/1/disable", "{}"},
                new String[]{"GET", "/api/admin/orders", null},
                new String[]{"GET", "/api/admin/stats", null},
                new String[]{"POST", "/api/admin/blind-boxes", "{\"name\":\"非法创建\",\"priceCents\":100}"},
                new String[]{"POST", "/api/admin/blind-boxes/1/items", "{\"items\":[{\"tokenId\":1,\"rarity\":\"COMMON\"}]}"},
                new String[]{"POST", "/api/admin/blind-boxes/1/activate", "{}"}
        );
        for (String[] endpoint : adminEndpoints) {
            String method = endpoint[0];
            String url = endpoint[1];
            String payload = endpoint[2];
            for (String token : new String[]{userToken, creatorToken}) {
                MockHttpServletRequestBuilder builder = "GET".equals(method)
                        ? get(url)
                        : post(url).contentType(MediaType.APPLICATION_JSON).content(payload);
                MvcResult result = mockMvc.perform(auth(builder, token)).andReturn();
                JsonNode err = errorJson(result, 403, "FORBIDDEN");
                assertThat(err.get("path").asText()).isEqualTo(url);
            }
            MockHttpServletRequestBuilder anonymous = "GET".equals(method)
                    ? get(url)
                    : post(url).contentType(MediaType.APPLICATION_JSON).content(payload);
            errorJson(mockMvc.perform(anonymous).andReturn(), 401, "UNAUTHENTICATED");
        }
        // 被拦截的请求没有产生任何数据变更
        assertThat(blindBoxRepository.count()).isZero();
        assertThat(reload(creator).isDisabled()).isFalse();
        assertThat(seriesRepository.count()).isZero();

        // 管理员令牌可正常访问
        String admin = adminToken();
        JsonNode stats = okJson(getJson("/api/admin/stats", admin));
        assertThat(stats.get("totalUsers").asLong()).isEqualTo(4); // admin + platform + normaluser + creatoruser
        assertThat(stats.get("approvedCreators").asLong()).isEqualTo(1);
        assertThat(stats.get("totalOrders").asLong()).isZero();
        assertThat(okJson(getJson("/api/admin/users?keyword=normal", admin)).get("totalElements").asLong()).isEqualTo(1);
        assertThat(okJson(getJson("/api/admin/orders", admin)).get("totalElements").asLong()).isZero();
        assertThat(okJson(getJson("/api/admin/creator-applications?status=PENDING", admin))).isEmpty();
        // 参数非法时的错误码
        errorJson(postJson("/api/admin/series/review", admin, Map.of("seriesId", 9999, "approved", true)), 404, "SERIES_NOT_FOUND");
        errorJson(postJson("/api/admin/blind-boxes", admin, Map.of("name", "", "priceCents", 0)), 400, "VALIDATION_ERROR");
    }

    @Test
    @DisplayName("用户禁用与解禁：禁用后不可登录、已签发令牌立即 403 ACCOUNT_DISABLED；解禁后恢复；管理员账号不可被禁用")
    void disablingUserBlocksLoginAndExistingTokens() throws Exception {
        String admin = adminToken();
        String bobToken = registerForToken("bob");
        long bobId = okJson(getJson("/api/me", bobToken)).get("id").asLong();

        // 管理员不能禁用自己 / 管理员账号 / platform 平台托管账号（同级保护）
        long adminId = okJson(getJson("/api/me", admin)).get("id").asLong();
        errorJson(postJson("/api/admin/users/" + adminId + "/disable", admin, null), 409, "CANNOT_DISABLE_ADMIN");
        User platformAccount = platform();
        errorJson(postJson("/api/admin/users/" + platformAccount.getId() + "/disable", admin, null), 409,
                "CANNOT_DISABLE_PLATFORM");
        errorJson(postJson("/api/admin/users/" + platformAccount.getId() + "/disable", admin, Map.of("disabled", true)), 409,
                "CANNOT_DISABLE_PLATFORM");
        assertThat(reload(platformAccount).isDisabled()).isFalse();

        // 禁用 bob（不传 disabled 默认 true）
        JsonNode disabled = okJson(postJson("/api/admin/users/" + bobId + "/disable", admin, null));
        assertThat(disabled.get("disabled").asBoolean()).isTrue();
        assertThat(reload(userRepository.findById(bobId).orElseThrow()).isDisabled()).isTrue();

        // 已签发令牌立即失效：访问任何受保护接口 403 ACCOUNT_DISABLED，公开接口仍可访问
        JsonNode denied = errorJson(getJson("/api/me", bobToken), 403, "ACCOUNT_DISABLED");
        assertThat(denied.get("path").asText()).isEqualTo("/api/me");
        errorJson(getJson("/api/my/tokens", bobToken), 403, "ACCOUNT_DISABLED");
        errorJson(postJson("/api/orders/purchase", bobToken, Map.of("tokenId", 1, "idempotencyKey", "disabled-buy")), 403, "ACCOUNT_DISABLED");
        mockMvc.perform(get("/api/market/series")).andExpect(status().isOk());

        // 禁用后即使密码正确也不能登录
        errorJson(postJson("/api/auth/login", null, Map.of("username", "bob", "password", PASSWORD)), 403, "ACCOUNT_DISABLED");
        // 密码错误仍统一 401（不暴露禁用状态）
        errorJson(postJson("/api/auth/login", null, Map.of("username", "bob", "password", "wrong")), 401, "INVALID_CREDENTIALS");

        // 解禁：令牌恢复可用，可重新登录
        JsonNode enabled = okJson(postJson("/api/admin/users/" + bobId + "/disable", admin, Map.of("disabled", false)));
        assertThat(enabled.get("disabled").asBoolean()).isFalse();
        assertThat(okJson(getJson("/api/me", bobToken)).get("username").asText()).isEqualTo("bob");
        assertThat(loginForToken("bob", PASSWORD)).isNotBlank();
    }

    @Test
    @DisplayName("未审核创作者通过接口铸造被拒绝（403 CREATOR_NOT_APPROVED）；未登录 401；缺少表单字段 400；非 multipart 415/400")
    void unapprovedCreatorMintRejectedViaApi() throws Exception {
        String token = registerForToken("nocreator");
        long userId = okJson(getJson("/api/me", token)).get("id").asLong();
        // 只通过实名，不通过创作者申请
        jdbcTemplate.update("UPDATE users SET kyc_status = 'APPROVED', kyc_name = '测试' WHERE id = ?", userId);

        MockMultipartFile image = pngFile();
        MvcResult rejected = mockMvc.perform(multipart("/api/creator/mint").file(image)
                        .param("name", "无资格铸造").param("category", "分类").param("description", "描述")
                        .param("priceCents", "10000").param("editionCount", "1").param("royaltyPercent", "10")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden())
                .andReturn();
        JsonNode err = errorJson(rejected, 403, "CREATOR_NOT_APPROVED");
        assertThat(err.get("path").asText()).isEqualTo("/api/creator/mint");
        assertThat(seriesRepository.count()).isZero();

        // 未登录 → 401
        mockMvc.perform(multipart("/api/creator/mint").file(pngFile())
                        .param("name", "x").param("category", "x").param("description", "x")
                        .param("priceCents", "1").param("editionCount", "1").param("royaltyPercent", "0"))
                .andExpect(status().isUnauthorized());

        // 已通过创作者审核，但缺少表单字段 → 400 VALIDATION_ERROR
        jdbcTemplate.update("UPDATE users SET creator_status = 'APPROVED' WHERE id = ?", userId);
        MvcResult missing = mockMvc.perform(multipart("/api/creator/mint").file(pngFile())
                        .param("name", "缺少字段").param("category", "分类").param("description", "描述")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andReturn();
        errorJson(missing, 400, "VALIDATION_ERROR");

        // 非图片文件 → 400 INVALID_IMAGE_TYPE
        MockMultipartFile fake = new MockMultipartFile("image", "fake.png", "image/png", "hello".getBytes(StandardCharsets.UTF_8));
        MvcResult badImage = mockMvc.perform(multipart("/api/creator/mint").file(fake)
                        .param("name", "假图").param("category", "分类").param("description", "描述")
                        .param("priceCents", "10000").param("editionCount", "1").param("royaltyPercent", "10")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andReturn();
        errorJson(badImage, 400, "INVALID_IMAGE_TYPE");
        assertThat(seriesRepository.count()).isZero();
    }

    // ------------------------------------------------------------------
    // 端到端：铸造 → 审核 → 集市 → 购买 → 挂牌/下架/转赠 → 收益 → 统计
    // ------------------------------------------------------------------

    @Test
    @DisplayName("端到端接口流程：创作者注册→实名→申请→审核→铸造 2 份→系列审核→集市→链上详情→购买→挂牌/下架/转赠→收益/订单/通知/统计/链状态")
    void endToEndMintReviewPurchaseFlow() throws Exception {
        String admin = adminToken();

        // ---- 创作者：注册 → 实名 → 申请 ----
        String creatorToken = registerForToken("apicreator");
        JsonNode creatorMe = okJson(getJson("/api/me", creatorToken));
        long creatorId = creatorMe.get("id").asLong();
        String creatorAddress = creatorMe.get("chainAddress").asText();

        okJson(postJson("/api/me/kyc", creatorToken, Map.of("realName", "创作者甲")));
        MvcResult applyResult = postJson("/api/creator/apply", creatorToken, Map.of("reason", "原创数字艺术作者"));
        assertThat(applyResult.getResponse().getStatus()).isEqualTo(201);
        JsonNode applied = json(applyResult);
        assertThat(applied.get("status").asText()).isEqualTo("PENDING");
        long applicationId = applied.get("id").asLong();
        // 重复申请 → 409
        errorJson(postJson("/api/creator/apply", creatorToken, Map.of("reason", "重复申请")), 409, "CREATOR_APPLICATION_PENDING");
        // 审核通过前铸造 → 403
        mockMvc.perform(multipart("/api/creator/mint").file(pngFile())
                        .param("name", "抢先铸造").param("category", "分类").param("description", "描述")
                        .param("priceCents", "10000").param("editionCount", "1").param("royaltyPercent", "10")
                        .header("Authorization", "Bearer " + creatorToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CREATOR_NOT_APPROVED"));

        // ---- 管理员：审核实名与创作者申请 ----
        JsonNode reviewedApp = okJson(postJson("/api/admin/creator-applications", admin,
                Map.of("applicationId", applicationId, "approved", true, "reason", "通过")));
        assertThat(reviewedApp.get("status").asText()).isEqualTo("APPROVED");
        JsonNode reviewedKyc = okJson(postJson("/api/admin/kyc", admin,
                Map.of("userId", creatorId, "approved", true, "reason", "通过")));
        assertThat(reviewedKyc.get("kycStatus").asText()).isEqualTo("APPROVED");
        assertThat(okJson(getJson("/api/me", creatorToken)).get("creatorStatus").asText()).isEqualTo("APPROVED");

        // ---- 创作者：铸造 2 份（multipart） ----
        MvcResult mintResult = mockMvc.perform(multipart("/api/creator/mint").file(pngFile())
                        .param("name", "API 系列").param("category", "数字艺术").param("description", "端到端测试系列")
                        .param("priceCents", "10000").param("editionCount", "2").param("royaltyPercent", "10")
                        .header("Authorization", "Bearer " + creatorToken))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode minted = json(mintResult);
        long seriesId = minted.get("id").asLong();
        assertThat(minted.get("reviewStatus").asText()).isEqualTo("PENDING");
        assertThat(minted.get("tokens")).hasSize(2);
        JsonNode firstToken = minted.get("tokens").get(0);
        JsonNode secondToken = minted.get("tokens").get(1);
        long tokenId = firstToken.get("tokenId").asLong();
        long tokenPk = firstToken.get("id").asLong();
        assertThat(firstToken.get("status").asText()).isEqualTo("PENDING_REVIEW");
        assertThat(secondToken.get("tokenId").asLong()).isNotEqualTo(tokenId);

        // 创作者系列列表
        JsonNode mySeries = okJson(getJson("/api/creator/series", creatorToken));
        assertThat(mySeries).hasSize(1);
        assertThat(mySeries.get(0).get("tokens")).hasSize(2);

        // ---- 买家：注册 → 实名提交（管理员待会儿审核） ----
        String buyerToken = registerForToken("apibuyer");
        JsonNode buyerMe = okJson(getJson("/api/me", buyerToken));
        long buyerId = buyerMe.get("id").asLong();
        String buyerAddress = buyerMe.get("chainAddress").asText();
        okJson(postJson("/api/me/kyc", buyerToken, Map.of("realName", "买家乙")));
        okJson(postJson("/api/admin/kyc", admin, Map.of("userId", buyerId, "approved", true)));

        // ---- 审核前：集市看不到；购买 409 ----
        assertThat(okJson(getJson("/api/market/series", null)).get("totalElements").asLong()).isZero();
        JsonNode earlyBuy = errorJson(postJson("/api/orders/purchase", buyerToken,
                Map.of("tokenId", tokenId, "idempotencyKey", "api-early-buy")), 409, "TOKEN_NOT_ON_SALE");
        assertThat(earlyBuy.get("path").asText()).isEqualTo("/api/orders/purchase");
        assertThat(balanceOf(buyerId)).isEqualTo(1_000_000L);
        errorJson(getJson("/api/market/series/" + seriesId, null), 404, "SERIES_NOT_FOUND");

        // ---- 管理员：待审核列表与审核通过 ----
        JsonNode reviewList = okJson(getJson("/api/admin/series/review", admin));
        assertThat(reviewList).hasSize(1);
        assertThat(reviewList.get(0).get("id").asLong()).isEqualTo(seriesId);
        JsonNode reviewedSeries = okJson(postJson("/api/admin/series/review", admin,
                Map.of("seriesId", seriesId, "approved", true, "reason", "内容合规")));
        assertThat(reviewedSeries.get("reviewStatus").asText()).isEqualTo("APPROVED");
        assertThat(reviewedSeries.get("tokens")).allSatisfy(t -> assertThat(t.get("status").asText()).isEqualTo("ON_SALE"));
        // 重复审核 → 409
        errorJson(postJson("/api/admin/series/review", admin, Map.of("seriesId", seriesId, "approved", false)), 409, "SERIES_NOT_PENDING");

        // ---- 集市（公开） ----
        JsonNode marketPage = okJson(getJson("/api/market/series?sort=price_asc&page=0&size=10", null));
        assertThat(marketPage.get("totalElements").asLong()).isEqualTo(1);
        JsonNode summary = marketPage.get("content").get(0);
        assertThat(summary.get("name").asText()).isEqualTo("API 系列");
        assertThat(summary.get("remainingCount").asLong()).isEqualTo(2);
        assertThat(summary.get("creator").get("username").asText()).isEqualTo("apicreator");
        assertThat(summary.get("priceCents").asLong()).isEqualTo(10_000L);
        assertThat(okJson(getJson("/api/market/series?keyword=api&category=数字艺术", null)).get("totalElements").asLong()).isEqualTo(1);
        assertThat(okJson(getJson("/api/market/series?keyword=不存在", null)).get("totalElements").asLong()).isZero();
        errorJson(getJson("/api/market/series?sort=hot", null), 400, "VALIDATION_ERROR");

        // 系列详情：实时链上信息（totalSupply、getToken）
        doReturn(1002L).when(chainService).totalSupply();
        doReturn(chainToken(tokenId, creatorAddress, creatorAddress, "bafy-image")).when(chainService).getToken(tokenId);
        doReturn(chainToken(secondToken.get("tokenId").asLong(), creatorAddress, creatorAddress, "bafy-image")).when(chainService).getToken(secondToken.get("tokenId").asLong());
        JsonNode detail = okJson(getJson("/api/market/series/" + seriesId, null));
        assertThat(detail.get("remainingCount").asLong()).isEqualTo(2);
        assertThat(detail.get("tokens")).hasSize(2);
        assertThat(detail.get("chain").get("contractAddress").asText()).isEqualTo(CONTRACT_ADDRESS);
        assertThat(detail.get("chain").get("groupId").asText()).isEqualTo("group0");
        assertThat(detail.get("chain").get("onChainTotalSupply").asLong()).isEqualTo(1002L);
        assertThat(detail.get("chain").get("tokens")).hasSize(2);
        assertThat(detail.get("transferHistory")).hasSize(2);
        assertThat(detail.get("transferHistory").get(0).get("recordType").asText()).isEqualTo("MINT");

        // 单份藏品详情以链上 ownerOf 为准
        doReturn(creatorAddress).when(chainService).ownerOf(tokenId);
        JsonNode tokenDetail = okJson(getJson("/api/market/tokens/" + tokenId, null));
        assertThat(tokenDetail.get("chainOwner").asText()).isEqualTo(creatorAddress);
        assertThat(tokenDetail.get("status").asText()).isEqualTo("ON_SALE");
        assertThat(tokenDetail.get("owner").get("username").asText()).isEqualTo("apicreator");

        // ---- 购买 ----
        JsonNode purchase = okJson(postJson("/api/orders/purchase", buyerToken,
                Map.of("tokenId", tokenId, "idempotencyKey", "api-order-1")));
        assertThat(purchase.get("status").asText()).isEqualTo("COMPLETED");
        assertThat(purchase.get("orderType").asText()).isEqualTo("PRIMARY");
        assertThat(purchase.get("amountCents").asLong()).isEqualTo(10_000L);
        assertThat(purchase.get("feeCents").asLong()).isEqualTo(500L);
        assertThat(purchase.get("royaltyCents").asLong()).isZero();
        assertThat(purchase.get("sellerIncomeCents").asLong()).isEqualTo(9_500L);
        assertThat(purchase.get("txHash").asText()).matches("^0x[0-9a-f]{64}$");
        assertThat(purchase.get("blockNumber").asLong()).isEqualTo(200L);
        long orderId = purchase.get("orderId").asLong();
        // 重复幂等键 → 409，不重复扣款
        JsonNode dup = errorJson(postJson("/api/orders/purchase", buyerToken,
                Map.of("tokenId", tokenId, "idempotencyKey", "api-order-1")), 409, "DUPLICATE_IDEMPOTENCY_KEY");
        assertThat(dup.get("path").asText()).isEqualTo("/api/orders/purchase");
        assertThat(balanceOf(buyerId)).isEqualTo(990_000L);
        assertThat(balanceOf(creatorId)).isEqualTo(1_009_500L);
        assertThat(balanceOf(platform().getId())).isEqualTo(500L);

        // 购买后：链上 ownerOf 已是买家，藏品详情 owner 为买家
        doReturn(buyerAddress).when(chainService).ownerOf(tokenId);
        JsonNode tokenDetailAfter = okJson(getJson("/api/market/tokens/" + tokenId, null));
        assertThat(tokenDetailAfter.get("status").asText()).isEqualTo("OWNED");
        assertThat(tokenDetailAfter.get("owner").get("username").asText()).isEqualTo("apibuyer");
        assertThat(tokenDetailAfter.get("chainOwner").asText()).isEqualTo(buyerAddress);

        // ---- 我的藏品 / 我的订单 ----
        JsonNode myTokens = okJson(getJson("/api/my/tokens", buyerToken));
        assertThat(myTokens).hasSize(1);
        assertThat(myTokens.get(0).get("id").asLong()).isEqualTo(tokenPk);
        assertThat(myTokens.get(0).get("status").asText()).isEqualTo("OWNED");
        assertThat(myTokens.get(0).get("seriesName").asText()).isEqualTo("API 系列");

        JsonNode buyerOrders = okJson(getJson("/api/my/orders", buyerToken));
        assertThat(buyerOrders.get("totalElements").asLong()).isEqualTo(1);
        assertThat(buyerOrders.get("content").get(0).get("id").asLong()).isEqualTo(orderId);
        assertThat(buyerOrders.get("content").get(0).get("txHash").asText()).isEqualTo(purchase.get("txHash").asText());
        JsonNode sellerOrders = okJson(getJson("/api/my/orders", creatorToken));
        assertThat(sellerOrders.get("totalElements").asLong()).isEqualTo(1);

        // ---- 挂牌 → LISTED 不可转赠 → 下架 → 转赠成功 ----
        JsonNode listed = okJson(postJson("/api/my/tokens/" + tokenPk + "/list", buyerToken, Map.of("priceCents", 20_000L)));
        assertThat(listed.get("status").asText()).isEqualTo("LISTED");
        assertThat(listed.get("resalePriceCents").asLong()).isEqualTo(20_000L);
        errorJson(postJson("/api/my/tokens/" + tokenPk + "/list", buyerToken, Map.of("priceCents", 0)), 400, "VALIDATION_ERROR");
        errorJson(postJson("/api/my/tokens/" + tokenPk + "/gift", buyerToken, Map.of("toUsername", "apicreator")), 409, "TOKEN_NOT_GIFTABLE");
        // 卖家 / 其他用户不能操作买家的藏品
        errorJson(postJson("/api/my/tokens/" + tokenPk + "/unlist", creatorToken, null), 403, "NOT_TOKEN_OWNER");

        JsonNode unlisted = okJson(postJson("/api/my/tokens/" + tokenPk + "/unlist", buyerToken, null));
        assertThat(unlisted.get("status").asText()).isEqualTo("OWNED");
        assertThat(unlisted.get("resalePriceCents").isNull()).isTrue();

        JsonNode gift = okJson(postJson("/api/my/tokens/" + tokenPk + "/gift", buyerToken, Map.of("toUsername", "apicreator")));
        assertThat(gift.get("recordType").asText()).isEqualTo("GIFT");
        assertThat(gift.get("fromUsername").asText()).isEqualTo("apibuyer");
        assertThat(gift.get("toUsername").asText()).isEqualTo("apicreator");
        assertThat(gift.get("txHash").asText()).matches("^0x[0-9a-f]{64}$");
        assertThat(gift.get("status").asText()).isEqualTo("OWNED");
        assertThat(okJson(getJson("/api/my/tokens", buyerToken))).isEmpty();
        assertThat(okJson(getJson("/api/my/tokens", creatorToken))).hasSize(1);
        // 转赠后链上持有者变为创作者
        doReturn(creatorAddress).when(chainService).ownerOf(tokenId);
        assertThat(okJson(getJson("/api/market/tokens/" + tokenId, null)).get("owner").get("username").asText())
                .isEqualTo("apicreator");

        // ---- 创作者收益 ----
        JsonNode sales = okJson(getJson("/api/creator/sales", creatorToken));
        assertThat(sales.get("totalIncomeCents").asLong()).isEqualTo(9_500L);
        assertThat(sales.get("sales")).hasSize(1);
        assertThat(sales.get("sales").get(0).get("orderType").asText()).isEqualTo("PRIMARY");
        assertThat(sales.get("sales").get(0).get("creatorIncomeCents").asLong()).isEqualTo(9_500L);

        // ---- 通知 ----
        JsonNode buyerNotifications = okJson(getJson("/api/me/notifications", buyerToken));
        assertThat(buyerNotifications.size()).isGreaterThanOrEqualTo(2); // 购买成功 + 转赠成功 (+ 实名通过)
        assertThat(buyerNotifications).anySatisfy(n -> assertThat(n.get("title").asText()).isEqualTo("购买成功"));
        assertThat(okJson(postJson("/api/me/notifications/read-all", buyerToken, null)).get("updated").asInt())
                .isEqualTo(buyerNotifications.size());

        // ---- 管理后台：订单、统计 ----
        JsonNode adminOrders = okJson(getJson("/api/admin/orders?status=COMPLETED&type=PRIMARY", admin));
        assertThat(adminOrders.get("totalElements").asLong()).isEqualTo(1);
        assertThat(adminOrders.get("content").get(0).get("id").asLong()).isEqualTo(orderId);
        assertThat(adminOrders.get("content").get(0).get("buyerUsername").asText()).isEqualTo("apibuyer");
        assertThat(okJson(getJson("/api/admin/orders?status=FAILED", admin)).get("totalElements").asLong()).isZero();

        JsonNode stats = okJson(getJson("/api/admin/stats", admin));
        assertThat(stats.get("totalOrders").asLong()).isEqualTo(1);
        assertThat(stats.get("completedOrders").asLong()).isEqualTo(1);
        assertThat(stats.get("processingOrders").asLong()).isZero();
        assertThat(stats.get("failedOrders").asLong()).isZero();
        assertThat(stats.get("completedVolumeCents").asLong()).isEqualTo(10_000L);
        assertThat(stats.get("completedFeeCents").asLong()).isEqualTo(500L);
        assertThat(stats.get("completedRoyaltyCents").asLong()).isZero();
        assertThat(stats.get("completedSellerIncomeCents").asLong()).isEqualTo(9_500L);
        assertThat(stats.get("seriesByStatus").get("APPROVED").asLong()).isEqualTo(1);
        assertThat(stats.get("tokensByStatus").get("OWNED").asLong()).isEqualTo(1);
        assertThat(stats.get("tokensByStatus").get("ON_SALE").asLong()).isEqualTo(1);
        assertThat(stats.get("ordersByType").get("PRIMARY").asLong()).isEqualTo(1);
        assertThat(stats.get("approvedCreators").asLong()).isEqualTo(1);

        // ---- 链状态（公开） ----
        JsonNode chainStatus = okJson(getJson("/api/chain/status", null));
        assertThat(chainStatus.get("blockNumber").asLong()).isEqualTo(1234L);
        assertThat(chainStatus.get("nodeCount").asInt()).isEqualTo(4);
        assertThat(chainStatus.get("contractAddress").asText()).isEqualTo(CONTRACT_ADDRESS);
        assertThat(chainStatus.get("totalSupply").asLong()).isEqualTo(1002L);
        assertThat(chainStatus.get("groupId").asText()).isEqualTo("group0");

        // 链不可达：503 CHAIN_UNAVAILABLE（不静默降级）
        doThrow(new ChainUnavailableException("all nodes unreachable")).when(chainService).getBlockNumber();
        doThrow(new ChainUnavailableException("all nodes unreachable")).when(chainService).totalSupply();
        doThrow(new ChainUnavailableException("all nodes unreachable")).when(chainService).ownerOf(tokenId);
        errorJson(getJson("/api/chain/status", null), 503, "CHAIN_UNAVAILABLE");
        errorJson(getJson("/api/market/series/" + seriesId, null), 503, "CHAIN_UNAVAILABLE");
        errorJson(getJson("/api/market/tokens/" + tokenId, null), 503, "CHAIN_UNAVAILABLE");
    }

    // ------------------------------------------------------------------
    // 盲盒接口
    // ------------------------------------------------------------------

    @Test
    @DisplayName("盲盒接口全流程：建活动→入池→激活→公开列表/详情→未实名拒绝→抽取→重复幂等键 409→第二人抽空 ENDED→再抽 409")
    void blindBoxApiFlow() throws Exception {
        String admin = adminToken();
        User creator = approvedCreator("bbcreator");
        User buyer = kycUser("bbbuyer");
        String buyerToken = loginForToken("bbbuyer", PASSWORD);
        Series series = mintApprovedSeries(creator, 10_000L, 2, 10);
        List<Token> tokens = tokensOf(series);
        long t1 = tokens.get(0).getTokenId();
        long t2 = tokens.get(1).getTokenId();

        // 建活动 → 201 DRAFT
        MvcResult created = mockMvc.perform(auth(post("/api/admin/blind-boxes").contentType(MediaType.APPLICATION_JSON)
                        .content(body(Map.of("name", "API 盲盒", "priceCents", 5_000L))), admin))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode box = json(created);
        long boxId = box.get("id").asLong();
        assertThat(box.get("status").asText()).isEqualTo("DRAFT");
        assertThat(box.get("priceCents").asLong()).isEqualTo(5_000L);
        assertThat(box.get("remainingItems").asLong()).isZero();

        // DRAFT 不对外可见
        assertThat(okJson(getJson("/api/blind-boxes", null))).isEmpty();
        errorJson(getJson("/api/blind-boxes/" + boxId, null), 404, "BOX_NOT_FOUND");

        // 入池 2 件
        JsonNode withItems = okJson(postJson("/api/admin/blind-boxes/" + boxId + "/items", admin,
                Map.of("items", List.of(Map.of("tokenId", t1, "rarity", "RARE"), Map.of("tokenId", t2, "rarity", "COMMON")))));
        assertThat(withItems.get("status").asText()).isEqualTo("DRAFT");
        assertThat(withItems.get("totalItems").asLong()).isEqualTo(2);
        assertThat(withItems.get("remainingItems").asLong()).isEqualTo(2);
        assertThat(withItems.get("pool")).hasSize(2);
        assertThat(withItems.get("items")).hasSize(2);
        // 奖品仅公开 tokenId / 稀有度 / 状态，不泄露抽取人等内部信息
        assertThat(withItems.get("items").get(0).has("drawnBy")).isFalse();

        // 激活 → ACTIVE，公开可见
        JsonNode activated = okJson(postJson("/api/admin/blind-boxes/" + boxId + "/activate", admin, null));
        assertThat(activated.get("status").asText()).isEqualTo("ACTIVE");
        JsonNode boxes = okJson(getJson("/api/blind-boxes", null));
        assertThat(boxes).hasSize(1);
        assertThat(boxes.get(0).get("id").asLong()).isEqualTo(boxId);
        assertThat(boxes.get(0).get("status").asText()).isEqualTo("ACTIVE");
        assertThat(boxes.get(0).get("remainingItems").asLong()).isEqualTo(2);
        JsonNode publicDetail = okJson(getJson("/api/blind-boxes/" + boxId, null));
        assertThat(publicDetail.get("remainingItems").asLong()).isEqualTo(2);
        assertThat(publicDetail.get("pool")).hasSize(2);
        assertThat(publicDetail.get("pool")).anySatisfy(p -> {
            assertThat(p.get("rarity").asText()).isEqualTo("RARE");
            assertThat(p.get("total").asLong()).isEqualTo(1);
            assertThat(p.get("remaining").asLong()).isEqualTo(1);
        });

        // 未实名用户抽取 → 403 KYC_REQUIRED
        String noKycToken = registerForToken("bbnokyc");
        errorJson(postJson("/api/blind-boxes/" + boxId + "/draw", noKycToken, Map.of("idempotencyKey", "api-draw-nokyc")),
                403, "KYC_REQUIRED");
        // 未登录抽取 → 401
        errorJson(postJson("/api/blind-boxes/" + boxId + "/draw", null, Map.of("idempotencyKey", "api-draw-anon")),
                401, "UNAUTHENTICATED");

        // 买家抽取（第一次）
        JsonNode draw1 = okJson(postJson("/api/blind-boxes/" + boxId + "/draw", buyerToken, Map.of("idempotencyKey", "api-draw-1")));
        long drawnToken = draw1.get("tokenId").asLong();
        assertThat(drawnToken).isIn(t1, t2);
        assertThat(draw1.get("boxId").asLong()).isEqualTo(boxId);
        assertThat(draw1.get("seriesId").asLong()).isEqualTo(series.getId());
        assertThat(draw1.get("seriesName").asText()).isEqualTo(series.getName());
        assertThat(draw1.get("status").asText()).isEqualTo("COMPLETED");
        assertThat(draw1.get("amountCents").asLong()).isEqualTo(5_000L);
        assertThat(draw1.get("feeCents").asLong()).isEqualTo(250L);
        assertThat(draw1.get("royaltyCents").asLong()).isZero();
        assertThat(draw1.get("sellerIncomeCents").asLong()).isEqualTo(4_750L);
        assertThat(draw1.get("txHash").asText()).matches("^0x[0-9a-f]{64}$");
        assertThat(draw1.get("remainingItems").asLong()).isEqualTo(1);
        assertThat(draw1.get("boxStatus").asText()).isEqualTo("ACTIVE");
        assertThat(draw1.get("rarity").asText()).isNotBlank();
        long drawOrderId = draw1.get("orderId").asLong();

        // 重复幂等键 → 409，不重复扣款
        errorJson(postJson("/api/blind-boxes/" + boxId + "/draw", buyerToken, Map.of("idempotencyKey", "api-draw-1")),
                409, "DUPLICATE_IDEMPOTENCY_KEY");
        assertThat(balanceOf(buyer.getId())).isEqualTo(995_000L);

        // 第二位买家抽走最后一件 → 抽空自动 ENDED
        User buyer2 = kycUser("bbbuyer2");
        String buyer2Token = loginForToken("bbbuyer2", PASSWORD);
        JsonNode draw2 = okJson(postJson("/api/blind-boxes/" + boxId + "/draw", buyer2Token, Map.of("idempotencyKey", "api-draw-2")));
        long drawnToken2 = draw2.get("tokenId").asLong();
        assertThat(drawnToken2).isNotEqualTo(drawnToken).isIn(t1, t2);
        assertThat(draw2.get("remainingItems").asLong()).isZero();
        assertThat(draw2.get("boxStatus").asText()).isEqualTo("ENDED");
        assertThat(draw2.get("status").asText()).isEqualTo("COMPLETED");
        assertThat(balanceOf(buyer2.getId())).isEqualTo(995_000L);

        // 公开列表 / 详情显示 ENDED 与剩余 0
        JsonNode endedList = okJson(getJson("/api/blind-boxes", null));
        assertThat(endedList.get(0).get("status").asText()).isEqualTo("ENDED");
        assertThat(endedList.get(0).get("remainingItems").asLong()).isZero();
        JsonNode endedDetail = okJson(getJson("/api/blind-boxes/" + boxId, null));
        assertThat(endedDetail.get("status").asText()).isEqualTo("ENDED");
        assertThat(endedDetail.get("remainingItems").asLong()).isZero();
        assertThat(endedDetail.get("pool")).allSatisfy(p -> assertThat(p.get("remaining").asLong()).isZero());
        assertThat(endedDetail.get("items")).allSatisfy(i -> assertThat(i.get("status").asText()).isEqualTo("DRAWN"));

        // 抽空后再抽 → 409 BOX_ENDED
        errorJson(postJson("/api/blind-boxes/" + boxId + "/draw", buyerToken, Map.of("idempotencyKey", "api-draw-3")),
                409, "BOX_ENDED");
        assertThat(balanceOf(buyer.getId())).isEqualTo(995_000L);

        // 分账：创作者 2 × 4750，平台 2 × 250
        assertThat(balanceOf(creator.getId())).isEqualTo(1_000_000L + 9_500L);
        assertThat(balanceOf(platform().getId())).isEqualTo(500L);

        // 盲盒订单在 /api/my/orders 与后台订单列表中可见
        assertThat(okJson(getJson("/api/my/orders", buyerToken)).get("content").get(0).get("id").asLong()).isEqualTo(drawOrderId);
        assertThat(okJson(getJson("/api/my/orders", buyerToken)).get("content").get(0).get("orderType").asText()).isEqualTo("BLIND_BOX");
        JsonNode blindOrders = okJson(getJson("/api/admin/orders?type=BLIND_BOX", admin));
        assertThat(blindOrders.get("totalElements").asLong()).isEqualTo(2);
        JsonNode stats = okJson(getJson("/api/admin/stats", admin));
        assertThat(stats.get("blindBoxCount").asLong()).isEqualTo(1);
        assertThat(stats.get("completedVolumeCents").asLong()).isEqualTo(10_000L);
        assertThat(stats.get("completedFeeCents").asLong()).isEqualTo(500L);
        assertThat(stats.get("completedRoyaltyCents").asLong()).isZero();
        assertThat(stats.get("completedSellerIncomeCents").asLong()).isEqualTo(9_500L);
        assertThat(stats.get("ordersByType").get("BLIND_BOX").asLong()).isEqualTo(2);
        assertThat(stats.get("tokensByStatus").get("OWNED").asLong()).isEqualTo(2);
        assertThat(stats.get("tokensByStatus").get("IN_BLIND_BOX").asLong()).isZero();
    }
}
