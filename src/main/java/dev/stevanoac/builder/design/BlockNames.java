package dev.stevanoac.builder.design;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Finds a real and allowed block for every name the AI writes. */
public final class BlockNames {

    /** What to place. {@code instead} is the name that couldn't be used, or null if this is what the AI meant. */
    public record Match(String block, String instead) {}

    private record Ranked(String name, double score) {}

    static final String PLACEHOLDER = "magenta_wool";

    // Blocks that run commands, spawn things, teleport, or cause damage that undo can't reverse.
    private static final Pattern FORBIDDEN = Pattern.compile(
            ".*(command_block|structure_block|jigsaw|test_block|test_instance|portal|gateway|spawner|infested|lava|tnt).*"
                    + "|fire|soul_fire|moving_piston");

    private static final Pattern PLAIN = Pattern.compile("(minecraft:)?[a-z0-9_]+(\\[[a-z0-9_=,]*])?");

    /** Names Minecraft no longer uses. */
    private static final Map<String, String> RENAMED = new HashMap<>();

    static {
        Map.ofEntries(Map.entry("chain", "iron_chain"), Map.entry("grass", "short_grass"), Map.entry("grass_path", "dirt_path"),
                Map.entry("hardened_clay", "terracotta"), Map.entry("lit_pumpkin", "jack_o_lantern"),
                Map.entry("waterlily", "lily_pad"), Map.entry("web", "cobweb"), Map.entry("snow_layer", "snow"),
                Map.entry("end_bricks", "end_stone_bricks"), Map.entry("quartz_ore", "nether_quartz_ore"),
                Map.entry("sign", "oak_sign"), Map.entry("wall_sign", "oak_wall_sign"), Map.entry("fence", "oak_fence"),
                Map.entry("fence_gate", "oak_fence_gate"), Map.entry("trapdoor", "oak_trapdoor"), Map.entry("wooden_door", "oak_door"),
                Map.entry("wooden_slab", "oak_slab"), Map.entry("wooden_button", "oak_button"),
                Map.entry("wooden_pressure_plate", "oak_pressure_plate")).forEach((old, now) -> RENAMED.put(key(old), now));
    }

    private static final Map<String, String> SAFER = Map.of("fire", "campfire", "soul_fire", "soul_campfire");

    /** Last words that decide what a block looks like. A block with one is only replaced by another with the same one. */
    private static final Set<String> TYPES = Set.of("stairs", "slab", "wall", "fence", "gate", "door", "trapdoor", "button",
            "plate", "sign", "pane", "leaves", "log", "torch", "carpet", "bed", "banner", "sapling", "head", "skull", "rail",
            "candle", "bars", "chain", "lantern", "shelf");

    private static final List<String> COMMON = List.of("stone_bricks", "cobblestone", "smooth_stone", "polished_andesite",
            "deepslate_bricks", "bricks", "sandstone", "quartz_block", "white_concrete", "gray_concrete", "white_terracotta",
            "terracotta", "oak_planks", "spruce_planks", "dark_oak_planks", "oak_log", "glass", "white_wool");

    private final List<String> names;
    private final Map<String, String> byKey = new HashMap<>();
    private final Predicate<String> isRealBlock;

    /** {@code names} are the blocks to choose from, those to prefer first. {@code isRealBlock} also gets states. */
    public BlockNames(Collection<String> names, Predicate<String> isRealBlock) {
        this.names = names.stream().filter(name -> !forbidden(name)).toList();
        this.isRealBlock = isRealBlock;
        this.names.forEach(name -> byKey.putIfAbsent(key(name), name));
    }

    /** The name without states, in the form Minecraft uses. */
    public static String id(String block) {
        return block.replaceFirst("(?s)\\[.*", "").strip().toLowerCase(Locale.ROOT).replaceFirst("^(minecraft)?:", "")
                .replaceAll("[^a-z0-9_]+", "_").replaceAll("^_+|_+$", "");
    }

    public static boolean forbidden(String block) {
        return FORBIDDEN.matcher(id(block)).matches();
    }

