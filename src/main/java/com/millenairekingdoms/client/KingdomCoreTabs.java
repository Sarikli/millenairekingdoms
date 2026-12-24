package com.millenairekingdoms.client;

import static com.millenairekingdoms.client.KingdomScreen.BAD;
import static com.millenairekingdoms.client.KingdomScreen.GOOD;
import static com.millenairekingdoms.client.KingdomScreen.MUTED;
import static com.millenairekingdoms.client.KingdomScreen.TEXT;
import static com.millenairekingdoms.client.KingdomScreen.TITLE;
import static com.millenairekingdoms.client.KingdomScreen.coins;
import static com.millenairekingdoms.client.KingdomScreen.t;
import static com.millenairekingdoms.client.KingdomScreen.tf;

import com.millenairekingdoms.client.KingdomScreen.RowList;
import com.millenairekingdoms.client.KingdomScreen.Tab;
import com.millenairekingdoms.economy.RoyalEconomyConfig;
import com.millenairekingdoms.economy.RoyalPrices;
import com.millenairekingdoms.gui.KingdomScreens;
import com.millenairekingdoms.localization.PublicText;
import com.millenairekingdoms.network.KingdomActionPayload;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/**
 * Main tab layouts (Kingdom, Military, Diplomacy, Economy, Rulership, and No-Kingdom state)
 * for {@link KingdomScreen}. Mirrors {@link KingdomRoyalTabs} so {@link KingdomScreen} stays
 * focused on parchment layout, widget state, and input handling.
 */
final class KingdomCoreTabs {
    private KingdomCoreTabs() {}

    static void noKingdom(KingdomScreen screen) {
        int y = screen.y0();
        screen.text(screen.x0(), y, t("none"), MUTED, screen.contentWidth());
        y += 14;
        nearbyVillage(screen, screen.x0(), y, screen.contentWidth());
    }

    static void kingdomTab(KingdomScreen screen) {
        CompoundTag k = screen.view.getCompound("kingdom");
        int x = screen.x0(), y = screen.y0(), half = screen.contentWidth() / 2;
        y = screen.line(x, y, t("capital", k.getString("capital")), half);
        y = screen.line(x, y, t("culture", ClientText.culture(k.getString("cultureId"), k.getString("culture"))), half);
        if (k.contains("personality"))
            y = screen.line(x, y, t("personality", t("personality." + k.getString("personality"))), half);
        if (k.getBoolean("personalityFallback"))
            y = screen.line(x, y, t("personality_fallback"), half, MUTED);
        y = screen.line(x, y, t("coordinates", k.getInt("x"), k.getInt("y"), k.getInt("z")), half);
        String ruler = k.getString("ruler");
        y = screen.line(x, y, ruler.isEmpty() ? t("ruler_none") : t("ruler", ruler), half);
        y = screen.line(x, y, t("villages", k.getList("members", Tag.TAG_COMPOUND).size()), half);
        y = screen.line(x, y, warLine(screen), half);
        y = screen.line(x, y, t("income", coins(k.getLong("income"))), half);
        if (!k.getBoolean("active"))
            y = screen.line(x, y, t("inactive"), half, BAD);
        CompoundTag rights = screen.view.getCompound("rights");
        y += 4;
        screen.text(x, y, t("rights"), TITLE, half);
        y += 11;
        if (screen.view.getBoolean("isRuler"))
            y = reason(screen, x, y, rights, "decide", t("rights_ruler"), half);
        else
            y = screen.wrapped(x, y, t("rights_viewer"), half, MUTED, 3);
        int lx = x + half + 6, lw = screen.contentWidth() - half - 6;
        screen.text(lx, screen.y0(), t("members"), TITLE, lw);
        RowList members = screen.list(lx, screen.y0() + 12, lw, screen.bottom() - 24 - (screen.y0() + 12));
        for (Tag tag : k.getList("members", Tag.TAG_COMPOUND)) {
            CompoundTag m = (CompoundTag) tag;
            members.add(m.getBoolean("capital")
                            ? t("member_capital", m.getString("name"), m.getInt("level"))
                            : t("member", m.getString("name"), m.getInt("level"), m.getLong("income")),
                    TEXT, false, null);
        }
        kingdomSwitcher(screen, screen.bottom() - 18);
    }

    /** Previous / next kingdom and "my kingdom": only changes what is shown. */
    private static void kingdomSwitcher(KingdomScreen screen, int y) {
        ListTag all = screen.view.getList("kingdoms", Tag.TAG_COMPOUND);
        UUID focus = screen.view.getUUID("focus");
        int index = 0;
        for (int i = 0; i < all.size(); i++)
            if (all.getCompound(i).getUUID("id").equals(focus))
                index = i;
        int finalIndex = index;
        if (all.size() > 1) {
            screen.button(screen.x0(), y, 20, t("prev"),
                    b -> screen.view(all.getCompound((finalIndex - 1 + all.size()) % all.size()).getUUID("id")),
                    true, null);
            screen.button(screen.x0() + 22, y, 20, t("next"),
                    b -> screen.view(all.getCompound((finalIndex + 1) % all.size()).getUUID("id")), true, null);
        }
        if (screen.view.hasUUID("ruled") && !screen.view.getUUID("ruled").equals(focus))
            screen.button(screen.x0() + 46, y, 100, t("my_kingdom"),
                    b -> screen.view(screen.view.getUUID("ruled")), true, null);
    }

