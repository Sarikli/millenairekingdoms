package com.millenairekingdoms.client;

import static com.millenairekingdoms.client.KingdomScreen.BAD;
import static com.millenairekingdoms.client.KingdomScreen.GOOD;
import static com.millenairekingdoms.client.KingdomScreen.MUTED;
import static com.millenairekingdoms.client.KingdomScreen.TEXT;
import static com.millenairekingdoms.client.KingdomScreen.TITLE;
import static com.millenairekingdoms.client.KingdomScreen.coins;
import static com.millenairekingdoms.client.KingdomScreen.t;

import com.millenairekingdoms.network.KingdomActionPayload;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;

/**
 * Feudalism and Diplomacy sub-page layouts (Loyalty & Fiefs, Vassals & Pacts, Peace Table)
 * for {@link KingdomScreen}. All mutations send requests to the server and never trust client state.
 */
final class KingdomFeudalTabs {
    private static final String[] PEACE_TERMS = {
            "WHITE_PEACE", "WAR_REPARATIONS", "CEDE_TERRITORY", "FORCED_VASSALIZATION"
    };

    private KingdomFeudalTabs() {}

    static void feudalTab(KingdomScreen screen) {
        int x = screen.x0(), y = screen.y0(), w = screen.contentWidth();
        CompoundTag feudal = screen.view.getCompound("feudal");
        if (!feudal.getBoolean("enabled")) {
            screen.wrapped(x, y, t("feudal.disabled"), w, MUTED, 4);
            return;
        }
        int inboxCount = feudal.getList("proposals", Tag.TAG_COMPOUND).size();
        boolean pendingFromOpp = feudal.contains("peaceTable", Tag.TAG_COMPOUND)
                && feudal.getCompound("peaceTable").contains("pending", Tag.TAG_COMPOUND)
                && feudal.getCompound("peaceTable").getCompound("pending").getBoolean("fromOpponent");

        int third = (w - 8) / 3;
        Component s0 = t("feudal.section_loyalty");
        Component s1 = inboxCount > 0 ? t("feudal.section_vassals").append(" (!)") : t("feudal.section_vassals");
        Component s2 = pendingFromOpp ? t("feudal.section_peace").append(" (!)") : t("feudal.section_peace");
        screen.button(x, y, third, s0, b -> {
            screen.feudalSection = 0;
            clearConfirms(screen);
            screen.rebuild();
        }, screen.feudalSection != 0, null);
        screen.button(x + third + 4, y, third, s1, b -> {
            screen.feudalSection = 1;
            clearConfirms(screen);
            screen.rebuild();
        }, screen.feudalSection != 1, null);
        screen.button(x + 2 * (third + 4), y, w - 2 * (third + 4), s2, b -> {
            screen.feudalSection = 2;
            clearConfirms(screen);
            screen.rebuild();
        }, screen.feudalSection != 2, null);

        int sy = y + 20;
        switch (screen.feudalSection) {
            case 1 -> vassalsAndPactsSection(screen, feudal, x, sy, w);
            case 2 -> peaceTableSection(screen, feudal, x, sy, w);
            default -> loyaltyAndFiefsSection(screen, feudal, x, sy, w);
        }
    }

    private static void clearConfirms(KingdomScreen screen) {
        screen.confirmFiefRevoke = false;
        screen.confirmVassalRelease = false;
        screen.confirmPactBreak = false;
    }

    // ---------------------------------------------------------------- section 0: Loyalty & Fiefs

