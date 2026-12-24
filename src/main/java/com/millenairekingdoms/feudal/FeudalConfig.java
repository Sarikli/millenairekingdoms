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
    public static ModConfigSpec.IntValue VASSAL_MIN_CAPITAL_LEVEL;
    public static ModConfigSpec.IntValue VASSAL_DEFAULT_LOYALTY;
    public static ModConfigSpec.IntValue VASSAL_TRANSFER_LOYALTY_BONUS;
    public static ModConfigSpec.IntValue VASSAL_DISOBEDIENCE_THRESHOLD;
    public static ModConfigSpec.IntValue VASSAL_REBELLION_THRESHOLD;
    public static ModConfigSpec.IntValue VILLAGE_CHAIN_REBELLION_THRESHOLD;
    public static ModConfigSpec.IntValue CROWN_CLAIM_DURATION_DAYS;
    public static ModConfigSpec.IntValue SHATTER_MIN_VILLAGES;
    public static ModConfigSpec.IntValue SHATTER_LOW_LOYALTY_AVERAGE;
    public static ModConfigSpec.IntValue VASSAL_DEFAULT_TRIBUTE_PERCENT;
    public static ModConfigSpec.IntValue VASSAL_TRIBUTE_INTERVAL_DAYS;
    public static ModConfigSpec.BooleanValue VASSAL_AUTO_DEFENSE;
    public static ModConfigSpec.IntValue INDEPENDENCE_HOLD_DAYS;
    public static ModConfigSpec.IntValue INDEPENDENCE_TRUCE_DAYS;
    public static ModConfigSpec.IntValue DEFENSIVE_PACT_DURATION_DAYS;
    public static ModConfigSpec.IntValue DEFENSIVE_PACT_MIN_RELATION;
    public static ModConfigSpec.IntValue MAX_DEFENSIVE_PACTS_PER_KINGDOM;
    public static ModConfigSpec.IntValue DIPLOMATIC_PROPOSAL_EXPIRY_DAYS;
    public static ModConfigSpec.IntValue VASSAL_OFFER_MIN_RELATION;
    public static ModConfigSpec.IntValue MAX_VASSALS_PER_SUZERAIN;
    public static ModConfigSpec.IntValue VILLAGE_BASE_UPKEEP;
    public static ModConfigSpec.IntValue VILLAGE_MAX_DISTANCE_UPKEEP;
    public static ModConfigSpec.IntValue VILLAGE_UNREST_UPKEEP;
    public static ModConfigSpec.IntValue VILLAGE_CRITICAL_UNREST_UPKEEP;
    public static ModConfigSpec.IntValue VILLAGE_FOREIGN_UPKEEP;
    public static ModConfigSpec.IntValue STABLE_LOYALTY_THRESHOLD;
    public static ModConfigSpec.IntValue STABLE_REQUIRED_DAYS;
    public static ModConfigSpec.IntValue PROSPEROUS_LOYALTY_THRESHOLD;
    public static ModConfigSpec.IntValue PROSPEROUS_REQUIRED_DAYS;
    public static ModConfigSpec.IntValue EMERGENCY_TAX_COOLDOWN_DAYS;
    public static ModConfigSpec.IntValue EMERGENCY_TAX_LOYALTY_COST;
    public static ModConfigSpec.IntValue EMERGENCY_TAX_GROSS_DAYS;
    public static ModConfigSpec.IntValue RAID_DEFEAT_LOYALTY_PENALTY;
    public static ModConfigSpec.IntValue RAID_DEFEAT_COOLDOWN_DAYS;

    public record Settings(boolean enabled, int fullAuthorityDistance, int roadFullAuthorityDistance,
            int authorityFalloffDistance, double minDistanceAuthority, double roadAuthorityBonus, int defaultLoyalty,
            int conqueredInitialLoyalty, int foreignCultureDailyPenalty, int integrationRequiredDays,
            int roadDailyLoyaltyBonus, int peaceDailyLoyaltyBonus, int developedSeatDailyLoyaltyBonus,
            int taxReliefDurationDays, int taxReliefDailyLoyaltyBonus, int maxDistanceDailyPenalty,
            int warExhaustionStartDays, int raidLossMemoryDays, int raidLossDailyPenalty, int bankruptDailyPenalty,
            int unrestThreshold, int criticalUnrestThreshold, int vassalMinCapitalLevel, int vassalDefaultLoyalty,
            int vassalTransferLoyaltyBonus, int vassalDisobedienceThreshold, int vassalRebellionThreshold,
            int villageChainRebellionThreshold,
            int crownClaimDurationDays, int shatterMinVillages, int shatterLowLoyaltyAverage,
            int vassalDefaultTributePercent, int vassalTributeIntervalDays, boolean vassalAutoDefense,
            int independenceHoldDays, int independenceTruceDays, int defensivePactDurationDays,
            int defensivePactMinRelation, int maxDefensivePactsPerKingdom, int diplomaticProposalExpiryDays,
            int vassalOfferMinRelation, int maxVassalsPerSuzerain,
            int villageBaseUpkeep, int villageMaxDistanceUpkeep, int villageUnrestUpkeep,
            int villageCriticalUnrestUpkeep, int villageForeignUpkeep,
            int stableLoyaltyThreshold, int stableRequiredDays,
            int prosperousLoyaltyThreshold, int prosperousRequiredDays,
            int emergencyTaxCooldownDays, int emergencyTaxLoyaltyCost, int emergencyTaxGrossDays,
            int raidDefeatLoyaltyPenalty, int raidDefeatCooldownDays) {
        public static final Settings DEFAULT = new Settings(
                true, 200, 450, 600, 0.20, 0.20, 75, 45, 3, 60, 2, 1, 1, 10, 4, 4, 10, 10, 3, 2, 40, 20,
                3, 75, 15, 50, 25, 25, 45, 5, 30, 25, 1, true, 12, 20, 30, 30, 2, 5, 25, 3,
                1, 4, 2, 4, 2, 70, 5, 90, 15, 10, 15, 3, 5, 2);
    }

    private FeudalConfig() {}

    public static void define(ModConfigSpec.Builder b) {
        b.comment("Feudalism and Diplomacy: distance authority, village loyalty, cultural integration, vassals, and treaties.")
                .push("feudalism");
        ENABLED = b.comment("Enable feudal distance authority, village loyalty, vassals, and diplomatic treaties.")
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
        VASSAL_MIN_CAPITAL_LEVEL = b.comment("Minimum town hall level required to found a vassal kingdom from an owned member village.")
                .defineInRange("vassalMinCapitalLevel", 3, 1, 10);
        VASSAL_DEFAULT_LOYALTY = b.comment("Starting loyalty (0..100) for newly established vassal kingdoms.")
                .defineInRange("vassalDefaultLoyalty", 75, 10, 100);
        VASSAL_TRANSFER_LOYALTY_BONUS = b.comment("Immediate loyalty bonus granted to a vassal when a member village is transferred to it.")
                .defineInRange("vassalTransferLoyaltyBonus", 15, 0, 50);
        VASSAL_DISOBEDIENCE_THRESHOLD = b.comment("Vassal loyalty threshold below which tribute is withheld, vassals skip mutual defense, and chain uprisings trigger.")
                .defineInRange("vassalDisobedienceThreshold", 50, 10, 90);
        VASSAL_REBELLION_THRESHOLD = b.comment("Vassal loyalty threshold below which daily logarithmic independence war risk begins.")
                .defineInRange("vassalRebellionThreshold", 25, 5, 60);
        VILLAGE_CHAIN_REBELLION_THRESHOLD = b.comment("Member village loyalty threshold below which villages join a triggered zero-loyalty chain rebellion.")
                .defineInRange("villageChainRebellionThreshold", 25, 5, 60);
        CROWN_CLAIM_DURATION_DAYS = b.comment("Duration in kingdom days for historical crown claims over seceded realms.")
                .defineInRange("crownClaimDurationDays", 45, 1, 365);
        SHATTER_MIN_VILLAGES = b.comment("Minimum total villages a kingdom must hold to be eligible for imperial realm shattering.")
                .defineInRange("shatterMinVillages", 5, 4, 50);
        SHATTER_LOW_LOYALTY_AVERAGE = b.comment("Maximum average non-capital loyalty eligible to trigger imperial realm shattering.")
                .defineInRange("shatterLowLoyaltyAverage", 30, 5, 60);
        VASSAL_DEFAULT_TRIBUTE_PERCENT = b.comment("Default percentage of daily gross income a vassal kingdom pays as tribute to its suzerain.")
                .defineInRange("vassalDefaultTributePercent", 25, 0, 50);
        VASSAL_TRIBUTE_INTERVAL_DAYS = b.comment("Kingdom days between dispatched vassal tribute caravans.")
                .defineInRange("vassalTributeIntervalDays", 1, 1, 30);
        VASSAL_AUTO_DEFENSE = b.comment("If true, external war declarations against a vassal are intercepted by its free suzerain.")
                .define("vassalAutoDefense", true);
        INDEPENDENCE_HOLD_DAYS = b.comment("Days a rebelling vassal must hold without its capital opening to win sovereignty.")
                .defineInRange("independenceHoldDays", 12, 3, 60);
        INDEPENDENCE_TRUCE_DAYS = b.comment("Truce duration in kingdom days granted after a vassal wins independence.")
                .defineInRange("independenceTruceDays", 20, 0, 120);
        DEFENSIVE_PACT_DURATION_DAYS = b.comment("Duration in kingdom days for a newly signed defensive pact.")
                .defineInRange("defensivePactDurationDays", 30, 5, 180);
        DEFENSIVE_PACT_MIN_RELATION = b.comment("Base capital relation required for an NPC kingdom to sign a defensive pact.")
                .defineInRange("defensivePactMinRelation", 30, -100, 100);
        MAX_DEFENSIVE_PACTS_PER_KINGDOM = b.comment("Maximum active defensive pacts one sovereign kingdom may hold.")
                .defineInRange("maxDefensivePactsPerKingdom", 2, 1, 5);
        DIPLOMATIC_PROPOSAL_EXPIRY_DAYS = b.comment("Kingdom days before an unanswered diplomatic proposal expires.")
                .defineInRange("diplomaticProposalExpiryDays", 5, 1, 30);
        VASSAL_OFFER_MIN_RELATION = b.comment("Base capital relation required for an NPC kingdom to consider a vassalage offer.")
                .defineInRange("vassalOfferMinRelation", 25, -100, 100);
        MAX_VASSALS_PER_SUZERAIN = b.comment("Maximum active vassal kingdoms a single suzerain may hold.")
                .defineInRange("maxVassalsPerSuzerain", 3, 1, 10);
        VILLAGE_BASE_UPKEEP = b.comment("Base daily administrative and garrison upkeep in deniers per non-capital member village.")
                .defineInRange("villageBaseUpkeep", 1, 0, 50);
        VILLAGE_MAX_DISTANCE_UPKEEP = b.comment("Maximum additional daily upkeep at minimum administrative authority.")
                .defineInRange("villageMaxDistanceUpkeep", 4, 0, 50);
        VILLAGE_UNREST_UPKEEP = b.comment("Additional daily garrison upkeep when a village is in unrest (loyalty below unrestThreshold).")
                .defineInRange("villageUnrestUpkeep", 2, 0, 50);
        VILLAGE_CRITICAL_UNREST_UPKEEP = b.comment("Additional daily garrison upkeep when a village is in critical unrest.")
                .defineInRange("villageCriticalUnrestUpkeep", 4, 0, 50);
        VILLAGE_FOREIGN_UPKEEP = b.comment("Additional daily garrison upkeep for an unintegrated foreign-culture village.")
                .defineInRange("villageForeignUpkeep", 2, 0, 50);
        STABLE_LOYALTY_THRESHOLD = b.comment("Loyalty threshold required to progress toward the Stable prosperity tier.")
                .defineInRange("stableLoyaltyThreshold", 70, 50, 100);
        STABLE_REQUIRED_DAYS = b.comment("Consecutive days at or above stableLoyaltyThreshold to reach Stable tier.")
                .defineInRange("stableRequiredDays", 5, 1, 60);
        PROSPEROUS_LOYALTY_THRESHOLD = b.comment("Loyalty threshold required to progress from Stable to Prosperous tier.")
                .defineInRange("prosperousLoyaltyThreshold", 90, 60, 100);
        PROSPEROUS_REQUIRED_DAYS = b.comment("Consecutive days at or above prosperousLoyaltyThreshold to reach Prosperous tier.")
                .defineInRange("prosperousRequiredDays", 15, 1, 120);
        EMERGENCY_TAX_COOLDOWN_DAYS = b.comment("Cooldown in kingdom days between Emergency War Tax levies.")
                .defineInRange("emergencyTaxCooldownDays", 10, 1, 120);
        EMERGENCY_TAX_LOYALTY_COST = b.comment("Loyalty penalty applied to every non-capital member village when levying Emergency War Tax.")
                .defineInRange("emergencyTaxLoyaltyCost", 15, 1, 50);
        EMERGENCY_TAX_GROSS_DAYS = b.comment("Number of gross daily tax days immediately collected by Emergency War Tax.")
                .defineInRange("emergencyTaxGrossDays", 3, 1, 10);
        RAID_DEFEAT_LOYALTY_PENALTY = b.comment("Immediate loyalty penalty applied to the attacking source village after a failed raid.")
                .defineInRange("raidDefeatLoyaltyPenalty", 5, 0, 50);
        RAID_DEFEAT_COOLDOWN_DAYS = b.comment("Kingdom days an attacking source village must recover after a failed raid before launching another.")
                .defineInRange("raidDefeatCooldownDays", 2, 0, 30);
        b.pop();
    }

    public static Settings current() {
        if (ENABLED == null)
            return Settings.DEFAULT;
        try {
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
                    CRITICAL_UNREST_THRESHOLD.get(),
                    VASSAL_MIN_CAPITAL_LEVEL.get(),
                    VASSAL_DEFAULT_LOYALTY.get(),
                    VASSAL_TRANSFER_LOYALTY_BONUS.get(),
                    VASSAL_DISOBEDIENCE_THRESHOLD.get(),
                    VASSAL_REBELLION_THRESHOLD.get(),
                    VILLAGE_CHAIN_REBELLION_THRESHOLD.get(),
                    CROWN_CLAIM_DURATION_DAYS.get(),
                    SHATTER_MIN_VILLAGES.get(),
                    SHATTER_LOW_LOYALTY_AVERAGE.get(),
                    VASSAL_DEFAULT_TRIBUTE_PERCENT.get(),
                    VASSAL_TRIBUTE_INTERVAL_DAYS.get(),
                    VASSAL_AUTO_DEFENSE.get(),
                    INDEPENDENCE_HOLD_DAYS.get(),
                    INDEPENDENCE_TRUCE_DAYS.get(),
                    DEFENSIVE_PACT_DURATION_DAYS.get(),
                    DEFENSIVE_PACT_MIN_RELATION.get(),
                    MAX_DEFENSIVE_PACTS_PER_KINGDOM.get(),
                    DIPLOMATIC_PROPOSAL_EXPIRY_DAYS.get(),
                    VASSAL_OFFER_MIN_RELATION.get(),
                    MAX_VASSALS_PER_SUZERAIN.get(),
                    VILLAGE_BASE_UPKEEP.get(),
                    VILLAGE_MAX_DISTANCE_UPKEEP.get(),
                    VILLAGE_UNREST_UPKEEP.get(),
                    VILLAGE_CRITICAL_UNREST_UPKEEP.get(),
                    VILLAGE_FOREIGN_UPKEEP.get(),
                    STABLE_LOYALTY_THRESHOLD.get(),
                    STABLE_REQUIRED_DAYS.get(),
                    PROSPEROUS_LOYALTY_THRESHOLD.get(),
                    PROSPEROUS_REQUIRED_DAYS.get(),
                    EMERGENCY_TAX_COOLDOWN_DAYS.get(),
                    EMERGENCY_TAX_LOYALTY_COST.get(),
                    EMERGENCY_TAX_GROSS_DAYS.get(),
                    RAID_DEFEAT_LOYALTY_PENALTY.get(),
                    RAID_DEFEAT_COOLDOWN_DAYS.get());
        } catch (IllegalStateException notLoaded) {
            return Settings.DEFAULT;
        }
    }
}
