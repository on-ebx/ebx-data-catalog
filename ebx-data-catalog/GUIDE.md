# ON EBX Data Catalog — handover guide

*Module `ebx-data-catalog`, built 2026-09-12 on ON EBX 6.3. Written for someone who did not
take part in the build: what it does, how it is put together, how to run and extend it, and the
platform rules learned the hard way.*

---

## 1. What it is

A **data catalog** that lives inside ON EBX, built on two ideas:

1. **The catalog is EBX data.** Sources, assets (tables, views, dashboards…), columns, lineage,
   daily profiles, tags, glossary, data products and access requests are rows of a normal EBX
   dataset (`DataCatalog`), with EBX validation, permissions, history, workflows and Data Services
   REST on top of them for free.
2. **Everything that enters or leaves the catalog goes through [ebx-connectors](../ebx-connectors).**
   Inventory, profiling and value sampling are Connectors *flows* on the source's connector; alerts
   and access grants are Connectors *outbound mappings*. The catalog module holds the **domain
   logic** (what a type change means, what a drift is, who to warn, what "trust" is) and the
   **screens**; it never calls Connectors Java code.

What it is **not**: it does not parse SQL to derive lineage (it consumes OpenLineage events and
platform lineage views), it does not mask data inside Snowflake or Power BI (it is the source of
truth for the tags; enforcement is delegated), and it ships no browser extension.

### Functional scope, in one table

| Capability | How it works | Status |
|---|---|---|
| Inventory of tables, views, columns | Connectors flow `Catalog scan: <source>` → `catalog` operation of the JDBC connector | Done |
| Daily column profiling | Connectors flow `Catalog profile: <source>` → `profile` operation, one `ProfileSnapshot` per column per day | Done |
| Data drift detection | Trigger on `ProfileSnapshot`: compares with the last snapshots (null rate, rows, distinct, mean) | Done |
| Type-change impact analysis | Trigger on `Column`: previous type kept, downstream columns/assets and their owners listed from the lineage | Done |
| Alerts to Slack / Teams | `Alert` row → trigger launches workflow `CatalogAlertDispatch` → Connectors `chat-webhook` connector | Done |
| Column-level lineage | `POST /ebx-data-catalog/rest/v1/openlineage` (OpenLineage RunEvents from dbt, Airflow, Spark…), plus manual edges | Done |
| Automatic classification (GDPR, PCI…) | Connectors flow `Catalog sample: <source>` → `sample` operation → trigger on `ColumnSample` runs the tags' regexes and name hints (both are data of the Tag table) → `TagSuggestion`; values blanked | Done |
| Trust score | `osd:function` on `Asset.trustScore` and `DataProduct.trustScore` | Done |
| Glossary with synonyms | `GlossaryTerm` table, linked from columns; synonyms indexed in the marketplace search | Done |
| Data products | `DataProduct` table (owner, expert, SLA, member assets, trust) | Done |
| Marketplace | User service `DataMarketplace`: search, filters, sort, cards, "Request access" | Done |
| Record forms | `CatalogForm` on every table: hero, counters, themed panels, related-record tabs (Asset: Columns, Lineage, Requests, Alerts; Source: Assets, Flows; Column: Profile history, Lineage, Suggestions…) | Done |
| Explorers | `AssetExplorer` (inventory by source, health filters, cards or list), `SourceExplorer` (counters, scan state, flows, jump to assets) and `ProductExplorer` (data products: key figures, ports with Publish in place, health filters) in the perspective | Done |
| Access requests | `AccessRequest` row → workflow `CatalogAccessRequest` (approve/refuse) → `GRANT` run by Connectors → `GRANTED`; expiry → `CatalogAccessRevoke` | Done |
| Perspective | `DataMarketplace` (Marketplace / Catalog / Governance / Pipelines) | Done (per-profile permissions to set) |
| Copilot / RAG | The existing `data-access` MCP server reads the `DataCatalog` dataset | Nothing to build |
| Popularity (`queryCount30d`) | Connectors flow `Catalog usage: <source>` on Snowflake, Databricks and Power BI (§5.6, §5.7); plain JDBC has no query history | Done |
| LLM pass on ambiguous columns | `LlmTagging`: columns no pattern or name settled go to a Connectors `llm` connector (Claude, OpenAI, Gemini, Azure OpenAI, Mistral, Ollama), suggestions of origin `LLM` (§3.5) | Done |
| Snowflake / Databricks | `catalog`, `profile`, `sample`, `usage`, `lineage` operations (§5.6) | Done |
| Power BI | Scanner API: reports, dashboards, semantic models, DAX and Power Query lineage, refreshes (§5.7) | Done |
| Collibra | Glossary in, assets / columns / lineage out (§5.8) | Done |
| This EBX instance as a live source | `ebx` connector: tables and columns from the Data Services metamodel, row counts, samples, foreign keys as lineage (§3.1) | Done |
| Lineage of the Connectors flows | An `openlineage` sink connector in ebx-connectors describes every outbound run to the catalog: job, run, column edges (§3.1) | Done |
| Declared lineage of the Connectors flows | The same sink receives every mapping as soon as it is declared (OpenLineage job event → edges `DECLARED`, retired when the mapping goes) (§3.3) | Done |
| Tag review | Workflow `CatalogTagReview` per asset (steward, else owner, else administrators), bulk accept / reject service, rejections remembered, rejected tags taken back (§3.5) | Done |
| Freshness from the runs | `Asset.lastRefreshedAt` set by successful runs — OpenLineage `COMPLETE` events, completed Power BI refreshes (`JobTrigger`) — and carried to the data products (`Freshness`, §3.15) | Done |
| Re-profiling one table | *Columns* tab of an asset: when it was profiled, seen and refreshed, and **Re-profile this table** (Connectors run service with the run-time input `tables`, §3.15) | Done |

---

## 2. Architecture

```
  External systems              ebx-connectors (existing module)          ebx-data-catalog (this module)
  ────────────────              ────────────────────────────────          ──────────────────────────────
  Snowflake, Databricks,  ──►   JDBC connector ops:                 ──►   dataset DataCatalog
  PostgreSQL, H2, …             catalog / profile / sample                 (Source, Asset, Column, …)
                                (feed mappings write into                       ▲        │
  dbt, Airflow, Spark    ──────────────────────────────────────────────────────┘        │ triggers
  (OpenLineage RunEvents)      POST /ebx-data-catalog/rest/v1/openlineage                │ functions
                                                                                          │ user services
  Slack / Teams          ◄──   chat-webhook connector  ◄── workflow CatalogAlertDispatch ◄┘ workflow beans
  Database GRANT/REVOKE  ◄──   JDBC execute            ◄── workflow CatalogAccessRequest / CatalogAccessRevoke
```

**Why two modules.** Each EBX module is a Tomcat webapp with its own classloader: a class of
`ebx-data-catalog` cannot call `ConnectorService`. It does not need to. Connectors flows write into
*any* dataset, so the catalog is just a target; in the other direction the catalog reaches Connectors
through EBX itself — its **workflow bean** (`ConnectorScriptTaskBean`, declared by
`moduleName: ebx-connectors`), its **REST API** (`/ebx-connectors/rest/v1/...`) and its scheduled task.
The catalog even *creates* the Connectors mappings it needs, as data (rows of the `Connectors`
dataset), from `CatalogFlows`.

**Every Connectors structure in one class (audit D-18, wave 10).** Those tables are not a versioned contract of
ebx-connectors, so `ConnectorsContract` names every table and field the catalog reads or writes, grouped by feature
(`FLOWS`, `LANGUAGE_MODEL`, `PUBLICATION_REPORT`, `CONNECTOR_PROPERTIES`), and is the only class that may write a
Connectors path (`ConnectorsContractTest` checks the sources, and every field against `Connectors.xsd` when a checkout of
ebx-connectors sits next to this one or `EBX_CONNECTORS_XSD` names it). `ConnectorsContract.dataset(repository, feature)`
answers the dataset only when the feature's structures exist; `unavailable(repository, feature, locale)` says why not, for a
screen; `check` logs the state at startup; `/status` reports it. A new read of a Connectors field goes there first.
**The versioned contract (audit D-18, wave 11).** ebx-connectors now offers its sibling modules the contract
`ebx-connectors.sibling` (its `docs/CONTRACT.md`): the platform MBean `com.on.ebx.connectors:type=Contract`, JSON-RPC text
and the caller's `Session` as an `Object`, so no class is shared. `ConnectorsContractClient` is the catalog's only caller of
it: it reads `ContractName`/`ContractVersion` at each use (ebx-connectors may start later), accepts the same major version
and at least the minor.patch the catalog was written for (`1.0.0`), logs once per change of state (`observe`: INFO when
offered, WARN when absent or of another version), and turns the typed errors (`error.data.type`) into the catalog's
messages (`message(refusal, action, locale)`, bundle keys `connectors.contract.*`; an `ACCESS_DENIED` names the Connectors
right of the action: READ `ConnectorsViewer`, RUN `ConnectorsOperator`, MANAGE `ConnectorsDesigner`).
- **Language-model passes** (`LlmBridge`, `LlmTagging.Provider`): with `-Debx.catalog.llm.via=auto` (default) and the
  contract offered, a pass lists the connector with `llm.connectors` (the module's session) and asks the model with
  `llm.ask` (the asker's session: the person, or the module for the automatic pass): `maxTokens` = the larger of
  `ebx.catalog.llm.maxTokens` (4096) and the connector's `maxTokens` property, `json: true`, `timeoutMs` =
  `ebx.catalog.llm.timeoutMs` (120000). The catalog then reads and decrypts no key and opens no connection (the
  `Provider.secret` path is never reached; `ConnectorsContractClientTest` checks it); a cut answer (`truncated`) is an
  error. Without the contract (older ebx-connectors) `auto` falls back to the catalog's own client; `connectors` refuses
  with a message; `direct` keeps the own client.
- **Answer size and default connection (wave 12).** An ebx-connectors after contract 1.0.0 caps an `llm.ask` answer at
  the connection's own `maxTokens` (many connections keep 1024; every pass of the catalog needs 4096,
  `Provider.needed()`), lists that value in `llm.connectors` (`maxTokens`) and says `capped` / `maxTokensApplied` in the
  answer. `Provider.fromContract` refuses before any call when the listed value is below the need
  (`LlmBridge.roomProblem`, bundle key `llm.maxTokens.tooLow`: "raise maxTokens of connection X to at least 4096"), in the
  asker's language: the tag review shows it at the click (`LlmTagging.unavailable(repository, session)`), a pass reports it
  in its errors and the background task keeps them in its `message` (`CatalogJobs.reportedErrors`). It then asks the larger
  of the need and the connection's value, so a checked call is never capped. An answer `capped` and `truncated` reads the
  same way (`LlmBridge.cappedProblem`, `llm.maxTokens.capped`); `truncated` alone keeps the older message (batch size).
  Without these fields (contract 1.0.0) nothing is checked, as before. One need for every pass: the tag and glossary
  passes send 20 columns per call with a reason each, the semantic pass every column with a definition, and the usage
  draft (up to 10 questions and 4,000 characters of limits) could fit in about 2,000 tokens but reasoning models count
  their thinking in the same budget, so it was not lowered. **No connector chosen** in `TaggingSettings` (or
  `-Debx.catalog.llm.connector`) now means, through the contract, the default connection of ebx-connectors (field `default`
  of `llm.connectors`, its own setting), checked the same way and named in the reports; the automatic pass runs when
  `llmEnabled` is set. Without the contract an empty choice still turns the passes off.
- **Who needs which Connectors role.** The catalog calls the contract under the person's own session, never with a
  stored account: starting a language-model pass (tag review, semantic classification, glossary suggestions, usage
  draft, their REST routes) needs RUN (`ConnectorsOperator`); creating or editing the flows of a source (saving a source,
  the Flows tab) needs MANAGE (`ConnectorsDesigner`), which includes RUN. A refusal names the right and the role
  (`connectors.contract.refused.ACCESS_DENIED` with `connectors.contract.right.*`). The automatic pass and the flows the
  module declares at start run as the module (system user) and need nothing. OPERATIONS.md §4.1 has the table.
- **Flows** (`CatalogFlows`, `CollibraFlows`, `FlowSpec`): every flow is declared once (`FlowSpec`, `CatalogFlows.specs`,
  `alertSpecs`, `CollibraFlows.specs`) and, with `-Debx.catalog.flows.via=auto` (default) and the contract offered, sent by
  its label (the contract's key, unchanged: `Catalog scan: <source>`...) with `flows.get` then `flows.put`, under the
  session's Connectors rights. An absent flow is created; an existing one goes through `CatalogFlows.edit` (deactivation of
  an operation no longer offered, schema filter, D-07 lookups and key policies, `${param.tables}`, rules of later versions)
  and is put back with the same key only when that changed, so Connectors updates the same mapping and its id stays.
  Refusals are kept per source (`CatalogFlows.problem`) and shown in the source's Flows tab. `CatalogFlows.run` runs a flow
  through `flows.run` (no screen uses it yet: the Run buttons open Connectors' own screen and the sample workflow uses its
  script task, both already Connectors' code). Without the contract, `auto` writes the same declarations as rows (the
  older path, `FlowSpec.write`); `tables` forces that path. The operations a connector offers are still read from the value
  list of `Mapping/operation`, and the screens still read mapping rows (ids, targets) through `ConnectorsContract`.

**What went into Connectors** (small, generic, useful without a catalog): three `SEARCH` operations
on `JdbcConnector` — `catalog`, `profile`, `sample` — inherited by every JDBC-based type (`h2`,
`postgresql`, `mysql`, `oracle-database`, `sql-server`, `azure-sql`), and one fix: `POST
/ebx-connectors/rest/v1/sync/{mapping}` without `key`/`predicate` now runs an **import feed**.

---

## 3. Functional tour

### 3.1 Sources and scanning

A **Source** is a system the catalog inventories: id, platform, environment, the id of the
Connectors connector to use, an optional schema filter, an OpenLineage namespace, and the SQL
statements used to grant and revoke access. **Creating a Source creates its Connectors flows**
(`SourceTrigger` → `CatalogFlows.ensure`): `Catalog scan: <id>` (Asset + child flow for Column),
`Catalog profile: <id>`, `Catalog sample: <id>`, and, when `grantSql` is set, `Catalog access grant:
<id>` / `Catalog access revoke: <id>`. A flow is identified by its label and never recreated: you may
customise it in the Connectors designer. For a **BI source** (connector of type `powerbi`) there is no
profiling or sampling; instead `Catalog usage: <id>`, `Catalog lineage: <id>` and `Catalog jobs: <id>`
(refresh history → Job / Run) are created, and the schema filter selects workspaces (see §5.7).
For an **EBX source** (connector of type `ebx`, this instance included through its own Data
Services) the scan reads the tables and columns from the Data Services metamodels, the profile and
the sample the first records of each table, and `Catalog lineage: <id>` turns the **foreign keys of
the data models** into column edges (origin `PLATFORM`); there is no usage flow. The schema filter
lists dataspace keys (or `dataspace/dataset`). Assets are named `<dataspace>/<dataset><tablePath>`,
columns `Group/field` — the same keys `demo/seed_ebx.py` uses, so descriptions and glossary links
survive a scan.
For a **Kafka source** (connector of type `kafka`) the scan creates one asset of kind `TOPIC` per topic,
with fields **inferred from its latest messages** (ebx-connectors §3.9); the profile and the sample read
those messages, and the schema filter lists topics or patterns (`crm.*`). Give the Source the OpenLineage
namespace of the cluster (`kafka://host:port`) so that the topics Connectors publishes to (§3.3) resolve to
the scanned assets rather than to a source of their own.

**Which flows a source gets depends on its connector.** `CatalogFlows.ensure` reads the operations the
connector offers — through the value list of `Mapping/operation`, which EBX evaluates inside ebx-connectors,
so the catalog still never calls its Java code — and only creates the flows whose operation exists
(`catalog` for the scan, `profile`, `sample`, `usage`, `lineage`, `refreshes`, `execute` for access). When
that value list cannot be read, the operations declared for the connector's type (`CatalogFlows.DECLARED_OPERATIONS`:
the JDBC types, `snowflake`, `databricks`, `powerbi`, `ebx`, `kafka`, `salesforce`) are used, with a warning once an hour. A
source on a connector without `catalog` (a REST API, a queue) gets no flow, with a warning in the log. A flow
already there whose operation the connector does not offer (created before this check, or after a change of
connector) is **deactivated**, not deleted.

Conversely, the catalog **receives** what Connectors sends: declare a connector of type
`openlineage` on `/ebx-data-catalog/rest/v1/openlineage` (ebx-connectors § 3.7) and every outbound
run of the module — a publication of EBX data to a warehouse, a CRM, a topic — appears here as a job,
a run and column-level edges from the EBX table to the target object, without any mapping in the
catalog itself. The flow does not have to run first: ebx-connectors describes each mapping **as soon
as it is declared** (origin `DECLARED`, §3.3), so a publication to a Kafka topic designed this morning
already shows downstream of its EBX table.

Running the scan (see §5.4) creates or refreshes one **Asset** per table or view (kind, schema,
physical and qualified names, comment, row count, `firstSeen` / `lastSeen`) and one **Column** per
column (position, normalised type `STRING | INTEGER | DECIMAL | BOOLEAN | DATE | TIME | TIMESTAMP |
BINARY | JSON | OTHER`, native type, nullable, primary key, comment). Rows are found again by
`assetKey = source:qualifiedName` and `columnKey = assetKey.column`, so scans are idempotent.

### 3.2 Profiling and drift

The profile flow runs one aggregate `SELECT` per table and writes one **ProfileSnapshot** per column
and calendar day (rows, nulls, null rate, distinct, unique rate, min, max, mean, lengths). Re-running
the same day updates the day's snapshot.

**Full scan or sample.** A SQL source computes the figures itself on every row (`method` = `FULL_SCAN`). A
source without a query engine the catalog can use — an EBX instance, a Kafka topic — sends records instead,
and ON EBX computes the figures on the records read (`method` = `SAMPLE`, `sampleSize`): only the row count is
the source's own; null rate, distinct values, min / max, mean and lengths describe the sample, and distinct
values are a lower bound. The *Columns* tab then shows an **Estimated profile** banner (how many columns, how
many records read out of how many) and marks the null rate and distinct count with `≈`; for a topic it adds
that the fields themselves come from the messages read. A drift found on sampled figures says so in its reason
(`… (on a sample of 1000 records)`), since another sample can move them. Snapshots taken before the method was
recorded have none and show no banner until the next profile.

`ProfileSnapshotTrigger` compares each new snapshot with the previous ones of the column (the last
one, and the average of the last 7): a null-rate change ≥ 0.05 absolute *and* ≥ 3× relative, a row
count that drops below half or triples, a distinct count that changes 3×, a mean that shifts by 50 %
— thresholds are system properties `ebx.catalog.drift.{nullRateDelta,ratio,rowsDrop,rowsRise,meanShift}`.
The previous snapshots are read by primary key (column, day), one day at a time, over at most
`ebx.catalog.drift.historyDays` days (default 400; 0 reads the whole history with one request).
A drift sets `driftFlag`, `driftScore`, `driftReason` ("null rate 8.25% → 33.25%") on the snapshot,
copies the latest figures to the column (`lastProfiledAt`, `lastNullRate`, `lastDistinctCount`,
`driftFlag`, `driftReason`) and raises an **Alert** of kind `DRIFT`.

The profile does not run by itself: when it runs, how to run it again for one table, and how to schedule
it, see §3.15.

### 3.3 Lineage

**LineageEdge** is a directed link between two assets or two columns, with a transformation type
(`IDENTITY | TRANSFORMATION | AGGREGATION | JOIN | FILTER | UNKNOWN`), the expression when known
("NET_REVENUE = GROSS_PRICE - COALESCE(DISCOUNT, 0)"), the job and run that last confirmed it, an
origin (`OPENLINEAGE | PLATFORM | DBT | MANUAL | DECLARED`) and `firstSeen` / `lastSeen`.

Edges arrive through `POST /ebx-data-catalog/rest/v1/openlineage` (EBX Basic auth; `?dryRun=true`; for an
administrator or an account allowed to create records in the tables it writes, §5.4),
which accepts one OpenLineage `RunEvent` or an array of them — what `openlineage-dbt`, the Airflow
provider, Spark and Marquez-compatible emitters send. `OpenLineageImporter` upserts the **Job**
(namespace + name, orchestrator guessed from the producer, documentation and source-code facets),
the **Run** (job + runId; START sets `startedAt`, COMPLETE/FAIL/ABORT set `endedAt`), resolves each
input/output dataset to an asset (by `Source.lineageNamespace`, then by qualified name; unknown
datasets become assets of a source created for their namespace, unknown fields become columns) and
writes one column edge per `columnLineage.fields.<field>.inputFields[]` entry — or asset-level edges
when the facet is absent. A manual edge confirmed by an event becomes `OPENLINEAGE`; a manual edge
the events never mention stays.

**Columns known only from lineage.** A column the importer creates for a field it cannot find carries
the description "Discovered from OpenLineage events; not scanned yet." and no profile. On a table no scan
has described, it is all the catalog knows of that column and stays. On a table that has been scanned,
such a placeholder that no active edge uses any more — and that has no profile snapshot, tag suggestion,
sample or alert — is a phantom (for instance a field of a child table that an older declaration put on
its parent table): `ColumnPlaceholders` deletes it, with the inactive edges pointing at it, after every
declaration (the report counts `columnsPruned`) and once at startup. The *Columns* tab shows the
placeholders that remain with a **lineage only** chip and a plain sentence instead of that description.

**Declared lineage.** An OpenLineage `JobEvent` — an event without `run` and without `eventType`,
which ebx-connectors sends when a mapping is created, changed, deactivated or deleted — is
design-time lineage, and the importer takes it as the job's **whole current lineage**: the Job is
created or updated without touching its last run; its edges are written with origin `DECLARED` and
confidence 90 (an edge already `OPENLINEAGE` or `PLATFORM` keeps its origin: a declaration never
downgrades an observation), `lastSeen` is not moved and assets are not marked as seen; every active
edge of the job that the event no longer lists is deactivated (`active = false`: hidden from the
lineage views, kept for history). A job event without datasets retires the job, and does nothing
for a job the catalog never heard of. The first run of the flow turns its edges into `OPENLINEAGE`.
The report of `POST /openlineage` counts `declarations` and `edgesRetired`.

The catalog stores what the systems declare: a Power BI report that reads a CSV will not be in it.

