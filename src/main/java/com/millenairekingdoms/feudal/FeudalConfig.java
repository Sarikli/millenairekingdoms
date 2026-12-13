package com.millenairekingdoms.feudal;

import net.neoforged.neoforge.common.ModConfigSpec;

/** Server configuration for 1.3.0 Feudalism and Diplomacy. */
public final class FeudalConfig {
    public static ModConfigSpec.BooleanValue ENABLED;
    public static ModConfigSpec.IntValue FULL_AUTHORITY_DISTANCE;
    public static ModConfigSpec.IntValue ROAD_FULL_AUTHORITY_DISTANCE;
    public static ModConfigSpec.IntValue AUTHORITY_FALLOFF_DISTANCE;
    public static ModConfigSpec.DoubleValue MIN_DISTANCE_AUTHORITY;
    public static ModConfigSpec.DoubleValue ROAD_AUTHORITY_BONUS;
    public static ModConfigSpec.IntValue DEFAULT_LOYALTY;
    public static ModConfigSpec.IntValue CONQUERED_INITIAL_LOYALTY;
    public static ModConfigSpec.IntValue FOREIGN_CULTURE_DAILY_PENALTY;
    public static ModConfigSpec.IntValue INTEGRATION_REQUIRED_DAYS;
    public static ModConfigSpec.IntValue ROAD_DAILY_LOYALTY_BONUS;
    public static ModConfigSpec.IntValue PEACE_DAILY_LOYALTY_BONUS;
    public static ModConfigSpec.IntValue DEVELOPED_SEAT_DAILY_LOYALTY_BONUS;
    public static ModConfigSpec.IntValue TAX_RELIEF_DURATION_DAYS;
    public static ModConfigSpec.IntValue TAX_RELIEF_DAILY_LOYALTY_BONUS;
    public static ModConfigSpec.IntValue MAX_DISTANCE_DAILY_PENALTY;
    public static ModConfigSpec.IntValue WAR_EXHAUSTION_START_DAYS;
    public static ModConfigSpec.IntValue RAID_LOSS_MEMORY_DAYS;
    public static ModConfigSpec.IntValue RAID_LOSS_DAILY_PENALTY;
    public static ModConfigSpec.IntValue BANKRUPT_DAILY_PENALTY;
    public static ModConfigSpec.IntValue UNREST_THRESHOLD;
    public static ModConfigSpec.IntValue CRITICAL_UNREST_THRESHOLD;

    public record Settings(boolean enabled, int fullAuthorityDistance, int roadFullAuthorityDistance,
            int authorityFalloffDistance, double minDistanceAuthority, double roadAuthorityBonus, int defaultLoyalty,
            int conqueredInitialLoyalty, int foreignCultureDailyPenalty, int integrationRequiredDays,
            int roadDailyLoyaltyBonus, int peaceDailyLoyaltyBonus, int developedSeatDailyLoyaltyBonus,
            int taxReliefDurationDays, int taxReliefDailyLoyaltyBonus, int maxDistanceDailyPenalty,
            int warExhaustionStartDays, int raidLossMemoryDays, int raidLossDailyPenalty, int bankruptDailyPenalty,
            int unrestThreshold, int criticalUnrestThreshold) {
        public static final Settings DEFAULT = new Settings(
                true, 200, 450, 600, 0.20, 0.20, 75, 45, 3, 60, 2, 1, 1, 10, 4, 4, 10, 10, 3, 2, 40, 20);
    }

    private FeudalConfig() {}

