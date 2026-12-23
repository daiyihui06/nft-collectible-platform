package com.nft.platform.chain;

/**
 * 链不可用：节点连不上、超时、SDK 初始化失败、RPC 报错或回执缺失。
 * 对应 HTTP 503；写交易遇到该异常时不能假设成功，也不能假设失败，必须按业务规则探测链上状态。
 */
public class ChainUnavailableException extends RuntimeException {

    public ChainUnavailableException(String message) {
        super(message);
    }

    public ChainUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
