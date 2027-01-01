package com.millenairekingdoms.feudal;

import com.millenairekingdoms.kingdom.KingdomSavedData;
import com.millenairekingdoms.kingdom.KingdomSavedData.Pair;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * Independently versioned SavedData store ({@code data/millenairekingdoms_feudal.dat}) for 1.3.0 Feudalism and
 * Diplomacy. Kept separate from {@link KingdomSavedData} so existing 1.2.x saves upgrade cleanly without migration risk.
 */
public final class FeudalSavedData extends SavedData {
    public static final String NAME = "millenairekingdoms_feudal";
    public static final int FORMAT = 1;

    public enum ProsperityTier {
        NORMAL(0, 1.0, 1.0),
        STABLE(1, 1.15, 0.75),
        PROSPEROUS(2, 1.50, 0.50);

        private final int level;
        private final double taxMultiplier;
        private final double upkeepMultiplier;

        ProsperityTier(int level, double taxMultiplier, double upkeepMultiplier) {
            this.level = level;
            this.taxMultiplier = taxMultiplier;
            this.upkeepMultiplier = upkeepMultiplier;
        }

        public int level() {
            return level;
        }

        public double taxMultiplier() {
            return taxMultiplier;
        }

        public double upkeepMultiplier() {
            return upkeepMultiplier;
        }

        public ProsperityTier stepDown() {
            return switch (this) {
                case PROSPEROUS -> STABLE;
                case STABLE, NORMAL -> NORMAL;
            };
        }

        public static ProsperityTier fromLevel(int level) {
            return switch (Math.clamp(level, 0, 2)) {
                case 2 -> PROSPEROUS;
                case 1 -> STABLE;
                default -> NORMAL;
            };
        }
    }

    public record VillageLoyaltyState(UUID villageId, UUID ownerKingdomId, int loyalty, int integrationDays,
            long taxReliefUntilDay, long lastRaidLossDay, ProsperityTier prosperityTier, int prosperityStreakDays,
            long raidCooldownUntilDay) {
        public VillageLoyaltyState {
            Objects.requireNonNull(villageId, "villageId");
            Objects.requireNonNull(ownerKingdomId, "ownerKingdomId");
            loyalty = Math.clamp(loyalty, 0, 100);
            integrationDays = Math.max(0, integrationDays);
            prosperityTier = prosperityTier == null ? ProsperityTier.NORMAL : prosperityTier;
            prosperityStreakDays = Math.max(0, prosperityStreakDays);
        }

        public VillageLoyaltyState(UUID villageId, UUID ownerKingdomId, int loyalty, int integrationDays,
                long taxReliefUntilDay, long lastRaidLossDay) {
            this(villageId, ownerKingdomId, loyalty, integrationDays, taxReliefUntilDay, lastRaidLossDay,
                    ProsperityTier.NORMAL, 0, -1L);
        }

        public boolean isTaxReliefActive(long currentDay) {
            return taxReliefUntilDay >= 0L && currentDay >= 0L && currentDay <= taxReliefUntilDay;
        }

        public boolean hasRecentRaidLoss(long currentDay, int memoryDays) {
            return lastRaidLossDay >= 0L && currentDay >= lastRaidLossDay
                    && (currentDay - lastRaidLossDay) < Math.max(0, memoryDays);
        }

        public boolean isRaidOnCooldown(long currentDay) {
            return raidCooldownUntilDay >= 0L && currentDay >= 0L && currentDay < raidCooldownUntilDay;
        }
    }

    public record VassalContract(UUID vassalKingdomId, UUID suzerainKingdomId, int tributePercent, long startDay,
            long lastTributeDay, int loyalty, boolean tributeWithheld) {
        public VassalContract {
            Objects.requireNonNull(vassalKingdomId, "vassalKingdomId");
            Objects.requireNonNull(suzerainKingdomId, "suzerainKingdomId");
            tributePercent = Math.clamp(tributePercent, 0, 50);
            loyalty = Math.clamp(loyalty, 0, 100);
        }
    }

    public record CrownClaim(UUID claimantKingdomId, UUID targetKingdomId, UUID formerCapitalId, long createdDay,
            long expiresDay, String reason) {
        public CrownClaim {
            Objects.requireNonNull(claimantKingdomId, "claimantKingdomId");
            Objects.requireNonNull(targetKingdomId, "targetKingdomId");
            Objects.requireNonNull(formerCapitalId, "formerCapitalId");
            reason = reason == null ? "" : reason;
        }
    }

    public record DefensivePact(Pair kingdoms, long createdDay, long expiresDay) {
        public DefensivePact {
            Objects.requireNonNull(kingdoms, "kingdoms");
        }
    }

    public enum TributeStatus {
        IN_TRANSIT,
        DELIVERED,
        AMBUSHED,
        CANCELLED
    }

    public enum ProposalKind {
        DEFENSIVE_PACT,
        OFFER_VASSALAGE,
        REQUEST_PROTECTION
    }

    public record DiplomaticProposal(UUID id, ProposalKind kind, UUID proposerKingdomId, UUID recipientKingdomId,
            int tributePercent, long createdDay, long expiresDay) {
        public DiplomaticProposal {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(proposerKingdomId, "proposerKingdomId");
            Objects.requireNonNull(recipientKingdomId, "recipientKingdomId");
            tributePercent = Math.clamp(tributePercent, 0, 75);
        }
    }

    public enum PeaceTermKind {
        WHITE_PEACE,
        WAR_REPARATIONS,
        CEDE_TERRITORY,
        FORCED_VASSALIZATION
    }

    public record PeaceProposal(UUID warId, UUID proposerKingdomId, PeaceTermKind kind, UUID beneficiaryKingdomId,
            long reparationsDeniers, UUID cededVillageId, int tributePercent, long createdDay) {
        public PeaceProposal {
            Objects.requireNonNull(warId, "warId");
            Objects.requireNonNull(proposerKingdomId, "proposerKingdomId");
            Objects.requireNonNull(kind, "kind");
            if (kind != PeaceTermKind.WHITE_PEACE)
                Objects.requireNonNull(beneficiaryKingdomId, "beneficiaryKingdomId");
            reparationsDeniers = Math.max(0L, reparationsDeniers);
            tributePercent = Math.clamp(tributePercent, 0, 75);
        }
    }

