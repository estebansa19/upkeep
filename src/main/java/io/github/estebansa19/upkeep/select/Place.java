package io.github.estebansa19.upkeep.select;

/**
 * A spot in the world that belongs together: a base, a farm, a portal. {@code core}: the chunks with somebody's work in them;
 * {@code area}: what to keep for it (the core, its margin and anything enclosed). x and z are block coordinates.
 */
public record Place(Kind kind, int x, int z, ChunkSet core, ChunkSet area, Contents contents) {
    /** What the place is mainly about; the first one that fits, in this order. */
    public enum Kind { HOME, SPAWN, STORAGE, VILLAGERS, FARM, END_ISLAND, BUILD, PORTAL, ANIMALS, PLAYER, HANGOUT }

    public record Contents(int blocks, int workstations, int filledContainers, int ownedMobs, int traders, int portals, int hours) {
        boolean nothing() { return blocks + workstations + filledContainers + ownedMobs + traders + portals == 0; }
    }
}
