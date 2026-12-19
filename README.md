# ArcExcellentCrates

Standalone Paper plugin for placed crates, weighted rolls, physical keys,
the key shop and durable recovery. The plugin owns the catalog and its anchors.

## Requirements

- Paper/Purpur 1.21.11 or 26.3, Java 25 bytecode
- ArcCore, PacketEvents and ARC with the shared item materializer
- ItemsAdder for catalogs using custom models and furniture
- RedisEconomy for the premium-token key merchant and HuskSync when inventories are shared

## Installation and migration from 0.14

1. On the catalog owner (Spawn), copy the contents of `ExcellentCrates/crates`
   and `ExcellentCrates/keys` to the corresponding directories in
   `plugins/ArcExcellentCrates/`. Keep every ID, anchor and weight. Keep the
   existing `features.yml`, visuals, shop, openings and periodic-key journals.
2. Install compatible ARC, ArcRanks and ArcCasino builds that read
   `CrateLocationService`. Replace the old provider in the ARC reward catalog.
   Remove the ExcellentCrates JAR from the active plugin root before starting
   the new owner. Its saved files can be retained for rollback. Neither
   ExcellentCrates nor NightCore is needed by ArcExcellentCrates.
3. On receiver backends (Survival) keep both catalog directories absent. They
   fetch templates and reward information over Redis. Copying an issuing
   catalog there would create an independent ledger.
4. After restart check the protected position count, loaded cases, recovery
   backlog, preview, and an existing physical key. For catalog file changes
   reload the plugin as a unit. The owner rejects conflicting definitions,
   duplicate positions and incomplete key catalogs at startup.

Left-click previews a placed case. Right-click opens it. An administrator
can Shift + left-click to edit its appearance or remove one confirmed anchor.
`/arc-crate` places a vanilla chest, trapped chest, barrel, Ender Chest or
ItemsAdder furniture on the empty block next to the selected face.

`/cratekeys` opens the spawn merchant's native Paper dialog for ordinary
physical keys. `key-shop.yml` ships disabled; its `world`, `anchor`,
`max-distance`, and seven `offers` prices form the complete operator surface.
Prices are positive whole premium tokens. `/cratekeys reload` requires
`ecia.admin`, refreshes the settings, and invalidates old offers. Players need
`ecia.use` and must remain near the merchant to confirm a purchase. The shop
copies the current native key template, keeping its identity and model; it
does not issue or change owner-bound periodic keys.

Each sale records its payment and delivery barriers under `key-shop-sales/`.
An unresolved payment or inventory result blocks further purchases by that
UUID and requires manual review; the shop never blindly retries a withdrawal,
reissues a key, or promises an unconfirmed refund. Keep that journal with the
plugin data during recovery.

`features.yml` ships disabled. Enable managed openings only after configuring
each case and its native rewards. `menus.yml` contains six-row history and
pool screens. Names and presentation are configurable;
model 11001 is rejected in every menu template. Russian and English chat text
is in `lang/`; all player and administrator interfaces always use Russian,
regardless of the Minecraft client language. `EciaLocale` owns message selection;
`ArcCrateCommand` uses Russian labels for its administrator dialogs. Existing
protection messages in `config.yml` remain authoritative.
Ordinary player chat notices use a white body with gold crate/key names,
amounts and reset dates. Notices keep `notice.heading` when the wrapped body
leaves room within three rows. Periodic key receipts always retain that heading,
followed by a mint result and one white bullet per key: three rows for one key,
four for two. Longer custom values keep every word. The large key remains
anchored to the third row. The free-key hint states the Peasant rank and about
five minutes of active play on Spawn, with a separate neutral reset-time row.
Self-grants omit the separate request-sent chat confirmation in both commands
and dialogs; the recipient still receives the actual key-delivery notice.
`CrateChatNotice` wraps resolved literal values, places the text column
31 logical pixels from the left edge (6 inset + 15 icon + 10 gap, no outer inset), and sends the
whole framed notice as one component. The key is `arc:crate_key_large`, U+E531:
14×27 native pixels, provider height 27 / ascent 26 / advance 15. Install and
publish that ItemsAdder glyph before activating this version. Compact protection
actionbars keep their existing presentation. Player chat has no added outer inset;
console output retains ordinary spaces. Key receipts put the key or crate name
on its own body row, giving the large glyph three meaningful text rows even
for short names. Known prior defaults migrate automatically; custom copy is preserved.
The descriptive `Ключ от кейса` label stays white while the actual crate name
is gold; known physical-key name formats are composed from literal components.

