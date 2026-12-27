package packmixer;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.zip.*;

/** Reading packs and building the mixed pack. No Minecraft classes here. */
public class PackLib implements Closeable {
    public static final String OUTPUT = "PackMixer-";

    public static class Pack {
        public String name;
        ZipFile zip;
        final Map<String, ZipEntry> files = new LinkedHashMap<>();
        public byte[] read(String path) throws IOException {
            try (InputStream in = zip.getInputStream(files.get(path))) { return in.readAllBytes(); }
        }
    }

    public static class Group {
        public String category, name;
        public final Map<String, Set<String>> sources = new TreeMap<>(); // pack name -> files
    }

    public final Map<String, Pack> packs = new TreeMap<>();
    public final Map<String, Group> groups = new TreeMap<>();

    public void scan(Path dir) throws IOException {
        try (DirectoryStream<Path> list = Files.newDirectoryStream(dir, "*.zip")) {
            for (Path p : list) {
                if (p.getFileName().toString().startsWith(OUTPUT)) continue;
                try { add(p); } catch (Exception e) { System.err.println("PackMixer: cannot read " + p + ": " + e); }
            }
        }
    }

    private static ZipFile open(Path p) throws IOException {
        try {
            ZipFile z = new ZipFile(p.toFile(), StandardCharsets.UTF_8);
            z.stream().forEach(ZipEntry::getName);
            return z;
        } catch (Exception e) {
            return new ZipFile(p.toFile(), Charset.forName("IBM866"));
        }
    }

    private void add(Path path) throws IOException {
        Pack pack = new Pack();
        pack.name = path.getFileName().toString().replaceAll("(?i)\\.zip$", "");
        pack.zip = open(path);
        List<? extends ZipEntry> entries = Collections.list(pack.zip.entries());
        String root = entries.stream().map(ZipEntry::getName).filter(n -> n.endsWith("pack.mcmeta"))
            .min(Comparator.comparingInt(String::length))
            .map(n -> n.substring(0, n.length() - "pack.mcmeta".length())).orElse(null);
        if (root == null) { pack.zip.close(); return; }
        for (ZipEntry e : entries) {
            String n = e.getName();
            if (e.isDirectory() || !n.startsWith(root)) continue;
            n = n.substring(root.length());
            if (n.equals("pack.png") || (n.startsWith("assets/") && !n.endsWith(".txt") && !n.endsWith(".DS_Store")))
                pack.files.put(n, e);
        }
        packs.put(pack.name, pack);
        for (String file : pack.files.keySet()) {
            if (file.equals("pack.png") || isMerged(file)) continue;
            String[] c = classify(file);
            Group g = groups.computeIfAbsent(c[0] + "|" + c[1], k -> {
                Group n = new Group(); n.category = c[0]; n.name = c[1]; return n;
            });
            g.sources.computeIfAbsent(pack.name, k -> new LinkedHashSet<>()).add(file);
        }
        for (Group g : groups.values()) {
            Set<String> set = g.sources.get(pack.name);
            if (set == null || !set.stream().anyMatch(f -> f.endsWith(".json"))) continue;
            Deque<String> todo = new ArrayDeque<>(set);
            while (!todo.isEmpty()) {
                String f = todo.pop();
                if (!f.endsWith(".json")) continue;
                try {
                    List<String> found = new ArrayList<>();
                    refs(pack, JsonParser.parseString(text(pack, f)), found);
                    for (String r : found) if (set.add(r)) todo.push(r);
                } catch (Exception ignored) { }
            }
        }
    }

    private static boolean isMerged(String f) {
        return f.matches("assets/[^/]+/(lang/.*|sounds\\.json)");
    }

    private static String text(Pack p, String f) throws IOException {
        return new String(p.read(f), StandardCharsets.UTF_8).replace("\uFEFF", "");
    }

    private static void refs(Pack pack, JsonElement v, List<String> out) {
        if (v.isJsonObject()) v.getAsJsonObject().entrySet().forEach(e -> refs(pack, e.getValue(), out));
        else if (v.isJsonArray()) v.getAsJsonArray().forEach(e -> refs(pack, e, out));
        else if (v.isJsonPrimitive() && v.getAsJsonPrimitive().isString()) {
            String s = v.getAsString();
            int i = s.indexOf(':');
            String ns = i < 0 ? "minecraft" : s.substring(0, i), p = s.substring(i + 1);
            for (String f : new String[]{"assets/" + ns + "/models/" + p + ".json",
                    "assets/" + ns + "/textures/" + p + ".png", "assets/" + ns + "/textures/" + p + ".png.mcmeta"})
                if (pack.files.containsKey(f)) out.add(f);
        }
    }