    public Match find(String written) {
        String id = id(written);
        if (!forbidden(id)) {
            String kept = persistent(written);
            // Anything written oddly is rebuilt from its cleaned name, so it can't get around the forbidden ones.
            if (PLAIN.matcher(kept).matches() && isRealBlock.test(kept)) {
                return new Match(kept, null);
            }
            String meant = meant(id);
            if (meant != null) {
                return new Match(fit(meant, written), null);
            }
        }
        return new Match(fit(closest(id), written), id + written.replaceFirst("^[^\\[]*", ""));
    }

    /** Says what is wrong with a name and what is used instead, or null if it's fine. */
    public String explain(String written) {
        Match match = find(written);
        String used = id(match.block);
        if (match.instead != null) {
            return id(written) + (forbidden(written) ? " isn't allowed" : " doesn't exist") + ", so I'm using " + used + " for now.";
        }
        if (!used.equals(id(written))) {
            return id(written) + " is called " + used + " now, so I'm using that.";
        }
        return match.block.equals(persistent(written)) ? null : "Corrected " + written + " to " + match.block + ".";
    }

    /** The block the AI must have meant, or null: renamed, or only written a little differently. */
    private String meant(String id) {
        if (!id.isEmpty() && isRealBlock.test(id)) {
            return id;
        }
        String renamed = RENAMED.get(key(id));
        if (renamed != null && isRealBlock.test(renamed)) {
            return renamed;
        }
        return Stream.of(id, id.replaceFirst("_block$", ""), id + "_block")
                .map(name -> byKey.get(key(name))).filter(name -> name != null).findFirst().orElse(null);
    }

    private static String key(String id) {
        return id.replace("_", "").replace("grey", "gray").replaceFirst("s$", "");
    }

    private String closest(String id) {
        String safer = SAFER.get(id);
        if (safer != null && isRealBlock.test(safer)) {
            return safer;
        }
        // The same type is always close enough. Anything else needs half the words in common.
        double enough = type(words(id)) == null ? 0.5 : 0;
        return ranked(id).filter(ranked -> ranked.score >= enough).map(Ranked::name).findFirst().orElse(PLACEHOLDER);
    }

    /** Blocks to offer in place of one, the most similar first. */
    public List<String> suggest(String id, int limit) {
        return Stream.concat(ranked(id(id)).map(Ranked::name), COMMON.stream().filter(names::contains))
                .distinct().limit(limit).toList();
    }

    /** Blocks whose name has all the words, or else similar ones. */
    public List<String> search(String text, int limit) {
        String[] wanted = id(text).split("_");
        List<String> found = names.stream().filter(name -> Arrays.stream(wanted).allMatch(name::contains)).limit(limit).toList();
        return found.isEmpty() ? ranked(id(text)).map(Ranked::name).limit(limit).toList() : found;
    }

    /** Similar blocks of the same type, best first. */
    private Stream<Ranked> ranked(String id) {
        List<String> wanted = words(id);
        String type = type(wanted);
        return names.stream()
                .filter(name -> Objects.equals(type, type(words(name))))
                .map(name -> new Ranked(name, score(wanted, words(name))))
                .filter(ranked -> ranked.score > 0)
                .sorted(Comparator.comparingDouble(Ranked::score).reversed());
    }

    /** "Block" says nothing about a block, so it doesn't count. */
    private static List<String> words(String id) {
        return Stream.of(id.split("_")).filter(word -> !word.isEmpty() && !word.equals("block")).toList();
    }

    private static String type(List<String> words) {
        if (words.isEmpty() || !TYPES.contains(words.getLast())) {
            return null;
        }
        boolean onWall = words.size() > 1 && words.get(words.size() - 2).equals("wall");
        return (onWall ? "wall_" : "") + words.getLast();
    }

    /** How much of the names is the same, from 0 to 1, and a little more if the last words match. */
    private static double score(List<String> wanted, List<String> name) {
        if (wanted.isEmpty() || name.isEmpty()) {
            return 0;
        }
        List<String> left = new ArrayList<>(name);
        double same = 0;
        for (String word : wanted) {
            String best = left.stream().max(Comparator.comparingDouble(other -> alike(word, other))).orElse(null);
            if (best != null && alike(word, best) > 0) {
                same += alike(word, best);
                left.remove(best);
            }
        }
        return 2 * same / (wanted.size() + name.size()) + (alike(wanted.getLast(), name.getLast()) > 0 ? 0.1 : 0);
    }

