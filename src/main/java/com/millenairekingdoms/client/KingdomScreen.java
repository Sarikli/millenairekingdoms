package com.millenairekingdoms.client;

import com.millenairekingdoms.network.KingdomActionPayload;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;

/**
 * The kingdom screen uses Millénaire's own parchment and the server's snapshot. It decides nothing:
 * buttons only send requests, disabled buttons only mirror what the server reported, and every answer comes back as a
 * new snapshot. Millénaire's own village and chief screens are untouched.
 */
public final class KingdomScreen extends Screen {
    private Object languageState;
    private static final ResourceLocation PARCHMENT =
            ResourceLocation.fromNamespaceAndPath("millenaire", "textures/gui/village_chief.png");
    // Millénaire's parchment palette (PanelRenderHelper).
    static final int TITLE = 0xFF2A1A00, TEXT = 0xFF333333, MUTED = 0xFF6E5B3E, GOOD = 0xFF2B6A1E, BAD = 0xFF8A1C1C,
                     LINE = 0xFFAA8866;
    enum Tab { KINGDOM, MILITARY, DIPLOMACY, ECONOMY, RULERSHIP, CONSTRUCTION, SHIPMENTS, ROADS }
    private static final List<Tab> MAIN_TABS =
            List.of(Tab.KINGDOM, Tab.MILITARY, Tab.DIPLOMACY, Tab.ECONOMY, Tab.RULERSHIP);
    private static Tab lastTab = Tab.KINGDOM;

    CompoundTag view;
    private Tab tab = lastTab;
    private UUID selectedTarget, selectedSource, selectedKingdom, selectedRequest, joinKingdom, enemyKingdom;
    private String amount = "", kingdomName = "";
    private boolean confirmAbdicate;
    boolean confirmConstructionCancel;
    String selectedConstructionPlan;
    String shipmentQuantity = "";
    UUID selectedShipmentOrder;
    boolean confirmShipmentCancel;
    UUID selectedRoadA, selectedRoadB;
    boolean confirmRoadCancel;
    private int left, top, panelWidth, panelHeight;
    private final List<Text> texts = new ArrayList<>();
    private final List<RowList> lists = new ArrayList<>();
    private EditBox amountBox, nameBox;
    EditBox shipmentQuantityBox;
    /** Scroll positions survive the rebuild after each click or snapshot. */
    private final java.util.Map<String, Integer> scrolls = new java.util.HashMap<>();
    private Tab listTab = tab;

    private record
            Text(int x, int y, Component text, int color, int width, net.minecraft.util.FormattedCharSequence visual) {}

    KingdomScreen(CompoundTag view) {
        super(Component.translatable("millenairekingdoms.gui.title"));
        this.view = view;
        if (view.hasUUID("focus")) {
            UUID focus = view.getUUID("focus");
            this.selectedKingdom = focus;
            this.joinKingdom = focus;
        }
    }

    void update(CompoundTag next) {
        if (next.hasUUID("focus")
                && (!view.hasUUID("focus") || !view.getUUID("focus").equals(next.getUUID("focus")))) {
            UUID nextFocus = next.getUUID("focus");
            selectedKingdom = nextFocus;
            joinKingdom = nextFocus;
        }
        if (amountBox != null)
            amount = amountBox.getValue();
        if (nameBox != null)
            kingdomName = nameBox.getValue();
        if (shipmentQuantityBox != null)
            shipmentQuantity = shipmentQuantityBox.getValue();
        var oldShipping = view.getCompound("shipments");
        var newShipping = next.getCompound("shipments");
        if (oldShipping.getInt("quantity") != newShipping.getInt("quantity"))
            shipmentQuantity = Integer.toString(newShipping.getInt("quantity"));
        if (!oldShipping.hasUUID("source") || !newShipping.hasUUID("source")
                || !oldShipping.getUUID("source").equals(newShipping.getUUID("source"))) {
            selectedShipmentOrder = null;
            confirmShipmentCancel = false;
        }
        var previous = view.getCompound("construction");
        var current = next.getCompound("construction");
        if (!previous.hasUUID("village") || !current.hasUUID("village")
                || !previous.getUUID("village").equals(current.getUUID("village"))) {
            selectedConstructionPlan = null;
            confirmConstructionCancel = false;
        }
        var oldOrder = previous.getCompound("order");
        var newOrder = current.getCompound("order");
        if (!oldOrder.hasUUID("id") || !newOrder.hasUUID("id")
                || !oldOrder.getUUID("id").equals(newOrder.getUUID("id")))
            confirmConstructionCancel = false;
        this.view = next;
        rebuildWidgets();
    }

    // ---------------------------------------------------------------- layout

