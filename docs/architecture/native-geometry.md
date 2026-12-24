# Native Geometry Module

Status: first Rust computation module; JNI batch smoke tests are under CI validation.

## Scope

The module contains pure numeric geometry operations only. It does not own Minecraft objects, query live world state, schedule work, or mutate entities.

Implemented primitives:
- `Vec3`: finite-coordinate validation, squared length, squared distance, normalization.
- `Aabb`: validated bounds, strict intersection semantics (touching faces do not intersect), inclusive point containment.
- `batch_intersections`: evaluates packed candidate AABBs against one query AABB while preserving input order.

## JNI contract

`NativeGeometry.countAabbIntersections` accepts:
- `boxes`: flat `double[]`, six values per candidate in minX/minY/minZ/maxX/maxY/maxZ order.
- `query`: exactly six values in the same order.
- `output`: caller-owned `boolean[]`, at least one slot per candidate.

It returns the intersection count and fills the corresponding output prefix. The Java API validates input and uses a Java fallback whenever the native bridge is unavailable. The native entrypoint independently validates array dimensions and every AABB. Invalid native input raises `IllegalArgumentException`.

This is deliberately a batch API. It does not perform JNI calls per entity or per box.

## Threading and ownership

The API operates on caller-provided numeric snapshots. It does not retain Java arrays or references after the call. It is safe to call from a worker only when the caller has captured a consistent immutable snapshot. Applying any results to Minecraft state remains the responsibility of the Java server thread.

## Not yet enabled in gameplay

The module is currently exercised by native-load and compatibility smoke tests. No live entity, collision, pathfinding, or world subsystem uses it yet. No performance improvement is claimed. Before gameplay integration, compare semantics against Minecraft's actual AABB implementation and benchmark realistic batch sizes on Windows and Linux.
