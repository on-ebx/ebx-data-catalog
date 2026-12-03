# Catalog enhancement boundaries

This addendum describes feature-build behavior and remaining acceptance limits as of 18 September 2026. This document does not supersede migration
and permission acceptance gates. Do not enable schema-dependent code against an older deployed schema. User procedures are in
the [User guide](USER-GUIDE.md).

## Versioned value dictionaries

After schema deployment, administrators can configure a Tag's `dictionaryConfig` in its Detection section. No business dictionaries have been seeded. Use an approved vocabulary; example syntax only:

```json
{"version":"v1","normalization":"TRIM_CASE_FOLD","values":["approved value"]}
```

Matching is exact over the entire value. `NONE` preserves whitespace and case; `TRIM` removes surrounding whitespace; `TRIM_CASE_FOLD` additionally uses locale-independent lowercase (not language-specific linguistic folding). Null and blank samples are excluded from the denominator. Duplicate normalized dictionary entries count once.

The existing detection threshold controls proposal eligibility. Evidence records matches/eligible samples, version, normalization and definition fingerprint, not raw sample values. The percentage is an observed match rate, not a probability of correctness. Name hints cannot raise it. When both dictionary and regex evidence qualify for the same tag, the dictionary proposal remains review-only with separate measured regex evidence. Dictionary proposals never auto-apply, even when the Tag has auto-apply enabled.

Review through Tag suggestions. Existing pending/rejected-suggestion handling remains; changing a dictionary version does not automatically reopen or approve previous decisions. Invalid dictionaries are skipped with a bounded classification summary, not silently interpreted as empty vocabularies.

Bounds: 100,000 configuration characters, 1,000 values, 256 characters per dictionary value, 10,000 input samples and 4,096 characters per sample. Unsupported properties, duplicate JSON keys and trailing JSON are rejected. Linguistic dictionaries and trained-model adapters are not delivered by this addition.

### Regex limits

Regex classification uses synchronous character-work limits, not a background timeout worker: at most 500 pattern characters, 4,096 characters per sample, 10,000 samples and two million character/length/subsequence accesses per rule. Conservative syntax checks reject unsupported repeated-group structures, inline flags and quoted blocks; existing seed patterns are regression-tested. A failed or exhausted rule yields no partial match-rate candidate. Sanitized summaries report skipped rules. These are input/work bounds, not a guaranteed wall-clock deadline. Review custom patterns before enabling them. Evidence no longer includes sample examples.

## Data preview and masking

*Updated for 1.7.0; the procedure is in section 4.2 of the [User guide](USER-GUIDE.md).*

The tab first shows what a preview would show (columns shown, columns masked and why) and reads rows only on request. There are
two cases:

- **A table of this EBX repository** is read by the catalog itself with the reader's own EBX permissions (dataspace, dataset,
  table, record, field). The tab and the read are open to every reader of the catalog (right CONSUME).
- **A table read at its source** (EBX through a connection, JDBC, Salesforce) is read by the Connectors module with the
  connection's account. It stays reserved to catalog administrators who are EBX administrators. It requires readable catalog
  metadata, an active source and scanned columns, and resolves that source's exact saved connection; there is no fallback to an
  unrelated connection.

A value is shown only when its column is classified PUBLIC or INTERNAL, carries no tag of the personal-data family, no tag whose
sensitivity is confidential or restricted, no tag the reader cannot read, and has no such tag waiting for a review. Non-sensitive
business tags do not force masking. Unclassified, confidential, restricted, personal-data and unknown values are masked on the
server, and a file, a picture or a group of fields is never shown. A table read at its source is masked as a whole when the table
itself is not classified PUBLIC or INTERNAL. Do not mark data PUBLIC merely to enable disclosure. **Hide values (screen sharing)**
adds a display mask, not an unmask permission. Limits: 20 rows (the first ones, no next page), 200 fields, 256 characters per
value, and 64 KiB of rows for a table read at its source. Nested EBX records read at a source are not promised to flatten into
catalog field paths. Preview does not persist samples or send them to a model; each read writes one line to the server log, without
any value.

The paragraph below concerns a table read at its source.

Source/table identity and disclosure eligibility are checked again after the read. Only fields eligible at both checks can expose scalar values. Unauthorized/unrecognized field names are omitted; protected/nested values are masked. Rows, fields, scalar lengths and serialized row payloads are bounded. These bounds do not establish a total provider-process memory limit or transactionally eliminate every concurrent configuration change.

Service-account source access is not proof of an end user's entitlement. Preview compares request-local snapshots of connector endpoint, authentication, properties and other configuration before/after reading, including changes under the same ID; snapshots and secrets are never returned or logged. This is not a transaction lock or durable configuration version history, and changes reverted between checks cannot be detected. There is no unmask action, source-policy enforcement or document-body preview in this pilot.

## SQL Server metadata

Extended properties retain literal values, SQL types and object/column IDs, with harvested schema/object context. Parameterized metadata SELECTs request read-only result sets. Usage is optional cumulative per-index DMV activity, not unique query counts, row counts, user entitlement or a 30-day metric. No visible counters are distinct from measured zero. Only known permission/authentication errors are labeled ACCESS_DENIED; other SQL-state-42 failures remain UNAVAILABLE rather than being guessed as permission denials. Limits do not claim a complete server inventory.

## Shared-drive observed metadata

### Existing XLSX ingestion safety (not content indexing)

The Connector XLSX codec supports one worksheet with the supported workbook relationship layout. It rejects multi-sheet/alternate layouts explicitly. It does not evaluate formulas or expose cached formula results: formula-bearing workbooks, macros, embedded objects and external relationships are rejected. This compatibility restriction is intentional; use a values-only supported worksheet for this pilot.

