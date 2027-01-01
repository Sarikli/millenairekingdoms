package com.millenairekingdoms.client;

import static com.millenairekingdoms.client.KingdomScreen.BAD;
import static com.millenairekingdoms.client.KingdomScreen.GOOD;
import static com.millenairekingdoms.client.KingdomScreen.MUTED;
import static com.millenairekingdoms.client.KingdomScreen.TEXT;
import static com.millenairekingdoms.client.KingdomScreen.TITLE;
import static com.millenairekingdoms.client.KingdomScreen.coins;
import static com.millenairekingdoms.client.KingdomScreen.t;
import static com.millenairekingdoms.client.KingdomScreen.tf;

import com.millenairekingdoms.network.KingdomActionPayload;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;

/**
 * Internal Feudalism sub-page (`Rulership -> Feudal`: Villages & Loyalty, Found Vassal, Vassals Management)
 * plus package-private Diplomacy panes (Agreements, Inbox & Villages, Multi-War Peace Table) for {@link KingdomCoreTabs}.
 * All mutations send requests to the server and never trust client state.
 */
final class KingdomFeudalTabs {
    private static final String[] PEACE_TERMS = {
            "WHITE_PEACE", "WAR_REPARATIONS", "CEDE_TERRITORY", "FORCED_VASSALIZATION"
    };

    private KingdomFeudalTabs() {}

    // ---------------------------------------------------------------- Rulership -> Feudal (Internal)

    static void feudalTab(KingdomScreen screen) {
        int x = screen.x0(), y = screen.y0(), w = screen.contentWidth();
        CompoundTag feudal = screen.view.getCompound("feudal");
        if (!feudal.getBoolean("enabled")) {
            screen.wrapped(x, y, t("feudal.disabled"), w, MUTED, 4);
            return;
        }
        int half = (w - 4) / 2;
        Component s0 = tf("feudal.section_villages", "Villages & Loyalty");
        int vassalCount = feudal.getInt("vassalCount");
        Component s1 = feudal.contains("suzerain", Tag.TAG_COMPOUND)
                ? tf("feudal.section_suzerain", "Overlord & Independence")
                : tf("feudal.section_vassals_count", "Vassals (%s)", vassalCount);

        screen.button(x, y, half, s0, b -> {
            screen.feudalSection = 0;
            screen.confirmVassalRelease = false;
            screen.rebuild();
        }, screen.feudalSection != 0, null);
        screen.button(x + half + 4, y, w - half - 4, s1, b -> {
            screen.feudalSection = 1;
            screen.confirmVassalRelease = false;
            screen.rebuild();
        }, screen.feudalSection != 1, null);

        int sy = y + 20;
        if (screen.feudalSection == 1)
            vassalsManagementSection(screen, feudal, x, sy, w);
        else
            villagesAndFoundVassalSection(screen, feudal, x, sy, w);
    }