**The Lineage tab at volume.** The asset record's Lineage tab (`AssetPanes.LineagePane`) is built
for hubs with hundreds of links. The map lists each side flat up to 8 assets; beyond, one
collapsible group per source (platform and label, largest first), most queried assets first, 8 per
group then "show more". A toolbar filters the whole tab in the browser: free text (asset, column,
owner, transformation, job), one chip per origin present, a job select (when the edges carry more
than one job) and the impact depth (1 to 4 hops); a counter says how many links match. The impact
list comes from a single `Lineage.downstream` walk from the asset and all its columns —
breadth-first, one XPath request per batch of 40 frontier keys, shortest hop count, stopped at 500
in the tab (the alerts walk without limit) — and is paged by 50. Edge tables are sorted by linked
asset; past 20 rows they are grouped one block per linked asset (collapsed past 50 rows, 25 blocks
per page), and at most 2,000 rows per direction are written, the rest being counted with a link to
the LineageEdge table. Constants at the top of the lineage section of `AssetPanes`; the script is
`src/main/resources/.../ui/lineage.js`, inlined once per render (ASCII only). Try it with
`demo/seed_lineage_volume.py` (hub `VOLUME.HUB_ORDERS`: 60 upstream assets over 4 sources, 80
downstream over 3, reports and spreadsheets at 2 and 3 hops; `--undo` removes it).

### 3.4 Alerts

An **Alert** (kind `TYPE_CHANGE | DRIFT | SCHEMA_CHANGE | ACCESS | SLA | OTHER`, severity `INFO |
WARNING | CRITICAL`, asset, column, outputPort, title, message, recipients, status) is created by the
triggers:

- `ColumnTrigger`, when a scan writes a different `dataType`: keeps `previousDataType` and
  `dataTypeChangedAt`, walks the lineage downstream of the column (then of the asset) up to 4 hops,
  and writes "Column SALES.ORDERS.GROSS_PRICE changed from DECIMAL to STRING. Downstream, may break:
  • FINANCE.REVENUE.NET_REVENUE (owner: finance-bi@…) • Revenue dashboard.Net revenue — indirect, 2
  hops"; recipients = owners, stewards and experts of the impacted assets; CRITICAL when something is
  downstream.
- `ProfileSnapshotTrigger` on a drift (§3.2).
- `PortSlaTask` on an SLA breach (`outputPort` set instead of `asset`/`column`) — §3.17.

An alert is keyed by its event: `alertKey` = `kind|subject|occurrence` (subject = the column, else the
asset, else the output port; occurrence = the profile day for a drift, the two types and the day for a
type change, the port's last publication for an SLA breach, the request, approver and route for an
access alert). Raising the same event again returns the alert already there (`CatalogAlerts.create`),
so a re-profile or a replayed scan the same day posts nothing twice.

The record form of an alert shows what its sentence says, as an **evidence band** written between
the counters and the panels (`AlertEvidencePane`, declared by `Layout.evidence`):

- a `DRIFT` alert shows, for each metric the stored `driftReason` names, the **same before → after
  pair as a type change** (`AlertEvidencePane.pair`, shared markup): the value of the profile before
  the drift and the value of the profile that raised the alert, each with its day. The metrics the
  reason does not name follow as one line of context (`Rows 1.2M → 1.2M · Distinct values 14795 →
  121`), and "on a sample of N records" is repeated whenever the profile was a `SAMPLE`. The profile
  read is the last drifting one dated on or before the alert, so an alert opened months later still
  shows the day it was about. When no profile of the column carries the drift at all — a seeded or
  imported alert, whose figures no `ProfileSnapshot` ever held — the pairs are read from the alert's
  **own title** (else its message) by `pairsFromText`, which splits every `<label> <before> → <after>`
  it finds (segments on `;`, and on `,` only inside a segment holding more than one arrow, so a
  decimal comma is safe); the band then says the figures come from the alert's text and shows no
  profile day. There is deliberately **no chart**: a column the catalog profiled three
  times has nothing to plot, and a reason that names no known metric draws no band at all.
- a `TYPE_CHANGE` alert shows the two types side by side plus whether the **type family** changed
  (text, number, boolean, date, binary, structured — a change of family is what breaks a downstream
  cast), the column being a primary key, and its business term. The pair comes from the alert's own
  title, which is historically true; the native type and that context are only shown while the
  column still carries this very change (both timestamps written by the same transaction),
  otherwise one sentence says the column has moved on since.
- both then list what the lineage carries **downstream** today (12 objects at most, each a link,
  with its hop count) — the message text keeps the list as it stood when the alert was raised.

Every alert then gets the **track of its own life cycle** — raised → dispatched → sent →
acknowledged — read from its own fields alone (`status`, `createdAt`, `sentAt`, `acknowledgedAt` /
`acknowledgedBy`, `workflowInstance`): the steps reached are green, the one being waited for amber
("waiting"), a `FAILED` status turns the sending step red, and a status the model does not know
claims no progress at all. For an `ACCESS` or `SLA` alert that track is the whole band: the `Alert`
row carries no link to the access request, and no kind-specific evidence band is drawn for `SLA`
either (the title and message already state the port, the age and what was done, §3.17).

Nothing is drawn rather than an empty frame when the matter is missing (no column linked, a single
profile, a title that does not parse), and no kind-specific band exists for `SCHEMA_CHANGE` (never
raised yet) or `OTHER`. The renderers take plain values, never a record, and are covered by
`AlertEvidencePaneTest`.

`AlertTrigger` launches the workflow **`CatalogAlertDispatch`** for every NEW alert (status →
`DISPATCHED`). Its single step is the Connectors script task running the outbound mapping
`Catalog alert: ChatWebhook` on the alert record: title → `title`, message → `text`, through the
`chat-webhook` connector (Slack or Teams incoming webhook, format auto-detected from the URL). The
answer mapping sets the alert to `SENT`. Point the `ChatWebhook` connector's `baseUrl` at your real
webhook; `-Debx.catalog.alertConnector` picks another connector, `-Debx.catalog.alertWorkflow`
another publication.

### 3.5 Classification (tags, sensitivity)

**Tag** rows carry a family (`PERSONAL_DATA | PAYMENT | CONFIDENTIAL | QUALITY | BUSINESS | OTHER`), a
sensitivity (`PUBLIC | INTERNAL | CONFIDENTIAL | RESTRICTED`), an optional **detection pattern**
(Java regex on sampled values), a threshold, an `autoApply` flag, and the **column-name rules**:
`nameHints`, `dataTypes`, `peopleOnly`. Every tag lives in one file,
`src/main/resources/com/on/ebx/catalog/catalog-config.json`: the module seeds the missing tags from it
at startup and `config/load_config.py` loads or exports the same file. 58 tags ship: the GDPR ones
(EMAIL, PHONE, NIR, PERSON_NAME, POSTAL_ADDRESS, DATE_OF_BIRTH, IP_ADDRESS, HEALTH, the article 9/10
special categories, identity documents, GENDER, NATIONALITY, GEOLOCATION, ONLINE_IDENTIFIER,
PERSON_IDENTIFIER, CHILD_DATA, PSEUDONYMISED, the PERSONAL_DATA umbrella), payment (IBAN, CARD_NUMBER,
BIC, BANK_ACCOUNT, CARD_SECURITY_CODE, CARD_EXPIRY), confidential (SALARY, SECRET,
UNPUBLISHED_FINANCIALS, COST_AND_MARGIN, CONTRACT_TERMS, TRADE_SECRET), business identifiers and data
nature (VAT_NUMBER, LEI, COMPANY_REGISTRATION, GTIN, UDI, MASTER_DATA, REFERENCE_DATA,
TRANSACTIONAL_DATA, KPI, EXTERNAL_DATA, OPEN_DATA), quality (GOLDEN_SOURCE, CERTIFIED, DEPRECATED,
KNOWN_ISSUE) and compliance (ANONYMISED, LEGAL_HOLD, REGULATORY_REPORTING).

**Name hints** match whole words of the column name's last segment (`FIRST_NAME`, `firstName` and
`first-name` all read "first name"): `bank account` = words in a row, `diagnos*` = a stem,
`=pan` = the whole name only, `-web` = never when the name has that word, `@line1` = a part that
counts only under a group matching another hint (`Address/Line1`). `dataTypes` limits the column
types (empty = any; an unknown type always passes); `peopleOnly` keeps a tag to tables that describe
people (the asset name, the group path, or a column of the same group with a confidential
personal-data tag not itself people-only, such as a first name or a passport number). A name ending
with a qualifier (`PhoneType`, `EmailOptIn`) only matches a hint ending with that word
(`card expiry`). Only language stays in `NameHints.java`: the qualifier words and the words that
mean people. Adding or tuning a tag never needs code or a restart. When the column-name rules
arrived (2026-09-15), the installer filled `nameHints` / `dataTypes` / `peopleOnly` of the existing
tags from the file, once, because no tag had any hint yet.

The sample flow reads up to `limit` rows per table (default 100), keeps the distinct non-empty values
of the **text columns only**, and writes one **ColumnSample** per column. `ColumnSampleTrigger` runs
`Tagging.classify`: every active pattern is matched against the values (a match rate at half the
threshold or above yields a suggestion, origin `REGEX`, confidence = rate); the column name is
matched against the name hints of the active tags (origin `NAME`, confidence 60, 50 when only the
group gave the meaning). Each candidate becomes a **TagSuggestion** with a masked evidence ("100% of 67
sampled values match the pattern; e.g. u***@e***.**m") — `PENDING` for a steward, or `APPLIED` at once
when the tag is `autoApply` and the rate reaches the threshold (EMAIL and IP_ADDRESS are). Then the
sampled **values are blanked**: the catalog never keeps raw data.

Applying a tag (automatically, or when a steward sets a suggestion to `ACCEPTED` —
`TagSuggestionTrigger`) adds it to `Column.tags`, adds the `PERSONAL_DATA` umbrella for that family,
raises `Column.sensitivity` to the tag's, and raises the asset's sensitivity to the highest of its
columns.

#### Deciding the suggestions (lot 14)

**Language-model pass (optional, off by default).** A column that neither a pattern nor its name
settled, and that has no tag yet, is queued for a large language model (`LlmTagging`). The columns of
one asset are sent together 5 s after the last one was sampled (`ebx.catalog.llm.debounceMs`), by
batches of 20 (`batchSize`), outside the sampling transaction; the model picks among the active tags
and answers in JSON with a confidence and a reason per tag. Answers under 50 (`minConfidence`) are
dropped; the others become suggestions of origin **`LLM`**, always `PENDING` (never applied
automatically), evidence "Language model OpenAI (gpt-4o-mini): <reason>" — so they open the tag review
below, and the rejection memory applies to them too.

- **Turning it on.** The model is an `llm` connector of ebx-connectors, read as data (the catalog never
  calls Connectors code): the seeded `Claude`, or a new one — for OpenAI `type = llm`,
  `baseUrl = https://api.openai.com`, `authType = BEARER`, the key entered in the connector record
  (EBX encrypts it; `env:VAR` and `file:/path` references work, `vault:` does not here; what they may read is
  limited by the JVM properties of §5.10), property
  `model` (`gpt-4o-mini` by default); for Azure OpenAI the resource URL, `API_KEY_HEADER` and
  `model` = deployment. ebx-connectors also seeds `OpenAI`, `Gemini` (Google, `x-goog-api-key`),
  `AzureOpenAI`, `Mistral` and `Ollama` (local, no key): the pass speaks each provider's own API
  (Gemini `generateContent`, Ollama `/api/chat`, Azure AI Foundry `/models/chat/completions`, the
  OpenAI format for the others) and asks for JSON natively on Google, Mistral and Ollama. Then open **Tagging settings** (table `TaggingSettings`, record `DEFAULT`,
  created at startup), tick **Language-model pass active?** and pick the connector in the list (the
  `llm` connectors of ebx-connectors): read at every pass, no restart. The same record sets the sample
  values sent, the values per column, the columns per call and the minimum confidence. Without the
  record, the system properties `-Debx.catalog.llm.connector` / `.values` / `.maxValues` /
  `.batchSize` / `.minConfidence` apply (and are carried into the record when it is first created).
  Reasoning models (o-series, gpt-5) refuse `max_tokens` and a temperature other than 1: set the
  connector properties `openai.maxTokensParam = max_completion_tokens` and `temperature = none`
  (omits it). The catalog asks for at least 4,096 output tokens (`ebx.catalog.llm.maxTokens`), more
  than the connector's single-record default: with an ebx-connectors that caps an answer at the connection's own
  `maxTokens` (after contract 1.0.0), set that property to at least 4096 on the connection, or the pass refuses before
  calling the model and says so. With no connector picked, the default connection of ebx-connectors is used (through its
  contract; without it the pass stays off). A person who asks the model needs the Connectors right RUN
  (`ConnectorsOperator`).
- **What leaves EBX.** The tag list (code, family, sensitivity, label, description), the table's
  qualified name, business name and description, and per column its name, type, business name,
  description and up to 5 distinct sampled values (**Values per column**), **masked** as in the evidence
  (**Sample values sent** = masked / none / raw). Check that with the data protection officer
  before pointing it at an external provider.
- **Trying it without re-sampling.** `GET /ebx-data-catalog/rest/v1/tagging/llm` shows the settings and
  whether the connector is usable (`ready`, `error`); `POST …/tagging/llm?asset=<asset key>` (`source:qualifiedName`, URL-encoded) runs the
  pass now on every untagged column of an asset that has no open suggestion yet, with the values of the
  column's last sample when they are still kept in memory (below), with the connector of Tagging settings even when the automatic pass is
  off, `&connector=OpenAI` to try another connector (right ADMINISTER, §3.18), `&dryRun=true` to see the
  proposals without writing. Background runs log one line per asset in `kernel.log`
  ("[data-catalog] language-model tagging of asset …").
- **Asking it from the review, and deciding each answer (lot 19).** The `TagReview` service shows an
  **Ask the language model** panel as soon as a connector is chosen in Tagging settings (and the Columns
  tab then always shows the review button). Only the asset's reviewer (their user, or a member of their
  role), the governance profile and administrators can use it: a call costs money and sends metadata out.
  - *Scope*: the untagged columns without an open suggestion, or all active columns — tagged columns go
    with their current tags, so the model can add to them.
  - *Values*: the sample row is blanked right after classification, but `Tagging.classify` keeps the
    reduced values (masked, capped, or none, as Tagging settings say) in memory for an hour
    (`-Debx.catalog.llm.recentValuesMinutes`, lost at restart). The panel says how many columns still have
    them. **Re-sample this table first** (ticked when some are missing) launches the workflow
    **`CatalogSample`** — the ebx-connectors script task on the source's `Catalog sample: S` flow with the
    run-time input `tables=<qualified name>` (`-Debx.catalog.sampleWorkflow` to use another publication) —,
    keeps the automatic pass off that asset for 10 minutes so the model is not called twice, and the page
    polls every 3 s until the run ends (3 minutes at most, then it asks with what is there).
  - *Preview*: nothing is written. Each row gives the column, the tag, the confidence, the model's reason,
    and where it stands: **new**, **new, weak** (under the minimum confidence — every answer is shown here),
    **already pending**, **already on the column**, **rejected before at N %**.
  - *Decisions*, per row or with the setters (*Accept new and pending 80 % and more*, *Send new ones to
    review*, *Ignore all*), plus a comment, saved in one transaction by `TagReviews.decideProposals`:
    **Accept** decides the pending suggestion if there is one, otherwise creates an `ACCEPTED` suggestion
    of origin `LLM` and applies the tag; **To review** creates a `PENDING` one (the review workflow opens as
    usual); **Reject** decides the pending one or stores a `REJECTED` one, so the rejection memory keeps the
    model from proposing it again; **Ignore** writes nothing. `decidedBy`, `decidedAt` and `onBehalfOf` are
    recorded; the evidence says "(asked on demand by <user>)". A tag already on the column is taken back in
    the *Tags in place* section, not here.
  - Deploying: `tools/workflows/CatalogSample.json` imported and published under
    `CatalogSample` (no restart needed for that part: the bean belongs to ebx-connectors).

A suggestion waits (`PENDING`) when the tag is not `autoApply`, when only the column name matched
(confidence 60), or when the match rate sits between half the threshold and the threshold. Deciding:

- **The review opens by itself.** The first `PENDING` suggestion on an asset's columns launches the
  workflow **`CatalogTagReview`** (`TagReviews.ensureReview`, from `TagSuggestionTrigger`) unless a
  review of that asset is already running (`Asset.tagReviewInstance` / `tagReviewOpenedAt`). Its task
  is **allocated to the asset's steward, else its owner, when that is an EBX user** (the
  administrators can reallocate it), otherwise **offered to the administrators**
  (`TagReviewUserTask`, parameter `fallbackProfile`). The task opens the asset record.
- **Bulk decision.** The Columns tab of the asset shows how many suggestions wait and a **Review tag
  suggestions** button (also a toolbar action on the asset): the `TagReview` service lists what waits,
  the tags in place (accepted or applied automatically) and the rejected ones, with the column, the
  tag and its sensitivity, where it was detected, the confidence and the masked evidence. Tick rows
  (**All pending**, **Pending 80 % and more**, or one by one), add a comment (stored in
  `decisionComment`), then **Accept selected** or **Reject selected** — one transaction.
- **What each decision does** (`TagSuggestionTrigger`): `ACCEPTED` applies the tag (tags, PERSONAL_DATA
  umbrella, sensitivity of the column and of the asset); `REJECTED` on a suggestion that was `ACCEPTED`
  or `APPLIED` **takes the tag back** (`Tagging.unapply`: the umbrella goes when no personal-data tag is
  left, a sensitivity that came from this tag falls back to the highest remaining one on the column
  and then on the asset; a sensitivity set higher by hand is kept); accepting a rejected suggestion
  applies it after all. `decidedBy` / `decidedAt` record who and when.
- **A rejection is remembered.** The next sample of the column does not propose the same tag again
  unless its confidence is at least **20 points** above the strongest rejection
  (`-Debx.catalog.tagging.resuggestDelta`); it then comes back `PENDING` (the rejected row itself is
  reopened: one suggestion per column and tag) with "Suggested again:
  rejected on … by … at N % confidence, now M %" in its evidence, and is never applied automatically.
- **Ending the review.** **Done** counts what is left: nothing left ends the review, otherwise the
  task comes back. **Later** ends the review at once; the next pending suggestion opens a new one.

- **What was already pending.** Only a new or reopened pending suggestion opens a review, so at repository
  startup (after 120 s, `-Debx.catalog.tagReview.startupDelaySeconds`; off with
  `-Debx.catalog.tagReview.openOnStartup=false`) `TagReviews.openAll` opens the review of every asset
  that has pending suggestions and none running, one transaction per asset; `POST
  /ebx-data-catalog/rest/v1/tagging/reviews` does the same on request (answer: `assetsWithPending`,
  `reviewsOpened`).

Deploying it: the model `tools/workflows/CatalogTagReview.json` is imported with the
workflow MCP tools and published under the name `CatalogTagReview` **after** the module restarted
(the bean `TagReviewBean` is declared in `module.xml`). `-Debx.catalog.tagReview=false` opens no
review; `-Debx.catalog.tagReviewWorkflow` picks another publication. The service opens at
`/ebx-ui/ui-node/data/B<dataspace>/<dataset>/root/Asset?predicate=./assetKey%3D'<asset key>'&service=TagReview&serviceMode=RECORD`
(predicate URL-encoded except its slash).

### 3.6 Trust score

`Asset.trustScore` is computed on read (`TrustScoreFunction`), 0–100:

| Block | Points |
|---|---|
| Documentation | description 10 · owner 10 · at least half of the columns described 10 |
| Freshness | seen by a scan within 2 days 15 · `lastRefreshedAt` within twice its declared frequency 10 — or 5 instead when no frequency is declared or no refresh is known, provided the asset was seen by a scan or refreshed within 2 days (where these dates come from: §3.15) |
| Quality | profiled within 7 days 10 · no column in drift 15 · status ACTIVE 5 |
| Governance | domain 5 · steward 5 · a sensitivity or a tag on a column 5 |

`DataProduct.trustScore` (`ProductTrustScoreFunction`) is the average of its assets, minus 10 without
a description and minus 10 without an owner.

Both are `osd:function`s, recomputed at every read — one column request per read of an asset's score.
Pages that list many assets or products never read the fields: the marketplace and the explorers compute
each score once from the columns they have already loaded (`TrustScoreFunction.score(asset, columns)`,
`ProductTrustScoreFunction.score(product, assetScores)`), the related lists of the record forms through
`TrustScores.forRows` (the columns of all the rows read by batches of 40 assets). Same rules, same figures
as the fields (§7).

### 3.7 Glossary, domains, data products

**Domain** groups assets and products (six seeded: Customer, Sales, Finance, HR, Product, Reference
data). **GlossaryTerm** holds one approved definition per business term with **synonyms** ("CA",
"chiffre d'affaires", "turnover" for *Net revenue*); columns point to a term. **DataProduct** is what
the marketplace sells: name, description, domain, owner, technical expert, member assets, refresh
frequency and SLA text, status (`DRAFT | PUBLISHED | DEPRECATED`), computed trust score.

The glossary can be fed from Collibra (`Catalog glossary: Collibra`, §5.8) and the catalog
published back to it as assets, columns and lineage relations.

**Terms carry tags, and are suggested like tags (2026-09-30).** A term and a tag answer two
different questions: the term says *what the column is* (one per column: definition, synonyms,
owner, status), a tag says *what property the data has* (several per column: sensitivity, policies,
detection). They are linked, not merged:

- `GlossaryTerm.tags` lists the tags the term carries. Linking a column to the term gives it those
  tags through a `TagSuggestion` of origin `TERM`, status `APPLIED` (`GlossaryLinks`); unlinking it,
  or removing a tag from the term, takes them back unless another accepted suggestion or a hand-set
  tag keeps them. A pending suggestion of the same tag is accepted on the way; a rejected one becomes
  the term's (origin `TERM`, `APPLIED`), since a column holds one suggestion per tag.
- The five BUSINESS tags that are really concepts (VAT_NUMBER, GTIN, LEI, COMPANY_REGISTRATION, UDI)
  keep their detection (regex, name hints) and are now carried by a term each: the packaged
  `catalog-config.json` has a `GlossaryTerm` section (VAT_NUMBER, GTIN, LEI, REGISTRATION_NUMBER,
  UDI_DI) created when missing; an existing term of the same code that carries no tag gets the
  file's `tags` only. The other BUSINESS tags (master / reference / transactional data, KPI,
  external / open data) are classifications and stay tags.
- `TermSuggestion` holds the terms proposed for a column (`GlossaryMatching`): origin `NAME` when the
  column name (last segment) or business name *is* the label or a synonym, on whole words (65 label,
  60 synonym, 70 business name, 50 for the label - never a synonym - plus one key word: `CUSTOMER_ID`,
  `CURRENCY_CODE`; boolean columns are never proposed a term);
  origin `TAG` when the column carries (75) or has pending (55) a tag the term carries - a tag several
  terms carry (PERSON_NAME) only supports a name match, never proposes on its own; both at once = the stronger + 10, at most 90. Nothing is ever linked
  without a person: set the status to `ACCEPTED` (the column gets the term, its other pending
  suggestions become `SUPERSEDED`) or `REJECTED` (remembered; proposed again only when the confidence
  rises by `ebx.catalog.tagging.resuggestDelta`, like tags). DEPRECATED terms are never proposed.
