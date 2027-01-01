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
    enum Tab { KINGDOM, MILITARY, DIPLOMACY, ECONOMY, RULERSHIP, CONSTRUCTION, SHIPMENTS, ROADS, FEUDAL }
    private static final List<Tab> MAIN_TABS =
            List.of(Tab.KINGDOM, Tab.MILITARY, Tab.DIPLOMACY, Tab.ECONOMY, Tab.RULERSHIP);
    private static Tab lastTab = Tab.KINGDOM;

    CompoundTag view;
    private Tab tab = lastTab;
    UUID selectedTarget, selectedSource, selectedKingdom, selectedRequest, joinKingdom, enemyKingdom;
    UUID selectedWar, selectedOrder;
    boolean raidAutoResolve;
    String amount = "", kingdomName = "";
    boolean confirmAbdicate;
    boolean confirmConstructionCancel;
    String selectedConstructionPlan;
    String shipmentQuantity = "";
    UUID selectedShipmentOrder;
    boolean confirmShipmentCancel;
    UUID selectedRoadA, selectedRoadB;
    boolean confirmRoadCancel;
    int feudalSection = 0;
    int diplomacySection = 0;
    UUID selectedFeudalVillage;
    UUID selectedVassal, selectedTransferVillage;
    UUID selectedProposal, selectedPeaceWar, selectedCededVillage;
    UUID selectedAnnexTarget;
    String vassalName = "";
    boolean confirmVassalRelease, confirmPactBreak;
    int peaceTermIndex = 0;
    boolean peaceWeBenefit = true;
    String peaceAmount = "";
    private int left, top, panelWidth, panelHeight;
    private final List<Text> texts = new ArrayList<>();
    private final List<RowList> lists = new ArrayList<>();
    EditBox amountBox, nameBox;
    EditBox shipmentQuantityBox;
    EditBox vassalNameBox;
    EditBox peaceAmountBox;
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
        if (vassalNameBox != null)
            vassalName = vassalNameBox.getValue();
        if (peaceAmountBox != null)
            peaceAmount = peaceAmountBox.getValue();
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
        vassalNameBox = null;
        peaceAmountBox = null;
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
            KingdomCoreTabs.noKingdom(this);
            return;
        }
        switch (tab) {
            case KINGDOM -> KingdomCoreTabs.kingdomTab(this);
            case MILITARY -> KingdomCoreTabs.militaryTab(this);
            case DIPLOMACY -> KingdomCoreTabs.diplomacyTab(this);
            case ECONOMY -> KingdomCoreTabs.economyTab(this);
            case RULERSHIP -> KingdomCoreTabs.rulershipTab(this);
            case CONSTRUCTION -> KingdomRoyalTabs.constructionTab(this);
            case SHIPMENTS -> KingdomRoyalTabs.shipmentTab(this);
            case ROADS -> KingdomRoyalTabs.roadsTab(this);
            case FEUDAL -> KingdomFeudalTabs.feudalTab(this);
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
        return page == Tab.CONSTRUCTION || page == Tab.SHIPMENTS || page == Tab.ROADS || page == Tab.FEUDAL;
    }
    void navigate(Tab page) {
        tab = page;
        lastTab = isRoyalPage(page) ? Tab.RULERSHIP : page;
        confirmAbdicate = false;
        confirmConstructionCancel = false;
        confirmShipmentCancel = false;
        confirmRoadCancel = false;
        confirmVassalRelease = false;
        confirmPactBreak = false;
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

    // ---------------------------------------------------------------- pieces

    Component json(String value) {
        try {
            return ClientText.numbers(Component.Serializer.fromJson(value, minecraft.level.registryAccess()));
        } catch (RuntimeException broken) {
            return Component.literal(value);
        }
    }
    static MutableComponent t(String key, Object... args) {
        return ClientText.component("millenairekingdoms.gui." + key, args);
    }
    static MutableComponent tf(String key, String fallback, Object... args) {
        return ClientText.numbers(Component.translatableWithFallback("millenairekingdoms.gui." + key, fallback, args));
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
    void view(UUID kingdom) {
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