    private static void loyaltyAndFiefsSection(KingdomScreen screen, CompoundTag feudal, int x, int y, int w) {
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
            screen.line(x, dy, t("feudal.village_detail", selVillage.getInt("authorityPct"),
                    selVillage.getInt("integrationPct"), selVillage.getString("seatName"),
                    selVillage.getInt("distance")), lw, TEXT);
            dy += 11;
            Component line2;
            if (selVillage.getBoolean("taxRelief")) {
                line2 = t("feudal.relief_active", selVillage.getLong("taxReliefUntil"),
                        selVillage.getInt("taxReliefBonus"));
            } else {
                line2 = t("feudal.factors", selVillage.getInt("roadBonus") + selVillage.getInt("peaceBonus"),
                        selVillage.getInt("distPenalty") + selVillage.getInt("cultPenalty"));
            }
            screen.line(x, dy, line2, lw, selVillage.getBoolean("taxRelief") ? GOOD : MUTED);
            UUID vId = selVillage.getUUID("id");
            int btnY = screen.bottom() - 18;
            int halfBtn = (lw - 2) / 2;
            boolean canRelief = selVillage.getBoolean("canGrantRelief");
            screen.button(x, btnY, halfBtn, t("feudal.tax_relief"),
                    b -> screen.send(KingdomActionPayload.of("FEUDAL_TAX_RELIEF", vId)),
                    canRelief, canDecide ? t("feudal.hint_capital_or_relief") : t("feudal.ruler_only"));
            boolean canSeat = canDecide && selVillage.getBoolean("canBeSeat");
            screen.button(x + halfBtn + 2, btnY, lw - halfBtn - 2, t("feudal.found_fief"),
                    b -> screen.send(KingdomActionPayload.of("FEUDAL_FIEF_CREATE", vId)),
                    canSeat, canDecide ? t("feudal.hint_seat_level", feudal.getInt("minSeatLevel"))
                            : t("feudal.ruler_only"));
        }