    public record ReparationObligation(UUID payerKingdomId, UUID beneficiaryKingdomId, long remainingDeniers,
            long createdDay) {
        public ReparationObligation {
            Objects.requireNonNull(payerKingdomId, "payerKingdomId");
            Objects.requireNonNull(beneficiaryKingdomId, "beneficiaryKingdomId");
            remainingDeniers = Math.max(0L, remainingDeniers);
        }
    }

    public record TributeShipment(UUID id, UUID vassalKingdomId, UUID suzerainKingdomId, UUID sourceCapitalId,
            UUID destinationCapitalId, long amountDeniers, long dispatchedDay, long dispatchedTick, long dueTick,
            TributeStatus status) {
        public TributeShipment {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(vassalKingdomId, "vassalKingdomId");
            Objects.requireNonNull(suzerainKingdomId, "suzerainKingdomId");
            Objects.requireNonNull(sourceCapitalId, "sourceCapitalId");
            Objects.requireNonNull(destinationCapitalId, "destinationCapitalId");
            Objects.requireNonNull(status, "status");
            amountDeniers = Math.max(0L, amountDeniers);
        }

        public boolean terminal() {
            return status != TributeStatus.IN_TRANSIT;
        }
    }

    private record DirectedPair(UUID from, UUID to) {}

    private long lastProcessedDay = -1L;
    private long lastVassalDay = -1L;
    private long lastDiplomacyDay = -1L;
    private final Map<UUID, VillageLoyaltyState> villages = new LinkedHashMap<>();
    private final Map<UUID, VassalContract> vassals = new LinkedHashMap<>();
    private final Map<UUID, Long> tributeAccrued = new LinkedHashMap<>();
    private final Map<UUID, Long> crownOwed = new LinkedHashMap<>();
    private final Map<UUID, TributeShipment> tributeShipments = new LinkedHashMap<>();
    private final Set<UUID> independenceWars = new LinkedHashSet<>();
    private final Map<DirectedPair, CrownClaim> claims = new LinkedHashMap<>();
    private final Map<Pair, DefensivePact> pacts = new LinkedHashMap<>();
    private final Map<UUID, DiplomaticProposal> proposals = new LinkedHashMap<>();
    private final Map<UUID, PeaceProposal> peaceProposals = new LinkedHashMap<>();
    private final Map<UUID, ReparationObligation> reparations = new LinkedHashMap<>();
    private final Map<UUID, Long> treasuryDebt = new LinkedHashMap<>();
    private final Map<UUID, Long> emergencyTaxLastDay = new LinkedHashMap<>();
    public record PendingPoolReservation(UUID orderId, UUID kingdomId, long amountDeniers) {
        public PendingPoolReservation {
            Objects.requireNonNull(orderId, "orderId");
            Objects.requireNonNull(kingdomId, "kingdomId");
            if (amountDeniers <= 0L)
                throw new IllegalArgumentException("amountDeniers must be positive");
        }
    }

    public record AnnexationWrit(UUID id, UUID playerId, UUID kingdomId, UUID targetVillageId,
            long createdDay, long expiresDay) {
        public AnnexationWrit {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(kingdomId, "kingdomId");
            Objects.requireNonNull(targetVillageId, "targetVillageId");
            createdDay = Math.max(0L, createdDay);
            expiresDay = Math.max(createdDay, expiresDay);
        }
    }

    private final Map<UUID, Long> villageRaidCooldownUntilDay = new LinkedHashMap<>();
    private final Map<UUID, PendingPoolReservation> pendingExpeditionPayments = new LinkedHashMap<>();
    private final Map<UUID, AnnexationWrit> annexationWrits = new LinkedHashMap<>();

    public FeudalSavedData() {}