`CrateChatNoticeTest` exports actual rendered components to
`build/reports/crate-chat-notices.json`. `scripts/preview-crate-chat.py` renders
those fixtures through the ops workspace's shared Minecraft renderer, using
an official 1.21.11 client JAR, the current server pack and matching Faithful32.
It records input hashes and checks every rendered line against chat width.
These images are offline previews; native-client acceptance is a separate check.
Issued keys retain the configured name, ItemsAdder model and the historical
string marker `excellentcrates:crate_key.id`. Existing
ordinary keys already held by players are not rewritten.
Enabled managed reward pools are checked again four ticks after server-load completion,
after PlayerParticles 8.13's three-tick preset parser. This lifecycle-owned retry
includes late reward providers even when the early enable pass succeeded.
Catalog loading records reward identities without preparing or archiving every
reward. Each opening and preview captures current models from the validated
catalog. An ItemsAdder data load refreshes the available pools without
interrupting a running reel.
Only the selected reward is prepared from the current ARC catalog at claim time.
Its resulting items are recorded before inventory delivery; a retry reuses that
receipt. Legacy pending recipes remain readable, and an unavailable provider
leaves the prize claim pending rather than rerolling or losing it.
Managed openings perform one durable weighted roll and immediately start a
player-only packet-display reel above the physical crate. The rolled item stops
beneath its pointer before delivery. A paired ItemsAdder model such as
`akira_chest` / `akira_chest_opening` switches while the reel runs; vanilla
chests use their native lid. World-visible sound and particle bursts accompany
the transition. The roulette can be private or visible to nearby players; every
viewer receives a personal display plane that continuously turns toward them.
Concurrent reels at the same crate reserve separate vertical rows, and every
reward step plays a short mechanical click before the distinct winner sound.
While the crate is idle, packet-backed item displays from its reward pool use one of 23 presets.
Alongside the original circular scenes, non-orbit layouts include a single-item
showcase, three slot-machine reels, a reward wall, conveyor, falling reward rain,
vertical trophy tower, opening card fan, and two-sided balance. Count, radius,
height, scale, speed, and range are adjustable per placed crate.
The idle preview uses one distance check for the entire set of rewards.
`case-ambient.max-view-distance-blocks` sets the 3D radius from the block centre
to the viewer's feet (default 30 blocks, 10 on Spawn). It also caps older per-anchor
overrides. The renderer removes the set on exit and restores it on approach.
Moving rewards cannot cross this boundary while the viewer stands still.
ArcCore checks the camera and opaque obstacles once per group. All rewards
animate at full rate inside 10 blocks. Longer configured ranges use reduced
detail beyond 10 blocks.
The opening reel, hologram and key highlight keep their own ranges.
Changes to this global `config.yml` limit require a plugin/server restart.
Online administrators with `ecia.admin` and the local console can run
`/arc-crate admin` for opening availability or the key receiver's role.
Only the local console can run `/arc-crate debug` to inspect the build, catalog,
read network initialization, cached recovery counts, idle previews and opening pauses.
A dash marks an unavailable value.
Pool previews use only as many reward rows as the current page needs, with at
most 27 rewards per page. A single-page pool has no navigation row or arrows.
Multi-page pools add one navigation row; previous/next controls stay visible,
disabled at the corresponding edge. Native reward descriptions and usage hints
are preserved, followed by the roll chance computed from the live pool weights.
Rewards are sorted before pagination by descending unrounded chance, then by
their visible name in Russian alphabetical order (ignoring formatting and case),
then by stable reward ID. This presentation order never changes the rolling pool.
Reward descriptions do not contain nested chance placeholders, and rendering
never changes the delivered item's quantity or metadata.

Placed cases use a native billboard `TextDisplay` above each anchor. It contains
only the case name, sits close to the block, and turns toward each viewer;
height, scale, yaw offset, and view range are configurable under `case-holograms`.
The shipped hologram and idle-animation defaults match the tuned daily cache in
the Origin world.

With configured cases, `enabled: false` pauses their openings while retaining
interception. The empty default `cases: {}` provides protection only. The
managed path accepts the native physical key by its key id, so old stamped keys
remain usable after a reload without a separate season migration.

## Managed openings

One physical key performs one weighted roll and buys one configured reward
bundle. The reel only visualizes the result already written to the durable
journal; it never rolls again while moving or when the item is delivered.

