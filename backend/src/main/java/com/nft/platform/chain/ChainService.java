package com.nft.platform.chain;

/**
 * 链服务统一接口：业务层调用合约只允许经过本接口，不允许直接接触 FISCO BCOS SDK。
 *
 * <p>实现约定：
 * <ul>
 *   <li>读操作在链不可达时抛 {@link ChainUnavailableException}；合约 require 拒绝时抛 {@link ChainRevertException}。</li>
 *   <li>写操作使用传入的用户私钥签名，msg.sender 即该用户本人；只有拿到状态码为 0 的回执才算成功，
 *       失败绝不返回伪造的 txHash。</li>
 * </ul>
 * tokenId 在演示规模内用 long 表示（合约内为 uint256）。</p>
 */
public interface ChainService {

    /** 当前区块高度 */
    long getBlockNumber();

    /** 群组内共识节点数量 */
    int getNodeCount();

    /** 当前群组 ID */
    String getGroupId();

    /** 配置的 CollectibleRegistry 合约地址 */
    String getContractAddress();

    /** 读取合约 totalSupply()：已铸造总数 */
    long totalSupply();

    /** 读取合约 ownerOf(tokenId)：token 不存在（合约 revert）时抛 ChainRevertException */
    String ownerOf(long tokenId);

    /** 读取合约 getToken(tokenId) 的全部字段 */
    ChainToken getToken(long tokenId);

    /**
     * 用 fromPrivateKey 对应用户签名调用 mint(bytes32 metadataHash, string cid)。
     *
     * @param metadataHash32 32 字节元数据哈希（bytes32）
     * @param cid            IPFS 元数据 CID
     * @return 交易哈希、区块号，以及从 Minted 事件解析出的链上 tokenId
     */
    MintTxResult mint(String fromPrivateKey, byte[] metadataHash32, String cid);

    /**
     * 用 fromPrivateKey 对应用户签名调用 transfer(uint256 tokenId, address to)。
     *
     * @return 交易哈希与区块号
     */
    ChainTxResult transfer(String fromPrivateKey, long tokenId, String toAddress);
}
