package com.nft.platform.chain;

/** 一次成功的 mint 交易结果：tokenId 从回执的 Minted 事件中解析得到。 */
public record MintTxResult(String txHash, Long blockNumber, long tokenId) {
}
