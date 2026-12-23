package com.nft.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nft.platform.chain.ChainService;
import com.nft.platform.chain.ChainToken;
import com.nft.platform.chain.ChainTxResult;
import com.nft.platform.chain.MintTxResult;
import com.nft.platform.config.BootstrapProperties;
import com.nft.platform.domain.ReviewStatus;
import com.nft.platform.domain.TokenStatus;
import com.nft.platform.dto.AdminDtos;
import com.nft.platform.dto.AuthDtos;
import com.nft.platform.dto.CreatorDtos;
import com.nft.platform.entity.Series;
import com.nft.platform.entity.Token;
import com.nft.platform.entity.User;
import com.nft.platform.ipfs.IpfsService;
import com.nft.platform.repository.BlindBoxItemRepository;
import com.nft.platform.repository.BlindBoxRepository;
import com.nft.platform.repository.CreatorApplicationRepository;
import com.nft.platform.repository.NotificationRepository;
import com.nft.platform.repository.OrderRepository;
import com.nft.platform.repository.SeriesRepository;
import com.nft.platform.repository.TokenRepository;
import com.nft.platform.repository.TransferRecordRepository;
import com.nft.platform.repository.UserRepository;
import com.nft.platform.service.AdminService;
import com.nft.platform.service.AuthService;
import com.nft.platform.service.BlindBoxService;
import com.nft.platform.service.CreatorService;
import com.nft.platform.service.MarketService;
import com.nft.platform.service.MintService;
import com.nft.platform.service.NotificationService;
import com.nft.platform.service.PurchaseService;
import com.nft.platform.service.RecoveryService;
import com.nft.platform.service.ReviewService;
import com.nft.platform.service.TokenService;
import com.nft.platform.service.WalletService;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 集成测试基类：
 * <ul>
 *   <li>完整 Spring 上下文 + 真实 MySQL 8（profile: test，见 application-test.yml，禁止 H2）；</li>
 *   <li>ChainService 与 IpfsService 用 Mockito mock 替换（测试不连接真实链节点 / IPFS 节点）；</li>
 *   <li>每个测试前清空业务表并重置预置账号 admin / platform，重新设置默认 mock 行为；</li>
 *   <li>提供注册、实名、创作者、铸造并审核通过等测试数据构造辅助方法（尽量走真实业务流程）。</li>
 * </ul>
 * 注意：真实 FISCO BCOS 链、真实 Kubo IPFS、真实 FISCO BCOS Java SDK 调用均未被本测试套件覆盖，
 * 详见 README “测试与实测状态”。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class AbstractIntegrationTest {

    /** 合法 PNG 文件头 + 若干字节，仅用于通过图片魔数校验（不会真正写入 IPFS，IPFS 被 mock） */
    protected static final byte[] PNG_BYTES = new byte[]{
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
            0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, (byte) 0xC4, (byte) 0x89
    };

    protected static final String CONTRACT_ADDRESS = "0x0000000000000000000000000000000000001000";

    @MockitoBean
    protected ChainService chainService;

    @MockitoBean
    protected IpfsService ipfsService;

    @Autowired
    protected MockMvc mockMvc;
    @Autowired
    protected ObjectMapper objectMapper;
    @Autowired
    protected JdbcTemplate jdbcTemplate;
    @Autowired
    protected BootstrapProperties bootstrapProperties;

    @Autowired
    protected UserRepository userRepository;
    @Autowired
    protected SeriesRepository seriesRepository;
    @Autowired
    protected TokenRepository tokenRepository;
    @Autowired
    protected OrderRepository orderRepository;
    @Autowired
    protected TransferRecordRepository transferRecordRepository;
    @Autowired
    protected NotificationRepository notificationRepository;
    @Autowired
    protected CreatorApplicationRepository creatorApplicationRepository;
    @Autowired
    protected BlindBoxRepository blindBoxRepository;
    @Autowired
    protected BlindBoxItemRepository blindBoxItemRepository;

    @Autowired
    protected AuthService authService;
    @Autowired
    protected WalletService walletService;
    @Autowired
    protected NotificationService notificationService;
    @Autowired
    protected MintService mintService;
    @Autowired
    protected ReviewService reviewService;
    @Autowired
    protected CreatorService creatorService;
    @Autowired
    protected PurchaseService purchaseService;
    @Autowired
    protected TokenService tokenService;
    @Autowired
    protected BlindBoxService blindBoxService;
    @Autowired
    protected RecoveryService recoveryService;
    @Autowired
    protected AdminService adminService;
    @Autowired
    protected MarketService marketService;

    private final AtomicLong tokenIdSeq = new AtomicLong(1000);
    private final AtomicLong txSeq = new AtomicLong(0);
    private final AtomicLong cidSeq = new AtomicLong(0);
    private final AtomicLong seriesNameSeq = new AtomicLong(0);

    /**
     * 每个测试前：清空业务数据（保留预置账号 admin / platform 并恢复初始状态）→ 重置序号 → 设置默认 mock 行为。
     * 默认行为：mint 每次返回递增的 tokenId（从 1001 起）与随机格式的交易哈希；transfer 恒成功；
     * ipfs addAndPin 返回形如 bafybeig... 的占位 CID。
     */
    @BeforeEach
    void resetDatabaseAndDefaultStubs() {
        cleanDatabase();
        tokenIdSeq.set(1000);
        txSeq.set(0);
        cidSeq.set(0);
        seriesNameSeq.set(0);

        when(ipfsService.addAndPin(any(byte[].class), anyString(), anyString())).thenAnswer(invocation ->
                String.format("bafybeig%050d", cidSeq.incrementAndGet()));

        when(chainService.mint(anyString(), any(byte[].class), anyString())).thenAnswer(invocation -> {
            long id = tokenIdSeq.incrementAndGet();
            return new MintTxResult(nextTxHash(), 100L + id, id);
        });

        when(chainService.transfer(anyString(), anyLong(), anyString())).thenAnswer(invocation ->
                new ChainTxResult(nextTxHash(), 200L));

        when(chainService.getContractAddress()).thenReturn(CONTRACT_ADDRESS);
        when(chainService.getGroupId()).thenReturn("group0");
        when(chainService.getBlockNumber()).thenReturn(1234L);
        when(chainService.getNodeCount()).thenReturn(4);
        when(chainService.totalSupply()).thenReturn(0L);
    }

    protected void cleanDatabase() {
        for (String table : List.of("token_lock_intents", "blind_box_items", "blind_boxes", "notifications", "transfer_records",
                "orders", "tokens", "series", "creator_applications")) {
            jdbcTemplate.execute("DELETE FROM " + table);
        }
        String adminUsername = bootstrapProperties.getAdminUsername();
        String platformUsername = bootstrapProperties.getPlatformUsername();
        jdbcTemplate.update("DELETE FROM users WHERE username NOT IN (?, ?)", adminUsername, platformUsername);
        jdbcTemplate.update("UPDATE users SET balance_cents = 0, disabled = 0, creator_status = 'NONE', kyc_name = NULL, "
                        + "kyc_status = CASE WHEN username = ? THEN 'APPROVED' ELSE 'NONE' END WHERE username IN (?, ?)",
                platformUsername, adminUsername, platformUsername);
    }

    /** 生成 0x + 64 位十六进制的递增交易哈希（仅测试用） */
    protected String nextTxHash() {
        return String.format("0x%064x", txSeq.incrementAndGet());
    }

    // ------------------------------------------------------------------
    // 用户与角色辅助
    // ------------------------------------------------------------------

    protected User admin() {
        return userRepository.findByUsername(bootstrapProperties.getAdminUsername()).orElseThrow();
    }

    protected User platform() {
        return userRepository.findByUsername(bootstrapProperties.getPlatformUsername()).orElseThrow();
    }

    /** 通过真实注册接口创建用户（赠送 1,000,000 分余额、生成托管钱包） */
    protected User register(String username) {
        authService.register(new AuthDtos.RegisterRequest(username, "Passw0rd!", "昵称" + username));
        return userRepository.findByUsername(username).orElseThrow();
    }

    /** 创建已通过实名的普通用户（测试数据准备直接改库，实名审核流程由 ReviewFlow 测试覆盖） */
    protected User kycUser(String username) {
        User user = register(username);
        jdbcTemplate.update("UPDATE users SET kyc_status = 'APPROVED', kyc_name = ? WHERE id = ?", "测试实名", user.getId());
        return reload(user);
    }

    /** 创建已通过实名且创作者审核已通过的用户 */
    protected User approvedCreator(String username) {
        User user = kycUser(username);
        jdbcTemplate.update("UPDATE users SET creator_status = 'APPROVED' WHERE id = ?", user.getId());
        return reload(user);
    }

    protected User reload(User user) {
        return userRepository.findById(user.getId()).orElseThrow();
    }

    protected long balanceOf(Long userId) {
        Long balance = jdbcTemplate.queryForObject("SELECT balance_cents FROM users WHERE id = ?", Long.class, userId);
        return balance == null ? 0L : balance;
    }

    // ------------------------------------------------------------------
    // 铸造与审核辅助
    // ------------------------------------------------------------------

    protected MockMultipartFile pngFile() {
        return new MockMultipartFile("image", "cover.png", "image/png", PNG_BYTES);
    }

    /** 走真实铸造流程（IPFS 与 ChainService 为 mock），返回 MINTING→PENDING 状态的系列 */
    protected Series mintSeries(User creator, long priceCents, int editionCount, int royaltyPercent) {
        long seq = seriesNameSeq.incrementAndGet();
        CreatorDtos.CreatorSeriesView view = mintService.mint(creator.getId(), pngFile(), "测试系列" + seq, "数字艺术",
                "测试用系列描述 " + seq, priceCents, editionCount, royaltyPercent);
        return seriesRepository.findById(view.id()).orElseThrow();
    }

    /** 铸造并由管理员审核通过（上架） */
    protected Series mintApprovedSeries(User creator, long priceCents, int editionCount, int royaltyPercent) {
        Series series = mintSeries(creator, priceCents, editionCount, royaltyPercent);
        reviewService.reviewSeries(admin().getId(), new AdminDtos.SeriesReviewRequest(series.getId(), true, "审核通过"));
        Series approved = seriesRepository.findById(series.getId()).orElseThrow();
        if (approved.getReviewStatus() != ReviewStatus.APPROVED) {
            throw new IllegalStateException("测试数据准备失败：系列未变为 APPROVED");
        }
        return approved;
    }

    protected List<Token> tokensOf(Series series) {
        return tokenRepository.findBySeriesIdOrderByIdAsc(series.getId());
    }

    protected Token reload(Token token) {
        return tokenRepository.findById(token.getId()).orElseThrow();
    }

    /** 构造一个带链上记录的 ChainToken（供集市详情 / 藏品详情测试使用） */
    protected ChainToken chainToken(long tokenId, String creatorAddress, String ownerAddress, String cid) {
        byte[] hash = new byte[32];
        for (int i = 0; i < 32; i++) {
            hash[i] = (byte) (tokenId + i);
        }
        return new ChainToken(tokenId, creatorAddress, ownerAddress, hash, cid, 1_700_000_000L, true);
    }

    protected TokenStatus statusOf(Token token) {
        return reload(token).getStatus();
    }

    /** 断言调用抛出 BusinessException 并返回它，便于进一步检查 HTTP 状态、错误码与文案 */
    protected static com.nft.platform.common.BusinessException expectBusiness(
            org.assertj.core.api.ThrowableAssert.ThrowingCallable callable) {
        try {
            callable.call();
        } catch (com.nft.platform.common.BusinessException e) {
            return e;
        } catch (Throwable t) {
            throw new AssertionError("期望抛出 BusinessException，实际抛出: " + t, t);
        }
        throw new AssertionError("期望抛出 BusinessException，但调用正常返回");
    }
}
