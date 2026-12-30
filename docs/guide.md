# Upkeep guide

The README has the short version. This page has the details.

## What it finds

- blocks that only players place, and modded blocks, outside of natural structures. Villages, mineshafts and the like are
  recognized piece by piece, so a house above a mineshaft is found, and so is a chest you filled inside a village
- chests and other containers, beacons, and signs with text
- pets, named or leashed mobs, villagers you traded with, item frames and armor stands
- nether portals and activated End portals
- where players are, their beds and respawn points, and the world spawn
- the main End island and the End gateways you used
- the start of the structure your farm needs (fortress, monument, witch hut, pillager outpost)

Finds that are close together become one **place**, named after what matters most in it: Home, Storage, Farm, Portal, Pets,
Build. Each place stays with 1 chunk around it, which you can change under **Options** next to "Places that stay".

It can't recognize digging, landscaping or a house of dirt and cobblestone. Where somebody spent an hour or more without a
find nearby, it says so and offers to keep that land.

## Step by step

1. **Close Minecraft.** Upkeep can read a world while the game runs, but it only writes the new one once the world is closed.
2. **Start Upkeep.** Its window is a page served by Upkeep on your own computer (`http://127.0.0.1:8765/`), shown by Chrome,
   Edge or Brave without tabs, or in your default browser if you have none of them. Close it and Upkeep quits, but never
   while it is writing a world.
3. **Pick a world.** Worlds of the Minecraft Launcher, Prism Launcher, PolyMC, CurseForge and Modrinth are listed, or paste
   the path of any world folder (the one with `level.dat`), which is listed too from then on. The whole world is read once,
   which takes seconds, starting where players are; the map and the places fill in meanwhile, and you can change them when all of
   it is read. After that only the region files that changed are read. The world you played last is read while you still look
   at the list.
4. **Look at the places.** Land in color stays, gray land is generated again. Point at a place in the list or at its sign on
   the map and the other lights up too; click it to go there, untick it to give it up. Until you change something, new
   builds are added by themselves the next time; after that your choice stays as it is, and **Use the suggestions** undoes
   that.
5. **Change the map** if you want. Choose **Keep** or **Regenerate** above it and paint with a brush or a rectangle. Click any
   chunk to see what is in it. Everything you change can be undone.

   ![Painting more land that stays](img/paint.png)

   **Time spent** shows where players were, which helps with land that was dug or shaped rather than built on.

   ![Time spent by players, in blue over the gray land](img/time.png)
6. **Other dimensions.** The Nether and the End are copied. Open their tab and choose **Regenerate the Nether** when a new
   version changed how it generates.
7. **Read the line above the button.** It always says whether something of yours would be lost, and **Keep it** brings it
   back. "Worth a look", below the places, lists what Upkeep can't decide for you.
8. **Create new world.** Choose its name, the Minecraft version you will play it in, and how new land meets yours:
   **Smooth** (Minecraft blends them) or **Exact** (new land starts right at your chunks). The new world goes next to the
   original, unless you save it somewhere else.
9. **Play.** Open Minecraft, pick the new world, and explore: land you didn't keep is generated when you get near it.

Choices are saved per world and dimension as you make them. **Options** also exports and imports them as the selection files
of **MCA Selector**.

To check a download, compare its SHA-256 with `SHA256SUMS.txt` on the same release.

## Keyboard

| key | action |
|---|---|
| `M` / `K` / `R` | move the map / paint what to keep / paint what to regenerate |
| `Shift` + drag | a rectangle instead of the brush |
| `Space` or right mouse button + drag | move the map while painting |
| `[` `]` | brush size |
| `Ctrl+Z` / `Ctrl+Y` | undo / redo |
| `+` `-` and arrow keys | zoom and move |
| `F` / `T` | show all places / time spent |

## Command line options

`--port N`, `--no-window` (only serves the page, stop with Ctrl+C), `--data-dir DIR`, or pass a world folder to open it right
away. Upkeep keeps its own files (choices and map cache) in `~/Upkeep`, never inside your world.

## What to expect after regenerating

The short version, measured on real worlds (details and numbers in [how it works](how-it-works.md)):

- Regenerated chunks get the new version's biomes and features, because the seed stays the same and only the game's
  biome table changes.
