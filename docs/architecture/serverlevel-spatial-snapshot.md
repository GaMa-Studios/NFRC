# ServerLevel spatial snapshots

## Purpose

\`ServerLevelSpatialIndex\` is an experimental, read-only adapter between one Minecraft 1.21.1 \`ServerLevel\` and the persistent Rust broad-phase index. It is not wired into AI, collision, targeting, pathfinding, or any gameplay decision.

Java remains authoritative. The adapter reads entities on the owning server thread, packs their axis-aligned bounding boxes into primitive arrays, and crosses JNI once per full snapshot replacement or query batch. No Minecraft object, entity reference, or mutable world state is passed to Rust.

## Snapshot ownership

- One adapter belongs to exactly one \`ServerLevel\` (one dimension instance).
- \`refresh()\` captures the level's currently loaded, non-removed entities and replaces the entire native snapshot.
- Entity identity is stored on the Java side as parallel arrays of runtime entity IDs and UUIDs. Native results contain snapshot indices, not Minecraft IDs.
- UUID is the stable identity used by callers to distinguish an entity from a later entity that reuses the same runtime ID.
- The monotonically increasing generation changes only after a successful replacement.
- A failed native replacement leaves the prior Java mapping and native snapshot intact.
- \`close()\` destroys the native handle and clears Java mappings. It is idempotent; access after close is rejected.

The adapter intentionally performs a full snapshot replacement. It does not claim incremental add/remove tracking and does not infer entity lifecycle from events.

## Threading contract

All adapter methods that inspect the level or access the snapshot (\`refresh\`, \`query\`, \`generation\`, \`entityCount\`, \`close\`) require the Minecraft server thread. This keeps the capture boundary consistent with the server's authoritative entity state.

Rust owns immutable spatial snapshots behind opaque handles. It may execute its internal query work without touching Minecraft. Query results return to Java and are mapped against the exact generation's Java-side arrays. The current adapter does not expose an API for off-thread callers.

## Query semantics

\`query(List<AABB>)\` packs all query boxes into one JNI call. Results are broad-phase AABB intersections from the snapshot captured by the most recent successful refresh. A candidate is a snapshot identity, not a live entity reference and not a guarantee that gameplay-specific filters (team, spectator state, visibility, collision rules, entity type, or mod hooks) have passed.

Callers must refresh at a deliberate server-thread boundary before using results that need to represent current positions. They must resolve UUIDs against the owning level and re-check relevant entity state before applying any gameplay effect.

## Current verification scope

The opt-in dedicated-server probe exercises:

1. Adding a test entity in an explicitly loaded chunk and capturing it.
2. Querying its initial AABB.
3. Rejecting query and refresh calls from a worker thread.
4. Moving the entity into another explicitly loaded chunk and verifying the old/new AABB results after refresh.
5. Removing the entity, refreshing, and verifying it no longer appears.
6. Closing the native index.

The probe runs only when \`NFRC_TEST_SPATIAL=1\` is set. It is not enabled in normal production sessions.

## Known limitations and next verification

- No automatic hook currently refreshes or closes snapshots when chunks or dimensions load/unload.
- The adapter captures the entities returned by \`ServerLevel.getAllEntities()\` at refresh time; it does not index unloaded entities.
- No incremental update path, per-tick scheduling, gameplay integration, or performance claim exists.
- Runtime verification still needs to cover chunk unload/reload, dimension transitions, entity removal/re-addition, passenger/part entities, and server shutdown/resource cleanup.
- Snapshot generation and UUID mapping must remain paired. Never retain a snapshot index across a successful refresh.
- A caller must not treat a stale candidate as permission to mutate an entity without re-resolving it on the server thread.


## Per-dimension lifecycle manager (NFRC-015)

`ServerLevelSpatialIndexManager` owns at most one index for each `ResourceKey<Level>` and also records the exact `ServerLevel` instance. This prevents a stale unload event for an old level instance from closing a newer instance that happens to use the same dimension key.

- `LevelEvent.Load`: create the index after the level has been added to the server's level map.
- `LevelEvent.Unload`: close the matching index before `ServerLevel.close()`.
- `ServerStoppedEvent`: close any remaining indexes after level-unload events as a final shutdown safety net.
- Duplicate load for the same level instance is idempotent.
- A replacement level instance closes the old index before registering the new one.
- `indexFor(level)` checks both the dimension key and object identity.
- The manager is opt-in via `-Dnfrc.spatial.enabled=true`; the dedicated-server CI probe enables it with `NFRC_TEST_SPATIAL=1`.
- If native execution is unavailable, the manager does not create native indexes.

The manager does not refresh snapshots automatically and does not run on every tick. A successful index lookup returns the last explicitly captured snapshot. Callers must still refresh deliberately and re-resolve candidates against live Java entities before gameplay use.

The runtime manager probe verifies that all loaded dimensions have distinct managed indexes, that a synthetic unload removes the Nether index, and that a subsequent load creates a new index rather than reusing the closed one. It also moves a real test Zombie through vanilla `Entity.changeDimension(DimensionTransition)` and requires both source and destination levels to receive lifecycle notifications, advance their snapshot generations, and reflect the entity's UUID in only the destination level. The server shutdown hook logs the number of level-unload closures and verifies that no index remains. This does not yet replace the synthetic dimension unload/reload check with a real server-level unload.

## Entity and chunk lifecycle notifications (NFRC-016 initial stage)

The manager now observes `EntityJoinLevelEvent`, `EntityLeaveLevelEvent`, `ChunkEvent.Load`, and `ChunkEvent.Unload` for server levels. These callbacks only mark the owning level dirty. In particular, the join and chunk-load callbacks do not enumerate entities or access chunk contents: NeoForge documents that they may run before the chunk reaches FULL, where such access can deadlock chunk promotion.

At `ServerTickEvent.Post`, all notifications for a level are coalesced into at most one full snapshot refresh for that tick. A failed refresh retains the previous native snapshot and schedules a retry on a later tick. Level unload removes the level from the dirty set. All manager state remains server-thread confined.

This is an event-coalesced full replacement, **not yet an incremental native insert/remove index**. It handles entity membership changes and chunk lifecycle changes without scanning the world in each event callback, but it does not detect ordinary entity movement or bounding-box changes. Until the next lifecycle-triggered refresh or an explicit refresh, spatial positions can therefore be stale. No gameplay caller is permitted to rely on this experimental snapshot yet.

Next verification must exercise: cancelled joins (which may mark a harmless extra refresh), entity removal and re-addition with reused runtime IDs, chunk unload/reload, cross-dimension transfer, and refresh failure/retry. Incremental native updates and movement tracking remain separate follow-up work; they must preserve atomic snapshot publication and Java-side identity mapping.


## Dimension-transfer probe: destination entity-ticking readiness (NFRC-026)

The transfer probe temporarily forces the destination chunk through `ServerLevel.setChunkForced(x, z, true)` before invoking vanilla `Entity.changeDimension(DimensionTransition)`. Calling `ServerLevel.getChunkAt` synchronously obtains a full block chunk but does not itself establish entity-ticking status. A generic `addRegionTicket(TicketType.FORCED, chunk, 0, value)` creates a level-33 FULL ticket; this is insufficient for the probe's entity-section ticking precondition. `ServerLevel.setChunkForced` is the complete world-level operation: it records the forced chunk, loads it, and applies vanilla `ChunkMap.FORCED_TICKET_LEVEL` (level 31).

The probe does not transfer immediately after the synchronous chunk lookup. It waits across real server ticks until `ServerLevel.isPositionEntityTicking(destination)` confirms the destination's entity section and entity-ticking range are ready, with a bounded 200-tick preparation timeout. Only then are snapshot generations captured and vanilla `Entity.changeDimension` invoked. This avoids inserting the test entity while the target chunk's entity-ticking future is still waiting for its surrounding full-chunk region.

The probe preserves any pre-existing forced state and removes only a ticket it added itself, both after successful verification and on explicit failure paths. This is test scaffolding only; it does not change production chunk-ticket policy or spatial-index behavior. Runtime diagnostics inspect `PersistentEntitySectionManager.isLoaded(UUID)`, `canPositionTick(ChunkPos)`, chunk visibility, forced-chunk state, and the chunk holder's debug status.


## Real chunk unload/reload probe (NFRC-028)

The dedicated-server smoke probe now exercises a real far-away Overworld chunk through the world-level `ServerLevel.setChunkForced` API. Test-only `ChunkEvent.Load` and `ChunkEvent.Unload` listeners filter by the exact test chunk and only increment counters/capture the current snapshot generation; they do not access chunk contents. This is important because NeoForge may fire `ChunkEvent.Load` before the chunk reaches FULL.

The probe waits for entity-ticking readiness, adds a persistent Armor Stand, and verifies its UUID in both `ServerLevel.getEntity(UUID)` and the native snapshot. It then removes the forced ticket and waits for the actual unload event, absence from the loaded chunk set, UUID lookup, and spatial snapshot, plus a generation advance after the unload event. It re-forces the same chunk, waits for the reload event and entity-ticking readiness, and verifies that the saved entity reappears with the same UUID in the spatial snapshot. Finally it discards the reloaded entity, waits for the removal refresh, and releases the ticket.

Each asynchronous phase has a bounded real-tick timeout. Event listeners become inactive after completion/failure. The probe is enabled only by the dedicated-server runtime test flag and does not alter production chunk-ticket behavior.


## Runtime entity ID reuse guard (NFRC-029)

`ServerLevelSpatialIndex.resolveCandidate(Candidate)` resolves a candidate through the current level's runtime-ID lookup only when the live entity still matches the UUID captured in the candidate snapshot, belongs to the same level, and is not removed. This prevents a stale broad-phase candidate from resolving to a different entity after Minecraft reuses the runtime ID.

The dedicated-server probe deterministically exercises the reuse case through the public `Entity.setId(int)` API: it inserts entity A with a chosen unused ID, captures its candidate, removes A and refreshes the snapshot, then inserts entity B with the same runtime ID and a different UUID. The stale candidate must resolve to null, while B's current candidate must resolve to B. The test then removes B and verifies cleanup.

This is a controlled regression test of ID reuse, not a claim that vanilla's monotonically increasing allocator naturally reuses IDs during ordinary short server runs.