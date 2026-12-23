package com.nft.platform.service;

import com.nft.platform.domain.OrderType;
import com.nft.platform.service.SettlementCalculator.Payouts;
import com.nft.platform.service.SettlementCalculator.Split;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 分账计算器单元测试（纯内存，不依赖数据库 / Spring）。
 * 覆盖验收项 1：分账三份之和严格等于成交额（含取整零头、卖家=创作者）。
 */
class SettlementCalculatorTest {

    @Test
    @DisplayName("一口价首购：创作者 95%、平台 5%，三份之和等于成交额")
    void primarySplit() {
        Split split = SettlementCalculator.primary(10_000L);
        assertThat(split.feeCents()).isEqualTo(500L);
        assertThat(split.royaltyCents()).isZero();
        assertThat(split.sellerIncomeCents()).isEqualTo(9_500L);
        assertThat(split.feeCents() + split.royaltyCents() + split.sellerIncomeCents()).isEqualTo(split.amountCents());
    }

    @Test
    @DisplayName("一口价首购：手续费向下取整，零头归创作者")
    void primaryRoundsFeeDown() {
        // 999 分：5% = 49.95 → 49，创作者得 950
        Split split = SettlementCalculator.primary(999L);
        assertThat(split.feeCents()).isEqualTo(49L);
        assertThat(split.sellerIncomeCents()).isEqualTo(950L);

        // 1 分：5% = 0.05 → 0，创作者得 1
        Split oneCent = SettlementCalculator.primary(1L);
        assertThat(oneCent.feeCents()).isZero();
        assertThat(oneCent.sellerIncomeCents()).isEqualTo(1L);

        // 19 分：5% = 0.95 → 0，零头全部归创作者
        Split nineteen = SettlementCalculator.primary(19L);
        assertThat(nineteen.feeCents()).isZero();
        assertThat(nineteen.sellerIncomeCents()).isEqualTo(19L);

        // 20 分：5% = 1 整
        Split twenty = SettlementCalculator.primary(20L);
        assertThat(twenty.feeCents()).isEqualTo(1L);
        assertThat(twenty.sellerIncomeCents()).isEqualTo(19L);
    }

    @Test
    @DisplayName("盲盒抽取按首购算：创作者 95%、平台 5%，不另收版税")
    void blindBoxSameAsPrimary() {
        for (long amount : new long[]{1L, 7L, 99L, 100L, 5_000L, 12_345L, 999_999L}) {
            Split blindBox = SettlementCalculator.blindBox(amount);
            Split primary = SettlementCalculator.primary(amount);
            assertThat(blindBox).isEqualTo(primary);
            assertThat(blindBox.royaltyCents()).isZero();
            assertThat(blindBox.feeCents() + blindBox.sellerIncomeCents()).isEqualTo(amount);
            assertThat(blindBox.sellerIncomeCents()).isEqualTo(amount - amount * 5 / 100);
        }
    }

    @Test
    @DisplayName("转售：平台 5% 与版税均向下取整，剩余归卖家，三份之和等于成交额")
    void resaleSplitWithRoyalty() {
        // 20,000 分，版税 10%：手续费 1,000，版税 2,000，卖家 17,000
        Split split = SettlementCalculator.resale(20_000L, 10);
        assertThat(split.feeCents()).isEqualTo(1_000L);
        assertThat(split.royaltyCents()).isEqualTo(2_000L);
        assertThat(split.sellerIncomeCents()).isEqualTo(17_000L);

        // 999 分，版税 10%：手续费 49（49.95↓），版税 99（99.9↓），卖家 851
        Split odd = SettlementCalculator.resale(999L, 10);
        assertThat(odd.feeCents()).isEqualTo(49L);
        assertThat(odd.royaltyCents()).isEqualTo(99L);
        assertThat(odd.sellerIncomeCents()).isEqualTo(851L);
        assertThat(odd.feeCents() + odd.royaltyCents() + odd.sellerIncomeCents()).isEqualTo(999L);

        // 1 分，版税 20%：手续费 0、版税 0、卖家 1
        Split smallest = SettlementCalculator.resale(1L, 20);
        assertThat(smallest.feeCents()).isZero();
        assertThat(smallest.royaltyCents()).isZero();
        assertThat(smallest.sellerIncomeCents()).isEqualTo(1L);
    }

    @Test
    @DisplayName("转售版税 0%：相当于平台 5% + 卖家 95%")
    void resaleZeroRoyalty() {
        Split split = SettlementCalculator.resale(3_333L, 0);
        assertThat(split.feeCents()).isEqualTo(166L);
        assertThat(split.royaltyCents()).isZero();
        assertThat(split.sellerIncomeCents()).isEqualTo(3_167L);
    }