    static void militaryTab(KingdomScreen screen) {
        int x = screen.x0(), y = screen.y0(), w = screen.contentWidth();
        boolean ruler = screen.view.getBoolean("isRuler");
        CompoundTag rights = screen.view.getCompound("rights");
        ListTag wars = screen.view.getList("wars", Tag.TAG_COMPOUND);
        CompoundTag selectedWarTag = KingdomFeudalTabs.findById(wars, "id", screen.selectedWar);
        if (selectedWarTag == null && !wars.isEmpty()) {
            selectedWarTag = wars.getCompound(0);
            screen.selectedWar = selectedWarTag.getUUID("id");
        }
        if (wars.size() > 1 && selectedWarTag != null) {
            int wIdx = KingdomFeudalTabs.indexOfId(wars, "id", selectedWarTag.getUUID("id"));
            UUID nextWar = wars.getCompound((wIdx + 1) % wars.size()).getUUID("id");
            String opp = selectedWarTag.getBoolean("attacking")
                    ? selectedWarTag.getString("defender") : selectedWarTag.getString("attacker");
            screen.button(x, y, w,
                    KingdomScreen.tf("war_switch", "Front %s/%s: %s", wIdx + 1, wars.size(), opp),
                    b -> {
                        screen.selectedWar = nextWar;
                        screen.rebuild();
                    }, true, null);
            y += 18;
        } else {
            y = screen.line(x, y, warLine(screen), w);
        }
        if (selectedWarTag != null) {
            y = screen.line(x, y,
                    t(selectedWarTag.getBoolean("capitalOpen") ? "capital_open" : "capital_closed",
                            selectedWarTag.getString("defender"),
                            selectedWarTag.getInt("capitalHeld"), selectedWarTag.getInt("capitalRequired"),
                            selectedWarTag.getInt("initial")),
                    w);
            y = screen.line(x, y,
                    t("war_progress", selectedWarTag.getInt("capitalWins"), selectedWarTag.getInt("conquered"),
                            Math.max(0, screen.view.getLong("day") - selectedWarTag.getLong("startDay")),
                            Math.max(0, screen.view.getLong("day") - selectedWarTag.getLong("idleSince"))),
                    w);
        }
        y += 2;
        ListTag orders = rights.getList("orders", Tag.TAG_COMPOUND);
        boolean hasOrders = ruler && !orders.isEmpty();
        int ordersReserve = hasOrders ? 20 : 0;
        int raidReserve = screen.view.getList("raids", Tag.TAG_COMPOUND).isEmpty() ? 0 : 12;
        int ordersBarY = screen.bottom() - 18;
        int listTop = y;
        int listBottom = (hasOrders ? ordersBarY - 2 : screen.bottom()) - raidReserve;
        int listHeight = Math.max(24, listBottom - listTop);
        int half = w / 2;

        if (ruler) {
            screen.text(x, listTop, t("targets"), TITLE, half);
            RowList targets = screen.list(x, listTop + 11, half - 4, listHeight - 11);
            CompoundTag selected = null;
            for (Tag tag : screen.view.getList("targets", Tag.TAG_COMPOUND)) {
                CompoundTag e = (CompoundTag) tag;
                UUID id = e.getUUID("id");
                boolean isSelected = id.equals(screen.selectedTarget);
                if (isSelected)
                    selected = e;
                String owner = e.contains("owner") ? e.getString("owner") : "";
                MutableComponent row = owner.isEmpty() ? t("target_independent", e.getString("name"))
                                                       : t("target_of", e.getString("name"), owner);
                if (e.contains("required"))
                    row.append(" " + e.getInt("wins") + "/" + e.getInt("required"));
                if (e.getBoolean("capital"))
                    row.append(" ").append(t("capital_mark"));
                targets.add(row, e.getBoolean("ready") ? GOOD : TEXT, isSelected, () -> {
                    screen.selectedTarget = id;
                    screen.rebuild();
                });
            }
            if (targets.rows.isEmpty())
                targets.add(t("no_targets"), MUTED, false, null);
            int rx = x + half + 2, rw = w - half - 2, ry = listTop;
            if (selected != null) {
                ry = screen.line(rx, ry, PublicText.of("%s", selected.getString("name")), rw, TITLE);
                ry = screen.line(rx, ry, t("target_detail", selected.getInt("defence"), selected.getInt("distance")), rw);
                if (selected.contains("required"))
                    ry = screen.line(rx, ry, t("target_progress", selected.getInt("wins"), selected.getInt("required")), rw);
                if (selected.getLong("cooldown") > 0)
                    ry = screen.line(rx, ry, t("cooldown", selected.getLong("cooldown")), rw, BAD);
                if (selected.contains("status"))
                    ry = screen.wrapped(rx, ry, screen.json(selected.getString("status")), rw, BAD, 2);
                else
                    ry = screen.line(rx, ry, t("target_ready"), rw, GOOD);
            } else
                ry = screen.line(rx, ry, t("select_target"), rw, MUTED);
            ry += 2;
            ry = sourceButton(screen, rx, ry, rw);
            screen.button(rx, ry, rw,
                    t(screen.raidAutoResolve ? "raid_mode_auto" : "raid_mode_player"),
                    b -> {
                        screen.raidAutoResolve = !screen.raidAutoResolve;
                        screen.rebuild();
                    }, true, t("raid_mode_hint"));
            ry += 18;
            long quotedCost = 0L;
            if (selected != null) {
                CompoundTag effectiveSource = resolveEffectiveSource(screen, selected);
                if (effectiveSource != null && effectiveSource.getInt("strength") > 0) {
                    int s = effectiveSource.getInt("strength");
                    double dist = Math.hypot((double) effectiveSource.getInt("x") - selected.getInt("x"),
                            (double) effectiveSource.getInt("z") - selected.getInt("z"));
                    int offset = screen.view.contains("expeditionOffset")
                            ? screen.view.getInt("expeditionOffset")
                            : RoyalEconomyConfig.DEFAULT_EXPEDITION_DISTANCE_OFFSET;
                    int divisor = screen.view.contains("expeditionDivisor")
                            ? screen.view.getInt("expeditionDivisor")
                            : RoyalEconomyConfig.DEFAULT_EXPEDITION_STRENGTH_DIVISOR;
                    var econSettings = new RoyalEconomyConfig.Settings(32, 4, 1, 1, offset, divisor);
                    quotedCost = RoyalPrices.expedition(econSettings, s, dist);
                    int roadDiscount = screen.view.contains("expeditionRoadDiscount")
                            ? screen.view.getInt("expeditionRoadDiscount") : 0;
                    if (roadDiscount > 0
                            && (effectiveSource.getBoolean("roadConnected") || selected.getBoolean("roadConnected"))) {
                        quotedCost = RoyalPrices.roadDiscountedFee(quotedCost, roadDiscount);
                    }
                    if (ry + 36 <= listBottom) {
                        ry = screen.wrapped(rx, ry,
                                t("expedition_quote", effectiveSource.getString("name"), s, Math.round(dist),
                                        quotedCost),
                                rw, TEXT, 2);
                        long spendable = screen.view.contains("spendableTreasury")
                                ? screen.view.getLong("spendableTreasury") : -1L;
                        if (spendable < 0)
                            ry = screen.line(rx, ry, t("expedition_treasury_unloaded"), rw, BAD);
                        else if (spendable < quotedCost)
                            ry = screen.line(rx, ry, t("expedition_insufficient", quotedCost, spendable), rw, BAD);
                        else
                            ry = screen.line(rx, ry, t("expedition_treasury", spendable), rw, GOOD);
                    }
                }
            }
            final long confirmCost = quotedCost;
            long spendable = screen.view.contains("spendableTreasury")
                    ? screen.view.getLong("spendableTreasury") : -1L;
            CompoundTag effectiveSource = selected == null ? null : resolveEffectiveSource(screen, selected);
            boolean sourceReady = selected != null && effectiveSource != null && !effectiveSource.getBoolean("busy")
                    && effectiveSource.getBoolean("carries") && effectiveSource.getInt("raiders") > 0
                    && effectiveSource.getInt("strength") > 0
                    && selected.getInt("defence") < 2 * effectiveSource.getInt("strength");
            boolean canAfford = confirmCost <= 0 || (spendable >= 0 && spendable >= confirmCost);
            Component blockHint = selected == null ? t("select_target")
                    : !sourceReady ? t("source_hint")
                    : (confirmCost > 0 && spendable < 0) ? t("expedition_treasury_unloaded")
                    : (confirmCost > 0 && spendable < confirmCost)
                            ? t("expedition_insufficient", confirmCost, spendable)
                            : null;
            int startBtnY = Math.min(ry, listBottom - 16);
            screen.button(rx, startBtnY, rw, t("start_raid"),
                    b -> screen.send(new KingdomActionPayload("RAID",
                            Optional.ofNullable(screen.selectedTarget),
                            Optional.ofNullable(screen.selectedSource),
                            confirmCost,
                            screen.raidAutoResolve ? "AUTO" : "PLAYER")),
                    selected != null && selected.getBoolean("ready") && sourceReady && canAfford, blockHint);
        } else {
            y = screen.line(x, y, t("ruler_only_raids"), w, MUTED);
            listTop = y;
        }
        int ly = ruler ? listTop + listHeight + 1 : listTop;
        for (Tag tag : screen.view.getList("raids", Tag.TAG_COMPOUND)) {
            CompoundTag r = (CompoundTag) tag;
            if (ly + 10 > (hasOrders ? ordersBarY : screen.bottom()))
                break;
            ly = screen.line(x, ly,
                    t(r.getBoolean("ours") ? "raid_ours" : "raid_theirs", r.getString("attacker"),
                            r.getString("target"), r.getInt("wins"), r.getInt("required"), r.getLong("ticks") / 20),
                    w, r.getBoolean("ours") ? GOOD : BAD);
        }
        if (hasOrders) {
            CompoundTag ord = KingdomFeudalTabs.findById(orders, "id", screen.selectedOrder);
            if (ord == null) {
                ord = orders.getCompound(0);
                screen.selectedOrder = ord.getUUID("id");
            }
            UUID ordId = ord.getUUID("id");
            int oIdx = KingdomFeudalTabs.indexOfId(orders, "id", ordId);
            String srcName = ord.contains("source") ? ord.getString("source") : "-";
            String tgtName = ord.getString("target");
            int cancelW = 68;
            int modeW = 76;
            int infoW = w - cancelW - modeW - 4;
            if (orders.size() > 1) {
                UUID nextOrd = orders.getCompound((oIdx + 1) % orders.size()).getUUID("id");
                screen.button(x, ordersBarY, infoW,
                        KingdomScreen.tf("order_switch", "Order %s/%s: %s -> %s",
                                oIdx + 1, orders.size(), srcName, tgtName),
                        b -> {
                            screen.selectedOrder = nextOrd;
                            screen.rebuild();
                        }, true, null);
            } else {
                screen.text(x, ordersBarY + 4,
                        KingdomScreen.tf("order_compact", "Waiting: %s -> %s (%ss)",
                                srcName, tgtName, ord.getLong("expiresIn") / 20),
                        MUTED, infoW);
            }
            boolean auto = ord.getBoolean("autoResolve");
            screen.button(x + infoW + 2, ordersBarY, modeW, t(auto ? "raid_mode_auto" : "raid_mode_player"),
                    b -> screen.send(KingdomActionPayload.of("RAID_MODE", ordId, null, auto ? 0L : 1L)),
                    !ord.getBoolean("npc"), t("raid_mode_hint"));
            screen.button(x + infoW + modeW + 4, ordersBarY, cancelW, t("cancel_raid"),
                    b -> screen.send(KingdomActionPayload.of("CANCEL_RAID", ordId)),
                    !ord.getBoolean("npc"), null);
        }
    }

