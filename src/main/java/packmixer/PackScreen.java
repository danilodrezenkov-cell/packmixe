package packmixer;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.NativeImage;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.repository.PackRepository;

public class PackScreen extends Screen {
    private record Category(String title, Predicate<PackLib.Group> test) { }
    private record Thumb(Identifier id, int width, int frame, int height) { }
    private record Hit(int x, int y, int w, int h, Runnable action) { }

    private static final int PANEL = 0xE0393642, CARD = 0xFF4B4854, HOVER = 0xFF5D5A68,
        GREEN = 0xFF3FA556, LIGHT = 0xFF7CE59A, WHITE = 0xFFFFFFFF, GRAY = 0xFFB4B1BE;

    private static Category item(String title, String regex) {
        Pattern p = Pattern.compile(regex);
        return new Category(title, g -> g.category.equals("item") && p.matcher(g.name).find());
    }
    private static Category kind(String title, String kind) {
        return new Category(title, g -> g.category.equals(kind));
    }
    // the first matching category wins
    private static final List<Category> CATEGORIES = List.of(
        item("Талисманы", "totem"),
        new Category("Броня", g -> (g.category.equals("entity") && g.name.contains("equipment"))
            || (g.category.equals("item") && g.name.contains("elytra"))),
        item("Мечи", "sword"),
        item("Булава", "mace"),
        item("Копья", "spear|trident"),
        item("Инструменты", "pickaxe|_axe|shovel|hoe"),
        kind("Предметы", "item"),
        new Category("Блеск чар", g -> g.name.contains("glint")),
        new Category("Инвентарь", g -> g.name.equals(" инвентарь")),
        kind("Меню", "gui"),
        kind("Небо", "sky"),
        kind("Частицы", "particle"),
        kind("Блоки", "block"),
        kind("Мобы", "entity"),
        kind("Звуки", "sound"),
        kind("Прочее", "other"));
    private static final int CONFIGS = CATEGORIES.size();

    private static final Path CONFIG = FabricLoader.getInstance().getConfigDir().resolve("packmixer.json");
    private static int category, itemPage, scroll;
    private static String current;

    private PackLib lib;
    private final Map<String, String> selection = new TreeMap<>();
    private final Map<String, Map<String, String>> presets = new LinkedHashMap<>();
    private final Map<String, Thumb> thumbs = new HashMap<>();
    private final List<Hit> hits = new ArrayList<>();
    private int textures;

    public PackScreen() {
        super(Component.literal("Pack Mixer"));
    }

    // ---------------- config ----------------

    private static void readMap(JsonObject from, Map<String, String> to) {
        for (Map.Entry<String, JsonElement> e : from.entrySet()) to.put(e.getKey(), e.getValue().getAsString());
    }

