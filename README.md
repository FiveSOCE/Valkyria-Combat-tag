# ValkyriaCombatTag

Rolling PvP combat tags, combat logout bodies, command lockdown and flight shutdown for Valkyria.

## Downloads and compatibility

| Server target | Java | Final JAR name | Download |
| --- | --- | --- | --- |
| **Paper 1.18.2** | 17 | `MiraCombattag_1.18.2.jar` | [Download 1.18.2 JAR](https://github.com/FiveSOCE/Valkyria-Combat-tag/releases/download/dev-1.18.2/MiraCombattag_1.18.2.jar) |
| **Paper 1.21.11–26.3** | Java 21 baseline; Paper 26.3 requires Java 25 | `ValkyriaCombatTag_1.21.11-26.3.jar` | [Download modern JAR](https://github.com/FiveSOCE/Valkyria-Combat-tag/releases/download/valkyria-modern-1.21.11-26.3/ValkyriaCombatTag_1.21.11-26.3.jar) |

**Build status:** Source `feb319b` passed [CI run 47955760168](https://github.com/FiveSOCE/Valkyria-Combat-tag/actions/runs/47955760168); published asset SHA-256: `c9931271f29672fa9845dff78671ac36ef6f442e5f9c2cae0db135fb6b12367d`.

**Installation:** Back up plugin data, remove older JAR copies and install only the build matching your server. Never install both builds together.

[Legacy source](https://github.com/FiveSOCE/Valkyria-Combat-tag/tree/compat/1.18.2) · [Modern source](https://github.com/FiveSOCE/Valkyria-Combat-tag) · [All releases](https://github.com/FiveSOCE/Valkyria-Combat-tag/releases)

## Teleport request restrictions

While combat tagged, players cannot send, accept, decline or cancel teleport requests using the covered Essentials command roots and aliases, including namespaced commands and Core chat buttons. These restrictions override the normal command bypass permission and configurable allowlist. The default tag duration is 30 seconds; backpack remains allowed by the default configuration.

## Dependencies and installation

- Paper 1.21.11
- Java 21
- MiraCore 0.2.0 or newer
- MiraFactions 0.2.8 or newer
- MiraFly 0.1.2+ optional/recommended

MiraFactions is required because SafeZone behavior is part of the combat-tag rules. MiraFly is optional at plugin-load level, but when installed its runtime flight state is shut down on combat entry.

## Combat Rules

When actual uncancelled PvP damage occurs:

- the damaged player is tagged
- the attacking player is tagged
- both players receive the same full combat duration
- another qualifying PvP hit refreshes both players back to the full duration
- default duration is 30 seconds

MiraCombatTag only reacts after Bukkit/Paper reports real damage. Cancelled attacks and zero-damage hits do not create combat state.

Player attribution covers direct player hits plus player-owned projectiles/throwables, TNT, area-effect clouds and tameable attacks where Bukkit can resolve the responsible player.

## SafeZones

Combat tagging is disabled when either participating player is currently inside a MiraFactions SafeZone.

The damage listener also respects already-cancelled events, so MiraFactions SafeZone damage prevention remains authoritative and cannot accidentally produce a combat tag from a blocked attack.

WarZones and normal faction/wilderness territory remain tag-enabled.

## Command Lockdown

While tagged, normal players cannot use commands.

The default `commands.allowed-while-tagged` list contains `backpack`. Every attempted command is cancelled before normal command handling and the player receives the configurable `messages.command-blocked` response, including the remaining combat seconds.

Server operators have `miracombattag.bypass.commands` by default for administration/testing. This bypass affects command blocking only; it does not prevent the player from entering combat state.

## MiraFly Integration

Entering combat immediately removes MiraFly-managed flight.

MiraCombatTag disables faction flight first through MiraFactions' registered `FactionFlightController`, then disables any remaining personal MiraFly state. This is important because directly setting Bukkit `allowFlight` to false would leave MiraFly's internal state active and allow its scheduler to restore flight.

A short maintenance check keeps tagged players grounded if another system attempts to restore MiraFly state before the combat timer expires.

Creative and Spectator flight are not treated as MiraFly flight.

## Messages

`config.yml` provides customizable text for:

- entering combat
- repeated-hit timer refreshes
- blocked command attempts
- flight removal
- leaving combat

The default refresh message is intentionally blank to avoid chat spam during rapid PvP exchanges.

Supported placeholders include `%opponent%`, `%seconds%` where relevant.

## API / Events

`CombatTagApi` is registered through Bukkit ServicesManager and MiraCore.

It exposes:

- combat-state lookup
- remaining combat duration
- latest opponent lookup
- programmatic PvP tagging with SafeZone checks
- explicit tag clearing

`CombatTagChangedEvent` fires for:

- `TAGGED`
- `REFRESHED`
- `EXPIRED`
- `CLEARED`

PvP tag applications are also recorded through MiraCore audit history.

## Configuration

Default configuration:

```yaml
tag-duration-seconds: 30

commands:
  allowed-while-tagged: [backpack]

messages:
  enter: "&cYou are now in combat with &f%opponent%&c for &f%seconds%s&c."
  refresh: ""
  command-blocked: "&cYou cannot use commands while in combat. &7%seconds%s remaining."
  fly-disabled: "&cFlight was disabled because you entered combat."
  expired: "&aYou are no longer in combat."
```


## Permissions

| Permission | Default | Description |
| --- | --- | --- |
| `miracombattag.bypass.commands` | op | Allows commands while combat tagged. |

## Modern installation

Fresh Valkyria data directory; no automatic legacy data import. Legacy Java integration contracts and permission nodes remain available during the coordinated rebrand. Never install both plugin JARs.


## Combat logout and restrictions

Combat logging is disabled by default. When enabled, a tagged disconnect creates a stationary armour stand with copied gear and persistent health. The inventory is escrowed in combat-logout.yml. The body can be killed or expires after 120 seconds; drops, offline faction power loss and Minecraft statistics are processed at settlement, not on reconnect. Timeout credits the last opponent. Install the updated ValkyriaFactions alongside this release; updated ValkyriaScoreboard receives immediate killstreak updates. Reconnection before expiry restores stored inventory and remaining body health. Ambiguous transactions require manual reconciliation.

`/combatlogout list`, `/combatlogout inspect <uuid>`, `/combatlogout resolve <uuid> <keep-player|restore-escrow|mark-dead> confirm` require `valkyriacombattag.recovery` (op by default). Reconcile player data and drops before resolving; preserve the journal. Elytra, fireworks and chorus fruit are independently configurable restrictions. Teleport, utility and economy commands are blocked even with normal command bypass; backpacks are allowed by default. Actionbar shows opponent and remaining seconds.

Twilight-aware logout escrow: records the world policy at disconnect, checks Twilight PvP/faction rules before body attacks, drains offline backpack contents only after the DROPPING journal state, persists drained items before drops, records Twilight death stats and uses its authorised reconnect/respawn bridge. XP is cleared on dead reconnect. Missing integrations block settlement; ambiguous crashes require existing recovery commands. Deploy matching Twilight/Backpacks versions and test on a staging server.
