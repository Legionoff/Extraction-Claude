# Extraction Raid

Standalone Fabric mod for Minecraft 26.3 (server-side; the client part is optional and only adds a rebindable key). No other mod is required except Fabric API.

An Escape-From-Tarkov style **extraction raid**: players are dropped on the map, containers are filled with loot, everybody fights and finishes quests,
and only then an **evacuation zone** lets them leave - keeping everything they carry. Whoever dies loses their gear (vanilla death drops);
whoever is still inside when the time runs out is Missing In Action. Free for all or by teams.

## Build
Pushing to GitHub runs the `build` workflow; the jar is in the run's artifacts, and on `main` also in the **latest** release.
Requires Java 25, Fabric Loader >= 0.20.0 and Fabric API. Put the jar in the server's `mods` folder (it also works in singleplayer).

## The menu
Press **J** (rebindable in Controls; needs the mod on the client) or type `/extract menu`. It is a chest GUI, so it also works for clients without the mod.
Operators (`/op`) get the full menu, everybody else only sees their own quest progress while in a raid.

| Page | What you set there |
|---|---|
| **Raid** | Start (free for all / teams), stop, auto-split all players into 2-8 teams (left click apply, right click change the number) |
| **Map** | Lobby (click = your position), spawn points (left add here, right remove all), containers, zones |
| **Map > Containers** | Radius (4/8/16/32), loot profile, "register all containers within the radius as this profile", unregister (by radius or all) |
| **Map > Zones** | New evacuation / quest zone, then per zone: corner 1 / corner 2 at your position, rename (type in chat), delete |
| **Time settings** | Raid length (0 = unlimited), evacuation time, **quests per player**, what happens when time runs out (die / go to the lobby) |
| **Quests** | List, new quest, per quest: type, amount or minutes, mob / item / zone, title (type in chat), optional or required, rewards, delete |
| Hub | Reload configs, check setup (lists problems in chat) |

Quest editor details: for "collect items" hold the item in your main hand and click the item slot; rewards: left click adds the item (and amount) in your hand,
right click removes the last one, Shift + click removes all. Deleting needs Shift + click. Everything is saved at once.

## Typical setup
1. **Map**: set the lobby, add spawn points where you stand.
2. **Zones**: new evacuation zone, stand at one corner and set corner 1, walk to the other corner and set corner 2. Quest zones the same way.
3. **Containers**: stand among the chests/barrels, pick a profile (e.g. `rare_chest`), register. Repeat for other areas with other profiles.
4. **Quests**: edit or add. **Time settings**: raid length.
5. Hub > **Check setup**, then **Raid > Start**.
Evacuation zone outlines: red = you still have required quests, green = you may leave. Quest zones are outlined yellow for those who still need them.

## Teams
"Teams" mode uses vanilla scoreboard teams. Use the **auto teams** button (it creates `raid_1..raid_N`, friendly fire off) or your own `/team ...`.
At least two teams must take part; each team drops at one spawn point; team kills do not count for quests.

## Loot categories and profiles - `config/extraction_raid/loot.json`
Not in the menu on purpose: this is where you decide which item belongs to which category.
- `categories`: name -> items. An entry is `"minecraft:bread"` or `{"item": "...", "weight": 3, "min": 1, "max": 5}`.
- `profiles`: name -> `rolls` (min, max item stacks per container) and `weights` per category. A rare chest is a profile with high weights on `rare`/`epic`;
  ordinary containers use a profile where those weights are tiny, so rare items still appear there, just very rarely. The menu shows the resulting percentages.
- Shipped: `default`, `barrel`, `medical_crate`, `rare_chest`, `jackpot` with vanilla items. Edit, then Hub > Reload configs.
Containers are cleared and refilled at every raid start; chunks are loaded automatically. A double chest counts as two containers.

## Quests - `config/extraction_raid/quests.json`
The quests you create form a **pool**. At every raid start each player gets `questsPerPlayer` quests drawn at random from the pool (`settings.json`, or Time settings in the menu);
different players may get the same quests. If the number is 0 (shown as "all") or at least the pool size, everybody gets the whole pool.
Quest progress, evacuation and the outlines of quest zones only look at the quests a player actually got. `/extract quests` and the player menu list just those.
The menu edits this file; you can also edit it by hand (per-language titles for en/ru/de/uk) and reload.

| type | meaning |
|---|---|
| `kill_player` | eliminate other players (in teams mode not teammates) |
| `kill_mob` | kill mobs, optionally only one type (`entity`) |
| `have_item` | carry the items; with `consume` they are handed over (taken) |
| `visit_zone` | enter a quest zone |
| `survive` | stay in the raid for that many minutes |

`optional: true` quests are not needed for the evacuation. `/extract quests` shows your progress in chat.

## Commands (everything except `menu`, `quests`, `status` needs operator rights)
The menu covers everything; the commands do the same for scripting: `/extract start [ffa|teams]`, `stop`, `reload`, `check`, `autoteams <n>`, `lobby set [pos]`,
`spawn add|clear|list`, `container add|remove|addarea|list|clear`, `profiles`, `zone create <name> evac|quest`, `zone pos1|pos2 <name>`, `zone remove|list`.

## Settings - `config/extraction_raid/settings.json`
`raidMinutes` (30, 0 = unlimited), `evacSeconds` (10), `questsPerPlayer` (0 = all of the pool), `mia` (`"kill"` or `"lobby"`). Also editable in the menu.

## Data
Map data (lobby, spawns, containers, zones) lives in the world folder as `extraction_map.json`, so it travels with the map. Raid state is not saved: restarting the server ends a running raid.
Languages: English, Russian, German, Ukrainian (by the player's client language).