    private void load() {
        lib = new PackLib();
        try {
            lib.scan(minecraft.getResourcePackDirectory());
            if (!Files.exists(CONFIG)) return;
            JsonObject root = JsonParser.parseString(Files.readString(CONFIG)).getAsJsonObject();
            if (!root.has("current")) { readMap(root, selection); return; } // old format
            readMap(root.getAsJsonObject("current"), selection);
            for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("presets").entrySet()) {
                Map<String, String> m = new TreeMap<>();
                readMap(e.getValue().getAsJsonObject(), m);
                presets.put(e.getKey(), m);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void save() {
        try {
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("current", selection);
            root.put("presets", presets);
            Files.writeString(CONFIG, new Gson().toJson(root));
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void newPreset() {
        if (selection.isEmpty()) return;
        int n = 1;
        while (presets.containsKey("Конфиг " + n)) n++;
        presets.put("Конфиг " + n, new TreeMap<>(selection));
        save();
    }

    // ---------------- drawing helpers ----------------

    private static void round(GuiGraphics g, int x, int y, int w, int h, int color) {
        g.fill(x + 2, y, x + w - 2, y + 1, color);
        g.fill(x + 1, y + 1, x + w - 1, y + 2, color);
        g.fill(x, y + 2, x + w, y + h - 2, color);
        g.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, color);
        g.fill(x + 2, y + h - 1, x + w - 2, y + h, color);
    }

    private static String clean(String text) {
        return text.replaceAll("§.", "").replace("!", "").replaceAll("^_+.?_", "").trim();
    }

    private static String shortName(String name) {
        return name.substring(name.lastIndexOf('/') + 1).trim();
    }

    private void text(GuiGraphics g, String s, int x, int y, int w, int color) {
        g.drawString(font, font.plainSubstrByWidth(s, w), x, y, color);
    }

    private boolean over(int mx, int my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    private void button(GuiGraphics g, int mx, int my, String label, int x, int y, int w, int h, int color, Runnable action) {
        round(g, x, y, w, h, over(mx, my, x, y, w, h) && color != GREEN ? HOVER : color);
        String s = font.plainSubstrByWidth(label, w - 4);
        g.drawString(font, s, x + (w - font.width(s)) / 2, y + (h - 8) / 2, WHITE);
        hits.add(new Hit(x, y, w, h, action));
    }

    // ---------------- layout ----------------

    private List<String> keys() {
        List<String> out = new ArrayList<>();
        lib.groups.forEach((key, g) -> {
            for (int i = 0; i < CATEGORIES.size(); i++) {
                if (CATEGORIES.get(i).test().test(g)) {
                    if (i == category) out.add(key);
                    break;
                }
            }
        });
        return out;
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float delta) {
        if (lib == null) load();
        hits.clear();
        g.fill(0, 0, width, height, 0x80100E16);

        int w = Math.min(width - 8, 460), h = Math.min(height - 8, 270);
        int left = (width - w) / 2, top = (height - h) / 2;
        int side = 82, right = 92;
        int midX = left + side + 4, midW = w - side - right - 8, rightX = left + w - right;

        round(g, left, top, side, h, PANEL);
        round(g, midX, top, midW, h, PANEL);
        round(g, rightX, top, right, h, PANEL);

        text(g, "✦ Pack Mixer", left + 7, top + 6, side - 8, LIGHT);
        int step = Math.min(16, (h - 22) / (CONFIGS + 1));
        for (int i = 0; i <= CONFIGS; i++) {
            int n = i, y = top + 19 + i * step;
            String title = i == CONFIGS ? "★ Конфиги" : CATEGORIES.get(i).title();
            boolean active = i == category;
            if (active || over(mx, my, left + 3, y, side - 6, step)) round(g, left + 3, y, side - 6, step, active ? GREEN : HOVER);
            text(g, title, left + 8, y + (step - 8) / 2, side - 14, active ? WHITE : GRAY);
            hits.add(new Hit(left + 3, y, side - 6, step, () -> { category = n; itemPage = 0; scroll = 0; current = null; }));
        }

        if (lib.packs.isEmpty()) text(g, "Положите паки в resourcepacks", midX + 8, top + 10, midW - 12, 0xFFFF8080);
        else if (category == CONFIGS) drawConfigs(g, mx, my, midX, top, midW, h);
        else drawItems(g, mx, my, midX, top, midW, h);

        drawChosen(g, mx, my, rightX, top, right, h);
    }

    private void drawConfigs(GuiGraphics g, int mx, int my, int x, int top, int w, int h) {
        text(g, "Мои конфиги", x + 8, top + 7, w - 12, WHITE);
        button(g, mx, my, "+ Строить конфиг", x + 8, top + 20, Math.min(130, w - 16), 18, GREEN, this::newPreset);
        if (selection.isEmpty()) text(g, "Сначала выберите вещи", x + 8, top + 42, w - 12, GRAY);
        int rows = Math.max(1, (h - 58) / 22);
        List<String> names = new ArrayList<>(presets.keySet());
        scroll = Math.max(0, Math.min(scroll, names.size() - rows));
        for (int i = scroll; i < Math.min(names.size(), scroll + rows); i++) {
            String name = names.get(i);
            int y = top + 54 + (i - scroll) * 22;
            button(g, mx, my, name + "  (" + presets.get(name).size() + ")", x + 8, y, w - 40, 19, CARD, () -> {
                selection.clear();
                selection.putAll(presets.get(name));
                apply();
            });
            button(g, mx, my, "✖", x + w - 28, y, 20, 19, 0xFF7A3B45, () -> { presets.remove(name); save(); });
        }
    }

    private void drawItems(GuiGraphics g, int mx, int my, int x, int top, int w, int h) {
        List<String> keys = keys();
        if (keys.isEmpty()) {
            text(g, "В ваших паках этого нет", x + 8, top + 8, w - 12, GRAY);
            current = null;
            return;
        }
        if (!keys.contains(current)) current = keys.get(0);

        // chips with the things of this category, three per row, two rows per page
        int cols = Math.max(2, (w - 12) / 70), perPage = cols * 2;
        int pages = (keys.size() + perPage - 1) / perPage;
        itemPage = Math.floorMod(itemPage, pages);
        int chipW = (w - 12) / cols;
        for (int i = itemPage * perPage; i < Math.min(keys.size(), (itemPage + 1) * perPage); i++) {
            String key = keys.get(i);
            int n = i - itemPage * perPage;
            int cx = x + 6 + n % cols * chipW, cy = top + 6 + n / cols * 16;
            button(g, mx, my, shortName(lib.groups.get(key).name), cx, cy, chipW - 3, 14,
                key.equals(current) ? GREEN : CARD, () -> { current = key; scroll = 0; });
            if (selection.containsKey(key)) g.fill(cx + 2, cy + 2, cx + 5, cy + 5, LIGHT);
        }
        if (pages > 1) {
            button(g, mx, my, "<", x + 6, top + 39, 18, 12, CARD, () -> itemPage--);
            text(g, (itemPage + 1) + " / " + pages, x + 30, top + 41, 60, GRAY);
            button(g, mx, my, ">", x + 80, top + 39, 18, 12, CARD, () -> itemPage++);
        }

        List<String> options = new ArrayList<>();
        options.add(null); // vanilla
        options.addAll(lib.groups.get(current).sources.keySet());
        int gridY = top + 55, gCols = Math.max(1, (w - 10) / 50), gRows = Math.max(1, (h - 59) / 56);
        int maxScroll = Math.max(0, (options.size() + gCols - 1) / gCols - gRows);
        scroll = Math.max(0, Math.min(scroll, maxScroll));
        for (int i = scroll * gCols; i < Math.min(options.size(), (scroll + gRows) * gCols); i++) {
            String pack = options.get(i);
            int n = i - scroll * gCols;
            int cx = x + 6 + n % gCols * 50, cy = gridY + n / gCols * 56;
            boolean selected = Objects.equals(selection.get(current), pack);
            if (selected) round(g, cx - 1, cy - 1, 48, 55, LIGHT);
            round(g, cx, cy, 46, 53, over(mx, my, cx, cy, 46, 53) ? HOVER : CARD);
            Thumb t = pack == null ? null : thumb(pack);
            if (t != null) draw(g, t, cx + 7, cy + 4, 32);
            else text(g, "—", cx + 20, cy + 16, 10, GRAY);
            text(g, pack == null ? "обычная" : clean(pack), cx + 3, cy + 41, 41, WHITE);
            hits.add(new Hit(cx, cy, 46, 53, () -> {
                if (pack == null) selection.remove(current); else selection.put(current, pack);
                save();
            }));
        }
        if (maxScroll > 0) text(g, "колесо мыши ↕", x + w - 80, top + 41, 76, GRAY);
    }

    private void drawChosen(GuiGraphics g, int mx, int my, int x, int top, int w, int h) {
        text(g, "Выбрано", x + 7, top + 6, w - 10, GRAY);
        if (minecraft.player != null) {
            InventoryScreen.renderEntityInInventoryFollowsMouse(g, x + 6, top + 18, x + w - 6, top + h - 106,
                Math.max(20, (h - 130) / 3), 0.0625F, mx, my, minecraft.player);
        }
        if (current != null && lib.groups.containsKey(current) && category != CONFIGS) {
            String chosen = selection.get(current);
            Thumb t = chosen == null || !lib.groups.get(current).sources.containsKey(chosen) ? null : thumb(chosen);
            if (t != null) draw(g, t, x + w / 2 - 12, top + h - 102, 24);
            text(g, shortName(lib.groups.get(current).name), x + 7, top + h - 74, w - 10, WHITE);
            text(g, chosen == null ? "обычная" : clean(chosen), x + 7, top + h - 63, w - 10, LIGHT);
            button(g, mx, my, "Всю категорию", x + 5, top + h - 50, w - 10, 14, CARD, () -> {
                if (chosen == null) return;
                for (String key : keys()) if (lib.groups.get(key).sources.containsKey(chosen)) selection.put(key, chosen);
                save();
            });
        }
        button(g, mx, my, "Сбросить всё", x + 5, top + h - 34, w - 10, 13, CARD, () -> { selection.clear(); save(); });
        button(g, mx, my, "Готово ✚", x + 5, top + h - 19, w - 10, 15, GREEN, this::apply);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        for (Hit hit : new ArrayList<>(hits)) {
            if (over((int) event.x(), (int) event.y(), hit.x(), hit.y(), hit.w(), hit.h())) {
                hit.action().run();
                return true;
            }
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double sx, double sy) {
        scroll -= (int) Math.signum(sy);
        return true;
    }

    // ---------------- pictures ----------------

    private Thumb thumb(String pack) {
        PackLib.Group g = lib.groups.get(current);
        String key = pack + "|" + current;
        if (thumbs.containsKey(key)) return thumbs.get(key);
        Thumb result = null;
        Set<String> files = g.sources.get(pack);
        String last = shortName(g.name);
        String file = files.stream().filter(f -> f.endsWith("/" + last + ".png")).findFirst()
            .orElse(files.stream().filter(f -> f.contains("/item/") && f.endsWith("chestplate.png")).findFirst()
            .orElse(files.stream().filter(f -> f.endsWith(".png")).findFirst().orElse(null)));
        if (file != null) {
            try {
                NativeImage image = NativeImage.read(new ByteArrayInputStream(lib.packs.get(pack).read(file)));
                Identifier id = Identifier.fromNamespaceAndPath("packmixer", "thumb/" + textures++);
                minecraft.getTextureManager().register(id, new DynamicTexture(id::toString, image));
                int w = image.getWidth(), h = image.getHeight();
                result = new Thumb(id, w, h > w && h % w == 0 ? w : h, h);
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
        thumbs.put(key, result);
        return result;
    }

    private void draw(GuiGraphics graphics, Thumb t, int x, int y, int size) {
        int w = size, h = size;
        if (t.width() > t.frame()) h = Math.max(1, size * t.frame() / t.width());
        else w = Math.max(1, size * t.width() / t.frame());
        graphics.blit(RenderPipelines.GUI_TEXTURED, t.id(), x + (size - w) / 2, y + (size - h) / 2,
            0, 0, w, h, t.width(), t.frame(), t.width(), t.height());
    }

    // ---------------- applying ----------------

    private void apply() {
        try {
            save();
            Path dir = minecraft.getResourcePackDirectory();
            PackRepository repo = minecraft.getResourcePackRepository();
            // alternate between two names: the loaded zip is locked on Windows
            String old = repo.getSelectedIds().contains("file/" + PackLib.OUTPUT + "A.zip") ? "A" : "B";
            String name = PackLib.OUTPUT + (old.equals("A") ? "B" : "A") + ".zip";
            repo.removePack("file/" + name);
            if (!selection.isEmpty()) lib.build(selection, dir.resolve(name));
            repo.removePack("file/" + PackLib.OUTPUT + old + ".zip");
            repo.reload();
            if (!selection.isEmpty()) repo.addPack("file/" + name);
            List<String> before = new ArrayList<>(minecraft.options.resourcePacks);
            onClose();
            minecraft.options.updateResourcePacks(repo);
            if (before.equals(minecraft.options.resourcePacks)) minecraft.reloadResourcePacks();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    @Override
    public void removed() {
        if (lib != null) lib.close();
        lib = null;
        thumbs.values().forEach(t -> { if (t != null) minecraft.getTextureManager().release(t.id()); });
        thumbs.clear();
        hits.clear();
        selection.clear();
        presets.clear();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