    private static CompoundTag resolveEffectiveSource(KingdomScreen screen, CompoundTag target) {
        ListTag sources = screen.view.getList("sources", Tag.TAG_COMPOUND);
        if (screen.selectedSource != null) {
            for (int i = 0; i < sources.size(); i++) {
                CompoundTag s = sources.getCompound(i);
                if (screen.selectedSource.equals(s.getUUID("id")))
                    return s;
            }
            return null;
        }
        if (target.hasUUID("autoSource")) {
            UUID autoId = target.getUUID("autoSource");
            for (int i = 0; i < sources.size(); i++) {
                CompoundTag s = sources.getCompound(i);
                if (autoId.equals(s.getUUID("id")))
                    return s;
            }
        }
        CompoundTag best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (int i = 0; i < sources.size(); i++) {
            CompoundTag s = sources.getCompound(i);
            if (s.getBoolean("busy") || !s.getBoolean("carries") || s.getInt("raiders") <= 0
                    || s.getInt("strength") <= 0 || target.getInt("defence") >= 2 * s.getInt("strength"))
                continue;
            double dx = (double) s.getInt("x") - target.getInt("x");
            double dz = (double) s.getInt("z") - target.getInt("z");
            double distSq = dx * dx + dz * dz;
            if (best == null || s.getInt("strength") > best.getInt("strength")
                    || (s.getInt("strength") == best.getInt("strength") && distSq < bestDistSq)) {
                best = s;
                bestDistSq = distSq;
            }
        }
        return best;
    }