    @Test
    @DisplayName("穷举：成交额 1–3000 分 × 版税 0–20%，三份之和始终严格等于成交额且各份非负")
    void exhaustiveSumInvariant() {
        for (int royalty = 0; royalty <= 20; royalty++) {
            for (long amount = 1; amount <= 3_000; amount++) {
                Split split = SettlementCalculator.resale(amount, royalty);
                assertThat(split.feeCents()).isEqualTo(amount * 5 / 100);
                assertThat(split.royaltyCents()).isEqualTo(amount * royalty / 100);
                assertThat(split.sellerIncomeCents()).isEqualTo(amount - split.feeCents() - split.royaltyCents());
                assertThat(split.feeCents() + split.royaltyCents() + split.sellerIncomeCents())
                        .as("amount=%d royalty=%d", amount, royalty)
                        .isEqualTo(amount);
                assertThat(split.sellerIncomeCents()).isGreaterThanOrEqualTo(0L);
                // 零头归卖家：卖家所得不小于按精确比例计算的理论值向下取整
                assertThat(split.sellerIncomeCents()).isGreaterThanOrEqualTo(amount * (100 - 5 - royalty) / 100);
            }
        }
    }

    @Test
    @DisplayName("大额成交额不溢出：1000 亿分（1,000,000,000.00 测试币）分账仍守恒")
    void largeAmount() {
        long amount = 100_000_000_000L; // 1000 亿分
        Split split = SettlementCalculator.resale(amount, 20);
        assertThat(split.feeCents()).isEqualTo(amount * 5 / 100);
        assertThat(split.royaltyCents()).isEqualTo(amount * 20 / 100);
        assertThat(split.sellerIncomeCents()).isEqualTo(amount * 75 / 100);
        assertThat(split.feeCents() + split.royaltyCents() + split.sellerIncomeCents()).isEqualTo(amount);
    }

    @Test
    @DisplayName("入账去向：首购 / 盲盒 → 创作者得 95%（sellerIncome），平台得手续费")
    void payoutsForPrimaryAndBlindBox() {
        Split split = SettlementCalculator.primary(10_001L); // fee 500，创作者 9,501
        Payouts primary = SettlementCalculator.payouts(OrderType.PRIMARY, split, true);
        assertThat(primary.creatorCents()).isEqualTo(9_501L);
        assertThat(primary.sellerCents()).isZero();
        assertThat(primary.platformCents()).isEqualTo(500L);
        assertThat(primary.creatorCents() + primary.sellerCents() + primary.platformCents()).isEqualTo(10_001L);

        Payouts blindBox = SettlementCalculator.payouts(OrderType.BLIND_BOX, split, false);
        assertThat(blindBox).isEqualTo(primary);
    }

    @Test
    @DisplayName("入账去向：转售且卖家不是创作者 → 版税给创作者，剩余给卖家，手续费给平台")
    void payoutsForResaleSellerIsNotCreator() {
        Split split = SettlementCalculator.resale(20_000L, 10); // fee 1000, royalty 2000, seller 17000
        Payouts payouts = SettlementCalculator.payouts(OrderType.RESALE, split, false);
        assertThat(payouts.creatorCents()).isEqualTo(2_000L);
        assertThat(payouts.sellerCents()).isEqualTo(17_000L);
        assertThat(payouts.platformCents()).isEqualTo(1_000L);
        assertThat(payouts.creatorCents() + payouts.sellerCents() + payouts.platformCents()).isEqualTo(20_000L);
    }

    @Test
    @DisplayName("入账去向：转售且卖家就是创作者 → 版税并入卖家所得，一次性计入创作者")
    void payoutsForResaleSellerIsCreator() {
        Split split = SettlementCalculator.resale(999L, 10); // fee 49, royalty 99, seller 851
        Payouts payouts = SettlementCalculator.payouts(OrderType.RESALE, split, true);
        assertThat(payouts.creatorCents()).isEqualTo(950L); // 851 + 99
        assertThat(payouts.sellerCents()).isZero();
        assertThat(payouts.platformCents()).isEqualTo(49L);
        assertThat(payouts.creatorCents() + payouts.sellerCents() + payouts.platformCents()).isEqualTo(999L);
    }

    @Test
    @DisplayName("非法参数：成交额非正、版税越界、Split 三份之和不守恒均抛异常")
    void invalidInputs() {
        assertThatThrownBy(() -> SettlementCalculator.primary(0L)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SettlementCalculator.primary(-1L)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SettlementCalculator.blindBox(0L)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SettlementCalculator.resale(100L, -1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SettlementCalculator.resale(100L, 21)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Split(100L, 5L, 0L, 94L)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new Split(100L, 6L, 0L, 95L)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new Split(100L, -1L, 0L, 101L)).isInstanceOf(IllegalArgumentException.class);
    }
}
