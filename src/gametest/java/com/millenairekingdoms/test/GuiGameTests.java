package com.millenairekingdoms.test;

import static com.millenairekingdoms.test.AutonomySupport.id;
import static com.millenairekingdoms.test.AutonomySupport.raider;
import static com.millenairekingdoms.test.AutonomySupport.remove;

import com.millenairekingdoms.gui.KingdomActions;
import com.millenairekingdoms.gui.KingdomScreens;
import com.millenairekingdoms.kingdom.KingdomSavedData;
import com.millenairekingdoms.network.KingdomActionPayload;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.millenaire.item.ModItems;
import org.millenaire.village.Village;

/**
 * Package F, server side of the kingdom screen: every request goes through KingdomActions exactly as a network payload
 * would, for a server-side player, and the snapshot carries every tab's data.
 */
@PrefixGameTestTemplate(false)
public final class GuiGameTests {
    static final String NS = "millenairekingdoms_gui_tests";

    private static TreasuryGameTests.Realm realm(GameTestHelper h, String name) throws Exception {
        return TreasuryGameTests.realm(h, name);
    }
    static Item gold() {
        return ModItems.DENIER_OR.get();
    }
    static Item silver() {
        return ModItems.DENIER_ARGENT.get();
    }
    private static long value(Stage5Support.TestPlayer p) {
        return TreasuryGameTests.value(p);
    }
    private static long value(ChestBlockEntity c) {
        return TreasuryGameTests.value(c);
    }
    private static KingdomActionPayload withdraw(long amount) {
        return new KingdomActionPayload("WITHDRAW", Optional.empty(), Optional.empty(), amount, "");
    }

