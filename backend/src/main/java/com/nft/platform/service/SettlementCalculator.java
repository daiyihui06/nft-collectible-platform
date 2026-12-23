package com.nft.platform.service;

import com.nft.platform.domain.OrderType;

/**
 * 分账计算器（全部为 long 型“分”，不涉及浮点）。
 *
 * <p>规则（写死）：
 * <ul>
 *   <li>一口价首购：买家付全款，创作者 95%，平台 5% 手续费；</li>
 *   <li>转售：平台 5%，原创作者得版税（0–20%），卖家得剩余；卖家就是创作者时版税并入卖家所得；</li>
 *   <li>盲盒抽取：按首购算，创作者 95%，平台 5%，不另收版税；</li>
 *   <li>取整：手续费 = floor(成交额 × 5%)，版税 = floor(成交额 × 版税比例)，零头归卖家/创作者；</li>
 *   <li>三份之和严格等于成交额：fee + royalty + sellerIncome == amount。</li>
 * </ul>
 * </p>
 */
public final class SettlementCalculator {

    /** 平台手续费比例：5% */
    public static final int PLATFORM_FEE_PERCENT = 5;
    /** 版税比例上限：20% */
    public static final int MAX_ROYALTY_PERCENT = 20;

    private SettlementCalculator() {
    }

    /**
     * 一笔成交的分账结果。构造时强制校验三份之和等于成交额，任何调用方都不可能拿到不守恒的结果。
     */
    public record Split(long amountCents, long feeCents, long royaltyCents, long sellerIncomeCents) {
        public Split {
            if (amountCents <= 0) {
                throw new IllegalArgumentException("成交额必须大于 0");
            }
            if (feeCents < 0 || royaltyCents < 0 || sellerIncomeCents < 0) {
                throw new IllegalArgumentException("分账金额不能为负");
            }
            if (feeCents + royaltyCents + sellerIncomeCents != amountCents) {
                throw new IllegalStateException("分账三份之和必须严格等于成交额");
            }
        }
    }

    /**
     * 入账去向：创作者（版税/首购与盲盒的创作者所得）、卖家（转售所得）、平台（手续费）。
     * 三者之和等于成交额；卖家本身是创作者时，其所得与版税合并记在 creatorCents 中一次性入账。
     */
    public record Payouts(long creatorCents, long sellerCents, long platformCents) {
        public Payouts {
            if (creatorCents + sellerCents + platformCents < 0) {
                throw new IllegalStateException("入账金额异常");
            }
        }
    }

    /** 一口价首购分账：平台手续费向下取整，剩余全部归创作者。 */
    public static Split primary(long amountCents) {
        return compute(amountCents, 0);
    }

    /** 盲盒抽取分账：按首购算，不另收版税。 */
    public static Split blindBox(long amountCents) {
        return compute(amountCents, 0);
    }

    /** 转售分账：平台 5% 与创作者版税均向下取整，剩余归卖家。 */
    public static Split resale(long amountCents, int royaltyPercent) {
        if (royaltyPercent < 0 || royaltyPercent > MAX_ROYALTY_PERCENT) {
            throw new IllegalArgumentException("版税比例必须在 0–20 之间");
        }
        return compute(amountCents, royaltyPercent);
    }

    private static Split compute(long amountCents, int royaltyPercent) {
        if (amountCents <= 0) {
            throw new IllegalArgumentException("成交额必须大于 0");
        }
        // 整数除法即向下取整（金额均为正数）
        long feeCents = amountCents * PLATFORM_FEE_PERCENT / 100;
        long royaltyCents = amountCents * royaltyPercent / 100;
        // 零头归卖家/创作者
        long sellerIncomeCents = amountCents - feeCents - royaltyCents;
        return new Split(amountCents, feeCents, royaltyCents, sellerIncomeCents);
    }

    /**
     * 根据订单类型与卖家是否为原创作者，计算三方入账金额。
     *
     * @param type           PRIMARY / RESALE / BLIND_BOX
     * @param split          已算好的分账
     * @param sellerIsCreator 卖家（order.sellerId）是否就是该系列的创作者
     */
    public static Payouts payouts(OrderType type, Split split, boolean sellerIsCreator) {
        return switch (type) {
            case PRIMARY, BLIND_BOX -> new Payouts(split.sellerIncomeCents(), 0L, split.feeCents());
            case RESALE -> {
                if (sellerIsCreator) {
                    // 卖家就是创作者：版税并入卖家所得，一次性入账
                    yield new Payouts(split.sellerIncomeCents() + split.royaltyCents(), 0L, split.feeCents());
                }
                yield new Payouts(split.royaltyCents(), split.sellerIncomeCents(), split.feeCents());
            }
        };
    }
}
