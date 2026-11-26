# Status

Living doc for open TODOs, known gaps, and resolved issues. For how the
hardware works, see `implementation.md`.

Last updated: 2026-11-24.

## Known gaps / not covered

From `implementation.md` sections 4.6 and 8.3/8.4:

* **Cocotb RTL-simulation flow is a no-op.** `pca_compblock_cocotb/` (used by
  `simulate.py --test` / `make test-all`) is not in the repository. When it's
  missing, or cocotb isn't installed, `simulate.py` prints a warning and
  exits 0. So `make test-all` only checks that each `configs/test_*.json`
  shape elaborates and that test vectors export -- it does not simulate any
  of them. Hardware correctness is currently covered only by the ChiselSim
  tests (`sbt test`).
* **Mode-switch hazard untested.** `PCACompBlock`'s `dataReceivedStageReg` is
  only cleared in the compute branch: if `indatavalid` was high the cycle
  before `updateIEM`/`verifyIEM` asserts, the pipeline keeps firing on stale
  data. The existing tests avoid this by deasserting `indatavalid` for at
  least one cycle before switching modes, but the hazard itself isn't
  exercised.
* **`outQ` back-pressure overwrite untested.** If a new frame completes while
  the previous result is still waiting to enter a full output queue,
  `compressedReg` is silently overwritten. Not covered by any test.
* **No cross-block result combiner.** Adding the `nblocks` partial output
  vectors together is left to the integration level; `PCACompTop` is an
  empty stub with unused `iemfloat`/`iemexp` parameters.
* **`BlackBoxSRAM1RW` variant untested.** All ChiselSim tests run with
  `useSyncReadMem = true`; the `ExtModule`/foundry-SRAM-macro hook
  (`useSyncReadMem = false`) has no test coverage.
* **Several-frames-in-a-row / gaps in `indatavalid` untested.** Existing
  tests stream exactly one frame per simulation, rows back to back, with
  `indatavalid` held high throughout.

## Resolved

### AxiPCACompBlock 32-bit register width limitation (resolved 2026-11-24)

`AxiPCACompBlock` used to require `width*encbw <= 32` and `m*redbw <= 32`
(the IEM-row and output-element widths), so only `PCAConfigPresets.small`
could elaborate through the AXI wrapper -- `medium`, `large`, and `cfg1` all
failed.

Fixed by generalizing `iem_data_w`/`iem_verify_r`/`outq_r` into multi-word
regions decoded by address offset, the same pattern `fillup_w` already used
for input rows: writes stage into a `Vec` word by word; a new `iem_commit_w`
fires the `updateIEM` pulse explicitly once an IEM row is fully staged; and
`outq_r` only pops its FIFO entry when the *last* word's address is read, so
a partial/aborted read sequence never needs an explicit restart command.

`AxiPCACompBlockSpec` now also covers `cfg1`, `medium`, and `large`.
