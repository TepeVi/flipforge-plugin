package com.fliphelper;

import lombok.Builder;
import lombok.Value;

@Value
@Builder
public class FlipCandidate
{
    int itemId;
    String name;
    int recommendedBuyPrice;
    int recommendedSellPrice;
    int netProfitPerItem;
    int quantityToFlip;
    long totalEstimatedProfit;
    double roiPercentage;
    String predictedTrend;
    double expectedPriceChangePct;
    int estimatedFillMinutes;
    String riskLevel;
    int confidenceScore;
    double score;
    /** Historiasta arvioitu todennäköisyys, että osto/myynti täyttyy valitussa ajassa (0 = ei tietoa). */
    double pBuy;
    double pSell;
}