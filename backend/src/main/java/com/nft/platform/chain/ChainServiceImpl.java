package com.nft.platform.chain;

import com.nft.platform.config.ChainProperties;
import org.fisco.bcos.sdk.v3.BcosSDK;
import org.fisco.bcos.sdk.v3.client.Client;
import org.fisco.bcos.sdk.v3.client.protocol.request.Transaction;
import org.fisco.bcos.sdk.v3.client.protocol.response.Call;
import org.fisco.bcos.sdk.v3.codec.ContractCodec;
import org.fisco.bcos.sdk.v3.crypto.hash.Keccak256;
import org.fisco.bcos.sdk.v3.crypto.keypair.CryptoKeyPair;
import org.fisco.bcos.sdk.v3.model.RetCode;
import org.fisco.bcos.sdk.v3.model.TransactionReceipt;
import org.fisco.bcos.sdk.v3.transaction.codec.decode.ReceiptParser;
import org.fisco.bcos.sdk.v3.transaction.manager.AssembleTransactionProcessor;
import org.fisco.bcos.sdk.v3.transaction.manager.TransactionProcessorFactory;
import org.fisco.bcos.sdk.v3.transaction.model.dto.TransactionResponse;
import org.fisco.bcos.sdk.v3.utils.Hex;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.File;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * FISCO BCOS Java SDK 3.8.0 的链服务实现（只使用 org.fisco.bcos.sdk.v3.* 包）。
 *
 * <p>关键点：
 * <ul>
 *   <li>SDK 客户端延迟初始化：只有真正需要访问链时才读取 toml 配置并连接节点；配置缺失或节点不可达时
 *       抛出 {@link ChainUnavailableException}（接口统一返回 503），绝不返回伪造数据；</li>
 *   <li>写交易：把数据库中解密出来的用户私钥构造成 CryptoKeyPair，由 AssembleTransactionProcessor 用该私钥签名并发送，
 *       合约内 msg.sender 即用户本人；非 0 回执一律视为 {@link ChainRevertException}；</li>
 *   <li>mint 的 tokenId 从回执日志的 Minted 事件（topic1）解析，不靠猜；</li>
 *   <li>只读调用用 ABI 编解码，回执/调用结果状态非 0 时区分“合约拒绝”和“链不可用”。</li>
 * </ul>
 * 本类不打印私钥、签名后的原始交易等敏感内容。</p>
 */
@Component
public class ChainServiceImpl implements ChainService {

    private static final Logger log = LoggerFactory.getLogger(ChainServiceImpl.class);

    private static final String ABI_RESOURCE = "abi/CollectibleRegistry.abi.json";
    private static final String SIG_MINT = "mint(bytes32,string)";
    private static final String SIG_TRANSFER = "transfer(uint256,address)";
    private static final String SIG_OWNER_OF = "ownerOf(uint256)";
    private static final String SIG_GET_TOKEN = "getToken(uint256)";
    private static final String SIG_TOTAL_SUPPLY = "totalSupply()";
    /** keccak256("Minted(uint256,address,string)")，不带 0x 前缀的小写十六进制 */
    private static final String MINTED_TOPIC = Hex.toHexString(
            new Keccak256().hash("Minted(uint256,address,string)".getBytes(StandardCharsets.UTF_8))).toLowerCase();

    private final ChainProperties properties;
    private final String abiJson;

    private volatile Client client;
    private volatile BcosSDK sdk;