    private static void villagesAndFoundVassalSection(KingdomScreen screen, CompoundTag feudal, int x, int y, int w) {
        int lw = w / 2 - 3;
        int rx = x + lw + 6;
        int rw = w - lw - 6;
        boolean canDecide = feudal.getBoolean("canDecide");

        // Left: Villages & Loyalty
        screen.text(x, y, t("feudal.villages_title"), TITLE, lw);
        int listH = Math.max(44, screen.bottom() - (y + 11) - 44);
        var villages = feudal.getList("villages", Tag.TAG_COMPOUND);
        CompoundTag selVillage = findById(villages, "id", screen.selectedFeudalVillage);
        if (selVillage == null && !villages.isEmpty()) {
            selVillage = villages.getCompound(0);
            screen.selectedFeudalVillage = selVillage.getUUID("id");
        }
        var vList = screen.list(x, y + 11, lw, listH);
        for (Tag raw : villages) {
            CompoundTag v = (CompoundTag) raw;
            UUID id = v.getUUID("id");
            int delta = v.getInt("delta");
            String deltaStr = delta >= 0 ? "+" + delta : Integer.toString(delta);
            int color = v.getBoolean("criticalUnrest") ? BAD
                    : v.getBoolean("unrest") ? 0xFF995500
                    : v.getBoolean("capital") ? TITLE
                    : TEXT;
            Component row = v.getBoolean("capital")
                    ? t("feudal.village_row_cap", v.getString("name"), v.getInt("loyalty"))
                    : t("feudal.village_row", v.getString("name"), v.getInt("loyalty"), deltaStr);
            vList.add(row, color, id.equals(screen.selectedFeudalVillage), () -> {
                screen.selectedFeudalVillage = id;
                screen.rebuild();
            });
        }
        int dy = y + 13 + listH;
        if (selVillage != null) {
            int pTier = selVillage.getInt("prosperityTier");
            String tierLabel = pTier == 2 ? "Prosperous" : pTier == 1 ? "Stable" : "Normal";
            long upkeep = selVillage.getLong("upkeep");
            long raidCd = selVillage.getLong("raidCooldownLeft");
            screen.line(x, dy, t("feudal.village_detail", selVillage.getInt("authorityPct"),
                    selVillage.getInt("integrationPct"), selVillage.getString("seatName"),
                    selVillage.getInt("distance")), lw, TEXT);
            dy += 11;
            Component line2;
            if (raidCd > 0L) {
                line2 = tf("feudal.prosperity_cd", "%s | -%sd/d | Raid cd %sd", tierLabel, upkeep, raidCd);
            } else if (selVillage.getBoolean("taxRelief")) {
                line2 = t("feudal.relief_active", selVillage.getLong("taxReliefUntil"),
                        selVillage.getInt("taxReliefBonus"));
            } else {
                line2 = tf("feudal.prosperity_line", "%s | -%sd/d | +%s / -%s",
                        tierLabel, upkeep,
                        selVillage.getInt("roadBonus") + selVillage.getInt("peaceBonus"),
                        selVillage.getInt("distPenalty") + selVillage.getInt("cultPenalty"));
            }
            screen.line(x, dy, line2, lw,
                    raidCd > 0L ? BAD : selVillage.getBoolean("taxRelief") ? GOOD : MUTED);
            UUID vId = selVillage.getUUID("id");
            boolean canRelief = selVillage.getBoolean("canGrantRelief");
            screen.button(x, screen.bottom() - 18, lw, t("feudal.tax_relief"),
                    b -> screen.send(KingdomActionPayload.of("FEUDAL_TAX_RELIEF", vId)),
                    canRelief, canDecide ? t("feudal.hint_capital_or_relief") : t("feudal.ruler_only"));
        }

        // Right: Found Vassal Kingdom from selected village
        int ry = y;
        screen.text(rx, ry, tf("feudal.found_vassal_title", "Found Vassal Kingdom"), TITLE, rw);
        ry += 12;
        boolean hasSuz = feudal.contains("suzerain", Tag.TAG_COMPOUND);
        int minLevel = feudal.getInt("minSeatLevel");
        int maxVassals = feudal.getInt("maxVassals");
        int curVassals = feudal.getInt("vassalCount");
        if (hasSuz) {
            ry = screen.wrapped(rx, ry,
                    tf("feudal.vassal_depth_blocked", "A vassal kingdom cannot found vassals of its own."),
                    rw, BAD, 3);
        } else if (selVillage != null) {
            ry = screen.line(rx, ry,
                    tf("feudal.selected_village_lvl", "Selected: %s (Lvl %s)",
                            selVillage.getString("name"), selVillage.getInt("level")),
                    rw, TEXT);
            ry = screen.line(rx, ry,
                    tf("feudal.vassal_slots", "Vassals: %s/%s · Min level %s", curVassals, maxVassals, minLevel),
                    rw, MUTED);
            if (selVillage.getBoolean("capital")) {
                ry = screen.wrapped(rx, ry,
                        tf("feudal.cannot_vassal_capital", "The kingdom capital cannot become a vassal."),
                        rw, MUTED, 2);
            } else if (selVillage.getInt("level") < minLevel) {
                ry = screen.wrapped(rx, ry, t("feudal.hint_seat_level", minLevel), rw, BAD, 2);
            } else {
                ry = screen.wrapped(rx, ry,
                        tf("feudal.found_vassal_desc",
                                "Grants autonomy to this village as a loyal vassal paying tribute."),
                        rw, GOOD, 2);
            }
            ry += 4;
            screen.vassalNameBox = new EditBox(screen.font(), rx, ry, rw, 16,
                    tf("feudal.vassal_name_label", "Vassal name (optional)"));
            screen.vassalNameBox.setMaxLength(64);
            screen.vassalNameBox.setValue(screen.vassalName);
            screen.vassalNameBox.setHint(tf("feudal.vassal_name_label", "Vassal name (optional)"));
            screen.widget(screen.vassalNameBox);
            ry += 20;

            UUID vId = selVillage.getUUID("id");
            boolean canCreate = canDecide && selVillage.getBoolean("canBeVassalCapital");
            screen.button(rx, ry, rw, tf("feudal.create_vassal", "Found vassal"), b -> {
                String name = screen.vassalNameBox == null ? "" : screen.vassalNameBox.getValue().strip();
                screen.vassalName = "";
                screen.send(new KingdomActionPayload("FEUDAL_VASSAL_CREATE",
                        Optional.of(vId), Optional.empty(), 0L, name));
            }, canCreate, canDecide ? t("feudal.hint_seat_level", minLevel) : t("feudal.ruler_only"));
            ry += 22;
        }
        if (ry < screen.bottom() - 14) {
            screen.wrapped(rx, ry,
                    tf("feudal.chain_rebellion_hint",
                            "Note: If a village hits 0 loyalty, all villages under 25 rebel together."),
                    rw, MUTED, Math.max(1, (screen.bottom() - ry) / 10));
        }
    }