    private static int sourceButton(KingdomScreen screen, int x, int y, int w) {
        ListTag sources = screen.view.getList("sources", Tag.TAG_COMPOUND);
        Component label = t("source_auto");
        int index = -1;
        for (int i = 0; i < sources.size(); i++)
            if (sources.getCompound(i).getUUID("id").equals(screen.selectedSource))
                index = i;
        if (index >= 0) {
            CompoundTag s = sources.getCompound(index);
            label = t("source", s.getString("name"), s.getInt("strength"));
        } else
            screen.selectedSource = null;
        int next = index + 1;
        screen.button(x, y, w, label, b -> {
            screen.selectedSource = next >= sources.size() ? null : sources.getCompound(next).getUUID("id");
            screen.rebuild();
        }, !sources.isEmpty(), t("source_hint"));
        return y + 20;
    }

    static Component warBlockReason(CompoundTag enemy) {
        if (enemy.contains("truce"))
            return t("truce_until", enemy.getLong("truce"));
        if (enemy.getBoolean("ourVassal"))
            return KingdomScreen.tf("feudal.cannot_attack_own_vassal", "Cannot attack your own vassal.");
        if (enemy.contains("pactUntil"))
            return KingdomScreen.tf("feudal.pact_blocks_war", "Break the active defensive pact first.");
        return null;
    }