    public ChainServiceImpl(ChainProperties properties) {
        this.properties = properties;
        try {
            this.abiJson = new ClassPathResource(ABI_RESOURCE).getContentAsString(StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("读取合约 ABI 失败: classpath:" + ABI_RESOURCE, e);
        }
    }

    // ------------------------------------------------------------------
    // 客户端初始化与配置校验
    // ------------------------------------------------------------------

    /**
     * 延迟获取 SDK 客户端。仅在首次真正访问链时初始化，初始化失败抛 ChainUnavailableException，
     * 后续请求会再次尝试初始化（不会缓存失败状态）。
     */
    private Client client() {
        Client current = client;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (client != null) {
                return client;
            }
            String contractAddress = contractAddress();
            if (contractAddress == null || !contractAddress.matches("^0x[0-9a-fA-F]{40}$")) {
                throw new ChainUnavailableException("合约地址未配置或格式非法（app.chain.contract-address / CONTRACT_ADDRESS）");
            }
            String configFile = properties.getConfigFile();
            if (configFile == null || configFile.isBlank()) {
                throw new ChainUnavailableException("未配置链 SDK 配置文件（app.chain.config-file / CHAIN_SDK_CONFIG）");
            }
            if (!new File(configFile).isFile()) {
                throw new ChainUnavailableException("链 SDK 配置文件不存在: " + configFile);
            }
            BcosSDK builtSdk = null;
            try {
                builtSdk = BcosSDK.build(configFile);
                Client builtClient = builtSdk.getClient(properties.getGroupId());
                if (builtClient == null) {
                    safeStop(builtSdk);
                    throw new ChainUnavailableException("无法获取群组 " + properties.getGroupId() + " 的客户端，请检查 SDK 配置");
                }
                this.sdk = builtSdk;
                this.client = builtClient;
                log.info("FISCO BCOS SDK 初始化成功：groupId={}, contract={}", properties.getGroupId(), contractAddress);
                return builtClient;
            } catch (ChainUnavailableException e) {
                throw e;
            } catch (Throwable e) {
                safeStop(builtSdk);
                throw new ChainUnavailableException("初始化 FISCO BCOS SDK 失败: " + e.getMessage(), e);
            }
        }
    }

    private void safeStop(BcosSDK target) {
        if (target == null) {
            return;
        }
        try {
            target.stopAll();
        } catch (Exception ignored) {
            // 清理失败不影响主流程
        }
    }

    private String contractAddress() {
        String address = properties.getContractAddress();
        return address == null ? null : address.trim();
    }

    // ------------------------------------------------------------------
    // 只读接口
    // ------------------------------------------------------------------

    @Override
    public long getBlockNumber() {
        try {
            Client c = client();
            if (c.getBlockNumber() == null || c.getBlockNumber().getBlockNumber() == null) {
                throw new ChainUnavailableException("获取区块高度失败：节点无响应");
            }
            return c.getBlockNumber().getBlockNumber().longValueExact();
        } catch (ChainUnavailableException e) {
            throw e;
        } catch (Throwable e) {
            throw new ChainUnavailableException("获取区块高度失败: " + e.getMessage(), e);
        }
    }

    @Override
    public int getNodeCount() {
        try {
            Client c = client();
            List<String> peers = c.getGroupPeers() == null ? null : c.getGroupPeers().getGroupPeers();
            if (peers == null) {
                throw new ChainUnavailableException("获取节点列表失败：节点无响应");
            }
            return peers.size();
        } catch (ChainUnavailableException e) {
            throw e;
        } catch (Throwable e) {
            throw new ChainUnavailableException("获取节点列表失败: " + e.getMessage(), e);
        }
    }

    @Override
    public String getGroupId() {
        return properties.getGroupId();
    }

    @Override
    public String getContractAddress() {
        return contractAddress();
    }

    @Override
    public long totalSupply() {
        List<Object> values = callRead(SIG_TOTAL_SUPPLY, List.of());
        if (values.isEmpty()) {
            throw new ChainUnavailableException("totalSupply 返回值解码为空");
        }
        return toLong(values.get(0), "totalSupply");
    }

    @Override
    public String ownerOf(long tokenId) {
        List<Object> values = callRead(SIG_OWNER_OF, List.of(BigInteger.valueOf(tokenId)));
        if (values.isEmpty() || values.get(0) == null) {
            throw new ChainUnavailableException("ownerOf 返回值解码为空");
        }
        return String.valueOf(values.get(0));
    }