    private static void vassalsManagementSection(KingdomScreen screen, CompoundTag feudal, int x, int y, int w) {
        boolean canDecide = feudal.getBoolean("canDecide");
        if (feudal.contains("suzerain", Tag.TAG_COMPOUND)) {
            CompoundTag suz = feudal.getCompound("suzerain");
            int ly = y;
            ly = screen.line(x, ly,
                    t("feudal.suzerain_line", suz.getString("name"), suz.getInt("tributePercent")), w, TITLE);
            int delta = suz.getInt("loyaltyDelta");
            String dStr = delta >= 0 ? "+" + delta : Integer.toString(delta);
            int loyalty = suz.getInt("loyalty");
            ly = screen.line(x, ly,
                    tf("feudal.vassal_loyalty_line", "Loyalty: %s/100 (%s/day)", loyalty, dStr),
                    w, loyalty < 50 ? BAD : GOOD);
            if (suz.getBoolean("tributeWithheld")) {
                ly = screen.line(x, ly,
                        tf("feudal.tribute_halted", "Tribute shipments halted (loyalty below 50)."), w, BAD);
            } else if (suz.contains("transitAmount")) {
                ly = screen.line(x, ly,
                        t("feudal.tribute_transit", coins(suz.getLong("transitAmount"))), w, MUTED);
            } else {
                ly = screen.line(x, ly,
                        tf("feudal.tribute_accrued", "Accrued tribute: %s", coins(suz.getLong("accrued"))), w, MUTED);
            }
            if (suz.getInt("rebellionPct") > 0) {
                ly = screen.line(x, ly,
                        tf("feudal.rebellion_risk", "Daily uprising risk: %s%%", suz.getInt("rebellionPct")), w, BAD);
            }
            boolean canInd = suz.getBoolean("canDeclareIndependence");
            screen.button(x, screen.bottom() - 18, w, t("feudal.declare_independence"),
                    b -> screen.send(KingdomActionPayload.of("FEUDAL_INDEPENDENCE_WAR")),
                    canInd, canDecide ? null : t("feudal.ruler_only"));
            return;
        }

        int lw = w / 2 - 3;
        int rx = x + lw + 6;
        int rw = w - lw - 6;

        var vassals = feudal.getList("vassals", Tag.TAG_COMPOUND);
        screen.text(x, y, t("feudal.vassals_title"), TITLE, lw);
        var vList = screen.list(x, y + 11, lw, Math.max(40, screen.bottom() - (y + 11)));
        CompoundTag sel = findById(vassals, "id", screen.selectedVassal);
        if (sel == null && !vassals.isEmpty()) {
            sel = vassals.getCompound(0);
            screen.selectedVassal = sel.getUUID("id");
        }
        if (vassals.isEmpty()) {
            vList.addWrapped(screen.font(), t("feudal.no_bonds"), MUTED);
            screen.wrapped(rx, y + 11,
                    tf("feudal.no_vassals_hint",
                            "Found a vassal from a level %s+ village in Villages & Loyalty, or offer vassalage in Diplomacy.",
                            feudal.getInt("minSeatLevel")),
                    rw, MUTED, 4);
            return;
        }
        for (Tag raw : vassals) {
            CompoundTag v = (CompoundTag) raw;
            UUID vId = v.getUUID("id");
            boolean withheld = v.getBoolean("tributeWithheld");
            int loy = v.getInt("loyalty");
            int color = loy < 25 ? BAD : withheld ? 0xFF995500 : GOOD;
            Component label = withheld
                    ? tf("feudal.vassal_row_withheld", "%s · %s/100 · %s%% (halted)",
                            v.getString("name"), loy, v.getInt("tributePercent"))
                    : tf("feudal.vassal_row_full", "%s · %s/100 · %s%%",
                            v.getString("name"), loy, v.getInt("tributePercent"));
            vList.add(label, color, vId.equals(screen.selectedVassal), () -> {
                screen.selectedVassal = vId;
                screen.confirmVassalRelease = false;
                screen.rebuild();
            });
        }

        if (sel == null)
            return;
        UUID vassalId = sel.getUUID("id");
        int loy = sel.getInt("loyalty");
        int delta = sel.getInt("loyaltyDelta");
        String dStr = delta >= 0 ? "+" + delta : Integer.toString(delta);
        int pct = sel.getInt("tributePercent");
        boolean withheld = sel.getBoolean("tributeWithheld");
        int ry = y;
        ry = screen.line(rx, ry, Component.literal(sel.getString("name")), rw, TITLE);
        ry = screen.line(rx, ry,
                tf("feudal.vassal_loyalty_line", "Loyalty: %s/100 (%s/day)", loy, dStr),
                rw, loy < 25 ? BAD : withheld ? 0xFF995500 : GOOD);
        if (withheld) {
            ry = screen.line(rx, ry,
                    tf("feudal.vassal_disobedient", "Disobedient (<50): halts tribute & defense"), rw, BAD);
        }
        if (sel.getInt("rebellionPct") > 0) {
            ry = screen.line(rx, ry,
                    tf("feudal.rebellion_risk", "Daily uprising risk: %s%%", sel.getInt("rebellionPct")), rw, BAD);
        } else {
            int pwr = sel.getInt("powerBalanceDelta");
            String pwrStr = pwr >= 0 ? "+" + pwr : Integer.toString(pwr);
            ry = screen.line(rx, ry,
                    tf("feudal.vassal_factors", "Road: %s · Culture: %s · Power: %s",
                            sel.getBoolean("roadConnected") ? "Yes" : "No",
                            sel.getBoolean("sameCulture") ? "Same" : "Diff", pwrStr),
                    rw, MUTED);
        }
        ry += 3;

        // Tribute controls: label + [0%] [-5%] [+5%]
        int btnW = 36;
        int labelW = rw - btnW * 3 - 6;
        screen.text(rx, ry + 4, tf("feudal.tribute_rate_label", "Tribute: %s%%", pct), TEXT, labelW);
        int bx = rx + labelW;
        screen.button(bx, ry, btnW, Component.literal("0%"),
                b -> screen.send(new KingdomActionPayload("FEUDAL_VASSAL_TRIBUTE",
                        Optional.of(vassalId), Optional.empty(), 0L, "")),
                canDecide && pct != 0, canDecide ? null : t("feudal.ruler_only"));
        screen.button(bx + btnW + 2, ry, btnW, Component.literal("-5%"),
                b -> screen.send(new KingdomActionPayload("FEUDAL_VASSAL_TRIBUTE",
                        Optional.of(vassalId), Optional.empty(), Math.max(0, pct - 5), "")),
                canDecide && pct > 0, canDecide ? null : t("feudal.ruler_only"));
        screen.button(bx + 2 * (btnW + 2), ry, btnW, Component.literal("+5%"),
                b -> screen.send(new KingdomActionPayload("FEUDAL_VASSAL_TRIBUTE",
                        Optional.of(vassalId), Optional.empty(), Math.min(50, pct + 5), "")),
                canDecide && pct < 50, canDecide ? null : t("feudal.ruler_only"));
        ry += 20;

        // Transfer member village (+15 loyalty)
        ListTag transferable = feudal.getList("transferableVillages", Tag.TAG_COMPOUND);
        if (!transferable.isEmpty()) {
            CompoundTag tv = findById(transferable, "id", screen.selectedTransferVillage);
            if (tv == null) {
                tv = transferable.getCompound(0);
                screen.selectedTransferVillage = tv.getUUID("id");
            }
            UUID tvId = tv.getUUID("id");
            int tvIdx = indexOfId(transferable, "id", tvId);
            UUID nextTv = transferable.getCompound((tvIdx + 1) % transferable.size()).getUUID("id");
            screen.button(rx, ry, rw,
                    tf("feudal.transfer_pick", "Village: %s", tv.getString("name")), b -> {
                        screen.selectedTransferVillage = nextTv;
                        screen.rebuild();
                    }, transferable.size() > 1, null);
            ry += 18;
            screen.button(rx, ry, rw,
                    tf("feudal.transfer_village", "Transfer village (+15 loyalty)"),
                    b -> screen.send(KingdomActionPayload.of("FEUDAL_VASSAL_TRANSFER", vassalId, tvId)),
                    canDecide, canDecide ? null : t("feudal.ruler_only"));
        } else {
            screen.line(rx, ry,
                    tf("feudal.no_transferable", "No eligible non-capital villages to transfer."), rw, MUTED);
        }

        // Release vassal (2-click confirm)
        screen.button(rx, screen.bottom() - 18, rw,
                t(screen.confirmVassalRelease ? "feudal.confirm_release" : "feudal.release_vassal"), b -> {
                    if (screen.confirmVassalRelease) {
                        screen.confirmVassalRelease = false;
                        screen.selectedVassal = null;
                        screen.send(KingdomActionPayload.of("FEUDAL_VASSAL_RELEASE", vassalId));
                    } else {
                        screen.confirmVassalRelease = true;
                        screen.rebuild();
                    }
                }, canDecide, canDecide ? null : t("feudal.ruler_only"));
    }

