package com.nft.platform.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nft.platform.chain.ChainRevertException;
import com.nft.platform.chain.ChainService;
import com.nft.platform.chain.ChainUnavailableException;
import com.nft.platform.chain.MintTxResult;
import com.nft.platform.common.BusinessException;
import com.nft.platform.config.MintProperties;
import com.nft.platform.domain.ReviewStatus;
import com.nft.platform.domain.TokenStatus;
import com.nft.platform.domain.TransferType;
import com.nft.platform.dto.CreatorDtos;
import com.nft.platform.dto.MarketDtos;
import com.nft.platform.entity.Series;
import com.nft.platform.entity.Token;
import com.nft.platform.entity.TransferRecord;
import com.nft.platform.entity.User;
import com.nft.platform.ipfs.IpfsService;
import com.nft.platform.repository.SeriesRepository;
import com.nft.platform.repository.TokenRepository;
import com.nft.platform.repository.TransferRecordRepository;
import com.nft.platform.repository.UserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 铸造服务。严格按以下顺序执行：
 * <ol>
 *   <li>校验创作者资格（creator_status=APPROVED）与参数（图片类型/大小、发行量 1–10、版税 0–20）；</li>
 *   <li>图片进 IPFS 并 pin；</li>
 *   <li>生成元数据 JSON（名称、介绍、图片 CID、创作者）进 IPFS 并 pin；计算元数据 SHA-256；</li>
 *   <li>series 落库 MINTING，并按发行量预建 tokens 行（MINTING，token_id 为空）；</li>
 *   <li>逐份用创作者私钥调用合约 mint，成功一份回填 token_id 并写 MINT 流转记录；</li>
 *   <li>全部成功：series → PENDING，tokens → PENDING_REVIEW；
 *       任一份失败：series → FAILED，全部 tokens → FAILED（已铸份保留 token_id 与流转记录但不可售），接口明确报错。</li>
 * </ol>
 */
@Service
public class MintService {

    private static final Set<String> ALLOWED_IMAGE_TYPES = Set.of("image/jpeg", "image/png", "image/gif", "image/webp");
    private static final HexFormat HEX = HexFormat.of();

    private final SeriesRepository seriesRepository;
    private final TokenRepository tokenRepository;
    private final TransferRecordRepository transferRecordRepository;
    private final UserRepository userRepository;
    private final UserService userService;
    private final WalletService walletService;
    private final IpfsService ipfsService;
    private final ChainService chainService;
    private final NotificationService notificationService;
    private final ViewMapper viewMapper;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final MintProperties mintProperties;

    public MintService(SeriesRepository seriesRepository, TokenRepository tokenRepository,
                       TransferRecordRepository transferRecordRepository, UserRepository userRepository,
                       UserService userService, WalletService walletService, IpfsService ipfsService,
                       ChainService chainService, NotificationService notificationService, ViewMapper viewMapper,
                       TransactionTemplate transactionTemplate, ObjectMapper objectMapper, MintProperties mintProperties) {
        this.seriesRepository = seriesRepository;
        this.tokenRepository = tokenRepository;
        this.transferRecordRepository = transferRecordRepository;
        this.userRepository = userRepository;
        this.userService = userService;
        this.walletService = walletService;
        this.ipfsService = ipfsService;
        this.chainService = chainService;
        this.notificationService = notificationService;
        this.viewMapper = viewMapper;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
        this.mintProperties = mintProperties;
    }

