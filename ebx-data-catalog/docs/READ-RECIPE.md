# Read recipe + deduced scan (lot 27, 2026-09-24)

## What and why

The MDM Factory's landing must be able to build a Connectors inbound feed for any catalogued table
without per-connector-type code. Each `Asset` now carries its own **read recipe** — how to read every
one of its rows — written by an official catalog scan (or, later, confirmed after a deduced scan; the
deduced-scan writer itself is `ebx-mdm-factory`'s work, out of this repo's scope). The contract is
shared by this repo, `ebx-connectors` and `ebx-mdm-factory`; field/enum names are not renamed here.

## What this repo does (section 1 of the contract)

### New `Asset` fields (`tools/build_xsd.py`, regenerated `DataCatalog.xsd`)

Added at the end of `Asset`'s own field list (before the `seen()`/association fields), en-US + fr-FR
labels, matching the file's existing style:

- `readRecipe` — `osd:text`, `maxLength 8000`. JSON:
  `{"connector","operation","inputs":{...},"itemsPath"}`.
- `scanOrigin` — string enum `OFFICIAL` | `DEDUCED` (empty = legacy row = treated as `OFFICIAL`).
- `scanState` — string enum `CONFIRMED` | `TO_CONFIRM` | `LEFT_OUT` (empty = treated as `CONFIRMED`).
- `scanConfidence` — `int` (DEDUCED only).
- `scanRationale` — `osd:text`, `maxLength 2000` (DEDUCED only).
- `scanConfirmedBy` — string (EBX user id), `scanConfirmedAt` — `dateTime`.

### `Column` fields — reuse first, add only what's missing

The contract asks for a deduced scan's per-column sample stats (fill count, distinct count, one
example) to reuse an existing `Column` field where one already covers the same thing, and add a new
one only where none does:

- **distinct** → reused `Column.lastDistinctCount` (already exists, written today by real profiling
  runs). No new field.
- **filled count** → no equivalent (`lastNullRate` is a *rate* computed from a full/sampled profile
  run, not a raw filled-count out of a fixed 25-item deduced-scan sample — different measurement,
  different provenance). Added `Column.sampleFilled` (`int`).
- **example value** → no equivalent. Added `Column.sampleExample` (string, `maxLength 200`).

This is a judgment call, not a mechanical rule — see "Judgment calls" below.

### Connectors flows learn the three new rules (`CatalogFlows.java`)

`CatalogFlows.mapping/rules` for the `catalog` flow (`Catalog scan: <source>`, the one that writes
`Asset`) gained three new rules copying `readRecipe`/`scanOrigin`/`scanState` from the connector's
catalog document straight into the matching `Asset` fields (`ALWAYS` policy, same as `rowCount`/`url`).
A source's flow created **before** this change also gets the three rules via three new
`CatalogFlows.ensureRule(...)` calls (same pattern already used for the lot-20 `method`/`sampleSize`
rules), so a re-scan of an existing source starts filling them without recreating the flow — this is
what the contract calls "so a re-scan of an existing source fills them".

## Tests

- `python3 tools/test_schema_generation.py` checks that the checked-in XSD matches the generator, that there
  is no `xs:long` anywhere, and that every table's field list has its declared additions once, in order.

## Judgment calls

- The `sampleDistinct` vs. reuse-`lastDistinctCount` decision (see above): reusing `lastDistinctCount`
  means a deduced scan's distinct-value estimate and a later real profiling run's distinct count share
  one field, which could read as inconsistent provenance on the record form (no `method`/`sampleSize`-
  style marker distinguishing "this came from a 25-row deduced scan" for that one field, the way
  `ProfileSnapshot.method` does for real profiling). If this reads badly in the UI, the fix is adding
  `sampleDistinct` after all and leaving `lastDistinctCount` alone.
- No XSD `default` was set on `scanOrigin`/`scanState` (unlike most other enum fields in this model,
  which do set one) — the contract's "empty = treated as X" is a *reading* rule for code that consumes
  the field, not a schema default; setting a default would silently populate the field on every new
  record (including ones written by paths that have nothing to do with scanning), which seemed more
  surprising than leaving it blank.
