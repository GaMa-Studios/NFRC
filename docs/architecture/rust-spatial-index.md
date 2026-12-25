# Batched Rust spatial index

An immutable Java-owned packed AABB snapshot is transferred in one JNI call with a batch of query AABBs. Rust builds a uniform grid, performs exact AABB tests, and returns compact (queryIndex, snapshotIndex) pairs. No Minecraft objects or mutable world state cross JNI.

- Grid cell size: 16 world units.
- AABBs spanning more than 4096 cells go into an oversized side list.
- Queries spanning more than 4096 cells use a complete scan to avoid missing candidates.
- Candidate indices are sorted and deduplicated; output is deterministic.
- Touching faces alone are not intersections.
- Invalid, non-finite, inverted, malformed, or out-of-range inputs are rejected.

The first JNI version rebuilds the index on each call intentionally. It measures transfer + index construction + query + result transfer and avoids introducing native pointer handles/lifetime hazards before a baseline exists. Java remains the compatibility/reference path. No gameplay hook or automatic native selection is enabled.
