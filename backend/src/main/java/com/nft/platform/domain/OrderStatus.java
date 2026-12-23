package com.nft.platform.domain;

/** 订单状态：处理中（已冻结买家款项，等待链上结果） / 已完成 / 已失败（已退款） */
public enum OrderStatus {
    PROCESSING,
    COMPLETED,
    FAILED
}
