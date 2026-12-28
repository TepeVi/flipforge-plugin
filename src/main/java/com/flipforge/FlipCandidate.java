package com.flipforge;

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
    /** Probability (from history) that the buy/sell fills within the chosen time (0 = unknown). */
    double pBuy;
    double pSell;
}