    /** 铸造入口（multipart 表单字段由 controller 解析后传入） */
    public CreatorDtos.CreatorSeriesView mint(Long creatorId, MultipartFile image, String name, String category,
                                              String description, long priceCents, int editionCount, int royaltyPercent) {
        // ---------- 第 1 步：资格与参数校验 ----------
        User creator = userService.requireApprovedCreator(creatorId);
        String cleanName = requireText(name, 100, "藏品名称");
        String cleanCategory = requireText(category, 50, "分类");
        String cleanDescription = requireText(description, 1000, "介绍");
        if (priceCents <= 0) {
            throw BusinessException.badRequest("VALIDATION_ERROR", "价格必须大于 0（单位：分）");
        }
        if (editionCount < 1 || editionCount > 10) {
            throw BusinessException.badRequest("VALIDATION_ERROR", "发行量必须为 1–10");
        }
        if (royaltyPercent < 0 || royaltyPercent > 20) {
            throw BusinessException.badRequest("VALIDATION_ERROR", "版税比例必须为 0–20");
        }
        if (image == null || image.isEmpty()) {
            throw BusinessException.badRequest("IMAGE_REQUIRED", "请上传藏品图片");
        }
        byte[] imageBytes;
        try {
            imageBytes = image.getBytes();
        } catch (IOException e) {
            throw BusinessException.badRequest("IMAGE_READ_FAILED", "读取上传图片失败");
        }
        if (imageBytes.length > mintProperties.getMaxImageBytes()) {
            throw BusinessException.badRequest("IMAGE_TOO_LARGE",
                    "图片大小超过限制（最大 " + mintProperties.getMaxImageBytes() + " 字节）");
        }
        String imageType = validateImage(imageBytes, image.getContentType());
        String creatorPrivateKey = walletService.decryptPrivateKey(creator);

        // ---------- 第 2、3 步：图片与元数据 JSON 进 IPFS 并 pin ----------
        String imageCid = ipfsService.addAndPin(imageBytes, "image" + extensionOf(imageType), imageType);
        byte[] metadataBytes = buildMetadataJson(creator, cleanName, cleanDescription, imageCid);
        String metadataCid = ipfsService.addAndPin(metadataBytes, "metadata.json", "application/json");
        String metadataHash = "0x" + sha256Hex(metadataBytes);
        byte[] hash32 = HEX.parseHex(metadataHash.substring(2));

        // ---------- 第 4 步：series 落库 MINTING，按发行量预建 tokens 行 ----------
        Long seriesId = transactionTemplate.execute(status -> {
            Series series = new Series();
            series.setCreatorId(creator.getId());
            series.setName(cleanName);
            series.setCategory(cleanCategory);
            series.setDescription(cleanDescription);
            series.setImageCid(imageCid);
            series.setMetadataCid(metadataCid);
            series.setMetadataHash(metadataHash);
            series.setPriceCents(priceCents);
            series.setEditionCount(editionCount);
            series.setRoyaltyPercent(royaltyPercent);
            series.setReviewStatus(ReviewStatus.MINTING);
            series = seriesRepository.saveAndFlush(series);
            for (int i = 0; i < editionCount; i++) {
                Token token = new Token();
                token.setSeriesId(series.getId());
                token.setTokenId(null);
                token.setOwnerId(creator.getId());
                token.setStatus(TokenStatus.MINTING);
                token.setVersion(0);
                tokenRepository.save(token);
            }
            return series.getId();
        });

        // ---------- 第 5 步：逐份用创作者私钥调合约 mint ----------
        List<Token> preCreated = tokenRepository.findBySeriesIdOrderByIdAsc(seriesId);
        int mintedCount = 0;
        for (int i = 0; i < preCreated.size(); i++) {
            Long tokenPk = preCreated.get(i).getId();
            try {
                MintTxResult result = chainService.mint(creatorPrivateKey, hash32, metadataCid);
                // 成功一份：回填 token_id 并写 MINT 流转记录（单独事务提交，失败前已成功的份保留记录）
                transactionTemplate.executeWithoutResult(status -> recordMintedToken(tokenPk, result, creator.getId()));
                mintedCount++;
            } catch (RuntimeException e) {
                int alreadyMinted = mintedCount;
                int failedSeq = i + 1;
                String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                // 任一份失败：series 改 FAILED，全部 tokens 改 FAILED（已铸份保留记录但不可售）
                transactionTemplate.executeWithoutResult(status -> markSeriesFailed(seriesId, reason, alreadyMinted, editionCount));
                HttpStatus httpStatus = (e instanceof ChainUnavailableException)
                        ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.BAD_GATEWAY;
                throw new BusinessException(httpStatus, "MINT_FAILED",
                        "铸造失败：第 " + failedSeq + "/" + editionCount + " 份上链失败（" + reason
                                + "）。已成功铸造 " + alreadyMinted + " 份，系列已标记为 FAILED，已铸份保留记录但不可售");
            }
        }

        // ---------- 第 6 步：全部成功，提交审核 ----------
        transactionTemplate.executeWithoutResult(status -> {
            Series series = seriesRepository.findById(seriesId)
                    .orElseThrow(() -> new IllegalStateException("系列不存在: " + seriesId));
            series.setReviewStatus(ReviewStatus.PENDING);
            seriesRepository.save(series);
            List<Token> tokens = tokenRepository.findBySeriesIdOrderByIdAsc(seriesId);
            for (Token token : tokens) {
                LocalDateTime now = LocalDateTime.now();
                int updated = tokenRepository.compareAndSetStatus(token.getId(), TokenStatus.MINTING,
                        token.getVersion(), TokenStatus.PENDING_REVIEW, now);
                if (updated == 0) {
                    throw new IllegalStateException("更新藏品状态失败：token " + token.getId());
                }
            }
            notificationService.notify(creator.getId(), "系列已提交审核",
                    "您的系列《" + cleanName + "》共 " + editionCount + " 份已全部完成铸造，已提交管理员审核，审核通过后自动上架。");
        });

        return getCreatorSeriesView(seriesId);
    }

