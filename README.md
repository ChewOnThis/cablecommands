# Cable Commands

ChewOnThis's fork of [Earthcomputer's clientcommands](https://github.com/Earthcomputer/clientcommands), with ghost block movement tools and particle contrails. This branch includes the complete upstream update through `47a1ee4` (clientcommands 2.16.5) and targets **Minecraft 26.3**, **Java 25**, and Fabric.

All upstream commands remain available, including normal `/cparticle` spawning and `/cghostblock set` / `fill`. The update also brings upstream's newer commands, games, maps and waypoints, fixes, translations, and optional server support.

## Installation

1. Install [Fabric Loader](https://fabricmc.net/use) for Minecraft 26.3 and [Fabric API](https://modrinth.com/mod/fabric-api).
2. Download this fork's JAR from its [releases](https://github.com/ChewOnThis/cablecommands/releases), a GitHub Actions build artifact, or build it below.
3. Put the JAR in your Minecraft `mods` folder. This fork replaces clientcommands; install one of them at a time.

The current upstream permission model applies: ghost block commands require operator privileges or a server that enables clientcommands. See [server installation](docs/server_installation.md) for the opt-in and optional server features.

## Custom commands

Square brackets below indicate optional arguments; angle brackets indicate required arguments. Block arguments accept normal block states, such as `minecraft:oak_slab[type=top]`.

| Command | Behavior |
| --- | --- |
| `/cghostblock circle <diameter> <block>` | Repeatedly replace exposed, full terrain blocks around your feet. |
| `/cghostblock surf <diameter> <block> [yLevel]` | Keep a disk of blocks under you or your mount, optionally at a fixed Y. |
| `/cghostblock contrail <diameter> <block> <distance> <height>` | Repeatedly place a sphere behind you; height is relative to your feet. |
| `/cghostblock runway` | Copy the block below your feet two blocks overhead as you move. |
| `/cghostblock stop` | Stop all ghost block modes. |
| `/cparticle contrail <particle> <distance> <height> <deltaX> <deltaY> <deltaZ> <speed> <count> [force]` | Add a particle trail behind you. Repeat the command to stack effects. |
| `/cparticle stopContrail` | Stop all particle trails. |

Positive contrail distance means behind you; negative distance means in front. Ghost modes and particle trails are cleared when you leave or change worlds. Stopping a ghost mode stops future placement. Tracked ghost blocks have no time limit and survive server block and chunk refreshes while the world remains open; right-click removes them and restores the latest underlying server block.

Hotkeys copied from the original fork may use negative distances for rear trails. Change those distance values to positive; height and spread values keep their existing signs.

Ghost diameters accept 1–33 (radius is diameter / 2 rounded down); block trail distance and height accept -128–128. Particle trails support up to 4 definitions per command, 32 active trails, and 4096 particles per tick, with counts from 0–256.

### Surf and surface coverage

`/cghostblock surf 1 minecraft:blue_ice` follows your feet, including when riding a boat. It continues rising beneath you during consecutive jumps and while sprinting, without placing solid blocks through you or your passengers. On foot, a one-block platform keeps its current cell at corners until your feet leave it. Vehicles receive support beneath their full hull, including the area they are about to cross. Normal seated feet below the hull follow the vehicle's support plane, while riders above it retain collision protection. Non-colliding trails remain behind; recent surf blocks that overlap you after movement are restored to their previous state. Supplying a Y level locks its height; running surf again without a Y level resumes following your feet. Unsafe solid placements at a fixed height are skipped; water and other empty collision shapes remain usable.

Surf retains its support row while standing or travelling horizontally. Support refreshes before and after movement physics, before a boat checks its ground friction, and across the movement path before collisions. Small settling movements and downward corrections recover to the retained surface when there is room above, including after crossing into a new cell. Reissuing surf preserves that contact, and partial blocks such as slabs use their actual collision height. Jumps can keep raising the platform; right-click explicitly lowers it. Large downward relocations start a platform at the new location.

Server block corrections and chunk refreshes immediately restore tracked ghost overlays, including previous surf trail blocks. The server's latest underlying state is retained for right-click removal.

Right-click a ghost block to remove its overlay and restore the original block. Right-clicking your surf support opens space below your feet and creates the next platform one block lower, allowing normal falling physics to move you down. Each fresh click makes one step; holding the button does not repeatedly descend. Wide platforms clear the neighboring ghost support under you and your mount, too. After landing, jumping can raise surf again. With a fixed Y level, each descending step lowers that level by one. Real blocks and their normal right-click interactions remain unchanged.

Circle mode replaces only exposed terrain, including terrain below non-colliding plants and torches. It preserves partial shapes, transparent structures, fluids, and block entities. Category and collision checks cover newer and modded stairs, slabs, doors, trapdoors, fences, gates, walls, panes, crops, and plants without maintaining a list of individual variants.

### Particle trails

For example:

```text
/cparticle contrail minecraft:flame 2 0.5 0.1 0.1 0.1 0.01 3
/cparticle contrail minecraft:smoke 2 0.5 0.2 0.2 0.2 0.01 2
/cparticle stopContrail
```

You can also join trail definitions with `with` in one command. Each definition takes its own optional `force`:

```text
/cparticle contrail minecraft:flame 2 0.5 0.1 0.1 0.1 0.01 3 with minecraft:smoke 3 0.5 0.2 0.2 0.2 0.01 2 force
```

[Command hotkeys](https://modrinth.com/mod/commandkeys) can make starting and stopping these effects easier.

## Building

Use Java 25. On Windows:

```powershell
.\gradlew.bat build
```

On Linux or macOS:

```sh
./gradlew build
```

The mod JAR is written to `build/libs`. Normal builds do not publish releases. GitHub release tasks target this fork; Modrinth publishing requires an explicit `-PmodrinthProjectId=<your-project-id>`.

## Credits and contributions

The original mod and upstream features are by Earthcomputer and the clientcommands contributors. The movement and contrail additions are by ChewOnThis. The project remains licensed under LGPL-3.0-or-later.

- [Upstream project](https://github.com/Earthcomputer/clientcommands)
- [Contribution guidelines](docs/CONTRIBUTING.md)
- [Translation guidelines](docs/TRANSLATING.md)
- [Earthcomputer's Discord](https://discord.gg/Jg7Bun7) and [Patreon](https://www.patreon.com/earthcomputer)