    // ---------------------------------------------------------------- Diplomacy -> Realms & Pacts pane

    static void diplomacyAgreementsPane(KingdomScreen screen, CompoundTag feudal, CompoundTag selectedRealm,
            int rx, int ry, int rw) {
        boolean feudalOn = feudal.getBoolean("enabled");
        boolean canDecide = feudal.getBoolean("canDecide");
        boolean hasSuz = feudal.contains("suzerain", Tag.TAG_COMPOUND);
        UUID focus = screen.view.getUUID("focus");

        if (selectedRealm != null && !selectedRealm.getUUID("id").equals(focus)) {
            UUID targetId = selectedRealm.getUUID("id");
            boolean atWarWithTarget = selectedRealm.contains("war");
            boolean isAlly = selectedRealm.contains("pactUntil");
            boolean isVassal = selectedRealm.getBoolean("ourVassal");
            boolean isSuz = selectedRealm.getBoolean("ourSuzerain");
            boolean ruler = screen.view.getBoolean("isRuler");
            CompoundTag rights = screen.view.getCompound("rights");
            String relStr = selectedRealm.contains("relation")
                    ? Integer.toString(selectedRealm.getInt("relation")) : "?";
            ry = screen.line(rx, ry, t("feudal.target_realm", selectedRealm.getString("name"), relStr), rw, TITLE);
            int halfBtn = (rw - 2) / 2;
            if (atWarWithTarget) {
                CompoundTag warTag = findById(screen.view.getList("wars", Tag.TAG_COMPOUND), "opponentId", targetId);
                if (warTag != null && ruler) {
                    boolean attacking = warTag.getBoolean("attacking");
                    boolean peaceOffered = warTag.getBoolean("peaceOffered");
                    UUID warId = warTag.getUUID("id");
                    screen.button(rx, ry, halfBtn,
                            t(attacking ? "make_peace" : peaceOffered ? "peace_offered" : "offer_peace"),
                            b -> screen.send(KingdomActionPayload.of("PEACE", targetId)),
                            rights.contains("decideOk") && (attacking || !peaceOffered),
                            KingdomCoreTabs.denied(screen, rights, "decide"));
                    screen.button(rx + halfBtn + 2, ry, rw - halfBtn - 2, t("open_peace_table"), b -> {
                        screen.selectedPeaceWar = warId;
                        screen.diplomacySection = 2;
                        screen.rebuild();
                    }, feudalOn, null);
                    ry += 20;
                }
            } else {
                int defaultPct = feudal.getInt("defaultTributePercent");
                if (feudalOn) {
                    if (isAlly) {
                        screen.button(rx, ry, halfBtn,
                                t(screen.confirmPactBreak ? "feudal.confirm_break_pact" : "feudal.break_pact"), b -> {
                                    if (screen.confirmPactBreak) {
                                        screen.confirmPactBreak = false;
                                        screen.send(KingdomActionPayload.of("FEUDAL_PACT_BREAK", targetId));
                                    } else {
                                        screen.confirmPactBreak = true;
                                        screen.rebuild();
                                    }
                                }, canDecide, canDecide ? null : t("feudal.ruler_only"));
                    } else {
                        screen.button(rx, ry, halfBtn, t("feudal.propose_pact"),
                                b -> screen.send(KingdomActionPayload.of("FEUDAL_PACT_PROPOSE", targetId)),
                                canDecide && !hasSuz && !isVassal && !isSuz,
                                canDecide ? null : t("feudal.ruler_only"));
                    }
                    screen.button(rx + halfBtn + 2, ry, rw - halfBtn - 2, t("feudal.offer_vassal"),
                            b -> screen.send(KingdomActionPayload.of(
                                    "FEUDAL_OFFER_VASSALAGE", targetId, null, defaultPct)),
                            canDecide && !hasSuz && !isVassal && !isSuz,
                            canDecide ? null : t("feudal.ruler_only"));
                    ry += 18;
                    screen.button(rx, ry, halfBtn, t("feudal.request_protection"),
                            b -> screen.send(KingdomActionPayload.of(
                                    "FEUDAL_REQUEST_PROTECTION", targetId, null, defaultPct)),
                            canDecide && !hasSuz && !isVassal && !isSuz
                                    && screen.view.getList("wars", Tag.TAG_COMPOUND).isEmpty(),
                            canDecide ? null : t("feudal.ruler_only"));
                }
                Component blocked = KingdomCoreTabs.warBlockReason(selectedRealm);
                int warBtnX = feudalOn ? rx + halfBtn + 2 : rx;
                int warBtnW = feudalOn ? rw - halfBtn - 2 : rw;
                if (ruler) {
                    screen.button(warBtnX, ry, warBtnW, t("declare_war"),
                            b -> screen.send(KingdomActionPayload.of("DECLARE_WAR", targetId)),
                            rights.contains("decideOk") && blocked == null,
                            blocked != null ? blocked : KingdomCoreTabs.denied(screen, rights, "decide"));
                } else {
                    screen.button(warBtnX, ry, warBtnW, t("request_war"),
                            b -> screen.send(KingdomActionPayload.of("REQUEST_WAR", targetId)),
                            rights.contains("requestOk") && blocked == null,
                            blocked != null ? blocked : KingdomCoreTabs.denied(screen, rights, "request"));
                }
                ry += 20;
            }
        }

        screen.text(rx, ry, t("feudal.bonds_title"), TITLE, rw);
        ry += 11;
        int listH = Math.max(24, screen.bottom() - ry);
        var bonds = screen.list(rx, ry, rw, listH);
        if (!feudalOn) {
            bonds.addWrapped(screen.font(), t("feudal.disabled"), MUTED);
            return;
        }
        if (hasSuz) {
            CompoundTag suz = feudal.getCompound("suzerain");
            bonds.addWrapped(screen.font(), t("feudal.suzerain_line", suz.getString("name"),
                    suz.getInt("tributePercent")), TITLE);
        }
        if (feudal.contains("reparation", Tag.TAG_COMPOUND)) {
            CompoundTag rep = feudal.getCompound("reparation");
            bonds.addWrapped(screen.font(), t("feudal.reparation_line", coins(rep.getLong("remaining")),
                    rep.getString("beneficiaryName")), BAD);
        }
        for (Tag raw : feudal.getList("vassals", Tag.TAG_COMPOUND)) {
            CompoundTag v = (CompoundTag) raw;
            bonds.addWrapped(screen.font(),
                    t("feudal.vassal_row", v.getString("name"), v.getInt("tributePercent")),
                    v.getBoolean("tributeWithheld") ? BAD : GOOD);
        }
        for (Tag raw : feudal.getList("pacts", Tag.TAG_COMPOUND)) {
            CompoundTag p = (CompoundTag) raw;
            bonds.addWrapped(screen.font(),
                    t("feudal.pact_row", p.getString("allyName"), p.getLong("expiresDay")), 0xFF1F4E79);
        }
        for (Tag raw : feudal.getList("claims", Tag.TAG_COMPOUND)) {
            CompoundTag c = (CompoundTag) raw;
            bonds.addWrapped(screen.font(),
                    c.getBoolean("outgoing")
                            ? t("feudal.claim_out", c.getString("targetName"), c.getLong("expiresDay"))
                            : t("feudal.claim_in", c.getString("claimantName"), c.getLong("expiresDay")),
                    c.getBoolean("outgoing") ? 0xFF7A4B00 : BAD);
        }
        if (bonds.rows.isEmpty()) {
            bonds.addWrapped(screen.font(), t("feudal.no_bonds"), MUTED);
        }
    }