    @Override
    protected void init() {
        languageState = net.minecraft.locale.Language.getInstance();
        for (int i = 0; i < lists.size(); i++)
            scrolls.put(listTab + ":" + i, lists.get(i).scroll);
        listTab = tab;
        texts.clear();
        lists.clear();
        amountBox = null;
        nameBox = null;
        shipmentQuantityBox = null;
        panelWidth = Math.min(420, width - 16);
        panelHeight = Math.min(250, height - 16);
        left = (width - panelWidth) / 2;
        top = (height - panelHeight) / 2;
        int tabWidth = (panelWidth - 24) / MAIN_TABS.size();
        for (int index = 0; index < MAIN_TABS.size(); index++) {
            Tab t = MAIN_TABS.get(index);
            Button b = Button.builder(Component.translatable("millenairekingdoms.gui.tab."
                                              + t.name().toLowerCase(java.util.Locale.ROOT)),
                                     x -> navigate(t))
                               .bounds(left + 12 + index * tabWidth, top + 22, tabWidth - 2, 16)
                               .build();
            b.active = t != tab;
            if (t == Tab.RULERSHIP && isRoyalPage(tab))
                b.setTooltip(Tooltip.create(t("rulership_back")));
            addRenderableWidget(b);
        }
        addRenderableWidget(
                Button.builder(Component.translatable("millenairekingdoms.gui.refresh"),
                              x -> send(KingdomActionPayload.of("REFRESH")))
                        .bounds(left + panelWidth - 72, top + panelHeight - 22, 60, 16)
                        .build());
        addRenderableWidget(
                Button.builder(Component.translatable("millenairekingdoms.history.title"),
                              x -> HistoryClient.open(this, view.hasUUID("focus") ? view.getUUID("focus") : null))
                        .bounds(left + 12, top + panelHeight - 22, 88, 16)
                        .build());
        if (!view.contains("focus")) {
            noKingdom();
            return;
        }
        switch (tab) {
            case KINGDOM -> kingdomTab();
            case MILITARY -> militaryTab();
            case DIPLOMACY -> diplomacyTab();
            case ECONOMY -> economyTab();
            case RULERSHIP -> rulershipTab();
            case CONSTRUCTION -> KingdomRoyalTabs.constructionTab(this);
            case SHIPMENTS -> KingdomRoyalTabs.shipmentTab(this);
            case ROADS -> KingdomRoyalTabs.roadsTab(this);
        }
    }

    int x0() {
        return left + 14;
    }
    int y0() {
        return top + 44;
    }
    int contentWidth() {
        return panelWidth - 28;
    }
    int bottom() {
        return top + panelHeight - 28;
    }
    private static boolean isRoyalPage(Tab page) {
        return page == Tab.CONSTRUCTION || page == Tab.SHIPMENTS || page == Tab.ROADS;
    }
    private void navigate(Tab page) {
        tab = page;
        lastTab = isRoyalPage(page) ? Tab.RULERSHIP : page;
        confirmAbdicate = false;
        confirmConstructionCancel = false;
        confirmShipmentCancel = false;
        confirmRoadCancel = false;
        rebuildWidgets();
    }
    @Override
    public void onClose() {
        if (isRoyalPage(tab))
            navigate(Tab.RULERSHIP);
        else
            super.onClose();
    }

    void chooseShipmentProduct(String id) {
        send(new KingdomActionPayload("SHIPMENT_PRODUCT", Optional.empty(), Optional.empty(), 0, id));
    }

    // ---------------------------------------------------------------- tabs

    private void noKingdom() {
        int y = y0();
        text(x0(), y, t("none"), MUTED, contentWidth());
        y += 14;
        y = nearbyVillage(x0(), y, contentWidth());
    }

    private void kingdomTab() {
        CompoundTag k = view.getCompound("kingdom");
        int x = x0(), y = y0(), half = contentWidth() / 2;
        y = line(x, y, t("capital", k.getString("capital")), half);
        y = line(x, y, t("culture", ClientText.culture(k.getString("cultureId"), k.getString("culture"))), half);
        if (k.contains("personality"))
            y = line(x, y, t("personality", t("personality." + k.getString("personality"))), half);
        if (k.getBoolean("personalityFallback"))
            y = line(x, y, t("personality_fallback"), half, MUTED);
        y = line(x, y, t("coordinates", k.getInt("x"), k.getInt("y"), k.getInt("z")), half);
        String ruler = k.getString("ruler");
        y = line(x, y, ruler.isEmpty() ? t("ruler_none") : t("ruler", ruler), half);
        y = line(x, y, t("villages", k.getList("members", Tag.TAG_COMPOUND).size()), half);
        y = line(x, y, warLine(), half);
        y = line(x, y, t("income", coins(k.getLong("income"))), half);
        if (!k.getBoolean("active"))
            y = line(x, y, t("inactive"), half, BAD);
        CompoundTag rights = view.getCompound("rights");
        y += 4;
        text(x, y, t("rights"), TITLE, half);
        y += 11;
        if (view.getBoolean("isRuler"))
            y = reason(x, y, rights, "decide", t("rights_ruler"), half);
        else
            y = wrapped(x, y, t("rights_viewer"), half, MUTED, 3);
        int lx = x + half + 6, lw = contentWidth() - half - 6;
        text(lx, y0(), t("members"), TITLE, lw);
        RowList members = list(lx, y0() + 12, lw, bottom() - 24 - (y0() + 12));
        for (Tag tag : k.getList("members", Tag.TAG_COMPOUND)) {
            CompoundTag m = (CompoundTag) tag;
            members.add(m.getBoolean("capital")
                            ? t("member_capital", m.getString("name"), m.getInt("level"))
                            : t("member", m.getString("name"), m.getInt("level"), m.getLong("income")),
                    TEXT, false, null);
        }
        kingdomSwitcher(bottom() - 18);
    }

    /** Previous / next kingdom and "my kingdom": only changes what is shown. */
    private void kingdomSwitcher(int y) {
        ListTag all = view.getList("kingdoms", Tag.TAG_COMPOUND);
        UUID focus = view.getUUID("focus");
        int index = 0;
        for (int i = 0; i < all.size(); i++)
            if (all.getCompound(i).getUUID("id").equals(focus))
                index = i;
        int finalIndex = index;
        if (all.size() > 1) {
            button(x0(), y, 20, t("prev"),
                    b -> view(all.getCompound((finalIndex - 1 + all.size()) % all.size()).getUUID("id")), true, null);
            button(x0() + 22, y, 20, t("next"),
                    b -> view(all.getCompound((finalIndex + 1) % all.size()).getUUID("id")), true, null);
        }
        if (view.hasUUID("ruled") && !view.getUUID("ruled").equals(focus))
            button(x0() + 46, y, 100, t("my_kingdom"), b -> view(view.getUUID("ruled")), true, null);
    }

