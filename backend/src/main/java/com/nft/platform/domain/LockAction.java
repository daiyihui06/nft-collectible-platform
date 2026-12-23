package com.nft.platform.domain;

/** LOCKED 藏品的锁定意图：转赠 / 盲盒入池，用于启动对账按链上 ownerOf 恢复。 */
public enum LockAction {
    GIFT,
    BOX_IN
}