    // ---------------------------------------------------------------- Diplomacy -> Inbox & Villages

    static void diplomacyInboxSection(KingdomScreen screen, CompoundTag feudal, int x, int y, int w) {
        int lw = w / 2 - 3;
        int rx = x + lw + 6;
        int rw = w - lw - 6;
        boolean canDecide = feudal.getBoolean("canDecide");
        boolean ruler = screen.view.getBoolean("isRuler");

        // Left: Diplomatic proposals inbox
        var proposals = feudal.getList("proposals", Tag.TAG_COMPOUND);
        screen.text(x, y, t("feudal.inbox_title", proposals.size()), TITLE, lw);
        int inboxH = Math.max(40, screen.bottom() - (y + 11) - 22);
        var inbox = screen.list(x, y + 11, lw, inboxH);
        CompoundTag selProp = findById(proposals, "id", screen.selectedProposal);
        if (selProp == null && !proposals.isEmpty()) {
            selProp = proposals.getCompound(0);
            screen.selectedProposal = selProp.getUUID("id");
        }
        if (!feudal.getBoolean("enabled")) {
            inbox.addWrapped(screen.font(), t("feudal.disabled"), MUTED);
        } else if (proposals.isEmpty()) {
            inbox.addWrapped(screen.font(), t("feudal.no_proposals"), MUTED);
        } else {
            for (Tag raw : proposals) {
                CompoundTag p = (CompoundTag) raw;
                UUID pId = p.getUUID("id");
                Component kindLabel = t("feudal.proposal." + p.getString("kind"));
                inbox.add(t("feudal.proposal_row", p.getString("proposerName"), kindLabel, p.getLong("expiresDay")),
                        TEXT, pId.equals(screen.selectedProposal), () -> {
                            screen.selectedProposal = pId;
                            screen.rebuild();
                        });
            }
        }
        UUID propId = selProp == null ? null : selProp.getUUID("id");
        int halfBtn = (lw - 2) / 2;
        screen.button(x, screen.bottom() - 18, halfBtn, t("accept"), b -> {
            screen.selectedProposal = null;
            screen.send(KingdomActionPayload.of("FEUDAL_PROPOSAL_ACCEPT", propId));
        }, canDecide && propId != null, canDecide ? null : t("feudal.ruler_only"));
        screen.button(x + halfBtn + 2, screen.bottom() - 18, lw - halfBtn - 2, t("refuse"), b -> {
            screen.selectedProposal = null;
            screen.send(KingdomActionPayload.of("FEUDAL_PROPOSAL_REFUSE", propId));
        }, canDecide && propId != null, canDecide ? null : t("feudal.ruler_only"));

        // Right: Village join applications + nearby independent village
        int ry = y;
        if (ruler) {
            screen.text(rx, ry, t("applications"), TITLE, rw);
            ry += 11;
            var requests = screen.list(rx, ry, rw, 44);
            for (Tag tag : screen.view.getList("requests", Tag.TAG_COMPOUND)) {
                CompoundTag r = (CompoundTag) tag;
                UUID village = r.getUUID("village");
                requests.add(r.getBoolean("npc") ? t("application_npc", r.getString("name"))
                                                 : t("application_player", r.getString("name"), r.getString("from")),
                        TEXT, village.equals(screen.selectedRequest), () -> {
                            screen.selectedRequest = village;
                            screen.rebuild();
                        });
            }
            if (requests.rows.isEmpty())
                requests.add(t("no_applications"), MUTED, false, null);
            ry += 46;
            UUID request = screen.selectedRequest;
            int rHalf = (rw - 2) / 2;
            screen.button(rx, ry, rHalf, t("accept"),
                    b -> screen.send(KingdomActionPayload.of("ACCEPT", request)),
                    request != null, t("select_application"));
            screen.button(rx + rHalf + 2, ry, rw - rHalf - 2, t("refuse"),
                    b -> screen.send(KingdomActionPayload.of("REFUSE", request)),
                    request != null, t("select_application"));
            ry += 22;
        } else if (screen.view.contains("annexWrit", Tag.TAG_COMPOUND)) {
            CompoundTag wt = screen.view.getCompound("annexWrit");
            ry = screen.line(rx, ry,
                    Component.translatableWithFallback("millenairekingdoms.gui.annex.title", "Annexation writ"),
                    rw, TITLE);
            ry = screen.wrapped(rx, ry,
                    Component.translatableWithFallback("millenairekingdoms.gui.annex.active_line",
                            "%s -> %s (%s, %s), day %s",
                            wt.getString("kingdomName"), wt.getString("targetName"),
                            wt.getInt("targetX"), wt.getInt("targetZ"), wt.getLong("expiresDay")),
                    rw, TEXT, 2);
            int halfW = (rw - 2) / 2;
            boolean atTarget = wt.getBoolean("atTarget");
            screen.button(rx, ry, halfW,
                    Component.translatableWithFallback("millenairekingdoms.gui.annex.deliver", "Deliver writ"),
                    b -> screen.send(KingdomActionPayload.of("DELIVER_ANNEX_WRIT")),
                    atTarget,
                    atTarget ? null : Component.translatableWithFallback(
                            "millenairekingdoms.annex.error.stand_near_target",
                            "Travel within %s blocks of %s to deliver the writ.",
                            64, wt.getString("targetName")));
            screen.button(rx + halfW + 2, ry, rw - halfW - 2,
                    Component.translatableWithFallback("millenairekingdoms.gui.annex.cancel", "Cancel writ"),
                    b -> screen.send(KingdomActionPayload.of("CANCEL_ANNEX_WRIT")),
                    true, null);
            ry += 22;
        } else {
            ListTag annexTargets = screen.view.getList("annexTargets", Tag.TAG_COMPOUND);
            if (!annexTargets.isEmpty()) {
                screen.text(rx, ry,
                        Component.translatableWithFallback("millenairekingdoms.gui.annex.title", "Annexation writ"),
                        TITLE, rw);
                ry += 11;
                var annexList = screen.list(rx, ry, rw, 44);
                CompoundTag selAnnex = findById(annexTargets, "id", screen.selectedAnnexTarget);
                if (selAnnex == null) {
                    selAnnex = annexTargets.getCompound(0);
                    screen.selectedAnnexTarget = selAnnex.getUUID("id");
                }
                for (Tag raw : annexTargets) {
                    CompoundTag at = (CompoundTag) raw;
                    UUID aId = at.getUUID("id");
                    boolean ready = at.getBoolean("ready");
                    annexList.add(
                            Component.translatableWithFallback("millenairekingdoms.gui.annex.target_btn",
                                    "Village: %s (rel %s, %sm)",
                                    at.getString("name"), at.getInt("relation"), at.getInt("distance")),
                            ready ? GOOD : TEXT,
                            aId.equals(screen.selectedAnnexTarget),
                            () -> {
                                screen.selectedAnnexTarget = aId;
                                screen.rebuild();
                            });
                }
                ry += 46;
                UUID selAnnexId = selAnnex.getUUID("id");
                boolean ready = selAnnex.getBoolean("ready");
                Component hint = ready ? null : Component.translatableWithFallback(
                        selAnnex.getString("blockKey"), selAnnex.getString("blockFallback"));
                screen.button(rx, ry, rw,
                        Component.translatableWithFallback("millenairekingdoms.gui.annex.request",
                                "Request annexation writ"),
                        b -> screen.send(KingdomActionPayload.of("REQUEST_ANNEX_WRIT", selAnnexId)),
                        ready, hint);
                ry += 19;
                if (!ready && hint != null) {
                    ry = screen.wrapped(rx, ry, hint, rw, BAD, 2);
                }
                ry += 4;
            }
        }
        KingdomCoreTabs.nearbyVillage(screen, rx, ry, rw);
    }

