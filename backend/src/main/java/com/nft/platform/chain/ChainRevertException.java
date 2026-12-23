package com.nft.platform.chain;

/**
 * 合约明确拒绝：交易回执状态码非 0（如 require 失败、gas/权限等原因），或只读调用返回非 0 状态。
 * 这代表链上状态确定没有按预期改变（写交易收到非 0 回执时），与“连不上/未知”严格区分。
 */
public class ChainRevertException extends RuntimeException {

    private final int chainStatus;

    public ChainRevertException(int chainStatus, String message) {
        super(message);
        this.chainStatus = chainStatus;
    }

    public int getChainStatus() {
        return chainStatus;
    }
}