    private void militaryTab() {
        int x = x0(), y = y0(), w = contentWidth();
        boolean ruler = view.getBoolean("isRuler");
        CompoundTag rights = view.getCompound("rights");
        y = line(x, y, warLine(), w);
        if (view.contains("war")) {
            CompoundTag war = view.getCompound("war");
            y = line(x, y,
                    t(war.getBoolean("capitalOpen") ? "capital_open" : "capital_closed", war.getString("defender"),
                            war.getInt("capitalHeld"), war.getInt("capitalRequired"), war.getInt("initial")),
                    w);
            y = line(x, y,
                    t("war_progress", war.getInt("capitalWins"), war.getInt("conquered"),
                            Math.max(0, view.getLong("day") - war.getLong("startDay")),
                            Math.max(0, view.getLong("day") - war.getLong("idleSince"))),
                    w);
        }
        y += 2;
        int listTop = y, listHeight = bottom() - 42 - listTop, half = w / 2;
        if (ruler) {
            text(x, listTop, t("targets"), TITLE, half);
            RowList targets = list(x, listTop + 11, half - 4, listHeight - 11);
            CompoundTag selected = null;
            for (Tag tag : view.getList("targets", Tag.TAG_COMPOUND)) {
                CompoundTag e = (CompoundTag) tag;
                UUID id = e.getUUID("id");
                boolean isSelected = id.equals(selectedTarget);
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
                    selectedTarget = id;
                    rebuildWidgets();
                });
            }
            if (targets.rows.isEmpty())
                targets.add(t("no_targets"), MUTED, false, null);
            int rx = x + half + 2, rw = w - half - 2, ry = listTop;
            if (selected != null) {
                ry = line(rx, ry, com.millenairekingdoms.localization.PublicText.of("%s", selected.getString("name")),
                        rw, TITLE);
                ry = line(rx, ry, t("target_detail", selected.getInt("defence"), selected.getInt("distance")), rw);
                if (selected.contains("required"))
                    ry = line(rx, ry, t("target_progress", selected.getInt("wins"), selected.getInt("required")), rw);
                if (selected.getLong("cooldown") > 0)
                    ry = line(rx, ry, t("cooldown", selected.getLong("cooldown")), rw, BAD);
                if (selected.contains("status"))
                    ry = wrapped(rx, ry, json(selected.getString("status")), rw, BAD, 3);
                else
                    ry = line(rx, ry, t("target_ready"), rw, GOOD);
            } else
                ry = line(rx, ry, t("select_target"), rw, MUTED);
            ry += 2;
            ry = sourceButton(rx, ry, rw);
            long quotedCost = 0L;
            if (selected != null && !rights.contains("order")) {
                CompoundTag effectiveSource = resolveEffectiveSource(selected);
                if (effectiveSource != null && effectiveSource.getInt("strength") > 0) {
                    int s = effectiveSource.getInt("strength");
                    double dist = Math.hypot((double) effectiveSource.getInt("x") - selected.getInt("x"),
                            (double) effectiveSource.getInt("z") - selected.getInt("z"));
                    int offset = view.contains("expeditionOffset") ? view.getInt("expeditionOffset")
                                                                   : com.millenairekingdoms.economy.RoyalEconomyConfig
                                                                             .DEFAULT_EXPEDITION_DISTANCE_OFFSET;
                    int divisor = view.contains("expeditionDivisor") ? view.getInt("expeditionDivisor")
                                                                     : com.millenairekingdoms.economy.RoyalEconomyConfig
                                                                               .DEFAULT_EXPEDITION_STRENGTH_DIVISOR;
                    var econSettings = new com.millenairekingdoms.economy.RoyalEconomyConfig.Settings(
                            32, 4, 1, 1, offset, divisor);
                    quotedCost = com.millenairekingdoms.economy.RoyalPrices.expedition(econSettings, s, dist);
                    int roadDiscount = view.contains("expeditionRoadDiscount")
                            ? view.getInt("expeditionRoadDiscount") : 0;
                    if (roadDiscount > 0
                            && (effectiveSource.getBoolean("roadConnected") || selected.getBoolean("roadConnected"))) {
                        quotedCost = com.millenairekingdoms.economy.RoyalPrices.roadDiscountedFee(
                                quotedCost, roadDiscount);
                    }
                    ry = wrapped(rx, ry,
                            t("expedition_quote", effectiveSource.getString("name"), s, Math.round(dist), quotedCost),
                            rw, TEXT, 2);
                    long spendable = view.contains("spendableTreasury") ? view.getLong("spendableTreasury") : -1L;
                    if (spendable < 0)
                        ry = line(rx, ry, t("expedition_treasury_unloaded"), rw, BAD);
                    else if (spendable < quotedCost)
                        ry = line(rx, ry, t("expedition_insufficient", quotedCost, spendable), rw, BAD);
                    else
                        ry = line(rx, ry, t("expedition_treasury", spendable), rw, GOOD);
                }
            }
            if (rights.contains("order")) {
                // A waiting order replaces the start button with "call off" and its status.
                CompoundTag o = rights.getCompound("order");
                button(rx, ry, rw, t("cancel_raid"),
                        b -> send(KingdomActionPayload.of("CANCEL_RAID")), !o.getBoolean("npc"), null);
                ry += 20;
                if (!o.getBoolean("npc")) {
                    boolean auto = o.getBoolean("autoResolve");
                    button(rx, ry, rw, t(auto ? "raid_mode_auto" : "raid_mode_player"),
                            b -> send(KingdomActionPayload.of("RAID_MODE", null, null, auto ? 0L : 1L)),
                            true, t("raid_mode_hint"));
                    ry += 20;
                }
                ry = wrapped(rx, ry,
                        t("order_line", o.getString("target"), o.contains("source") ? o.getString("source") : "-",
                                o.getLong("expiresIn") / 20,
                                com.millenairekingdoms.localization.PublicText.error(o.getString("waiting"))),
                        rw, MUTED, Math.max(1, (bottom() - 22 - ry) / 10));
            } else {
                final long confirmCost = quotedCost;
                long spendable = view.contains("spendableTreasury") ? view.getLong("spendableTreasury") : -1L;
                CompoundTag effectiveSource = selected == null ? null : resolveEffectiveSource(selected);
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
                button(rx, ry, rw, t("start_raid"),
                        b -> send(KingdomActionPayload.of("RAID", selectedTarget, selectedSource, confirmCost)),
                        selected != null && selected.getBoolean("ready") && sourceReady && canAfford, blockHint);
                ry += 20;
            }
        } else {
            y = line(x, y, t("ruler_only_raids"), w, MUTED);
            listTop = y;
        }
        int ly = ruler ? listTop + listHeight + 2 : listTop;
        for (Tag tag : view.getList("raids", Tag.TAG_COMPOUND)) {
            CompoundTag r = (CompoundTag) tag;
            if (ly > bottom() - 32)
                break;
            ly = line(x, ly,
                    t(r.getBoolean("ours") ? "raid_ours" : "raid_theirs", r.getString("attacker"),
                            r.getString("target"), r.getInt("wins"), r.getInt("required"), r.getLong("ticks") / 20),
                    w, r.getBoolean("ours") ? GOOD : BAD);
        }
        warControls(bottom() - 18);
    }

    private CompoundTag resolveEffectiveSource(CompoundTag target) {
        ListTag sources = view.getList("sources", Tag.TAG_COMPOUND);
        if (selectedSource != null) {
            for (int i = 0; i < sources.size(); i++) {
                CompoundTag s = sources.getCompound(i);
                if (selectedSource.equals(s.getUUID("id")))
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

    private int sourceButton(int x, int y, int w) {
        ListTag sources = view.getList("sources", Tag.TAG_COMPOUND);
        Component label = t("source_auto");
        int index = -1;
        for (int i = 0; i < sources.size(); i++)
            if (sources.getCompound(i).getUUID("id").equals(selectedSource))
                index = i;
        if (index >= 0) {
            CompoundTag s = sources.getCompound(index);
            label = t("source", s.getString("name"), s.getInt("strength"));
        } else
            selectedSource = null;
        int next = index + 1;
        button(x, y, w, label, b -> {
            selectedSource = next >= sources.size() ? null : sources.getCompound(next).getUUID("id");
            rebuildWidgets();
        }, !sources.isEmpty(), t("source_hint"));
        return y + 20;
    }

    /** Declare or request war on a chosen kingdom, and make or offer peace. */
    private void warControls(int y) {
        boolean ruler = view.getBoolean("isRuler");
        CompoundTag rights = view.getCompound("rights");
        int x = x0(), w = contentWidth();
        if (view.contains("war")) {
            if (ruler) {
                CompoundTag war = view.getCompound("war");
                boolean attacking = war.getBoolean("attacking");
                button(x, y, 150,
                        t(attacking ? "make_peace"
                                        : war.getBoolean("peaceOffered") ? "peace_offered"
                                                                         : "offer_peace"),
                        b
                        -> send(KingdomActionPayload.of("PEACE")),
                        rights.contains("decideOk") && (attacking || !war.getBoolean("peaceOffered")),
                        denied(rights, "decide"));
            }
            return;
        }
        List<CompoundTag> others = new ArrayList<>();
        for (Tag tag : view.getList("kingdoms", Tag.TAG_COMPOUND)) {
            CompoundTag k = (CompoundTag) tag;
            if (!k.getUUID("id").equals(view.getUUID("focus")) && k.getBoolean("active"))
                others.add(k);
        }
        if (others.isEmpty())
            return;
        int index = 0;
        for (int i = 0; i < others.size(); i++)
            if (others.get(i).getUUID("id").equals(enemyKingdom))
                index = i;
        CompoundTag enemy = others.get(index);
        enemyKingdom = enemy.getUUID("id");
        int next = (index + 1) % others.size();
        Component label =
                t("against", enemy.getString("name"), enemy.contains("relation") ? enemy.getInt("relation") : "?");
        button(x, y, w - 154, label, b -> {
            enemyKingdom = others.get(next).getUUID("id");
            rebuildWidgets();
        }, others.size() > 1, null);
        UUID target = enemyKingdom;
        Component truce = enemy.contains("truce") ? t("truce_until", enemy.getLong("truce")) : null;
        if (ruler)
            button(x + w - 150, y, 150, t("declare_war"),
                    b
                    -> send(KingdomActionPayload.of("DECLARE_WAR", target)),
                    rights.contains("decideOk") && truce == null && !enemy.getBoolean("atWar"),
                    truce != null ? truce : denied(rights, "decide"));
        else
            button(x + w - 150, y, 150, t("request_war"),
                    b
                    -> send(KingdomActionPayload.of("REQUEST_WAR", target)),
                    rights.contains("requestOk") && truce == null && !enemy.getBoolean("atWar"),
                    truce != null ? truce : denied(rights, "request"));
    }

    private void diplomacyTab() {
        int x = x0(), y = y0(), w = contentWidth(), half = w * 11 / 20;
        boolean ruler = view.getBoolean("isRuler");
        text(x, y, t("known_kingdoms"), TITLE, half);
        RowList kingdoms = list(x, y + 11, half - 4, bottom() - 24 - (y + 11));
        for (Tag tag : view.getList("kingdoms", Tag.TAG_COMPOUND)) {
            CompoundTag k = (CompoundTag) tag;
            UUID id = k.getUUID("id");
            boolean self = id.equals(view.getUUID("focus"));
            MutableComponent row = com.millenairekingdoms.localization.PublicText.of("%s", k.getString("name"));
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
            }
            int color = self                                               ? MUTED
                    : k.contains("war")                                    ? BAD
                    : k.contains("relation") && k.getInt("relation") >= 50 ? GOOD
                                                                           : TEXT;
            kingdoms.add(row, color, id.equals(selectedKingdom), () -> {
                selectedKingdom = id;
                joinKingdom = id;
                rebuildWidgets();
            });
        }
        button(x, bottom() - 18, 110, t("view_kingdom"),
                b -> view(selectedKingdom), selectedKingdom != null, t("select_kingdom"));
        int rx = x + half + 2, rw = w - half - 2, ry = y;
        if (view.contains("war") && view.getCompound("war").getBoolean("peaceOffered")) {
            CompoundTag war = view.getCompound("war");
            ry = line(rx, ry, t("peace_was_offered", war.getString("defender")), rw, GOOD);
            if (ruler && war.getBoolean("attacking")) {
                button(rx, ry, rw, t("accept_peace"), b -> send(KingdomActionPayload.of("PEACE")), true, null);
                ry += 20;
            }
        }
        if (ruler) {
            text(rx, ry, t("applications"), TITLE, rw);
            ry += 11;
            RowList requests = list(rx, ry, rw, 44);
            for (Tag tag : view.getList("requests", Tag.TAG_COMPOUND)) {
                CompoundTag r = (CompoundTag) tag;
                UUID village = r.getUUID("village");
                requests.add(r.getBoolean("npc") ? t("application_npc", r.getString("name"))
                                                 : t("application_player", r.getString("name"), r.getString("from")),
                        TEXT, village.equals(selectedRequest), () -> {
                            selectedRequest = village;
                            rebuildWidgets();
                        });
            }
            if (requests.rows.isEmpty())
                requests.add(t("no_applications"), MUTED, false, null);
            ry += 46;
            UUID request = selectedRequest;
            button(rx, ry, rw / 2 - 1, t("accept"),
                    b -> send(KingdomActionPayload.of("ACCEPT", request)), request != null, t("select_application"));
            button(rx + rw / 2 + 1, ry, rw / 2 - 1, t("refuse"),
                    b -> send(KingdomActionPayload.of("REFUSE", request)), request != null, t("select_application"));
            ry += 22;
        }
        nearbyVillage(rx, ry, rw);
    }

    /** The independent village the player stands in: join a kingdom or found one from an own developed village. */
    private int nearbyVillage(int x, int y, int w) {
        CompoundTag v = view.getCompound("nearby");
        if (!v.contains("id"))
            return wrapped(x, y, t("no_nearby_village"), w, MUTED, 3);
        String owner = v.getString("owner");
        y = wrapped(x, y,
                owner.isEmpty() ? t("nearby_npc", v.getString("name"), v.getInt("level"))
                                : t("nearby_owned", v.getString("name"), v.getInt("level"), owner),
                w, TEXT, 2);
        ListTag kingdoms = v.getList("kingdoms", Tag.TAG_COMPOUND);
        if ((owner.isEmpty() || v.getBoolean("own")) && !kingdoms.isEmpty()) {
            UUID resolved = com.millenairekingdoms.gui.KingdomScreens.resolveJoinKingdomId(
                    kingdoms, joinKingdom, selectedKingdom, view.hasUUID("focus") ? view.getUUID("focus") : null);
            int index = 0;
            for (int i = 0; i < kingdoms.size(); i++)
                if (kingdoms.getCompound(i).getUUID("id").equals(resolved))
                    index = i;
            CompoundTag k = kingdoms.getCompound(index);
            joinKingdom = k.getUUID("id");
            int next = (index + 1) % kingdoms.size();
            Component choiceLabel = t("join_choice", k.getString("name"), k.getInt("relation"));
            Button choiceBtn = Button.builder(choiceLabel, b -> {
                joinKingdom = kingdoms.getCompound(next).getUUID("id");
                rebuildWidgets();
            }).bounds(x, y, w, 16).build();
            choiceBtn.active = kingdoms.size() > 1;
            choiceBtn.setTooltip(Tooltip.create(choiceLabel));
            addRenderableWidget(choiceBtn);
            y += 20;
            UUID chosen = joinKingdom;
            button(x, y, w, t("join"), b -> send(KingdomActionPayload.of("JOIN", chosen)), true, t("join_hint"));
            y += 20;
        }
        if (v.getBoolean("canFound")) {
            nameBox = new EditBox(font, x, y, w - 84, 16, t("kingdom_name"));
            nameBox.setMaxLength(64);
            nameBox.setValue(kingdomName);
            nameBox.setHint(t("kingdom_name"));
            addRenderableWidget(nameBox);
            button(x + w - 82, y, 82, t("found"),
                    b
                    -> send(new KingdomActionPayload(
                            "FOUND", Optional.empty(), Optional.empty(), 0, nameBox.getValue().strip())),
                    true, null);
            y += 20;
        }
        return y;
    }

    private void economyTab() {
        CompoundTag k = view.getCompound("kingdom");
        CompoundTag rights = view.getCompound("rights");
        int x = x0(), y = y0(), w = contentWidth(), half = w / 2;
        y = line(x, y, t("total_income", coins(k.getLong("income"))), w);
        if (!k.contains("coins"))
            y = line(x, y, t("storage_hidden"), w, MUTED);
        else if (!k.getBoolean("storageLoaded"))
            y = line(x, y, t("storage_unloaded"), w, BAD);
        else
            y = line(x, y,
                    t("storage", coins(k.getLong("coins")), k.getInt("gold"), k.getInt("silver"), k.getInt("bronze")),
                    w);
        y = line(x, y, t("owed", coins(k.getLong("owed"))), w, k.getLong("owed") > 0 ? BAD : MUTED);
        y += 2;
        text(x, y, t("village_incomes"), TITLE, half);
        RowList incomes = list(x, y + 11, half - 4, bottom() - (y + 11));
        for (Tag tag : k.getList("members", Tag.TAG_COMPOUND)) {
            CompoundTag m = (CompoundTag) tag;
            incomes.add(m.getBoolean("capital")
                            ? t("income_capital", m.getString("name"), m.getInt("level"), m.getLong("income"))
                            : t("income_row", m.getString("name"), m.getInt("level"), m.getLong("income")),
                    TEXT, false, null);
        }
        int rx = x + half + 2, rw = w - half - 2, ry = y;
        text(rx, ry, t("withdraw_title"), TITLE, rw);
        ry += 12;
        boolean allowed = rights.contains("withdrawOk");
        amountBox = new EditBox(font, rx, ry, rw - 46, 16, t("amount"));
        amountBox.setFilter(s -> s.isEmpty() || s.matches("\\d{1,9}"));
        amountBox.setValue(amount);
        amountBox.setHint(t("amount"));
        addRenderableWidget(amountBox);
        long all = k.getLong("coins");
        button(rx + rw - 44, ry, 44, t("all"),
                b -> { amountBox.setValue(Long.toString(all)); }, allowed && all > 0, null);
        ry += 20;
        // Preset amounts, never above the stock the server reported.
        long[] presets = {1, 10, 64, 640, 4096};
        int pw = (rw - 4 * 2) / presets.length;
        for (int i = 0; i < presets.length; i++) {
            long preset = presets[i];
            button(rx + i * (pw + 2), ry, pw, Component.literal(coins(preset)),
                    b -> amountBox.setValue(Long.toString(preset)), allowed && preset <= all, null);
        }
        ry += 20;
        button(rx, ry, rw, t("withdraw"), b -> {
            String value = amountBox.getValue();
            long n = value.isEmpty() ? 0 : Long.parseLong(value);
            amount = value;
            send(new KingdomActionPayload("WITHDRAW", Optional.empty(), Optional.empty(), n, ""));
        }, allowed && all > 0, allowed ? t("storage_empty") : denied(rights, "withdraw"));
        ry += 22;
        if (!allowed)
            wrapped(rx, ry, denied(rights, "withdraw"), rw, BAD, 4);
        else
            wrapped(rx, ry, t("withdraw_note"), rw, MUTED, 4);
    }

    private void rulershipTab() {
        CompoundTag k = view.getCompound("kingdom");
        CompoundTag rights = view.getCompound("rights");
        int x = x0(), y = y0(), w = contentWidth();
        int half = (w - 4) / 2;
        int third = (w - 8) / 3;
        boolean rulerHere = view.getBoolean("isRuler");
        button(x, y, third, t("tab.construction"),
                b -> navigate(Tab.CONSTRUCTION), rulerHere, t("construction.reason.RULER_ONLY"));
        button(x + third + 4, y, third, t("tab.shipments"),
                b -> navigate(Tab.SHIPMENTS), rulerHere, t("shipment.reason.RULER_ONLY"));
        button(x + 2 * (third + 4), y, w - 2 * (third + 4), t("tab.roads"),
                b -> navigate(Tab.ROADS), rulerHere, t("roads.reason.RULER_ONLY"));
        var information = list(x, y + 21, w, bottom() - 24 - (y + 21));
        String ruler = k.getString("ruler");
        information.addWrapped(font, ruler.isEmpty() ? t("ruler_none") : t("ruler", ruler), TEXT);
        information.addWrapped(font, t("reputation", k.getString("capital"), rights.getInt("reputation")), TITLE);
        information.addWrapped(font, t("needs_claim", rights.getInt("claimNeeds")), TEXT);
        information.addWrapped(font, t("needs_decision", rights.getInt("decisionNeeds")), TEXT);
        information.addWrapped(font, t("needs_request", rights.getInt("requestNeeds")), TEXT);
        rulershipRight(information, rights, "claim", t("claim_possible"));
        if (rulerHere)
            rulershipRight(information, rights, "decide", t("decisions_possible"));
        rulershipRight(information, rights, "request", t("request_possible"));
        int by = bottom() - 18;
        button(x, by, half, t("claim"),
                b -> send(KingdomActionPayload.of("CLAIM")), rights.contains("claimOk"), denied(rights, "claim"));
        if (rulerHere)
            button(x + half + 4, by, half, t(confirmAbdicate ? "abdicate_confirm" : "abdicate"), b -> {
                if (confirmAbdicate) {
                    confirmAbdicate = false;
                    send(KingdomActionPayload.of("ABDICATE"));
                } else {
                    confirmAbdicate = true;
                    rebuildWidgets();
                }
            }, true, t("abdicate_hint"));
    }
    private void rulershipRight(RowList information, CompoundTag rights, String key, Component allowed) {
        boolean ok = rights.contains(key + "Ok");
        information.addWrapped(font, ok ? allowed : denied(rights, key), ok ? GOOD : BAD);
    }

    // ---------------------------------------------------------------- pieces

    private Component warLine() {
        if (!view.contains("war"))
            return t("war_none");
        CompoundTag war = view.getCompound("war");
        return war.getBoolean("attacking") ? t("war_attacking", war.getString("defender"))
                                           : t("war_defending", war.getString("attacker"));
    }
    /** "ok" text when the server reported the right, else the server's reason in red. */
    private int reason(int x, int y, CompoundTag rights, String key, Component ok, int w) {
        if (rights.contains(key + "Ok"))
            return wrapped(x, y, ok, w, GOOD, 2);
        return wrapped(x, y, denied(rights, key), w, BAD, 2);
    }
    private Component denied(CompoundTag rights, String key) {
        if (!rights.contains(key))
            return null;
        String value = rights.getString(key);
        return value.startsWith("{") || value.startsWith("\"") ? json(value) : Component.literal(value);
    }
    private Component json(String value) {
        try {
            return ClientText.numbers(Component.Serializer.fromJson(value, minecraft.level.registryAccess()));
        } catch (RuntimeException broken) {
            return Component.literal(value);
        }
    }
    static MutableComponent t(String key, Object... args) {
        return ClientText.component("millenairekingdoms.gui." + key, args);
    }
    static String coins(long deniers) {
        long gold = deniers / 4096, rest = deniers % 4096, silver = rest / 64, bronze = rest % 64;
        StringBuilder b = new StringBuilder();
        if (gold > 0)
            b.append(com.millenairekingdoms.localization.LocalizedResources.number(
                             net.minecraft.client.Minecraft.getInstance().options.languageCode, gold))
                    .append("o ");
        if (silver > 0)
            b.append(com.millenairekingdoms.localization.LocalizedResources.number(
                             net.minecraft.client.Minecraft.getInstance().options.languageCode, silver))
                    .append("a ");
        if (bronze > 0 || b.isEmpty())
            b.append(com.millenairekingdoms.localization.LocalizedResources.number(
                             net.minecraft.client.Minecraft.getInstance().options.languageCode, bronze))
                    .append("d");
        return b.toString().strip();
    }
    private void view(UUID kingdom) {
        if (kingdom != null)
            send(KingdomActionPayload.of("VIEW", kingdom));
    }
    void send(KingdomActionPayload request) {
        KingdomClient.send(request);
    }
    void rebuild() {
        rebuildWidgets();
    }
    Font font() {
        return font;
    }
    void openScreen(Screen next) {
        minecraft.setScreen(next);
    }
    <T extends net.minecraft.client.gui.components.events.GuiEventListener& net.minecraft.client.gui.components
                    .Renderable& net.minecraft.client.gui.narration.NarratableEntry> T
    widget(T w) {
        return addRenderableWidget(w);
    }

    int line(int x, int y, Component text, int w) {
        return line(x, y, text, w, TEXT);
    }
    int line(int x, int y, Component text, int w, int color) {
        text(x, y, text, color, w);
        return y + 11;
    }
    int wrapped(int x, int y, Component text, int w, int color, int maxLines) {
        if (text == null)
            return y;
        var parts = font.split(text, w);
        for (int i = 0; i < parts.size() && i < maxLines; i++) {
            var part = parts.get(i);
            texts.add(new Text(x, y, Component.empty(), color, w, part));
            y += 10;
        }
        return y + 1;
    }
    void text(int x, int y, Component text, int color, int width) {
        texts.add(new Text(x, y, text, color, width, null));
    }
    RowList list(int x, int y, int w, int h) {
        RowList l = new RowList(x, y, w, Math.max(12, h));
        l.scroll = scrolls.getOrDefault(tab + ":" + lists.size(), 0);
        lists.add(l);
        return l;
    }
    void button(int x, int y, int w, Component label, Consumer<Button> press, boolean active, Component whyNot) {
        Button b = Button.builder(label, press::accept).bounds(x, y, w, 16).build();
        b.active = active;
        if (!active && whyNot != null)
            b.setTooltip(Tooltip.create(whyNot));
        addRenderableWidget(b);
    }

    // ---------------------------------------------------------------- rendering and input

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.renderBackground(g, mouseX, mouseY, partialTick);
        g.blit(PARCHMENT, left, top, panelWidth, panelHeight, 0, 0, 256, 186, 256, 256);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        CompoundTag k = view.getCompound("kingdom");
        Component heading = view.contains("focus")
                ? com.millenairekingdoms.localization.PublicText.of("%s", k.getString("name"))
                : title;
        if (view.contains("focus") && isRoyalPage(tab))
            heading =
                    t("tab.rulership").append(" · ").append(t("tab." + tab.name().toLowerCase(java.util.Locale.ROOT)));
        g.drawString(
                font, font.plainSubstrByWidth(heading.getString(), panelWidth - 24), left + 12, top + 9, TITLE, false);
        g.fill(left + 12, top + 40, left + panelWidth - 12, top + 41, LINE);
        for (Text text : texts) {
            var parts = text.visual == null ? font.split(text.text, Math.max(1, text.width)) : List.of(text.visual);
            var visual = parts.isEmpty() ? net.minecraft.util.FormattedCharSequence.EMPTY : parts.getFirst();
            int x = net.minecraft.locale.Language.getInstance().isDefaultRightToLeft()
                    ? text.x + text.width - font.width(visual)
                    : text.x;
            g.drawString(font, visual, x, text.y, text.color, false);
        }
        for (RowList list : lists)
            list.render(g, font, mouseX, mouseY);
        if (view.contains("message")) {
            // History and Refresh own the footer edges; the reply wraps between them.
            Component message = json(view.getString("message"));
            int color = message.getStyle().getColor() == null ? TEXT
                                                              : 0xFF000000 | message.getStyle().getColor().getValue();
            int messageLeft = left + 108;
            var lines = font.split(message, panelWidth - 188);
            int y = top + panelHeight - (lines.size() > 1 ? 24 : 18);
            for (int i = 0; i < Math.min(2, lines.size()); i++)
                g.drawString(font, lines.get(i), messageLeft, y + i * 10, color, false);
            if (mouseX >= messageLeft && mouseX < left + panelWidth - 80 && mouseY >= top + panelHeight - 26
                    && mouseY < top + panelHeight - 4)
                g.renderTooltip(font, List.of(message), Optional.empty(), mouseX, mouseY);
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (super.mouseClicked(mouseX, mouseY, button))
            return true;
        for (RowList list : lists)
            if (list.click(mouseX, mouseY))
                return true;
        return false;
    }
    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        for (RowList list : lists)
            if (list.scroll(mouseX, mouseY, scrollY))
                return true;
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }
    @Override
    public void tick() {
        super.tick();
        if (languageState != net.minecraft.locale.Language.getInstance()) {
            languageState = net.minecraft.locale.Language.getInstance();
            rebuildWidgets();
        }
    }
    @Override
    public boolean isPauseScreen() {
        return false;
    }

    /** A small scrollable list of clickable rows drawn on the parchment. */
    static final class RowList {
        record Row(Component text, int color, boolean selected, Runnable click, net.minecraft.world.item.ItemStack icon,
                net.minecraft.util.FormattedCharSequence visual) {}
        final int x, y, w, h, rowHeight;
        final List<Row> rows = new ArrayList<>();
        int scroll;
        RowList(int x, int y, int w, int h) {
            this(x, y, w, h, 11);
        }
        RowList(int x, int y, int w, int h, int rowHeight) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.rowHeight = rowHeight;
        }
        void add(Component text, int color, boolean selected, Runnable click) {
            rows.add(new Row(
                    ClientText.numbers(text), color, selected, click, net.minecraft.world.item.ItemStack.EMPTY, null));
        }
        void addIcon(Component text, boolean selected, Runnable click, net.minecraft.world.item.ItemStack icon) {
            rows.add(new Row(ClientText.numbers(text), TEXT, selected, click, icon, null));
        }
        void addWrapped(Font font, Component text, int color) {
            if (text == null)
                return;
            for (var part : font.split(ClientText.numbers(text), Math.max(1, w - 10))) {
                // Font.split already supplies visual/BiDi order. Keep that sequence instead of reordering it twice.
                rows.add(
                        new Row(Component.empty(), color, false, null, net.minecraft.world.item.ItemStack.EMPTY, part));
            }
        }
        int visible() {
            return h / rowHeight;
        }
        void render(GuiGraphics g, Font font, int mouseX, int mouseY) {
            g.fill(x, y, x + w, y + h, 0x18000000);
            g.renderOutline(x, y, w, h, LINE);
            scroll = Math.max(0, Math.min(scroll, rows.size() - visible()));
            for (int i = 0; i < visible() && scroll + i < rows.size(); i++) {
                Row row = rows.get(scroll + i);
                int ry = y + 1 + i * rowHeight;
                boolean hover =
                        row.click != null && mouseX >= x && mouseX < x + w && mouseY >= ry && mouseY < ry + rowHeight;
                if (row.selected)
                    g.fill(x + 1, ry, x + w - 1, ry + rowHeight, 0x55A07850);
                else if (hover)
                    g.fill(x + 1, ry, x + w - 1, ry + rowHeight, 0x30A07850);
                int indent = row.icon.isEmpty() ? 3 : 23;
                boolean rtl = net.minecraft.locale.Language.getInstance().isDefaultRightToLeft();
                if (!row.icon.isEmpty())
                    g.renderItem(row.icon, rtl ? x + w - 19 : x + 3, ry + 2);
                var parts =
                        row.visual == null ? font.split(row.text, Math.max(1, w - indent - 5)) : List.of(row.visual);
                var visual = parts.isEmpty() ? net.minecraft.util.FormattedCharSequence.EMPTY : parts.getFirst();
                int tx = rtl ? x + w - indent - 2 - font.width(visual) : x + indent;
                g.drawString(font, visual, tx, ry + (rowHeight - font.lineHeight) / 2, row.color, false);
                if (row.visual == null && font.width(row.text) > w - indent - 5 && mouseX >= x && mouseX < x + w
                        && mouseY >= ry && mouseY < ry + rowHeight)
                    g.renderTooltip(font, List.of(row.text), Optional.empty(), mouseX, mouseY);
            }
            if (rows.size() > visible()) {
                int bar = Math.max(8, h * visible() / rows.size());
                int by = y + (h - bar) * scroll / Math.max(1, rows.size() - visible());
                g.fill(x + w - 3, by, x + w - 1, by + bar, LINE);
            }
        }
        boolean click(double mouseX, double mouseY) {
            if (mouseX < x || mouseX >= x + w || mouseY < y || mouseY >= y + h)
                return false;
            int index = scroll + (int) ((mouseY - y - 1) / rowHeight);
            if (index >= 0 && index < rows.size() && rows.get(index).click != null) {
                rows.get(index).click.run();
                return true;
            }
            return true;
        }
        boolean scroll(double mouseX, double mouseY, double delta) {
            if (mouseX < x || mouseX >= x + w || mouseY < y || mouseY >= y + h)
                return false;
            scroll = Math.max(0, Math.min(rows.size() - visible(), scroll - (int) Math.signum(delta)));
            return true;
        }
    }
}