    private static double alike(String a, String b) {
        if (a.equals(b)) {
            return 1;
        }
        int shorter = Math.min(a.length(), b.length()), apart = Math.abs(a.length() - b.length());
        if (shorter >= 4 && apart <= 2 && (a.startsWith(b) || b.startsWith(a))) {
            return 0.8;
        }
        return shorter >= 5 && apart <= 2 && typos(a, b) <= shorter / 4 ? 0.7 : 0;
    }

    private static int typos(String a, String b) {
        int[] row = new int[b.length() + 1];
        Arrays.setAll(row, i -> i);
        for (int i = 1; i <= a.length(); i++) {
            int diagonal = row[0];
            row[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int above = row[j];
                row[j] = Math.min(Math.min(row[j], row[j - 1]) + 1, diagonal + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
                diagonal = above;
            }
        }
        return row[b.length()];
    }

    /** {@code id} with those states of {@code from} that it can have. */
    public String fit(String id, String from) {
        String states = "";
        if (from.contains("[")) {
            for (String state : from.replaceFirst("^[^\\[]*\\[", "").replace("]", "").split(",")) {
                String more = states.isEmpty() ? state.strip() : states + "," + state.strip();
                if (!state.isBlank() && isRealBlock.test(id + "[" + more + "]")) {
                    states = more;
                }
            }
        }
        return persistent(states.isEmpty() ? id : id + "[" + states + "]");
    }

    /** Keeps leaves from decaying. */
    private static String persistent(String block) {
        if (!id(block).endsWith("_leaves")) {
            return block;
        }
        if (block.contains("persistent=")) {
            return block.replace("persistent=false", "persistent=true");
        }
        if (!block.contains("[")) {
            return block + "[persistent=true]";
        }
        if (block.endsWith("[]")) {
            return block.replace("[]", "[persistent=true]");
        }
        return block.replaceFirst("]$", ",persistent=true]");
    }

    /** The design's JSON with the blocks that were really used, so a wrong name doesn't come back when it's improved. */
    public String corrected(Blueprint blueprint, String json) {
        Map<String, String> used = new HashMap<>();
        blueprint.replacements().forEach(replacement -> used.put(replacement.wanted(), replacement.used()));
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        boolean changed = false;
        for (JsonElement element : root.getAsJsonArray("parts")) {
            JsonObject part = element.getAsJsonObject();
            if (part.get("shape").getAsString().equalsIgnoreCase("object")) {
                continue;
            }
            boolean tree = part.get("shape").getAsString().toLowerCase(Locale.ROOT).matches("tree|pine|palm");
            JsonArray blocks = part.getAsJsonArray("blocks");
            for (int i = 0; i < blocks.size(); i++) {
                String written = blocks.get(i).getAsString().strip().toLowerCase(Locale.ROOT);
                if (explain(written) != null) {
                    String chosen = used.get(id(written));
                    String block = chosen == null ? find(written).block : fit(chosen, written);
                    // A tree tells its trunk from its leaves by the name, so a trunk of concrete would turn into leaves.
                    if (!tree || Nature.isTrunk(block) == Nature.isTrunk(written)) {
                        blocks.set(i, new JsonPrimitive(block));
                        changed = true;
                    }
                }
            }
        }
        return changed ? root.toString() : json;
    }

    /** Collects the block names from a design that is still being written, each one once. */
    public static final class Reader {

        private static final Pattern BLOCKS = Pattern.compile("\"blocks\"\\s*:\\s*\\[((?:\\s*\"[^\"\\\\]*+\"\\s*,?)*+)\\s*]");
        private static final Pattern NAME = Pattern.compile("\"([^\"]*)\"");

        private final StringBuilder text = new StringBuilder();
        private final Set<String> seen = new HashSet<>();
        private int parts;

        /** How many parts are complete. */
        public int parts() {
            return parts;
        }

        /** The new names in the parts this piece completes. */
        public List<String> add(String piece) {
            text.append(piece);
            List<String> found = new ArrayList<>();
            for (var blocks = BLOCKS.matcher(text); blocks.find(); blocks = BLOCKS.matcher(text)) {
                NAME.matcher(blocks.group(1)).results().map(name -> name.group(1).strip().toLowerCase(Locale.ROOT))
                        .filter(name -> seen.add(id(name))).forEach(found::add);
                parts++;
                text.delete(0, blocks.end());
            }
            return found;
        }
    }
}