    /** 把单个已成功铸造的 token 回填 token_id 并写 MINT 流转记录（调用方提供事务） */
    private void recordMintedToken(Long tokenPk, MintTxResult result, Long creatorId) {
        Token token = tokenRepository.findById(tokenPk)
                .orElseThrow(() -> new IllegalStateException("预建藏品记录不存在: " + tokenPk));
        token.setTokenId(result.tokenId());
        token.setUpdatedAt(LocalDateTime.now());
        tokenRepository.save(token);

        TransferRecord record = new TransferRecord();
        record.setTokenId(result.tokenId());
        record.setFromUserId(null);
        record.setToUserId(creatorId);
        record.setRecordType(TransferType.MINT);
        record.setTxHash(result.txHash());
        record.setBlockNumber(result.blockNumber());
        transferRecordRepository.save(record);
    }

    /** 铸造失败：系列与全部藏品标记 FAILED，保留已回填的 token_id 与流转记录，并通知创作者 */
    private void markSeriesFailed(Long seriesId, String reason, int mintedCount, int editionCount) {
        Series series = seriesRepository.findById(seriesId).orElseThrow();
        series.setReviewStatus(ReviewStatus.FAILED);
        seriesRepository.save(series);
        for (Token token : tokenRepository.findBySeriesIdOrderByIdAsc(seriesId)) {
            token.setStatus(TokenStatus.FAILED);
            token.setUpdatedAt(LocalDateTime.now());
            tokenRepository.save(token);
        }
        notificationService.notify(series.getCreatorId(), "铸造失败",
                "您的系列《" + series.getName() + "》铸造失败（成功 " + mintedCount + "/" + editionCount
                        + " 份）：" + reason + "。已铸份保留记录但不可售，请重新提交铸造。");
    }

    // ------------------------------------------------------------------
    // 查询
    // ------------------------------------------------------------------

    public List<CreatorDtos.CreatorSeriesView> listMySeries(Long creatorId) {
        List<Series> seriesList = seriesRepository.findByCreatorIdOrderByIdDesc(creatorId);
        List<CreatorDtos.CreatorSeriesView> views = new ArrayList<>(seriesList.size());
        for (Series series : seriesList) {
            views.add(toCreatorSeriesView(series));
        }
        return views;
    }

    public CreatorDtos.CreatorSeriesView getCreatorSeriesView(Long seriesId) {
        Series series = seriesRepository.findById(seriesId)
                .orElseThrow(() -> BusinessException.notFound("SERIES_NOT_FOUND", "系列不存在"));
        return toCreatorSeriesView(series);
    }

    private CreatorDtos.CreatorSeriesView toCreatorSeriesView(Series series) {
        List<Token> tokens = tokenRepository.findBySeriesIdOrderByIdAsc(series.getId());
        Map<Long, User> owners = new LinkedHashMap<>();
        for (Token token : tokens) {
            owners.computeIfAbsent(token.getOwnerId(), id -> userRepository.findById(id).orElse(null));
        }
        List<MarketDtos.TokenBrief> tokenViews = tokens.stream()
                .map(t -> viewMapper.toTokenBrief(t, owners.get(t.getOwnerId())))
                .toList();
        return new CreatorDtos.CreatorSeriesView(
                series.getId(), series.getName(), series.getCategory(), series.getDescription(),
                series.getImageCid(), series.getMetadataCid(), series.getMetadataHash(),
                series.getPriceCents(), series.getEditionCount(), series.getRoyaltyPercent(),
                series.getReviewStatus(), series.getCreatedAt(), tokenViews);
    }

