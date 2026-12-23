package com.nft.platform.domain;

/** 实名认证状态：未申请 / 审核中 / 已通过 / 已驳回 */
public enum KycStatus {
    NONE,
    PENDING,
    APPROVED,
    REJECTED
}