- Review, two ways (`GlossaryReviews`). **In the tag review of the asset** (`TagReview`, workflow
  `CatalogTagReview`): a "Glossary terms" section next to the tags, decided with the same buttons; the
  review stays open while tags *or* terms are pending. Only the suggestions of a sampled column or of
  the language-model pass on an asset open that review. **In the glossary review** (`GlossaryReview`,
  perspective action "Glossary review", toolbar of the GlossaryTerm and TermSuggestion tables): every
  pending suggestion of the catalog, filtered by term, origin and minimum confidence, ticked and
  decided in bulk. The suggestions a term's creation or a catalog sweep produce go there only, so a new
  term never opens one task per asset. A column takes one term: ticking one unticks the others of the
  column, and accepting several keeps the strongest.
- When it runs: after each sampling (with the tags), when a term is created or its label, synonyms,
  tags or status change (over every column without a term), and on request with
  `POST /ebx-data-catalog/rest/v1/glossary/suggestions` (`asset` optional, `dryRun`; who may call it: §5.4). With
  `llm=true&asset=<asset key>` the language model of the tagging settings reads the table and the glossary
  and proposes at most one term per column (`GlossaryLlm`, origin `LLM`, minimum confidence of the
  settings, same data policy as the tag pass).
- `ProductField.glossaryTerm` is the meaning of a published column: copied from the source column
  at publication, kept in step with it while it is empty or equal to the previous term, never
  overwritten once a person chose another one (a computed or constant field has no source column).
  Fields published earlier are backfilled at startup.

**Usage guidance and data contracts (2026-10-01).** A data product carries its usage guidance:
`usageQuestions` (the business questions it answers), `usageLimitations` (scope, gaps, lag, what not to use
it for) and `usageStatus` (`DRAFT` until the owner checks it, then `APPROVED`). The product form shows it in
"How to use it", with a button asking the language model of the tagging settings for a first draft
(`POST /rest/v1/products/{code}/usage/draft`, metadata only, written as `DRAFT` only when both fields are empty).
Every output port has an **ODCS v3 data contract** built from the catalog at each call
(`GET /rest/v1/ports/{id}/contract`, YAML, `format=json` for JSON; MCP tool `get_contract`): servers, schema with
each field's type, key, business name, definition, glossary term, synonyms, classification and tags, SLA
(latency from `maxLagMinutes`, frequency), team, and the usage guidance as `description.usage` /
`description.limitations`. The contract fields of an existing contract version now take the meaning each
publication reports (business name, description; a glossary term only when the row has none).

**Glossary card and table views (#16).** The business glossary shows its terms as cards or as a table (View mode; the choice is kept per
user in the browser). Both read the terms with the reader's permissions and show the texts in English or French.

### 3.8 The marketplace

User service **`DataMarketplace`** (Actions menu of the Asset and DataProduct tables; a perspective
action; URL `…/root/Asset?service=DataMarketplace&serviceMode=TABLE_VIEW`). One HTML page:

- search box — client-side, over names, descriptions, owners, source, domain, tag labels, column
  names **and the glossary terms and synonyms of the columns** ("chiffre d'affaires" finds
  `FINANCE.REVENUE`, and the *Revenue KPIs* product through its member asset);
- kind chips (products, tables, views, dashboards, other) and domain chips; sort by trust,
  popularity (`queryCount30d`), name, recent activity;
- product cards first, then assets grouped by domain; each card: kind, trust badge (green ≥ 75, amber
  ≥ 50, red), name, qualified name, description, source, owner, refresh/SLA, column count,
  sensitivity chip, drift chip, reads chip, one chip per `ACTIVE` output port (a product card only,
  §3.17: `EBX` for the `NATIVE` one, else its target platform), up to four tag chips, **Open** (the
  record, in the same workspace and perspective) and **Request access**;
- "Request access" opens an in-page modal (requester, a port `<select>` on a product request —
  §3.17, default the `NATIVE` port — purpose, reason, duration) posted through the service's own
  hidden submit button: it creates the `AccessRequest`, whose trigger launches the approval workflow
  (§3.10), and shows "Access request #N sent to the data owner".

Built exactly like the Connectors catalog (`ConnectorCatalogUserService`): server-side HTML with
`data-*` attributes, client-side JS, links rewritten to `/ui/custom/<perspective>/…` when the service
runs inside a perspective (no Java API tells which one).

### 3.9 The record forms

`CatalogForm` is the `recordForm` of **every** table of the model (set for all of them by
`build_xsd.py`, `RECORD_FORM`); the layout is chosen from the table path (`CatalogForm.layoutFor`).
Each record shows:

- a **hero band**: table label and id, title (business name → qualified name, label, edge
  "from → to"…), key, enumeration chips (kind, status, sensitivity, platform, severity… coloured by
  value), trust score for assets and products, "Open in its tool" when a URL is set;
- a **counter strip** computed from the catalog: an asset shows columns, rows, reads, upstream /
  downstream edges, columns in drift, pending requests, open alerts; a source shows assets, schemas,
  columns, domains, flows; a column its profiles, null rate, distinct values, edges, pending
  suggestions; domains, products, jobs, tags and terms their own counts;
- the **native form rows** grouped in themed panels (identity, documentation, people, service level,
  health, technical, connection, access, scan, classification, profile, changes…) — validation,
  permissions and Save / Revert are EBX's; a field no panel names lands in a last "Other fields"
  panel, so a model change never hides anything;
- **read-only panels** for a record nothing acts on: an alert is raised by the catalog and dispatched
  by its workflow, so its four panels are read as text rather than through editors
  (`Layout.facts` / `Layout.prose`, `CatalogForm.textPanel`) — the title (255 characters) and the
  message (4000, line breaks kept) take the whole width, the rest reads as label / value pairs with
  links to the asset and the column, a field hidden from the user is not written at all, and one
  sentence says the form has nothing to save (`form.readOnly.<layout>`). A record being created is
  still typed in through the editors;
- an **evidence band** on an alert (§3.4): the figures before and after a drift or a type change in
  the same two-card block, the downstream objects of the lineage, and — for every kind — the track
  of the alert's own dispatch life cycle, written above the panels;
- **related-record tabs** (`RelatedPane`: a target table, an XPath with `{key}` or a Java matcher for
  multi-valued keys, the columns to show, a sort; values rendered through the schema with links to the
  linked records, a quick filter above long lists). Asset: Columns and Lineage (the lot 6b panes,
  now `AssetPanes`), Access requests, Alerts. Source: Assets, Flows (`SourcePanes`: the ebx-connectors
  mappings of the source read from the Connectors dataset as data, with Edit and Run links). Column:
  Profile history (sparkline of the last 30 profiles + table), Lineage edges, Suggestions, Alerts,
  Samples. Domain: Assets, Products, Terms. Tag: Tagged columns, Tagged assets, Suggestions. Glossary
  term: Linked columns. Job: Runs, Edges. Run: Edges. Data product: Member assets, Requests, Output
  ports (§3.17). Output port: Contract fields.

Opened from an explorer (§3.13), the form comes back to the explorer page instead of the native
table view (`FormHtml.contextualReturn`, the sessionStorage handoff of the Connectors catalog, keyed by the EBX user, OPERATIONS.md §4.3):
the card, or the "New data product" button, writes `{id, url}` under `ftdcOrigin:<user>`, and the form
(or the data product wizard, which hands it on to whichever form it opens) reads it back.

- **Close** goes straight back to that page.
- **Save and close** would land on the native table, whatever the form was opened from. It is
  intercepted (`button[value=submitRecordFormAndClose]`, its value is stable) and turned into a
  plain **Save** (`button[value=submitRecordForm]`) with `closeAfterSave` flagged in the stored
  origin; when the form comes back from that save, it goes back to the explorer. When EBX shows an
  error instead (a mandatory field, a blocking constraint — the form then carries
  `.ebx_WorkspaceFormHeaderValidationMessages .ebx_Error` or `.ebx_FieldInError`), or the creation
  form is still open, the flag is cleared and the user stays on the form to fix it, Close still
  armed. A record carrying validation errors that do *not* block the save therefore stays on the
  form too.
- A creation form's origin is `<table path>|new`; the record accepts it after its first save, so a
  product created from the explorer still comes back to it.

Remove the `recordForm` line of a table in the XSD to get the generated form back.

### 3.10 Access requests

An **AccessRequest** (requester, account to grant, asset or product, optionally an output port —
§3.17 — purpose, reason, duration, status) can be created from the marketplace, the record form or
Data Services. `AccessRequestTrigger` defaults `requestedAt`, derives `dbUser` from the requester
(`marie.martin@corp.example` → `MARIE_MARTIN`) and launches **`CatalogAccessRequest`**:

0. *Route the request* (`AccessRouteBean`, lot 17): finds the approver — the data owner of the asset,
   else of the data product, else of the domain — and records `approver` and `approvalRoute` (§3.14);
1. user task *Review the access request* on the record (buttons **Approve** / **Refuse**, comment
   required on refusal), allocated to the owner's EBX user, offered to the owner's EBX role, or offered
   to the governance profile on the owner's behalf (`AccessApprovalUserTask`) — or, when approval links
   are on and the owner has no EBX access, a waiting step answered through the link (§3.14);