    static void diplomacyTab(KingdomScreen screen) {
        int x = screen.x0(), y = screen.y0(), w = screen.contentWidth();
        CompoundTag feudal = screen.view.getCompound("feudal");
        int propCount = feudal.getList("proposals", Tag.TAG_COMPOUND).size();
        int reqCount = screen.view.getList("requests", Tag.TAG_COMPOUND).size();
        boolean inboxAlert = propCount > 0 || reqCount > 0;
        boolean peaceAlert = false;
        for (Tag raw : feudal.getList("peaceTables", Tag.TAG_COMPOUND)) {
            CompoundTag pt = (CompoundTag) raw;
            if (pt.contains("pending", Tag.TAG_COMPOUND)
                    && pt.getCompound("pending").getBoolean("fromOpponent"))
                peaceAlert = true;
        }
        for (Tag raw : screen.view.getList("wars", Tag.TAG_COMPOUND)) {
            CompoundTag wt = (CompoundTag) raw;
            if (wt.getBoolean("peaceOffered") && wt.getBoolean("attacking"))
                peaceAlert = true;
        }

        int third = (w - 8) / 3;
        Component s0 = KingdomScreen.tf("diplomacy.section_realms", "Realms & Pacts");
        Component s1 = KingdomScreen.tf("diplomacy.section_inbox", "Inbox & Villages");
        if (inboxAlert)
            s1 = s1.copy().append(" (!)");
        Component s2 = t("feudal.section_peace");
        if (peaceAlert)
            s2 = s2.copy().append(" (!)");

        screen.button(x, y, third, s0, b -> {
            screen.diplomacySection = 0;
            screen.confirmPactBreak = false;
            screen.rebuild();
        }, screen.diplomacySection != 0, null);
        screen.button(x + third + 4, y, third, s1, b -> {
            screen.diplomacySection = 1;
            screen.confirmPactBreak = false;
            screen.rebuild();
        }, screen.diplomacySection != 1, null);
        screen.button(x + 2 * (third + 4), y, w - 2 * (third + 4), s2, b -> {
            screen.diplomacySection = 2;
            screen.confirmPactBreak = false;
            screen.rebuild();
        }, screen.diplomacySection != 2, null);

        int sy = y + 20;
        switch (screen.diplomacySection) {
            case 1 -> KingdomFeudalTabs.diplomacyInboxSection(screen, feudal, x, sy, w);
            case 2 -> KingdomFeudalTabs.peaceTableSection(screen, feudal, x, sy, w);
            default -> diplomacyRealmsSection(screen, feudal, x, sy, w);
        }
    }

    private static void diplomacyRealmsSection(KingdomScreen screen, CompoundTag feudal, int x, int y, int w) {
        int half = w * 11 / 20;
        screen.text(x, y, t("known_kingdoms"), TITLE, half);
        RowList kingdoms = screen.list(x, y + 11, half - 4, screen.bottom() - 24 - (y + 11));
        CompoundTag selectedRealm = null;
        UUID focus = screen.view.getUUID("focus");
        for (Tag tag : screen.view.getList("kingdoms", Tag.TAG_COMPOUND)) {
            CompoundTag k = (CompoundTag) tag;
            UUID id = k.getUUID("id");
            boolean sel = id.equals(screen.selectedKingdom);
            if (sel)
                selectedRealm = k;
            boolean self = id.equals(focus);
            MutableComponent row = PublicText.of("%s", k.getString("name"));
            if (self)
                row.append(" ").append(t("this_kingdom"));
            else {
                row.append(" · ").append(
                        k.contains("relation") ? t("relation", k.getInt("relation")) : t("relation_unknown"));
                if (k.contains("war"))
                    row.append(" · ").append(
                            t(k.getString("war").equals("attacking") ? "state_attacking" : "state_defending"));
                else if (k.contains("truce"))
                    row.append(" · ").append(t("truce_until", k.getLong("truce")));
                else if (k.getBoolean("atWar"))
                    row.append(" · ").append(t("state_elsewhere"));
                if (k.getBoolean("ourSuzerain"))
                    row.append(" · ").append(t("state_suzerain"));
                else if (k.getBoolean("ourVassal"))
                    row.append(" · ").append(t("state_vassal"));
                else if (k.contains("pactUntil"))
                    row.append(" · ").append(t("state_pact", k.getLong("pactUntil")));
                if (k.getBoolean("hasClaim"))
                    row.append(" · ").append(t("state_claim"));
            }
            int color = self                                               ? MUTED
                    : k.contains("war")                                    ? BAD
                    : k.contains("relation") && k.getInt("relation") >= 50 ? GOOD
                                                                           : TEXT;
            kingdoms.add(row, color, sel, () -> {
                screen.selectedKingdom = id;
                screen.joinKingdom = id;
                screen.enemyKingdom = id;
                screen.confirmPactBreak = false;
                screen.rebuild();
            });
        }
        screen.button(x, screen.bottom() - 18, 110, t("view_kingdom"),
                b -> screen.view(screen.selectedKingdom), screen.selectedKingdom != null, t("select_kingdom"));
        int rx = x + half + 2, rw = w - half - 2;
        KingdomFeudalTabs.diplomacyAgreementsPane(screen, feudal, selectedRealm, rx, y, rw);
    }

