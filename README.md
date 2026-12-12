# Storage

A Paper plugin that lets players carry items between realms (for example Skyblock and Survival) through a shared MariaDB database.

Put an item in on one server, take it out on another. Each item can only be taken once, so nothing can be duplicated. With `allow-own-take: false` an item can never be taken out on the realm it was put in from.

## Features

- **Two-way transfer** between any number of servers that share the same database.
- **Personal storage.** Players only ever see their own items.
- **Works like an ender chest.** `/storage` opens a normal 27-slot chest: drag, drop, shift-click and swap items exactly as you would in any chest.
- **Per-realm rules.** By default Skyblock accepts gear (plus any listed items) and Survival accepts ore (plus any listed items). Items put in on one realm can only be taken out on another one.
- **Lossless.** Items are stored exactly as they are, including enchantments, custom names and Slimefun data.
- **Safe against duplication.** A storage can only be open in one place at a time, on any realm. Every change is written to the database immediately, and the lock is released when the menu closes. If a server crashes the lock simply expires.
- **Java, Bedrock, premium and cracked players.** Players are identified by name; Floodgate already gives Bedrock names their own prefix.
- **Staff tools.** Staff can open and edit another player's storage, and every visit is logged.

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

realm: skyblock     # name of this server; selects the deposit rules and marks where items came from

deposit:            # what each realm may put in
  skyblock: {gear: true, ore: false, materials: []}
  survival: {gear: false, ore: true, materials: []}

gear:
  suffixes: [_HELMET, _CHESTPLATE, _LEGGINGS, _BOOTS, _SWORD, _AXE, _PICKAXE, _SHOVEL, _HOE, _SPEAR]
  materials: [BOW, CROSSBOW, TRIDENT, MACE, SHEARS, FISHING_ROD, ELYTRA, SHIELD, ...]
  blocked-materials: []   # never accepted

ore:
  suffixes: [_ORE]
  materials: [RAW_IRON, COAL, DIAMOND, ANCIENT_DEBRIS, ...]
```

A material counts as gear (or ore) when its name ends with one of the `suffixes` or is listed in `materials`. All messages and the menu title can be changed under `messages`; colors use `&` codes.

## Database

Two tables are created automatically:

- `storage_items`: the stored items (owner, serialized item, slot, the realm it was stored from, timestamp).
- `storage_lock`: which menu currently has a player's storage open.
- `storage_log`: one row each time staff open another player's storage.

## Building

```
mvn package
```

The jar is written to `target/Storage-<version>.jar`. Every push to `main` is also built by GitHub Actions.
