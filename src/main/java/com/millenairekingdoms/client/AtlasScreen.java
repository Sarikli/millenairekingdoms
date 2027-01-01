package com.millenairekingdoms.client;

import com.millenairekingdoms.atlas.AtlasColors;
import com.millenairekingdoms.atlas.AtlasInfluence;
import com.millenairekingdoms.atlas.AtlasLabels;
import com.millenairekingdoms.atlas.AtlasTerrain;
import com.millenairekingdoms.network.ChronicleRequestPayload;
import java.util.*;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.network.PacketDistributor;

/** Independent full-screen atlas. No terrain requests, world mutation or external mapping mod. */
final class AtlasScreen extends Screen {
    private Object languageState;
    private record Pending(String mode, UUID kingdom, UUID cursor, int generation, String search) {
        Pending(String mode, UUID kingdom, UUID cursor, int generation) {
            this(mode, kingdom, cursor, generation, "");
        }
    }
    private final Screen parent;
    private final UUID session = UUID.randomUUID(), event, village;
    private final Map<UUID, CompoundTag> sites = new LinkedHashMap<>(), kingdoms = new LinkedHashMap<>(),
                                         wars = new LinkedHashMap<>();
    private final ArrayDeque<Pending> queue = new ArrayDeque<>();
    private final Map<Long, Pending> waiting = new HashMap<>();
    private long serial, ticks, lastSent = -100, lastRefresh;
    private int generation, restarts;
    private String revision = "", dimension = "minecraft:overworld", requestedDimension = "", status = "loading";
    private final com.millenairekingdoms.atlas.AtlasSnapshotAssembler assembler =
            new com.millenairekingdoms.atlas.AtlasSnapshotAssembler();
    private boolean hasFrame;
    private CompoundTag info = new CompoundTag(), pin = new CompoundTag();
    private UUID selectedKingdom, selectedVillage;
    private double centerX, centerZ, zoom = .09;
    private record TileKey(int tx, int tz) {}
    private record TerrainTile(int minX, int minZ, byte[] cells) {}
    private static final int MAX_CACHED_TILES = 128;
    private static final int MAX_FETCH_TILE_RADIUS = 4;
    private boolean centered, showPanel = true, showInfo, dragging;
    private String terrainDimension = "";
    private final Map<TileKey, TerrainTile> terrainTiles = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<TileKey, TerrainTile> eldest) {
            return size() > MAX_CACHED_TILES;
        }
    };
    private final Set<TileKey> failedTerrainTiles = new HashSet<>();
    private String influenceRevision = "", influenceDimension = "";
    private List<AtlasInfluence.Site> influenceSites = List.of();
    private List<AtlasInfluence.OwnerStyle> influenceStyles = List.of();
    private final Map<TileKey, AtlasInfluence.InfluenceTile> influenceTiles = new HashMap<>();
    private UUID paneRealm;
    private boolean paneInfo;
    private KingdomScreen.RowList rows;
    private int mapLeft, mapTop, mapRight, mapBottom, panelX, panelWidth;
    AtlasScreen(Screen parent, UUID kingdom, UUID event, UUID village) {
        super(t("title"));
        this.parent = parent;
        this.selectedKingdom = kingdom;
        this.event = event;
        this.village = village;
        this.showInfo = kingdom != null;
    }
    static Component t(String key, Object... args) {
        return ClientText.component("millenairekingdoms.atlas." + key, args);
    }
    private static Component tf(String key, String fallback, Object... args) {
        return ClientText.numbers(Component.translatableWithFallback("millenairekingdoms.atlas." + key, fallback, args));
    }
    private static void fillDiagonalSquare(GuiGraphics g, int x0, int y0, int size,
            int topLeftColor, int bottomRightColor) {
        g.fill(x0, y0, x0 + size, y0 + size, bottomRightColor);
        for (int row = 0; row < size; row++) {
            int split = size - row;
            if (split > 0)
                g.fill(x0, y0 + row, x0 + split, y0 + row + 1, topLeftColor);
        }
    }
    void refresh() {
        generation++;
        queue.clear();
        waiting.clear();
        restarts = 0;
        status = "loading";
        queue.add(new Pending("ATLAS", null, null, generation));
    }
    @Override
    public void tick() {
        ticks++;
        if (minecraft.level != null && !requestedDimension.equals(minecraft.level.dimension().location().toString())) {
            requestedDimension = minecraft.level.dimension().location().toString();
            hasFrame = false;
            sites.clear();
            kingdoms.clear();
            wars.clear();
            info = new CompoundTag();
            pin = new CompoundTag();
            centered = false;
            terrainTiles.clear();
            failedTerrainTiles.clear();
            terrainDimension = "";
            influenceTiles.clear();
            influenceSites = List.of();
            influenceStyles = List.of();
            influenceRevision = "";
            influenceDimension = "";
            refresh();
        }
        if (languageState != net.minecraft.locale.Language.getInstance()) {
            languageState = net.minecraft.locale.Language.getInstance();
            rebuildWidgets();
        }
        if ((status.equals("ready") || status.equals("empty")) && queue.isEmpty() && waiting.isEmpty()
                && ticks - lastRefresh >= 100)
            refresh();
        if ((status.equals("ready") || status.equals("empty")) && ticks - lastRefresh >= 100 && waiting.isEmpty()
                && !queue.isEmpty() && queue.stream().noneMatch(p -> p.mode.equals("ATLAS"))) {
            queue.addFirst(new Pending("ATLAS", null, null, generation));
            lastRefresh = ticks;
        }
        if (!waiting.isEmpty() && ticks - lastSent >= 200) {
            generation++;
            waiting.clear();
            queue.clear();
            status = "unavailable";
            return;
        }
        if (!waiting.isEmpty() || ticks - lastSent < 5)
            return;
        if (queue.isEmpty()) {
            if (centered && !dragging && mapRight > mapLeft && mapBottom > mapTop) {
                if (!terrainDimension.equals(dimension)) {
                    terrainTiles.clear();
                    failedTerrainTiles.clear();
                    terrainDimension = dimension;
                }
                TileKey missing = nextMissingTerrainTile();
                if (missing != null) {
                    int minX = missing.tx() * AtlasTerrain.FIXED_TILE_BLOCKS;
                    int minZ = missing.tz() * AtlasTerrain.FIXED_TILE_BLOCKS;
                    String spec = minX + "," + minZ + "," + AtlasTerrain.FIXED_TILE_STEP + ","
                            + AtlasTerrain.FIXED_TILE_CELLS + "," + AtlasTerrain.FIXED_TILE_CELLS;
                    lastSent = ticks;
                    long id = ++serial;
                    waiting.put(id, new Pending("TERRAIN", null, null, generation, spec));
                    PacketDistributor.sendToServer(
                            new ChronicleRequestPayload(session, id, "TERRAIN", Optional.empty(), "", 0,
                                    Long.MAX_VALUE, Optional.empty(), spec, Optional.empty(), Optional.empty()));
                }
            }
            return;
        }
        lastSent = ticks;
        var p = queue.remove();
        if (p.generation != generation)
            return;
        long id = ++serial;
        waiting.put(id, p);
        PacketDistributor.sendToServer(
                new ChronicleRequestPayload(session, id, p.mode, Optional.ofNullable(p.kingdom), "", 0, Long.MAX_VALUE,
                        Optional.ofNullable(p.cursor), p.search, Optional.ofNullable(event),
                        Optional.ofNullable(village)));
    }
    void receive(CompoundTag view) {
        if (!view.hasUUID("session") || !view.getUUID("session").equals(session))
            return;
        var pending = waiting.remove(view.getLong("serial"));
        if (pending == null || pending.generation != generation)
            return;
        if (view.getInt("retryAfter") > 0) {
            lastSent = ticks + Math.max(0, Math.min(200, view.getInt("retryAfter")) - 5);
            queue.addFirst(pending);
            return;
        }
        if (view.contains("error")) {
            if (pending.mode.equals("TERRAIN")) {
                markTileFailed(pending.search());
            } else {
                status = "unavailable";
            }
            return;
        }
        if (pending.mode.equals("TERRAIN")) {
            var terrain = view.getCompound("terrain");
            String dim = view.getString("dimension");
            int minX = terrain.getInt("minX");
            int minZ = terrain.getInt("minZ");
            int cols = terrain.getInt("cols");
            int rowsCount = terrain.getInt("rows");
            int step = terrain.getInt("step");
            byte[] cells = terrain.getByteArray("cells");
            if (dim.equals(dimension) && step == AtlasTerrain.FIXED_TILE_STEP
                    && cols == AtlasTerrain.FIXED_TILE_CELLS && rowsCount == AtlasTerrain.FIXED_TILE_CELLS
                    && cells.length == cols * rowsCount) {
                terrainDimension = dim;
                TileKey key = new TileKey(Math.floorDiv(minX, AtlasTerrain.FIXED_TILE_BLOCKS),
                        Math.floorDiv(minZ, AtlasTerrain.FIXED_TILE_BLOCKS));
                terrainTiles.put(key, new TerrainTile(minX, minZ, cells));
                failedTerrainTiles.remove(key);
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        influenceTiles.remove(new TileKey(key.tx() + dx, key.tz() + dz));
                    }
                }
            } else {
                markTileFailed(pending.search());
            }
            return;
        }
        if (pending.mode.equals("INFO")) {
            if (!pending.kingdom.equals(selectedKingdom))
                return;
            var incoming = view.getCompound("info");
            boolean same = info.hasUUID("id") && info.getUUID("id").equals(pending.kingdom)
                    && incoming.getString("memberRevision").equals(info.getString("memberRevision"));
            if (pending.cursor != null && !same) {
                queue.add(new Pending("INFO", selectedKingdom, null, generation));
                return;
            }
            if (same) {
                var oldMembers = info.getList("members", 10);
                var fresh = incoming.getList("members", 10);
                if (pending.cursor != null) {
                    var ids = new HashSet<UUID>();
                    for (var raw : oldMembers)
                        ids.add(((CompoundTag) raw).getUUID("id"));
                    for (var raw : fresh)
                        if (ids.add(((CompoundTag) raw).getUUID("id")))
                            oldMembers.add(raw.copy());
                    if (oldMembers.size() > com.millenairekingdoms.atlas.AtlasDiscovery.LIMIT) {
                        status = "unavailable";
                        return;
                    }
                    incoming.put("members", oldMembers);
                } else if (oldMembers.size() > fresh.size()) {
                    incoming.put("members", oldMembers);
                    if (info.hasUUID("next"))
                        incoming.putUUID("next", info.getUUID("next"));
                    else
                        incoming.remove("next");
                }
            }
            info = incoming;
            rebuildWidgets();
            return;
        }

        if (pending.cursor == null && hasFrame && view.getString("revision").equals(revision)) {
            pin = view.getCompound("historicalPin").copy();
            status = sites.isEmpty() ? "empty" : "ready";
            lastRefresh = ticks;
            if (selectedKingdom != null)
                queue.add(new Pending("INFO", selectedKingdom, null, generation));
            return;
        }
        com.millenairekingdoms.atlas.AtlasSnapshotAssembler.Frame frame;
        try {
            frame = assembler.accept(view, pending.cursor);
        } catch (com.millenairekingdoms.atlas.AtlasSnapshotAssembler.Changed changed) {
            if (++restarts > 3) {
                status = "changed";
                return;
            }
            generation++;
            queue.clear();
            waiting.clear();
            queue.add(new Pending("ATLAS", null, null, generation));
            return;
        } catch (IllegalArgumentException malformed) {
            status = "unavailable";
            return;
        }
        if (frame == null) {
            queue.add(new Pending("ATLAS", null, view.getUUID("next"), generation));
            return;
        }
        var newSites = frame.settlements();
        var newKingdoms = frame.kingdoms();
        var newWars = frame.wars();
        var newPin = frame.pin();
        if (!dimension.equals(frame.dimension()))
            centered = false;
        sites.clear();
        kingdoms.clear();
        wars.clear();
        newSites.forEach(s -> sites.put(s.getUUID("id"), s));
        newKingdoms.forEach(k -> kingdoms.put(k.getUUID("id"), k));
        newWars.forEach(w -> wars.put(w.getUUID("id"), w));
        pin = newPin;
        revision = frame.revision();
        dimension = frame.dimension();
        hasFrame = true;
        rebuildInfluenceIndex();
        if (!centered) {
            var focus = sites.values()
                                .stream()
                                .filter(site
                                        -> selectedKingdom != null && site.hasUUID("kingdom")
                                                && site.getUUID("kingdom").equals(selectedKingdom))
                                .sorted(Comparator.comparing(site -> !site.getBoolean("capital")))
                                .findFirst()
                                .orElse(sites.values().stream().findFirst().orElse(null));
            if (focus != null) {
                centerX = focus.getInt("x");
                centerZ = focus.getInt("z");
            } else {
                centerX = view.getInt("playerX");
                centerZ = view.getInt("playerZ");
            }
            if (!pin.isEmpty()) {
                centerX = pin.getInt("x");
                centerZ = pin.getInt("z");
            }
            centered = true;
        }
        if (selectedVillage != null && sites.containsKey(selectedVillage)) {
            var selected = sites.get(selectedVillage);
            selectedKingdom = selected.hasUUID("kingdom") ? selected.getUUID("kingdom") : null;
        }
        status = sites.isEmpty() ? "empty" : "ready";
        lastRefresh = ticks;
        rebuildWidgets();
        if (selectedKingdom != null)
            queue.add(new Pending("INFO", selectedKingdom, null, generation));
    }

    private static void collect(Map<UUID, CompoundTag> map, CompoundTag view, String key) {
        for (var raw : view.getList(key, 10)) {
            var tag = (CompoundTag) raw;
            if (tag.hasUUID("id"))
                map.put(tag.getUUID("id"), tag);
        }
    }
    @Override
    protected void init() {
        requestedDimension = minecraft.level == null ? "" : minecraft.level.dimension().location().toString();
        languageState = net.minecraft.locale.Language.getInstance();
        int retainedScroll =
                rows != null && Objects.equals(paneRealm, selectedKingdom) && paneInfo == showInfo ? rows.scroll : 0;
        paneRealm = selectedKingdom;
        paneInfo = showInfo;
        panelWidth = Math.min(210, Math.max(104, width / 3));
        mapLeft = 6;
        mapTop = 46;
        mapRight = width - 6 - (showPanel ? panelWidth + 8 : 0);
        mapBottom = height - 26;
        panelX = mapRight + 8;
        button(6, 6, 54, Component.translatable("gui.back"), this::onClose);
        button(64, 6, 84, ChronicleScreen.t("title"), () -> HistoryClient.open(this, selectedKingdom));
        button(152, 6, 64, ChronicleScreen.t("refresh"), this::refresh);
        button(220, 6, Math.min(94, width - 226), t(showPanel ? "hide_panel" : "show_panel"), () -> {
            showPanel = !showPanel;
            rebuildWidgets();
        });
        rows = null;
        if (!showPanel)
            return;
        int half = (panelWidth - 4) / 2;
        button(panelX, mapTop, half, t("kingdoms"), () -> {
            showInfo = false;
            rebuildWidgets();
        });
        button(panelX + half + 4, mapTop, half, t("information"), () -> {
            showInfo = true;
            rebuildWidgets();
        });
        rows = new KingdomScreen.RowList(
                panelX, mapTop + 23, panelWidth, Math.max(22, mapBottom - mapTop - 69), showInfo ? 11 : 20);
        if (showInfo)
            buildInfo();
        else
            for (var k : kingdoms.values().stream().sorted(Comparator.comparing(k -> k.getString("name"))).toList())
                rows.add(com.millenairekingdoms.localization.PublicText.of("%s", k.getString("name")),
                        k.getInt("color"), k.getUUID("id").equals(selectedKingdom),
                        () -> selectKingdom(k.getUUID("id"), true));
        if (!showInfo)
            rows.add(t("independent"), AtlasColors.NEUTRAL, selectedKingdom == null, () -> {
                selectedKingdom = null;
                selectedVillage = null;
                info = new CompoundTag();
                rebuildWidgets();
            });
        rows.scroll = retainedScroll;
        button(panelX, mapBottom - 41, panelWidth, t(selectedVillage == null ? "chronicle" : "village_history"),
                () -> HistoryClient.open(this, selectedKingdom, selectedVillage));
        if (showInfo && info.hasUUID("next"))
            button(panelX, mapBottom - 20, panelWidth, t("more_members"),
                    () -> queue.add(new Pending("INFO", selectedKingdom, info.getUUID("next"), generation)));
    }
    private void buildInfo() {
        if (info.isEmpty()) {
            if (selectedVillage != null && sites.containsKey(selectedVillage)) {
                var site = sites.get(selectedVillage);
                line(com.millenairekingdoms.localization.PublicText.of("%s", site.getString("name")));
                line(t("independent"));
                line(com.millenairekingdoms.localization.PublicText.of("%s", site.getString("typeName")));
            } else
                line(t("select"));
            return;
        }
        line(com.millenairekingdoms.localization.PublicText.of("%s", info.getString("name")));
        line(t("culture", ClientText.culture(info.getString("culture"), info.getString("cultureName"))));
        line(Component.translatable("millenairekingdoms.gui.personality",
                Component.translatable("millenairekingdoms.gui.personality." + info.getString("ethos"))));
        line(info.contains("founded") ? ChronicleScreen.t("founded", info.getLong("founded"))
                                      : ChronicleScreen.t("founding_unknown"));
        if (info.getBoolean("fallen"))
            line(ChronicleScreen.t("fallen"));
        else {
            line(t("capital", info.getString("capital")));
            line(t("members", info.getInt("memberCount")));
            line(info.getString("ruler").isBlank() ? t("npc_government") : t("ruler", info.getString("ruler")));
            line(info.getBoolean("war") ? t("war", info.getString("opponent")) : t("peace"));
            if (info.contains("suzerainName")) {
                line(t("suzerain", info.getString("suzerainName"), info.getInt("tributePercent")));
                int loy = info.getInt("vassalLoyalty");
                line(info.getBoolean("tributeWithheld")
                        ? tf("vassal_loyalty_withheld", "Loyalty: %s/100 (tribute halted)", loy)
                        : tf("vassal_loyalty", "Loyalty: %s/100", loy));
            }
            for (var raw : info.getList("vassals", 10)) {
                var v = (CompoundTag) raw;
                int loy = v.getInt("vassalLoyalty");
                line(v.getBoolean("tributeWithheld")
                        ? tf("vassal_entry_withheld", "%s (%s%% · %s/100 halted)",
                                v.getString("vassalName"), v.getInt("tributePercent"), loy)
                        : tf("vassal_entry_loyalty", "%s (%s%% · %s/100)",
                                v.getString("vassalName"), v.getInt("tributePercent"), loy));
            }
            for (var raw : info.getList("pacts", 10)) {
                var p = (CompoundTag) raw;
                line(t("pact_entry", p.getString("allyName"), p.getLong("expiresDay")));
            }
            UUID infoId = info.hasUUID("id") ? info.getUUID("id") : null;
            for (var raw : info.getList("claims", 10)) {
                var c = (CompoundTag) raw;
                if (infoId != null && c.hasUUID("claimant") && infoId.equals(c.getUUID("claimant"))) {
                    line(t("claim_entry", c.getString("targetName"), c.getLong("expiresDay")));
                }
            }
            if (info.getBoolean("economicRights")) {
                line(t("income", info.getLong("income")));
                line(t("owed", info.getLong("owed")));
                line(info.getBoolean("storageLoaded") ? t("treasury", info.getLong("treasury"))
                                                      : t("storage_unloaded"));
            }
            for (var raw : info.getList("members", 10)) {
                var member = (CompoundTag) raw;
                rows.add(com.millenairekingdoms.localization.PublicText.of("%s", member.getString("name")), 0xFF493321,
                        false, () -> {
                            centerX = member.getInt("x");
                            centerZ = member.getInt("z");
                            selectedVillage = member.getUUID("id");
                        });
                rows.addWrapped(font,
                        com.millenairekingdoms.localization.PublicText.of("%s", member.getString("typeName")),
                        0xFF705237);
            }
        }
    }
    private void line(Component text) {
        rows.addWrapped(font, text, 0xFF493321);
    }
    private Button button(int x, int y, int w, Component text, Runnable action) {
        return addRenderableWidget(Button.builder(text, b -> action.run()).bounds(x, y, Math.max(20, w), 18).build());
    }
    private void selectKingdom(UUID id, boolean center) {
        selectedKingdom = id;
        selectedVillage = null;
        info = new CompoundTag();
        showInfo = true;
        if (center) {
            var capital = sites.values()
                                  .stream()
                                  .filter(s -> s.hasUUID("kingdom") && s.getUUID("kingdom").equals(id))
                                  .sorted(Comparator.comparing(s -> !s.getBoolean("capital")))
                                  .findFirst()
                                  .orElse(null);
            if (capital != null) {
                centerX = capital.getInt("x");
                centerZ = capital.getInt("z");
            }
        }
        queue.add(new Pending("INFO", id, null, generation));
        rebuildWidgets();
    }
    private float sx(double x) {
        return (float) ((mapLeft + mapRight) / 2.0 + (x - centerX) * zoom);
    }
    private float sy(double z) {
        return (float) ((mapTop + mapBottom) / 2.0 + (z - centerZ) * zoom);
    }
    private double wx(double x) {
        return centerX + (x - (mapLeft + mapRight) / 2.0) / zoom;
    }
    private double wz(double y) {
        return centerZ + (y - (mapTop + mapBottom) / 2.0) / zoom;
    }
    private boolean inside(double x, double y) {
        return x >= mapLeft && x < mapRight && y >= mapTop && y < mapBottom;
    }
    private CompoundTag hover(double x, double y) {
        if (!inside(x, y))
            return null;
        CompoundTag nearest = null;
        double best = 144;
        for (var site : sites.values()) {
            double dx = sx(site.getInt("x")) - x, dy = sy(site.getInt("z")) - y, d = dx * dx + dy * dy;
            if (d < best) {
                best = d;
                nearest = site;
            }
        }
        return nearest;
    }
    private void markTileFailed(String spec) {
        if (spec == null)
            return;
        String[] parts = spec.split(",", -1);
        if (parts.length != 5)
            return;
        try {
            int minX = Integer.parseInt(parts[0]);
            int minZ = Integer.parseInt(parts[1]);
            failedTerrainTiles.add(new TileKey(Math.floorDiv(minX, AtlasTerrain.FIXED_TILE_BLOCKS),
                    Math.floorDiv(minZ, AtlasTerrain.FIXED_TILE_BLOCKS)));
        } catch (NumberFormatException ignored) {}
    }
    private TileKey nextMissingTerrainTile() {
        int tileBlocks = AtlasTerrain.FIXED_TILE_BLOCKS;
        int centerTx = Math.floorDiv((int) Math.floor(centerX), tileBlocks);
        int centerTz = Math.floorDiv((int) Math.floor(centerZ), tileBlocks);
        int minTx = Math.max(centerTx - MAX_FETCH_TILE_RADIUS,
                Math.floorDiv((int) Math.floor(wx(mapLeft)), tileBlocks));
        int maxTx = Math.min(centerTx + MAX_FETCH_TILE_RADIUS,
                Math.floorDiv((int) Math.floor(wx(mapRight)), tileBlocks));
        int minTz = Math.max(centerTz - MAX_FETCH_TILE_RADIUS,
                Math.floorDiv((int) Math.floor(wz(mapTop)), tileBlocks));
        int maxTz = Math.min(centerTz + MAX_FETCH_TILE_RADIUS,
                Math.floorDiv((int) Math.floor(wz(mapBottom)), tileBlocks));
        long limit = AtlasTerrain.MAX_COORD - tileBlocks;
        TileKey best = null;
        long bestDistSq = Long.MAX_VALUE;
        for (int tz = minTz; tz <= maxTz; tz++) {
            long worldZ = (long) tz * tileBlocks;
            if (Math.abs(worldZ) > limit)
                continue;
            for (int tx = minTx; tx <= maxTx; tx++) {
                long worldX = (long) tx * tileBlocks;
                if (Math.abs(worldX) > limit)
                    continue;
                TileKey key = new TileKey(tx, tz);
                if (terrainTiles.containsKey(key) || failedTerrainTiles.contains(key))
                    continue;
                long dx = tx - centerTx;
                long dz = tz - centerTz;
                long d2 = dx * dx + dz * dz;
                if (best == null || d2 < bestDistSq
                        || (d2 == bestDistSq && (tx < best.tx() || (tx == best.tx() && tz < best.tz())))) {
                    best = key;
                    bestDistSq = d2;
                }
            }
        }
        return best;
    }
    private void rebuildInfluenceIndex() {
        List<AtlasInfluence.OwnerStyle> styles = new ArrayList<>();
        styles.add(new AtlasInfluence.OwnerStyle(0, 0)); // index 0 = unclaimed
        Map<UUID, Short> kingdomOwners = new HashMap<>();
        List<UUID> kingdomIds = sites.values().stream()
                .filter(s -> s.hasUUID("kingdom"))
                .map(s -> s.getUUID("kingdom"))
                .distinct()
                .sorted()
                .toList();
        Map<UUID, CompoundTag> sampleByKingdom = new HashMap<>();
        for (var s : sites.values()) {
            if (s.hasUUID("kingdom"))
                sampleByKingdom.putIfAbsent(s.getUUID("kingdom"), s);
        }
        for (UUID kid : kingdomIds) {
            if (styles.size() >= Short.MAX_VALUE)
                break;
            CompoundTag sample = sampleByKingdom.get(kid);
            boolean hasSuz = sample.contains("suzerainColor", net.minecraft.nbt.Tag.TAG_INT);
            int suzColor = hasSuz ? sample.getInt("suzerainColor") : 0;
            short id = (short) styles.size();
            kingdomOwners.put(kid, id);
            styles.add(AtlasInfluence.styleFor(sample.getInt("politicalColor"), hasSuz, suzColor, false));
        }

        List<AtlasInfluence.Site> builtSites = new ArrayList<>(sites.size());
        List<CompoundTag> sortedSites = sites.values().stream()
                .sorted(Comparator.comparing(s -> s.getUUID("id")))
                .toList();
        for (var s : sortedSites) {
            short ownerId;
            int budget;
            if (s.hasUUID("kingdom")) {
                Short mapped = kingdomOwners.get(s.getUUID("kingdom"));
                if (mapped == null)
                    continue;
                ownerId = mapped;
                budget = s.getBoolean("capital") ? AtlasInfluence.CAPITAL_BUDGET : AtlasInfluence.MEMBER_BUDGET;
            } else {
                if (styles.size() >= Short.MAX_VALUE)
                    continue;
                ownerId = (short) styles.size();
                styles.add(AtlasInfluence.styleFor(s.getInt("politicalColor"), false, 0, true));
                budget = AtlasInfluence.INDEPENDENT_BUDGET;
            }
            builtSites.add(new AtlasInfluence.Site(s.getInt("x"), s.getInt("z"), ownerId, budget));
        }
        influenceStyles = styles;
        influenceSites = builtSites;
        influenceTiles.clear();
        influenceRevision = revision;
        influenceDimension = dimension;
    }
    private byte sampleCachedTerrain(int worldCellX, int worldCellZ) {
        int cellsPerSide = AtlasTerrain.FIXED_TILE_CELLS;
        int tx = Math.floorDiv(worldCellX, cellsPerSide);
        int tz = Math.floorDiv(worldCellZ, cellsPerSide);
        TerrainTile t = terrainTiles.get(new TileKey(tx, tz));
        if (t == null)
            return AtlasTerrain.PLAINS;
        int lc = Math.floorMod(worldCellX, cellsPerSide);
        int lr = Math.floorMod(worldCellZ, cellsPerSide);
        return t.cells()[lr * cellsPerSide + lc];
    }
    private static byte blockBorderMask(AtlasInfluence.InfluenceTile inf, int cellsPerSide,
            int r, int c, int stride, short ownerId) {
        if (stride == 1)
            return inf.border()[r * cellsPerSide + c];
        byte mask = 0;
        int rEnd = Math.min(cellsPerSide, r + stride);
        int cEnd = Math.min(cellsPerSide, c + stride);
        for (int cc = c; cc < cEnd; cc++) {
            if (inf.owner()[r * cellsPerSide + cc] == ownerId
                    && (inf.border()[r * cellsPerSide + cc] & AtlasInfluence.BORDER_N) != 0)
                mask |= AtlasInfluence.BORDER_N;
            if (inf.owner()[(rEnd - 1) * cellsPerSide + cc] == ownerId
                    && (inf.border()[(rEnd - 1) * cellsPerSide + cc] & AtlasInfluence.BORDER_S) != 0)
                mask |= AtlasInfluence.BORDER_S;
        }
        for (int rr = r; rr < rEnd; rr++) {
            if (inf.owner()[rr * cellsPerSide + c] == ownerId
                    && (inf.border()[rr * cellsPerSide + c] & AtlasInfluence.BORDER_W) != 0)
                mask |= AtlasInfluence.BORDER_W;
            if (inf.owner()[rr * cellsPerSide + (cEnd - 1)] == ownerId
                    && (inf.border()[rr * cellsPerSide + (cEnd - 1)] & AtlasInfluence.BORDER_E) != 0)
                mask |= AtlasInfluence.BORDER_E;
        }
        return mask;
    }
    private static int tileRenderStride(int step, double currentZoom) {
        int raw = Math.max(1, (int) Math.floor(0.9 / (step * Math.max(0.001, currentZoom))));
        for (int d : new int[] {1, 2, 3, 4, 6, 8, 12, 16}) {
            if (raw <= d)
                return d;
        }
        return 16;
    }
    private static boolean inTriangle(double px, double py, double ax, double ay, double bx, double by,
            double cx, double cy) {
        double d1 = (px - bx) * (ay - by) - (ax - bx) * (py - by);
        double d2 = (px - cx) * (by - cy) - (bx - cx) * (py - cy);
        double d3 = (px - ax) * (cy - ay) - (cx - ax) * (py - ay);
        boolean hasNeg = (d1 < 0.0) || (d2 < 0.0) || (d3 < 0.0);
        boolean hasPos = (d1 > 0.0) || (d2 > 0.0) || (d3 > 0.0);
        return !(hasNeg && hasPos);
    }
    private static void drawPlayerArrow(GuiGraphics g, int cx, int cy, double dx, double dy) {
        double tipX = dx * 7.5, tipY = dy * 7.5;
        double leftX = -dx * 5.0 - dy * 4.8, leftY = -dy * 5.0 + dx * 4.8;
        double notchX = -dx * 2.2, notchY = -dy * 2.2;
        double rightX = -dx * 5.0 + dy * 4.8, rightY = -dy * 5.0 - dx * 4.8;
        final int r = 9;
        final int size = r * 2 + 1;
        boolean[][] mask = new boolean[size][size];
        for (int py = -r; py <= r; py++) {
            for (int px = -r; px <= r; px++) {
                boolean hit = inTriangle(px, py, tipX, tipY, leftX, leftY, notchX, notchY)
                        || inTriangle(px, py, tipX, tipY, notchX, notchY, rightX, rightY);
                mask[py + r][px + r] = hit;
            }
        }
        for (int iy = 0; iy < size; iy++) {
            for (int ix = 0; ix < size; ix++) {
                int gx = cx + ix - r;
                int gy = cy + iy - r;
                if (mask[iy][ix]) {
                    g.fill(gx, gy, gx + 1, gy + 1, 0xFFE63946);
                } else {
                    boolean border = false;
                    for (int ny = Math.max(0, iy - 1); ny <= Math.min(size - 1, iy + 1) && !border; ny++) {
                        for (int nx = Math.max(0, ix - 1); nx <= Math.min(size - 1, ix + 1); nx++) {
                            if (mask[ny][nx]) {
                                border = true;
                                break;
                            }
                        }
                    }
                    if (border)
                        g.fill(gx, gy, gx + 1, gy + 1, 0xFF14110E);
                }
            }
        }
        g.fill(cx - 1, cy - 1, cx + 1, cy + 1, 0xFFFFFFFF);
    }
    private boolean playerVisibleOnMap() {
        return minecraft != null && minecraft.player != null && minecraft.level != null
                && minecraft.level.dimension().location().toString().equals(dimension)
                && inside(sx(minecraft.player.getX()), sy(minecraft.player.getZ()));
    }
    @Override
    public void renderBackground(GuiGraphics g, int mx, int my, float tick) {
        g.fill(0, 0, width, height, 0xFFF0DDB0);
        g.fill(mapLeft, mapTop, mapRight, mapBottom, 0xFFCEC29E);
        g.enableScissor(mapLeft, mapTop, mapRight, mapBottom);
        if (!terrainTiles.isEmpty() && terrainDimension.equals(dimension)) {
            int step = AtlasTerrain.FIXED_TILE_STEP;
            int cellsPerSide = AtlasTerrain.FIXED_TILE_CELLS;
            int tileBlocks = AtlasTerrain.FIXED_TILE_BLOCKS;
            int stride = tileRenderStride(step, zoom);
            int visMinTx = Math.floorDiv((int) Math.floor(wx(mapLeft)), tileBlocks);
            int visMaxTx = Math.floorDiv((int) Math.floor(wx(mapRight)), tileBlocks);
            int visMinTz = Math.floorDiv((int) Math.floor(wz(mapTop)), tileBlocks);
            int visMaxTz = Math.floorDiv((int) Math.floor(wz(mapBottom)), tileBlocks);
            int computedThisFrame = 0;
            int borderPx = zoom >= 0.25 ? 2 : 1;
            boolean influenceReady = !influenceSites.isEmpty()
                    && influenceDimension.equals(dimension) && influenceRevision.equals(revision);
            for (int tz = visMinTz; tz <= visMaxTz; tz++) {
                for (int tx = visMinTx; tx <= visMaxTx; tx++) {
                    TileKey key = new TileKey(tx, tz);
                    TerrainTile tile = terrainTiles.get(key);
                    if (tile == null)
                        continue;
                    for (int r = 0; r < cellsPerSide; r += stride) {
                        int y0 = Math.round(sy((double) tile.minZ() + (long) r * step));
                        int y1 = Math.round(sy((double) tile.minZ() + (long) (r + stride) * step));
                        if (y1 <= mapTop || y0 >= mapBottom)
                            continue;
                        int clampedY0 = Math.max(mapTop, y0);
                        int clampedY1 = Math.min(mapBottom, y1);
                        if (clampedY1 <= clampedY0)
                            continue;
                        int rowOffset = r * cellsPerSide;
                        int c = 0;
                        while (c < cellsPerSide) {
                            byte cat = tile.cells()[rowOffset + c];
                            int runEnd = c + stride;
                            while (runEnd < cellsPerSide && tile.cells()[rowOffset + runEnd] == cat)
                                runEnd += stride;
                            int x0 = Math.round(sx((double) tile.minX() + (long) c * step));
                            int x1 = Math.round(sx((double) tile.minX() + (long) runEnd * step));
                            if (x1 > mapLeft && x0 < mapRight) {
                                int clampedX0 = Math.max(mapLeft, x0);
                                int clampedX1 = Math.min(mapRight, x1);
                                if (clampedX1 > clampedX0)
                                    g.fill(clampedX0, clampedY0, clampedX1, clampedY1, AtlasTerrain.color(cat));
                            }
                            c = runEnd;
                        }
                    }
                    if (!influenceReady)
                        continue;
                    AtlasInfluence.InfluenceTile inf = influenceTiles.get(key);
                    if (inf == null && computedThisFrame < 3) {
                        inf = AtlasInfluence.computeTile(tx, tz, influenceSites, this::sampleCachedTerrain);
                        influenceTiles.put(key, inf);
                        computedThisFrame++;
                    }
                    if (inf == null || inf.empty())
                        continue;
                    short[] owners = inf.owner();
                    for (int r = 0; r < cellsPerSide; r += stride) {
                        int y0 = Math.round(sy((double) tile.minZ() + (long) r * step));
                        int y1 = Math.round(sy((double) tile.minZ() + (long) (r + stride) * step));
                        if (y1 <= mapTop || y0 >= mapBottom)
                            continue;
                        int clampedY0 = Math.max(mapTop, y0);
                        int clampedY1 = Math.min(mapBottom, y1);
                        if (clampedY1 <= clampedY0)
                            continue;
                        int rowOffset = r * cellsPerSide;
                        int c = 0;
                        while (c < cellsPerSide) {
                            short oid = owners[rowOffset + c];
                            int runEnd = c + stride;
                            if (oid == 0) {
                                c = runEnd;
                                continue;
                            }
                            while (runEnd < cellsPerSide && owners[rowOffset + runEnd] == oid)
                                runEnd += stride;
                            int x0 = Math.round(sx((double) tile.minX() + (long) c * step));
                            int x1 = Math.round(sx((double) tile.minX() + (long) runEnd * step));
                            if (x1 > mapLeft && x0 < mapRight) {
                                int clampedX0 = Math.max(mapLeft, x0);
                                int clampedX1 = Math.min(mapRight, x1);
                                if (clampedX1 > clampedX0 && oid > 0 && oid < influenceStyles.size()) {
                                    g.fill(clampedX0, clampedY0, clampedX1, clampedY1,
                                            influenceStyles.get(oid).fillColor());
                                }
                            }
                            c = runEnd;
                        }
                    }
                    for (int r = 0; r < cellsPerSide; r += stride) {
                        int y0 = Math.round(sy((double) tile.minZ() + (long) r * step));
                        int y1 = Math.round(sy((double) tile.minZ() + (long) (r + stride) * step));
                        if (y1 <= mapTop || y0 >= mapBottom)
                            continue;
                        int clampedY0 = Math.max(mapTop, y0);
                        int clampedY1 = Math.min(mapBottom, y1);
                        if (clampedY1 <= clampedY0)
                            continue;
                        int rowOffset = r * cellsPerSide;
                        for (int c = 0; c < cellsPerSide; c += stride) {
                            short oid = owners[rowOffset + c];
                            if (oid <= 0 || oid >= influenceStyles.size())
                                continue;
                            byte mask = blockBorderMask(inf, cellsPerSide, r, c, stride, oid);
                            if (mask == 0)
                                continue;
                            int x0 = Math.round(sx((double) tile.minX() + (long) c * step));
                            int x1 = Math.round(sx((double) tile.minX() + (long) (c + stride) * step));
                            if (x1 <= mapLeft || x0 >= mapRight)
                                continue;
                            int clampedX0 = Math.max(mapLeft, x0);
                            int clampedX1 = Math.min(mapRight, x1);
                            if (clampedX1 <= clampedX0)
                                continue;
                            int bc = influenceStyles.get(oid).borderColor();
                            if ((mask & AtlasInfluence.BORDER_N) != 0)
                                g.fill(clampedX0, clampedY0, clampedX1, Math.min(clampedY1, clampedY0 + borderPx), bc);
                            if ((mask & AtlasInfluence.BORDER_S) != 0)
                                g.fill(clampedX0, Math.max(clampedY0, clampedY1 - borderPx), clampedX1, clampedY1, bc);
                            if ((mask & AtlasInfluence.BORDER_W) != 0)
                                g.fill(clampedX0, clampedY0, Math.min(clampedX1, clampedX0 + borderPx), clampedY1, bc);
                            if ((mask & AtlasInfluence.BORDER_E) != 0)
                                g.fill(Math.max(clampedX0, clampedX1 - borderPx), clampedY0, clampedX1, clampedY1, bc);
                        }
                    }
                }
            }
        }
        var labels = new AtlasLabels();
        var visible =
                sites.values()
                        .stream()
                        .filter(site -> inside(sx(site.getInt("x")), sy(site.getInt("z"))))
                        .sorted(Comparator.comparing((CompoundTag site) -> !site.getUUID("id").equals(selectedVillage))
                                        .thenComparing(site -> !site.getBoolean("capital"))
                                        .thenComparing(site -> site.getUUID("id")))
                        .toList();
        // Reserve every marker first. Labels cannot cover even low-zoom or independent markers.
        for (var site : visible) {
            int x = Math.round(sx(site.getInt("x"))), y = Math.round(sy(site.getInt("z")));
            labels.reserve(new AtlasLabels.Box(x - 12, y - 16, x + 12, y + 13));
        }
        boolean showPlayer = playerVisibleOnMap();
        int playerScreenX = 0, playerScreenY = 0;
        if (showPlayer) {
            playerScreenX = Math.round(sx(minecraft.player.getX()));
            playerScreenY = Math.round(sy(minecraft.player.getZ()));
            labels.reserve(new AtlasLabels.Box(
                    playerScreenX - 9, playerScreenY - 9, playerScreenX + 9, playerScreenY + 9));
        }
        for (var site : visible) {
            int x = Math.round(sx(site.getInt("x"))), y = Math.round(sy(site.getInt("z"))),
                color = site.getInt("politicalColor");
            boolean hasSuzerain = site.contains("suzerainColor", net.minecraft.nbt.Tag.TAG_INT);
            int suzColor = hasSuzerain ? site.getInt("suzerainColor") : color;
            boolean capital = site.getBoolean("capital"), selected = site.getUUID("id").equals(selectedVillage);
            if (zoom < .025 && !capital && !selected) {
                if (hasSuzerain)
                    fillDiagonalSquare(g, x - 3, y - 3, 6, suzColor, color);
                else
                    g.fill(x - 3, y - 3, x + 3, y + 3, color);
            } else {
                if (selected)
                    g.renderOutline(x - 12, y - 12, 24, 24, 0xFFFFFFFF);
                if (hasSuzerain)
                    fillDiagonalSquare(g, x - 10, y - 10, 20, suzColor, color);
                else
                    g.fill(x - 10, y - 10, x + 10, y + 10, color);
                g.renderOutline(x - 10, y - 10, 20, 20, 0xFF1C1915);
                var icon = ResourceLocation.tryParse(site.getString("icon"));
                g.renderItem(new ItemStack(icon != null && BuiltInRegistries.ITEM.containsKey(icon)
                                             ? BuiltInRegistries.ITEM.get(icon)
                                             : Items.MAP),
                        x - 8, y - 8);
                if (capital) {
                    g.fill(x - 6, y - 13, x + 6, y - 10, color);
                    g.fill(x - 6, y - 15, x - 4, y - 12, color);
                    g.fill(x - 1, y - 16, x + 1, y - 12, color);
                    g.fill(x + 4, y - 15, x + 6, y - 12, color);
                }
            }
        }
        if (showPlayer) {
            double rad = Math.toRadians(minecraft.player.getYRot());
            drawPlayerArrow(g, playerScreenX, playerScreenY, -Math.sin(rad), Math.cos(rad));
        }
        for (var site : visible) {
            boolean selected = site.getUUID("id").equals(selectedVillage);
            if (zoom < .025 && !site.getBoolean("capital") && !selected)
                continue;
            int x = Math.round(sx(site.getInt("x"))), y = Math.round(sy(site.getInt("z")));
            var name = font.plainSubstrByWidth(site.getString("name"), 150);
            var realm = font.plainSubstrByWidth(
                    site.hasUUID("kingdom") ? site.getString("kingdomName") : t("independent").getString(), 150);
            int w = Math.max(font.width(name), font.width(realm)) + 6;
            int left = x + 13, top = y - 10;
            if (left + w > mapRight)
                left = x - 13 - w;
            var box = new AtlasLabels.Box(left, top, left + w, top + 23);
            if (left < mapLeft || top < mapTop || left + w > mapRight || top + 23 > mapBottom || !labels.add(box))
                continue;
            g.fill(left, top, left + w, top + 23, 0xEB201D19);
            g.drawString(font, name, left + 3, top + 3, 0xFFF8EFDB, false);
            g.drawString(font, realm, left + 3, top + 13, site.getInt("politicalColor"), false);
        }
        if (!pin.isEmpty()) {
            int x = Math.round(sx(pin.getInt("x"))), y = Math.round(sy(pin.getInt("z")));
            g.renderOutline(x - 12, y - 12, 24, 24, 0xFFFFFF66);
            g.drawCenteredString(
                    font, t("historical_pin", pin.getString("name"), pin.getLong("day")), x, y + 14, 0xFFFFFF66);
        }
        g.disableScissor();
        g.renderOutline(mapLeft, mapTop, mapRight - mapLeft, mapBottom - mapTop, 0xFF62442B);
    }
    @Override
    public void render(GuiGraphics g, int mx, int my, float tick) {
        super.render(g, mx, my, tick);
        g.drawString(font,
                net.minecraft.locale.Language.getInstance().getVisualOrder(
                        font.substrByWidth(title, Math.max(10, width - 16))),
                8, 30, 0xFF493321, false);
        g.drawString(font, font.plainSubstrByWidth(ChronicleScreen.t("current_map").getString(), width - 16), 8,
                height - 17, 0xFF493321, false);
        if (!status.equals("ready"))
            g.drawString(font, t(status), mapLeft + 8, mapTop + 8, 0xFF493321, false);
        if (rows != null)
            rows.render(g, font, mx, my);
        var hovered = hover(mx, my);
        if (hovered != null) {
            List<Component> tip = new ArrayList<>();
            tip.add(com.millenairekingdoms.localization.PublicText.of("%s", hovered.getString("name")));
            tip.add(hovered.hasUUID("kingdom")
                    ? Component.literal(hovered.getString("kingdomName")).withColor(hovered.getInt("politicalColor"))
                    : t("independent"));
            if (hovered.contains("suzerainName")) {
                tip.add(tf("vassal_of", "Vassal of %s (Loyalty %s/100)",
                        hovered.getString("suzerainName"), hovered.getInt("vassalLoyalty"))
                        .copy().withColor(hovered.getInt("suzerainColor")));
            }
            tip.add(com.millenairekingdoms.localization.PublicText.of("%s", hovered.getString("typeName")));
            tip.add(t(hovered.getBoolean("capital") ? "capital_marker" : "village_marker"));
            g.renderTooltip(font, tip, Optional.empty(), mx, my);
        } else if (inside(mx, my) && playerVisibleOnMap()) {
            int px = Math.round(sx(minecraft.player.getX()));
            int py = Math.round(sy(minecraft.player.getZ()));
            int dx = px - mx;
            int dy = py - my;
            if (dx * dx + dy * dy <= 100) {
                var pos = minecraft.player.blockPosition();
                g.renderTooltip(font, List.of(
                        Component.literal(minecraft.player.getName().getString()),
                        Component.literal("X: " + pos.getX() + ", Z: " + pos.getZ())),
                        Optional.empty(), mx, my);
            }
        }
    }
    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (super.mouseClicked(x, y, button))
            return true;
        if (button == 0 && rows != null && rows.click(x, y))
            return true;
        if (button == 0 && inside(x, y)) {
            var hovered = hover(x, y);
            if (hovered != null) {
                UUID village = hovered.getUUID("id");
                if (hovered.hasUUID("kingdom"))
                    selectKingdom(hovered.getUUID("kingdom"), false);
                else {
                    selectedKingdom = null;
                    info = new CompoundTag();
                    showInfo = true;
                }
                selectedVillage = village;
                rebuildWidgets();
            } else {
                dragging = true;
            }
            return true;
        }
        return false;
    }
    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (button == 0 && dragging) {
            centerX -= dx / zoom;
            centerZ -= dy / zoom;
            return true;
        }
        return super.mouseDragged(x, y, button, dx, dy);
    }
    @Override
    public boolean mouseReleased(double x, double y, int button) {
        dragging = false;
        return super.mouseReleased(x, y, button);
    }
    @Override
    public boolean mouseScrolled(double x, double y, double dx, double dy) {
        if (rows != null && rows.scroll(x, y, dy))
            return true;
        if (inside(x, y)) {
            double beforeX = wx(x), beforeZ = wz(y);
            zoom = Math.max(.01, Math.min(4, zoom * Math.pow(1.2, dy)));
            centerX = beforeX - (x - (mapLeft + mapRight) / 2.0) / zoom;
            centerZ = beforeZ - (y - (mapTop + mapBottom) / 2.0) / zoom;
            return true;
        }
        return super.mouseScrolled(x, y, dx, dy);
    }
    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }
    Screen previous() {
        return parent;
    }
    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