An individual case can set `free-open-period: daily` or `weekly` in
`features.yml`. Calendar windows use `free-open-time-zone` (default
`Europe/Moscow`); weeks reset on Monday. One attempt is available per player and
window. The plugin automatically grants one physical key to players from Peasant
(rank 2) after a random 5–5½ minutes of active play in the same issuing-server
connection. The wait starts after inventory recovery and pauses during AFK, death
or a minute of inactivity. Disconnecting or switching servers starts a fresh wait
on return. Qualified players can receive new keys at rollover in the same session.
A full inventory leaves the entitlement unclaimed and retries within five seconds
after space appears. Missed periods do not accumulate.
Auto-keys are personal and expire at their period boundary. A new grant replaces
the owner's expired keys for that same case and cadence in one durable inventory
transaction, including renewal in an occupied off-hand slot when storage is full.
Expired keys from storage cannot open a case: using one in the main hand removes
it and shows an expiry notice, without spending another key or starting a roll.
Any unresolved inventory receipt is resumed before this removal. Other owners'
keys and the other cadence are not reclaimed by renewal. Native appearance is preserved, but
the ordinary key marker is removed. Older keys with both markers always
use the owner, expiry and spent-ID checks. Ordinary admin/paid keys
keep their existing behavior. Holding an actual valid key highlights its case.

`PeriodicKeysService` owns the online schedule and daily notification gate;
`PeriodicKeyIssuer` persists a capacity-checked inventory witness before granting.
When HuskSync is installed, recovery and grants wait for its native inventory
unlock; sync completion retries join recovery after the provider has applied data.
`periodic-keys/` and `periodic-key-notices/` use arc-core's durable record journal.
One notification per player per local calendar day combines the received daily
and weekly keys. The notice restores the “Сундуки RusCrafting” heading and omits
the final use instruction. Reset/expiry text uses “в полночь” for daily keys and
“в понедельник, в полночь” for weekly keys, without numeric timestamps.
A native save with an unknown outcome requires fresh
player-data reconciliation; it never blindly reissues a key. Previously spent
virtual-opening IDs remain spent for their existing day/week, including after
restart. Spending an auto-key uses that same identity, so a copied item cannot
buy another roll. No reward pool, chance or quantity changes with this migration.
Enable this policy only on the single backend that owns case openings: local
journals are not a distributed quota across independent server directories.
The configured authority is the spawn server; no second issuing backend should
be enabled. Include both periodic directories in the same backup as `openings/`.

Players open and preview a crate directly at its pedestal; `ecia.use` is granted
by default. Rewards enter the inventory as real items, including
fresh redeemable ARC vouchers. No reward command is interpreted as proof of
delivery. A full inventory preserves the pending opening; free slots and
right-click a crate again to retry delivery.

## Current rewards and recovery

Every reload rebuilds the pool from the local catalog. If a preview or
key model cannot be resolved, the entire affected pool is unavailable until
the model is restored. The other weights stay unchanged. Ordinary keys
are matched by ID across legacy `ecia:season` values.

The plugin durably records an opening before key debit and records the exact
reward payload before delivery. Exact inventory preimages and saved player
receipts distinguish committed actions from actions proven not to have happened.
An uncertain disk/player-save result enters review and blocks replay of that
operation, while other openings and calendar key grants remain available.
Ordinary opening retries and periodic key checks automatically reconcile an
interrupted debit or delivery; neither a reconnect nor an operator command is
needed to release its blocking state.
Inventory changes before the first key debit abort that attempt without consuming
the key. Rejoining reconciles the latest reviewed operation against freshly loaded
player data; a newer receipt can leave an older review for operator resolution.
The console-only `arc-crate resolve <opening-uuid>` closes a reviewed reward only
after its exact reward has been compensated through native issuance; it grants
no items itself. Keep both
the plugin data directory and ARC's `data/reward-physical-archive` in backups.
Journal I/O failures remain fail-closed across settings reloads; after repairing
storage, restart the plugin runtime to reload and reconcile the journal. Never
delete a journal to reset a player's quota or clear an uncertain delivery.

After a `DELIVERED` or `EXPIRED` commit passes exact durable readback, memory retains only
its identity, timestamps, revision, actual terminal stage and virtual-period flag. The full JSON stays
unchanged in `openings/`; history loads only its requested page on the storage
executor. A missing or mismatched archive refuses that read while its compact
receipt continues to prevent replay. All other stages retain their full frozen
records, including reviews and aborted debit retries.

An owned sweep runs once per minute and expires unclaimed `MAIL` after seven days since both the
latest network activity and last mail update. It requires a complete online UUID
roster from Redis origin `proxy` and an activity-hash sample no older than ten
seconds; missing, invalid, stale or future evidence preserves the reward. Players
online on any backend are excluded. `DELIVERING` and `REVIEW` never expire.
`EXPIRED` consumes the original opening without delivery, refund or another roll;
its spent ID remains durable. This is an offline sweep, not login-time expiry.
See the [balance assessment](docs/mail-inactivity-expiry-20261103.json) and
[calculation summary](docs/mail-inactivity-expiry-20261103-result.json).
After the first `EXPIRED` record, any rollback build must understand that stage;
older binaries cannot decode the new terminal record.

