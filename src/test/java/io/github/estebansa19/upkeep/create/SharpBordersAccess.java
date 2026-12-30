package io.github.estebansa19.upkeep.create;

import io.github.estebansa19.upkeep.job.Job;
import io.github.estebansa19.upkeep.select.ChunkSet;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** Lets tests run what comes after the server without a server. */
public final class SharpBordersAccess {
    private SharpBordersAccess() {}

    /** As if a 26.3 server had just re-saved the world. */
    public static int finish(Path world, ChunkSet keep, List<String> problems) throws IOException {
        return SharpBorders.finish(world, Map.of("overworld", keep), Map.of(), 5023, new Job(), problems);
    }
}
