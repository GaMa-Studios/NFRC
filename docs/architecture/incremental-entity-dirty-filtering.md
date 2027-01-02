# Incremental entity dirty filtering

NeoForge emits an entity post-tick callback for every ticking entity. The manager now compares that entity's current AABB and runtime ID against the incremental ServerLevel index before adding it to the pending-update map.

Unchanged entities are not retained in the per-tick pending map and do not enter the batch flush. A changed entity is queued once by UUID; the last observed instance wins. The batch still applies on the server thread through the atomic native apply operation.

This does not eliminate the cost of receiving NeoForge's entity tick callbacks or reading each entity's AABB. It avoids per-tick pending-map churn and repeated adapter processing for entities whose indexed geometry did not change.

Lifecycle events remain responsible for full reconciliation after joins, leaves, and chunk load/unload. The runtime probe verifies that a newly indexed entity is clean, an unchanged post-tick callback produces no native generation change, movement marks it dirty, applying the update clears the dirty state, and removal marks it dirty again.
