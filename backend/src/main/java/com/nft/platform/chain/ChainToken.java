package com.nft.platform.chain;

/** 合约 getToken(tokenId) 的返回值。mintedAt 为链上区块时间戳（FISCO BCOS 上为毫秒级）。 */
public record ChainToken(
        long tokenId,
        String creator,
        String owner,
        byte[] metadataHash,
        String cid,
        long mintedAt,
        boolean exists) {
}