    /** The independent village the player stands in: join a kingdom or found one from an own developed village. */
    static int nearbyVillage(KingdomScreen screen, int x, int y, int w) {
        CompoundTag v = screen.view.getCompound("nearby");
        if (!v.contains("id"))
            return screen.wrapped(x, y, t("no_nearby_village"), w, MUTED, 3);
        String owner = v.getString("owner");
        y = screen.wrapped(x, y,
                owner.isEmpty() ? t("nearby_npc", v.getString("name"), v.getInt("level"))
                                : t("nearby_owned", v.getString("name"), v.getInt("level"), owner),
                w, TEXT, 2);
        ListTag kingdoms = v.getList("kingdoms", Tag.TAG_COMPOUND);
        if ((owner.isEmpty() || v.getBoolean("own")) && !kingdoms.isEmpty()) {
            UUID resolved = KingdomScreens.resolveJoinKingdomId(
                    kingdoms, screen.joinKingdom, screen.selectedKingdom,
                    screen.view.hasUUID("focus") ? screen.view.getUUID("focus") : null);
            int index = 0;
            for (int i = 0; i < kingdoms.size(); i++)
                if (kingdoms.getCompound(i).getUUID("id").equals(resolved))
                    index = i;
            CompoundTag k = kingdoms.getCompound(index);
            screen.joinKingdom = k.getUUID("id");
            int next = (index + 1) % kingdoms.size();
            Component choiceLabel = t("join_choice", k.getString("name"), k.getInt("relation"));
            Button choiceBtn = Button.builder(choiceLabel, b -> {
                screen.joinKingdom = kingdoms.getCompound(next).getUUID("id");
                screen.rebuild();
            }).bounds(x, y, w, 16).build();
            choiceBtn.active = kingdoms.size() > 1;
            choiceBtn.setTooltip(Tooltip.create(choiceLabel));
            screen.widget(choiceBtn);
            y += 20;
            UUID chosen = screen.joinKingdom;
            screen.button(x, y, w, t("join"),
                    b -> screen.send(KingdomActionPayload.of("JOIN", chosen)), true, t("join_hint"));
            y += 20;
        }
        if (v.getBoolean("canFound")) {
            screen.nameBox = new EditBox(screen.font(), x, y, w - 84, 16, t("kingdom_name"));
            screen.nameBox.setMaxLength(64);
            screen.nameBox.setValue(screen.kingdomName);
            screen.nameBox.setHint(t("kingdom_name"));
            screen.widget(screen.nameBox);
            screen.button(x + w - 82, y, 82, t("found"),
                    b -> screen.send(new KingdomActionPayload(
                            "FOUND", Optional.empty(), Optional.empty(), 0, screen.nameBox.getValue().strip())),
                    true, null);
            y += 20;
        }
        return y;
    }

