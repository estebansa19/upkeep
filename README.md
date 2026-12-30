# Upkeep

**Keep what you built. Regenerate the rest.**

Got an old Minecraft: Java Edition world and want the new biomes and structures? Upkeep finds everything you built, shows
it on a map, and makes a **copy** of the world with just that land. Minecraft fills in the rest with brand-new terrain as
you explore.

Your original world is never touched.

<picture>
  <source media="(prefers-color-scheme: light)" srcset="docs/img/plan-light.png">
  <img src="docs/img/plan.png" alt="Upkeep showing a world: the places it found are in color and stay, everything gray is generated again">
</picture>

## Get it

**Windows:** download `Upkeep-<version>-windows-x64.zip` from the
[latest release](https://github.com/estebansa19/upkeep/releases/latest), extract it, and double-click `Upkeep.exe`.
Nothing else to install.

If Windows says "Windows protected your PC", click **More info** → **Run anyway** (the app isn't code-signed yet, see
[Code signing policy](#code-signing-policy)).

**macOS / Linux:** download `upkeep-<version>.jar` and run `java -jar upkeep-<version>.jar` (Java 21+).

**Uninstall:** delete the `Upkeep` folder you extracted (or the jar) and the `Upkeep` folder in your user folder
(`C:\Users\<you>\Upkeep` on Windows, `~/Upkeep` elsewhere), which holds your choices and the map cache. Upkeep
installs nothing else.

## Use it

1. Start Upkeep and **pick your world**.
2. **Look at the places it found.** What is in color stays, everything gray becomes new land. Untick a place to give it up,
   or paint on the map to keep more.
3. **Click Create new world.** "<world> (regenerated)" shows up next to the old one.

Open Minecraft, load the new world, and go exploring.

| It tells you what would be lost | You choose the name and the border |
|---|---|
| ![A place was unticked, so Upkeep says what would be lost and offers to keep it](docs/img/lost.png) | ![The Create new world dialog](docs/img/create.png) |

## Good to know

- Everything runs on your computer. Upkeep has no telemetry and doesn't go online, unless you click **Accept the EULA
  and download** for exact borders (it then downloads the official Minecraft server from Mojang).
- Close Upkeep's window and it quits. It never quits while it is writing a world.
- Your choices are remembered. Play some more, open the world in Upkeep again, and new builds are already on the list.
- Works with worlds from 1.18 on, from the Minecraft Launcher, Prism, CurseForge, Modrinth, or any world folder.
- New land blends into the old by default. Want a clean edge instead? Pick **Exact** when you create the world.
- Upkeep recognizes blocks, chests, pets, villagers, beds and portals, but not digging or landscaping. It points out where
  you spent an hour or more without building, so you can decide.

Want more? The [guide](docs/guide.md) has every feature, keyboard shortcuts, what to expect at the borders, limitations
and how to build from source. [How it works](docs/how-it-works.md) has the deep dive.

## Code signing policy

Windows releases are built from this repository by GitHub Actions ([release workflow](.github/workflows/release.yml)),
with nothing added by hand. Free code signing by [SignPath.io](https://signpath.io), with a certificate by the
[SignPath Foundation](https://signpath.org), is being set up; until then the Windows app is unsigned and Windows may warn
before the first start. Each release lists SHA-256 checksums.

- Committers and reviewers: [estebansa19](https://github.com/estebansa19)
- Approvers: [estebansa19](https://github.com/estebansa19)

This program will not transfer any information to other networked systems unless specifically requested by the user or
the person installing or operating it (see [Good to know](#good-to-know)).

## License

[MIT](LICENSE). Upkeep is not an official Minecraft product and is not approved by or associated with Mojang or
Microsoft.
