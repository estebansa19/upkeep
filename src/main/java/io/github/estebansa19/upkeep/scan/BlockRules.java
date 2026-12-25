package io.github.estebansa19.upkeep.scan;

import io.github.estebansa19.upkeep.nbt.Nbt;
import io.github.estebansa19.upkeep.nbt.NbtList;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Tells what players place from what the game generates: blocks, block entities and entities. */
public final class BlockRules {
    private BlockRules() {}

    /** UNKNOWN: a mod's block, or one newer than the list. Whether it is natural is learned from the world (see WorldScan). */
    public enum Origin { NATURAL, PLACED, UNKNOWN }

    /** Dungeons use at most this much cobblestone in one chunk (269 is the most seen in 230,000 untouched chunks). */
    static final int DUNGEON_COBBLESTONE = 280;

    private static final Map<String, Origin> ORIGINS = readOrigins();
    private static final Set<String> NATURAL_ELSEWHERE = Set.of("minecraft:glowstone", "minecraft:shroomlight", "minecraft:end_stone");

    /** blocks.txt lists every block of the newest supported version, "~" marking what world generation places. */
    private static Map<String, Origin> readOrigins() {
        Map<String, Origin> origins = new HashMap<>();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(BlockRules.class.getResourceAsStream("/data/blocks.txt"), StandardCharsets.UTF_8))) {
            for (String line; (line = in.readLine()) != null; ) {
                if (line.isEmpty() || line.startsWith("#")) continue;
                boolean natural = line.charAt(0) == '~';
                origins.put("minecraft:" + (natural ? line.substring(1) : line), natural ? Origin.NATURAL : Origin.PLACED);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return origins;
    }

    /** Where a block outside structures comes from. {@code overworld}: Nether and End blocks count as placed there. */
    public static Origin origin(String id, boolean overworld) {
        if (overworld && NATURAL_ELSEWHERE.contains(id)) return Origin.PLACED;
        return ORIGINS.getOrDefault(id, Origin.UNKNOWN);
    }

    public static boolean isAirLike(String id) {
        return switch (id) {
            case "minecraft:air", "minecraft:cave_air", "minecraft:void_air", "minecraft:light", "minecraft:barrier", "minecraft:structure_void" -> true;
            default -> false;
        };
    }

    public static boolean isWaterLike(String id) {
        return switch (id) {
            case "minecraft:water", "minecraft:bubble_column", "minecraft:seagrass", "minecraft:tall_seagrass", "minecraft:kelp", "minecraft:kelp_plant" -> true;
            default -> false;
        };
    }

    // ------------------------------------------------------------------ block entities

    private static final Set<String> CONTAINERS = Set.of("chest", "trapped_chest", "barrel", "hopper", "dispenser", "dropper", "furnace",
        "blast_furnace", "smoker", "brewing_stand", "crafter", "decorated_pot", "chiseled_bookshelf", "lectern", "jukebox", "shelf");
    private static final Set<String> ALWAYS_PLACED = Set.of("beacon", "conduit", "command_block", "shulker_box");
    /**
     * Structures have these too (comparators in ancient cities, ender chests in End cities). Natural bee nests use the "beehive"
     * block entity, so that one is not here.
     */
    private static final Set<String> PLACED_OUTSIDE_STRUCTURES = Set.of("banner", "bed", "skull", "campfire", "bell", "comparator",
        "daylight_detector", "enchanting_table", "ender_chest");
    /** Structures generate these already filled, without a loot table (trial chambers mostly). */
    private static final Set<String> GENERATED_FILLED = Set.of("dispenser", "dropper", "decorated_pot");

    /**
     * Whether a block entity is a player's. Structures come with containers of their own: in there, only filled chests and the
     * like count, and only where players {@code livedIn} the place (otherwise it is a loot chest somebody opened on the way).
     */
    public static boolean isPlayerBlockEntity(Map<String, Object> blockEntity, boolean inStructure, boolean livedIn) {
        String type = shortId(blockEntity);
        if (ALWAYS_PLACED.contains(type)) return true;
        if (type.equals("sign") || type.equals("hanging_sign")) return signHasText(blockEntity);
        if (PLACED_OUTSIDE_STRUCTURES.contains(type)) return !inStructure;
        if (!CONTAINERS.contains(type) || blockEntity.containsKey("LootTable")) return false;
        return !inStructure || livedIn && !GENERATED_FILLED.contains(type) && hasItems(blockEntity);
    }

    public static boolean isFilledContainer(Map<String, Object> blockEntity) {
        String type = shortId(blockEntity);
        return (CONTAINERS.contains(type) || type.endsWith("shulker_box")) && hasItems(blockEntity);
    }

    private static boolean hasItems(Map<String, Object> blockEntity) {
        NbtList items = Nbt.list(blockEntity, "Items");
        if (items != null && !items.isEmpty()) return true;
        return blockEntity.get("item") instanceof Map<?, ?> || blockEntity.get("RecordItem") instanceof Map<?, ?> || blockEntity.get("Book") instanceof Map<?, ?>;
    }

    private static boolean signHasText(Map<String, Object> sign) {
        for (String side : List.of("front_text", "back_text")) {
            NbtList messages = Nbt.list(Nbt.compound(sign, side), "messages");
            if (messages != null) for (Object message : messages) if (!isEmptyText(message)) return true;
        }
        for (String line : List.of("Text1", "Text2", "Text3", "Text4")) if (sign.get(line) != null && !isEmptyText(sign.get(line))) return true;
        return false;
    }

    private static boolean isEmptyText(Object message) {
        if (message instanceof String s) {
            String text = s.trim();
            return text.isEmpty() || text.equals("\"\"") || text.equals("''") || text.equals("{\"text\":\"\"}") || text.equals("{text:\"\"}");
        }
        if (message instanceof Map<?, ?> component) {
            Object text = component.get("text");
            return (text == null || String.valueOf(text).isEmpty()) && !component.containsKey("extra") && !component.containsKey("translate");
        }
        return message == null;
    }

    // ------------------------------------------------------------------ entities

    private static final Set<String> PLACED_ENTITIES = Set.of("item_frame", "glow_item_frame", "armor_stand", "painting", "minecart",
        "hopper_minecart", "furnace_minecart", "tnt_minecart", "spawner_minecart", "command_block_minecart", "block_display", "item_display",
        "text_display", "interaction", "leash_knot");
    private static final Set<String> BUILT_MOBS = Set.of("snow_golem", "copper_golem");
    private static final Set<String> MOUNTS = Set.of("happy_ghast", "pig", "horse", "donkey", "mule", "camel");

    /** A mob somebody owns: named, tamed, leashed, saddled or built. */
    public static boolean isOwnedMob(Map<String, Object> entity, boolean inStructure) {
        String type = shortId(entity);
        if (isObject(type) || !(entity.get("Health") instanceof Float)) return false; // arrows and fireballs have an owner too
        if (entity.containsKey("CustomName") || entity.containsKey("Owner") || entity.containsKey("owner")) return true;
        if (entity.containsKey("leash") || entity.containsKey("Leash")) return true;
        if (type.equals("iron_golem")) return Nbt.number(entity, "PlayerCreated", 0) != 0;
        if (BUILT_MOBS.contains(type)) return !inStructure;
        Map<String, Object> gear = Nbt.compound(entity, "equipment");
        return gear != null && MOUNTS.contains(type) && (gear.containsKey("saddle") || gear.containsKey("body"));
    }

    /** A villager somebody traded with. */
    public static boolean isTrader(Map<String, Object> entity) {
        String type = shortId(entity);
        if (!type.equals("villager") && !type.equals("zombie_villager")) return false;
        return Nbt.number(entity, "Xp", 0) > 0 || Nbt.number(Nbt.compound(entity, "VillagerData"), "level", 1) > 1;
    }

    /** Things players put down that the game stores as entities: item frames, armor stands, boats, minecarts. */
    public static boolean isPlacedObject(Map<String, Object> entity, boolean inStructure) {
        String type = shortId(entity);
        if (!isObject(type)) return false;
        if (entity.containsKey("CustomName") || isBoat(type)) return true;
        return !inStructure && !entity.containsKey("LootTable");
    }

    private static boolean isObject(String type) { return PLACED_ENTITIES.contains(type) || type.equals("chest_minecart") || isBoat(type); }

    private static boolean isBoat(String type) { return type.endsWith("boat") || type.endsWith("raft"); }

    static String shortId(Map<String, Object> thing) {
        String id = Nbt.string(thing, "id");
        return id == null ? "" : id.startsWith("minecraft:") ? id.substring(10) : id;
    }
}