    static void economyTab(KingdomScreen screen) {
        CompoundTag k = screen.view.getCompound("kingdom");
        CompoundTag rights = screen.view.getCompound("rights");
        int x = screen.x0(), y = screen.y0(), w = screen.contentWidth(), half = w / 2;
        long gross = k.contains("grossIncome") ? k.getLong("grossIncome") : k.getLong("income");
        long vUpkeep = k.getLong("villageUpkeep");
        long rUpkeep = k.getLong("roadUpkeep");
        long netDaily = k.contains("netDaily") ? k.getLong("netDaily") : k.getLong("income");
        String netStr = (netDaily >= 0 ? "+" : "") + signedCoins(netDaily);
        y = screen.line(x, y,
                tf("economy.budget_line", "Daily net: %s (Gross %s - Villages %s - Roads %s)",
                        netStr, coins(gross), coins(vUpkeep), coins(rUpkeep)),
                w, netDaily < 0 ? BAD : GOOD);
        CompoundTag feudalEcon = screen.view.getCompound("feudal");
        if (feudalEcon.getLong("tributeWithheld") > 0L || feudalEcon.getLong("obligationWithheld") > 0L) {
            y = screen.line(x, y, t("feudal_income_deductions",
                    coins(feudalEcon.getLong("grossIncome")),
                    coins(feudalEcon.getLong("tributeWithheld")),
                    coins(feudalEcon.getLong("obligationWithheld"))), w, MUTED);
        }
        long debt = k.getLong("treasuryDebt");
        long netBal = k.contains("netBalance") ? k.getLong("netBalance") : k.getLong("coins");
        if (!k.contains("coins")) {
            y = screen.line(x, y, t("storage_hidden"), w, MUTED);
        } else if (debt > 0L) {
            y = screen.line(x, y,
                    tf("economy.balance_debt", "Treasury: %s (DEBT: %s | Chest: %s)",
                            signedCoins(netBal), coins(debt), coins(k.getLong("coins"))),
                    w, BAD);
        } else if (!k.getBoolean("storageLoaded")) {
            y = screen.line(x, y, t("storage_unloaded"), w, BAD);
        } else {
            y = screen.line(x, y,
                    t("storage", coins(k.getLong("coins")), k.getInt("gold"), k.getInt("silver"), k.getInt("bronze")),
                    w);
        }
        if (netDaily < 0L && !k.getString("topDeficitReason").isEmpty()) {
            String reason = k.getString("topDeficitReason");
            Component diag = "road".equals(reason)
                    ? tf("economy.top_deficit_road", "Top drain: Royal Roads (-%s/day)", coins(rUpkeep))
                    : tf("economy.top_deficit_village", "Top drain: %s (%s/day, %s)",
                            k.getString("topDeficitName"), signedCoins(k.getLong("topDeficitNet")), reason);
            y = screen.line(x, y, diag, w, BAD);
        } else if (k.getLong("owed") > 0L) {
            y = screen.line(x, y, t("owed", coins(k.getLong("owed"))), w, BAD);
        }
        y += 2;
        screen.text(x, y, t("village_incomes"), TITLE, half);
        RowList incomes = screen.list(x, y + 11, half - 4, Math.max(40, screen.bottom() - (y + 11)));
        for (Tag tag : k.getList("members", Tag.TAG_COMPOUND)) {
            CompoundTag m = (CompoundTag) tag;
            String tierTag = switch (m.getInt("prosperityTier")) {
                case 2 -> " [P]";
                case 1 -> " [S]";
                default -> "";
            };
            String mobTag = m.getBoolean("mobilized") ? " (-50%)" : "";
            long mInc = m.getLong("income");
            long mUpk = m.getLong("upkeep");
            Component row = m.getBoolean("capital")
                    ? tf("economy.income_capital_row", "%s (Lv%s)%s: +%s",
                            m.getString("name"), m.getInt("level"), mobTag, mInc)
                    : tf("economy.income_member_row", "%s (Lv%s)%s%s: +%s / -%s",
                            m.getString("name"), m.getInt("level"), tierTag, mobTag, mInc, mUpk);
            incomes.add(row, (!m.getBoolean("capital") && mInc < mUpk) ? BAD : TEXT, false, null);
        }
        int rx = x + half + 2, rw = w - half - 2, ry = y;
        screen.text(rx, ry, t("withdraw_title"), TITLE, rw);
        ry += 12;
        boolean allowed = rights.contains("withdrawOk");
        boolean isRuler = k.contains("coins");
        long playerCoins = k.getLong("playerCoins");
        screen.amountBox = new EditBox(screen.font(), rx, ry, rw - 46, 16, t("amount"));
        screen.amountBox.setFilter(s -> s.isEmpty() || s.matches("\\d{1,9}"));
        screen.amountBox.setValue(screen.amount);
        screen.amountBox.setHint(t("amount"));
        screen.widget(screen.amountBox);
        long all = k.getLong("coins");
        long fillMax = debt > 0L && playerCoins > 0L ? Math.min(debt, playerCoins) : all;
        screen.button(rx + rw - 44, ry, 44, t("all"),
                b -> screen.amountBox.setValue(Long.toString(fillMax)),
                (allowed && all > 0) || (isRuler && playerCoins > 0), null);
        ry += 19;
        // Preset amounts
        long[] presets = {1, 10, 64, 640, 4096};
        int pw = (rw - 4 * 2) / presets.length;
        for (int i = 0; i < presets.length; i++) {
            long preset = presets[i];
            screen.button(rx + i * (pw + 2), ry, pw, Component.literal(coins(preset)),
                    b -> screen.amountBox.setValue(Long.toString(preset)),
                    (allowed && preset <= all) || (isRuler && preset <= playerCoins), null);
        }
        ry += 19;
        int bw = (rw - 2) / 2;
        screen.button(rx, ry, bw, t("withdraw"), b -> {
            String value = screen.amountBox.getValue();
            long n = value.isEmpty() ? 0 : Long.parseLong(value);
            screen.amount = value;
            screen.send(new KingdomActionPayload("WITHDRAW", Optional.empty(), Optional.empty(), n, ""));
        }, allowed && all > 0, allowed ? t("storage_empty") : denied(screen, rights, "withdraw"));
        screen.button(rx + bw + 2, ry, rw - bw - 2, tf("economy.deposit_btn", "Deposit"), b -> {
            String value = screen.amountBox.getValue();
            long n = value.isEmpty() ? 0 : Long.parseLong(value);
            screen.amount = value;
            screen.send(new KingdomActionPayload("DEPOSIT", Optional.empty(), Optional.empty(), n, ""));
        }, isRuler && playerCoins > 0, tf("economy.deposit_hint", "Deposit coins from inventory (clears debt first)."));
        ry += 19;
        boolean canTax = k.getBoolean("canEmergencyTax");
        long taxCd = k.getLong("emergencyTaxCooldown");
        Component taxTip = canTax
                ? tf("economy.emergency_tax_hint", "Collect 3 days of gross tax immediately (-15 loyalty in all villages).")
                : taxCd > 0L
                        ? tf("economy.emergency_tax_cd", "On cooldown (%s day(s) remaining).", taxCd)
                        : tf("economy.emergency_tax_unavailable", "Emergency war tax unavailable.");
        screen.button(rx, ry, rw, tf("economy.emergency_tax_btn", "Emergency War Tax (-15 Loyalty)"),
                b -> screen.send(KingdomActionPayload.of("EMERGENCY_TAX")), canTax, taxTip);
        ry += 20;
        if (ry + 12 < screen.bottom()) {
            if (!allowed && debt <= 0L)
                screen.wrapped(rx, ry, denied(screen, rights, "withdraw"), rw, BAD, 2);
            else
                screen.wrapped(rx, ry,
                        tf("economy.player_coins_note", "Your purse: %s", coins(playerCoins)), rw, MUTED, 2);
        }
    }