    // ---------------------------------------------------------------- F: screen requests are checked on the server

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void screenRequestsGrantNothingByThemselves(GameTestHelper h) throws Exception {
        var r = realm(h, "Screen capital");
        var enemy = AutonomySupport.village(h, 5, 5, "Screen enemy");
        var free = AutonomySupport.village(h, 1, 5, "Screen free");
        try {
            var level = h.getLevel();
            var d = KingdomSavedData.get(level);
            var e = AutonomySupport.kingdom(d, enemy);
            r.chest().setItem(0, new ItemStack(gold(), 1));
            raider(r.capital());
            var guest = Stage5Support.player(h, "Guest", r.capital());
            Stage5Support.reputation(h, r.capital(), guest.getUUID(), 100000);
            var before = AutonomySupport.millenaire(h);
            for (var forged : new KingdomActionPayload[] {KingdomActionPayload.of("DECLARE_WAR", e.id()),
                         KingdomActionPayload.of("RAID", id(free)), withdraw(4096), KingdomActionPayload.of("ABDICATE"),
                         KingdomActionPayload.of("PEACE"), KingdomActionPayload.of("ACCEPT", id(free))}) {
                guest.messages.clear();
                KingdomActions.handle(guest, forged);
                guestTick(guest);
            }
            h.assertTrue(d.activeWar(r.kingdom().id()) == null && d.raid(id(free)) == null && value(r.chest()) == 4096
                            && value(guest) == 0 && r.ruler().getUUID().equals(d.ruler(r.kingdom().id()).player())
                            && before.equals(AutonomySupport.millenaire(h)),
                    "16. Forged requests from a non-ruler change nothing");
            h.assertTrue(KingdomActions.handle(guest, KingdomActionPayload.of("NO_SUCH_ACTION")) == null,
                    "Unknown requests are ignored");
            // The ruler's own requests work and are checked again each time.
            var ok = KingdomActions.handle(r.ruler(), KingdomActionPayload.of("DECLARE_WAR", e.id()));
            h.assertTrue(
                    ok != null && d.activeWar(r.kingdom().id()) != null, "The ruler declares war through the screen");
            h.assertTrue(KingdomActions.handle(r.ruler(), KingdomActionPayload.of("PEACE")) == null
                            && d.activeWar(r.kingdom().id()) != null,
                    "16. Requests closer than 4 ticks apart are ignored");
            // A screen opened before abdicating grants nothing afterwards.
            KingdomScreens.build(r.ruler());
            guestTick(r.ruler());
            h.assertTrue(KingdomActions.handle(r.ruler(), KingdomActionPayload.of("PEACE")) != null
                            && d.activeWar(r.kingdom().id()) == null,
                    "Peace through the screen");
            d.abdicate(r.kingdom().id(), r.ruler().getUUID());
            guestTick(r.ruler());
            KingdomActions.handle(r.ruler(), withdraw(4096));
            h.assertTrue(value(r.chest()) == 4096 && value(r.ruler()) == 0,
                    "16. Stale screen data after abdication grants nothing");
            h.succeed();
        } finally {
            remove(h, r.capital(), enemy, free);
        }
    }
    /** Lets the next request of this player pass the 4-tick rate limit without waiting real ticks. */
    private static void guestTick(Stage5Support.TestPlayer p) {
        try {
            var field = KingdomActions.class.getDeclaredField("LAST");
            field.setAccessible(true);
            ((java.util.Map<?, ?>) field.get(null)).remove(p.getUUID());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void snapshotShowsEveryTabsData(GameTestHelper h) throws Exception {
        var r = realm(h, "Snapshot capital");
        var member = AutonomySupport.village(h, 5, 5, "Snapshot member");
        var free = AutonomySupport.village(h, 1, 5, "Snapshot free");
        try {
            var d = KingdomSavedData.get(h.getLevel());
            d.attach(r.kingdom().id(), id(member));
            raider(r.capital());
            r.chest().setItem(0, new ItemStack(silver(), 2));
            var view = KingdomScreens.build(r.ruler());
            var k = view.getCompound("kingdom");
            h.assertTrue(view.getBoolean("isRuler") && view.getUUID("focus").equals(r.kingdom().id())
                            && k.getString("name").equals(r.kingdom().name())
                            && k.getString("capital").equals("Snapshot capital")
                            && k.getList("members", Tag.TAG_COMPOUND).size() == 2 && k.getLong("income") == 24
                            && k.getLong("coins") == 128 && k.contains("x"),
                    "My kingdom and treasury data");
            var targets = view.getList("targets", Tag.TAG_COMPOUND);
            boolean freeListed = targets.stream().anyMatch(t
                    -> ((net.minecraft.nbt.CompoundTag) t).getUUID("id").equals(id(free))
                            && ((net.minecraft.nbt.CompoundTag) t).getBoolean("ready"));
            h.assertTrue(freeListed && view.getList("sources", Tag.TAG_COMPOUND).size() == 2,
                    "Military: named targets with status and sources");
            var rights = view.getCompound("rights");
            h.assertTrue(rights.contains("decideOk") && rights.contains("withdrawOk")
                            && rights.getInt("reputation") == com.millenairekingdoms.politics.PoliticsService.CLAIM_REPUTATION,
                    "Rulership rights");
            var guest = Stage5Support.player(h, "Viewer", r.capital());
            var other = KingdomScreens.build(guest);
            h.assertTrue(!other.getBoolean("isRuler") && !other.contains("targets")
                            && other.getCompound("rights").contains("claim")
                            && other.getCompound("rights").contains("withdraw"),
                    "A non-ruler sees information only, with reasons for each disabled option");
            h.assertTrue(!other.getCompound("kingdom").contains("coins")
                            && view.getCompound("kingdom").getBoolean("storageLoaded"),
                    "M1. Only the ruler sees the treasury stock");
            h.succeed();
        } finally {
            remove(h, r.capital(), member, free);
            KingdomSavedData.get(h.getLevel()).clearRuler(r.kingdom().id());
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void commandsResolveQuotedVillageAndKingdomNamesSafely(GameTestHelper h) throws Exception {
        var capital = AutonomySupport.village(h, 1, 1, "Named capital");
        var member = AutonomySupport.village(h, 5, 5, "Named village");
        var duplicate = AutonomySupport.village(h, 1, 5, "Named village");
        try {
            var level = h.getLevel();
            var d = KingdomSavedData.get(level);
            var k = d.create("Named kingdom " + UUID.randomUUID(), id(capital));
            var source = level.getServer().createCommandSourceStack().withLevel(level).withPermission(2);
            var commands = level.getServer().getCommands().getDispatcher();
            var quote = (java.util.function.Function<String, String>)
                                com.mojang.brigadier.arguments.StringArgumentType::escapeIfRequired;
            int result;
            try {
                result = commands.execute("kingdoms info " + quote.apply(k.name()), source);
            } catch (com.mojang.brigadier.exceptions.CommandSyntaxException unsupported) {
                result = -1;
            }
            h.assertTrue(result == 1, "Operator commands must accept a quoted kingdom name as well as UUID");
            var before = d.save(new net.minecraft.nbt.CompoundTag(), level.registryAccess());
            h.assertTrue(
                    commands.execute("kingdoms attach " + quote.apply(k.name()) + " \"Named village\"", source) == 0,
                    "An ambiguous village name is refused instead of choosing a village arbitrarily");
            h.assertTrue(before.equals(d.save(new net.minecraft.nbt.CompoundTag(), level.registryAccess())),
                    "Ambiguity changes no records");
            duplicate.setVillageName("Other named village");
            h.assertTrue(
                    commands.execute("kingdoms attach " + quote.apply(k.name()) + " \"Named village\"", source) == 1
                            && k.id().equals(d.owner(id(member))),
                    "Unique quoted village name attaches the intended village");
            h.assertTrue(commands.execute("kingdoms village " + id(member), source) == 1,
                    "Existing UUID syntax remains valid");
            var guest = Stage5Support.player(h, "NameGuest", capital);
            h.assertTrue(Stage5Support.run(guest, "kingdoms info " + quote.apply(k.name())) == -1,
                    "Name resolution grants no operator permission");
            d.claimRule(k.id(), guest.getUUID(), "NameGuest", level.getGameTime());
            Stage5Support.reputation(h, capital, guest.getUUID(), com.millenairekingdoms.politics.PoliticsService.CLAIM_REPUTATION);
            d.requestJoin(id(duplicate), k.id(), null, "", level.getGameTime());
            h.assertTrue(Stage5Support.run(guest, "kingdom refuse \"Other named village\"") == 1
                            && d.joinRequest(id(duplicate)) == null,
                    "Player application commands accept village names with the same ruler checks");
            raider(capital);
            Stage5Support.chest(h, capital).setItem(
                    0, new net.minecraft.world.item.ItemStack(org.millenaire.item.ModItems.DENIER_OR.get(), 2));
            h.assertTrue(Stage5Support.run(guest, "kingdom raid \"Other named village\" \"Named capital\"") == 1
                            && d.raid(id(duplicate)) != null,
                    "Named source and target start a real raid through the existing service");
            AutonomySupport.raidManager("endRaid", capital, duplicate, level);
            d.clearRuler(k.id());
            h.succeed();
        } finally {
            remove(h, capital, member, duplicate);
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void diplomacyJoinSelectorTracksViewedAndSelectedKingdom(GameTestHelper h) throws Exception {
        var capA = AutonomySupport.village(h, 1, 1, "Alpha Capital");
        var capB = AutonomySupport.village(h, 5, 1, "Vathypetro Capital");
        var playerVillage = AutonomySupport.village(h, 1, 5, "Player Bene");
        try {
            var level = h.getLevel();
            var d = KingdomSavedData.get(level);
            var kA = d.create("Kingdom of Chakdida " + UUID.randomUUID().toString().substring(0, 4), id(capA));
            var kB = d.create("Kingdom of Vathypetro " + UUID.randomUUID().toString().substring(0, 4), id(capB));

            var owner = Stage5Support.player(h, "CodyTest", playerVillage);
            playerVillage.setOwner(owner.getUUID(), "CodyTest");

            // Initial build focuses alphabetically first kingdom (Chakdida), then VIEW switches focus to Vathypetro.
            var initial = KingdomScreens.build(owner);
            var nearbyInitial = initial.getCompound("nearby").getList("kingdoms", Tag.TAG_COMPOUND);
            h.assertTrue(nearbyInitial.size() >= 2, "Nearby independent village must list living kingdoms");
            UUID initialChoice = KingdomScreens.resolveJoinKingdomId(
                    nearbyInitial, null, null, initial.getUUID("focus"));
            h.assertTrue(kA.id().equals(initialChoice), "Initial join target defaults to initial focused kingdom");

            guestTick(owner);
            KingdomActions.handle(owner, KingdomActionPayload.of("VIEW", kB.id()));
            var switched = KingdomScreens.build(owner);
            h.assertTrue(kB.id().equals(switched.getUUID("focus")), "VIEW action switches focused kingdom to Vathypetro");

            // Both viewing Vathypetro (focus change resets joinKingdom -> kB) and clicking kB in Known kingdoms
            // (selectedKingdom = kB) must resolve the join target to kB instead of staying stuck on kA.
            var nearbySwitched = switched.getCompound("nearby").getList("kingdoms", Tag.TAG_COMPOUND);
            UUID afterView = KingdomScreens.resolveJoinKingdomId(
                    nearbySwitched, switched.getUUID("focus"), switched.getUUID("focus"), switched.getUUID("focus"));
            UUID afterListSelect = KingdomScreens.resolveJoinKingdomId(nearbySwitched, null, kB.id(), kA.id());
            h.assertTrue(kB.id().equals(afterView) && kB.id().equals(afterListSelect),
                    "Join selector must target Vathypetro when viewed or selected in Known kingdoms");
            KingdomScreens.forget(owner.getUUID());
            h.succeed();
        } finally {
            remove(h, capA, capB, playerVillage);
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void feudalSnapshotAndActionsEnforceServerAuthorityAcrossFiefsReliefPactsAndPeaceTable(
            GameTestHelper h) throws Exception {
        h.assertTrue("13".equals(com.millenairekingdoms.network.KingdomNetwork.VERSION),
                "Phase 5 must bump KingdomNetwork.VERSION to 13");
        var r = realm(h, "FeudalA Cap");
        var seat = AutonomySupport.village(h, 5, 5, "FeudalA Seat");
        var near = AutonomySupport.village(h, 1, 5, "FeudalA Near");
        var capB = AutonomySupport.village(h, 9, 1, "FeudalB Cap");
        var cededB = AutonomySupport.village(h, 9, 5, "FeudalB Ceded");
        boolean oldFeudal = com.millenairekingdoms.feudal.FeudalConfig.ENABLED.get();
        KingdomSavedData.Kingdom kB = null;
        try {
            com.millenairekingdoms.feudal.FeudalConfig.ENABLED.set(true);
            var level = h.getLevel();
            var d = KingdomSavedData.get(level);
            var feudal = com.millenairekingdoms.feudal.FeudalSavedData.get(level);
            var kA = r.kingdom();
            d.attach(kA.id(), id(seat));
            d.attach(kA.id(), id(near));
            kB = AutonomySupport.kingdom(d, capB);
            d.attach(kB.id(), id(cededB));

            var rulerB = Stage5Support.player(h, "FeudalRulerB", capB);
            Stage5Support.reputation(h, capB, rulerB.getUUID(),
                    com.millenairekingdoms.politics.PoliticsService.CLAIM_REPUTATION);
            d.claimRule(kB.id(), rulerB.getUUID(), "FeudalRulerB", level.getGameTime());

            var guest = Stage5Support.player(h, "FeudalGuest", r.capital());
            Stage5Support.reputation(h, r.capital(), guest.getUUID(),
                    com.millenairekingdoms.politics.PoliticsService.CLAIM_REPUTATION);

            // Snapshot visibility & privacy
            var rulerView = KingdomScreens.build(r.ruler()).getCompound("feudal");
            var guestView = KingdomScreens.build(guest).getCompound("feudal");
            h.assertTrue(rulerView.getBoolean("enabled") && rulerView.getBoolean("canDecide")
                            && rulerView.getList("villages", Tag.TAG_COMPOUND).size() == 3
                            && rulerView.contains("proposals", Tag.TAG_LIST),
                    "Ruler feudal snapshot must include village loyalty and diplomatic inbox");
            h.assertTrue(!guestView.getBoolean("canDecide") && !guestView.contains("proposals"),
                    "Non-ruler feudal snapshot must hide private inbox and disallow decisions");

            // Forged requests from non-ruler must change nothing
            for (var forged : new KingdomActionPayload[] {
                    KingdomActionPayload.of("FEUDAL_TAX_RELIEF", id(seat)),
                    KingdomActionPayload.of("FEUDAL_VASSAL_CREATE", id(seat)),
                    KingdomActionPayload.of("FEUDAL_PACT_PROPOSE", kB.id())}) {
                KingdomActions.handle(guest, forged);
                guestTick(guest);
            }
            h.assertTrue(feudal.vassalsOf(kA.id()).isEmpty()
                            && feudal.activeProposalsForRecipient(kB.id(), Math.max(0L, d.day())).isEmpty()
                            && feudal.activePactsOf(kA.id(), Math.max(0L, d.day())).isEmpty(),
                    "Forged feudal actions from a non-ruler must change nothing");

            // Tax relief
            guestTick(r.ruler());
            KingdomActions.handle(r.ruler(), KingdomActionPayload.of("FEUDAL_TAX_RELIEF", id(seat)));
            h.assertTrue(feudal.villageState(id(seat)) != null
                            && feudal.villageState(id(seat)).isTaxReliefActive(Math.max(0L, d.day())),
                    "Ruler FEUDAL_TAX_RELIEF must activate tax relief");

            // Vassal create -> transfer -> tribute 0% -> release
            String vassalName = "MarchAlpha " + UUID.randomUUID().toString().substring(0, 6);
            guestTick(r.ruler());
            KingdomActions.handle(r.ruler(), new KingdomActionPayload("FEUDAL_VASSAL_CREATE",
                    Optional.of(id(seat)), Optional.empty(), 0L, vassalName));
            var vassals = feudal.vassalsOf(kA.id());
            h.assertTrue(vassals.size() == 1
                            && vassalName.equals(d.kingdom(vassals.getFirst().vassalKingdomId()).name()),
                    "Ruler FEUDAL_VASSAL_CREATE must establish vassal kingdom");
            UUID vassalId = vassals.getFirst().vassalKingdomId();
            guestTick(r.ruler());
            KingdomActions.handle(r.ruler(), KingdomActionPayload.of("FEUDAL_VASSAL_TRANSFER", vassalId, id(near)));
            h.assertTrue(vassalId.equals(d.owner(id(near))),
                    "FEUDAL_VASSAL_TRANSFER must move village ownership to vassal");
            guestTick(r.ruler());
            KingdomActions.handle(r.ruler(), new KingdomActionPayload("FEUDAL_VASSAL_TRIBUTE",
                    Optional.of(vassalId), Optional.empty(), 0L, ""));
            h.assertTrue(feudal.vassalContract(vassalId).tributePercent() == 0,
                    "FEUDAL_VASSAL_TRIBUTE must allow 0% exemption");
            guestTick(r.ruler());
            KingdomActions.handle(r.ruler(), KingdomActionPayload.of("FEUDAL_VASSAL_RELEASE", vassalId));
            h.assertTrue(feudal.vassalContract(vassalId) == null,
                    "FEUDAL_VASSAL_RELEASE must remove the vassal contract");

            // Defensive pact propose -> accept -> break
            guestTick(r.ruler());
            KingdomActions.handle(r.ruler(), KingdomActionPayload.of("FEUDAL_PACT_PROPOSE", kB.id()));
            var inbox = feudal.activeProposalsForRecipient(kB.id(), Math.max(0L, d.day()));
            h.assertTrue(inbox.size() == 1, "Proposal must arrive in target ruler's inbox");
            var viewB = KingdomScreens.build(rulerB).getCompound("feudal");
            h.assertTrue(viewB.getList("proposals", Tag.TAG_COMPOUND).size() == 1,
                    "Target ruler snapshot must expose pending proposal");
            guestTick(rulerB);
            KingdomActions.handle(rulerB, KingdomActionPayload.of("FEUDAL_PROPOSAL_ACCEPT", inbox.getFirst().id()));
            h.assertTrue(feudal.activePact(kA.id(), kB.id(), Math.max(0L, d.day())) != null,
                    "Accepting proposal must establish active defensive pact");
            guestTick(r.ruler());
            KingdomActions.handle(r.ruler(), KingdomActionPayload.of("FEUDAL_PACT_BREAK", kB.id()));
            h.assertTrue(feudal.activePact(kA.id(), kB.id(), Math.max(0L, d.day())) == null,
                    "Breaking pact must remove defensive pact");

            // Peace table multi-war disambiguation (war vs war2) + CEDE_TERRITORY propose -> accept
            var war = d.declareWar(kA.id(), kB.id(), level.getGameTime());
            var rulerC = Stage5Support.player(h, "FeudalRulerC", seat);
            Stage5Support.reputation(h, seat, rulerC.getUUID(),
                    com.millenairekingdoms.politics.PoliticsService.CLAIM_REPUTATION);
            d.claimRule(vassalId, rulerC.getUUID(), "FeudalRulerC", level.getGameTime());
            var war2 = d.declareWar(kA.id(), vassalId, level.getGameTime());
            var fullWarView = KingdomScreens.build(r.ruler());
            var warView = fullWarView.getCompound("feudal");
            h.assertTrue(fullWarView.getList("wars", Tag.TAG_COMPOUND).size() == 2
                            && warView.contains("peaceTable", Tag.TAG_COMPOUND)
                            && warView.getList("peaceTables", Tag.TAG_COMPOUND).size() == 2,
                    "Concurrent wars must expose wars list and peaceTables list in snapshots");
            guestTick(rulerC);
            KingdomActions.handle(rulerC, new KingdomActionPayload("FEUDAL_PEACE_PROPOSE",
                    Optional.empty(), Optional.empty(), 0L, "WHITE_PEACE|" + war2.id()));
            h.assertTrue(feudal.peaceProposal(war2.id()) != null && feudal.peaceProposal(war.id()) == null,
                    "FEUDAL_PEACE_PROPOSE with explicit warId must target war2 only");
            guestTick(r.ruler());
            KingdomActions.handle(r.ruler(), KingdomActionPayload.of("FEUDAL_PEACE_REFUSE", war2.id()));
            h.assertTrue(feudal.peaceProposal(war2.id()) == null,
                    "FEUDAL_PEACE_REFUSE with warId must clear war2 proposal");

            guestTick(r.ruler());
            KingdomActions.handle(r.ruler(), new KingdomActionPayload("FEUDAL_PEACE_PROPOSE",
                    Optional.of(kA.id()), Optional.of(id(cededB)), 0L, "CEDE_TERRITORY|" + war.id()));
            h.assertTrue(feudal.peaceProposal(war.id()) != null,
                    "FEUDAL_PEACE_PROPOSE must record pending treaty proposal on war");
            guestTick(rulerB);
            KingdomActions.handle(rulerB, KingdomActionPayload.of("FEUDAL_PEACE_ACCEPT", war.id()));
            h.assertTrue(d.activeWarBetween(kA.id(), kB.id()) == null
                            && d.activeWarBetween(kA.id(), vassalId) != null
                            && kA.id().equals(d.owner(id(cededB))),
                    "FEUDAL_PEACE_ACCEPT must end war only, transfer ceded village, and keep war2 active");

            guestTick(r.ruler());
            KingdomActions.handle(r.ruler(), KingdomActionPayload.of("PEACE", vassalId));
            h.assertTrue(d.activeWar(kA.id()) == null,
                    "PEACE with explicit opponentId must close war2");
            d.clearRuler(vassalId);

            KingdomScreens.forget(r.ruler().getUUID());
            KingdomScreens.forget(rulerB.getUUID());
            KingdomScreens.forget(rulerC.getUUID());
            KingdomScreens.forget(guest.getUUID());
            h.succeed();
        } finally {
            com.millenairekingdoms.feudal.FeudalConfig.ENABLED.set(oldFeudal);
            remove(h, r.capital(), seat, near, capB, cededB);
            KingdomSavedData.get(h.getLevel()).clearRuler(r.kingdom().id());
            if (kB != null)
                KingdomSavedData.get(h.getLevel()).clearRuler(kB.id());
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void feudalPlayerAndOperatorCommandsEnforcePermissions(GameTestHelper h) throws Exception {
        var r = realm(h, "CmdFeudal Cap");
        var seat = AutonomySupport.village(h, 5, 5, "CmdFeudal Seat");
        boolean oldFeudal = com.millenairekingdoms.feudal.FeudalConfig.ENABLED.get();
        try {
            com.millenairekingdoms.feudal.FeudalConfig.ENABLED.set(true);
            var level = h.getLevel();
            var d = KingdomSavedData.get(level);
            var feudal = com.millenairekingdoms.feudal.FeudalSavedData.get(level);
            d.attach(r.kingdom().id(), id(seat));

            h.assertTrue(Stage5Support.run(r.ruler(), "kingdom feudal status") == 1,
                    "Ruler can run /kingdom feudal status");
            h.assertTrue(Stage5Support.run(r.ruler(), "kingdom feudal relief " + id(seat)) == 1
                            && feudal.villageState(id(seat)).isTaxReliefActive(Math.max(0L, d.day())),
                    "Ruler can grant tax relief via /kingdom feudal relief");
            String cmdVassalName = "CmdVassal" + UUID.randomUUID().toString().substring(0, 6);
            h.assertTrue(Stage5Support.run(r.ruler(), "kingdom feudal vassal create " + id(seat) + " " + cmdVassalName) == 1
                            && feudal.vassalsOf(r.kingdom().id()).size() == 1,
                    "Ruler can create vassal via /kingdom feudal vassal create");
            UUID vasId = feudal.vassalsOf(r.kingdom().id()).getFirst().vassalKingdomId();
            h.assertTrue(Stage5Support.run(r.ruler(), "kingdom feudal vassal tribute " + vasId + " 0") == 1
                            && feudal.vassalContract(vasId).tributePercent() == 0,
                    "Ruler can set vassal tribute to 0% via /kingdom feudal vassal tribute");

            h.assertTrue(Stage5Support.run(r.ruler(), "kingdoms feudal status " + r.kingdom().id()) == -1,
                    "Non-OP player cannot execute /kingdoms feudal status");
            var op = level.getServer().createCommandSourceStack().withLevel(level).withPermission(2);
            h.assertTrue(level.getServer().getCommands().getDispatcher()
                            .execute("kingdoms feudal status " + r.kingdom().id(), op) == 1,
                    "OP level 2 can execute /kingdoms feudal status");

            // Any political (non-lone-building) village may launch raids whenever it has living raiders at home.
            var nonRaidType = org.millenaire.culture.ModCultures.getAllVillageTypes().values().stream()
                    .filter(t -> !t.loneBuilding() && !t.playerControlled() && !t.carriesRaid())
                    .sorted(java.util.Comparator.comparing(t -> t.id().toString()))
                    .findFirst()
                    .orElseThrow();
            var nrCap = AutonomySupport.village(h, 12, 1, "NonRaidCap", nonRaidType);
            var nrMem = AutonomySupport.village(h, 14, 1, "NonRaidMem", nonRaidType);
            var nrEmpty = AutonomySupport.village(h, 18, 1, "NonRaidEmpty", nonRaidType);
            var nrTarget = AutonomySupport.village(h, 16, 1, "NonRaidTarget");
            try {
                AutonomySupport.raider(nrCap);
                AutonomySupport.raider(nrMem);
                var nrK = AutonomySupport.kingdom(d, nrCap);
                d.attach(nrK.id(), id(nrMem));
                d.attach(nrK.id(), id(nrEmpty));
                var nrRuler = Stage5Support.player(h, "NrRuler", nrCap);
                Stage5Support.reputation(h, nrCap, nrRuler.getUUID(),
                        com.millenairekingdoms.politics.PoliticsService.CLAIM_REPUTATION);
                d.claimRule(nrK.id(), nrRuler.getUUID(), "NrRuler", level.getGameTime());

                h.assertTrue(com.millenairekingdoms.autonomy.Military.carriesRaids(d, nrCap)
                                && com.millenairekingdoms.autonomy.Military.problem(d, nrCap, nrTarget) == null,
                        "Non-carriesRaid kingdom capital must be allowed to launch raids when raiders are home");
                h.assertTrue(com.millenairekingdoms.autonomy.Military.carriesRaids(d, nrMem)
                                && com.millenairekingdoms.autonomy.Military.problem(d, nrMem, nrTarget) == null,
                        "Non-carriesRaid member village must be allowed to launch raids when raiders are home");
                h.assertTrue("no living raider at home".equals(
                                com.millenairekingdoms.autonomy.Military.problem(d, nrEmpty, nrTarget)),
                        "Non-carriesRaid village with zero raiders must still be blocked by missing raiders");
                var picked = com.millenairekingdoms.autonomy.Military.bestSource(level, d, nrK.id(), nrTarget);
                h.assertTrue(picked != null && !picked.getId().equals(nrEmpty.getId()),
                        "bestSource must pick a village with living raiders at home");
                var sources = KingdomScreens.build(nrRuler).getList("sources", Tag.TAG_COMPOUND);
                boolean capFlag = false, memFlag = false;
                for (Tag raw : sources) {
                    net.minecraft.nbt.CompoundTag s = (net.minecraft.nbt.CompoundTag) raw;
                    if (id(nrCap).equals(s.getUUID("id")))
                        capFlag = s.getBoolean("carries");
                    else if (id(nrMem).equals(s.getUUID("id")))
                        memFlag = s.getBoolean("carries");
                }
                h.assertTrue(capFlag && memFlag,
                        "KingdomScreens sources must report carries=true for both capital and non-raid member");
                d.clearRuler(nrK.id());
                KingdomScreens.forget(nrRuler.getUUID());
            } finally {
                remove(h, nrCap, nrMem, nrEmpty, nrTarget);
            }
            h.succeed();
        } finally {
            com.millenairekingdoms.feudal.FeudalConfig.ENABLED.set(oldFeudal);
            remove(h, r.capital(), seat);
            KingdomSavedData.get(h.getLevel()).clearRuler(r.kingdom().id());
        }
    }
}