    public static FeudalSavedData get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(FeudalSavedData::new, FeudalSavedData::load, null),
                NAME);
    }

    public long lastProcessedDay() {
        return lastProcessedDay;
    }

    public void setLastProcessedDay(long day) {
        if (this.lastProcessedDay != day) {
            this.lastProcessedDay = day;
            setDirty();
        }
    }

    public long lastVassalDay() {
        return lastVassalDay;
    }

    public void setLastVassalDay(long day) {
        if (this.lastVassalDay != day) {
            this.lastVassalDay = day;
            setDirty();
        }
    }

    public long tributeAccrued(UUID vassalKingdomId) {
        return vassalKingdomId == null ? 0L : tributeAccrued.getOrDefault(vassalKingdomId, 0L);
    }

    public Map<UUID, Long> tributeAccrued() {
        return Map.copyOf(tributeAccrued);
    }

    public void addTributeAccrued(UUID vassalKingdomId, long amount) {
        if (vassalKingdomId == null || amount <= 0L)
            return;
        tributeAccrued.merge(vassalKingdomId, amount, Math::addExact);
        setDirty();
    }

    public long clearTributeAccrued(UUID vassalKingdomId) {
        if (vassalKingdomId == null)
            return 0L;
        Long removed = tributeAccrued.remove(vassalKingdomId);
        if (removed != null && removed > 0L) {
            setDirty();
            return removed;
        }
        return 0L;
    }

    public long crownOwed(UUID kingdomId) {
        return kingdomId == null ? 0L : crownOwed.getOrDefault(kingdomId, 0L);
    }

    public Map<UUID, Long> crownOwed() {
        return Map.copyOf(crownOwed);
    }

    public void addCrownOwed(UUID kingdomId, long amount) {
        if (kingdomId == null || amount <= 0L)
            return;
        crownOwed.merge(kingdomId, amount, Math::addExact);
        setDirty();
    }

    public void consumeCrownOwed(UUID kingdomId, long delivered) {
        if (kingdomId == null || delivered <= 0L)
            return;
        long current = crownOwed.getOrDefault(kingdomId, 0L);
        if (current <= 0L)
            return;
        long remaining = current - delivered;
        if (remaining <= 0L)
            crownOwed.remove(kingdomId);
        else
            crownOwed.put(kingdomId, remaining);
        setDirty();
    }

    public long treasuryDebt(UUID kingdomId) {
        return kingdomId == null ? 0L : treasuryDebt.getOrDefault(kingdomId, 0L);
    }

    public Map<UUID, Long> allTreasuryDebts() {
        return Map.copyOf(treasuryDebt);
    }

    public void addTreasuryDebt(UUID kingdomId, long amount) {
        if (kingdomId == null || amount <= 0L)
            return;
        treasuryDebt.merge(kingdomId, amount, Math::addExact);
        setDirty();
    }

    public long reduceTreasuryDebt(UUID kingdomId, long amount) {
        if (kingdomId == null || amount <= 0L)
            return 0L;
        long current = treasuryDebt.getOrDefault(kingdomId, 0L);
        if (current <= 0L)
            return 0L;
        long paid = Math.min(current, amount);
        long remaining = current - paid;
        if (remaining <= 0L)
            treasuryDebt.remove(kingdomId);
        else
            treasuryDebt.put(kingdomId, remaining);
        setDirty();
        return paid;
    }

    public void clearTreasuryDebt(UUID kingdomId) {
        if (kingdomId != null && treasuryDebt.remove(kingdomId) != null)
            setDirty();
    }

    public long emergencyTaxLastDay(UUID kingdomId) {
        return kingdomId == null ? -1L : emergencyTaxLastDay.getOrDefault(kingdomId, -1L);
    }

    public void setEmergencyTaxLastDay(UUID kingdomId, long day) {
        if (kingdomId == null)
            return;
        Long prev = emergencyTaxLastDay.put(kingdomId, day);
        if (prev == null || prev != day)
            setDirty();
    }

    public void clearEmergencyTax(UUID kingdomId) {
        if (kingdomId != null && emergencyTaxLastDay.remove(kingdomId) != null)
            setDirty();
    }

    public long villageRaidCooldownUntilDay(UUID villageId) {
        return villageId == null ? -1L : villageRaidCooldownUntilDay.getOrDefault(villageId, -1L);
    }

    public boolean isVillageRaidOnCooldown(UUID villageId, long currentDay) {
        long until = villageRaidCooldownUntilDay(villageId);
        return until >= 0L && currentDay >= 0L && currentDay < until;
    }

    public void setVillageRaidCooldownUntilDay(UUID villageId, long untilDay) {
        if (villageId == null)
            return;
        if (untilDay < 0L) {
            if (villageRaidCooldownUntilDay.remove(villageId) != null)
                setDirty();
        } else {
            Long prev = villageRaidCooldownUntilDay.put(villageId, untilDay);
            if (prev == null || prev != untilDay)
                setDirty();
        }
    }

    public PendingPoolReservation pendingExpeditionPayment(UUID orderId) {
        return orderId == null ? null : pendingExpeditionPayments.get(orderId);
    }

    public List<PendingPoolReservation> allPendingExpeditionPayments() {
        return List.copyOf(pendingExpeditionPayments.values());
    }

    public void putPendingExpeditionPayment(UUID orderId, UUID kingdomId, long amountDeniers) {
        if (orderId == null || kingdomId == null || amountDeniers <= 0L)
            throw new IllegalArgumentException("Pending expedition payment requires valid IDs and positive amount.");
        pendingExpeditionPayments.put(orderId, new PendingPoolReservation(orderId, kingdomId, amountDeniers));
        setDirty();
    }

    public PendingPoolReservation removePendingExpeditionPayment(UUID orderId) {
        if (orderId == null)
            return null;
        PendingPoolReservation removed = pendingExpeditionPayments.remove(orderId);
        if (removed != null)
            setDirty();
        return removed;
    }

    public AnnexationWrit activeWritForPlayer(UUID playerId, long currentDay) {
        if (playerId == null)
            return null;
        for (AnnexationWrit w : annexationWrits.values()) {
            if (playerId.equals(w.playerId()) && currentDay <= w.expiresDay())
                return w;
        }
        return null;
    }

    public AnnexationWrit activeWritForTarget(UUID kingdomId, UUID targetVillageId, long currentDay) {
        if (kingdomId == null || targetVillageId == null)
            return null;
        for (AnnexationWrit w : annexationWrits.values()) {
            if (kingdomId.equals(w.kingdomId()) && targetVillageId.equals(w.targetVillageId())
                    && currentDay <= w.expiresDay())
                return w;
        }
        return null;
    }

    public List<AnnexationWrit> allAnnexationWrits() {
        return List.copyOf(annexationWrits.values());
    }

    public void putAnnexationWrit(AnnexationWrit writ) {
        if (writ == null)
            throw new IllegalArgumentException("Annexation writ must not be null.");
        annexationWrits.put(writ.id(), writ);
        setDirty();
    }

    public boolean removeAnnexationWrit(UUID writId) {
        if (writId == null)
            return false;
        boolean removed = annexationWrits.remove(writId) != null;
        if (removed)
            setDirty();
        return removed;
    }

    public int purgeExpiredWrits(long currentDay) {
        int removed = 0;
        var it = annexationWrits.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().expiresDay() < currentDay) {
                it.remove();
                removed++;
            }
        }
        if (removed > 0)
            setDirty();
        return removed;
    }

    public TributeShipment tributeShipment(UUID id) {
        return id == null ? null : tributeShipments.get(id);
    }

    public TributeShipment activeTributeForVassal(UUID vassalKingdomId) {
        if (vassalKingdomId == null)
            return null;
        for (TributeShipment ts : tributeShipments.values()) {
            if (vassalKingdomId.equals(ts.vassalKingdomId()) && ts.status() == TributeStatus.IN_TRANSIT)
                return ts;
        }
        return null;
    }

    public List<TributeShipment> inTransitTributeShipments() {
        List<TributeShipment> out = new ArrayList<>();
        for (TributeShipment ts : tributeShipments.values()) {
            if (ts.status() == TributeStatus.IN_TRANSIT)
                out.add(ts);
        }
        return List.copyOf(out);
    }

    public List<TributeShipment> allTributeShipments() {
        return List.copyOf(tributeShipments.values());
    }

    public void putTributeShipment(TributeShipment shipment) {
        Objects.requireNonNull(shipment, "shipment");
        tributeShipments.put(shipment.id(), shipment);
        setDirty();
    }

    public TributeShipment removeTributeShipment(UUID id) {
        if (id == null)
            return null;
        TributeShipment removed = tributeShipments.remove(id);
        if (removed != null)
            setDirty();
        return removed;
    }

    public void pruneTerminalTributeShipments(int maxTerminal) {
        int cap = Math.max(0, maxTerminal);
        List<UUID> terminalIds = new ArrayList<>();
        for (TributeShipment ts : tributeShipments.values()) {
            if (ts.terminal())
                terminalIds.add(ts.id());
        }
        int excess = terminalIds.size() - cap;
        if (excess <= 0)
            return;
        for (int i = 0; i < excess; i++) {
            tributeShipments.remove(terminalIds.get(i));
        }
        setDirty();
    }

    public boolean isIndependenceWar(UUID warId) {
        return warId != null && independenceWars.contains(warId);
    }

    public void markIndependenceWar(UUID warId) {
        if (warId != null && independenceWars.add(warId))
            setDirty();
    }

    public void unmarkIndependenceWar(UUID warId) {
        if (warId != null && independenceWars.remove(warId))
            setDirty();
    }

    public Set<UUID> independenceWars() {
        return Set.copyOf(independenceWars);
    }

    public VillageLoyaltyState villageState(UUID villageId) {
        return villageId == null ? null : villages.get(villageId);
    }

    public void putVillageState(VillageLoyaltyState state) {
        Objects.requireNonNull(state, "state");
        villages.put(state.villageId(), state);
        setDirty();
    }

    public VillageLoyaltyState removeVillageState(UUID villageId) {
        if (villageId == null)
            return null;
        VillageLoyaltyState removed = villages.remove(villageId);
        if (removed != null)
            setDirty();
        return removed;
    }

    public List<VillageLoyaltyState> allVillageStates() {
        return List.copyOf(villages.values());
    }

    public VassalContract vassalContract(UUID vassalKingdomId) {
        return vassalKingdomId == null ? null : vassals.get(vassalKingdomId);
    }

    public List<VassalContract> vassalsOf(UUID suzerainKingdomId) {
        if (suzerainKingdomId == null)
            return List.of();
        List<VassalContract> out = new ArrayList<>();
        for (VassalContract vc : vassals.values()) {
            if (suzerainKingdomId.equals(vc.suzerainKingdomId()))
                out.add(vc);
        }
        return List.copyOf(out);
    }

    public void putVassalContract(VassalContract contract) {
        Objects.requireNonNull(contract, "contract");
        vassals.put(contract.vassalKingdomId(), contract);
        setDirty();
    }

    public VassalContract removeVassalContract(UUID vassalKingdomId) {
        if (vassalKingdomId == null)
            return null;
        VassalContract removed = vassals.remove(vassalKingdomId);
        if (removed != null)
            setDirty();
        return removed;
    }

    public List<VassalContract> allVassalContracts() {
        return List.copyOf(vassals.values());
    }

    public CrownClaim claim(UUID claimantKingdomId, UUID targetKingdomId) {
        if (claimantKingdomId == null || targetKingdomId == null)
            return null;
        return claims.get(new DirectedPair(claimantKingdomId, targetKingdomId));
    }

    public List<CrownClaim> claimsBy(UUID claimantKingdomId) {
        if (claimantKingdomId == null)
            return List.of();
        List<CrownClaim> out = new ArrayList<>();
        for (CrownClaim c : claims.values()) {
            if (claimantKingdomId.equals(c.claimantKingdomId()))
                out.add(c);
        }
        return List.copyOf(out);
    }

    public void putClaim(CrownClaim claim) {
        Objects.requireNonNull(claim, "claim");
        claims.put(new DirectedPair(claim.claimantKingdomId(), claim.targetKingdomId()), claim);
        setDirty();
    }

    public CrownClaim removeClaim(UUID claimantKingdomId, UUID targetKingdomId) {
        if (claimantKingdomId == null || targetKingdomId == null)
            return null;
        CrownClaim removed = claims.remove(new DirectedPair(claimantKingdomId, targetKingdomId));
        if (removed != null)
            setDirty();
        return removed;
    }

    public List<CrownClaim> allClaims() {
        return List.copyOf(claims.values());
    }

    public CrownClaim activeClaim(UUID claimantKingdomId, UUID targetKingdomId, long currentDay) {
        CrownClaim c = claim(claimantKingdomId, targetKingdomId);
        return (c != null && currentDay <= c.expiresDay()) ? c : null;
    }

    public List<CrownClaim> activeClaimsOf(UUID kingdomId, long currentDay) {
        if (kingdomId == null)
            return List.of();
        List<CrownClaim> out = new ArrayList<>();
        for (CrownClaim c : claims.values()) {
            if (currentDay <= c.expiresDay()
                    && (kingdomId.equals(c.claimantKingdomId()) || kingdomId.equals(c.targetKingdomId()))) {
                out.add(c);
            }
        }
        return List.copyOf(out);
    }

    public DefensivePact pact(UUID a, UUID b) {
        if (a == null || b == null || a.equals(b))
            return null;
        return pacts.get(Pair.of(a, b));
    }

    public List<DefensivePact> pactsOf(UUID kingdomId) {
        if (kingdomId == null)
            return List.of();
        List<DefensivePact> out = new ArrayList<>();
        for (DefensivePact p : pacts.values()) {
            if (p.kingdoms().has(kingdomId))
                out.add(p);
        }
        return List.copyOf(out);
    }

    public void putPact(DefensivePact pact) {
        Objects.requireNonNull(pact, "pact");
        pacts.put(pact.kingdoms(), pact);
        setDirty();
    }

    public DefensivePact removePact(UUID a, UUID b) {
        if (a == null || b == null || a.equals(b))
            return null;
        DefensivePact removed = pacts.remove(Pair.of(a, b));
        if (removed != null)
            setDirty();
        return removed;
    }

    public List<DefensivePact> allPacts() {
        return List.copyOf(pacts.values());
    }

    public DefensivePact activePact(UUID a, UUID b, long currentDay) {
        DefensivePact dp = pact(a, b);
        return (dp != null && currentDay <= dp.expiresDay()) ? dp : null;
    }

    public List<DefensivePact> activePactsOf(UUID kingdomId, long currentDay) {
        if (kingdomId == null)
            return List.of();
        List<DefensivePact> out = new ArrayList<>();
        for (DefensivePact p : pacts.values()) {
            if (p.kingdoms().has(kingdomId) && currentDay <= p.expiresDay())
                out.add(p);
        }
        return List.copyOf(out);
    }

    public long lastDiplomacyDay() {
        return lastDiplomacyDay;
    }

    public void setLastDiplomacyDay(long day) {
        if (this.lastDiplomacyDay != day) {
            this.lastDiplomacyDay = day;
            setDirty();
        }
    }

    public DiplomaticProposal proposal(UUID id) {
        return id == null ? null : proposals.get(id);
    }

    public List<DiplomaticProposal> activeProposalsForRecipient(UUID recipientKingdomId, long currentDay) {
        if (recipientKingdomId == null)
            return List.of();
        List<DiplomaticProposal> out = new ArrayList<>();
        for (DiplomaticProposal p : proposals.values()) {
            if (recipientKingdomId.equals(p.recipientKingdomId()) && currentDay <= p.expiresDay())
                out.add(p);
        }
        return List.copyOf(out);
    }

    public DiplomaticProposal activeProposalBetween(ProposalKind kind, UUID proposerId, UUID recipientId,
            long currentDay) {
        if (kind == null || proposerId == null || recipientId == null)
            return null;
        for (DiplomaticProposal p : proposals.values()) {
            if (p.kind() == kind && proposerId.equals(p.proposerKingdomId())
                    && recipientId.equals(p.recipientKingdomId()) && currentDay <= p.expiresDay())
                return p;
        }
        return null;
    }

    public void putProposal(DiplomaticProposal proposal) {
        Objects.requireNonNull(proposal, "proposal");
        proposals.put(proposal.id(), proposal);
        setDirty();
    }

    public DiplomaticProposal removeProposal(UUID id) {
        if (id == null)
            return null;
        DiplomaticProposal removed = proposals.remove(id);
        if (removed != null)
            setDirty();
        return removed;
    }

    public List<DiplomaticProposal> allProposals() {
        return List.copyOf(proposals.values());
    }

    public PeaceProposal peaceProposal(UUID warId) {
        return warId == null ? null : peaceProposals.get(warId);
    }

    public void putPeaceProposal(PeaceProposal proposal) {
        Objects.requireNonNull(proposal, "proposal");
        peaceProposals.put(proposal.warId(), proposal);
        setDirty();
    }

    public PeaceProposal removePeaceProposal(UUID warId) {
        if (warId == null)
            return null;
        PeaceProposal removed = peaceProposals.remove(warId);
        if (removed != null)
            setDirty();
        return removed;
    }

    public List<PeaceProposal> allPeaceProposals() {
        return List.copyOf(peaceProposals.values());
    }

    public ReparationObligation reparation(UUID payerKingdomId) {
        return payerKingdomId == null ? null : reparations.get(payerKingdomId);
    }

    public void putReparation(ReparationObligation obligation) {
        Objects.requireNonNull(obligation, "obligation");
        if (obligation.remainingDeniers() <= 0L) {
            removeReparation(obligation.payerKingdomId());
            return;
        }
        reparations.put(obligation.payerKingdomId(), obligation);
        setDirty();
    }

    public void consumeReparation(UUID payerKingdomId, long paid) {
        if (payerKingdomId == null || paid <= 0L)
            return;
        ReparationObligation cur = reparations.get(payerKingdomId);
        if (cur == null)
            return;
        long left = cur.remainingDeniers() - paid;
        if (left <= 0L)
            reparations.remove(payerKingdomId);
        else
            reparations.put(payerKingdomId, new ReparationObligation(
                    cur.payerKingdomId(), cur.beneficiaryKingdomId(), left, cur.createdDay()));
        setDirty();
    }

    public ReparationObligation removeReparation(UUID payerKingdomId) {
        if (payerKingdomId == null)
            return null;
        ReparationObligation removed = reparations.remove(payerKingdomId);
        if (removed != null)
            setDirty();
        return removed;
    }

    public List<ReparationObligation> allReparations() {
        return List.copyOf(reparations.values());
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putInt("format", FORMAT);
        tag.putLong("lastProcessedDay", lastProcessedDay);

        ListTag vList = new ListTag();
        for (VillageLoyaltyState vs : villages.values()) {
            CompoundTag vt = new CompoundTag();
            vt.putUUID("villageId", vs.villageId());
            vt.putUUID("ownerKingdomId", vs.ownerKingdomId());
            vt.putInt("loyalty", vs.loyalty());
            vt.putInt("integrationDays", vs.integrationDays());
            vt.putLong("taxReliefUntilDay", vs.taxReliefUntilDay());
            vt.putLong("lastRaidLossDay", vs.lastRaidLossDay());
            vt.putInt("prosperityTier", vs.prosperityTier().level());
            vt.putInt("prosperityStreakDays", vs.prosperityStreakDays());
            vt.putLong("raidCooldownUntilDay", vs.raidCooldownUntilDay());
            vList.add(vt);
        }
        tag.put("villages", vList);

        ListTag vasList = new ListTag();
        for (VassalContract vc : vassals.values()) {
            CompoundTag ct = new CompoundTag();
            ct.putUUID("vassalKingdomId", vc.vassalKingdomId());
            ct.putUUID("suzerainKingdomId", vc.suzerainKingdomId());
            ct.putInt("tributePercent", vc.tributePercent());
            ct.putLong("startDay", vc.startDay());
            ct.putLong("lastTributeDay", vc.lastTributeDay());
            ct.putInt("loyalty", vc.loyalty());
            ct.putBoolean("tributeWithheld", vc.tributeWithheld());
            vasList.add(ct);
        }
        tag.put("vassals", vasList);

        ListTag claimList = new ListTag();
        for (CrownClaim cc : claims.values()) {
            CompoundTag ct = new CompoundTag();
            ct.putUUID("claimantKingdomId", cc.claimantKingdomId());
            ct.putUUID("targetKingdomId", cc.targetKingdomId());
            ct.putUUID("formerCapitalId", cc.formerCapitalId());
            ct.putLong("createdDay", cc.createdDay());
            ct.putLong("expiresDay", cc.expiresDay());
            ct.putString("reason", cc.reason());
            claimList.add(ct);
        }
        tag.put("claims", claimList);

        ListTag pactList = new ListTag();
        for (DefensivePact dp : pacts.values()) {
            CompoundTag pt = new CompoundTag();
            pt.putUUID("low", dp.kingdoms().low());
            pt.putUUID("high", dp.kingdoms().high());
            pt.putLong("createdDay", dp.createdDay());
            pt.putLong("expiresDay", dp.expiresDay());
            pactList.add(pt);
        }
        tag.put("pacts", pactList);

        tag.putLong("lastVassalDay", lastVassalDay);

        ListTag accruedList = new ListTag();
        for (var entry : tributeAccrued.entrySet()) {
            if (entry.getValue() <= 0L)
                continue;
            CompoundTag at = new CompoundTag();
            at.putUUID("kingdomId", entry.getKey());
            at.putLong("deniers", entry.getValue());
            accruedList.add(at);
        }
        tag.put("tributeAccrued", accruedList);

        ListTag crownOwedList = new ListTag();
        for (var entry : crownOwed.entrySet()) {
            if (entry.getValue() <= 0L)
                continue;
            CompoundTag ct = new CompoundTag();
            ct.putUUID("kingdomId", entry.getKey());
            ct.putLong("deniers", entry.getValue());
            crownOwedList.add(ct);
        }
        tag.put("crownOwed", crownOwedList);

        ListTag tsList = new ListTag();
        for (TributeShipment ts : tributeShipments.values()) {
            CompoundTag tt = new CompoundTag();
            tt.putUUID("id", ts.id());
            tt.putUUID("vassalKingdomId", ts.vassalKingdomId());
            tt.putUUID("suzerainKingdomId", ts.suzerainKingdomId());
            tt.putUUID("sourceCapitalId", ts.sourceCapitalId());
            tt.putUUID("destinationCapitalId", ts.destinationCapitalId());
            tt.putLong("amountDeniers", ts.amountDeniers());
            tt.putLong("dispatchedDay", ts.dispatchedDay());
            tt.putLong("dispatchedTick", ts.dispatchedTick());
            tt.putLong("dueTick", ts.dueTick());
            tt.putString("status", ts.status().name());
            tsList.add(tt);
        }
        tag.put("tributeShipments", tsList);

        ListTag indList = new ListTag();
        for (UUID warId : independenceWars) {
            CompoundTag wt = new CompoundTag();
            wt.putUUID("warId", warId);
            indList.add(wt);
        }
        tag.put("independenceWars", indList);

        tag.putLong("lastDiplomacyDay", lastDiplomacyDay);

        ListTag propList = new ListTag();
        for (DiplomaticProposal p : proposals.values()) {
            CompoundTag pt = new CompoundTag();
            pt.putUUID("id", p.id());
            pt.putString("kind", p.kind().name());
            pt.putUUID("proposerKingdomId", p.proposerKingdomId());
            pt.putUUID("recipientKingdomId", p.recipientKingdomId());
            pt.putInt("tributePercent", p.tributePercent());
            pt.putLong("createdDay", p.createdDay());
            pt.putLong("expiresDay", p.expiresDay());
            propList.add(pt);
        }
        tag.put("proposals", propList);

        ListTag ppList = new ListTag();
        for (PeaceProposal pp : peaceProposals.values()) {
            CompoundTag pt = new CompoundTag();
            pt.putUUID("warId", pp.warId());
            pt.putUUID("proposerKingdomId", pp.proposerKingdomId());
            pt.putString("kind", pp.kind().name());
            if (pp.beneficiaryKingdomId() != null)
                pt.putUUID("beneficiaryKingdomId", pp.beneficiaryKingdomId());
            pt.putLong("reparationsDeniers", pp.reparationsDeniers());
            if (pp.cededVillageId() != null)
                pt.putUUID("cededVillageId", pp.cededVillageId());
            pt.putInt("tributePercent", pp.tributePercent());
            pt.putLong("createdDay", pp.createdDay());
            ppList.add(pt);
        }
        tag.put("peaceProposals", ppList);

        ListTag repList = new ListTag();
        for (ReparationObligation ro : reparations.values()) {
            if (ro.remainingDeniers() <= 0L)
                continue;
            CompoundTag rt = new CompoundTag();
            rt.putUUID("payerKingdomId", ro.payerKingdomId());
            rt.putUUID("beneficiaryKingdomId", ro.beneficiaryKingdomId());
            rt.putLong("remainingDeniers", ro.remainingDeniers());
            rt.putLong("createdDay", ro.createdDay());
            repList.add(rt);
        }
        tag.put("reparations", repList);

        ListTag debtList = new ListTag();
        for (var entry : treasuryDebt.entrySet()) {
            if (entry.getValue() <= 0L)
                continue;
            CompoundTag dt = new CompoundTag();
            dt.putUUID("kingdomId", entry.getKey());
            dt.putLong("deniers", entry.getValue());
            debtList.add(dt);
        }
        tag.put("treasuryDebt", debtList);

        ListTag etaxList = new ListTag();
        for (var entry : emergencyTaxLastDay.entrySet()) {
            if (entry.getValue() < 0L)
                continue;
            CompoundTag et = new CompoundTag();
            et.putUUID("kingdomId", entry.getKey());
            et.putLong("day", entry.getValue());
            etaxList.add(et);
        }
        tag.put("emergencyTaxLastDay", etaxList);

        ListTag cdList = new ListTag();
        for (var entry : villageRaidCooldownUntilDay.entrySet()) {
            if (entry.getValue() < 0L)
                continue;
            CompoundTag ct = new CompoundTag();
            ct.putUUID("villageId", entry.getKey());
            ct.putLong("untilDay", entry.getValue());
            cdList.add(ct);
        }
        tag.put("raidCooldowns", cdList);

        ListTag pendingExpList = new ListTag();
        for (PendingPoolReservation res : pendingExpeditionPayments.values()) {
            if (res.amountDeniers() <= 0L)
                continue;
            CompoundTag rt = new CompoundTag();
            rt.putUUID("orderId", res.orderId());
            rt.putUUID("kingdomId", res.kingdomId());
            rt.putLong("amountDeniers", res.amountDeniers());
            pendingExpList.add(rt);
        }
        tag.put("pendingExpeditionPayments", pendingExpList);

        ListTag writList = new ListTag();
        for (AnnexationWrit w : annexationWrits.values()) {
            CompoundTag wt = new CompoundTag();
            wt.putUUID("id", w.id());
            wt.putUUID("playerId", w.playerId());
            wt.putUUID("kingdomId", w.kingdomId());
            wt.putUUID("targetVillageId", w.targetVillageId());
            wt.putLong("createdDay", w.createdDay());
            wt.putLong("expiresDay", w.expiresDay());
            writList.add(wt);
        }
        tag.put("annexationWrits", writList);
        return tag;
    }

    public static FeudalSavedData load(CompoundTag tag, HolderLookup.Provider registries) {
        FeudalSavedData data = new FeudalSavedData();
        int format = tag.getInt("format");
        if (format > FORMAT)
            throw new IllegalStateException("Unsupported feudal save format version: " + format);
        data.lastProcessedDay = tag.contains("lastProcessedDay", Tag.TAG_LONG) ? tag.getLong("lastProcessedDay") : -1L;

        ListTag vList = tag.getList("villages", Tag.TAG_COMPOUND);
        for (int i = 0; i < vList.size(); i++) {
            CompoundTag vt = vList.getCompound(i);
            if (!vt.hasUUID("villageId") || !vt.hasUUID("ownerKingdomId"))
                continue;
            VillageLoyaltyState vs = new VillageLoyaltyState(
                    vt.getUUID("villageId"),
                    vt.getUUID("ownerKingdomId"),
                    vt.getInt("loyalty"),
                    vt.getInt("integrationDays"),
                    vt.contains("taxReliefUntilDay", Tag.TAG_LONG) ? vt.getLong("taxReliefUntilDay") : -1L,
                    vt.contains("lastRaidLossDay", Tag.TAG_LONG) ? vt.getLong("lastRaidLossDay") : -1L,
                    ProsperityTier.fromLevel(vt.contains("prosperityTier", Tag.TAG_INT) ? vt.getInt("prosperityTier") : 0),
                    vt.contains("prosperityStreakDays", Tag.TAG_INT) ? vt.getInt("prosperityStreakDays") : 0,
                    vt.contains("raidCooldownUntilDay", Tag.TAG_LONG) ? vt.getLong("raidCooldownUntilDay") : -1L);
            data.villages.put(vs.villageId(), vs);
        }

        // Legacy "fiefs", "localOwed", "lastFiefTaxDay", and "governingFiefId" tags are intentionally ignored.
        ListTag vasList = tag.getList("vassals", Tag.TAG_COMPOUND);
        for (int i = 0; i < vasList.size(); i++) {
            CompoundTag ct = vasList.getCompound(i);
            if (!ct.hasUUID("vassalKingdomId") || !ct.hasUUID("suzerainKingdomId"))
                continue;
            int loyalty = ct.contains("loyalty", Tag.TAG_INT)
                    ? ct.getInt("loyalty")
                    : FeudalConfig.Settings.DEFAULT.vassalDefaultLoyalty();
            VassalContract vc = new VassalContract(
                    ct.getUUID("vassalKingdomId"),
                    ct.getUUID("suzerainKingdomId"),
                    Math.clamp(ct.getInt("tributePercent"), 0, 50),
                    ct.getLong("startDay"),
                    ct.contains("lastTributeDay", Tag.TAG_LONG) ? ct.getLong("lastTributeDay") : -1L,
                    loyalty,
                    ct.getBoolean("tributeWithheld"));
            data.vassals.put(vc.vassalKingdomId(), vc);
        }

        ListTag claimList = tag.getList("claims", Tag.TAG_COMPOUND);
        for (int i = 0; i < claimList.size(); i++) {
            CompoundTag ct = claimList.getCompound(i);
            if (!ct.hasUUID("claimantKingdomId") || !ct.hasUUID("targetKingdomId") || !ct.hasUUID("formerCapitalId"))
                continue;
            CrownClaim cc = new CrownClaim(
                    ct.getUUID("claimantKingdomId"),
                    ct.getUUID("targetKingdomId"),
                    ct.getUUID("formerCapitalId"),
                    ct.getLong("createdDay"),
                    ct.getLong("expiresDay"),
                    ct.getString("reason"));
            data.claims.put(new DirectedPair(cc.claimantKingdomId(), cc.targetKingdomId()), cc);
        }

        ListTag pactList = tag.getList("pacts", Tag.TAG_COMPOUND);
        for (int i = 0; i < pactList.size(); i++) {
            CompoundTag pt = pactList.getCompound(i);
            if (!pt.hasUUID("low") || !pt.hasUUID("high"))
                continue;
            Pair pair = Pair.of(pt.getUUID("low"), pt.getUUID("high"));
            DefensivePact dp = new DefensivePact(pair, pt.getLong("createdDay"), pt.getLong("expiresDay"));
            data.pacts.put(pair, dp);
        }

        data.lastVassalDay = tag.contains("lastVassalDay", Tag.TAG_LONG) ? tag.getLong("lastVassalDay") : -1L;

        ListTag accruedList = tag.getList("tributeAccrued", Tag.TAG_COMPOUND);
        for (int i = 0; i < accruedList.size(); i++) {
            CompoundTag at = accruedList.getCompound(i);
            if (!at.hasUUID("kingdomId"))
                continue;
            long deniers = at.getLong("deniers");
            if (deniers > 0L)
                data.tributeAccrued.put(at.getUUID("kingdomId"), deniers);
        }

        ListTag crownOwedList = tag.getList("crownOwed", Tag.TAG_COMPOUND);
        for (int i = 0; i < crownOwedList.size(); i++) {
            CompoundTag ct = crownOwedList.getCompound(i);
            if (!ct.hasUUID("kingdomId"))
                continue;
            long deniers = ct.getLong("deniers");
            if (deniers > 0L)
                data.crownOwed.put(ct.getUUID("kingdomId"), deniers);
        }

        ListTag tsList = tag.getList("tributeShipments", Tag.TAG_COMPOUND);
        for (int i = 0; i < tsList.size(); i++) {
            CompoundTag tt = tsList.getCompound(i);
            if (!tt.hasUUID("id") || !tt.hasUUID("vassalKingdomId") || !tt.hasUUID("suzerainKingdomId")
                    || !tt.hasUUID("sourceCapitalId") || !tt.hasUUID("destinationCapitalId"))
                continue;
            TributeStatus status = TributeStatus.IN_TRANSIT;
            try {
                status = TributeStatus.valueOf(tt.getString("status"));
            } catch (IllegalArgumentException ignored) {
                continue;
            }
            TributeShipment ts = new TributeShipment(
                    tt.getUUID("id"),
                    tt.getUUID("vassalKingdomId"),
                    tt.getUUID("suzerainKingdomId"),
                    tt.getUUID("sourceCapitalId"),
                    tt.getUUID("destinationCapitalId"),
                    tt.getLong("amountDeniers"),
                    tt.getLong("dispatchedDay"),
                    tt.getLong("dispatchedTick"),
                    tt.getLong("dueTick"),
                    status);
            data.tributeShipments.put(ts.id(), ts);
        }

        ListTag indList = tag.getList("independenceWars", Tag.TAG_COMPOUND);
        for (int i = 0; i < indList.size(); i++) {
            CompoundTag wt = indList.getCompound(i);
            if (wt.hasUUID("warId"))
                data.independenceWars.add(wt.getUUID("warId"));
        }

        data.lastDiplomacyDay = tag.contains("lastDiplomacyDay", Tag.TAG_LONG) ? tag.getLong("lastDiplomacyDay") : -1L;

        ListTag propList = tag.getList("proposals", Tag.TAG_COMPOUND);
        for (int i = 0; i < propList.size(); i++) {
            CompoundTag pt = propList.getCompound(i);
            if (!pt.hasUUID("id") || !pt.hasUUID("proposerKingdomId") || !pt.hasUUID("recipientKingdomId"))
                continue;
            ProposalKind kind;
            try {
                kind = ProposalKind.valueOf(pt.getString("kind"));
            } catch (IllegalArgumentException ignored) {
                continue;
            }
            DiplomaticProposal dp = new DiplomaticProposal(
                    pt.getUUID("id"),
                    kind,
                    pt.getUUID("proposerKingdomId"),
                    pt.getUUID("recipientKingdomId"),
                    pt.getInt("tributePercent"),
                    pt.getLong("createdDay"),
                    pt.getLong("expiresDay"));
            data.proposals.put(dp.id(), dp);
        }

        ListTag ppList = tag.getList("peaceProposals", Tag.TAG_COMPOUND);
        for (int i = 0; i < ppList.size(); i++) {
            CompoundTag pt = ppList.getCompound(i);
            if (!pt.hasUUID("warId") || !pt.hasUUID("proposerKingdomId"))
                continue;
            PeaceTermKind kind;
            try {
                kind = PeaceTermKind.valueOf(pt.getString("kind"));
            } catch (IllegalArgumentException ignored) {
                continue;
            }
            UUID beneficiary = pt.hasUUID("beneficiaryKingdomId") ? pt.getUUID("beneficiaryKingdomId") : null;
            if (kind != PeaceTermKind.WHITE_PEACE && beneficiary == null)
                continue;
            UUID ceded = pt.hasUUID("cededVillageId") ? pt.getUUID("cededVillageId") : null;
            PeaceProposal pp = new PeaceProposal(
                    pt.getUUID("warId"),
                    pt.getUUID("proposerKingdomId"),
                    kind,
                    beneficiary,
                    pt.getLong("reparationsDeniers"),
                    ceded,
                    pt.getInt("tributePercent"),
                    pt.getLong("createdDay"));
            data.peaceProposals.put(pp.warId(), pp);
        }

        ListTag repList = tag.getList("reparations", Tag.TAG_COMPOUND);
        for (int i = 0; i < repList.size(); i++) {
            CompoundTag rt = repList.getCompound(i);
            if (!rt.hasUUID("payerKingdomId") || !rt.hasUUID("beneficiaryKingdomId"))
                continue;
            long remaining = rt.getLong("remainingDeniers");
            if (remaining <= 0L)
                continue;
            ReparationObligation ro = new ReparationObligation(
                    rt.getUUID("payerKingdomId"),
                    rt.getUUID("beneficiaryKingdomId"),
                    remaining,
                    rt.getLong("createdDay"));
            data.reparations.put(ro.payerKingdomId(), ro);
        }

        ListTag debtList = tag.getList("treasuryDebt", Tag.TAG_COMPOUND);
        for (int i = 0; i < debtList.size(); i++) {
            CompoundTag dt = debtList.getCompound(i);
            if (!dt.hasUUID("kingdomId"))
                continue;
            long deniers = dt.getLong("deniers");
            if (deniers > 0L)
                data.treasuryDebt.put(dt.getUUID("kingdomId"), deniers);
        }

        ListTag etaxList = tag.getList("emergencyTaxLastDay", Tag.TAG_COMPOUND);
        for (int i = 0; i < etaxList.size(); i++) {
            CompoundTag et = etaxList.getCompound(i);
            if (!et.hasUUID("kingdomId") || !et.contains("day", Tag.TAG_LONG))
                continue;
            long d = et.getLong("day");
            if (d >= 0L)
                data.emergencyTaxLastDay.put(et.getUUID("kingdomId"), d);
        }

        ListTag cdList = tag.getList("raidCooldowns", Tag.TAG_COMPOUND);
        for (int i = 0; i < cdList.size(); i++) {
            CompoundTag ct = cdList.getCompound(i);
            if (!ct.hasUUID("villageId") || !ct.contains("untilDay", Tag.TAG_LONG))
                continue;
            long until = ct.getLong("untilDay");
            if (until >= 0L)
                data.villageRaidCooldownUntilDay.put(ct.getUUID("villageId"), until);
        }

        ListTag pendingExpList = tag.getList("pendingExpeditionPayments", Tag.TAG_COMPOUND);
        for (int i = 0; i < pendingExpList.size(); i++) {
            CompoundTag rt = pendingExpList.getCompound(i);
            if (!rt.hasUUID("orderId") || !rt.hasUUID("kingdomId") || !rt.contains("amountDeniers", Tag.TAG_LONG))
                continue;
            long amount = rt.getLong("amountDeniers");
            if (amount > 0L) {
                UUID orderId = rt.getUUID("orderId");
                data.pendingExpeditionPayments.put(
                        orderId, new PendingPoolReservation(orderId, rt.getUUID("kingdomId"), amount));
            }
        }

        ListTag writList = tag.getList("annexationWrits", Tag.TAG_COMPOUND);
        for (int i = 0; i < writList.size(); i++) {
            CompoundTag wt = writList.getCompound(i);
            if (!wt.hasUUID("id") || !wt.hasUUID("playerId") || !wt.hasUUID("kingdomId")
                    || !wt.hasUUID("targetVillageId"))
                continue;
            long created = wt.contains("createdDay", Tag.TAG_LONG) ? wt.getLong("createdDay") : 0L;
            long expires = wt.contains("expiresDay", Tag.TAG_LONG) ? wt.getLong("expiresDay") : created;
            AnnexationWrit writ = new AnnexationWrit(
                    wt.getUUID("id"),
                    wt.getUUID("playerId"),
                    wt.getUUID("kingdomId"),
                    wt.getUUID("targetVillageId"),
                    created,
                    expires);
            data.annexationWrits.put(writ.id(), writ);
        }
        return data;
    }
}