2. approval → `AccessRequestStatusBean` marks `APPROVED` (decided by the reviewer, comment copied)
   and resolves the grant mapping of the request's source (`AccessRequests.source`: the output
   port's own `targetSource` when one is named, else the asset's source, §3.17) → Connectors script
   task runs `Catalog access grant: <source>` = the source's `grantSql` (`GRANT SELECT ON ${asset}
   TO ${user}`) through the JDBC `execute` operation → `GRANTED` with `grantedAt` and
   `revokeAt = now + duration`, or
   `FAILED` with the connector report as comment;
3. refusal → `REJECTED`.

Two rules protect that statement, which runs with the connector's own rights. **The account** (`dbUser`)
is written as is into it, so it can only hold letters, digits, `_` and `$` (`AccessRequests.DB_USER_PATTERN`):
the model carries the pattern, `AccessRequestTrigger` refuses anything else on every write, and the workflow
stops before the grant on a row that predates the rule. An e-mail or a quoted principal is therefore not
an account; the qualified name of the asset is still spliced unquoted, and quoting both identifiers for the
target platform remains to be done in the `execute` operation of ebx-connectors. **The requester** is the
signed-in user: the marketplace form shows it read-only, and the trigger refuses a request filed for
someone else — except by an administrator (or a workflow, an import), in which case `requestedBy`
("Filed by") keeps who filed it.

**When the approval workflow cannot be launched** (its publication is missing or disabled), the request is
kept but becomes `NOT_ROUTED` ("Not routed"), with the cause in its decision comment; the marketplace tells
the requester that nobody has been asked yet instead of "sent to the data owner". Once the workflow is
published, set the status back to *Pending approval*: the trigger routes the request again. An alert whose
dispatch workflow cannot be launched stays `NEW` (shown as such on the home page), with the cause in `kernel.log`.

Expiry: register the scheduled task `com.on.ebx.catalog.ebx.scheduler.AccessRevocationTask`
(Administration → Task scheduler — creation is UI-only in EBX); for every `GRANTED` request past
`revokeAt` it launches **`CatalogAccessRevoke`** (the source's `revokeSql`) → `REVOKED`.
Each request is handled on its own: one that cannot be launched (its publication is missing) is listed in
the execution report and in `kernel.log`, and the others go through. A launch is stamped on the request
(`revocationLaunchedAt`); while the request stays `GRANTED` — its workflow still running, or failed — the
task launches it again only after its `retryMinutes` (default 1440, one day; never under 5), not at every
run. A request still `GRANTED` long after its stamp is an access that was not closed: look at its workflow.

### 3.11 The perspective

`DataMarketplace`, created with the `ebx-perspective-admin` module, seven sections:

| Section | Items |
| --- | --- |
| **Workflow** | to-do list, launch a workflow, ongoing workflows, completed workflows (`@workflow`, `workflowView` = `inbox` / `launcher` / `monitoringWorkItems` / `completedWorkflows`) |
| **Marketplace** | the marketplace action, data products, glossary terms |
| **Catalog** | sources and assets (the explorers of §3.13), domains; then the native asset table, columns, lineage edges, the native source table |
| **Quality and observability** | alerts, profile snapshots, column samples |
| **Governance** | access requests, tag suggestions, tags, people |
| **Pipelines** | jobs, runs; then the ebx-connectors connector catalog, mappings and synchronisation log (dataspace and dataset `Connectors`) |
| **Settings** | governance settings, tagging settings, process workflows |

Every item has its own 16×16 SVG in `www/common/images/catalog/` (flat shapes, two or three tones of
the same palette). Per-profile permissions are set from Administration → DataMarketplace → Actions →
Permissions (EBX has no API for that).

The perspective is not deployed with the module (it is a child dataset of `ebx-manager`): it lives
as a file, `tools/perspective/DataMarketplace.json`, in the input format of `perspective_create`.
`tools/perspective/perspective.py` installs it (step 11 of `install_demo.sh`):

- perspective absent → created whole and activated through ebx-perspective-admin's MCP endpoint (the
  module must be deployed: creating the dataset has no REST API);
- perspective present → completed: sections matched on their en-US label, actions on service key and
  parameters, only the missing items added after their previous sibling; nothing deleted, moved or
  relabelled, so items added by hand stay. `--dry-run` lists what would be added;
- `--export [file]` rewrites the definition from the live menu (tables with EBX's own label become the
  `{dataspace, dataset, xpath}` shorthand).

A reorganisation (items moved to another section, relabelled or removed) is not replayed on an
existing perspective: the script only adds, so the old items stay next to the new sections. Apply it
with `perspective_move_item` / `perspective_delete_item`, then check with `--export` to a scratch file
that the live menu equals the file. Trap: `perspective_update_item` given only `iconUrl` on a generic
action wipes its service key and parameters (the action falls back to `@default`) — always pass
`serviceKey`, `labelEn` and `parameters` along with the icon.

### 3.12 Copilot

Nothing to build: the `data-access` MCP server (`/ebx-assistant/mcp/v1/data-access`) already
exposes `describe_table` and `execute_query` on any dataset. Pointed at `DataCatalog`, an assistant
reads assets, columns, glossary definitions and lineage — a clean, governed context for "write me the
SQL for…" or an enterprise RAG.

---

### 3.13 The explorers (assets, sources)

Two user services built like the marketplace (`CatalogExplorerUserService`, one class, two
declarations registered by `CatalogSchemaExtensions`, both perspective actions):

- **Asset explorer** (`AssetExplorer`, perspective item "Assets"): the whole inventory, every
  status, grouped by source (platform badge, environment, description, count); search over names,
  descriptions, owners, schemas, tags and column names; filter chips with counts for source, kind,
  domain, sensitivity, status and health (in drift, unclassified, missing description or owner, not
  profiled, without domain); sort by name, trust, columns, rows, last seen, popularity; cards or a
  compact list (remembered in localStorage, per user). Each card: kind, trust, name, qualified name, description,
  schema / columns / rows / owner / domain / last seen, chips, **Open** and **Source**.
- **Source explorer** (`SourceExplorer`, item "Sources"): one card per source with platform and
  environment badges, active state, counters (assets, columns, schemas, columns in drift), connector,
  owner, last scan (status + date), domains covered, lineage namespace, flow count, kind breakdown;
  filters by platform, environment, state and scan status; **Open**, **Browse N assets** (opens the
  asset explorer with the source filter pre-selected — the filter travels in `sessionStorage`
  `ftcxFilter`, the target is the perspective action of the asset explorer found by walking
  `Perspective.getSectionItems()`, else the service on the native table view) and **Scan now** (the
  ebx-connectors `ConnectorSync` service on the scan mapping, when the source has one).
- **Data product explorer** (`ProductExplorer`, item "Data products" of the Marketplace section, 2026-09-19):
  the page to manage data products, every status. Key figures on top (products, published, drafts, need
  attention, late publications, waiting requests) that filter the page on click, and **New data product**
  (the guided creation below). Cards grouped by domain: status, trust, code,
  description, counters (member assets, channels, late channels, waiting requests), owner, technical
  expert, refresh + SLA, last refresh, one line per output port (target platform or "EBX (native)",
  status, freshness, **Simulate** / **Publish** in place through `POST /rest/v1/ports/{id}/publish`,
  same script as the product form's Ports tab), tags; **Open**, **Browse N assets** (the asset explorer
  filtered on the product: new "Data product" facet there) and **N request(s) waiting** (AccessRequest
  table filtered on the product). Filters: favorites, status, domain, owner, channel; health pills (needs
  attention, publication late or never run, access requests waiting, not published outside EBX, without
  assets / owner / description / domain, trust below 50). "Needs attention" = late channel, waiting
  request, no member, no owner or trust below 50.
- **Data product wizard** (`ProductWizard`, on /root/DataProduct, 2026-09-20): what **New data product** opens, in
  place of EBX's creation form. Five steps in one page (`ProductWizardPage` + `product-wizard.js`), nothing saved
  before the last one:
  1. *Identity* — name, code (proposed from the name: `Company 360°` gives `COMPANY_360`, checked as the user types
     against the existing codes), domain, description, documentation URL. Only the name and the code are required.
  2. *Member assets* — the active assets with their source, kind and trust score; search, source filter, "domain of
     the product only", "selected only"; the basket shows the average trust of the selection.
  3. *Ownership and service* — data owner (the owner of the chosen domain is proposed), technical expert, refresh
     frequency, SLA, tags grouped by family.
  4. *Channels* — the NATIVE port is announced as soon as a selected asset lives in an EBX source; optionally one
     port **proposed** towards a platform (target source, schema, maximum lag).
  5. *Review and create* — summary, a checklist whose points lead back to their step, and the status: Draft, or
     Published when the product has a description, a data owner and at least one asset.

  **Create** posts the EBX form once: `ProductWizard.problems` replays every rule on the server (codes, lengths,
  keys that still exist — nothing the browser sends is trusted) and a refusal reopens the first step concerned with
  the entry kept. `ProductWizard.create` is one transaction: the product with the rights of the user, then, with
  full privileges, its NATIVE port (`OutputPorts.createNativePort`, otherwise only seeded at the next start) and the
  proposed port (`<CODE>.<PLATFORM>`, kind TABLE, status PROPOSED, access on request). The page shown next offers
  *Open the data product*, *Back to the explorer*, *Create another one*.

  **The standard form stays one click away** ("Use the standard form", top right). Nothing typed yet: EBX's
  `@creation` form opens, in the perspective, with the same `ftdcOrigin` as before, so its Close and Save and close
  come back to the explorer. Something typed: the user chooses between an empty standard form and *Create the draft
  and continue there* — the product is created as a draft from what was entered (name and a valid, unused code
  needed) and its record form opens at once. Cancel, and EBX's own Close, go back to where the wizard was opened
  from. The service is also an action of the table's toolbar and can be a perspective action. A
  `UserServiceRecordFormFactory` (`recordForm` under `osd:table`) would replace the creation form everywhere,
  table view included; it was not used because it replaces the record form too, which is `CatalogForm` (a `UIForm`).

The search row keeps the two most useful facets visible (source and kind for assets, platform and
environment for sources); the others fold behind **More filters**, whose badge counts the active folded filters
and which opens by itself when one is pre-selected. Each facet stays on one line and scrolls sideways.
Both pages link to each other and to the native table view ("Table view"), which opens in the **Advanced**
perspective: the native table is not one of the perspective's actions. Links are rewritten to
the current perspective client-side, as in the marketplace.

**Sources grouped by category (#16).** The source explorer groups the sources by category (data platforms and lakehouses, databases,
business applications, messaging and event streams, master data and governance, cloud and file storage, other sources), the category read through the
field layer like the rest of the card. Favourite groups stay pinned first, in their own order.

### 3.14 People and who decides (lot 17)

A catalog names people who may never log in to ON EBX (the finance director owning a Snowflake table),
yet some decisions must be taken and traced in EBX (granting an access, confirming a GDPR tag). So the
responsibilities point to **People** (`Person`), and each person may or may not carry an **EBX user or
role** (`ebxProfile`).

**Who answers** (`Stewardship`) — the first responsibility filled wins, whether or not that person has
EBX access:

| Decision | Order |
|---|---|
| Tag review | steward of the asset → owner of the asset → steward of the domain → owner of the domain |
| Access approval | owner of the asset → owner of the data product → owner of the domain |

**Where the task goes**:

| The person | Route (`approvalRoute`) | The work item |
|---|---|---|
| has an existing EBX user | `EBX_USER` | allocated to the user; the governance profile can reallocate it |
| has an EBX role with members | `EBX_ROLE` | offered to the role |
| has no usable EBX access (none, removed, empty role, inactive) | `ON_BEHALF` | offered to the governance profile, label "on behalf of …"; the owner of an access request is told by an alert to their e-mail |
| nobody is responsible | `NO_APPROVER` | offered to the governance profile |
| has no EBX access, approval links on, has an e-mail | `EXTERNAL_LINK` | no work item: the request waits for the owner's answer through a signed link |

When someone other than the responsible person decides (the governance profile, an administrator),
the decision records **`onBehalfOf`** = that person, on `TagSuggestion` and on `AccessRequest`
(`decidedBy` stays the real EBX user).

**Governance settings** (`GovernanceSettings`, record `DEFAULT`, perspective item under Governance):
the governance profile (default `Badministrator`), whether to notify people without EBX access, and the
approval links (off by default, validity in days, public base URL, signing secret generated at
installation). Without the record, the defaults apply.

**Approval links** — the waiting step `ExternalApprovalWaitTask` stores its resume id and an expiry on the
request and sends an alert, addressed to the owner's e-mail, that names the request. The link itself is
`<publicBaseUrl>/ebx-data-catalog/rest/v1/approvals/<token>`, where the token is
`base64url(requestId:expiry).base64url(HMAC-SHA256(secret, requestId|resumeId|approver|expiry))`. It is never
stored and never written into the alert or posted to the chat channel (audit D-11): it is rebuilt on demand, and a
member of the governance profile reads it with `GET /ebx-data-catalog/rest/v1/approvals/requests/<id>/link` to send
it to the owner. The page (anonymous `GET`) shows the request and never changes anything, so mail scanners that
prefetch links do no harm; the answer is a `POST`, and a refusal needs a comment. The link works once (the resume id
it is signed with is erased when the answer is taken), dies with its expiry, and is refused as soon as approval links
are switched off or the secret changes; any failure answers "not valid" without saying why.
While the request waits, a member of the governance profile answers for the owner with
`POST /ebx-data-catalog/rest/v1/approvals/requests/<id>/decision` `{"decision":"APPROVED","comment":"…"}`.
Alerts of kind `ACCESS` are hidden from everybody but administrators, the governance profile and the person they are
addressed to. **The link is a bearer secret**: the governance team sends it to the owner privately.

**Migration**: the code of a Person is the former free-text value, so no asset is rewritten.
`People.migrate` (startup) creates a Person for every value that has none — name derived from the
address, kind TEAM for a mailbox without a dot in its local part, EBX user matched by login or e-mail.
Set the EBX user or role of the people who should receive their tasks, then check the governance
settings. Data Services writers must create the Person before writing an owner (the foreign key is
blocking): `demo/seed_people.py`, `config/load_config.py` (table `Person` first).

### 3.15 Freshness, profiling and what runs when (lot 18)

**Nothing in the catalog runs on a clock of its own.** The module *reacts* to what arrives (triggers, the
OpenLineage endpoint) and *computes on read* (trust scores). *Pulling* from the sources — scan, profile,
sample, usage — happens only when a Connectors flow runs, and a flow runs only when someone or something
starts it: a click, a REST call, a workflow step or a task of the EBX task scheduler. A fresh installation
has no scheduled task at all, so without one the catalog describes the sources as they were at the last
manual run.

**What each date means, and who writes it**

| Date | Means | Written by | When |
|---|---|---|---|
| `Asset.firstSeen` / `lastSeen`, `Column.firstSeen` / `lastSeen` | the object **exists** in the source (structure) | the scan flow (`scannedAt` of the `catalog` operation) | each time the scan runs; a lineage run event no longer moves them (2026-10-17). A column that a complete scan of its asset no longer returns gets `Column.goneSince` and status `DELETED` (see REFERENCE.md, Gone columns) |
| `ProfileSnapshot.profiledAt` / `profileDate` | the column **statistics** were measured | the profile flow | each time the profile runs |
| `Column.lastProfiledAt`, `lastNullRate`, `lastDistinctCount`, `driftFlag` | the latest snapshot, copied onto the column | `ProfileSnapshotTrigger` | right after a snapshot is written |
| `Asset.lastRefreshedAt` | the **data** was reloaded at the source | `Freshness`: an OpenLineage `COMPLETE` event naming the asset as an output (`OpenLineageImporter`); a job whose last run turns `COMPLETE` (`JobTrigger`), for its `asset` — the Power BI semantic model or dataflow — and for the targets of its active lineage edges | as soon as the run is reported. A scan never changes it: seeing a table says nothing about its data. It can still be typed for a source that reports no runs |
| `DataProduct.lastRefreshedAt` | the latest refresh among the member assets | `Freshness`, each time a member asset moves forward | automatically |
| `Asset.trustScore`, `DataProduct.trustScore` | the score (§3.6) | `osd:function`, **recomputed at every read** | always current: there is nothing to relaunch; it goes down by itself as the dates above get old |

Dates only move forward: a replayed or late event never makes an asset look older. `START`, `FAIL` and
`ABORT` events and declared lineage (OpenLineage job events, §3.3) refresh nothing.

Where the runs come from, in practice: dbt, Airflow, Spark emitting OpenLineage; the **Connectors flows
themselves** once an `openlineage` sink connector is declared (every outbound run of a mapping is a
`COMPLETE` event on its target, §3.1); the Power BI jobs flow (refresh history, `Job.asset` filled from the
`assetKey` of each refresh). A plain JDBC table loaded by a tool that emits nothing keeps an empty
`lastRefreshedAt`; its trust score then counts "seen by a scan" instead (§3.6).

**The profile, concretely**

- One run of `Catalog profile: <source>` sends one aggregate `SELECT` per table and writes one
  `ProfileSnapshot` per column **per calendar day** (key `columnKey` + `profileDate`). Running it again the
  same day **overwrites** the day's snapshot, and the column follows. The next day adds a snapshot, and
  `ProfileSnapshotTrigger` measures drift against the previous snapshot and the 7-day average (§3.2).
  Once a day is therefore the natural rhythm: running more often only refreshes today's figures, and the
  drift baseline needs snapshots from earlier days.
- **Scope**: the whole source (its schema filter) by default. The `tables` input of the profile and sample
  flows is `${param.tables|default(*)}`: a run given the run-time input `tables=SCHEMA.TABLE[,SCHEMA.TABLE…]`
  reads only those tables (Connectors guide §5, *Run-time inputs of a feed*). Flows created before lot 18
  still say `tables=*`; `CatalogFlows.ensure` upgrades them at startup, and leaves alone a value an
  administrator customised. The qualified name is the asset's (`SALES.ORDERS` on a database,
  `Companies/Companies/root/Companies` on an EBX source).
- **BI sources** (Power BI) have no profile or sample flow — there is no SQL to run on a report; their
  freshness comes from the refresh history.
- The **sample** flow works the same way (one `ColumnSample` per column, values blanked once classified,
  §3.5) and accepts the same `tables` input.

**Running it again**

| For | How |
|---|---|
| one table, from the screen | asset record → *Columns* tab → **Re-profile this table…**. The bar above the columns says when the table was last profiled, last seen by a scan and last refreshed at the source. The button opens the Connectors run service on `/root/ProfileSnapshot` in its guided layout (Connectors guide §12.1): the profile flow of the source, the run-time input `tables=<qualified name>`, *Simulate only* unticked, maximum 499. Nothing runs until **Run**; a strip shows the run, a banner at the top gives the end time and the counts, *Details* lists one line per column, **Back** returns to the asset. One table of 58 columns on an EBX source takes a few seconds. When the source has no profile flow (BI, no connector) the bar says so and there is no button |
| a whole source, from the screen | source record → *Flows* tab → **Run** on the scan, profile or sample flow |
| from a script, a CI job, another scheduler | `POST /ebx-connectors/rest/v1/sync/<flow id>?max=10000`, plus `&inputs=tables%3DSALES.ORDERS` for one table; the answer echoes `inputs` and lists `inputsIgnored` |
| from a workflow | bean `ConnectorScriptTaskBean` (publication `ConnectorEnrichment`): `mappings=<flow id or label>`, `dataspace=DataCatalog`, `dataset=DataCatalog`, `tablePath=/root/ProfileSnapshot`, optionally `inputs=tables=…` |
| every day | a task of the EBX task scheduler, below |

**Scheduling.** Administration → Task scheduler, class `com.on.ebx.connect.ebx.scheduler.ConnectorScheduledTask`,
one task per flow (creating a task is UI-only in EBX; Data Services refuses the insert). The task finds the flow
from (`connector`, `operation`, `tablePath`):

| Task | `connector` | `operation` | `dataspace` / `dataset` | `tablePath` | Rhythm |
|---|---|---|---|---|---|
| Scan (tables and, as a sub-object, columns) | the source's connector | `catalog` | `DataCatalog` / `DataCatalog` | `/root/Asset` | daily, before the profile |
| Profile | same | `profile` | same | `/root/ProfileSnapshot` | daily, after the scan |
| Sample (classification) | same | `sample` | same | `/root/ColumnSample` | weekly, or after a scan that found new columns |
| Usage (Snowflake, Databricks, Power BI) | same | `usage` | same | `/root/Asset` | daily |
| Jobs (Power BI refreshes → freshness) | same | `refreshes` | same | `/root/Job` | hourly to daily |

Set **`maxRecords` to 10000** on each: it counts imported items — one per column for the profile and the
sample — so the default 100 stops a source after 100 columns. `inputs=tables=…` schedules a subset. Two
sources sharing one connector make the (connector, operation, table) triple ambiguous and the task refuses to
run: give each source its own connector row. The scan task runs its child flow `Catalog scan columns` with
it, as every feed runs its sub-objects (Connectors guide §9).

**Checking that it ran**: Connectors *Synchronisation log* (one line per flow run, origin `scheduler`,
`userService` or `REST <user>`); Governance › Profile snapshots sorted by *Profiled at*; the asset's
*Columns* bar; the answer of `POST /openlineage` counts `assetsRefreshed`. `Freshness` and `JobTrigger`
only log when something goes wrong (`[data-catalog] job N: last refresh of its assets not set: …` in
`kernel.log`); a failure there never blocks the import of the job.

### 3.16 Choosing the workflows (lot 23)

The catalog ships one workflow per process and runs it by default. A customer may run another publication
instead — a double approval, a ServiceNow ticket, a different review — for the whole catalog, one domain, one
source, or one domain on one source. **Governance › Process workflows** (`ProcessWorkflow`) holds the choice;
it is read at every launch, so a change needs no restart.

| Process (`process`) | Shipped publication | Launched by | Inputs passed | Must declare at least one of |
|---|---|---|---|---|
| `ACCESS_REQUEST` | `CatalogAccessRequest` | creation of a PENDING access request | `requestId`, `dataspace`, `dataset`, `xpath`, `requester`, `requestLabel` | `requestId`, `xpath` |
| `ACCESS_REVOKE` | `CatalogAccessRevoke` | `AccessRevocationTask`, per expired grant | `requestId`, `dataspace`, `dataset`, `xpath` | `requestId`, `xpath` |
| `TAG_REVIEW` | `CatalogTagReview` | first pending tag suggestion of an asset | `dataspace`, `dataset`, `assetId`, `xpath`, `assetLabel`, `reviewer` | `assetId`, `xpath` |
| `SAMPLE` | `CatalogSample` | **Ask the language model › Re-sample first** | `dataspace`, `dataset`, `tablePath`, `mappings`, `inputs` | `inputs` |
| `ALERT_DISPATCH` | `CatalogAlertDispatch` | creation of a NEW alert | `mappings`, `dataspace`, `dataset`, `xpath` | `xpath` |
| `PORT_PUBLISH` | `CatalogPortPublish` | the **Publish** / **Simulate** button of an output port (§3.17) | `portId`, `mappings`, `schema`, `product`, `contractVersion`, `dryRun`, `recreate`, `maxRecords` | `portId` |

**Which row wins** (`ProcessWorkflows.resolve`): among the active rows of the process whose scope matches the
subject, the most precise — domain and source, then domain, then source, then no scope; at equal precision a row of
yours wins over the shipped row, then the lowest id.
The subject's domain and source are those of the asset (an access request on a data product: its first member
asset, and the product's domain when that asset has none; an alert on a column: the column's asset). Without a
matching row: the system property of the process (`ebx.catalog.accessWorkflow`, `.tagReviewWorkflow`,
`.sampleWorkflow`, `.alertWorkflow`), else the shipped publication. For revocations the scheduled task's own
`publication`, when changed from `CatalogAccessRevoke`, comes before the catalog-wide row. Every launch failure is
logged with the chosen publication and where the choice came from (`… not routed (publication 'X', process
workflow row 4, domain FINANCE): …`).

**Checked on save** (`ProcessWorkflowTrigger`): the row's *Contract check* says whether the publication exists
and which of the passed inputs it declares. The catalog sets only the inputs a publication declares (EBX refuses
to launch with an undeclared one: "This variable 'requester' name is not declared…"), so an input not declared
is simply not received. An
**active** row is refused when the publication does not exist, when it declares none of the identifying inputs
(it could not know its subject), or when another active row of yours already covers the same process and scope (the shipped row does not count). An
inactive row is always accepted: prepare the choice, publish the workflow, then activate. The check is made on
save only; a model republished afterwards is re-checked at the next start, or when the row is saved again.

**Shipped rows** (`shipped = true`, lot 24). Each process has one catalog-wide row that belongs to the catalog: created at
startup (`ebx.catalog.seedConfig`, as soon as its publication is published) and refreshed at every start — its
publication is the system property of the process, else the shipped model, and its notes and contract check are
rewritten. These rows are **read-only** for everybody (access rule `ProcessWorkflowAccessRule`; the trigger also refuses
to modify or delete them) and always active. **To change a process, duplicate its shipped row**: the copy is an
ordinary row (`shipped` forced to false, notes replaced by a prompt to describe the change); choose its scope and its
publication. For the same scope a row of yours wins over the shipped row, so a copy left catalog-wide replaces the
shipped workflow wherever no more precise row applies. At each start the contract check of every other row is
refreshed too, so a model republished since shows.

**On screen**, the record of every row opens with *What this process does*: when the process is launched, what the
shipped workflow does, what a replacement must do, and how this row behaves (shipped and read-only, or yours). The
texts are the `process.<CODE>.when` / `.shipped` / `.replacement` keys of the module's bundles (English, French).

**What a replacement workflow must do.** The catalog only launches; the state of the catalog is kept by the
workflow. Reuse the shipped steps (library mode, `ebx-data-catalog@com.on.ebx.catalog.ebx.workflow.<Bean>`) or do
the same writes yourself:

| Process | Before it ends | Shipped building blocks |
|---|---|---|
| Access request | set `AccessRequest.status` to `APPROVED` then `GRANTED` / `FAILED`, or `REJECTED` — a request left `PENDING` never moves again | `AccessRouteBean` (approver, route), `AccessApprovalUserTask` (work item for the owner or the governance profile), `ExternalApprovalWaitTask` (signed link), `AccessRequestStatusBean` (status, decider, `grantMapping`), `ConnectorScriptTaskBean` of ebx-connectors (runs the GRANT) |
| Revocation | set `REVOKED` or `FAILED` | `AccessRequestStatusBean` (gives `revokeMapping`), `ConnectorScriptTaskBean` |
| Tag review | decide the suggestions (service `TagReview` or the record), then end the review: `TagReviewBean` with `close=true` clears `Asset.tagReviewInstance` | `TagReviewUserTask`, `TagReviewBean`, the `TagReview` user service (§3.5) |
| Sample | run the sample mapping on `inputs` (`tables=<qualified name>`) | `ConnectorScriptTaskBean` |
| Alert dispatch | send it; the answer mapping of the Connectors flow sets `SENT` | `ConnectorScriptTaskBean` |
| Output port publication | record the outcome on the port (`lastRunId`/`lastStatus`/`lastMessage`/`rowsPublished`, and on OK `lastPublishedAt`/`tables`/the contract snapshot) | `ProductPublishTaskBean` (ebx-connectors), `PortPublishedBean` |

A tag review that ends without `TagReviewBean` is not stuck: `TagReviews.reviewOpen` sees the instance ended and
the next pending suggestion opens a new review. An access request is: nothing but the workflow moves it.

**Permissions**: the triggers launch as the user who creates the request or the suggestion, the startup sweep as
the module's system session. Give the replacement model the same launch permissions as the shipped one, or the
launch fails (logged, request left `PENDING`).

**Example**: duplicate `CatalogAccessRequest` as `FinanceAccessRequest`, add a second approval step for the
finance controller, publish it, then duplicate the shipped `ACCESS_REQUEST` row with domain `FINANCE` and `FinanceAccessRequest`. The
shipped row keeps `CatalogAccessRequest` for every other domain.

### 3.17 Output ports and product publication (lot 25)

A consumer must never rebuild a product from its member tables (§8.1 has the full discussion that
led here). An **output port** is the whole product, published against a versioned **contract**, on
one channel: a Snowflake schema (v1) or a `NATIVE` read of EBX itself. `DataProduct.outputPorts`
lists a product's ports; `OutputPort.fields` is the contract those ports publish, one `ProductField`
row per exposed column.

- **A `NATIVE` port by default.** Every data product with at least one member asset whose source
  platform is `EBX` gets a port `<CODE>.EBX` (`OutputPorts.ensureNativePorts`, kind `NATIVE`, `ACTIVE`,
  `authoritative`, `accessMode OPEN`) if it does not already have one — created at every start,
  self-healing like the Connectors flows (`CatalogFlows.ensureAll`), never for a product with no EBX
  asset. It is never published (`OutputPorts.problem` refuses it: "EBX itself: there is nothing to
  publish"); it exists so the source of authority is always listed next to its copies.
- **Publishing a non-`NATIVE` port** runs the atomic, whole-product publication built on the
  ebx-connectors side (`ProductPublisher`, §2 of the product-publication spec): one or several root
  outbound mappings (`OutputPort.connectorsMappings`, free text — the two modules share no foreign
  key), the same cut-off, one commit. The **Publish** / **Simulate** buttons of the record forms
  (`OutputPortsPane`, the DataProduct "Output ports" tab and the OutputPort form's own evidence band)
  post to `POST /ebx-data-catalog/rest/v1/ports/{id}/publish?dryRun=true|false` and render the answer
  inline (same fetch pattern as the asset's data-preview pane, §3.13) rather than navigating away, so a
  business user never has to open the Connectors run screen. That endpoint (`CatalogResource`) checks
  `OutputPorts.problem` (a `NATIVE` port, or one missing its mapping or target schema, answers `409`)
  then calls `OutputPorts.launchPublication`, which launches the new catalog process **`PORT_PUBLISH`**
  through `ProcessWorkflows` (§3.16 — the same resolution and contract-check machinery as every other
  process; scope = the product's domain and the port's own `targetSource`), shipped publication
  **`CatalogPortPublish`** (`tools/workflows/CatalogPortPublish.json`, two `scriptTask` nodes):
  1. `ebx-connectors@com.on.ebx.connect.ebx.workflow.ProductPublishTaskBean` (library mode,
     `failOnError=false` so the second node always runs) — runs the actual publication and outputs
     `runId`, `status` (`OK|ERROR|DRY_RUN`), `message`, `rowCount`;
  2. `ebx-data-catalog@com.on.ebx.catalog.ebx.workflow.PortPublishedBean` (declared in this module's
     `module.xml`) — always writes `lastRunId`, `lastStatus`, `lastMessage` on the port; **only when
     `status` is `OK`** (`PortPublishedBean.countsCommit`, lot 26 — see the fix note below), also
     `rowsPublished`, `lastPublishedAt` (the publication's own cut-off, parsed `yyyy-MM-dd'T'HH:mm:ss`
     — never `LocalDateTime.toString()`) and `tables` (`TABLE=rows` pairs), and — read
     **as data**, never a live Java call across modules, from the Connectors dataset row
     `/root/Publication[runId]` field `report` (the JSON of the product-publication spec §4) — the
     port's `ProductField` rows, created **once** per (port, `contractVersion`): a later run of the
     same contract version does not rewrite the snapshot, a new contract version gets its own rows.
     `sourceColumn` is resolved best-effort (asset qualified name = the mapping's `ebxTable`, column
     name = the last path segment of the rule's `source`) when the catalog happens to have scanned
     that table and column; it is left empty otherwise, never a hard failure. On `ERROR` the port
     keeps its previous `lastPublishedAt`, `tables` and `rowsPublished`; a `DRY_RUN` never touches
     them either. **Fixed in lot 26** (2026-09-21): `rowsPublished` used to be
     written unconditionally, so a `DRY_RUN` simulation overwrote it with the simulated row count
     while `tables`/`lastPublishedAt` still described the previous real publication. The port's
     own `status` (`PROPOSED → ACTIVE → DEPRECATED → RETIRED`) is never touched by this bean:
     activation is a human decision, even after a successful first publication. **Audit D-19**: the
     publisher cuts each table at `maxRecords` rows (the port's field "Rows per table (cap)", else
     `-Debx.catalog.portMaxRecords`, else 10,000; 200,000 at most) and still reports `OK`; the bean reads
     `truncated` in the report (or "cut at" in the message when the report is unreadable) and records the
     run as `lastStatus = TRUNCATED` with a message saying the copy is partial. Its counters commit (the
     target does hold those rows). **Audit D-20**: the port also keeps `lastLaunchedBy/At` (who launched the
     last publication or simulation, `system` for the SLA task; written by `OutputPorts.launchPublication`
     before the launch) and `lastChangedBy/At` (who created it or changed what it publishes, stamped by
     `OutputPortTrigger`); a hand edit of these four fields is put back.
- **Freshness** (`OutputPorts.freshness`, the function behind `OutputPort.freshness`): `NOT_APPLICABLE`
  for a `NATIVE` port (EBX itself is always current); `NEVER_RUN` without a `lastPublishedAt`; `LATE`
  when `maxLagMinutes` is set and the age of the last publication exceeds it; else `ON_TIME`. Pure
  function taking the three plain values (kind, last-published date, lag) — no repository needed to
  test it, and no live Adaptation to compute it once the record is at hand.

#### SLA: measured, then enforced (lot 26, 2026-09-21)

  Freshness above is only *measured*: nothing republished a port on its own, and nothing told anyone
  when one breached its `maxLagMinutes`. `PortSlaTask` (Administration → Task
  scheduler, `com.on.ebx.catalog.ebx.scheduler.PortSlaTask`; not declared in `module.xml`, like
  `AccessRevocationTask` — an EBX scheduled task needs no declaration there) closes that gap: at each
  run, it reads every `OutputPort` and hands its plain values to the pure `PortSla.decide` (no EBX
  type in the decision itself — `PortSlaTest` exercises every branch without a repository).
  - **Two new port fields**: `OutputPort.autoPublish` (boolean, default off) opts a port into
    automatic republishing; `OutputPort.slaLaunchedAt`, written by the task only, is when it last
    launched a publication for this port — the retry gap below is measured from it.
  - **Three task properties**: `leadPercent` (default 10, clamped to 0-90) — a port becomes *due* for
    a proactive publish once its age reaches `maxLagMinutes * (100 - leadPercent) / 100`, before it is
    actually `LATE`; `retryMinutes` (default 60, never below 5) — the minimum gap between two
    automatic launches of the same port, so a publication that is slow or keeps failing does not
    trigger a launch storm; `dryRun` (default off) — when on, nothing is launched and no alert is
    created, only the execution report says what would have been done.
  - **The opt-in**: a port with `autoPublish` off is still swept and still alerted when late — it is
    simply never republished by the task. A `NATIVE` port, a non-`ACTIVE` port, or a port with no
    `maxLagMinutes` configured is not concerned at all (no publish, no alert).
  - **Severity**: `WARNING` normally, `CRITICAL` when the port cannot be published at all
    (`OutputPorts.problem` returns something) or its last run failed (`lastStatus` is neither `OK`,
    `DRY_RUN` nor empty) — including when the task's own launch attempt fails: a launch failure is
    caught, reported in the execution log, and escalates the alert to `CRITICAL`, but never stops the
    sweep of the other ports.
  - **One alert per breach**: an SLA alert (kind `SLA`, `outputPort` set instead of `asset`/`column`)
    is raised only when no `SLA` alert already exists for that port created since the breach
    started, that is at or after `lastPublishedAt + maxLagMinutes` (or, for a port never published,
    no `SLA` alert for it at all) — `PortSla.alreadyAlerted`; the alert key
    (`SLA|<port>|<last publication instant or NEVER>`) makes a second creation for the same breach return
    the existing alert. A later successful publication
    therefore re-arms the alert: the next breach gets a fresh one. The reference is the start of the
    breach and not `lastPublishedAt` itself: the task raises the alert right after launching a
    publication whose cut-off is that same second, and such an alert must not hide the next breach. Recipients are the data product's `owner` and `technicalExpert`
    (`People.contact`, comma-separated, deduplicated — the same pattern `Lineage.recipients` uses for
    an asset), and creating the alert still runs through `AlertTrigger`: it is not a silent write, and
    may post to Slack on a live instance (§3.4).
  - **Scheduling it**: registering an EBX scheduled task is no longer UI-only on 6.3 — the
    **Scheduler REST API** does it (OpenAPI at `/ebx-dataservices/rest/api/v1/scheduler/v1`). To run
    the sweep every 15 minutes:
    ```
    POST /ebx-dataservices/rest/scheduler/v1/tasks
    {"key": "CatalogPortSla", "classToInstantiate": "com.on.ebx.catalog.ebx.scheduler.PortSlaTask",
     "module": "ebx-data-catalog", "userReference": "administrator", "recover": false}

    POST /ebx-dataservices/rest/scheduler/v1/schedules
    {"taskKey": "CatalogPortSla", "expression": "0 0/15 * * * ?",
     "parameters": {"leadPercent": "10", "retryMinutes": "60", "dryRun": "false"}}
    ```
    then `POST /ebx-dataservices/rest/scheduler-operation/v1` to start the scheduler if it is on
    standby. `AccessRevocationTask`'s own registration (§3.10) is left as Administration → Task
    scheduler in this guide — either route works for any scheduled task, this is just where it is
    documented for the newest one.
- **Trust score**: `ProductTrustScoreFunction` docks 10 points when the product has an `ACTIVE`,
  non-`NATIVE` port that is `LATE` or `NEVER_RUN` — a published contract nobody can trust the freshness
  of. `OutputPorts.hasLatePort` checks one product on the spot (the `osd:function` path);
  `OutputPorts.lateByProduct` batches the same check for a page of products, the same way
  `TrustScores.assets` batches the asset scores (§3.6) — one XPath request per 40 products, not one per
  product.
- **Access requests on a port**: `AccessRequest.outputPort` (optional FK) names the channel; when set,
  `AccessRequests.source` resolves the port's own `targetSource` instead of the requested asset's or
  product's source — access is to the whole product on that channel, and the GRANT (§3.10) runs against
  the platform actually receiving it. The marketplace's request-access modal gets a port `<select>`
  (hidden `ftmkPort`) listing the product's `ACTIVE` ports (populated client-side from a
  `data-request-ports` JSON attribute on the "Request access" button; default the `NATIVE` one) and
  `createRequest` sets `AccessRequest.outputPort` from it.
- **Marketplace chips**: one chip per `ACTIVE` port on a product card — `EBX` for the `NATIVE` one,
  else the target platform's own schema label (`Source.platform`, read through the schema like a
  record-form enum chip, not a hand-kept message table) when a target source is set, else the port's
  `kind`.
- **Where the business meaning lands in Snowflake** (since 2026-10-04): the
  glossary is written only on the tables of a *published* product, in the port's `targetSchema` — never
  on the scanned source tables, which the catalog only reads. Each publication writes, after the commit
  and best effort (a refusal is a report warning): (1) a comment on each table (product description,
  product and contract version, "read-only copy") and on each column, meaning first — business name,
  glossary definition, `Also called: <synonyms>`, `Glossary term: <label> (<code>)`, then the EBX field;
  (2) table tags `EBX_PRODUCT`, `EBX_CONTRACT_VERSION`, `EBX_SOURCE_TABLE`, `EBX_OWNER`, `EBX_DOMAIN` and
  column tags `EBX_GLOSSARY_TERM`, `EBX_SENSITIVITY`, `EBX_CLASSIFICATION`; (3) a **semantic view**
  `EBX_<PRODUCT>_SEMANTIC` (what Cortex Analyst reads): one dimension per scalar business column with
  the glossary synonyms (`WITH SYNONYMS`) and the definition, the key columns as `PRIMARY KEY`, one
  `RECORD_COUNT` metric per table, no relationship between the tables yet; (4) the organizational
  listing when the connector enables it. In Snowsight: the table's *Columns* tab for comments,
  `TABLE(<DB>.INFORMATION_SCHEMA.TAG_REFERENCES_ALL_COLUMNS('<DB>.<SCHEMA>.<TABLE>', 'table'))` for tags,
  the schema's *Semantic views* (`SHOW SEMANTIC DIMENSIONS IN <view>`) for synonyms. A column carries a
  term only when its source column is linked to one (§3.7): an unlinked column publishes its label and
  technical origin only. Publish through the port (button or workflow): a direct `connectors_publish`
  carries no description, owner, domain or title, and does not update the port. Statement details in the
  Connectors GUIDE § 10.2.
- **What is out of scope (v1)**: incremental loads (`FULL` reload only — every publication replaces the
  target tables), Databricks and other platforms (Snowflake only), deletions by delta, per-port
  `GRANT` statements distinct from the source's own, a contract-versioning UI (a new `contractVersion`
  is typed by hand; nothing walks v1 consumers to v2), and candidate-port detection (a mapping that
  happens to cover a product's members does not propose itself as a port the way a tag suggestion
  does — every non-`NATIVE` port is created by hand). See §8.1 for the fuller list and the suggested
  order for closing them.

### 3.18 Who may use the catalog (audit D-09) — for administrators

Until you act, **only EBX administrators** can use the catalog: every other user finds no catalog screen in the menus,
an empty MCP tool list, and `403 Access denied` on the REST routes. Opening it is two steps, both in the EBX user interface.

**1. Give rights to roles that already exist.** Four rights, each including the previous:

- **CONSUME** — find and understand data: the marketplace and "Request access", the home page, the explorers, the
  business glossary, "My favorites", the lineage journey and lineage views, the MCP tools, the data contracts; since 1.7.0
  the data preview of a table of this EBX repository (read with the reader's own EBX permissions) and the Model tab of a
  source.
- **STEWARD** — govern it: the tag and glossary reviews, "Request glossary edit", asking the language model about one
  asset, the Governance policies tab, deciding an access request for an owner without EBX access.
- **OWN** — build data products: the product wizard, the usage-notes draft, Publish / Simulate on an output port.
- **ADMINISTER** — run the catalog: OpenLineage ingestion, opening the reviews of the whole catalog, bulk governance,
  the module status, the data preview of a table read at its source (EBX administrators only), the settings tables (Tagging settings, Governance settings, Policies, Custom
  attribute definitions), filing an access request for someone else.

Open the dataset `DataCatalog` > table **Access rights**, and add one row per role: pick the role in the list (the roles
of the directory, and Everyone) and its right. A user receives the widest right of their roles; a change applies within
a few seconds. Only an EBX administrator can edit this table. Shortcut: create the roles `CatalogConsumer`,
`CatalogSteward`, `CatalogOwner`, `CatalogAdmin` in the directory and put users in them; they hold their right without any
row. To give every user what they had before the role model, one row is enough: **Everyone → CONSUME**.

**2. Set the EBX permissions of the catalog.** A right opens a screen or a tool; what that screen then shows and lets the
user change is decided by EBX's permissions on the `DataCatalog` dataspace and dataset, exactly as for any EBX data.
Every screen, tab and tool reads with the user's own session, so a record or field you hide in the permissions is hidden
everywhere in the catalog. Typical settings per role are in OPERATIONS.md §4.1 (consumers: read, plus create on Access
requests; stewards: write on assets, columns, tags, glossary, suggestions; owners: write on data products and ports;
administrators: write everywhere).

**Who decides is unchanged.** A tag review or an access request still goes to the responsible person chosen by §3.14
(steward, owner, domain, else the governance profile). The tag review screen opens for that person even without a catalog
role. The governance profile needs STEWARD for the two REST routes that decide on an owner's behalf.

**When a user says "Access denied".** The message names the right and the role that has it by default; `kernel.log`
has a line `[data-catalog] access denied: user U, <screen, tool or route> (needs RIGHT)`. Each start logs how many rows
Access rights holds and which default roles exist.

### 3.19 Data quality (1.5.0)

**Rules.** A *rule template* is a business rule ("an IBAN has 2 letters, 2 digits and up to 30 letters or digits"), with a dimension
(the seven DAMA dimensions are seeded), a criticality, a target and an acceptable threshold. Linked to a glossary term or a classification
and approved, it puts a *rule* on every column that carries the term (Actions → Data quality → Apply to glossary terms). A rule can also be
added by hand or imported from the EBX data model (mandatory fields, keys, lengths, patterns, bounds, allowed
values: Actions → Data quality → Import rules from the EBX data model). A template written in plain words is read into a type and parameters
by Build the rule from its description. Saving a template re-aligns its rules but keeps the Enabled switch a steward set.

**How a rule is measured.** On a column of an EBX table of this instance (`ebx.catalog.dq.localNamespaces`) every record is checked in
place, **with the permissions of whoever runs it**: the dataspace, the dataset, the table and the field are checked first, and a rule
on data the runner may not read is refused to them without being recorded (the rule keeps its last recorded state). The rules of
one table share one read of it. Above `ebx.catalog.dq.maxRecords` the table is not read: the rule is estimated from the column's profile,
or, without a profile, measured on the first records and marked *Partial*. Any other column is estimated from its latest profile. A
condition (XPath) rule is created, changed and run only by a catalog administrator, because its condition can name any field. An empty table has no score (*Not
run*), and a rule that cannot run shows *Could not run* and makes the roll-up show it too. Rules run daily through `DQRunTask`, or now from
Actions → Data quality → Run quality rules.

**Where you see it.** The *Data quality* tab of a column, asset, term, product or domain: the score (weighted by criticality: low 1,
medium 2, high 3, critical 5), the latest score per dimension, the trend, the rules worst first with how they were really measured, open
tickets, and for an asset its volume and freshness and its pipeline gate. A rule's *Score* tab gives its runs, the failing records of the
latest run and a CSV of all of them. Failing records are listed only as far as the reader may open them; a value is shown only when the
reader may read the field and the column is classified Public or Internal, otherwise `[MASKED]`. Texts follow the reader's language
(English, French).

**What acts on its own, and is off until switched on** (Trust settings): *Open a ticket when a rule turns bad* (`dqAutoTickets`), *Raise
data quality alerts* (`dqAlerts`: a rule turning bad, and score changes for its followers), *Watch volume and freshness* (`obsEnabled`: the
daily task also reads every asset's row count and last update and raises anomalies; answer an anomaly *Expected* to widen the asset's band,
or *Real issue*). The failed-rows CSV folder works only under the root an administrator set (`ebx.catalog.dq.exceptionRoot`); files older
than `ebx.catalog.dq.exceptionDays` (7) are deleted by the next run.

**Pipeline gate.** `GET /ebx-data-catalog/rest/v1/gate?asset=<key>&job=<your-job>&strict=true` answers pass, warn or block from the asset's
gate mode (Off, Warn, Block), its quality, its anomalies and its urgent tickets; with `strict=true` a block answers 409, so a pipeline step
fails. A call is logged (and shown on the asset's Data quality tab) when its answer is new for that job, or older than
`ebx.catalog.gate.recordMinutes` (15); an identical answer inside that delay is given without writing anything.

**Pushes to platforms.** Actions → Catalog tools → Prepare a push to the platform turns the descriptions, glossary terms and
classification of a source's tables into SQL for the platform (comments, tags, and column access for the role named by
`ebx.catalog.push.role`; without it, comments only). A push is always created as a draft by its author; another steward approves or
rejects it, and editing its SQL sends it back to approval under the editor's name. **The catalog does not apply pushes**: that will come
through the Connectors module; until then a database administrator runs the approved SQL. Automation rules can prepare pushes when a
column is classified; the two examples are created, inactive, only with `-Debx.catalog.seedAutomationExamples=true`.

**Search.** The catalog search accepts words, quoted phrases, `field:value` filters (kind, domain, source, owner, steward, sensitivity,
tag, term, cde, certified, status, approval, dq, trust, rows, updated, seen, name, description, column, gate), comparisons (`dq<80`,
`rows>1000000`), `-` for NOT, and `upstream:` / `downstream:` / `lineage:`. `GET /rest/v1/search?q=&offset=&limit=` pages the results.

**Retention.** `DQRuleRun`, `DQScoreSnapshot`, `AssetVolumeSnapshot`, closed `DQIssue`, `PipelineGateCheck` and `AssetView` are purged by age
once an age is set (OPERATIONS.md section 6); the newest rows each chart reads are always kept.

## 4. Data model reference

Dataspace `DataCatalog` (child of the reference dataspace), dataset `DataCatalog`, model
`/WEB-INF/ebx/schemas/DataCatalog.xsd` — **generated** by `tools/build_xsd.py` (never edit the XSD by hand). Forty-four flat tables under `/root` (this list omits four
technical/governance-only tables — `Favorite`, `BackgroundTask`, `CustomAttributeDefinition`, `Policy` — kept out of the
functional tour):

| Table | PK | Written by | Key fields |
|---|---|---|---|
| `Person` | code | admin, startup migration | displayName, kind, email, organisation, ebxProfile (EBX user or role), active, notes — every owner, steward and technical expert field is a foreign key to it |
| `GovernanceSettings` | code (`DEFAULT`) | admin (seeded) | fallbackProfile, notifyExternal, externalApprovalLinks, linkValidityDays, publicBaseUrl, linkSecret (encrypted) |
| `ProcessWorkflow` | id | admin (one catalog-wide row per process seeded) | process, domain, source, publication (workflow publications of the instance), active, contractCheck (written on save), notes — §3.16 |
| `TaggingSettings` | code (`DEFAULT`) | admin (seeded) | llmEnabled, llmConnector, sampleValues, maxValues, batchSize, minConfidence |
| `Domain` | code | admin (6 seeded) | label, description, owner, steward, displayOrder |
| `Tag` | code | admin (58 seeded from the packaged `catalog-config.json`) | label, family, sensitivity, description, detectionPattern, detectionThreshold, nameHints, dataTypes, peopleOnly, autoApply, active |
| `GlossaryTerm` | code | stewards (5 seeded from `catalog-config.json`) | label, definition, synonyms[], domain, owner, status, relatedTerms[], tags[] — trigger `GlossaryTermTrigger` |
| `Source` | id | admin | label, platform, environment, connector, lineageNamespace, schemaFilter, grantSql, revokeSql, lastScan* |
| `Asset` | assetKey (`source:qualifiedName`) | scan flow, OpenLineage | source, kind, schemaName, physicalName, qualifiedName, businessName, description, domain, owner, steward, technicalExpert, refreshFrequency, slaDescription, lastRefreshedAt, rowCount, queryCount30d, trustScore (fn), sensitivity, tags[], status, url, firstSeen, lastSeen |
| `Column` | columnKey (`assetKey.name`) | scan flow, OpenLineage, triggers | asset, name, position, dataType, nativeType, previousDataType, dataTypeChangedAt, nullable, primaryKey, referencedTable, referencedColumn, businessName, description, glossaryTerm, sensitivity, tags[], lastProfiledAt, lastNullRate, lastDistinctCount, driftFlag, driftReason, status, goneSince, firstSeen, lastSeen |
| `Job` | id (auto) | OpenLineage, Power BI jobs flow | namespace, name, orchestrator, description, sourceCodeLocation, asset (the asset a run reloads, lot 18), owner, lastRunAt, lastRunStatus — trigger `JobTrigger` |
| `Run` | id (auto) | OpenLineage | job, externalRunId, startedAt, endedAt, status, producer, message |
| `LineageEdge` | edgeKey (`from>to`, column or asset keys) | OpenLineage, platform flows, manual | fromAsset, fromColumn, toAsset, toColumn, job, run, transformationType, transformation, origin, confidence, active, firstSeen, lastSeen |
| `ProfileSnapshot` | column + profileDate | profile flow | asset, columnKey, profiledAt, rowCount, nullCount, nullRate, distinctCount, uniqueRate, min/max/mean, stdDev, min/max/avgLength, driftFlag, driftScore, driftReason, runId |
| `ColumnSample` | id (auto) | sample flow (transient) | columnKey, column, asset, sampledAt, sampleSize, values (blanked), processed, summary |
| `TagSuggestion` | column + tag | classification | origin (… `TERM` = carried by the column's glossary term), confidence, evidence, status, suggestedAt, decidedBy, onBehalfOf, decidedAt, decisionComment |
| `TermSuggestion` | id (auto) | `GlossaryMatching`, `GlossaryLlm` | column, term, origin (`NAME`, `TAG`, `LLM`, `MANUAL`), confidence, evidence, status (`PENDING`, `ACCEPTED`, `REJECTED`, `SUPERSEDED`), suggestedAt, decidedBy, decidedAt, decisionComment — trigger `TermSuggestionTrigger`, §3.7 |
| `Alert` | alertKey (`kind\|subject\|occurrence`) | triggers | kind, severity, asset, column, outputPort (lot 26), title, message, recipients, status, createdAt, sentAt, acknowledgedBy/At, workflowInstance |
| `DataProduct` | code | owners | name, description, domain, owner, technicalExpert, assets[], refreshFrequency, slaDescription, lastRefreshedAt, trustScore (fn), tags[], status, url |
| `AccessRequest` | id (auto) | marketplace, users | requester, dbUser, asset, dataProduct, outputPort, purpose, reason, durationDays, requestedAt, status, decidedBy/At, decisionComment, approver, approvalRoute, onBehalfOf, externalLinkExpiresAt, externalResumeId, grantedAt, revokeAt, revokedAt, grantRunId, workflowInstance |
| `OutputPort` | id (auto) | admin, `OutputPorts.ensureNativePorts` (NATIVE), `PortPublishedBean`, `PortSlaTask` (slaLaunchedAt) | code, name, description, dataProduct, kind, contractVersion, targetSource, targetSchema, connectorsMappings, authoritative, format, schemaUrl, maxLagMinutes, maxRecords (D-19), autoPublish, slaLaunchedAt (lot 26), accessMode, status, lastRunId, lastPublishedAt, lastStatus (OK, DRY_RUN, ERROR, TRUNCATED), lastMessage, rowsPublished, tables, freshness (fn), lastLaunchedBy/At and lastChangedBy/At (D-20) — lot 25, §3.17 |
| `AccessRight` | profile | EBX administrator only | profile (a directory role, or Everyone), right (`CONSUME`, `STEWARD`, `OWN`, `ADMINISTER`), comment — audit D-09, §3.18 |
| `ProductField` | id (auto) | `PortPublishedBean`, once per (port, contractVersion) | outputPort, contractVersion, tableName, name, businessName, type, kind, key, sourcePath, sourceTable, sourceColumn, glossaryTerm (§3.7), description, position — lot 25, §3.17 |
| `TrustSettings` | code (`DEFAULT`) | admin (row created at start when missing) | trust-score weights (documentation, freshness, quality, governance), profile recency, freshness SLA, drift thresholds, trust bands; data quality switches dqAutoTickets, dqAlerts, dqTicketDueDays, dqNotifyChange, dqExceptionFolder; watch obsEnabled, obsMinHistory, obsSensitivity — all switches off until set |
| `AssetView` | id (auto) | asset form, once per session and asset | asset, viewedBy, viewedAt, sessionRef (off by default; purged by age, §3.19) |
| `AssetAuditLog` | id (auto) | `Asset` trigger, one row per changed field | asset, changedBy, changedAt, fieldPath, fieldLabel, previousValue, newValue, changeType |
| `DQRuleRun` | id (auto) | rule runs (`DQRunTask`, Run quality rules) | occurrence, asset, column, executedAt, method, recordsEvaluated, recordsFailed, score, scoreStatus, failedKeys, exceptionFile |
| `DQDimension` | code | seed (the seven DAMA dimensions), catalog administrators | label, description, position |
| `DQRuleTemplate` | code | stewards | name, dimension, ruleType, expression, minValue, maxValue, glossaryTerms, criticality, target, acceptable, frequency, status, owner |
| `DQRuleOccurrence` | id (auto) | stewards, Apply to glossary terms, Import rules from the EBX data model; scores by the runs | column, asset, template, dimension, ruleType, expression, criticality, target, acceptable, enabled, origin, score, previousScore, status, lastRunAt |
| `DQScoreSnapshot` | scope + scopeKey + day | rule runs (one score a day per column, asset, term, product, domain, scorecard) | score, status, ruleCount, dimensions |
| `DQIssue` | id (auto) | stewards, automation, *Open a ticket when a rule turns bad* | title, occurrence, asset, column, status, priority, assignee, dueDate, scoreAtOpen, latestScore, resolution |
| `DQScorecard` | code | stewards | name, owner, assets[], glossaryTerms[], rules[], dqScore, dqStatus |
| `AssetVolumeSnapshot` | asset + day | daily task when *Watch volume and freshness* is on | rowCount, lastUpdatedAt, origin, anomaly, baseline |
| `PipelineGateCheck` | id (auto) | `GET /rest/v1/gate` (a new answer, or one older than `ebx.catalog.gate.recordMinutes`) | asset, job, checkedAt, verdict, mode, score, reasons, caller |
| `MetadataPush` | id (auto) | Prepare a push to the platform, automation | title, source, asset, kinds, role, status (to approve, approved, rejected; applied and failed are not used yet), statements, sqlText, preparedBy, approvedBy — never applied by the catalog |
| `AutomationRule` | code | stewards (right STEWARD) | active, event, ifSensitivity, ifGlossaryTerms, ifDomain, ifMinCriticality, notify, openTicket, setGate, preparePush, fireCount, lastFiredAt, editedBy |
| `AutomationRun` | id (auto) | the catalog, each time a rule fires | rule, event, firedAt, asset, column, subject, actions, outcome |
| `SavedSearch` | id (auto) | users (search page) | name, query, owner, shared, createdAt |
| `DashboardWidget` | id (auto) | users (My dashboard) | owner, title, kind, search, breakdownBy, position, width |

Big counters are `xs:decimal` (EBX has no `xs:long`). Triggers, declared in the XSD: `Source`,
`Column`, `ProfileSnapshot`, `Alert`, `AccessRequest`, `TagSuggestion`, `ColumnSample`. Functions:
`Asset.trustScore`, `DataProduct.trustScore`, `OutputPort.freshness` (lot 25). Record form: `CatalogForm`
(`build_xsd.py` sets `RECORD_FORM` on every table, §3.9). Services registered by
`CatalogSchemaExtensions` (`osd:extensions`): `DataMarketplace`, `CatalogHome`, `AssetExplorer`, `SourceExplorer`, `ProductExplorer`, `ProductWizard`,
`BusinessGlossary`, `GlossaryEdit`, `TagReview`, `GlossaryReview`, `BulkGovernance`, `MyFavorites`, `About`; each declares the permission rule of
its catalog right (`CatalogRights`, §3.18).

---

## 5. Technical reference

### 5.1 Module layout

```
ebx-data-catalog/
  .project .classpath .settings/         Eclipse project (JRE 21, references /ebx-ps-fasttrack-server for the jars)
  build.sh                               javac --release 8 against ebx-ps-fasttrack-server/lib only (validation build)
  src/main/webapp/WEB-INF/ebx/module.xml module name + the AccessRequestStatusBean declaration
  src/main/webapp/WEB-INF/ebx/schemas/DataCatalog.xsd   generated
  src/main/webapp/WEB-INF/web.xml        no servlet since 1.4.2: CatalogModuleRegistration registers the REST API (registerRESTApplication)
  src/main/webapp/www/common/stylesheets/catalog/{marketplace,record-form,explorer}.css   static, served straight from docBase
  src/main/webapp/www/common/{radial,attribute}-lineage.html   the two lineage views opened in a frame; each declares a
                                         Content-Security-Policy (own script file only, this server only, no inline script or handler)
  src/main/webapp/www/common/jscripts/catalog/{radial,attribute}-lineage.js   their scripts; every catalog value is escaped or set as text
  src/main/resources/com/on/ebx/catalog/ebx/ui/Messages_{en,fr}.properties     ASCII with \uXXXX escapes
  src/main/java/com/on/ebx/catalog/
    core/CatalogPaths                    every table and field path
    core/CatalogKeys                     natural-key formulas (assetKey, columnKey, edgeKey, alertKey), XPath literals, key checks (audit D-07)
    ebx/CatalogModuleRegistration        @WebListener: install at repository startup
    ebx/CatalogInstaller                 dataspace + dataset, seeds (tags, domains, demo source), migrations
    ebx/CatalogFlows                     creates the Connectors mappings (rows of the Connectors dataset)
    ebx/CatalogSchemaExtensions          registers the marketplace service on the model
    ebx/Lineage                          downstream walk, recipients, message formatting
    ebx/CatalogAlerts                    Alert row creation inside a transaction (one alert per alertKey)
    ebx/CatalogRecords                   lookups by primary key (computePrimaryKey) of the naturally keyed tables
    ebx/KeyMigration                     once per start: deletes the term suggestions the natural-key change left without a column
    ebx/AccessRequests                   status transitions, account derivation, source of a request
    ebx/Tagging                          classification engine
    ebx/TrustScoreFunction, ProductTrustScoreFunction   osd:function
    ebx/OpenLineageImporter              RunEvent → Job / Run / Asset / Column / LineageEdge
    ebx/trigger/{Source,Column,ProfileSnapshot,Alert,AccessRequest,TagSuggestion,ColumnSample}Trigger
    ebx/trigger/KeyDefaults              before creation: the natural key a writer left empty (Asset, Column, LineageEdge, ProfileSnapshot, Alert)
    ebx/workflow/AccessRequestStatusBean ScriptTaskBean (module.xml)
    ebx/scheduler/AccessRevocationTask   ScheduledTask (registered in the UI)
    ebx/PortSla, ebx/scheduler/PortSlaTask   pure SLA decision; ScheduledTask (registered in the UI or over REST, §3.17, lot 26)
    ebx/ui/{Messages, MarketplaceServiceDeclaration, MarketplaceUserService, CatalogForm, RelatedPane, AssetPanes, SourcePanes, FormHtml, CatalogExplorerUserService, Asset/Source/ProductExplorerServiceDeclaration}
    rest/{CatalogRestApplication, CatalogResource}     /ebx-data-catalog/rest/v1/openlineage
