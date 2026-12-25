// Rebuilds src/main/resources/data/blocks.txt, the list that tells natural blocks from placed ones.
//
//   java "-DbundlerMainClass=net.minecraft.data.Main" -jar server.jar --all --output generated
//   node tools/update-blocks.mjs generated 26.3
//
// A block is natural when world generation places it outside structures: every block named by the game's features,
// carvers and surface rules, plus the few that are only placed by game code (CODE_PLACED).
import { readFileSync, readdirSync, statSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

const [generated, version] = process.argv.slice(2);
if (!version) throw new Error('usage: node tools/update-blocks.mjs <data generator output> <minecraft version>');

// Placed by game code, by mobs, or spreading on their own. Checked against 230,000 untouched chunks of real worlds.
const CODE_PLACED = `air cave_air void_air water lava bubble_column fire soul_fire frosted_ice spawner chest vine cobweb obsidian bee_nest
  bone_block sculk sculk_vein sculk_sensor sculk_shrieker pale_hanging_moss open_eyeblossom resin_clump bamboo_sapling frogspawn turtle_egg
  suspicious_sand suspicious_gravel infested_cobblestone crimson_hyphae warped_hyphae end_portal end_portal_frame end_gateway dragon_egg
  terracotta white_terracotta orange_terracotta yellow_terracotta brown_terracotta red_terracotta light_gray_terracotta
  light barrier structure_void structure_block jigsaw test_block test_instance_block dried_ghast pumpkin_stem melon_stem
  attached_pumpkin_stem attached_melon_stem`.split(/\s+/);
const CORALS = /^(dead_)?(tube|brain|bubble|fire|horn)_coral(_block|_fan|_wall_fan)?$/;
// Named by a feature that only runs inside villages.
const VILLAGE_PILES = ['jack_o_lantern', 'hay_block'];

const files = (dir) => readdirSync(dir).flatMap((name) => {
  const path = join(dir, name);
  return statSync(path).isDirectory() ? files(path) : [path];
});

const all = Object.keys(JSON.parse(readFileSync(join(generated, 'reports/blocks.json'), 'utf8'))).map((id) => id.replace('minecraft:', ''));
const natural = new Set(CODE_PLACED);
for (const file of files(join(generated, 'data/minecraft/worldgen'))) {
  if (/[\\/](structure|structure_set|template_pool|processor_list)[\\/]/.test(file)) continue;
  for (const [, id] of readFileSync(file, 'utf8').matchAll(/"minecraft:([a-z0-9_]+)"/g)) natural.add(id);
}
for (const id of all) if (CORALS.test(id)) natural.add(id);
for (const id of VILLAGE_PILES) natural.delete(id);

const lines = all.sort().map((id) => (natural.has(id) ? '~' : '') + id);
writeFileSync('src/main/resources/data/blocks.txt',
  `# Minecraft ${version} blocks, written by tools/update-blocks.mjs. "~" = placed by world generation outside structures.\n${lines.join('\n')}\n`);
console.log(`${all.length} blocks, ${lines.filter((l) => l[0] === '~').length} natural`);
