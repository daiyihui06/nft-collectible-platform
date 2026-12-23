package com.nft.platform.domain;

/**
 * 藏品状态。
 *
 * <p>规格列出的状态：MINTING / PENDING_REVIEW / ON_SALE / OWNED / LISTED / IN_BLIND_BOX / REJECTED / FAILED；
 * LOCKED 是购买流程“数据库事务内条件更新抢占 token 并改成锁定态”所需的临时处理中状态，
 * 只在链上 transfer 期间存在，定稿转 OWNED、失败恢复原状态（ON_SALE / LISTED）。</p>
 */
public enum TokenStatus {
    MINTING,
    PENDING_REVIEW,
    ON_SALE,
    OWNED,
    LISTED,
    IN_BLIND_BOX,
    LOCKED,
    REJECTED,
    FAILED
}