        // Right: Regional Fiefs
        var fiefs = feudal.getList("fiefs", Tag.TAG_COMPOUND);
        screen.text(rx, y, t("feudal.fiefs_title", fiefs.size()), TITLE, rw);
        CompoundTag selFief = findById(fiefs, "id", screen.selectedFief);
        if (selFief == null && !fiefs.isEmpty()) {
            selFief = fiefs.getCompound(0);
            screen.selectedFief = selFief.getUUID("id");
            screen.selectedAttachedMember = null;
            screen.selectedAttachCandidate = null;
        }
        int fListH = Math.max(40, screen.bottom() - (y + 11) - 62);
        var fList = screen.list(rx, y + 11, rw, fListH);
        if (fiefs.isEmpty()) {
            fList.addWrapped(screen.font(), t("feudal.no_fiefs"), MUTED);
        } else {
            for (Tag raw : fiefs) {
                CompoundTag f = (CompoundTag) raw;
                UUID fId = f.getUUID("id");
                fList.add(t("feudal.fief_row", f.getString("name"), f.getInt("seatLoyalty"),
                        coins(f.getLong("localOwed"))), TITLE,
                        fId.equals(screen.selectedFief) && screen.selectedAttachedMember == null, () -> {
                            screen.selectedFief = fId;
                            screen.selectedAttachedMember = null;
                            screen.selectedAttachCandidate = null;
                            screen.confirmFiefRevoke = false;
                            screen.rebuild();
                        });
                for (Tag aRaw : f.getList("attached", Tag.TAG_COMPOUND)) {
                    CompoundTag a = (CompoundTag) aRaw;
                    UUID aId = a.getUUID("id");
                    fList.add(t("feudal.fief_member_row", a.getString("name"), a.getInt("loyalty"),
                            a.getInt("distance")), TEXT,
                            fId.equals(screen.selectedFief) && aId.equals(screen.selectedAttachedMember), () -> {
                                screen.selectedFief = fId;
                                screen.selectedAttachedMember = aId;
                                screen.confirmFiefRevoke = false;
                                screen.rebuild();
                            });
                }
            }
        }
        if (selFief != null) {
            UUID fId = selFief.getUUID("id");
            int fy = y + 14 + fListH;
            var attachable = selFief.getList("attachable", Tag.TAG_COMPOUND);
            CompoundTag cand = findById(attachable, "id", screen.selectedAttachCandidate);
            if (cand == null && !attachable.isEmpty()) {
                cand = attachable.getCompound(0);
                screen.selectedAttachCandidate = cand.getUUID("id");
            }
            if (cand != null) {
                int idx = indexOfId(attachable, "id", cand.getUUID("id"));
                UUID nextCand = attachable.getCompound((idx + 1) % attachable.size()).getUUID("id");
                screen.button(rx, fy, rw, t("feudal.attach_pick", cand.getString("name"), cand.getInt("distance")),
                        b -> {
                            screen.selectedAttachCandidate = nextCand;
                            screen.rebuild();
                        }, attachable.size() > 1, null);
            } else {
                screen.button(rx, fy, rw, t("feudal.no_attachable"), b -> {}, false,
                        t("feudal.hint_attach_dist", feudal.getInt("maxAttachDistance")));
            }
            fy += 18;
            int halfBtn = (rw - 2) / 2;
            UUID attId = cand == null ? null : cand.getUUID("id");
            screen.button(rx, fy, halfBtn, t("feudal.attach"),
                    b -> screen.send(KingdomActionPayload.of("FEUDAL_FIEF_ATTACH", fId, attId)),
                    canDecide && attId != null, canDecide ? null : t("feudal.ruler_only"));
            UUID detId = screen.selectedAttachedMember;
            screen.button(rx + halfBtn + 2, fy, rw - halfBtn - 2, t("feudal.detach"),
                    b -> {
                        screen.selectedAttachedMember = null;
                        screen.send(KingdomActionPayload.of("FEUDAL_FIEF_DETACH", fId, detId));
                    }, canDecide && detId != null, canDecide ? null : t("feudal.ruler_only"));
            screen.button(rx, screen.bottom() - 18, rw,
                    t(screen.confirmFiefRevoke ? "feudal.confirm_revoke_fief" : "feudal.revoke_fief"), b -> {
                        if (screen.confirmFiefRevoke) {
                            screen.confirmFiefRevoke = false;
                            screen.selectedFief = null;
                            screen.selectedAttachedMember = null;
                            screen.send(KingdomActionPayload.of("FEUDAL_FIEF_REVOKE", fId));
                        } else {
                            screen.confirmFiefRevoke = true;
                            screen.rebuild();
                        }
                    }, canDecide, canDecide ? null : t("feudal.ruler_only"));
        }
    }

    // ---------------------------------------------------------------- section 1: Vassals & Pacts

    private static void vassalsAndPactsSection(KingdomScreen screen, CompoundTag feudal, int x, int y, int w) {
        int lw = w / 2 - 3;
        int rx = x + lw + 6;
        int rw = w - lw - 6;
        boolean canDecide = feudal.getBoolean("canDecide");

        // Left: Feudal Bonds & Claims
        screen.text(x, y, t("feudal.bonds_title"), TITLE, lw);
        int bondH = Math.max(48, screen.bottom() - (y + 11) - 24);
        var bonds = screen.list(x, y + 11, lw, bondH);
        boolean hasSuz = feudal.contains("suzerain", Tag.TAG_COMPOUND);
        if (hasSuz) {
            CompoundTag suz = feudal.getCompound("suzerain");
            bonds.addWrapped(screen.font(), t("feudal.suzerain_line", suz.getString("name"),
                    suz.getInt("tributePercent")), TITLE);
            if (suz.contains("transitAmount")) {
                bonds.addWrapped(screen.font(), t("feudal.tribute_transit", coins(suz.getLong("transitAmount"))),
                        MUTED);
            }
        }
        if (feudal.contains("reparation", Tag.TAG_COMPOUND)) {
            CompoundTag rep = feudal.getCompound("reparation");
            bonds.addWrapped(screen.font(), t("feudal.reparation_line", coins(rep.getLong("remaining")),
                    rep.getString("beneficiaryName")), BAD);
        }
        var vassals = feudal.getList("vassals", Tag.TAG_COMPOUND);
        for (Tag raw : vassals) {
            CompoundTag v = (CompoundTag) raw;
            UUID vId = v.getUUID("id");
            boolean sel = "VASSAL".equals(screen.selectedRelationKind) && vId.equals(screen.selectedRelationTarget);
            bonds.add(t("feudal.vassal_row", v.getString("name"), v.getInt("tributePercent")), GOOD, sel, () -> {
                screen.selectedRelationKind = "VASSAL";
                screen.selectedRelationTarget = vId;
                screen.confirmVassalRelease = false;
                screen.confirmPactBreak = false;
                screen.rebuild();
            });
        }
        var pacts = feudal.getList("pacts", Tag.TAG_COMPOUND);
        for (Tag raw : pacts) {
            CompoundTag p = (CompoundTag) raw;
            UUID aId = p.getUUID("allyId");
            boolean sel = "PACT".equals(screen.selectedRelationKind) && aId.equals(screen.selectedRelationTarget);
            bonds.add(t("feudal.pact_row", p.getString("allyName"), p.getLong("expiresDay")), 0xFF1F4E79, sel, () -> {
                screen.selectedRelationKind = "PACT";
                screen.selectedRelationTarget = aId;
                screen.confirmVassalRelease = false;
                screen.confirmPactBreak = false;
                screen.rebuild();
            });
        }
        var claims = feudal.getList("claims", Tag.TAG_COMPOUND);
        for (Tag raw : claims) {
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

        int btnY = screen.bottom() - 18;
        if (hasSuz) {
            boolean canInd = feudal.getCompound("suzerain").getBoolean("canDeclareIndependence");
            screen.button(x, btnY, lw, t("feudal.declare_independence"),
                    b -> screen.send(KingdomActionPayload.of("FEUDAL_INDEPENDENCE_WAR")),
                    canInd, canDecide ? null : t("feudal.ruler_only"));
        } else {
            int halfBtn = (lw - 2) / 2;
            boolean vasSel = "VASSAL".equals(screen.selectedRelationKind) && screen.selectedRelationTarget != null;
            boolean pactSel = "PACT".equals(screen.selectedRelationKind) && screen.selectedRelationTarget != null;
            UUID relTarget = screen.selectedRelationTarget;
            screen.button(x, btnY, halfBtn,
                    t(screen.confirmVassalRelease ? "feudal.confirm_release" : "feudal.release_vassal"), b -> {
                        if (screen.confirmVassalRelease) {
                            screen.confirmVassalRelease = false;
                            screen.selectedRelationKind = "";
                            screen.selectedRelationTarget = null;
                            screen.send(KingdomActionPayload.of("FEUDAL_VASSAL_RELEASE", relTarget));
                        } else {
                            screen.confirmVassalRelease = true;
                            screen.rebuild();
                        }
                    }, canDecide && vasSel, canDecide ? null : t("feudal.ruler_only"));
            screen.button(x + halfBtn + 2, btnY, lw - halfBtn - 2,
                    t(screen.confirmPactBreak ? "feudal.confirm_break_pact" : "feudal.break_pact"), b -> {
                        if (screen.confirmPactBreak) {
                            screen.confirmPactBreak = false;
                            screen.selectedRelationKind = "";
                            screen.selectedRelationTarget = null;
                            screen.send(KingdomActionPayload.of("FEUDAL_PACT_BREAK", relTarget));
                        } else {
                            screen.confirmPactBreak = true;
                            screen.rebuild();
                        }
                    }, canDecide && pactSel, canDecide ? null : t("feudal.ruler_only"));
        }

        // Right: Proposals & Diplomatic Inbox
        UUID focus = screen.view.getUUID("focus");
        List<CompoundTag> others = new ArrayList<>();
        for (Tag raw : screen.view.getList("kingdoms", Tag.TAG_COMPOUND)) {
            CompoundTag k = (CompoundTag) raw;
            if (!k.getUUID("id").equals(focus) && k.getBoolean("active"))
                others.add(k);
        }
        int ry = y;
        UUID targetId = null;
        if (!others.isEmpty()) {
            int idx = 0;
            for (int i = 0; i < others.size(); i++) {
                if (others.get(i).getUUID("id").equals(screen.enemyKingdom)) {
                    idx = i;
                    break;
                }
            }
            CompoundTag target = others.get(idx);
            targetId = target.getUUID("id");
            screen.enemyKingdom = targetId;
            int nextIdx = (idx + 1) % others.size();
            String relStr = target.contains("relation") ? Integer.toString(target.getInt("relation")) : "?";
            screen.button(rx, ry, rw, t("feudal.target_realm", target.getString("name"), relStr), b -> {
                screen.enemyKingdom = others.get(nextIdx).getUUID("id");
                screen.rebuild();
            }, others.size() > 1, null);
        } else {
            screen.button(rx, ry, rw, t("feudal.no_realms"), b -> {}, false, null);
        }
        ry += 19;
        int halfBtn = (rw - 2) / 2;
        UUID chosen = targetId;
        int defaultPct = feudal.getInt("defaultTributePercent");
        screen.button(rx, ry, halfBtn, t("feudal.propose_pact"),
                b -> screen.send(KingdomActionPayload.of("FEUDAL_PACT_PROPOSE", chosen)),
                canDecide && chosen != null && !hasSuz, canDecide ? null : t("feudal.ruler_only"));
        screen.button(rx + halfBtn + 2, ry, rw - halfBtn - 2, t("feudal.offer_vassal"),
                b -> screen.send(KingdomActionPayload.of("FEUDAL_OFFER_VASSALAGE", chosen, null, defaultPct)),
                canDecide && chosen != null && !hasSuz, canDecide ? null : t("feudal.ruler_only"));
        ry += 18;
        screen.button(rx, ry, rw, t("feudal.request_protection"),
                b -> screen.send(KingdomActionPayload.of("FEUDAL_REQUEST_PROTECTION", chosen, null, defaultPct)),
                canDecide && chosen != null && !hasSuz && !screen.view.contains("war"),
                canDecide ? null : t("feudal.ruler_only"));
        ry += 20;

        var proposals = feudal.getList("proposals", Tag.TAG_COMPOUND);
        screen.text(rx, ry, t("feudal.inbox_title", proposals.size()), TITLE, rw);
        ry += 11;
        int inboxH = Math.max(24, screen.bottom() - 21 - ry);
        var inbox = screen.list(rx, ry, rw, inboxH);
        CompoundTag selProp = findById(proposals, "id", screen.selectedProposal);
        if (selProp == null && !proposals.isEmpty()) {
            selProp = proposals.getCompound(0);
            screen.selectedProposal = selProp.getUUID("id");
        }
        if (proposals.isEmpty()) {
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
        screen.button(rx, btnY, halfBtn, t("accept"),
                b -> {
                    screen.selectedProposal = null;
                    screen.send(KingdomActionPayload.of("FEUDAL_PROPOSAL_ACCEPT", propId));
                }, canDecide && propId != null, canDecide ? null : t("feudal.ruler_only"));
        screen.button(rx + halfBtn + 2, btnY, rw - halfBtn - 2, t("refuse"),
                b -> {
                    screen.selectedProposal = null;
                    screen.send(KingdomActionPayload.of("FEUDAL_PROPOSAL_REFUSE", propId));
                }, canDecide && propId != null, canDecide ? null : t("feudal.ruler_only"));
    }

    // ---------------------------------------------------------------- section 2: Peace Table

    private static void peaceTableSection(KingdomScreen screen, CompoundTag feudal, int x, int y, int w) {
        if (!feudal.contains("peaceTable", Tag.TAG_COMPOUND)) {
            screen.wrapped(x, y, t("feudal.peace_idle"), w, MUTED, 3);
            return;
        }
        CompoundTag pt = feudal.getCompound("peaceTable");
        boolean canDecide = feudal.getBoolean("canDecide");
        UUID ourId = screen.view.getUUID("focus");
        UUID oppId = pt.getUUID("opponentId");
        String oppName = pt.getString("opponentName");

        int lw = w / 2 - 3;
        int rx = x + lw + 6;
        int rw = w - lw - 6;
        int ly = y;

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
                screen.button(x + i * (pw + 2), ly, pw, Component.literal(coins(preset)),
                        b -> {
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
            amountArg = parsed <= 0L ? feudal.getInt("defaultTributePercent") : Math.clamp(parsed, 10L, 50L);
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
        screen.button(x, screen.bottom() - 18, lw, t("feudal.send_peace_terms"), b -> {
            long val = screen.peaceAmountBox != null ? parseLongSafe(screen.peaceAmountBox.getValue()) : fStaticAmount;
            screen.send(new KingdomActionPayload("FEUDAL_PEACE_PROPOSE",
                    Optional.ofNullable(fBen), Optional.ofNullable(fCeded), Math.max(0L, val), term));
        }, canDecide && paramsValid, canDecide ? null : t("feudal.ruler_only"));

        // Right: Pending Treaty
        screen.text(rx, y, t("feudal.pending_treaty_title"), TITLE, rw);
        var pendingList = screen.list(rx, y + 11, rw, Math.max(40, screen.bottom() - (y + 11) - 24));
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
                        b -> screen.send(KingdomActionPayload.of("FEUDAL_PEACE_ACCEPT")),
                        canDecide, canDecide ? null : t("feudal.ruler_only"));
                screen.button(rx + halfBtn + 2, screen.bottom() - 18, rw - halfBtn - 2, t("feudal.refuse_terms"),
                        b -> screen.send(KingdomActionPayload.of("FEUDAL_PEACE_REFUSE")),
                        canDecide, canDecide ? null : t("feudal.ruler_only"));
            } else {
                pendingList.addWrapped(screen.font(), t("feudal.waiting_opponent"), MUTED);
            }
        } else {
            pendingList.addWrapped(screen.font(), t("feudal.no_pending_treaty"), MUTED);
        }
    }

    private static CompoundTag findById(ListTag list, String field, UUID id) {
        if (id == null)
            return null;
        for (Tag raw : list) {
            CompoundTag t = (CompoundTag) raw;
            if (t.hasUUID(field) && id.equals(t.getUUID(field)))
                return t;
        }
        return null;
    }

    private static int indexOfId(ListTag list, String field, UUID id) {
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