Placement and removal reserve the selected position, keep the chunk loaded
and validate the catalog before an atomic YAML replacement. On a write failure
the editor checks ownership before reverting the visual shell. The world and
filesystem save separately. After a hard crash inspect the shell against
`Block.Positions` before repairing it.

A case has one physical key cost. A reward refers to an ARC catalog entry
or a physical key grant. Legacy command strings are parsed into those two
types and never dispatched as console commands. Unsupported cooldowns,
milestones, post-open actions and permission rules fail catalog validation.

## Administration

`/arc-crate` and Shift + left-click settings require `ecia.admin` (operator by
default). The command opens a native administrator center for placing a case or
granting a physical key. The key flow selects a loaded key, player, amount from
1 to 64, and exactly one backend from `key-delivery.backends`. ARC `/x` waits
briefly for that player on the selected backend. The source serializes the exact
physical key item, so the lightweight
receiver can deliver it on a backend without a local catalog. Requests
are never broadcast or retried automatically. The direct form is also available
as `/arc-crate key player key [amount] [server]`. Amount defaults to `1`, and
omitting the server grants the key on the backend where the command is run.

An administrator with `ecia.admin` can left-click a displayed reward to
materialize it through the same provider as regular openings. This action
checks permission, generation, reward identity and inventory space again
before giving the complete reward. It consumes no key and leaves existing
delivery receipts intact. Other clicks and stale previews grant nothing.

Shift + left-click changes the stationary animation, roulette audience and
geometry, hologram, or physical vanilla/ItemsAdder shell without moving the
crate anchor. Twenty-three idle presets range from horizontal orbits and fountains
to a continuously spinning fortune wheel, rocking wheel, figure eight, tilted
rings, carousel, comet trail, flower, double helix, wave, and counter-rotating
clockwork rings, plus a showcase, reels, wall, conveyor, rain, tower, fan, and
balance scene. Using a key stops the idle scene before the opening animation.

Repair requires retained reports under `grounding/<namespace>/<item>.json`
with exact config/model hashes, the native spawn transform and collision-surface
evidence. Missing or stale reports refuse repair. Models with a custom parent
are currently refused because a complete parent-provenance manifest is not yet
supported. Ordinary protection and openings do not require grounding reports.

Never delete journals to clear an uncertain transaction. Inspect the record and
player receipt first. Journal corruption stops managed opening until repaired;
protection remains an independent listener.

## Read-only acquisition API

`api/.../CrateLocationService.java` is published as `arc-crate-api:0.1.2` and
registered through Bukkit ServicesManager. Consumers use `compileOnly` and
resolve the current provider at the point of use. `acquisitionSnapshotsAsync()`
reads the loaded managed opening pools; probabilities retain every valid native
reward in the denominator. Catalogue category/entry references belong to the
source ARC catalogue and must be resolved there, not against another backend's
possibly different catalogue.

`keyTemplateAsync(keyId)` returns one detached ordinary physical key from the
current native key factory. It does not give a player an item, consume a key,
open a case, or issue an owner-bound periodic key. Nodes without a local
catalog use `CrateReadNetwork` to request current data from Spawn.
Capture, item serialization and destination decoding run on Paper; the shared
core request/reply channel bounds requests to 32 and expires replies after
10 seconds. Unavailable sources return empty snapshots or a null key, never
fabricated metadata. Close settles queued callers and releases its Redis lease.

Focused transport checks:

```bash
./gradlew :test --tests ru.ruscrafting.ecia.CrateReadNetworkTest
```

The CI integration job runs `CrateReadNetworkIntegrationTest` against Redis.

## Building

Focused calendar-key and durable-delivery regression checks:

```bash
./gradlew test --tests ru.ruscrafting.ecia.integration.PeriodicKeyIssuerTest --tests ru.ruscrafting.ecia.integration.PeriodicPhysicalKeyTest --tests ru.ruscrafting.ecia.integration.ManagedOpeningEngineTest --tests ru.ruscrafting.ecia.runtime.CrateChatNoticeTest --tests ru.ruscrafting.ecia.runtime.EciaLocaleTest
```

```bash
./gradlew test shadowJar
```

Output: `build/libs/ArcExcellentCrates-<version>.jar`.
For coordinated ARC development, use an explicit local composite:

```bash
./gradlew -ParcCoreDir=/absolute/path/to/arc-core test shadowJar
```

Published builds use the pinned public Maven dependencies. Local composite
builds do not prove that those dependencies have been published or activated.

## License

MIT
