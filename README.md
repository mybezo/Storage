# Storage

A Paper plugin that lets players carry their **gear** between realms (for example Skyblock and Survival) through a shared MariaDB database.

Put an item in on one server, take it out on another. Each item can only be taken once, so nothing can be duplicated.

## Features

- **Two-way transfer** between any number of servers that share the same database.
- **Personal storage.** Players only ever see their own items.
- **Simple menu.** `/storage` opens a 27-slot chest. Drag gear from your inventory into the menu to store it (or shift-click it), pick an item up from the menu to take it out.
- **Gear only.** Armor, weapons and tools by default; fully configurable.
- **Lossless.** Items are stored exactly as they are, including enchantments, custom names and Slimefun data.
- **Safe against duplication.** Taking an item is a single atomic database operation, and every item is removed from the player before it is written.
- **Java, Bedrock, premium and cracked players.** Players are identified by name; Floodgate already gives Bedrock names their own prefix.
- **Staff tools.** Staff can open and edit another player's storage, and every action is logged.

## Requirements

- Paper 1.21 or newer (tested on 26.3)
- Java 21 or newer
- MariaDB (or MySQL-compatible) database reachable from every server

The database driver and connection pool are downloaded by the server on first start, so the jar stays small.

## Installation

1. Create a database and a user for it.
2. Put `Storage-<version>.jar` into `plugins/` on every server and start each server once.
3. Edit `plugins/Storage/config.yml` on each server:
   - Use **identical** `database` settings everywhere.
   - Give each server its own `realm` name (for example `skyblock`, `survival`).
4. Restart the servers, or run `/storage reload`.

If the plugin cannot reach the database it disables itself and prints the reason in the console.

## Commands

| Command | Description | Permission |
| --- | --- | --- |
| `/storage` | Open your own storage | `storage.use` (default: everyone) |
| `/storage view <player>` | Open another player's storage | `storage.staff` (default: op) |
| `/storage reload` | Reload the configuration | `storage.admin` (default: op) |

Alias: `/realmstorage`.

## Configuration

```yaml
database:
  host: 127.0.0.1
  port: 3306
  name: storage
  user: storage
  password: change-me
  pool-size: 4

realm: skyblock     # name of this server, written to the log
max-items: 27       # items per player (the menu has 27 slots)

gear:
  suffixes: [_HELMET, _CHESTPLATE, _LEGGINGS, _BOOTS, _SWORD, _AXE, _PICKAXE, _SHOVEL, _HOE, _SPEAR]
  materials: [BOW, CROSSBOW, TRIDENT, MACE, SHEARS, FISHING_ROD, ELYTRA, SHIELD, ...]
  blocked-materials: []   # never accepted
```

A material counts as gear when its name ends with one of the `suffixes` or is listed in `materials`. All messages and the menu title can be changed under `messages`; colors use `&` codes.

## Database

Two tables are created automatically:

- `storage_items`: the stored items (owner, serialized item, realm, timestamp).
- `storage_log`: one row per store/take, including the staff member's name when staff act on someone else's storage.

## Building

```
mvn package
```

The jar is written to `target/Storage-<version>.jar`. Every push to `main` is also built by GitHub Actions.