- Kept chunks never change.
- If the new version marks your kept chunks as "old", it blends new terrain into them. The old biome then continues about
  5 chunks into the regenerated land, and terrain is smoothed for about 100 blocks. A version that changed world generation
  marks every older chunk when it loads it (26.1.2 → 26.3 did), so expect this ring after such an upgrade, unless you
  choose **Exact** borders.
- Half-generated chunks at the edge of explored land keep their old biomes unless you regenerate them too. Upkeep
  removes them unless you keep them.
- New chunks can place ore, stone blobs and trees up to about 8 blocks into neighbouring kept chunks. Natural blocks are
  the only ones affected, but that is why places are kept with 1 chunk around them, and why Upkeep warns about builds right
  next to new land.

## Safety

- Upkeep only reads the original world (even the "is Minecraft running?" check opens `session.lock` read-only) and doesn't
  write while the game holds the world.
- The new world is written as "<name> (unfinished)" and gets its real name once everything was checked. If it fails or you
  cancel, the unfinished folder is deleted. It also fails when Minecraft opened the world meanwhile.
- Every kept chunk is compared with the original, and every other chunk is checked to be gone.
- The new world shares no files with the original: everything in it is a real copy.
- The page only answers your own computer (`127.0.0.1`), checks the `Host` header, and every request needs a random key
  that changes each time Upkeep starts, so other websites can't use it.
- Keep backups of worlds you care about anyway.

## Limitations

- Exact borders after an upgrade need the official Minecraft server of that version (Upkeep downloads it from Mojang), a Java
  new enough to run it (26.x needs Java 25; Prism Launcher and the Minecraft Launcher install one), and you accepting the
  Minecraft EULA. It re-saves the land you keep, at roughly 900 chunks a second. It is a plain server, so it isn't for worlds
  that need mods for their blocks, biomes or dimensions.
- It doesn't pregenerate the regenerated area. Minecraft generates it when you visit; a pregenerator mod or a server
  can do it ahead of time.
- Map colors for modded blocks fall back to a generic color.
- Chunks last saved before 1.13 (and damaged chunks) can't be read: Upkeep lists them, so you can check them yourself.
- Region files with LZ4 compression (type 4) are supported but have only been tested with synthetic data.
- Very large worlds (tens of thousands of region files) need a lot of memory for the map.

## Build from source

Only a JDK (21 or newer) is needed, no Gradle or Maven:

```
java build.java
```

The jar ends up in `build/`. Tests are part of the build (`--skip-tests` leaves them out): the program's run with plain Java,
the page's run with [Node](https://nodejs.org) 22 or newer and use the app in an installed Chrome or Edge. Without Node or a
browser those are skipped. While working on the page, start Upkeep with `-Dupkeep.web=src/main/resources/web` to serve it
straight from the source folder.

`node tools/take-pictures.mjs` takes the pictures in these pages again, and draws the Windows icon, from worlds it makes up
itself. Run it after a build when the page looks different.

`node tools/measure.mjs` measures every wait in the real app, in a real browser, on made-up worlds of up to 230,000 chunks.
Give it two jars and they take turns, so the table shows what a change did. It needs Linux and about 5 GB of disk.

`java build.java --package` also makes the Windows app and its zip. That needs a JDK that can link a runtime, such as Eclipse
Temurin 25. Releases are built by GitHub Actions, see [releasing](releasing.md).

Project layout:

```
src/main/java/io/github/estebansa19/upkeep/
  nbt/ region/ chunk/   Minecraft's files: NBT, region files, chunks of every layout since 1.13
  world/                world folders, dimensions, and the worlds of the launchers
  scan/                 reads a whole world once and remembers the facts about every chunk, on disk too
  select/               sets of chunks, places, suggestions, and what somebody chose
  create/               the check, writing the new world, and exact borders
  game/                 installed Minecraft versions and the official server
  render/               the map's pictures
  job/                  background work: progress, cancelling, parallel loops, waking up whoever waits for news
  web/                  the local server: page, API, and live state
src/main/resources/web/ the page: plain HTML, CSS and JavaScript modules
src/test/java/          tests of the program
src/test/page/          tests of the page, alone and in a real browser
```

Nothing in it depends on a library, and nothing is generated or minified: what you read is what runs.
