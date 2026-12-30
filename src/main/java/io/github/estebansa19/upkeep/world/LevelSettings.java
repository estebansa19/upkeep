package io.github.estebansa19.upkeep.world;

import io.github.estebansa19.upkeep.nbt.Nbt;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The settings in level.dat that a dedicated server overwrites with its own: it applies the difficulty and game mode of its
 * server.properties (by default easy and survival), and forgets data packs it doesn't have.
 */
public final class LevelSettings {
    private static final List<String> DIFFICULTIES = List.of("peaceful", "easy", "normal", "hard");
    private static final List<String> GAME_MODES = List.of("survival", "creative", "adventure", "spectator");
    private static final List<String> FORGOTTEN = List.of("DataPacks", "ServerBrands");

    private final String difficulty, gameMode;
    private final boolean hardcore;
    private final Map<String, Object> forgotten = new LinkedHashMap<>();

    private LevelSettings(Map<String, Object> data) {
        Map<String, Object> group = Nbt.compound(data, "difficulty_settings"); // 26.x; before, these were directly in Data
        String named = Nbt.string(group, "difficulty");
        this.difficulty = named != null ? named : name(DIFFICULTIES, Nbt.number(data, "Difficulty", 2));
        this.hardcore = Nbt.number(group == null ? data : group, "hardcore", 0) != 0;
        this.gameMode = name(GAME_MODES, Nbt.number(data, "GameType", 0));
        for (String key : FORGOTTEN) if (data.containsKey(key)) forgotten.put(key, data.get(key));
    }

    private static String name(List<String> names, long i) { return names.get((int) Math.max(0, Math.min(names.size() - 1, i))); }

    public static LevelSettings read(Path world) throws IOException { return new LevelSettings(data(Nbt.readFile(world.resolve("level.dat")))); }

    private static Map<String, Object> data(Map<String, Object> root) {
        Map<String, Object> data = Nbt.compound(root, "Data");
        return data == null ? root : data;
    }

    public Map<String, String> asServerProperties() {
        return Map.of("difficulty", difficulty, "gamemode", gameMode, "hardcore", String.valueOf(hardcore));
    }

    /** Puts back what the server forgot. */
    public void restore(Path world) throws IOException {
        Path file = world.resolve("level.dat");
        Map<String, Object> root = Nbt.readFile(file);
        data(root).putAll(forgotten);
        Nbt.writeFileGzip(file, root);
    }
}