    // ---------------------------------------------------------------- Diplomacy -> Peace Table (Multi-War)

    static void peaceTableSection(KingdomScreen screen, CompoundTag feudal, int x, int y, int w) {
        if (!feudal.getBoolean("enabled")) {
            screen.wrapped(x, y, t("feudal.disabled"), w, MUTED, 3);
            return;
        }
        ListTag tables = feudal.getList("peaceTables", Tag.TAG_COMPOUND);
        if (tables.isEmpty() && feudal.contains("peaceTable", Tag.TAG_COMPOUND)) {
            tables = new ListTag();
            tables.add(feudal.getCompound("peaceTable"));
        }
        if (tables.isEmpty()) {
            screen.wrapped(x, y, t("feudal.peace_idle"), w, MUTED, 3);
            return;
        }

        CompoundTag pt = findById(tables, "warId", screen.selectedPeaceWar);
        if (pt == null) {
            pt = tables.getCompound(0);
            screen.selectedPeaceWar = pt.getUUID("warId");
        }
        UUID warId = pt.getUUID("warId");
        int wIdx = indexOfId(tables, "warId", warId);
        int wy = y;
        if (tables.size() > 1) {
            UUID nextWar = tables.getCompound((wIdx + 1) % tables.size()).getUUID("warId");
            screen.button(x, wy, w,
                    tf("feudal.peace_war_switch", "War %s/%s: %s", wIdx + 1, tables.size(),
                            pt.getString("opponentName")),
                    b -> {
                        screen.selectedPeaceWar = nextWar;
                        screen.selectedCededVillage = null;
                        screen.rebuild();
                    }, true, null);
            wy += 19;
        }

        boolean canDecide = feudal.getBoolean("canDecide");
        UUID ourId = screen.view.getUUID("focus");
        UUID oppId = pt.getUUID("opponentId");
        String oppName = pt.getString("opponentName");

        int lw = w / 2 - 3;
        int rx = x + lw + 6;
        int rw = w - lw - 6;
        int ly = wy;

        Component header = pt.getBoolean("independenceWar")
                ? t("feudal.peace_header_ind", oppName)
                : t("feudal.peace_header", oppName);
        ly = screen.line(x, ly, header, lw, TITLE);

        int idx = Math.floorMod(screen.peaceTermIndex, PEACE_TERMS.length);
        String term = PEACE_TERMS[idx];
        screen.button(x, ly, lw, t("feudal.term_pick", t("feudal.term." + term)), b -> {
            screen.peaceTermIndex = (idx + 1) % PEACE_TERMS.length;
            screen.selectedCededVillage = null;
            screen.rebuild();
        }, true, null);
        ly += 19;

        UUID beneficiary = screen.peaceWeBenefit ? ourId : oppId;
        UUID cededVillage = null;
        long amountArg = 0L;
        boolean paramsValid = true;

        if (!"WHITE_PEACE".equals(term)) {
            Component dirLabel = screen.peaceWeBenefit
                    ? t("feudal.dir_demand", oppName)
                    : t("feudal.dir_concede", oppName);
            screen.button(x, ly, lw, dirLabel, b -> {
                screen.peaceWeBenefit = !screen.peaceWeBenefit;
                screen.selectedCededVillage = null;
                screen.rebuild();
            }, true, null);
            ly += 19;
        }

        if ("WAR_REPARATIONS".equals(term)) {
            long hintCap = screen.peaceWeBenefit
                    ? pt.getLong("theirReparationHint")
                    : pt.getLong("ourReparationHint");
            if (screen.peaceAmount.isEmpty())
                screen.peaceAmount = Long.toString(Math.min(256L, Math.max(40L, hintCap / 2L)));
            screen.peaceAmountBox = new EditBox(screen.font(), x, ly, lw, 16, t("feudal.reparations_label"));
            screen.peaceAmountBox.setFilter(s -> s.isEmpty() || s.matches("\\d{1,9}"));
            screen.peaceAmountBox.setMaxLength(9);
            screen.peaceAmountBox.setValue(screen.peaceAmount);
            screen.widget(screen.peaceAmountBox);
            ly += 19;
            long[] presets = {64L, 256L, 1024L};
            int pw = (lw - 4) / 3;
            for (int i = 0; i < presets.length; i++) {
                long preset = presets[i];
                screen.button(x + i * (pw + 2), ly, pw, Component.literal(coins(preset)), b -> {
                    screen.peaceAmount = Long.toString(preset);
                    if (screen.peaceAmountBox != null)
                        screen.peaceAmountBox.setValue(screen.peaceAmount);
                }, true, null);
            }
            ly += 19;
            ly = screen.line(x, ly, t("feudal.reparations_hint", coins(hintCap)), lw, MUTED);
            amountArg = parseLongSafe(screen.peaceAmount);
            paramsValid = amountArg > 0L;
        } else if ("CEDE_TERRITORY".equals(term)) {
            ListTag cedable = screen.peaceWeBenefit
                    ? pt.getList("theirCedableVillages", Tag.TAG_COMPOUND)
                    : pt.getList("ourCedableVillages", Tag.TAG_COMPOUND);
            CompoundTag vTag = findById(cedable, "id", screen.selectedCededVillage);
            if (vTag == null && !cedable.isEmpty()) {
                vTag = cedable.getCompound(0);
                screen.selectedCededVillage = vTag.getUUID("id");
            }
            if (vTag != null) {
                cededVillage = vTag.getUUID("id");
                int vIdx = indexOfId(cedable, "id", cededVillage);
                UUID nextV = cedable.getCompound((vIdx + 1) % cedable.size()).getUUID("id");
                screen.button(x, ly, lw, t("feudal.cede_pick", vTag.getString("name")), b -> {
                    screen.selectedCededVillage = nextV;
                    screen.rebuild();
                }, cedable.size() > 1, null);
            } else {
                paramsValid = false;
                screen.button(x, ly, lw, t("feudal.no_cedable"), b -> {}, false, null);
            }
        } else if ("FORCED_VASSALIZATION".equals(term)) {
            if (screen.peaceAmount.isEmpty())
                screen.peaceAmount = Integer.toString(feudal.getInt("defaultTributePercent"));
            screen.peaceAmountBox = new EditBox(screen.font(), x, ly, lw, 16, t("feudal.tribute_pct_label"));
            screen.peaceAmountBox.setFilter(s -> s.isEmpty() || s.matches("\\d{1,2}"));
            screen.peaceAmountBox.setMaxLength(2);
            screen.peaceAmountBox.setValue(screen.peaceAmount);
            screen.widget(screen.peaceAmountBox);
            ly += 19;
            long parsed = parseLongSafe(screen.peaceAmount);
            amountArg = parsed <= 0L ? feudal.getInt("defaultTributePercent") : Math.clamp(parsed, 0L, 50L);
            boolean eligible = screen.peaceWeBenefit
                    ? pt.getBoolean("canDemandVassal")
                    : pt.getBoolean("canSubmitAsVassal");
            paramsValid = eligible;
            screen.line(x, ly, eligible ? t("feudal.tribute_pct_hint") : t("feudal.vassal_term_blocked"),
                    lw, eligible ? MUTED : BAD);
        } else {
            screen.wrapped(x, ly, t("feudal.white_peace_desc"), lw, MUTED, 3);
        }

        final UUID fBen = "WHITE_PEACE".equals(term) ? null : beneficiary;
        final UUID fCeded = cededVillage;
        final long fStaticAmount = amountArg;
        final String payloadTerm = term + "|" + warId;
        screen.button(x, screen.bottom() - 18, lw, t("feudal.send_peace_terms"), b -> {
            long val = screen.peaceAmountBox != null ? parseLongSafe(screen.peaceAmountBox.getValue()) : fStaticAmount;
            screen.send(new KingdomActionPayload("FEUDAL_PEACE_PROPOSE",
                    Optional.ofNullable(fBen), Optional.ofNullable(fCeded), Math.max(0L, val), payloadTerm));
        }, canDecide && paramsValid, canDecide ? null : t("feudal.ruler_only"));

        // Right: Pending Treaty (+ simple peace offer accept if present for this war)
        screen.text(rx, wy, t("feudal.pending_treaty_title"), TITLE, rw);
        var pendingList = screen.list(rx, wy + 11, rw, Math.max(40, screen.bottom() - (wy + 11) - 24));
        if (pt.contains("pending", Tag.TAG_COMPOUND)) {
            CompoundTag p = pt.getCompound("pending");
            String pKind = p.getString("kind");
            pendingList.addWrapped(screen.font(), t("feudal.pending_from", p.getString("proposerName")), TITLE);
            pendingList.addWrapped(screen.font(), t("feudal.term." + pKind), TEXT);
            if ("WAR_REPARATIONS".equals(pKind)) {
                pendingList.addWrapped(screen.font(), t("feudal.pending_rep", coins(p.getLong("reparations")),
                        p.getString("beneficiaryName")), TEXT);
            } else if ("CEDE_TERRITORY".equals(pKind)) {
                pendingList.addWrapped(screen.font(), t("feudal.pending_cede", p.getString("cededVillageName"),
                        p.getString("beneficiaryName")), TEXT);
            } else if ("FORCED_VASSALIZATION".equals(pKind)) {
                pendingList.addWrapped(screen.font(), t("feudal.pending_vassal", p.getString("beneficiaryName"),
                        p.getInt("tributePercent")), TEXT);
            }
            boolean fromOpp = p.getBoolean("fromOpponent");
            if (fromOpp) {
                int halfBtn = (rw - 2) / 2;
                screen.button(rx, screen.bottom() - 18, halfBtn, t("feudal.accept_terms"),
                        b -> screen.send(KingdomActionPayload.of("FEUDAL_PEACE_ACCEPT", warId)),
                        canDecide, canDecide ? null : t("feudal.ruler_only"));
                screen.button(rx + halfBtn + 2, screen.bottom() - 18, rw - halfBtn - 2, t("feudal.refuse_terms"),
                        b -> screen.send(KingdomActionPayload.of("FEUDAL_PEACE_REFUSE", warId)),
                        canDecide, canDecide ? null : t("feudal.ruler_only"));
            } else {
                pendingList.addWrapped(screen.font(), t("feudal.waiting_opponent"), MUTED);
            }
        } else {
            CompoundTag warTag = findById(screen.view.getList("wars", Tag.TAG_COMPOUND), "id", warId);
            if (warTag != null && warTag.getBoolean("peaceOffered")) {
                pendingList.addWrapped(screen.font(), t("peace_was_offered", warTag.getString("defender")), GOOD);
                if (canDecide && warTag.getBoolean("attacking")) {
                    screen.button(rx, screen.bottom() - 18, rw, t("accept_peace"),
                            b -> screen.send(KingdomActionPayload.of("PEACE", oppId)),
                            true, null);
                }
            } else {
                pendingList.addWrapped(screen.font(), t("feudal.no_pending_treaty"), MUTED);
            }
        }
    }

    static CompoundTag findById(ListTag list, String field, UUID id) {
        if (id == null)
            return null;
        for (Tag raw : list) {
            CompoundTag t = (CompoundTag) raw;
            if (t.hasUUID(field) && id.equals(t.getUUID(field)))
                return t;
        }
        return null;
    }

    static int indexOfId(ListTag list, String field, UUID id) {
        for (int i = 0; i < list.size(); i++) {
            CompoundTag t = list.getCompound(i);
            if (t.hasUUID(field) && id.equals(t.getUUID(field)))
                return i;
        }
        return 0;
    }

    private static long parseLongSafe(String raw) {
        if (raw == null || raw.isBlank())
            return 0L;
        try {
            return Long.parseLong(raw.strip());
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }
}