    private static final String[][] RULES = {
        {"item", "textures/items?/(.+?)\\.png(?:\\.mcmeta)?"},
        {"item", "(?:models/item|items)/(.+?)\\.json"},
        {"block", "textures/block/(.+?)\\.png(?:\\.mcmeta)?"},
        {"block", "(?:blockstates|models/block)/(.+?)\\.json"},
        {"gui", "textures/(gui/.+?)\\.png(?:\\.mcmeta)?"},
        {"entity", "textures/(entity/.+?)\\.png(?:\\.mcmeta)?"},
        {"particle", "textures/(particle/.+?)\\.png(?:\\.mcmeta)?"},
        {"sound", "sounds/(.+?)\\d*\\.ogg"},
    };

    private static String[] classify(String file) {
        String[] s = file.split("/", 3);
        if (s.length < 3) return new String[]{"other", file};
        String ns = s[1], rest = s[2], pre = ns.equals("minecraft") ? "" : ns + ":";
        if (ns.equals("fabricskyboxes") || rest.startsWith("optifine/sky/")) return new String[]{"sky", "небо"};
        if (rest.startsWith("textures/environment/")) return new String[]{"sky", "небо"};
        if (rest.matches("textures/gui/(sprites/)?container/(inventory|creative_inventory|slot).*")) return new String[]{"gui", " инвентарь"};
        Matcher armor = Pattern.compile("textures/entity/equipment/humanoid(?:_leggings)?/(.+?)(?:_overlay)?\\.png(?:\\.mcmeta)?").matcher(rest);
        if (!armor.matches())
            armor = Pattern.compile("(?:textures/items?|models/item|items)/([a-z]+)_(?:helmet|chestplate|leggings|boots)(?:_overlay)?\\.(?:png|json)(?:\\.mcmeta)?").matcher(rest);
        if (armor.matches()) {
            String material = armor.group(1).equals("golden") ? "gold" : armor.group(1);
            return new String[]{"entity", "equipment/броня " + pre + material};
        }
        for (String[] r : RULES) {
            Matcher m = Pattern.compile(r[1]).matcher(rest);
            if (m.matches()) return new String[]{r[0], pre + m.group(1)};
        }
        if (rest.startsWith("optifine/ctm/"))
            return new String[]{"block", pre + rest.substring(9, Math.max(9, rest.lastIndexOf('/')))};
        return new String[]{"other", pre + rest.replaceAll("\\.mcmeta$", "")};
    }

    /** Writes the chosen things into one zip. selection: group key -> pack name. */
    public void build(Map<String, String> selection, Path target) throws IOException {
        Map<String, byte[]> out = new LinkedHashMap<>();
        Set<String> used = new TreeSet<>(), soundPacks = new HashSet<>();
        for (Map.Entry<String, String> e : selection.entrySet()) {
            Group g = groups.get(e.getKey());
            if (g == null || !g.sources.containsKey(e.getValue())) continue;
            used.add(e.getValue());
            if (g.category.equals("sound")) soundPacks.add(e.getValue());
            for (String f : g.sources.get(e.getValue())) out.put(f, packs.get(e.getValue()).read(f));
        }
        Map<String, JsonObject> merged = new LinkedHashMap<>();
        for (String name : used) {
            Pack p = packs.get(name);
            for (String f : p.files.keySet()) {
                if (!isMerged(f) || (f.endsWith("sounds.json") && !soundPacks.contains(name))) continue;
                try {
                    JsonObject o = JsonParser.parseString(text(p, f)).getAsJsonObject();
                    JsonObject m = merged.computeIfAbsent(f, k -> new JsonObject());
                    o.entrySet().forEach(x -> m.add(x.getKey(), x.getValue()));
                } catch (Exception ignored) { }
            }
        }
        merged.forEach((f, o) -> out.put(f, o.toString().getBytes(StandardCharsets.UTF_8)));
        out.put("pack.mcmeta", "{\"pack\":{\"description\":\"Pack Mixer\",\"min_format\":[75,0],\"max_format\":[75,0]}}"
            .getBytes(StandardCharsets.UTF_8));
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(target))) {
            for (Map.Entry<String, byte[]> e : out.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
    }

    @Override
    public void close() {
        for (Pack p : packs.values()) try { p.zip.close(); } catch (IOException ignored) { }
    }
}
