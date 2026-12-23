package com.nft.platform.domain;

/** 系列审核状态：铸造中 / 待审核 / 已通过（可售） / 已驳回 / 铸造失败 */
public enum ReviewStatus {
    MINTING,
    PENDING,
    APPROVED,
    REJECTED,
    FAILED
}