    @Override
    public ChainToken getToken(long tokenId) {
        List<Object> values = callRead(SIG_GET_TOKEN, List.of(BigInteger.valueOf(tokenId)));
        if (values.size() < 7) {
            throw new ChainUnavailableException("getToken 返回值数量不符: " + values.size());
        }
        try {
            return new ChainToken(
                    toLong(values.get(0), "tokenId"),
                    String.valueOf(values.get(1)),
                    String.valueOf(values.get(2)),
                    (byte[]) values.get(3),
                    String.valueOf(values.get(4)),
                    toLong(values.get(5), "mintedAt"),
                    Boolean.TRUE.equals(values.get(6)));
        } catch (ChainUnavailableException e) {
            throw e;
        } catch (Throwable e) {
            throw new ChainUnavailableException("getToken 返回值解码失败: " + e.getMessage(), e);
        }
    }

    /**
     * 只读调用：编码 → client.call → 校验 RPC 与合约状态 → 按 ABI 解码返回值。
     */
    private List<Object> callRead(String signature, List<Object> params) {
        Client c = client();
        try {
            ContractCodec codec = new ContractCodec(c.getCryptoSuite(), false);
            byte[] data = codec.encodeMethodByInterface(signature, params);
            Call call = c.call(new Transaction(contractAddress(), contractAddress(), data));
            if (call == null) {
                throw new ChainUnavailableException("链上调用无响应: " + signature);
            }
            if (call.hasError()) {
                String message = call.getError() == null ? "未知 RPC 错误" : call.getError().getMessage();
                throw new ChainUnavailableException("链上调用失败(" + signature + "): " + message);
            }
            Call.CallOutput output = call.getCallResult();
            if (output == null) {
                throw new ChainUnavailableException("链上调用无返回结果: " + signature);
            }
            if (output.getStatus() != 0) {
                throw new ChainRevertException(output.getStatus(), resolveCallRevertMessage(output, signature));
            }
            byte[] raw = Hex.decode(output.getOutput());
            return codec.decodeMethodByInterface(abiJson, signature, raw);
        } catch (ChainRevertException | ChainUnavailableException e) {
            throw e;
        } catch (Throwable e) {
            throw new ChainUnavailableException("链上调用异常(" + signature + "): " + e.getMessage(), e);
        }
    }

    private String resolveCallRevertMessage(Call.CallOutput output, String signature) {
        try {
            RetCode retCode = ReceiptParser.parseCallOutput(output, "");
            if (retCode != null && retCode.getMessage() != null && !retCode.getMessage().isBlank()) {
                return retCode.getMessage();
            }
        } catch (Exception ignored) {
            // 解析失败时退回通用描述
        }
        return "合约拒绝执行(status=" + output.getStatus() + ", method=" + signature + ")";
    }

    // ------------------------------------------------------------------
    // 写交易
    // ------------------------------------------------------------------

    @Override
    public MintTxResult mint(String fromPrivateKey, byte[] metadataHash32, String cid) {
        if (metadataHash32 == null || metadataHash32.length != 32) {
            throw new IllegalArgumentException("metadataHash 必须是 32 字节");
        }
        TransactionOutcome outcome = sendTx(fromPrivateKey, "mint", SIG_MINT, List.of(metadataHash32, cid));
        Long mintedTokenId = extractMintedTokenId(outcome.receipt());
        if (mintedTokenId == null) {
            // 交易已被打包但回执里没有 Minted 事件，无法确定 tokenId；如实报错，不编造编号
            throw new ChainUnavailableException("交易 " + outcome.txHash() + " 已上链但回执中未找到 Minted 事件，无法确认 tokenId");
        }
        return new MintTxResult(outcome.txHash(), outcome.blockNumber(), mintedTokenId);
    }

    @Override
    public ChainTxResult transfer(String fromPrivateKey, long tokenId, String toAddress) {
        TransactionOutcome outcome = sendTx(fromPrivateKey, "transfer", SIG_TRANSFER,
                List.of(BigInteger.valueOf(tokenId), toAddress));
        return new ChainTxResult(outcome.txHash(), outcome.blockNumber());
    }

    private record TransactionOutcome(String txHash, Long blockNumber, TransactionReceipt receipt) {
    }

