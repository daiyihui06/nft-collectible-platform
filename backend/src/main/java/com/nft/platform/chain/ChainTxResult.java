package com.nft.platform.chain;

/** 一次成功的链上写交易结果（transfer 等无返回值交易）。txHash 与 blockNumber 均来自真实回执。 */
public record ChainTxResult(String txHash, Long blockNumber) {
}