    public static void define(ModConfigSpec.Builder b) {
        b.comment("Feudalism and Diplomacy: distance authority, village loyalty, cultural integration, fiefs, and vassals.")
                .push("feudalism");
        ENABLED = b.comment("Enable feudal distance authority, village loyalty, fiefs, vassals, and diplomatic treaties.")
                .define("enabled", true);
        FULL_AUTHORITY_DISTANCE = b.comment("Horizontal distance in blocks where non-road member villages keep 100% authority.")
                .defineInRange("fullAuthorityDistance", 200, 32, 10000);
        ROAD_FULL_AUTHORITY_DISTANCE = b.comment("Horizontal distance in blocks where road-connected villages keep 100% authority.")
                .defineInRange("roadFullAuthorityDistance", 450, 64, 20000);
        AUTHORITY_FALLOFF_DISTANCE = b.comment("Distance span beyond full authority over which authority decays toward the minimum.")
                .defineInRange("authorityFalloffDistance", 600, 64, 20000);
        MIN_DISTANCE_AUTHORITY = b.comment("Floor authority ratio from distance alone before road bonuses.")
                .defineInRange("minDistanceAuthority", 0.20, 0.0, 1.0);
        ROAD_AUTHORITY_BONUS = b.comment("Flat authority bonus granted when the village has a completed road to its governing seat.")
                .defineInRange("roadAuthorityBonus", 0.20, 0.0, 0.50);
        DEFAULT_LOYALTY = b.comment("Starting loyalty (0..100) for existing or peacefully attached member villages.")
                .defineInRange("defaultLoyalty", 75, 10, 100);
        CONQUERED_INITIAL_LOYALTY = b.comment("Starting loyalty (0..100) assigned to a village immediately after conquest.")
                .defineInRange("conqueredInitialLoyalty", 45, 5, 100);
        FOREIGN_CULTURE_DAILY_PENALTY = b.comment("Maximum daily loyalty penalty for an unintegrated foreign-culture village.")
                .defineInRange("foreignCultureDailyPenalty", 3, 0, 20);
        INTEGRATION_REQUIRED_DAYS = b.comment("Integration progress days needed to eliminate foreign-culture friction.")
                .defineInRange("integrationRequiredDays", 60, 1, 365);
        ROAD_DAILY_LOYALTY_BONUS = b.comment("Daily loyalty bonus when the village is road-connected to its governing seat.")
                .defineInRange("roadDailyLoyaltyBonus", 2, 0, 10);
        PEACE_DAILY_LOYALTY_BONUS = b.comment("Daily loyalty bonus when the kingdom is at peace and solvent.")
                .defineInRange("peaceDailyLoyaltyBonus", 1, 0, 10);
        DEVELOPED_SEAT_DAILY_LOYALTY_BONUS = b.comment("Daily loyalty bonus when the governing seat has at least town hall level 3.")
                .defineInRange("developedSeatDailyLoyaltyBonus", 1, 0, 10);
        TAX_RELIEF_DURATION_DAYS = b.comment("Duration in kingdom days for a granted village tax exemption.")
                .defineInRange("taxReliefDurationDays", 10, 1, 120);
        TAX_RELIEF_DAILY_LOYALTY_BONUS = b.comment("Daily loyalty bonus while a village receives tax relief.")
                .defineInRange("taxReliefDailyLoyaltyBonus", 4, 1, 25);
        MAX_DISTANCE_DAILY_PENALTY = b.comment("Maximum daily loyalty penalty at minimum administrative authority.")
                .defineInRange("maxDistanceDailyPenalty", 4, 0, 20);
        WAR_EXHAUSTION_START_DAYS = b.comment("Active war duration in days after which war exhaustion loyalty penalties begin.")
                .defineInRange("warExhaustionStartDays", 10, 1, 120);
        RAID_LOSS_MEMORY_DAYS = b.comment("Days after a conquest raid defeat during which the lost village suffers raid trauma.")
                .defineInRange("raidLossMemoryDays", 10, 1, 60);
        RAID_LOSS_DAILY_PENALTY = b.comment("Daily loyalty penalty following a recent raid defeat.")
                .defineInRange("raidLossDailyPenalty", 3, 0, 20);
        BANKRUPT_DAILY_PENALTY = b.comment("Daily loyalty penalty when a loaded capital treasury is completely empty.")
                .defineInRange("bankruptDailyPenalty", 2, 0, 15);
        UNREST_THRESHOLD = b.comment("Loyalty threshold below which a village enters unrest and loses half its tax yield.")
                .defineInRange("unrestThreshold", 40, 1, 90);
        CRITICAL_UNREST_THRESHOLD = b.comment("Critical loyalty threshold below which tax falls to 25% and secession looms.")
                .defineInRange("criticalUnrestThreshold", 20, 1, 80);
        b.pop();
    }

    public static Settings current() {
        return new Settings(
                ENABLED.get(),
                FULL_AUTHORITY_DISTANCE.get(),
                ROAD_FULL_AUTHORITY_DISTANCE.get(),
                AUTHORITY_FALLOFF_DISTANCE.get(),
                MIN_DISTANCE_AUTHORITY.get(),
                ROAD_AUTHORITY_BONUS.get(),
                DEFAULT_LOYALTY.get(),
                CONQUERED_INITIAL_LOYALTY.get(),
                FOREIGN_CULTURE_DAILY_PENALTY.get(),
                INTEGRATION_REQUIRED_DAYS.get(),
                ROAD_DAILY_LOYALTY_BONUS.get(),
                PEACE_DAILY_LOYALTY_BONUS.get(),
                DEVELOPED_SEAT_DAILY_LOYALTY_BONUS.get(),
                TAX_RELIEF_DURATION_DAYS.get(),
                TAX_RELIEF_DAILY_LOYALTY_BONUS.get(),
                MAX_DISTANCE_DAILY_PENALTY.get(),
                WAR_EXHAUSTION_START_DAYS.get(),
                RAID_LOSS_MEMORY_DAYS.get(),
                RAID_LOSS_DAILY_PENALTY.get(),
                BANKRUPT_DAILY_PENALTY.get(),
                UNREST_THRESHOLD.get(),
                CRITICAL_UNREST_THRESHOLD.get());
    }
}