    /**
     * 用指定私钥签名并发送交易，等待回执。
     *
     * @throws ChainRevertException      回执状态码非 0（链上明确失败）
     * @throws ChainUnavailableException 节点不可达、超时、回执缺失或 SDK 异常（结果未知）
     */
    private TransactionOutcome sendTx(String privateKeyHex, String functionName, String signature, List<Object> params) {
        if (privateKeyHex == null || privateKeyHex.isBlank()) {
            throw new IllegalArgumentException("签名私钥不能为空");
        }
        Client c = client();
        try {
            // 每次交易都从私钥构造独立的 CryptoKeyPair，避免共享 CryptoSuite 上的默认账户被并发覆盖
            CryptoKeyPair keyPair = c.getCryptoSuite().getKeyPairFactory().createKeyPair(privateKeyHex);
            AssembleTransactionProcessor processor =
                    TransactionProcessorFactory.createAssembleTransactionProcessor(c, keyPair);
            TransactionResponse response =
                    processor.sendTransactionAndGetResponse(contractAddress(), abiJson, functionName, params);
            TransactionReceipt receipt = response == null ? null : response.getTransactionReceipt();
            if (receipt == null) {
                throw new ChainUnavailableException("未获取到交易回执（节点无响应或超时）: " + signature);
            }
            if (receipt.getStatus() != 0) {
                String reason = response.getReturnMessage();
                if (reason == null || reason.isBlank()) {
                    reason = receipt.getMessage();
                }
                if (reason == null || reason.isBlank()) {
                    reason = "合约执行被拒绝";
                }
                throw new ChainRevertException(receipt.getStatus(),
                        "链上交易失败(status=" + receipt.getStatus() + "): " + reason);
            }
            Long blockNumber = receipt.getBlockNumber() == null ? null : receipt.getBlockNumber().longValueExact();
            String txHash = receipt.getTransactionHash();
            if (txHash == null || txHash.isBlank()) {
                throw new ChainUnavailableException("交易回执缺少交易哈希，无法确认结果");
            }
            return new TransactionOutcome(txHash, blockNumber, receipt);
        } catch (ChainRevertException | ChainUnavailableException e) {
            throw e;
        } catch (Throwable e) {
            // 网络异常、SDK 内部异常、反序列化异常等统一按“链不可用/结果未知”处理
            throw new ChainUnavailableException("链节点不可用或交易发送异常(" + signature + "): " + e.getMessage(), e);
        }
    }

    /** 从回执日志中解析 Minted 事件的 topic1（tokenId）。 */
    private Long extractMintedTokenId(TransactionReceipt receipt) {
        if (receipt.getLogEntries() == null) {
            return null;
        }
        for (TransactionReceipt.Logs entry : receipt.getLogEntries()) {
            List<String> topics = entry.getTopics();
            if (topics == null || topics.size() < 2) {
                continue;
            }
            if (!MINTED_TOPIC.equals(stripHexPrefix(topics.get(0)).toLowerCase())) {
                continue;
            }
            try {
                return new BigInteger(stripHexPrefix(topics.get(1)), 16).longValueExact();
            } catch (Exception e) {
                throw new ChainUnavailableException("解析 Minted 事件 tokenId 失败: " + e.getMessage(), e);
            }
        }
        return null;
    }

    private static String stripHexPrefix(String hex) {
        if (hex == null) {
            return "";
        }
        return (hex.startsWith("0x") || hex.startsWith("0X")) ? hex.substring(2) : hex;
    }

    private static long toLong(Object value, String field) {
        try {
            if (value instanceof BigInteger bigInteger) {
                return bigInteger.longValueExact();
            }
            if (value instanceof Number number) {
                return number.longValue();
            }
            throw new IllegalArgumentException("类型不支持: " + (value == null ? "null" : value.getClass().getName()));
        } catch (ArithmeticException e) {
            throw new ChainUnavailableException("链上返回值超出 long 范围: " + field);
        } catch (IllegalArgumentException e) {
            throw new ChainUnavailableException("链上返回值类型异常(" + field + "): " + e.getMessage());
        }
    }
}