    // ------------------------------------------------------------------
    // 图片与元数据工具
    // ------------------------------------------------------------------

    private static String requireText(String value, int maxLength, String label) {
        if (value == null || value.trim().isEmpty()) {
            throw BusinessException.badRequest("VALIDATION_ERROR", label + "不能为空");
        }
        String trimmed = value.trim();
        if (trimmed.length() > maxLength) {
            throw BusinessException.badRequest("VALIDATION_ERROR", label + "最长 " + maxLength + " 个字符");
        }
        return trimmed;
    }

    /**
     * 校验图片：声明的 Content-Type 必须属于允许的图片类型，且文件头魔数与声明类型一致（防止伪造类型上传任意文件）。
     *
     * @return 归一化后的图片 MIME 类型
     */
    static String validateImage(byte[] bytes, String declaredContentType) {
        String declared = declaredContentType == null ? "" : declaredContentType.trim().toLowerCase(Locale.ROOT);
        int semicolon = declared.indexOf(';');
        if (semicolon >= 0) {
            declared = declared.substring(0, semicolon).trim();
        }
        if (declared.isEmpty() || !ALLOWED_IMAGE_TYPES.contains(declared)) {
            throw BusinessException.badRequest("INVALID_IMAGE_TYPE", "仅支持 JPEG / PNG / GIF / WebP 图片");
        }
        String detected = detectImageType(bytes);
        if (detected == null) {
            throw BusinessException.badRequest("INVALID_IMAGE_TYPE", "文件内容不是受支持的图片格式");
        }
        if (!declared.equals(detected)) {
            throw BusinessException.badRequest("INVALID_IMAGE_TYPE", "图片声明类型与文件实际格式不一致");
        }
        return detected;
    }

    private static String detectImageType(byte[] b) {
        if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) {
            return "image/jpeg";
        }
        if (b.length >= 8 && (b[0] & 0xFF) == 0x89 && b[1] == 0x50 && b[2] == 0x4E && b[3] == 0x47
                && b[4] == 0x0D && b[5] == 0x0A && b[6] == 0x1A && b[7] == 0x0A) {
            return "image/png";
        }
        if (b.length >= 6 && startsWithAscii(b, 0, "GIF87a") || b.length >= 6 && startsWithAscii(b, 0, "GIF89a")) {
            return "image/gif";
        }
        if (b.length >= 12 && startsWithAscii(b, 0, "RIFF") && startsWithAscii(b, 8, "WEBP")) {
            return "image/webp";
        }
        return null;
    }

    private static boolean startsWithAscii(byte[] data, int offset, String text) {
        byte[] target = text.getBytes(StandardCharsets.US_ASCII);
        for (int i = 0; i < target.length; i++) {
            if (data[offset + i] != target[i]) {
                return false;
            }
        }
        return true;
    }

    private static String extensionOf(String imageType) {
        return switch (imageType) {
            case "image/jpeg" -> ".jpg";
            case "image/png" -> ".png";
            case "image/gif" -> ".gif";
            case "image/webp" -> ".webp";
            default -> ".bin";
        };
    }

    /** 元数据 JSON：名称、介绍、图片 CID、创作者（字段顺序固定，保证同一内容哈希稳定） */
    private byte[] buildMetadataJson(User creator, String name, String description, String imageCid) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("name", name);
        metadata.put("description", description);
        metadata.put("imageCid", imageCid);
        metadata.put("image", "ipfs://" + imageCid);
        Map<String, Object> creatorNode = new LinkedHashMap<>();
        creatorNode.put("username", creator.getUsername());
        creatorNode.put("nickname", creator.getNickname());
        creatorNode.put("chainAddress", creator.getChainAddress());
        metadata.put("creator", creatorNode);
        try {
            return objectMapper.writeValueAsBytes(metadata);
        } catch (Exception e) {
            throw new IllegalStateException("生成元数据 JSON 失败", e);
        }
    }

    /** SHA-256 → 64 位小写十六进制（不带 0x） */
    static String sha256Hex(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HEX.formatHex(digest.digest(data));
        } catch (Exception e) {
            throw new IllegalStateException("计算元数据 SHA-256 失败", e);
        }
    }
}