Limits include 16 MiB compressed and expanded content, 64 ZIP parts, 1,024 columns, 10,001 sheet rows, 100,000 shared strings, 32,767 characters per cell and XML depth 64. Invalid/duplicate cell references, headers and ZIP parts are rejected. Successful extraction reports worksheet and row provenance and explicit row truncation. This does not implement multi-sheet asset discovery, PDF/Word extraction, OCR, search or indexing.

SharePoint/OneDrive metadata discovery does not imply content extraction or full-text indexing. Preserve source-owned retention/sensitivity values and stable metadata definition IDs separately from curated classifications.

Missing SharePoint site identity reports UNAVAILABLE; OneDrive without site metadata reports NOT_REQUESTED. Successful portions of structural discovery are retained when later retrieval fails, with PARTIAL status. Truncated definitions are not cached as complete inventories. Malformed sensitivity assignments are errors, not evidence of unassignment. Existing observations must not be cleared because of denied, missing or partial retrieval.

## Policy registry and bulk governance controls

The local schema adds `/root/Policy`, keyed by exact `id` and `version`, with type, accountable owner, status, effective interval, description and authoritative reference. The perspective definition adds **Policies (catalog only)**. No organizational policies are seeded. Administrators must enter approved definitions; a new binding references an active, currently effective version:

```json
{"mode":"bindPolicies","table":"Tag","ids":["APPROVED_TAG"],"policies":[{"id":"POL-001","version":"v1"}]}
```

This is syntax, not an approved policy or tag. Registry references do not execute retention, source labels, deletion, grants or revocations. Legacy free-form bindings remain preserved and explicitly unresolved; no automatic conversion or replacement occurs. Retired/expired/missing versions and inactive tags do not imply effective policies. Same-type overlapping versions are conflicts with no automatic winner. The **Governance policies** tab of an asset, a column or a tag shows these associations to stewards (right STEWARD). Definitions may be edited, but changed definitions invalidate outstanding bulk approvals; this pilot is not immutable policy-version history.

Bulk governance offers standard controls for selected Assets/Columns (tagging/propagation) and LineageEdges (annotation), with a reason. Selected IDs remain server-owned. Advanced JSON remains available for policies, custom attributes and explicit transformation crossings. Any submitted-field edit requires another preview; the existing ten-minute expiry and backend-state checks still apply. Standard controls do not add tag removal or a general-user authorization model.

## Opt-in DOCX extraction

The Connector codec SPI accepts explicitly configured `format=docx`; filenames do not automatically enable harvesting. Extraction is read-only and emits main-body paragraph, heading and table-cell chunks with part/block/cell and UTF-16 text-offset provenance. It does not invent page numbers or relational file-content columns. Headers/footers are identified as omitted, and custom style inheritance is not resolved.

Limits: 8 MiB compressed/expanded package, 64 parts, 100,000 XML nodes, depth 64, 1 MiB extracted text, 4,096-character chunks and 10,000 output rows. External relationships, macros, embedded/revision/field content, nested tables, legacy/encrypted packages and unsafe XML/ZIP are rejected. This is not a worker-isolated parser, persistent index, OCR/PDF support, automatic source download or permission-aware search.

## Typed custom attributes

The local schema adds `/root/CustomAttributeDefinition`, exposed under Governance as **Custom attribute definitions**. Administrators define a namespaced key (for example `business.reviewCode`), owner, active flag, description, type (`STRING`, `BOOLEAN`, `INTEGER`, `DECIMAL`), optional JSON allowed-values array, applicable entities and sensitivity designation. This example is syntax only; no organizational definitions have been seeded. Supported entities in this slice are Asset, Column and LineageEdge, not Source/Job/Run.

New or changed attributes must reference an active applicable definition and match its literal JSON type and allowed values. No string-to-number coercion or value execution occurs. Bulk annotation merges explicitly named attributes and captures definitions in the approval preview; changed definitions require a new preview. Native attribute edits and definition management require administrator access. Unchanged legacy keys are preserved, not automatically legitimized or migrated. Definition changes do not retroactively cleanse existing records.

Sensitivity is a designation, **not per-key masking**. Existing governance history retains before/after values under its existing permissions. Do not store secrets or assume a sensitivity designation protects a value from readers of that history. No new value-view pane, searchable attribute index or general-user authorization is delivered here. Bounds include 100 attributes, 2,000-character serialized scalar values and 100 allowed values per definition.

## JSON, NDJSON and XML ingestion boundaries

Existing Connector text-file parsing now rejects duplicate JSON keys, multiple roots, ambiguous array envelopes, excessive depth and invalid UTF-8. NDJSON validates the tail even after its output row limit. XML disallows DTDs, external entities and XInclude, requires supported security settings and rejects local-name namespace collisions. Parse failures use generic errors rather than echoing source content. Row truncation is explicitly reported.

Limits include depth 64, 250,000 JSON tokens/XML nodes and 1 MiB scalar values, within the existing maximum 100 MiB text input cap (byte-based calls may specify a smaller limit). XML still materializes a DOM before its node-count check, with byte/depth limits in place. This is in-process parser hardening, not worker isolation, automatic document crawling, persisted indexing or full-text search. Previously tolerated ambiguous inputs may now fail intentionally.

## Acceptance before deployment

- Rehearse additive schema loading and rollback on a backed-up EBX repository.
- Verify persisted DICTIONARY suggestions and steward acceptance/rejection with synthetic data.
- Exercise live masked-preview metadata restrictions and concurrent source/classification changes using controlled data; inspect HTTP responses, not just rendered cells.
- Validate site/content-type/term origin and partial/denied metadata against approved tenant fixtures.
- Keep document indexing, general-user source entitlement and external policy enforcement disabled until their separate contracts and tests are complete.
