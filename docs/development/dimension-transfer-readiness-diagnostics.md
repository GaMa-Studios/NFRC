# Dimension-transfer destination readiness diagnostics

The opt-in ServerLevel lifecycle probe uses a dedicated chunk ticket while preparing a
Nether destination for a non-player entity transfer.

The probe distinguishes three states:

- a destination chunk being loaded (ServerLevel.hasChunkAt);
- its entity sections being available (ServerLevel.areEntitiesLoaded);
- the transferred UUID being visible through the destination ServerLevel and the
  persistent native spatial snapshot.

The ticket is held through the transfer verification and released only after the
probe succeeds. It is not a production workaround and does not weaken the UUID-based
destination insertion assertions.

The readiness trace records the destination chunk and entity-section state during
initial preparation, after lifecycle refresh, and immediately before
Entity.changeDimension. If readiness is lost between those points, the probe
fails before performing the transfer so the state transition can be isolated.

Expected runtime markers:

- [NFRC-DIMENSION-TARGET-READINESS]
- [NFRC-DIMENSION-ENTITY-JOIN]
- [NFRC-DIMENSION-TRANSFER-DIAGNOSTIC]

This test is enabled only by the existing NFRC_TEST_SPATIAL=1 CI environment.
