# FiestaAutoChopper

FiestaAutoChopper is an opt-out tree chopping assistant for Paper 1.21.11.
It is enabled by default for every player. When a player breaks a natural tree
log, the plugin checks for its connected natural canopy and breaks the tree's
remaining logs and leaves with the player's normal main-hand item.

## Commands

| Command | Behavior |
| --- | --- |
| `/autochopper` | Toggle the assistant for yourself |
| `/autochopper on` | Enable it |
| `/autochopper off` | Disable it |
| `/autochopper status` | Show your current state |
| `/autochopper toggle` | Toggle it |

There is no permission requirement. A player who has never used the command is
enabled. Disabled player UUIDs are stored in the plugin's `config.yml`.

## Safety behavior

- Only connected, unstripped tree-log blocks can start a chop.
- The remaining logs must be the same material as the log that started the chop.
- Only connected, naturally grown leaves belonging to that tree's wood type are
  included. Player-placed persistent leaves are left alone.
- By default, the component must have naturally grown (non-persistent) leaves
  and a natural soil block below its base. This avoids treating ordinary wooden
  structures as trees.
- The scan is bounded by `max-tree-logs`, `max-tree-leaves`,
  `max-horizontal-radius`, and `max-vertical-radius`. Oversized or non-tree
  components are left alone.
- At most `blocks-per-tick` additional blocks are processed per tick.
- Every extra log and leaf is broken through Paper's `Player.breakBlock` API. It fires a
  normal `BlockBreakEvent`, respects cancelled events such as claim protection,
  uses the player's held item, and handles drops and tool durability.
- The assistant does not move blocks, load chunks, or use async world access.
  It skips a tree when its full scan area is not loaded, and a
  cancelled extra break stops the current chop.

Approach the tree first if its trunk or canopy is outside the loaded area. The
assistant will then leave it alone rather than chop only a partial tree.

## Configuration

`config.yml` ships as a default sample. The values are deliberately bounded:

```yaml
default-enabled: true
max-tree-logs: 256
max-tree-leaves: 1024
max-horizontal-radius: 24
max-vertical-radius: 48
blocks-per-tick: 12
require-natural-leaves: true
require-natural-soil-root: true
disabled-player-uuids: []
```

The `disabled-player-uuids` list is maintained by the command and should not be
edited while the server is running.

## Build

Use a Paper 1.21.11 server installation with its matching API and libraries:

```sh
FIESTA_SERVER_HOME=/path/to/paper-server ./build.sh
```

The build creates `dist/FiestaAutoChopper.jar` and prints its SHA-256. It does
not install the jar or alter a running server.

## Installation

Copy the built jar into the Paper server's `plugins/` directory and restart the
server during a maintenance window. Paper does not support safely hot-loading
plugins into a live server.

## License

MIT. See [LICENSE](LICENSE).