```

Tomcat context: `ebx-ps-fasttrack-server/conf/Catalina/localhost/ebx-data-catalog.xml` — docBase
`src/main/webapp`, `target/classes` overlaid on `WEB-INF/classes`, **`reloadable="false"`** (see §7).

Companion material outside the module, in `tools/` at the root of the repository: `build_xsd.py`
(the model), `workflows/*.json` (the workflow models, importable with the workflow-modeling MCP
tools), `demo/` (see §5.5), `install.sh`.

### 5.2 Startup

`CatalogModuleRegistration.handleRepositoryStartup` → `CatalogInstaller.install`:

1. create dataspace `DataCatalog` (child of Reference) and dataset `DataCatalog` when missing. The keys
   are `-Debx.catalog.dataspace` / `-Debx.catalog.dataset` (default `DataCatalog`), for an instance that
   already uses those names. An existing dataset is the catalog only when its model is
   `DataCatalog.xsd` **packaged by this module** (`CatalogInstaller.belongsTo`); a same-named dataset on a
   DMA publication or on another module's model stops the installation with an error in `kernel.log`
   and is never written. Every reader of the catalog (importer, tagging, reviews, access workflows, the
   revocation task) goes through `CatalogInstaller.dataset`, which applies the same check;
2. seed missing tags (from the packaged `com/on/ebx/catalog/catalog-config.json`, the only tag list) and
   domains — **configuration data**, idempotent by primary key, never overwritten (one exception: while no
   tag has any name hint, the file's `nameHints` / `dataTypes` / `peopleOnly` fill the existing tags); skip with `-Debx.catalog.seedConfig=false` to start empty and load your own
   (`config/load_config.py`, §5.5);
3. `seedDemoSource` — **sample data, opt-in**: only with `-Debx.catalog.seedDemo=true` does it create
   the connector `CatalogDemoH2` in the Connectors dataset and the source `DEMO_H2` (plus additive
   migrations for an existing row). Without the property, an instance has no sample data at all;
   `demo/install_demo.sh` installs the whole demo later through REST, no restart needed;
4. `CatalogFlows.ensureAll` — creates the missing flows of every active source (self-healing) and
   realigns their `schemas` input with the source's schema filter, and rewrites the `./id` lookups of
   flows created before the natural keys (logged "… now look assets and columns up by their natural
   key"); `SourceTrigger` does the same on every change of connector, schema filter or grant/revoke
   statements;
5. `ColumnPlaceholders.sweepOnce` — removes the phantom lineage columns earlier imports left on scanned
   tables (§3.3);
6. `KeyMigration.sweepOnce` — deletes the term suggestions whose column the natural-key change of the
   model emptied (audit D-07);
7. `CatalogFlows.ensureAlertFlow` — the alert mapping on the `ChatWebhook` connector.

The REST resources call `CatalogInstaller.ensure` before each request, for an instance whose startup
installation failed; once an installation has reached the dataset, `ensure` does nothing until the next
restart. Re-running the whole installation on every call cost about 0.4 s per OpenLineage event. The
call installs only for an administrator (or the system user): an ordinary caller's session never runs
the installer, which writes with all privileges; until an administrator's call or a restart has
installed it, such a caller finds the catalog absent.

### 5.3 The Connectors flows created per source

| Mapping label | Direction / op | Target | Key | Inputs | Notes |
|---|---|---|---|---|---|
| `Catalog scan: S` | INBOUND `catalog` (feed) | `/root/Asset` | `./assetKey='${assetKey}'` | source, schemas, types=TABLE,VIEW, rowCounts=true | 11 rules; `firstSeen` IF_EMPTY, `lastSeen` ALWAYS, `status` constant(ACTIVE) |
| `Catalog scan columns: S` | child of the scan | `/root/Column` | link `./asset`, key `./name` | — | collectionPath `columns`, 11 rules |
| `Catalog profile: S` | INBOUND `profile` (feed) | `/root/ProfileSnapshot` | `./columnKey='${columnKey}' and date-equal(./profileDate,'${profileDate}')` | source, schemas, tables=`${param.tables\|default(*)}` | `column` and `asset` resolved by `lookup(/root/Column,./columnKey,./columnKey)` / `lookup(/root/Asset,./assetKey,./assetKey)` (`column` and `profileDate` IF_EMPTY: the primary key); run-time input `tables` restricts a run (§3.15) |
| `Catalog sample: S` | INBOUND `sample` (feed) | `/root/ColumnSample` | `./columnKey='${columnKey}'` | source, schemas, tables=`${param.tables\|default(*)}`, limit=100 | `valuesText` → `./values` |
| `Catalog access grant: S` | OUTBOUND `execute` | `/root/AccessRequest` | — | `sql` = grantSql with `${asset}` → `${./asset\|lookup(/root/Asset,./assetKey,./qualifiedName)}`, `${user}` → `${./dbUser}` | only when `Source.grantSql` is set |
| `Catalog access revoke: S` | OUTBOUND `execute` | `/root/AccessRequest` | — | idem with revokeSql | |
| `Catalog usage: S` | INBOUND `usage` (feed) | `/root/Asset` | `./assetKey='${assetKey}'` | source (+ schemas for BI) | `createIfMissing=false`; connector types snowflake, databricks, powerbi |
| `Catalog lineage: S` | INBOUND `lineage` (feed) | `/root/LineageEdge` | `./edgeKey='${edgeKey}'` | source (+ schemas for BI) | endpoints by `lookup`; `transformation` / `transformationType` ALWAYS for BI, IF_EMPTY otherwise; `confidence` from the feed, else 90 |
| `Catalog jobs: S` | INBOUND `refreshes` (feed) | `/root/Job` | `./namespace='${namespace}' and ./name='${name}'` | source, schemas | BI types only; `assetKey` → `./asset` by `lookup(/root/Asset,./assetKey,./assetKey)` (lot 18: `JobTrigger` refreshes that asset on a completed run; a jobs flow created earlier lacks this rule — add it in the designer); child `Catalog jobs: S / runs` → `/root/Run`, link `./job`, key `./externalRunId` |
| `Catalog glossary: Collibra` | INBOUND `terms` (feed) | `/root/GlossaryTerm` | `./code='${code}'` | community, domain, limit | code = Collibra id; status mapped (Accepted → APPROVED, Obsolete → DEPRECATED, else DRAFT); domain by label lookup |
| `Catalog publish assets: Collibra` | OUTBOUND `upsert` | `/root/Asset` | — | — | name = qualifiedName, type from kind, domain = source, status, attributes description / url |
| `Catalog publish columns: Collibra` | OUTBOUND `upsert` | `/root/Column` | — | — | name = column, parent = table qualifiedName (→ `table > column`), domain = table's source, attributes dataType / description / note (expression), term by glossary label |
| `Catalog publish lineage: Collibra` | OUTBOUND `relate` | `/root/LineageEdge` | — | — | source / target = column names with their table and source; table-level edge when no column |
| `Catalog alert: ChatWebhook` | OUTBOUND `notify` | `/root/Alert` | — | text=`${./message}`, title=`${./title}` | one per instance; answer mapping sets `status` to SENT |

The JDBC operations, in `com.on.ebx.connect.connectors.JdbcConnector`:

- `catalog` — `DatabaseMetaData` walk: `{source, scannedAt, count, tables:[{source, assetKey,
  qualifiedName, schema, name, kind, remarks, rowCount?, scannedAt, columns:[{columnKey, name,
  position, dataType, nativeType, nullable, primaryKey, referencedTable, referencedColumn, remarks, scannedAt}]}]}`
  (the last two since Connectors 1.6.0: the foreign key the database declares on the column, null when none); inputs `source`,
  `schemas` (default: property `schema`, else all non-system schemas), `types`, `rowCounts`.
- `profile` — one `SELECT COUNT(*), COUNT(c), COUNT(DISTINCT c), MIN(c), MAX(c), AVG(c), lengths… FROM t`
  per table; flat `{columns:[{… rowCount, nullCount, nullRate, distinctCount, uniqueRate, minValue,
  maxValue, meanValue, minLength, maxLength, avgLength}]}`; inputs `source`, `tables` (`*` or a list),
  `schemas`, `where`; property `profile.maxColumns` (200).
- `sample` — `SELECT <text columns> FROM t` limited to `limit` rows; distinct non-empty values per
  column, 200 chars max; `{columns:[{… sampleSize, values:[…], valuesText}]}`.

All three request JDBC read-only mode but tolerate a driver that refuses it (H2 over TCP does).

### 5.4 Running things

| What | How |
|---|---|
| A flow, now | `POST /ebx-connectors/rest/v1/sync/<mappingId>?max=10000` (Basic auth; feeds need no key; `max` counts items, one per column for profile and sample); `&inputs=tables%3DSCHEMA.TABLE` for some tables |
| One table's profile, from the screen | asset record → *Columns* → **Re-profile this table** (§3.15) |
| A flow, from a workflow | publication `ConnectorEnrichment` (or any model with the Connectors bean): `mappings=<id>`, `dataspace=DataCatalog`, `dataset=DataCatalog`, `tablePath=/root/Asset`, optional `inputs` |
| A flow, on a schedule | Administration → Task scheduler → `com.on.ebx.connect.ebx.scheduler.ConnectorScheduledTask` with `connector`, `operation`, `dataspace`, `dataset`, `tablePath`, `maxRecords=10000`, optional `inputs` (UI-only; one task per flow, table in §3.15) |
| Lineage events | `POST /ebx-data-catalog/rest/v1/openlineage` with the RunEvent(s) (403 when the caller may not write the catalog, see below; 409 when the dataset is not the catalog's); `GET` = the contract an emitter checks: `module`, `contractVersion`, `features` (`runEvents`, `jobEvents`, `sources`, `naturalKeys`), `dataspace`, `dataset`, `datasetState` (`VERIFIED` / `ABSENT` / `FOREIGN`) — ebx-connectors reads it before sending declared lineage |
| Access expiry | Administration → Task scheduler → `com.on.ebx.catalog.ebx.scheduler.AccessRevocationTask` (properties `publication`, default `CatalogAccessRevoke`, and `retryMinutes`, default 1440: delay before a revocation already launched is launched again while the request stays granted) |
| Output port SLA sweep (lot 26) | `com.on.ebx.catalog.ebx.scheduler.PortSlaTask` (properties `leadPercent`=10, `retryMinutes`=60, `dryRun`=false) — Administration → Task scheduler, or the Scheduler REST API (§3.17, every 15 minutes) |
| Workflows | import `workflows/CatalogAlertDispatch.json`, `CatalogAccessRequest.json`, `CatalogAccessRevoke.json` with the workflow-modeling MCP tools, publish under the same names |
| Alert channel | Connectors dataset → connector `ChatWebhook` → `baseUrl` = Slack/Teams incoming webhook |
| Perspective rights | Administration → DataMarketplace → Actions → Permissions |

**Who may call the REST routes that write.** Two routes act with all privileges, because they write
several tables and fire their triggers: `POST /openlineage` (`Source`, `Asset`, `Column`, `Job`, `Run`,
`LineageEdge`) and `POST /tagging/reviews` (`Asset`). Each checks its caller before reading the request:
the system user, a member of the administrator role, or a user to whom EBX itself grants the creation of
records in every table the route writes. To let a technical account send lineage (the account of the
`openlineage` connector of ebx-connectors, a dbt or Airflow emitter), give it write access and "create a
new record" on those six tables in the permissions of dataset `DataCatalog`; nothing is configured in the
module. Anyone else receives `403` and a message naming the tables that are missing. A dry run needs
the same rights.

**Status of the module over REST (audit D-32).** `GET /status` answers, for an administrator or a user who reads the
catalog dataset, the dataset state, whether the installer completed, the state of the three background tasks (`ready`,
`working`, `stopped`), whether retention is on, the number of pending tag and term suggestions (up to 1,000, then
`capped`) and the date of the newest run stored. Read only, no secret. `docs/OPERATIONS.md` §8 explains each field.

**Language-model passes run as background jobs (audit D-24).** One model call may wait up to the read timeout
(120 s by default) and a pass makes one call per batch of 20 columns: the screens no longer hold the request. The
tag review's "Ask the language model" and "Suggest meanings" start a job and the page polls it every 2 s, showing
"call 2 of 5 (34 s)" and a Cancel button; the product form's usage draft does the same through
`POST /products/{code}/usage/draft?async=true`. `async=true` also exists on `POST /tagging/llm` and
`POST /glossary/suggestions?llm=true`: the route checks the caller as below, answers `202` with the job
(`{"id","kind","state","done","total","seconds"}`) and `GET /jobs/{id}` gives its state (`QUEUED`, `RUNNING`, `DONE`,
`FAILED`, `CANCELLED`), its `error`, and once `DONE` the `result` the synchronous route would have answered;
`POST /jobs/{id}/cancel` stops it (at once while it waits, otherwise between two model calls and before anything is
written: the answer of the call in progress is dropped). Without `async` the routes answer as before. Jobs run one
after the other on the module's language-model thread (the one of the automatic pass); a user has at most 3 jobs
waiting or running (`429` beyond); jobs are kept in memory 30 minutes after they end. Only
the user who started a job (or a catalog administrator) reads or cancels it.

**Background tasks survive a restart (wave 10).** Each job is also recorded in the table `BackgroundTask` of the catalog
dataset: kind, state, target (asset or product key), who launched it, when it was launched, started and finished, its
progress (`done` of `total` model calls) and the error of a failed one, written by the module at each move and checkpoint
(`CatalogJobs` with `BackgroundTasks`; a write that fails is logged and the job goes on). At startup the tasks still
`QUEUED` or `RUNNING` become `INTERRUPTED` with a message (the log says how many). `GET /jobs/{id}` (and the screens that
poll a job) read a job the memory no longer has from the table: it answers it finished, without `result`, with
`"restored": true`; `INTERRUPTED` says the answer was lost (launch it again). The table is read only for everybody: each
user sees their own tasks, a catalog administrator all of them (`BackgroundTaskAccessRule`). Finished tasks are deleted
after `-Debx.catalog.jobs.retentionDays` days (30; 0 keeps them), at startup and then at most once a day after a job ends. A job runs with the session of the user
who started it, on the module's thread. `/status` reports `backgroundWork.languageModelJobs`.

**Who may ask the language model over REST.** `POST /tagging/llm?asset=`, `POST /glossary/suggestions?llm=true&asset=`
and `POST /products/{code}/usage/draft` apply the rule of the screens: the caller must read the asset (or the
product) with their own EBX permissions — `404` otherwise, the same answer as for an unknown id — and be
its reviewer (for a product, its owner), a member of the governance profile or an administrator — `403`
otherwise. The `connector` parameter (another llm connector than the one of Tagging settings, on `GET /tagging/llm`
too) is reserved to administrators. The rules pass of `/glossary/suggestions` (no `llm`) lists column names
in its report: with `asset` it needs read access to that asset, over the whole catalog the governance
profile or an administrator. The "draft" button of a product form is shown to those the route answers.

**Cross-site request protection.** EBX accepts its session cookie on the REST routes, so every `POST`, `PUT`,
`PATCH` or `DELETE` must show it was not forged by a page of another site (`rest/CsrfGuard`, `403` otherwise).
It passes with one of: an `X-Requested-With` header (the module's own buttons send it); an `Origin` — failing
that a `Referer` — naming the host and port the request was sent to (`Host`, or `X-Forwarded-Host` behind a
proxy that rewrites it); an `Authorization` header on a request that names no origin (curl, ebx-connectors,
dbt, an MCP client — with a foreign `Origin` it is refused, a browser replays cached Basic credentials
cross-site). Two routes are let through on purpose: the approval link `POST /approvals/<token>` (anonymous,
the token is the authority, and its page forbids the referrer), and `POST /openlineage` when the request has
none of `Origin`, `Referer`, `Sec-Fetch-Site` — the server-side call of ebx-mdm-factory, which sends the
caller's session token as a cookie and nothing else. A script that posts with a session cookie only, to any
other route, must add `X-Requested-With: XMLHttpRequest`.

System properties: `ebx.catalog.dataspace` / `ebx.catalog.dataset` (`DataCatalog`: where the catalog
lives; also read by ebx-connectors), `ebx.catalog.seedConfig` (true: tags and domains), `ebx.catalog.seedDemo`
(**false**: the demo source is opt-in), `ebx.catalog.alertWorkflow`
(`CatalogAlertDispatch`), `ebx.catalog.alertConnector` (`ChatWebhook`), `ebx.catalog.accessWorkflow`
(`CatalogAccessRequest`), `ebx.catalog.drift.*` (§3.2). The four workflow properties only apply where no
*Process workflows* row matches (§3.16); the row seeded at startup copies their value.

### 5.5 Demo kit (`tools/demo/`)

Sample data is never installed by the module itself (§5.2); the kit installs it through REST on a
running instance, idempotently. **`install_demo.sh`** runs everything in order; the pieces:

| Script | Does |
|---|---|
| `load_demo.sh` + `catalogdemo.sql` + `catalogdemo_more.sql` | The `catalogdemo` H2 database next to the instance's EBX repository. Base part (EBX stopped): SALES.CUSTOMER / ORDERS, HR.EMPLOYEE, view FINANCE.REVENUE, accounts ANALYST1/2, MARKETING. Additive part (any time, through the TCP server, `--more-only`): ORDER_LINE, INVOICE, PAYMENT, DEPARTMENT, PRODUCT, SUPPLIER, INVENTORY, CAMPAIGN, LEAD, REFERENCE.COUNTRY / CURRENCY and the views MONTHLY_REVENUE, CUSTOMER_LTV, CAMPAIGN_PERFORMANCE, PRODUCT_MARGIN; accounts DATASCIENCE, CONTROLLING, AUDIT. 19 objects, ~20,000 rows. |
| `seed_source.py` | Connector `CatalogDemoH2` + source `DEMO_H2` (six schemas) through Data Services — the REST twin of `seedDemoSource` |
| `run_flow.sh scan\|sample\|profile` | Runs one flow of `DEMO_H2` by label through `POST /ebx-connectors/rest/v1/sync/<id>` |
| `seed_lineage.py`, `seed_products.py` | The first four assets: owners, 10 manual edges of FINANCE.REVENUE, four glossary terms, three products |
| `seed_more.py` | The rest: MARKETING domain and domain descriptions, ownership / business names / SLA / popularity / tags on the 20 assets, 16 more glossary terms linked to columns, 7 more products (published, draft, deprecated), 53 manual edges (four views, order → invoice → payment, lead → customer), a history of access requests (granted, expired, rejected) and alerts (acknowledged) |
| `openlineage_events.py`, `openlineage_more.py` | RunEvents: dbt `finance_revenue`; then the dbt run of the four views (one FAIL with `errorMessage`), Airflow loads from Salesforce and the PIM (new sources, upstream assets and column lineage), Power BI refreshes (Marketing dashboard, Revenue dashboard) — `--dry-run` reports without writing |
| `seed_history.py` | 13 days of profile history for every column that only has today's snapshot (today's figures with a ±1.5 % jitter, no drift): the sparklines of every asset draw, and the drift detection has a baseline on the new tables. Re-run the profile flow afterwards |
| `demo_break.sh` | Live incidents with their undo: `type-change` / `type-restore` (FINANCE.INVOICE.AMOUNT_INCL_TAX), `drift` / `drift-restore` (SALES.CUSTOMER.PHONE nulls), `new-column` / `new-column-drop` (MARKETING.LEAD); each runs the right flow afterwards |
| `seed_ebx.py` | The ON EBX instance itself as a source (`EBX_TEST`, platform EBX, no connector): four more domains (parties, locations, governance, medical devices) with EBX-aware descriptions mapped to the BusinessMetadata domains, 178 assets - one per business table of the functional dataspaces (Companies, LegalEntities, Accounts, BtoCCustomers, Employees, CurrentOrganization, BurgerProducts, Material, Hotels, PointOfSale, Geographies, Currencies, Languages, GS1 GPC, MSCI GICS, NAICS 2012, NUCC, Eudamed, BusinessMetadata, TechnicalMetadata, GDPR, Supervision) - and their ~1,340 columns read from the tables' own metamodel (`?includeMetamodel=true`: type, primary key, mandatory, label, model documentation) with row counts (`:count`); personal-data, IBAN and secret tags from column names on the person tables; 23 glossary terms of the MDM domains linked to columns; 8 data products (Company 360, Material master, Store network, ISO code lists, Industry classifications, EUDAMED registry, GDPR register, HR core); lineage = the cross-dataset foreign keys of the models (origin PLATFORM) plus the publication of the ISO lists to the warehouse's REFERENCE schema (job `publish_reference_data`, orchestrator EBX) and the EUDAMED checks on the material master; a few access requests and alerts in final states. Idempotent, `--quiet` for the installer |
| `company360_snowflake_mapping.json`, `seed_ports.py` | Lot 25: the ebx-connectors config-import document creating the root outbound mapping "Company 360 -> Snowflake" (on `/root/Companies`, five VARIANT children - identifiers, addresses, contacts, bank_accounts, relationships) and the idempotent script that seeds the `OutputPort` `COMPANY_360.SNOWFLAKE` pointing at it (`--import-mapping` to import the JSON first, `--mapping N` to skip the label lookup, `--dry-run` to print the payload only) |
| `seed_lineage_volume.py` | Not part of `install_demo.sh`: a lineage volume test. Seven inactive sources `VOLUME_*` without connector, six jobs (namespace `volume-test`), the hub `VOLUME.HUB_ORDERS` with 60 upstream assets (SAP, Salesforce, Kafka, files; 120 column edges) and 80 downstream (Snowflake views, Power BI dashboards, partner APIs; 240 column edges), 20 reports at 2 hops and 5 spreadsheets at 3, origins MANUAL / OPENLINEAGE / PLATFORM. Prints the hub record URL; `--undo` deletes everything it created (REST DELETE, record by record) |
| `webhook_receiver.py` | Local stand-in for Slack/Teams on 127.0.0.1:8766 (logs every POST to `webhook_receiver.log`) |

**Configuration kit (`tools/config/`)** — for an instance that must carry the
parameters but no sample: `load_config.py` loads the module's `src/main/resources/com/on/ebx/catalog/catalog-config.json`
(58 tags with their detection patterns and name hints, 11 domains; `EBX_WORKSPACE` locates the module) through Data Services, creating what is missing (`--update` to overwrite);
`--export [file]` captures the instance's own tags, domains and glossary. Workflows: `workflows/*.json`
(workflow-modeling MCP tools); perspective: `perspective/perspective.py` (§3.11).

The presenter's run of show, in short: marketplace search → asset record → accept a
tag suggestion → `demo_break.sh type-change` (alert on the webhook with the impact) → `drift` →
request access from the marketplace → approve in the inbox → `ANALYST1` can query → jobs and runs.

### 5.6 Snowflake and Databricks (lot 7)

The Connectors `SnowflakeConnector` (SQL REST API) and `DatabricksConnector` (Statement Execution
API) now offer the same five catalog operations, implemented once in
`com.on.ebx.connect.core.CatalogOperations` on top of the connector's own `statement()` and a
per-platform `Dialect` (INFORMATION_SCHEMA / `information_schema` SQL, `LENGTH`, `CAST … AS DOUBLE`,
`LIMIT`, name qualification):

| Operation | Snowflake | Databricks (Unity Catalog) |
|---|---|---|
| `catalog` | `INFORMATION_SCHEMA.SCHEMATA / TABLES / COLUMNS` of the connector's `database` (row counts included, no primary keys) | `<catalog>.information_schema.schemata / tables / columns` |
| `profile` | one aggregate `SELECT` per table | idem |
| `sample` | `SELECT <text columns> … LIMIT n` | idem |
| `usage` | `SNOWFLAKE.ACCOUNT_USAGE.ACCESS_HISTORY`, `base_objects_accessed`, distinct queries per table, 30 days | `system.access.table_lineage`, reads per source table, 30 days |
| `lineage` | `ACCESS_HISTORY.objects_modified → columns → directSources` (column level) | `system.access.column_lineage` |

Names are `SCHEMA.TABLE` inside the connector's `database` / `catalog`. A `schemaFilter` entry
spelled `DB.SCHEMA` is read from **that** database's information schema instead (`catalog`, `profile`
and `sample` run one statement pair per database), and everything it yields keeps the prefix:
`qualifiedName` and `Asset.schemaName` are then `DB.SCHEMA.TABLE` / `DB.SCHEMA`. `usage` and
`lineage` stay single-database: ACCOUNT_USAGE / system objects come as `DB.SCHEMA.TABLE` and are cut
down to the connector's database or catalog (objects of another database are dropped). A `Source` on a
connector of type `snowflake` or `databricks` gets two more flows: `Catalog usage: <source>`
(→ `Asset.queryCount30d`, never creates an asset) and `Catalog lineage: <source>` (→ `LineageEdge`,
keyed by the new `LineageEdge.edgeKey = fromColumnKey>toColumnKey`, endpoints resolved by `lookup`
on `assetKey` / `columnKey`, origin `PLATFORM`). `OpenLineageImporter` writes the same `edgeKey`, so
both origins converge on one row.

**Tests** (`src/test/java/com/on/ebx/connect/core/CatalogOperationsTest`, part of
`build-test.sh`): a fake runner answers the dialects' SQL and the documents are checked field by
field. The SQL against `ACCOUNT_USAGE` and `system.access.*` needs privileges: IMPORTED PRIVILEGES on the
SNOWFLAKE database; the Databricks system schema enabled.

### 5.7 Power BI (lot 9)

The Connectors `PowerBiConnector` (type `powerbi`, see the Connectors guide §3.5) feeds the catalog
from a Power BI tenant through the same feed contract as the databases — `catalog` and `lineage`
documents with `assetKey` / `columnKey` / `edgeKey` — plus two feeds of its own, `usage` (report and
dashboard views from the admin activity log) and `refreshes` (refresh history → `Job` / `Run`).

| Power BI object | Catalog | Notes |
|---|---|---|
| Workspace | `Asset.schemaName` | `Source.schemaFilter` = workspace names or ids |
| Report, dashboard | `Asset` kind `REPORT`, `DASHBOARD` | `url` to the portal; table-level edges model → report, report / model → dashboard (tiles) |
| Semantic model | `Asset` kind `SEMANTIC_MODEL` | `<ws>/models/<model>` |
| Model table | `Asset` kind `TABLE`, schema `<ws>/models/<model>` | columns = data columns, calculated columns (`nativeType` `CALCULATED <type>`, `expression` = DAX) and measures (`nativeType` `MEASURE`, `expression` = DAX) |
| Power Query of a table | `LineageEdge` data source table → model table | `transformation` = the M; type from the steps (`FILTER`, `AGGREGATION`, `JOIN`, `TRANSFORMATION`, `IDENTITY`); one column edge per pass-through column, renames followed |
| Measure, calculated column | `LineageEdge` column → measure, measure → measure | `transformation` = the DAX, `AGGREGATION` when it aggregates |
| Dataflow, entity | `Asset` kind `DATAFLOW`, `TABLE` | mashup read like a table's Power Query; `upstreamDataflows` → dataflow → model |
| Data source of a table | either the asset of another catalog source, or `TABLE` under `datasources/<server>[/<db>]/` | property `datasource.map` on the connector: `server[/database]=SOURCE[:upper]` makes the edge land on the table scanned by that source; unmapped sources are materialised with inferred columns |
| Refresh | `Job` (`powerbi://<ws>`, orchestrator `POWERBI`) + `Run` per refresh | `lastRunStatus` FAIL on a failed refresh; the message keeps the service exception |

Model changes of this lot: `Asset.kind` values `SEMANTIC_MODEL` and `DATAFLOW`, `Column.expression`
(4000 chars, shown under the type in the asset record), `Job.orchestrator` value `POWERBI`.
`CatalogFlows`: `BI_TYPES` (no profile / sample flows), `PLATFORM_TYPES` includes `powerbi`, the
scan flow maps `url`, the columns flow maps `expression`, the lineage flow maps `transformation` and
`confidence`, and the new jobs flow. `OpenLineageImporter` still maps a `powerbi://` namespace to
platform `BI` / kind `DASHBOARD`; a tenant scanned by the connector and OpenLineage events about the
same reports converge only if the OpenLineage dataset names follow `<ws>/reports/<name>` — otherwise
they stay two assets.

Setting it up: create the `PowerBI` connector row (seeded with placeholders: `tenantId`, `clientId`,
secret in `apiKey`), then a `Source` of platform `BI` with `connector = PowerBI` and, optionally, a
schema filter of workspace names; run `Catalog scan: <id>` then `Catalog lineage: <id>`. Tests:
`PowerBiScanTest`, `PowerBiConnectorTest` in the Connectors `build-test.sh`. The three tenant
settings that unlock the Scanner API for a service principal are the first thing to check with the
customer's Power BI administrator.

### 5.8 Collibra (lot 10)

`CollibraFlows.ensure` (startup, after the alert flow) creates four flows on the connector named
by `-Debx.catalog.collibra.connector` (default `Collibra`, seeded by Connectors with placeholders)
when it exists and is of type `collibra` — see the Connectors guide §3.6 for the connector itself.

| Direction | Flow | What moves |
|---|---|---|
| Collibra → EBX | `Catalog glossary: Collibra` | Business terms → `GlossaryTerm` (code = Collibra id, label, definition, status, domain by label). Run it like any feed; terms then appear in the marketplace search and can be linked to columns. |
| EBX → Collibra | `Catalog publish assets: Collibra` | `Asset` → a Collibra asset in a domain named after the catalog source (created on demand in the connector's community), type from the kind (`Table`, `Report`, `Data Set`, `File`, `System`), status, description and URL attributes. |
| EBX → Collibra | `Catalog publish columns: Collibra` | `Column` → `<table> > <column>` contained by its table, with `Technical Data Type`, `Description`, the DAX / SQL expression as `Note`, and the `represents` relation to the business term of the column. |
| EBX → Collibra | `Catalog publish lineage: Collibra` | `LineageEdge` → `is source for` relation between the two columns (or the two tables for a table-level edge). Run after assets and columns. |

Order for a full publication: assets, columns, lineage. The outbound flows are run on demand
(Connectors user service on the table, MCP `connectors_sync`, REST, or a scheduled task): publishing
to the governance tool is a decision, not a trigger. Names, not UUIDs, everywhere: adjust the
connector's `relation.*` / `attribute.*` properties to the customer's operating model, checked with
the `types` operation. Test: `CollibraConnectorTest`.

### 5.9 Output ports: the report contract, the Publication row, extension points (lot 25)

- **The report is the contract between the two modules**, stored verbatim in the Connectors dataset,
  table `/root/Publication`, field `report` (`osd:text`, cut at 100000 characters on the Connectors
  side) — never a live Java call: `com.on.ebx.catalog.ebx.workflow.PortPublishedBean.publicationReport`
  finds the Connectors dataset the same way `CatalogFlows.connectorsDataset` does, looks up the row by
  `runId` (the table's primary key) and parses the field as JSON. The shape (product-publication spec
  §4): `{runId, status, message, product, contractVersion, connector, schema, cutoff, startedAt,
  endedAt, durationMs, rowCount, truncated, tables: [{mapping, label, ebxTable, table, action, rows,
  batches, columns: [{name, kind, type, source, key}], sample}], plan, errors}`. `sample` and `plan`
  only appear on a `DRY_RUN`; the catalog does not read either. A report missing, unparsable, or
  without a `tables` array only skips the `ProductField` snapshot for that run — the port's
  `lastRunId`/`lastStatus`/`lastMessage` are still written from the workflow's own output variables,
  which do not depend on the report at all (`rowsPublished` too, but only on an `OK` run —
  `PortPublishedBean.countsCommit`, lot 26).
- **`PortPublishedBean.fieldRows`** turns the report's `tables[].columns[]` into `ProductField` rows
  (table name, exposed name, native type, kind, key, source path, source table, a position that keeps
  increasing across every table so the contract's whole column order is preserved) — a pure function,
  no `Adaptation`, exercised directly by `PortPublishedBeanTest`. `PortPublishedBean.ensureFields` is
  the thin EBX-writing wrapper around it, and only it needs a live dataset.
- **Extension points**, matching §8.1's suggested order for what is still open:
  - *Incremental loads / snapshot isolation*: `OutputPort` already carries `lastPublishedAt` as a
    cut-off; a connector that supports a real snapshot (a dataspace version, a warehouse time-travel
    query) would set it from that snapshot's own timestamp instead of the publication's start time —
    nothing else in the catalog model would need to change.
  - *Another target platform*: `TablePublisher` (ebx-connectors) is the seam; the catalog side never
    talks to Snowflake directly, so a Databricks or BigQuery `TablePublisher` needs no catalog change
    beyond a new `Source.platform` / `OutputPort.kind` value already provided for (`TABLE` is
    platform-agnostic on purpose).
  - *Candidate ports*: `OutputPorts.ensureNativePorts` is the only automatic port creation today, and
    it never proposes anything non-`NATIVE`. A future pass that looks at `Job.externalId` (`mapping:` +
    id) against a product's member assets to suggest "this mapping already covers this product" would
    plug in next to it, writing `PROPOSED` rows the same way a `TagSuggestion` waits for a steward —
    not a `PORT_PUBLISH` launch, a row an owner would still activate or reject by hand.
  - *Per-port `GRANT`*: `AccessRequests.source` already resolves the port's `targetSource` when one is
    named; the grant statement itself is still `Source.grantSql` (one per source, not one per port). A
    port needing its own statement (a schema-level `GRANT SELECT ON ALL TABLES IN SCHEMA …` instead of
    the source's default) would add a `grantSql` override on `OutputPort` and change one line of
    `AccessRequests.source` to prefer it.
  - *Contract-versioning UI*: nothing today walks a v1 consumer to v2, or diffs two `ProductField`
    snapshots of the same port. `ColumnTrigger`'s downstream-impact alert (§3.4) already knows how to
    walk the lineage from a changed column; extending it to also list the ports and contract versions
    whose `ProductField.sourceColumn` points at that column is the natural next step, mentioned in
    §8.1's original design note.

### 5.10 Operating properties added by the production audit (2026-10)

JVM system properties (`-D...`), read at the moment they are used unless said otherwise.

| Property | Default | Effect |
|---|---|---|
| `ebx.connectors.secrets.dir` | unset | Directory that holds every file an `file:` secret reference of the language-model connector may read (a relative reference names a file of it; symbolic links and `..` out of it are refused). Same property as ebx-connectors, which resolves the same stored references. Unset: any readable file, and one WARN per JVM says so. |
| `ebx.connectors.secrets.envAllowed` | unset | Comma-separated names, or `PREFIX_*`, that an `env:` reference may read (environment variables; a listed name that is also a system property is read from the property first, as in ebx-connectors). Unset: any environment variable, one WARN per JVM. A lone `*` lists nothing. |
| `ebx.catalog.path.catalog` | `/ebx-data-catalog/` | Context path of this module in the links, iframes and scripts written by the Java screens (lineage iframes, usage and port actions, approval links, local logos). A path only (letters, digits, `. _ ~ - /`); anything else is ignored. Read at each use, except where a screen keeps it in a constant (read when the module loads). |
| `ebx.catalog.path.ui` | `/ebx-ui/` | Context path of the EBX user interface in the links to tables, records and perspectives. Same rules; read when the module loads. |
| `ebx.catalog.mcp.searchScanRows` | `10000` | Rows of one table that one MCP `catalog_search` reads (100 to 200,000). A table within the cap is read whole; a larger one is read through the words of the query (a fragment of each word in the names, descriptions and tags, the tables found first for their columns), with a second bounded read of the first rows when too few hits come back, and the answer says `complete:false` with a `note`. A match written very differently (typo, accent, a word written as two) can be missing on such a catalog. Audit D-05, MCP part. The lookup of a table (`describe_asset`, `get_lineage`, `check_freshness`) tries the `asset` value as an asset key first, by primary key (the `id` `catalog_search` returns is the asset key), then by name, which follows the same rule, and `get_lineage` reads the active links hop by hop (at most 5,000 links and 500 nodes per hop) and answers `complete:false` with a note when it cut. |
| `ebx.catalog.ui.windowRows` | `300` | Rows of a table that an explorer, the marketplace, the home or the product wizard reads and draws at first, and adds with each "Show more" (50 to 2,000). A page that holds only part of a table says so, with the counts, and offers a search of the whole table (server side) and "Show more". Audit D-05 / D-06. |
| `ebx.catalog.ui.maxRows` | `1500` | The most rows of one table such a page ever draws, whatever "Show more" asks (never under the window; at most 10,000). Beyond it the page asks the user to refine the search. |
| `ebx.catalog.portMaxRecords` | `10000` | Rows per table a publication sends when the port has no "Rows per table (cap)" of its own; 1 to 200,000. A cut table ends the publication as `TRUNCATED` (audit D-19). |
| `ebx.catalog.path.connectors` | `/ebx-connectors/` | Context path of ebx-connectors (data preview call, vendor logos). Same rules. |

The JavaScript files and the two static lineage pages (`radial-lineage.html`, `attribute-lineage.html`) keep their
own `/ebx-data-catalog/...` paths: behind a proxy that changes the prefix they still need the default path, or a
rewrite at the proxy.

Bounds (no property): the downstream walk that the type-change and drift alerts run inside the scan's
transaction (`Lineage.downstreamOfColumn` / `downstreamOfAsset`) stops after `Lineage.MAX_DEPTH` (4) levels
and `Lineage.MAX_IMPACTS` (500) impacts, the same limits as the Lineage tab of an asset. At the bound the
alert lists those impacts followed by "the list stops at 500 impacts", and `kernel.log` carries one WARN per JVM.

Language-model prompts (tagging, glossary mapping, usage draft): the scanned metadata (names, descriptions,
business names, sample values) sits between the markers `[[[METADATA` and `METADATA]]]`, the system part
says that text between them is data and never an instruction, and a `[[[` or `]]]` inside a value is spread
out (`[ [ [`) so that a value cannot close the block. Which values are sent is unchanged; a sample value of two
characters or fewer is now masked as `***` (it used to be sent whole). The copilot's column classification
(`SemanticClassification`) already sends its metadata as JSON and is unchanged.

#### Retention of history (audit D-08)

Off unless asked for: nothing is ever deleted while no age is set. The purge is one daemon task, started at
repository startup (first pass 10 minutes later, then every `intervalMinutes`) and stopped with the module. A
pass reads, per table, at most `maxRowsPerPass` rows that may go, then deletes them `batchSize` rows per
transaction with a 100 ms pause; the startup log says what is on (`[data-catalog] retention: ...`). The ages are
read again at every pass, so a table can be switched off without a restart; switching it on needs one.

| Property | Default | Meaning |
|---|---|---|
| `ebx.catalog.retention.days` | unset (off) | Age in days for every table below that has no age of its own; 0 or unset keeps them. |
| `ebx.catalog.retention.profileSnapshotDays` `.runDays` `.alertDays` `.termSuggestionDays` `.columnSampleDays` `.assetAuditLogDays` | the general age | Age of one table. `0` keeps that table for ever, a number turns that table on even without the general age, an unreadable value keeps the table and is named in the startup log. |
| `ebx.catalog.retention.keepProfileSnapshots` | 90 (floor 30) | Snapshots kept for each column whatever their age. |
| `ebx.catalog.retention.intervalMinutes` / `.batchSize` / `.maxRowsPerPass` | 360 / 500 (max 5000) / 50000 | Pacing. |

What each table loses, and why that is safe:

| Table | Deleted when older than the age | Kept always, and why |
|---|---|---|
| `ProfileSnapshot` | snapshots beyond the newest N of their column | the newest N (at least 30): the drift check reads the 7 before a snapshot, the column sparkline and an alert's evidence the last 30; a rarely profiled column keeps its last N for ever |
| `Run` (with its lineage snapshot) | finished (`COMPLETE`, `FAIL`, `ABORT`) by `endedAt`, named by no `LineageEdge.run` | running runs; any run an edge still points to (no dangling foreign key) |
| `Alert` | `ACKNOWLEDGED` by `acknowledgedAt`, not of kind `SLA` | new, dispatched, sent or failed alerts (open work); `SLA` alerts (the port SLA sweep reads the latest to raise a breach once) |
| `TermSuggestion` | `SUPERSEDED` by `suggestedAt` | pending, accepted and rejected ones (reviews, and the memory that stops a rejected term being proposed again) |
| `ColumnSample` | processed (values already blanked) by `sampledAt` | unprocessed samples (work waiting) |
| `TagSuggestion` | never | every status is read: pending = open review, accepted/applied = classification in place, rejected = re-suggestion memory |

Visible effects: the Runs tab of a job, the History tab of a column and the counts on the forms show fewer rows;
an old run replayed by an OpenLineage emitter is created again as a new row.

Localisation (audit D-23): every screen of the module reads its sentences from `Messages_en.properties` /
`Messages_fr.properties` (both files carry the same keys, accents as `\uXXXX`; `MessagesBundleTest` checks it), in
the locale of the EBX session: the Home dashboard (`home.*`, incl. the labels `CatalogHomeData` builds), the
glossary, the Lineage journey pane and its three views (`journey.*`), the Lineage tab's graph (`lineage.js.*`), the
direct-lineage mapping view, the data preview (`preview.*`), the model of a source (`model.*`), bulk governance (`bulk.*`), the policy associations pane (`policyAssoc.*`), the tag
review (semantic and rule blocks included), the glossary edit request (`glossaryEdit.*`), the work item labels of the
access request and tag review workflows (`workflow.*`, stored in English and French) and the REST answers the screens
show (`rest.*`, `rights.*`: lineage routes, usage draft, port publication, the 403 of a missing right).
Wave 10 moved the rest: the read-only reasons EBX shows on a catalog table (`rule.*`), the validation errors of the
profile, role and workflow-publication fields (`validation.*`), the refusals of the triggers on a save (`refusal.*`), the
labels of the workflow instances the module launches (`workflow.label.*`, given to EBX as its own `UserMessageLocalized`
in English and French by `Messages.localized`), the labels of the Bulk governance, glossary and glossary-edit services,
the status and contract errors of the REST routes, the "unknown source" of the lineage pages, and the messages of the
ebx-connectors contract (`connectors.*`). Still in English on purpose: log lines, the OpenLineage import errors (read by
an emitter, not a person), the messages a workflow step writes into `workflow.log`, and the labels of the dataspace and
dataset the installer creates (data, written once).

A script never carries its own sentences: the Java side hands it the keys of one prefix with
`Messages.dictionary(owner, locale, prefix)` - a JSON object injected in the script (`var L=...`) or put on the page as
`data-messages` (glossary, Lineage tab), or on the iframe of a static page (`radial-lineage.html` reads
`radial.js.*`, `attribute-lineage.html` reads `attribute.js.*` from `window.frameElement`). The script's `tr(key,
args...)` replaces `{0}`, `{1}` and, in a text with arguments, reads `''` as one apostrophe (MessageFormat's rule).
Elements of the static pages name their key (`data-i18n`, `data-i18n-title`, `data-i18n-placeholder`). Adding a text:
add the key to both bundles under the prefix the script reads; `tools/test_messages_coverage.cjs` fails when a script,
page or screen asks a key the bundles lack.

Keyboard and origins (audit D-26): in the journey view one asset card at a time is in the tab order; the arrows
move to the card above or below in the same layer, or to the nearest card of the layer on the left or right; Enter
opens the asset, Space selects it (highlights its paths), F shows its fields, Home returns to the asset of the form.
In the radial view every card, facet, the hub, the "+ n more" buttons and the rows of the side panel are focusable
buttons; the arrows move from card to card, Home goes to the hub, Enter or Space opens the detail, Escape closes it,
`[` and `]` turn the rings. Each card and link names its origin in words in its label, and every origin has its own
line pattern (solid observed, dashed declared, dotted structural or inferred, dash-dot several origins or unknown), so
nothing rests on colour alone. Both views print the keys in their legend. The colours themselves (perspective theme)
are not part of this change.

Still in English: the outcomes the semantic and rule passes write (`SemanticClassification`, `RuleClassification`),
the detail of a bulk governance refusal coming from `BulkGovernance`, the REST answers of integration routes
(OpenLineage ingestion, `/status`, glossary rules pass), the approval-link alert sent to an owner without EBX access
(`AccessRouteBean`), workflow beans' error messages (`workflow.log`) and the step labels and descriptions of the six
workflow models in `tools/workflows/` (the import tool takes one string per step: a French label needs a Data Services
write to `ebx-workflow-definitions`). The approval page of a person without EBX access was
already bilingual.

---

## 6. Build and deploy rules

- **The user guide is also the module's help page (audit D-25).** `docs/USER-GUIDE.md` (English, full) and
  `docs/USER-GUIDE.fr.md` (French summary) are turned into `www/common/help/user-guide.html` and
  `guide-utilisateur.html` by `python3 tools/build_help.py` (python-markdown; no script, no image, a strict
  Content-Security-Policy). The Home page and the marketplace link to the page of the session's language. Edit the
  Markdown, run the script, commit both: `tools/test_local.sh` runs `build_help.py --check`, which fails on a stale page or
  a link to a missing section.

- **Connectors offline tests**: `ebx-connectors/build-test.sh` expects the FastTrack folder two
  levels up; elsewhere run it with `EBX_LIB_DIR=…/ebx-ps-fasttrack-server/lib` (`CatalogOperationsTest` and
  `CredentialGuideTest` included).
- **Eclipse is the compiler.** The project is imported in the `ebx-ps-fasttrack` workspace and its
  JDT builder writes `target/classes`. Files created outside Eclipse are invisible to it until the
  project is refreshed: **F5 on `ebx-data-catalog` before every restart**, otherwise a build with a
  stale view *deletes* classes it does not know. `build.sh /tmp/x` is for validating with javac only.
- **Never mix compilers in `target/classes`.** Eclipse and javac name synthetic accessors differently
  (`access$0` vs `access$000`): a bean class loaded at startup from one and its inner class loaded
  later from the other throws `NoSuchMethodError`. The code therefore has **no private member read
  from a nested or anonymous class** (`javap -p | grep 'access\$'` = 0 on the whole module) — keep it
  that way.
- **Restart Tomcat after any class change**; `reloadable="false"` on the context because a reload
  leaves EBX with references to the old classloader ("this web application instance has been
  stopped already" on every write to a table with a trigger).
- **Background threads stop with the repository.** The module has two (`ebx-data-catalog-llm-tagging`, the
  debounced language-model pass; `data-catalog-tag-reviews`, the startup catch-up of the reviews), both a
  `BackgroundWork`. `CatalogModuleRegistration` stops them at repository shutdown and at module unregistration
  (waiting tasks dropped, the running one interrupted, 5 s wait each) and lets go of the sessions kept in static
  fields; a language-model call in progress does not react to the interruption and ends on its own. New deferred
  work goes through a `BackgroundWork` stopped there, never a bare executor: a thread left behind keeps the
  web application's class loader in memory.
- Static resources under `www/common/…` are served from `docBase`: CSS changes need no restart.
- Model changes: edit `build_xsd.py`, run it, restart (development mode only reloads on UI
  navigation, and the trigger/function classes are loaded with the model).

---

## 7. Platform rules learned (read before extending)

| Rule | Symptom when ignored |
|---|---|
| EBX has no `xs:long`; use `xs:decimal` for big counters | model refuses to compile |
| An XPath predicate on a date field uses `date-equal(./f,'2026-09-12')`, never `=` | "An unknown predicate operator has been detected: =" |
| `ValueContextForUpdate.setValueFromXsString(null, …)` is refused; use `setValue(null, path)` | "String can not be null" |
| Every `TableTrigger` needs `setEnabled(String)`: the generator writes `<enabled>true</enabled>` | "Exception when setting property 'enabled'" — the whole dataset in error |
| A JDBC connector for an account without a password must be `authType = NONE` | "Basic credentials are incomplete" |
| A Connectors `WRITE` operation with a required input (`notify` → `text`) needs a MappingInput, rules alone are not enough | SKIPPED "Input 'text' is empty on this record" |
| `.properties` bundles are read as ISO-8859-1: keep them ASCII with `\uXXXX` | accented labels render as mojibake |
| A `position:fixed` modal inside a user-service iframe centres in the whole (tall) document | the modal "does not open" — it is below the fold; anchor it to the top |
| Nested `ProgrammaticService` on another dataspace from inside a trigger works (used by `SourceTrigger`, `AlertTrigger`) | — |
| The workflow inbox MCP tools gate `askHuman` tasks behind an explicit human confirmation | plan the demo accordingly |
| Re-profiling the same day overwrites the day's snapshot: a drift test needs a baseline from an earlier day; and a trigger that copies figures to the column must do it on modify as well as on create | no drift detected; column figures stale after a same-day re-profile |
| A workflow launched from an after-create trigger can reach its first script task before the creating transaction commits | "No record matches /root/Alert[./alertKey='…']", alert stuck in DISPATCHED — the Connectors task now waits up to 5 s for the record |
| Flows are created only when missing: a later change of the source (schema filter…) must be propagated explicitly (`CatalogFlows.syncInput`, `SourceTrigger.handleAfterModify`) | a widened schema filter scans the old schemas |
| `GET` on `/root/MappingInput` of the Connectors dataset answers 500 (serializer); `PUT` on `mapping\|name` works, and the data-access MCP reads it | "cannot read the inputs" — write them anyway |
| `MONTH` is a reserved word in H2 (column alias) | syntax error creating a view |
| The ebx-ui service routes (`/ebx-ui/ui/advanced/…?service=…`, `ui-node`) drop plain query parameters of a user service, declared or not: pass them as `serviceParams=<base64 JSON>`, or through `/ebx/?branch=…&service=…&param=…`, which EBX redirects that way (`SourcePanes.runURI`) | the service opens with its defaults — wrong mapping, simulation ticked, no run-time inputs; a flow card "Run" loses its mapping too |
| EBX's **Save and close** always goes back to the native table view; only Close can be rebound. Run a plain Save instead and return on the next render (`FormHtml.contextualReturn`, §3.9) | a record opened from an explorer left the user on the table view, filters and scroll lost |
| A user service opened on a full ebx-ui page (`/ebx-ui/ui-node/…?service=…`, `target="_top"`) gets no Close button from EBX: give it its own way back (`FormHtml.SERVICE_RETURN_JS` + the service's Back) | the user is stuck on the service screen |
| Measure a slow screen through the screen itself (`kernel.log`, one line per procedure), not through an "equivalent" REST call: every path that runs a mapping must open a run (`ConnectorService.beginRun`) | a run fast over REST was slow in the UI — one OpenLineage event per imported item |
| An `osd:function` is not cached: a page listing records never reads a computed field row by row, least of all in a sort comparator — compute it once from data already loaded (`TrustScores`, §3.6) | the marketplace home was slow: assets sorted on `trustScore`, two column requests per comparison before the first card |

---

## 8. What is left

- **Popularity on JDBC sources** — `usage` exists for Snowflake and Databricks only; plain databases
  have no query history to read.
- **Access revocation task** — code done, registration in the Task scheduler is manual.
- **Per-profile perspective permissions** and the offered profile of the review task
  (`Badministrator` today; the data owner is a string, not an EBX profile).
- **A demo source on Snowflake or Databricks** — creating a `Source` on the seeded `Snowflake`
  connector (`TO_BE_SET`) shows the seven generated flows without running them.
- **Data products published as a whole (contract + output ports)** — lot 25 (2026-09-19): done; detail in
  §3.17 and §8.1 (what is left: incremental loads, Databricks, candidate-port detection, per-port
  GRANT, a contract-versioning UI).
- **Scheduled scan, profile and sample** — a fresh installation has no task; they are created in the UI
  (§3.15).
- **Freshness of sources that report no runs** — a JDBC table loaded by a tool that emits no OpenLineage
  has no `lastRefreshedAt`; reading a load timestamp column or the database's own statistics is not done.

### 8.1 Publish the data product as a whole: done, and what is left

**Status:** designed 2026-09-14 (the original discussion is kept below, unedited, for the "why");
built as lot 25, 2026-09-19, jointly with ebx-connectors. Four defects were fixed the same day: (A, B — ebx-connectors: the control
table's `PUBLISHED_AT` timezone, and a qualified `table` input so declared lineage and a publication
point at the same catalog asset) and, on this side, (C) `PortPublishedBean`'s `sourceColumn`
resolution never matched an EBX table's actual `Column.name` (its full relative path, not its last
segment — fixed, with a unique-match fallback, in `columnByName`/`fullPath`/`columnNameCandidates`)
and (D) the target asset's `rowCount` stayed empty because `OpenLineageImporter` read it from a facet
nothing emits, while the real bug was `OpenLineageEmitter.publicationEvent` nesting
`outputStatistics` under the wrong JSON key (fixed on both sides). Tests:
`OutputPortsTest`, `PortPublishedBeanTest`, `MarketplacePortsTest`, `RunLineageSnapshotsTest`
(`tools/test_local.sh`). Full reference: §3.17.

**What is done** (the suggested order below was followed exactly):
1. *The product contract* — `ProductField` (§4): product's output port, contract version, exposed
   name, native type, kind, key, source path, source table, source column (best-effort FK to
   `Column`), position. Snapshotted once per (port, contract version) from the publication's own
   report, not typed by hand.
2. *`OutputPort` publishing the contract* — as designed below, minus the `assets` FK list (dropped:
   the port's `connectorsMappings` plus each mapping's own `ebxTable`, already in every
   `ProductField.sourceTable`, cover what `assets` would have — see "Deviations" below) and
   `lastDeliveredAt` (the field ended up named `lastPublishedAt`, moved by `PortPublishedBean` from
   the publication's `cutoff`, not `Job.lastRunAt`). `Job.externalId`, `AccessRequest.outputPort`:
   built as designed.
3. *Freshness, trust score, marketplace*: built as designed (`OutputPorts.freshness`,
   `ProductTrustScoreFunction`'s extra 10-point dock, the port chips and the request-access port
   `<select>`) — except candidate-port detection, which stayed a "not done" (next section): every
   non-`NATIVE` port is still created by hand, only the `NATIVE` one is automatic.
4. *Grouped atomic publication in Connectors* — `TablePublisher` SPI, `ProductPublisher`, the
   Snowflake `prepare`/`load`/`commit` sequence with one multi-statement transactional commit: built
   on the ebx-connectors side (its own GUIDE has the reference); this module only launches it
   (`PORT_PUBLISH` → `ProductPublishTaskBean`) and reads its outcome back as data.

**What is still left, in the order it would probably get done:**
- **Incremental loads.** v1 is `FULL` only: every publication replaces the whole target table.
  `OutputPort.lastPublishedAt` already holds a cut-off a delta load could compare against; nothing in
  the catalog model would need to change, only the Connectors-side `TablePublisher` implementation
  and a `mode` input the workflow does not pass today.
- **Deletions by delta.** Same v1 limitation: a row deleted at the source since the last publication
  is not detected or removed downstream between full reloads (a `FULL` reload does remove it, since
  the whole table is replaced — this is about a hypothetical incremental mode).
- **Databricks, and platforms beyond Snowflake.** `TablePublisher` is the seam (ebx-connectors); nothing
  on the catalog side is Snowflake-specific (`OutputPort.kind TABLE`/`targetSource`/`targetSchema` are
  platform-agnostic), so a Databricks implementation needs no catalog change. See §5.9.
- **Snapshot isolation / a true consistent cut-off.** The publication's cut-off is the start time of
  the run, not a dataspace snapshot: two mappings reading the EBX tables a few milliseconds apart could
  in principle see different data if something changed mid-run. A dataspace snapshot taken at
  publication time (the original design's proposal) is not implemented.
- **Candidate-port detection.** A mapping (or group of mappings) that already covers a product's
  member assets does not propose itself as a `PROPOSED` port the way a tag suggestion proposes a tag —
  every non-`NATIVE` port is created by hand today, `OutputPorts.ensureNativePorts` covers only the
  automatic `NATIVE` one. See §5.9's extension-point note (reusing `Job.externalId`).
- **A per-port `GRANT` statement.** `AccessRequests.source` resolves the port's `targetSource`, but the
  statement run is still `Source.grantSql` — one per source, not one that could differ per port
  (e.g. a schema-wide grant for one port, a narrower one for another on the same source).
- **A contract-versioning UI.** Nothing walks a v1 consumer to v2 or diffs two `ProductField`
  snapshots of the same port; a breaking change on a source column is not (yet) traced forward to the
  ports and contract versions it reaches, the way `ColumnTrigger`'s alert already traces plain lineage
  downstream (§3.4, §5.9).

**Golden records and crosswalk (2026-09-20).** A table under Match and Merge
(`ebx-addon-mame`) keeps its MERGED and DELETED records next to the golden ones once a merge has run;
left unfiltered, a publication would carry the losing records of a merge alongside the golden ones,
with nothing telling a consumer which is which. On the ebx-connectors side, a publication now leaves
MERGED and DELETED records out of a root mapping by default (`mergedRecords: exclude`), so an ordinary
mapping publishes golden records only. A second root mapping with `crosswalk: true` on the same table
is how a consumer still gets at the merged-away keys: it republishes the table with `mergedRecords`
defaulting to `include`, resolving every row to its golden record with the `golden('/root/Table')` and
`mdmState('/root/Table')` transformations — either as a key table (`ID`, `GOLDEN_ID`, `MDM_STATE`) or as
a source-system cross-reference table (`SOURCE_SYSTEM`, `SOURCE_KEY`, `COMPANY_ID` resolved to the
golden record, `ORIGINAL_COMPANY_ID` kept as-is). A consumer joins through it instead of rebuilding the
matching logic itself: `JOIN COMPANY_XREF x ON x.SOURCE_SYSTEM='ERP' AND x.SOURCE_KEY=t.CUSTOMER_ID
JOIN COMPANY_360 c ON c.ID=x.COMPANY_ID`. On this side, `PortCoverage` reads each root mapping's
`crosswalk` input (the Connectors `MappingInput` row of primary key `<mappingId>|crosswalk`) and, when
it is `true`, excludes that mapping from the "published twice" check in both directions — a crosswalk
mapping legitimately republishes a table another mapping already publishes. It still has to publish a
table that is a member asset of the product (the existing error is kept), and it does not by itself
cover one: a product whose only mapping on a table is a crosswalk mapping still gets "no mapping of
this port publishes it" for that table. The resolution itself — golden id, state, the merged/deleted
filter — happens entirely in ebx-connectors at publication time; this module only checks that the
port's mappings, crosswalk ones included, match its product's declared member assets. Built and unit-tested,
in step with the ebx-connectors side (`GoldenRecords`, the
merged filter, the `golden`/`mdmState` transformations), which is out of scope for this module and
built separately.

**Deviations from the original design** (kept here rather than silently edited into the discussion
below, so the reasoning survives): `OutputPort.assets` (a physical-target FK list, "kept for GRANT and
lineage") was dropped — `connectorsMappings` plus `ProductField.sourceTable`/`sourceColumn` already
answer "what does this port actually publish, and from where" without a second, redundant FK list to
keep in sync; nothing observed in lot 25 needed it. `lastDeliveredAt` (from `Job.lastRunAt`) became
`lastPublishedAt` (from the publication's own `cutoff`, read from the Connectors report) — the report's
cut-off is the more precise, and more directly meaningful, timestamp: it is what the port's *data* is as
of, not merely when the job last ran (which could differ, e.g. on a `DRY_RUN` or a run that errored
after starting).

---

**The original design discussion (2026-09-14), unedited, for context.**

**Principle.** A consumer must never rebuild a product. Today `DataProduct.assets` lists member
tables, and each of them may have its own outbound flows (Company 360 = 6 EBX tables; the lot 13
declared lineage shows 7 Connectors jobs leaving `Companies/Companies/root/Companies` alone:
Kafka ×2 — mappings 91 and 131 —, Snowflake 98, Databricks 101, SAP 105, JDE 108, Salesforce 90).
Reading six flows and redoing the joins means consuming tables, not a product, and every consumer
rebuilds it differently (joins, lag, filters). Two levels must be kept apart:

| Level | What it is | Who sees it |
|---|---|---|
| Member assets | The implementation: the tables the data comes from | Owner, lineage, impact analysis |
| Output port | The whole product, published against a contract | The consumer |

Flows per asset stay as integrations; they are not the way to consume the product. EBX stays the
authority (golden records, contract, governance); copies are read-only and never a new master.

**What "publishing the product" means per consumption pattern.**
- *Events (Kafka):* one message = one complete instance of the product, versioned (the company with
  its identifiers, addresses, contacts, bank accounts, relationships). Mapping 91 ("Company (with
  addresses and contacts) -> Kafka") goes that way; mapping 131 publishes the Companies table only,
  so it is an integration, not a Company 360 port.
- *API:* one endpoint returning the composed document (`GET /products/company-360/{id}`) — an EBX
  Script REST service or Connectors, not Data Services table by table.
- *Analytics (Snowflake, Databricks):* either a denormalised view, or a set of tables delivered as
  one unit — same contract version, same cut-off, same load. Several tables are fine (a star schema
  is still a product); consistency between them and no assembly on the consumer side are what
  matter. A dataspace snapshot taken at publication time gives the consistent cut-off.

**Model changes.**
1. *The contract belongs to the product.* New table of product fields (e.g. `ProductField`):
   product, contract version, exposed name / business name / type / cardinality (`addresses[].postalCode`),
   source column (FK `/root/Column`). The contract is what gets versioned; a breaking change
   publishes v2 next to v1 for a transition period. Column lineage then checks the contract: a type
   change on `CompanyAddress.PostalCode` hits field `addresses[].postalCode` of v2, hence all its
   ports (`ColumnTrigger` alert lists the ports and contract versions, through `Lineage.downstream`).
2. *`OutputPort` publishes the contract, not an asset.* Fields: `id`, `code`
   (`COMPANY_360.KAFKA`), `name`, `dataProduct` (FK, mandatory), `contractVersion`, `kind`
   (`NATIVE` EBX read / `TABLE` / `TOPIC` / `FILE` / `API` / `BI`), `connectorsMappings` (one or
   several Connectors mapping ids, free text — the two modules share no FK — published together),
   `assets` (FK list: the physical targets, kept for GRANT and lineage), `authoritative` (true for
   `NATIVE` only), `format`, `schemaUrl`, `maxLagMinutes`, `accessMode` (`OPEN` / `ON_REQUEST` /
   `RESTRICTED`), `status` (`PROPOSED` → `ACTIVE` → `DEPRECATED` → `RETIRED`), computed
   `lastDeliveredAt` (latest `Job.lastRunAt` of its mappings) and `freshness` (`ON_TIME` / `LATE` /
   `NEVER_RUN` against `maxLagMinutes`). `DataProduct.outputPorts` association + record-form tab.
3. *`Job.externalId`* set by `OpenLineageImporter` to the Connectors mapping id (the emitter already
   knows it — it writes "mapping 131" in the description). A Connectors job is keyed by the mapping
   label today and lot 13 retires / recreates it on a rename, which would break a port → job link.
4. *`AccessRequest.outputPort`* (FK): access is requested on a port — the whole product on that
   channel — and the GRANT goes to the port's target source (`asset.source.grantSql`).

**Automation.**
- *Candidate ports, never created silently:* a mapping (or group of mappings) whose root and
  children cover the member assets of a product becomes a `PROPOSED` port, like a `TagSuggestion`;
  the owner activates or rejects it (rejection remembered). A mapping covering only part of the
  product is shown as a partial integration, not a port.
- *A `NATIVE` port by default* on every product whose assets live in EBX, so the source of
  authority is always listed.
- *Trust score:* the product loses points when an `ACTIVE` port is `LATE` or never ran.
- *Marketplace:* port chips on the product card ("EBX · Kafka · Snowflake"); the access-request
  modal picks a port.

**Decisions taken in the discussion.**
- Flows to operational systems with their own target model (SAP, JDE, Salesforce) are
  integrations: they stay in the lineage but are not ports of the product.
- Access is requested per port.

**Costs to accept / pieces to build.**
- The contract is a real deliverable: someone versions it and manages breaking changes.
- Composition costs: nested documents, large messages, consistency of a multi-table load.
  Connectors already does parent / children mappings (`collectionPath`), but an **atomic
  publication of several mappings** (all or nothing, same cut-off, snapshot-based) does not exist
  yet — probably the biggest piece, on the ebx-connectors side.

**Suggested order.** (1) product contract (`ProductField` + version), (2) `OutputPort` publishing
that contract + `Job.externalId` + `AccessRequest.outputPort`, (3) candidate detection, freshness,
trust score and marketplace, (4) grouped atomic publication in Connectors.