    private static String signedCoins(long amount) {
        return amount < 0L ? "-" + coins(-amount) : coins(amount);
    }

    static void rulershipTab(KingdomScreen screen) {
        CompoundTag k = screen.view.getCompound("kingdom");
        CompoundTag rights = screen.view.getCompound("rights");
        int x = screen.x0(), y = screen.y0(), w = screen.contentWidth();
        int half = (w - 4) / 2;
        boolean rulerHere = screen.view.getBoolean("isRuler");
        screen.button(x, y, half, t("tab.construction"),
                b -> screen.navigate(Tab.CONSTRUCTION), rulerHere, t("construction.reason.RULER_ONLY"));
        screen.button(x + half + 4, y, w - half - 4, t("tab.shipments"),
                b -> screen.navigate(Tab.SHIPMENTS), rulerHere, t("shipment.reason.RULER_ONLY"));
        screen.button(x, y + 18, half, t("tab.roads"),
                b -> screen.navigate(Tab.ROADS), rulerHere, t("roads.reason.RULER_ONLY"));
        screen.button(x + half + 4, y + 18, w - half - 4, t("tab.feudal"),
                b -> screen.navigate(Tab.FEUDAL), true, null);
        var information = screen.list(x, y + 39, w, screen.bottom() - 24 - (y + 39));
        String ruler = k.getString("ruler");
        information.addWrapped(screen.font(), ruler.isEmpty() ? t("ruler_none") : t("ruler", ruler), TEXT);
        information.addWrapped(screen.font(), t("reputation", k.getString("capital"), rights.getInt("reputation")), TITLE);
        information.addWrapped(screen.font(), t("needs_claim", rights.getInt("claimNeeds")), TEXT);
        information.addWrapped(screen.font(), t("needs_decision", rights.getInt("decisionNeeds")), TEXT);
        information.addWrapped(screen.font(), t("needs_request", rights.getInt("requestNeeds")), TEXT);
        rulershipRight(screen, information, rights, "claim", t("claim_possible"));
        if (rulerHere)
            rulershipRight(screen, information, rights, "decide", t("decisions_possible"));
        rulershipRight(screen, information, rights, "request", t("request_possible"));
        int by = screen.bottom() - 18;
        screen.button(x, by, half, t("claim"),
                b -> screen.send(KingdomActionPayload.of("CLAIM")),
                rights.contains("claimOk"), denied(screen, rights, "claim"));
        if (rulerHere)
            screen.button(x + half + 4, by, half, t(screen.confirmAbdicate ? "abdicate_confirm" : "abdicate"), b -> {
                if (screen.confirmAbdicate) {
                    screen.confirmAbdicate = false;
                    screen.send(KingdomActionPayload.of("ABDICATE"));
                } else {
                    screen.confirmAbdicate = true;
                    screen.rebuild();
                }
            }, true, t("abdicate_hint"));
    }

    private static void rulershipRight(
            KingdomScreen screen, RowList information, CompoundTag rights, String key, Component allowed) {
        boolean ok = rights.contains(key + "Ok");
        information.addWrapped(screen.font(), ok ? allowed : denied(screen, rights, key), ok ? GOOD : BAD);
    }

    private static Component warLine(KingdomScreen screen) {
        ListTag wars = screen.view.getList("wars", Tag.TAG_COMPOUND);
        if (wars.size() > 1)
            return KingdomScreen.tf("war_multi", "At war on %s fronts", wars.size());
        if (!screen.view.contains("war"))
            return t("war_none");
        CompoundTag war = screen.view.getCompound("war");
        return war.getBoolean("attacking") ? t("war_attacking", war.getString("defender"))
                                           : t("war_defending", war.getString("attacker"));
    }

    /** "ok" text when the server reported the right, else the server's reason in red. */
    private static int reason(
            KingdomScreen screen, int x, int y, CompoundTag rights, String key, Component ok, int w) {
        if (rights.contains(key + "Ok"))
            return screen.wrapped(x, y, ok, w, GOOD, 2);
        return screen.wrapped(x, y, denied(screen, rights, key), w, BAD, 2);
    }

    static Component denied(KingdomScreen screen, CompoundTag rights, String key) {
        if (!rights.contains(key))
            return null;
        String value = rights.getString(key);
        return value.startsWith("{") || value.startsWith("\"") ? screen.json(value) : Component.literal(value);
    }
}
