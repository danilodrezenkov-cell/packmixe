package packmixer;

import com.google.gson.Gson;
import com.mojang.blaze3d.platform.NativeImage;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.repository.PackRepository;

public class PackScreen extends Screen {
    private record Category(String title, Predicate<PackLib.Group> test) { }
    private record Thumb(Identifier id, int width, int frame, int height) { }
    private record Card(int x, int y, String pack) { }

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
        new Category("Броня", g -> (g.category.equals("item") && g.name.matches(".*(helmet|chestplate|leggings|boots|elytra).*"))
            || (g.category.equals("entity") && g.name.contains("equipment"))),
        item("Мечи", "sword"),
        item("Булава", "mace"),
        item("Копья", "spear|trident"),
        item("Инструменты", "pickaxe|_axe|shovel|hoe"),
        kind("Предметы", "item"),
        new Category("Блеск чар", g -> g.name.contains("glint")),
        kind("Меню", "gui"),
        kind("Небо", "sky"),
        kind("Частицы", "particle"),
        kind("Блоки", "block"),
        kind("Мобы", "entity"),
        kind("Звуки", "sound"),
        kind("Прочее", "other"));

    private static final Path CONFIG = FabricLoader.getInstance().getConfigDir().resolve("packmixer.json");

    private PackLib lib;
    private final Map<String, String> selection = new TreeMap<>();
    private final Map<String, Thumb> thumbs = new HashMap<>();
    private final List<Card> cards = new ArrayList<>();
    private int category, listPage, gridPage, textures;
    private String current;

    public PackScreen() {
        super(Component.literal("Pack Mixer"));
    }

    private void load() {
        lib = new PackLib();
        try {
            lib.scan(minecraft.getResourcePackDirectory());
            if (Files.exists(CONFIG)) {
                Map<?, ?> saved = new Gson().fromJson(Files.readString(CONFIG), Map.class);
                if (saved != null) saved.forEach((k, v) -> selection.put((String) k, (String) v));
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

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

    private void button(String text, int x, int y, int w, int h, Runnable action) {
        addRenderableWidget(Button.builder(Component.literal(text), b -> action.run()).bounds(x, y, w, h).build());
    }

    private String cut(String text, int w) {
        return font.plainSubstrByWidth(text, w);
    }

    private static String shortName(String name) {
        return name.substring(name.lastIndexOf('/') + 1);
    }

    @Override
    protected void init() {
        if (lib == null) load();
        cards.clear();

        int step = Math.max(11, Math.min(18, (height - 30) / CATEGORIES.size()));
        for (int i = 0; i < CATEGORIES.size(); i++) {
            int n = i;
            button((i == category ? "§a" : "") + CATEGORIES.get(i).title(), 6, 22 + i * step, 72, step - 1, () -> {
                category = n; listPage = 0; gridPage = 0; current = null; rebuildWidgets();
            });
        }

        List<String> keys = keys();
        int rows = Math.max(1, (height - 52) / 16);
        int listPages = Math.max(1, (keys.size() + rows - 1) / rows);
        listPage = Math.floorMod(listPage, listPages);
        List<String> shown = keys.subList(Math.min(keys.size(), listPage * rows), Math.min(keys.size(), (listPage + 1) * rows));
        if (!shown.contains(current)) current = shown.isEmpty() ? null : shown.get(0);
        for (int i = 0; i < shown.size(); i++) {
            String key = shown.get(i);
            String color = key.equals(current) ? "§a" : selection.containsKey(key) ? "§e" : "";
            button(color + cut(shortName(lib.groups.get(key).name), 98), 82, 22 + i * 16, 108, 15, () -> {
                current = key; gridPage = 0; rebuildWidgets();
            });
        }
        button("<", 82, height - 24, 30, 18, () -> { listPage--; current = null; rebuildWidgets(); });
        button(">", 160, height - 24, 30, 18, () -> { listPage++; current = null; rebuildWidgets(); });

        int right = width - 92;
        if (current != null) {
            PackLib.Group g = lib.groups.get(current);
            List<String> options = new ArrayList<>();
            options.add(null); // vanilla
            options.addAll(g.sources.keySet());
            int columns = Math.max(1, (right - 196) / 58);
            int perPage = columns * Math.max(1, (height - 52) / 62);
            int pages = Math.max(1, (options.size() + perPage - 1) / perPage);
            gridPage = Math.floorMod(gridPage, pages);
            for (int i = gridPage * perPage; i < Math.min(options.size(), (gridPage + 1) * perPage); i++) {
                String pack = options.get(i);
                int n = i - gridPage * perPage;
                int x = 196 + n % columns * 58, y = 22 + n / columns * 62;
                cards.add(new Card(x, y, pack));
                button("", x, y, 56, 60, () -> {
                    if (pack == null) selection.remove(current); else selection.put(current, pack);
                    rebuildWidgets();
                });
            }
            if (pages > 1) button("Ещё варианты", 196, height - 24, 90, 18, () -> { gridPage++; rebuildWidgets(); });
        }

        String chosen = current == null ? null : selection.get(current);
        if (current != null && lib.groups.get(current).sources.size() > 0) {
            // take everything in this category from the chosen pack
            button("Всю категорию", right, height - 92, 86, 20, () -> {
                if (chosen == null) return;
                for (String key : keys()) if (lib.groups.get(key).sources.containsKey(chosen)) selection.put(key, chosen);
                rebuildWidgets();
            });
        }
        button("Сбросить", right, height - 68, 86, 20, () -> { selection.remove(current); rebuildWidgets(); });
        button("Сбросить всё", right, height - 46, 86, 20, () -> { selection.clear(); rebuildWidgets(); });
        button("§aГотово", right, height - 24, 86, 20, this::apply);
    }

    private Thumb thumb(String pack) {
        PackLib.Group g = lib.groups.get(current);
        String key = pack + "|" + current;
        if (thumbs.containsKey(key)) return thumbs.get(key);
        Thumb result = null;
        Set<String> files = g.sources.get(pack);
        String file = files.stream().filter(f -> f.endsWith("/" + shortName(g.name) + ".png")).findFirst()
            .orElse(files.stream().filter(f -> f.endsWith(".png")).findFirst().orElse(null));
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

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        graphics.fill(0, 0, width, height, 0xD0202028);
        super.render(graphics, mouseX, mouseY, delta);
        graphics.drawString(font, "Pack Mixer  |  паков: " + lib.packs.size(), 6, 8, 0xFFFFFFFF);
        if (lib.packs.isEmpty()) {
            graphics.drawString(font, "Положите паки (.zip) в папку resourcepacks", 196, 30, 0xFFFF8080);
            return;
        }
        for (Card card : cards) {
            boolean selected = Objects.equals(selection.get(current), card.pack());
            if (selected) {
                graphics.fill(card.x(), card.y(), card.x() + 56, card.y() + 2, 0xFF40FF70);
                graphics.fill(card.x(), card.y() + 58, card.x() + 56, card.y() + 60, 0xFF40FF70);
            }
            Thumb t = card.pack() == null ? null : thumb(card.pack());
            if (t != null) draw(graphics, t, card.x() + 8, card.y() + 5, 40);
            String label = card.pack() == null ? "обычная" : card.pack();
            graphics.drawString(font, cut(label, 52), card.x() + 3, card.y() + 48, 0xFFFFFFFF);
        }
        int right = width - 92;
        graphics.drawString(font, "Выбрано", right, 22, 0xFFFFFFFF);
        if (current != null) {
            String chosen = selection.get(current);
            Thumb t = chosen == null || !lib.groups.get(current).sources.containsKey(chosen) ? null : thumb(chosen);
            if (t != null) draw(graphics, t, right + 11, 36, 64);
            graphics.drawString(font, cut(shortName(lib.groups.get(current).name), 88), right, 104, 0xFFFFFFFF);
            graphics.drawString(font, cut(chosen == null ? "обычная" : chosen, 88), right, 116, 0xFFA0FFA0);
        }
    }

    private void apply() {
        try {
            Files.writeString(CONFIG, new Gson().toJson(selection));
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
        lib.close();
        lib = null;
        thumbs.values().forEach(t -> { if (t != null) minecraft.getTextureManager().release(t.id()); });
        thumbs.clear();
        selection.clear();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
