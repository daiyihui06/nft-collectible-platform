package com.nft.platform.domain;

/** 流转记录类型：铸造 / 首购 / 转售 / 转赠 / 盲盒入池 / 盲盒抽取 */
public enum TransferType {
    MINT,
    PRIMARY,
    RESALE,
    GIFT,
    BLIND_BOX_IN,
    BLIND_BOX_DRAW
}
