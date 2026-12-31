# Changelog

## 0.2.0 (not released yet)

One screen instead of three tabs: pick a world, look at what stays, create the new one.

- **Places.** What you built is found when a world opens and grouped into places like Home, Storage or Farm, each with a picture. They
  are kept without a click, and new builds join them the next time, until you change something yourself.
- **Always checked.** One line says whether something of yours would be lost, after every change. No dry run to remember.
- **The map** shows what stays in color and everything else in gray, with a sign above every place. It glides when you zoom and
  drag. New: time spent as a heat map in one color, a rectangle brush, keyboard control, and light mode.
- **Undo** for everything, also for going back to the suggestions and for imports.
- **Create new world** asks for a name, a version, and smooth or exact borders. It can be cancelled, survives a reload, and gives
  the folder its real name only when everything was checked.
- Upkeep opens in its own window and quits when you close it. Worlds you opened by their path stay on the list.
- Suggestions are far more precise. Fixed: moss carpets counted as builds; builds above or below a structure, chests you filled in
  a village, everyday blocks and modded blocks were missed.
- Fixed: warnings about spawn, players and the End were skipped when the world wasn't read yet; one damaged chunk stopped the whole
  copy; exact borders changed the difficulty and dropped data packs; big selections were not saved when the page closed; saving
  could fail on Windows while another program looked at the file.
- New warnings: builds right next to new land, and places where you spent an hour or more that aren't kept.
- Much faster: the map and the places show while the world is still being read, reading takes about half the time, and a world
  that was opened before is there in a moment. Changes are checked and new worlds are written in a fraction of the time.
- Fixed: a change made just after "Use the suggestions" was saved but not shown; a change could be lost when the page closed right
  after it; nothing you built was found when the disk was full; a change could reach another world that was opened in a second
  window meanwhile; Minecraft could open the world while it was copied without Upkeep noticing.
- No more `java.desktop`, no server jar of your own (Upkeep downloads the official one), and one build program (`java build.java`).
- Choices made with 0.1 are still loaded.

## 0.1.0 (2026-11-02)

First version, named Upkeep (it was called Chunk Keeper while it was being built).

- Map of every generated chunk per dimension, colored from the installed Minecraft version's textures.
- Paint or box-select the chunks to keep; suggestions for builds, storage, pets, villagers, portals, players and farms.
- Dry run with warnings: work that would be regenerated, portal links, cut structures, water at the seams, and chunks
  Upkeep can't read (damaged, or last saved before 1.13).
- Apply writes a verified copy with only the kept chunks; blended or sharp borders (sharp after an upgrade re-saves the
  kept chunks once with that version's official server).
- Windows app (`Upkeep.exe` with its own Java) with a small "Upkeep is running" window; a second start opens the page of
  the one already running.
- Hardening: the "is Minecraft running?" check opens `session.lock` read-only, the page can't be framed by other sites,
  the output folder must be a full path, a half-written copy is named in the error, damaged LZ4 data can't make Upkeep
  allocate gigabytes, a server that stops responding is closed after 15 minutes, failed downloads leave nothing behind,
  and a double click can't start two copies.
