# Native Geometry Module

Status: implemented and verified on Windows and Linux in GitHub Actions run [51619203146](https://github.com/GaMa-Studios/NFRC/actions/runs/51619203146).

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

It returns the intersection count and fills the corresponding output prefix. The public Java API validates input and currently uses the Java implementation by default. The native JNI path is package-private and experimental; it is exercised by differential tests and benchmarks but is not selected automatically because the measured end-to-end path has not demonstrated a consistent performance win. The native entrypoint independently validates array dimensions and every AABB. Invalid native input raises `IllegalArgumentException`.

This is deliberately a batch API. It does not perform JNI calls per entity or per box.

## Threading and ownership

The API operates on caller-provided numeric snapshots. It does not retain Java arrays or references after the call. Native transfer buffers are reused per calling thread, with retained capacity bounded to batches of at most 65,536 AABBs; larger one-off batches use temporary buffers. It is safe to call from a worker only when the caller has captured a consistent immutable snapshot. Applying any results to Minecraft state remains the responsibility of the Java server thread.

## Not yet enabled in gameplay

The module is currently exercised by native-load and compatibility smoke tests. No live entity, collision, pathfinding, or world subsystem uses it yet. No performance improvement is claimed. Before gameplay integration, compare semantics against Minecraft's actual AABB implementation and benchmark realistic batch sizes on Windows and Linux.


## Verification

The cross-platform CI run passed all six Rust tests, native library builds, JNI batch geometry smoke tests (`intersections=1`), and Java fallback smoke tests. The same test vector produced identical results with native execution enabled and with native execution disabled. This confirms the current bridge contract and fallback behavior, not a performance gain.

## Benchmark decision

The first repeated Java 21 CI benchmark on Windows Server 2025 and Linux compared the Java reference with the complete JNI/Rust call (including validation, array transfer, and output transfer). The Rust path was slower at every tested batch size from 1 through 32,768 on both operating systems. At 32,768 boxes the measured JNI path was approximately 1.12x slower on Linux and 1.49x slower on Windows. Smaller batches showed a larger gap.

The native bridge also reuses bounded per-thread transfer buffers; this reduced temporary allocation but did not reverse the result. These are exploratory GitHub-hosted runner measurements, not stable hardware benchmarks. The practical decision is nevertheless conservative: keep Java as the default implementation and retain Rust as an experimental path. Do not route gameplay collision or entity queries through JNI until dedicated hardware benchmarks show a repeatable end-to-end win on each supported operating system.
