# ON EBX Data Catalog — Functional and Data Model Reference

*Module `ebx-data-catalog` · updated for version 1.7.0 (source revision `e23742f`, 2026-12-03) from the source code and the `DataCatalog.xsd` data model. First written on revision `34913fb` (2026-09-14).*

*Added for 1.7.0: section 3.17 (data preview, Governance policies tab, model of a source), the two relation rules of the column scan flow (section 2.2), the three routes of section 3.7, the tab lists and the two relation fields of `Column` in chapter 4. Nothing else was re-read for 1.7.0.*

*What was checked again for 1.6.0: chapter 4 (all 44 tables, regenerated from `tools/build_xsd.py`), sections 2.9, 2.13 (additions), 2.14, 3.1.1 to 3.1.4, 3.3.1 (note), 3.5 (note), 3.6, 3.7.1, 3.8 (process table and start-up rows), 3.9, 3.10, 3.14 to 3.16 and the notes of chapter 5. The other sections of chapters 1 to 3 describe the code as of `34913fb` and were not re-read line by line: where they disagree with the sections above or with the code, the sections above and the code win.*

## 1. Overview

### 1.1 Purpose and scope

`ebx-data-catalog` is a data catalog and data marketplace that runs inside ON EBX. It is built on two
principles:

1. **The catalog is EBX data.** Sources, assets (tables, views, topics, files, dashboards, reports…),
   columns, lineage, profiles, tags, glossary, data products, people and access requests are records of
   an ordinary EBX dataset, so EBX validation, permissions, history, workflows and Data Services apply
   to them unchanged.
2. **Everything that enters or leaves the catalog goes through `ebx-connectors`.** Inventory,
   profiling, sampling and usage collection are Connectors flows on the source's connector; alerts,
   access grants and revocations are Connectors outbound mappings. The catalog module holds the domain
   logic (what a type change or a drift means, who must be told, what trust is, who decides) and the
   screens. It never calls Connectors Java classes: each module is a separate web application with its
   own class loader. The catalog reaches Connectors through the versioned in-JVM contract that
   Connectors registers as the platform MBean `com.on.ebx.connectors:type=Contract` (JSON text, client
   `ConnectorsContractClient`; properties `ebx.catalog.llm.via` and `ebx.catalog.flows.via`, default
   `auto`), through EBX data (the `Connectors` dataset, read as data and, without the contract, written
   as mapping rows; every table and field it uses is named in `ConnectorsContract`), its workflow bean,
   its REST API and its scheduled task.

Functional coverage: inventory and scanning of heterogeneous sources, daily column profiling and data
drift detection, type-change impact analysis, column-level lineage (OpenLineage runs and declared
lineage), alerts, automatic classification (patterns, column-name vocabulary, language model) with
human review, trust scores, business glossary, domains and data products with output ports, data quality rules
and scorecards (section 3.14), a source wizard (section 3.15), a marketplace with access
requests, approval routing to EBX users, roles, governance delegates or external owners through signed
links, and freshness tracking.

What the module does **not** do: it does not parse SQL to derive lineage (it consumes OpenLineage
events and platform lineage views), and it does not enforce masking inside the source platforms (it is
the source of truth for classification; enforcement is delegated).

This document is the exhaustive reference: every feature, business rule, default behaviour and
default data (chapters 2 and 3, established from the source code), every table and attribute of the
data model (chapter 4), then the known gaps (chapter 5). The handover guide (`GUIDE.md`) and the
illustrated user guide (`docs/USER-GUIDE.md`) remain the task-oriented companions.

### 1.2 Architecture

```
  External systems              ebx-connectors                          ebx-data-catalog
  ────────────────              ──────────────                          ────────────────
  Databases, Snowflake,   ──►   connector operations                ──►  dataset DataCatalog
  Databricks, Power BI,         catalog / profile / sample / usage       (Source, Asset, Column, …)
  Kafka, EBX, Collibra          / lineage (feed mappings)                     ▲        │
                                                                              │        │ triggers,
  dbt, Airflow, Spark,   ──────  OpenLineage events  ─────────────────────────┘        │ functions,
  Connectors flows              POST /ebx-data-catalog/rest/v1/openlineage              │ services,
                                                                                        │ workflow beans
  Slack / Teams / e-mail ◄──    chat-webhook connector  ◄── workflow CatalogAlertDispatch ◄┘
  GRANT / REVOKE         ◄──    JDBC execute            ◄── workflows CatalogAccessRequest / CatalogAccessRevoke
  Language models        ◄──►   llm connector           ◄── tagging pass, on-demand suggestions
```

| Layer | Package | Role |
|---|---|---|
| Paths | `com.on.ebx.catalog.core` | Paths of every table and field of the data model. |
| Domain logic | `com.on.ebx.catalog.ebx` | Installer and seeding, Connectors flow generation, lineage, freshness, tagging, trust scores, alerts, people and approvals, access requests. |
| Triggers | `com.on.ebx.catalog.ebx.trigger` | Reactions to what lands in the dataset (sources, columns, profiles, samples, suggestions, alerts, requests, jobs). |
| Scheduler | `com.on.ebx.catalog.ebx.scheduler` | Scheduled catalog tasks. |
| User interface | `com.on.ebx.catalog.ebx.ui` | Record forms, marketplace, explorers, tag review, lineage graph. |
| Workflow | `com.on.ebx.catalog.ebx.workflow` | Workflow beans for access requests, approvals and tag review. |
| REST | `com.on.ebx.catalog.rest` | OpenLineage receiver, approval links, the MCP endpoint and other endpoints. |
| MCP tools | `com.on.ebx.catalog.ebx.mcp` | The read-only tools of the MCP endpoint (section 3.6). |

The module is a Tomcat web application deployed under the `/ebx-data-catalog` context, declared as the
ON EBX module `ebx-data-catalog`. Its data lives in the **`DataCatalog` dataspace (child of the
reference dataspace), `DataCatalog` dataset**, created and seeded at repository startup.

### 1.3 Conventions used in this document

- Class names in parentheses, e.g. *(TagReviews)*, point at the implementation of a rule.
- System properties are JVM `-D` options of the Tomcat running ON EBX.
- "Default" always states who applies it: the data model (schema default) or the code (run-time fallback).
- "Connectors" means the `ebx-connectors` module; its own reference document describes connectors,
  mappings and flows in detail.

## 2. Catalog engine: scanning, profiling, lineage, classification, governance

### 2.1 Module registration and startup

#### 2.1.1 `CatalogModuleRegistration` (`@WebListener`, extends `ModuleRegistrationListener`)

`handleRepositoryStartup` does these steps in this order. Each step gets its own system-user session:

| # | Call | Session name | Effect |
|---|---|---|---|
| 1 | `Stewardship.install(session)` | `data-catalog-approvals` | Keeps the system session. The anonymous approval page and the waiting workflow step use it. |
| 2 | `CatalogInstaller.install(repository, session, moduleName, log)` | `data-catalog` | Creates the dataspace and dataset, seeds data, migrates, creates flows (see §1.3) |
| 3 | `LlmTagging.install(repository, session, log)` | `data-catalog-llm-tagging` | Keeps the repository and session for background language-model calls. Logs whether the pass is on. |
| 4 | `TagReviews.install(repository, session)` | `data-catalog-tag-reviews` | Schedules the startup sweep that opens tag reviews (see §8.6) |

`handleServiceRegistration` only calls `super`. No module-level service is registered.

#### 2.1.2 `CatalogSchemaExtensions` (`SchemaExtensions`, declared by `osd:extensions` in DataCatalog.xsd)

Registers four user services on the model, so they reload with the model:
`MarketplaceServiceDeclaration`, `AssetExplorerServiceDeclaration`, `SourceExplorerServiceDeclaration` and
`TagReviewServiceDeclaration` (all in `ebx/ui`).

#### 2.1.3 `CatalogInstaller.install` (synchronized, idempotent, never throws; errors are logged)

Constants (`CatalogPaths`): `MODEL_PATH=/WEB-INF/ebx/schemas/DataCatalog.xsd`, `MODULE_NAME=ebx-data-catalog`,
`DATASPACE=DataCatalog` and `DATASET=DataCatalog`.

1. **Dataspace**: when `DataCatalog` is missing, it is created as a child of the reference dataspace. Owner is `Profile.ADMINISTRATOR`, label is "Data catalog", and the description is "Data catalog: sources, assets, columns, lineage, profiling, tags, glossary, data products, access requests." Log: `[data-catalog] dataspace DataCatalog created`.
2. **Ownership check** (`belongsTo`): if a dataset `DataCatalog` already exists and its schema is packaged by *another* module, installation stops. It logs an error ("installation stopped: dataset DataCatalog uses the data model of another module (…) … Existing data was preserved."). The dataset passes the check when the module name is null, when the schema is not module-packaged, or when the module names match. An exception during the check counts as "does not belong".
3. **Dataset**: when it is missing, `doCreateRoot(SchemaLocation.forPathInModule(MODEL_PATH, moduleName), "DataCatalog", ADMINISTRATOR)` runs with all privileges and the label "Data catalog". If creation fails, the error is logged and the method returns.
4. `seed` (configuration data, see §1.4). Skipped when `-Debx.catalog.seedConfig=false`.
5. `People.migrate` (see §10.3). It **always** runs, whatever `seedConfig` says.
6. `seedDemoSource` (opt-in, see §1.5).
7. `CatalogFlows.ensureAll`: creates the missing flows of every source whose `active` is not `false` (see §2), and rewrites the `./id` lookups of flows created before the natural keys (§2.2.4).
8. `KeyMigration.sweepOnce` (audit D-07, once per server start): deletes the `TermSuggestion` rows whose `column` is empty, left by the natural-key change of the model. Log: `N term suggestion(s) deleted: their column was emptied by the natural-key change of the model (audit D-07)`.
9. `CatalogFlows.ensureAlertFlow` (see §6.3).
10. `CollibraFlows.ensure` (see §2.8).

`CatalogInstaller.ensure(repository, session)` runs the same installation lazily, with the default repository when none is given, `MODULE_NAME` and the kernel log. The REST resource calls it.

#### 2.1.4 Seeded configuration (`CatalogInstaller.seed`)

A row is created only when its primary key is missing, and existing rows are never overwritten. Everything runs in one procedure with all privileges. The log line is `seeded N tag(s), M domain(s)[, the tagging settings]`. The suffix appears whenever the tagging record **or** the governance record was created, because both use the same counter.

**Tags** (`CatalogInstaller.TAGS`, 16 rows, all `active=true`):

| code | label | family | sensitivity | detectionPattern (Java regex, full match) | threshold | autoApply |
|---|---|---|---|---|---|---|
| PERSONAL_DATA | Personal data (GDPR) | PERSONAL_DATA | CONFIDENTIAL | — | 80 | false |
| EMAIL | Email address | PERSONAL_DATA | CONFIDENTIAL | `[^@\s]+@[^@\s]+\.[A-Za-z]{2,}` | 80 | **true** |
| PHONE | Phone number | PERSONAL_DATA | CONFIDENTIAL | `(\+[0-9]{1,3}[ .-]?)?(\(?[0-9]{1,4}\)?[ .-]){2,}[0-9]{2,4}` | 90 | false |
| NIR | French social security number (NIR) | PERSONAL_DATA | RESTRICTED | `[12][0-9]{2}(0[1-9]\|1[0-2]\|20\|[3-9][0-9])(0[1-9]\|[1-8][0-9]\|9[0-9]\|2A\|2B)[0-9]{3}[0-9]{3}[0-9]{2}` | 80 | false |
| CARD_NUMBER | Payment card number | PAYMENT | RESTRICTED | `(?:[0-9]{4}[ -]?){3}[0-9]{4}` | 80 | false |
| IBAN | IBAN | PAYMENT | CONFIDENTIAL | `[A-Z]{2}[0-9]{2}[A-Z0-9]{11,30}` | 80 | false |
| IP_ADDRESS | IP address | PERSONAL_DATA | INTERNAL | `((25[0-5]\|2[0-4][0-9]\|1?[0-9]?[0-9])\.){3}(25[0-5]\|2[0-4][0-9]\|1?[0-9]?[0-9])` | 90 | **true** |
| PERSON_NAME | Person name | PERSONAL_DATA | CONFIDENTIAL | — | 80 | false |
| POSTAL_ADDRESS | Postal address | PERSONAL_DATA | CONFIDENTIAL | — | 80 | false |
| DATE_OF_BIRTH | Date of birth | PERSONAL_DATA | CONFIDENTIAL | — | 80 | false |
| SALARY | Salary / compensation | CONFIDENTIAL | RESTRICTED | — | 80 | false |
| HEALTH | Health data | PERSONAL_DATA | RESTRICTED | — | 80 | false |
| SECRET | Secret / credential | CONFIDENTIAL | RESTRICTED | — | 80 | false |
| GOLDEN_SOURCE | Golden source | QUALITY | INTERNAL | — | 80 | false |
| CERTIFIED | Certified | QUALITY | INTERNAL | — | 80 | false |
| DEPRECATED | Deprecated | QUALITY | INTERNAL | — | 80 | false |

Each tag also gets a description, taken from the array as written. An empty pattern is stored as `null`, which means the tag is never suggested from values.

**Domains** (`CatalogInstaller.DOMAINS`):

| code | label | description | displayOrder |
|---|---|---|---|
| CUSTOMER | Customer | Customers, contacts, accounts and their interactions. | 10 |
| SALES | Sales | Orders, invoices, revenue. | 20 |
| FINANCE | Finance | Ledger, budgets, controlling. | 30 |
| HR | Human resources | Employees, payroll, organisation. | 40 |
| PRODUCT | Product | Products, materials, catalogues. | 50 |
| REFERENCE | Reference data | Countries, currencies, code lists. | 90 |

**TaggingSettings `DEFAULT`**: created only when the table exists in the loaded model and the record is missing. The values come from `LlmTagging.propertySettings()`, so an older `-Debx.catalog.llm.*` configuration carries over:
`llmEnabled` = (property `ebx.catalog.llm.connector` not empty), `llmConnector` = that property (or null),
`sampleValues` = `ebx.catalog.llm.values` upper-cased (default `MASKED`), `maxValues` (5), `batchSize` (20) and
`minConfidence` (50).

**GovernanceSettings `DEFAULT`**: created only when the table exists and the record is missing:

| field | seeded value |
|---|---|
| fallbackProfile | `Badministrator` (`Profile.ADMINISTRATOR.format()`) |
| notifyExternal | true |
| externalApprovalLinks | false |
| linkValidityDays | 7 |
| publicBaseUrl | `http://localhost:8080` |
| linkSecret | 32 bytes from `SecureRandom`, Base64url without padding, then encrypted with `PasswordTypeEncryption.encrypt` |

#### 2.1.5 Demo source (`CatalogInstaller.seedDemoSource`, opt-in with `-Debx.catalog.seedDemo=true`)

- **Source `DEMO_H2` already exists**: an additive migration runs only when `grantSql` is null and the model has the field. It sets `grantSql=GRANT SELECT ON ${asset} TO ${user}` and `revokeSql=REVOKE SELECT ON ${asset} FROM ${user}`, plus `lineageNamespace=h2://localhost:9092/catalogdemo` when that field is empty. A failure is logged as a warning.
- **The Connectors dataset is missing**: logged at info level ("demo source not seeded"), then the method returns.
- **Connector `CatalogDemoH2` is missing in the Connectors dataset**: it is created with `id=CatalogDemoH2`, `label=Data catalog demo warehouse (H2)`, `type=h2`, `baseUrl=jdbc:h2:tcp://localhost:9092/catalogdemo`, `authType=NONE` (not BASIC, because BASIC without a password is invalid), `username=sa`, `active=true`, `trust=60`, `category=DATABASE` and a description. Each field is set only if the Connectors model has that node.
- **Source `DEMO_H2` is created** with `label=Demo warehouse (H2)`, `platform=H2`, `environment=DEV`, `connector=CatalogDemoH2`, `schemaFilter=SALES,FINANCE,HR,PRODUCT,MARKETING,REFERENCE`, the namespace and grant/revoke SQL above, `lastScanStatus=NEVER` and `active=true`. `SourceTrigger` then creates its flows.

---

### 2.2 Sources and the Connectors flows (`CatalogFlows`, `CollibraFlows`, `SourceTrigger`)

#### 2.2.1 Principle

A `Source` names a connector id of the `Connectors` dataset (dataspace `Connectors`, dataset `Connectors`, tables
`/root/Mapping`, `/root/MappingInput`, `/root/MappingRule`, `/root/Connector`). `CatalogFlows.connectorsDataset`
returns null when the dataspace or dataset is missing, or when its model has no `/root/Mapping`.

A flow is a `Mapping` row identified **by its label** (`byLabel`: exact match, apostrophes doubled). A flow is created
only when no mapping has that label, so a mapping customised in the Connectors designer survives restarts.
Every created mapping gets `dataspace=DataCatalog`, `dataset=DataCatalog`, `tablePath=<catalog table>` and
`active=true`, plus these fields depending on its type:
- a **feed** (with `itemsPath`) gets `itemsPath`, `keyPredicate` and `createIfMissing=true`;
- a **child** (with a parent) gets `parent`, `collectionPath`, `parentLinkField`, `childKeyFields` and `deleteMissing=false`;
- an **outbound** mapping gets none of them.

The default direction is `INBOUND`. Rules are written at positions 10, 20, 30…, each with `sourcePath`, `targetPath`, `transformation`, `policy` and `active=true`. An empty source or transformation is written as null.

#### 2.2.2 `CatalogFlows.ensure(repository, session, source, log)`: the result string and the decision tree

1. `connector` is empty. The result is `source S: no connector set, no flow created`.
2. The Connectors dataset is missing. A warning is logged and the result is `source S: ebx-connectors is not installed, no flow created`.
3. The connector row is missing. A warning is logged and the result is `source S: connector 'C' not found, no flow created`.
4. The code reads the operations the connector offers (`operations`, see §2.3). If the set is empty, a warning is logged once an hour (key `unavailable:S:C`) and the result is `source S: operations of connector 'C' unavailable, no flow created`.
5. `deactivateUnsupported`: every existing, active catalog flow of the source whose `operation` is not offered is set to `active=false`. The flow is not deleted. The labels checked are scan, scan columns, profile, sample, usage, lineage, jobs, jobs/runs, access grant and access revoke.
6. The missing flows are created (see §2.4).
7. **Realignment of existing flows**: `syncInput(label, "schemas", schemaFilter)` runs for the scan, profile, sample, usage, lineage and jobs flows. It updates the input when it differs. It **creates** the input when the flow has none, which also happens on usage and lineage flows of non-BI sources, which were created without one. An empty filter is written as null.
8. **Upgrade (lot 18)**: on the profile and sample flows, `upgradeInput(label, "tables", "*", "${param.tables|default(*)}")` replaces the value only while it is still exactly `*`.
9. **Upgrade (lot 20)**: `ensureRule` adds the rules `method → ./method` and `sampleSize → ./sampleSize` (policy ALWAYS) to the profile flow when no rule targets them yet. Each rule goes at the last position + 10.
10. A procedure failure is logged as an error. The result is `source S: flow creation failed: …`.
11. When the operations came from the fallback, a warning is logged once an hour: `connector C: operations not taken from the value list of Mapping/operation (…)`.
12. Final result: `source S: N flow(s) created[ (already present)][, K deactivated (operation not offered)]`. An info line is logged when N > 0, and a warning when K > 0.

`ensureAll` runs `ensure` on each source whose `active` is not FALSE. It returns immediately when Connectors is missing.
`warnOnce` limits a warning to once per key per 3,600,000 ms, using the static map `WARNED`.

#### 2.2.3 Detecting the operations a connector offers (`CatalogFlows.operations`)

- The code reads the enumeration of `Mapping/operation` on a new-occurrence context whose `./connector` is set to the connector id. It first tries a `FieldContext`, which rewrites `../x` to `./x`, then the plain record context. EBX evaluates that enumeration inside ebx-connectors. The first non-empty list wins.
- **Fallback** when neither context answers: `DECLARED_OPERATIONS` for the connector's `type` (lower-cased):

| connector type | declared operations |
|---|---|
| jdbc, h2, postgresql, mysql, oracle-database, sql-server, azure-sql | catalog, profile, sample, execute |
| snowflake | catalog, profile, sample, usage, lineage, execute |
| databricks | catalog, profile, sample, usage, lineage, execute |
| powerbi | catalog, usage, lineage, refreshes |
| ebx | catalog, profile, sample, lineage |
| kafka | catalog, profile, sample |
| any other type | none, so no flow |

- Type sets used to decide which flows to create:
  - `PLATFORM_TYPES` = snowflake, databricks, powerbi, ebx. Only these get usage and lineage flows.
  - `NO_USAGE_TYPES` = ebx. It gets no usage flow.
  - `BI_TYPES` = powerbi. It gets no profile or sample flow, but it gets the jobs flow. Its usage and lineage flows also get a `schemas` input.

#### 2.2.4 Flows created per source (label → content)

`S` = source id, `C` = connector id, `F` = trimmed schema filter (empty becomes null).

| Label | Created when | Op / direction | Target | itemsPath / key predicate | Inputs |
|---|---|---|---|---|---|
| `Catalog scan: S` | `catalog` offered | catalog / INBOUND feed | `/root/Asset` | `tables` / `./assetKey='${assetKey}'` | source=S, schemas=F, types=`TABLE,VIEW`, rowCounts=`true` |
| `Catalog scan columns: S` | created together with the scan flow | catalog / child of scan | `/root/Column` | collectionPath `columns`, parentLinkField `./asset`, childKeyFields `./name` | — |
| `Catalog profile: S` | `profile` offered **and** type not BI | profile / INBOUND feed | `/root/ProfileSnapshot` | `columns` / `./columnKey='${columnKey}' and date-equal(./profileDate,'${profileDate}')` | source, schemas=F, tables=`${param.tables\|default(*)}` (`TABLES_INPUT`) |
| `Catalog sample: S` | `sample` offered **and** type not BI | sample / INBOUND feed | `/root/ColumnSample` | `columns` / `./columnKey='${columnKey}'` | source, schemas=F, tables=`TABLES_INPUT`, limit=`100` |
| `Catalog usage: S` | type in PLATFORM_TYPES, not ebx, `usage` offered | usage / INBOUND feed, **createIfMissing=false** | `/root/Asset` | `items` / `./assetKey='${assetKey}'` | source (+ schemas=F for BI) |
| `Catalog lineage: S` | type in PLATFORM_TYPES, `lineage` offered | lineage / INBOUND feed | `/root/LineageEdge` | `edges` / `./edgeKey='${edgeKey}'` | source (+ schemas=F for BI) |
| `Catalog jobs: S` | BI type, `refreshes` offered | refreshes / INBOUND feed | `/root/Job` | `jobs` / `./namespace='${namespace}' and ./name='${name}'` | source, schemas=F |
| `Catalog jobs: S / runs` | created together with the jobs flow | refreshes / child | `/root/Run` | collectionPath `runs`, link `./job`, key `./externalRunId` | — |
| `Catalog access grant: S` | `execute` offered **and** `grantSql` not blank | execute / OUTBOUND | `/root/AccessRequest` | — | sql = `accessSql(grantSql)` |
| `Catalog access revoke: S` | `execute` offered, `grantSql` not blank **and** `revokeSql` not blank | execute / OUTBOUND | `/root/AccessRequest` | — | sql = `accessSql(revokeSql)` |

Descriptions written on each mapping:
- Scan: "Inventories the tables, views and columns of source S into the Data catalog (Asset and Column)."
- Profile: "Daily column statistics … (one ProfileSnapshot per column and day)."
- Sample: "Sampled values of the text columns … (one ColumnSample per column; the values are blanked once classified)."
- Usage: "Reads of the last 30 days per asset … (popularity ranking)."
- Lineage: one text per platform (BI: Power Query / DAX / reports / dataflows; ebx: "Foreign keys between the tables of the data models … origin PLATFORM"; others: "Column lineage of the last 30 days … Snowflake ACCESS_HISTORY, Databricks system.access.column_lineage").
- Jobs: "Refresh history of the semantic models and dataflows …".
- Grant and revoke: "Opens the access approved on a request…" and "Closes an expired or revoked access…".

`accessSql(template)`: trims the template, then replaces `${asset}` with `${./asset|lookup(/root/Asset,./assetKey,./qualifiedName)}` and `${user}` with `${./dbUser}`.

**Rules** (source → target [transformation] policy):

- Scan (Asset, 12 rules): `source → ./source` IF_EMPTY; `assetKey → ./assetKey` IF_EMPTY; `qualifiedName → ./qualifiedName` ALWAYS; `schema → ./schemaName [nullifempty]` ALWAYS; `name → ./physicalName` ALWAYS; `kind → ./kind` ALWAYS; `remarks → ./description` IF_EMPTY; `rowCount → ./rowCount` ALWAYS; `url → ./url` ALWAYS; `scannedAt → ./lastSeen` ALWAYS; `scannedAt → ./firstSeen` IF_EMPTY; `[constant(ACTIVE)] → ./status` ALWAYS; (2026-10-17) `columnsComplete → ./columnsComplete` ALWAYS and `scannedAt → ./columnsScannedAt` ALWAYS (flows created before learn the two rules from the flow edit at the next start or when the source is saved).
- Scan columns (Column, 12 rules): `name` ALWAYS; `columnKey` IF_EMPTY; `position`, `dataType`, `nativeType`, `nullable`, `primaryKey`, `expression` ALWAYS; `remarks → ./description` IF_EMPTY; `scannedAt → ./lastSeen` ALWAYS; `scannedAt → ./firstSeen` IF_EMPTY; `constant(ACTIVE) → ./status` ALWAYS; (1.7.0) `referencedTable → ./referencedTable` and `referencedColumn → ./referencedColumn` ALWAYS: the relation the source declares on the column, sent by the database (JDBC), EBX and Salesforce scans of Connectors 1.6.0; a null sent by the scan clears the field, so a relation dropped at the source is dropped in the catalog (flows created before learn the two rules from the flow edit at the next start or when the source is saved). `Column.lastSeen` is written by this rule only, with the scan's own time, for the columns the scan returns.
- Profile (ProfileSnapshot, 19 rules, all ALWAYS except `./column` and `./profileDate`, the primary key, which are IF_EMPTY): `columnKey → ./column [lookup(/root/Column,./columnKey,./columnKey)]`; `assetKey → ./asset [lookup(/root/Asset,./assetKey,./assetKey)]`; then `columnKey`, `profiledAt`, `profileDate`, `rowCount`, `nullCount`, `nullRate`, `distinctCount`, `uniqueRate`, `minValue`, `maxValue`, `meanValue`, `minLength`, `maxLength`, `avgLength`, `method`, `sampleSize`, each to the field of the same name. No rule writes `stdDev` or `runId`.
- Sample (ColumnSample, 7 rules, all ALWAYS): `columnKey → ./columnKey`; `columnKey → ./column [lookup Column]`; `assetKey → ./asset [lookup Asset]`; `sampledAt`; `sampleSize`; `valuesText → ./values`; `constant(false) → ./processed`.
- Usage (Asset, 1 rule): `queryCount30d → ./queryCount30d` ALWAYS.
- Lineage (LineageEdge, 13 rules): `edgeKey` IF_EMPTY (the primary key); `fromAssetKey → ./fromAsset [lookup Asset]`, `fromColumnKey → ./fromColumn [lookup Column]`, `toAssetKey → ./toAsset`, `toColumnKey → ./toColumn` (all ALWAYS); `transformationType` and `transformation`, ALWAYS for BI and IF_EMPTY otherwise; `confidence` IF_EMPTY; `origin` IF_EMPTY; `seenAt → ./lastSeen` ALWAYS; `seenAt → ./firstSeen` IF_EMPTY; `constant(true) → ./active` ALWAYS; `constant(90) → ./confidence` IF_EMPTY.
- Jobs (Job, 6 rules): `namespace`, `name` ALWAYS; `orchestrator` IF_EMPTY; `assetKey → ./asset [lookup(/root/Asset,./assetKey,./assetKey)]` ALWAYS; `lastRunAt`, `lastRunStatus` ALWAYS.
- Jobs / runs (Run, 6 rules): `externalRunId`, `startedAt`, `endedAt`, `status`, `message` ALWAYS; `constant(powerbi) → ./producer` IF_EMPTY.

**Natural keys (audit D-07).** A foreign key to an asset or a column holds its key (`assetKey`, `columnKey`), so the lookups return the key itself (`CatalogFlows.ASSET_LOOKUP` = `lookup(/root/Asset,./assetKey,./assetKey)`, `COLUMN_LOOKUP` = `lookup(/root/Column,./columnKey,./columnKey)`); going through the table leaves the foreign key empty for a key the catalog does not know. Flows created before are rewritten in place by `CatalogFlows.ensure` at each start: `upgradeLegacyLookups` replaces the `./id` lookups in the rules and inputs of the profile, sample, lineage, jobs and access grant/revoke flows, and `upgradeKeyPolicies` turns the ALWAYS rules on `./column` and `./profileDate` (profile) and `./edgeKey` (lineage) into IF_EMPTY. Logged: `source S: N rule(s) or input(s) of its flows now look assets and columns up by their natural key (audit D-07)`.

#### 2.2.5 What each source kind contributes (the operations are implemented in ebx-connectors; context only)

| Connector type | Flows created by the catalog | Notes from the operation contracts |
|---|---|---|
| JDBC family (`jdbc`, `h2`, `postgresql`, `mysql`, `oracle-database`, `sql-server`, `azure-sql`) | scan + columns, profile, sample, access grant/revoke | `DatabaseMetaData` walk; one aggregate `SELECT` per table (`method=FULL_SCAN`); sample reads text columns only |
| `snowflake`, `databricks` | the JDBC set + usage + lineage | usage/lineage from `ACCOUNT_USAGE.ACCESS_HISTORY` / `system.access.*` (GUIDE §5.6) |
| `powerbi` | scan + columns, usage, lineage, jobs + runs (no profile, no sample, no access) | schema filter = workspaces |
| `ebx` | scan + columns, profile, sample, lineage (no usage, no access) | lineage = foreign keys of the models (origin PLATFORM). Profile computed by ON EBX on the records read (`RecordProfiler`, `method=SAMPLE`) |
| `kafka` | scan + columns, profile, sample | topics as `TOPIC` assets, fields inferred from messages; profile by `RecordProfiler` |
| `collibra` | none per source; four instance-level flows (§2.8) | — |
| REST APIs, queues, other types | none (no `catalog` operation) | warning logged |

**Non-SQL profiling metrics** (`RecordProfiler` in ebx-connectors, for reference). Let n be the number of records read.
- `rowCount` = the source count if it is greater than n, otherwise n.
- `nullRate` = (n − nonNull)/n, rounded to 4 decimals. `nullCount` = round(nullRate × rowCount).
- `distinctCount` = number of distinct values, capped at 100,000. `uniqueRate` = distinct/nonNull.
- min and max are numeric for INTEGER/DECIMAL, lexical otherwise, and not computed for BOOLEAN, BINARY or JSON. Each is cut to 500 characters.
- `meanValue` is computed for numeric columns only.
- `minLength`, `maxLength` and `avgLength` are computed for STRING only.
- `method=SAMPLE` and `sampleSize=n`.

#### 2.2.6 Helper accessors

- `flowIds(repository, sourceId)` returns the ids of the scan and profile flows. Nothing calls it (dead code).
- `profileFlow(...)` is used by `AssetPanes`. `sampleFlow(...)` is used by `TagReviews.sampleFlow`.
- `connectorType` returns the lower-cased `type`, or "" when the connector row is missing.

#### 2.2.7 `SourceTrigger` (on `/root/Source`, property `enabled`, default "true")

- `handleAfterCreate`: calls `CatalogFlows.ensure` with the session of the transaction. The source's `active` flag is **not** checked.
- `handleAfterModify`: calls `ensure` only when one of `connector`, `schemaFilter`, `grantSql` or `revokeSql` changed.
- It never blocks the write, because `ensure` never throws. Its result string is discarded.

#### 2.2.8 `CollibraFlows.ensure` (startup)

The connector id comes from `-Debx.catalog.collibra.connector` (default `Collibra`).
- If the Connectors dataset is missing, it returns 0.
- If the connector is missing, it logs at info level and returns 0.
- If the connector's type is not `collibra`, it logs a warning ("…is of type X, not collibra") and returns 0.
- A flow is created only when its label is missing. Constants: `CONNECTOR_PROPERTY` and `DEFAULT_CONNECTOR`.

| Label | Op / dir | Target | Inputs | Rules |
|---|---|---|---|---|
| `Catalog glossary: <C>` | terms / INBOUND feed, items `items`, key `./code='${code}'` | `/root/GlossaryTerm` | community="" (null), domain="" (null), limit=1000 | `code→./code` IF_EMPTY; `name→./label [trim\|left(120)]` ALWAYS; `definition→./definition [left(4000)]` ALWAYS; `description→./definition [left(4000)]` IF_EMPTY; `status→./status [map(Accepted=APPROVED;Approved=APPROVED;Obsolete=DEPRECATED;Rejected=DEPRECATED;*=DRAFT)]` ALWAYS; `domain→./domain [lookup(/root/Domain,./label,./code)]` IF_EMPTY |
| `Catalog publish assets: <C>` | upsert / OUTBOUND | `/root/Asset` | — | `./qualifiedName→name`; `./businessName→displayName`; `./physicalName→displayName`; `./kind→type [map(TABLE=Table;VIEW=Table;MATERIALIZED_VIEW=Table;REPORT=Report;DASHBOARD=Report;SEMANTIC_MODEL=Data Set;DATAFLOW=Data Set;MODEL=Data Set;TOPIC=Data Set;FILE=File;API=System;*=Data Set)]`; `./source→domain`; `./status→status [map(ACTIVE=Accepted;DEPRECATED=Obsolete;DELETED=Obsolete;*=Candidate)]`; `./description→attributes.description`; `./url→attributes.url` (all ALWAYS) |
| `Catalog publish columns: <C>` | upsert / OUTBOUND | `/root/Column` | — | `./name→name`; `./name→displayName`; `constant(Column)→type`; `./asset→parent [lookup(/root/Asset,./assetKey,./qualifiedName)]`; `./asset→domain [lookup(/root/Asset,./assetKey,./source)]`; `./nativeType→attributes.dataType`; `./dataType→attributes.dataType`; `./description→attributes.description`; `./expression→attributes.note [left(4000)]`; `./glossaryTerm→term [lookup(/root/GlossaryTerm,./code,./label)]` |
| `Catalog publish lineage: <C>` | relate / OUTBOUND | `/root/LineageEdge` | — | `./fromColumn→source [lookup Column columnKey→name]`; `./fromAsset→sourceParent [lookup Asset assetKey→qualifiedName]`; `./fromAsset→sourceDomain [lookup Asset assetKey→source]`; the same three rules for `to…` → `target`, `targetParent`, `targetDomain` |

The outbound flows are never triggered automatically. They run on demand. Columns and lineage flows created before the natural keys are rewritten at startup by `CatalogFlows.upgradeLegacyLookups` (`./id` lookups → `./assetKey` / `./columnKey`).

---

### 2.3 Profiling and drift (`ProfileSnapshotTrigger` on `/root/ProfileSnapshot`)

Each run of the profile flow writes one snapshot per column per calendar day. The primary key is (`column`, `profileDate`); the flow finds the day's row by `columnKey` + `profileDate`. A same-day re-run modifies that day's snapshot.

#### 2.3.1 Events

| Event | Condition | Action |
|---|---|---|
| beforeCreate | `enabled` | `assess` (drift computation on the new row) |
| beforeModify | `enabled` and one of `nullRate`, `rowCount`, `distinctCount`, `meanValue` changed | `assess`, excluding the row itself from the history |
| afterCreate | `enabled` | `propagate` |
| afterModify | `enabled` and one of `driftFlag`, `nullRate`, `distinctCount`, `profiledAt` changed | `propagate` |

#### 2.3.2 Drift computation (`assess`)

- **History**: snapshots of the same `column` from days strictly before the snapshot's `profileDate`, most recent first, at most **7**. They are read by primary key (`column`, day), one day at a time, from the day before `profileDate` (or the day of the column's `lastProfiledAt` when that is earlier) back over `ebx.catalog.drift.historyDays` days (default **400**); a column never profiled has none. With `historyDays = 0` the history is the former request over the whole history: `./column=… and date-less-than(./profileDate, day)`, sorted by `profileDate` descending. Same-day rows are therefore never part of the history. There is no history when `column` or `profileDate` is null.
- **No history**: `driftFlag=false`, `driftReason=null`, `driftScore=0`.
- **Baseline**: the average over the history rows that have both `nullRate` ≥ 0 and `rowCount` ≥ 0. `distinct` is averaged as max(0, value). `mean` is averaged only over rows that have one. If no row qualifies, only `driftFlag=false` is set (reason and score are left as they are).
- `last` = the most recent history row. Its figures are used only in the reason text.
- **Thresholds** are system properties `ebx.catalog.drift.<name>`. An unparsable value falls back to the default:

| property | default | used for |
|---|---|---|
| nullRateDelta | 0.05 | absolute change of the null rate |
| ratio | 3 | multiplicative change of the null rate and of the distinct count |
| rowsDrop | 0.5 | now/base row ratio at or below which a drop is flagged |
| rowsRise | 3 | now/base row ratio at or above which a rise is flagged |
| meanShift | 0.5 | relative change of the mean |

- **Rules** (any one flags drift). Score = the maximum of the per-rule scores:
  1. **Null rate**: `now ≥ 0`, `base ≥ 0`, `|now − base| ≥ nullRateDelta`, **and** (`base = 0` or `now/base ≥ ratio` or `base/max(now,1e-9) ≥ ratio`). Reason: `null rate <last%> → <now%>` (percent with 2 decimals, trailing zeros stripped). Score: `|now − base|`, an absolute value, not a relative one.
  2. **Rows**: `now ≥ 0`, `base > 0` and (`now/base ≤ rowsDrop` or `≥ rowsRise`). Reason: `rows <last> → <now>`. Score: `|now − base|/base`.
  3. **Distinct**: `now ≥ 0`, `base > 0`, `|now − base| ≥ 10` (a fixed value, not configurable) **and** (`now/base ≥ ratio` or `base/max(now,1) ≥ ratio`). Reason: `distinct values <last> → <now>`. Score: relative change.
  4. **Mean**: both means known, `base ≠ 0` and `|now − base|/|base| ≥ meanShift`. Reason: `mean <last> → <now>`. Score: relative change.
- **Written values**:
  - `driftFlag` = at least one reason.
  - `driftScore` = score rounded to 2 decimals (HALF_UP).
  - `driftReason` = the reasons joined with `; `, or null. When `method = SAMPLE`, the suffix ` (on a sample of <sampleSize|?> records)` is appended.

#### 2.3.3 Propagation to the column and the drift alert (`propagate`)

- Nothing happens when the column is not found.
- Nothing happens when the snapshot's `profileDate` is before the start of the day of the column's `lastProfiledAt`, so an older snapshot never overwrites newer figures.
- The column gets:
  - `lastProfiledAt` = snapshot `profiledAt`;
  - `lastNullRate` = `nullRate`;
  - `lastDistinctCount` = `distinctCount`;
  - `driftFlag`;
  - `driftReason` = the snapshot reason when there is drift, null otherwise.
- **On drift**, an alert is created with `CatalogAlerts.create`:
  - kind `DRIFT`;
  - severity `CRITICAL` when `driftScore ≥ 1` or the column has downstream impacts, `WARNING` otherwise;
  - asset and column of the snapshot;
  - title `Drift on <qualifiedName>.<column>: <reason>`;
  - message `Data drift on <label>: <reason> (profile of yyyy-MM-dd).`, followed by `\nDownstream:\n<Lineage.describe>` when there are impacts;
  - recipients = `Lineage.recipients(impacts)`;
  - occurrence = the snapshot's `profileDate` (`yyyy-MM-dd`), so a same-day re-profile finds the alert already raised and creates none.
- Impacts come from `Lineage.downstreamOfColumn`. Unlike `ColumnTrigger`, there is no fallback to asset-level edges.

Drift is computed only against earlier days. A same-day re-profile recomputes it against the same baseline.

---

### 2.4 Type-change impact (`ColumnTrigger` on `/root/Column`)

Both handlers act only when `enabled` is true and `dataType` changed with non-null before and after values that differ. A first scan that sets the type from null does nothing.

- **beforeModify**: `previousDataType` = the old value, `dataTypeChangedAt` = now.
- **afterModify**:
  - The impacts are `Lineage.downstreamOfColumn(column)`. If there are none and the asset exists, the code falls back to `Lineage.downstreamOfAsset(asset)`.
  - Message: `Column <qualifiedName>.<name> changed from <before> to <after>[ (<nativeType>)].`, followed by either `\nNo downstream dependency is recorded in the catalog.` or `\nDownstream, may break:\n<describe>`.
  - Alert: kind `TYPE_CHANGE`, severity `CRITICAL` when there are impacts and `WARNING` otherwise, title `Type change on <label>: <before> → <after>`, recipients = owners, stewards and experts of the impacted assets. With no impacts there are no recipients. Occurrence `<before>><after>|<day>`: a scan replayed the same day raises the change once.

---

### 2.5 Lineage

#### 2.5.1 OpenLineage ingestion (`OpenLineageImporter`)

Constructor: finds the dataset `DataCatalog`/`DataCatalog`. `importEvents(body, dryRun)`:
- If the dataset is missing, the report error is `Dataset DataCatalog not found`.
- Accepted bodies: a JSON array of events, `{"events":[…]}`, or a single event.
- An element that is not an object or has no `job` gets the error `Not a RunEvent (no job): <first 120 chars>` and is not counted.
- **One transaction per event**, with all privileges. A dry run throws `DryRunRollback` at the end of the procedure, and that failure is not reported as an error. Any other failure adds `<namespace>/<name>: <message>` to `errors`, and the other events are still processed.

**Report** (`Report.toJson`): `dryRun`, `events`, `declarations`, `jobs`, `runs`, `edges`, `edgesRetired`, `assetsCreated`,
`columnsCreated`, `sourcesCreated`, `assetsRefreshed`, `errors[]`, `details[]`.

**Per event (`importOne`)**:
- `eventType` = upper-cased `eventType`, default `OTHER`. `eventTime` is parsed as ISO `OffsetDateTime`, then as `LocalDateTime` in the server time zone, otherwise null.
- **Declared (JobEvent)** = no `run` **and** no `eventType`. For a declaration, `seenAt = null`.
- An empty `job.name` throws `job.name is required`, which fails that event.
- **Job**: matched by `namespace` + `name` (exact).
  - Declaration: `declarations++`. If the job is unknown and the event has no inputs and no outputs, the detail `nothing to retire: job ns/name is unknown` is added and processing stops.
  - The code sets `namespace`, `name` and `orchestrator` (see the table below).
  - For a run event only: `lastRunAt` = eventTime (if parsed) and `lastRunStatus` = `runStatus(eventType)`.
  - `description` = `job.facets.documentation.description` (cut to 2000). `sourceCodeLocation` = `job.facets.sourceCodeLocation.url` (cut to 1000).
  - Created or modified, then `jobs++`. Writing the job fires `JobTrigger`.
- **Run** (when `run.runId` is present): matched by `job` + `externalRunId`.
  - `startedAt` = eventTime when the run is new, `startedAt` is null, or the event is `START`.
  - `endedAt` = eventTime for COMPLETE, FAIL or ABORT.
  - `status` = `runStatus`. `producer` is cut to 500 characters. `message` = `run.facets.errorMessage.message`, cut to 2000.
  - Then `runs++`.
- **Datasets**: each input and output is resolved to an asset (`assetByName`). Its `facets.schema.fields[]` (`name`, `type`) are resolved to columns.
- **Column lineage**: for each output, `facets.columnLineage.fields.<field>`:
  - The target column is resolved or created.
  - For each `inputFields[]` item, the source asset is resolved from its `namespace`/`name` and the source column from its `field`.
  - The type starts from the legacy `transformationType`. For each `transformations[]` item, the type becomes `subtype`, else `type`, and a non-empty `description` replaces the description, so the last item wins.
  - One edge is written, and the output is marked column-level.
- **Asset-level edges**: an output with no column-level edge gets one edge from each resolved input asset, with type `UNKNOWN`.
- **Declaration**: `retireEdges` sets `active=false` on every active edge of the job that this event did not touch, with `edgesRetired++` and the detail `N edge(s) of job X retired`.
- **Freshness**: for a run event with `eventType=COMPLETE` and a parsed eventTime, `Freshness.refreshed(output, eventTime)` runs on each output. `assetsRefreshed++` when the asset's `lastRefreshedAt` is ≥ eventTime afterwards, including when `JobTrigger` already moved it.

**Asset resolution (`assetByName`)**:
- An empty name returns null.
- The source is found by `lineageNamespace = namespace` (exact match), unless the namespace is empty.
- When a source was found, each spelling (exact, UPPER, lower) is first looked up by primary key, `<sourceId>:<name>` (the key the scan gives the same table).
- Otherwise candidate names are tried in order: exact, UPPER, lower, each as `./qualifiedName=` and restricted to that source when one was found. Without a matching source, any source can match.
- (2026-10-17) A match on a run event no longer changes `Asset.lastSeen`, and a column found on a run event (schema facet, column lineage) no longer changes `Column.lastSeen`: only a scan moves them (a run event used to stamp every column the landing load named, the vanished ones included). A row created from an event still gets `lastSeen = eventTime`. A declaration changes nothing.
- **Not found**: the asset is created in the resolved source, or in a source created for the namespace:
  - `kind = kindFor(namespace)`;
  - `schemaName` = text before the last `.` (null when there is no dot);
  - `physicalName` = text after the last dot;
  - `qualifiedName` = the name;
  - `assetKey = <sourceId>:<name>`;
  - `description` = "Discovered from OpenLineage events; not scanned yet.";
  - `status = ACTIVE`;
  - `firstSeen` and `lastSeen` = eventTime, or **now** when it is null, which includes declarations.
  - Then `assetsCreated++` and the detail `asset created: …`.

**Source creation for an unknown namespace (`source`)**:
- id = `OL_` + the namespace with non-alphanumeric runs replaced by `_`, leading and trailing `_` stripped, upper-cased. When the id is longer than 40 characters, it becomes the first 32 characters + the hex `hashCode` of the namespace. When it is just `OL_`, it becomes `OL_UNKNOWN`. An existing row with that id is reused.
- Other fields:
  - `label` = the namespace (cut to 120), or `OpenLineage (no namespace)`;
  - `platform = platformFor(namespace)`, `environment = PROD`;
  - `lineageNamespace` = the namespace (cut to 500), or null;
  - `description` = "Created from OpenLineage events for namespace X; set the connector and scan it to complete the inventory.";
  - `lastScanStatus = NEVER`, `active = true`.
- Then `sourcesCreated++`. `SourceTrigger` runs and creates no flow, because there is no connector.

**Column resolution (`column`)**:
- An empty name returns null.
- The column is matched by `asset` + `name`, trying exact, UPPER, then lower, each first by primary key `<assetKey>.<name>`. An existing column is **not** updated.
- **Not found**: the column is created with:
  - `columnKey = <assetKey>.<name>` (the primary key);
  - `dataType = normalisedType(type)` and `nativeType` = the type cut to 255, when a type is given;
  - `description` = "Discovered from OpenLineage events; not scanned yet.";
  - `status = ACTIVE`;
  - `firstSeen` and `lastSeen` = eventTime, or now.
  - Then `columnsCreated++`.

**Edge upsert (`edge`)**:
- Match: by primary key `edgeKey` = `<fromColumn key | fromAsset key>` + `>` + `<toColumn key | toAsset key>` (`CatalogKeys.edgeKey`). This is the key the platform lineage flows use, so both origins converge on one row.
- `edgeKey` is written when the edge is created.
- `fromAsset`, `fromColumn`, `toAsset`, `toColumn` and `job` are always written, so an existing edge is re-attached to this job. `run` is written when present.
- `transformationType` is written unless it is `UNKNOWN` on an existing edge. `transformation` is written when the description is non-empty (cut to 4000).
- **Origin and confidence**:
  - Run event: `origin = OPENLINEAGE`, `confidence = 100`. This applies whatever the previous origin was, including MANUAL, PLATFORM and DECLARED.
  - Declaration: `origin = DECLARED`, `confidence = 90`, unless the existing origin is `OPENLINEAGE` or `PLATFORM` (a declaration never downgrades).
- `active = true` is always written, which reactivates a retired edge.
- `firstSeen` is written when the edge is new or the field is null. `lastSeen` is written for a run event, or when the edge is new or the field is null. For both, the value is eventTime, or now.
- Then `edges++`.

**Mapping tables**:

| `runStatus(eventType)` | START, RUNNING → RUNNING; COMPLETE; FAIL; ABORT; anything else → OTHER |
|---|---|

| `platformFor(namespace)` (lower-cased prefix) | Source.platform |
|---|---|
| snowflake | SNOWFLAKE |
| databricks, dbfs | DATABRICKS |
| bigquery | BIGQUERY |
| postgres | POSTGRESQL |
| oracle | ORACLE |
| sqlserver, mssql | SQLSERVER |
| mysql | MYSQL |
| h2 | H2 |
| sap | SAP |
| salesforce | SALESFORCE |
| ebx | EBX |
| kafka | KAFKA |
| s3, gs, abfs, wasb, sftp, file, hdfs | FILES |
| powerbi, tableau, looker, qlik | BI |
| other | OTHER |

`kindFor`: BI → DASHBOARD, KAFKA → TOPIC, FILES → FILE, everything else → TABLE.

`orchestrator(producer, namespace, job)`: the hint is `producer + namespace + job.facets.jobType.integration`, lower-cased. The first match wins: contains `dbt` → DBT; `airflow` → AIRFLOW; `talend` → TALEND; `spark` → SPARK; `ebx` → EBX; `sql` → SQL; otherwise OTHER. The importer never produces `POWERBI`; only the Power BI jobs flow does.

`transformationType(type)` (upper-cased, "contains" test, first match): IDENTITY → IDENTITY; AGGREG → AGGREGATION; JOIN → JOIN; FILTER or CONDITION → FILTER; TRANSFORM, INDIRECT, GROUP, WINDOW or SORT → TRANSFORMATION; otherwise UNKNOWN.

`normalisedType(type)` (upper-cased, "contains", first match): CHAR/TEXT/STRING → STRING; INT/LONG → INTEGER; DEC/NUM/FLOAT/DOUBLE/REAL → DECIMAL; BOOL → BOOLEAN; TIMESTAMP/DATETIME → TIMESTAMP; DATE → DATE; TIME → TIME; JSON/VARIANT → JSON; BIN/BLOB → BINARY; otherwise OTHER. Side effect of the "contains" test: `INTERVAL` or `POINT` become INTEGER.

Text truncation (`cut`): a value longer than the maximum is cut to max−1 characters followed by `…`.

#### 2.5.2 Platform lineage and declared lineage

- `PLATFORM` edges come from the `Catalog lineage: S` flow (§2.4): key `edgeKey`, default confidence 90, origin from the feed.
- `DECLARED` edges come from OpenLineage JobEvents that ebx-connectors sends when a mapping is declared (§5.1).

#### 2.5.3 Downstream walk (`Lineage`)

Constants: `MAX_DEPTH = 4` and `BATCH = 40` frontier keys per XPath request.

- `downstreamOfColumn(dataset, column)` and `downstreamOfAsset(dataset, asset)` walk without a limit (`Integer.MAX_VALUE`).
- `downstream(dataset, columns, assets, limit)` walks breadth-first, one level per depth, from 1 to 4:
  - Column frontier: `(./fromColumn='k1' or …) and ./active=true`.
  - Asset frontier: `(./fromAsset='k1' or …) and osd:is-null(./fromColumn) and ./active=true`. Only asset-level edges are followed.
  - Each target is de-duplicated with the key `toAsset.toColumn`. The start points are pre-seeded in that set, so they are never listed.
  - An edge whose target asset does not exist is skipped.
  - An impact on a column continues the walk through column edges. An impact on an asset only continues through asset-level edges.
  - Each impact records its depth, which is the shortest depth.
  - The walk stops as soon as `limit` impacts are collected, so the result may be incomplete. Lookups are cached per table and primary key (asset key, column key).
- `Impact.label()` = `qualifiedName`, or `qualifiedName.columnName`.
- `recipients(impacts)` collects `owner`, `steward` and `technicalExpert` of each impacted asset. Each code is turned into the Person's `email`, else the code itself (`People.Cache.contact`), trimmed, de-duplicated in order and joined with `, `.
- `describe(impacts)` builds one line per impact: `• <label>`, followed by ` (owner: <Person displayName or code>)` when an owner is set and ` — indirect, N hops` when depth > 1. Lines are joined with `\n`.

---

### 2.6 Alerts

#### 2.6.1 Creation (`CatalogAlerts.create`, inside the calling transaction)

Fields written:
- `kind`, `severity`;
- `alertKey` = `kind|subject|occurrence` (`CatalogKeys.alertKey`): subject = the column key, else the asset key, else the output port; occurrence given by the caller (DRIFT: profile date `yyyy-MM-dd`; TYPE_CHANGE: `<before>><after>|<day>`; SLA: the port's last publication instant, or `NEVER`; ACCESS: `request <id>|<responsible>|<route>`, plus `|<resumeId>` for route EXTERNAL_LINK). A key over 1200 characters is cut and ends with `#` and 16 hex digits of its SHA-256 (`CatalogKeys.fit`);
- `asset` and `column` (their primary keys, or null);
- `title` (cut to 255 with `…`), `message` (cut to 4000), `recipients` (null when empty, cut to 1000);
- `status = NEW`, `createdAt = now`.

It does not send anything. When an alert with that key already exists, `create` returns it and writes nothing: the same event raised twice is one alert, dispatched once.

| Kind | Produced by | Severity |
|---|---|---|
| TYPE_CHANGE | `ColumnTrigger` | CRITICAL with impacts, otherwise WARNING |
| DRIFT | `ProfileSnapshotTrigger` | CRITICAL when score ≥ 1 or impacts exist, otherwise WARNING |
| ACCESS | `Stewardship.notifyByAlert` (routing, external links) | INFO |
| SCHEMA_CHANGE, OTHER | not produced by the backend (only by the demo scripts) | — |

#### 2.6.2 Dispatch (`AlertTrigger` on `/root/Alert`, property `enabled`)

`handleAfterCreate` acts only when status is `NEW`. It launches the publication given by `-Debx.catalog.alertWorkflow` (default `CatalogAlertDispatch`) with these inputs:
- `mappings = "Catalog alert: ChatWebhook"` (the constant `ALERT_FLOW_LABEL`);
- `dataspace`, `dataset`;
- `xpath = /root/Alert[./alertKey='<alert key>']` (`CatalogKeys.recordXPath`, quotes doubled).

The label is `Alert: <title>`. On success, the alert's `status` becomes `DISPATCHED` and `workflowInstance` gets the process key. Any exception is logged as a warning (`alert <alert key> not dispatched (publication 'X', …): …`), and the alert stays `NEW`. `handleBeforeCreate` gives an alert created without a key (by hand, by a REST client) `kind|subject|<creation instant>` (`KeyDefaults`).

#### 2.6.3 Alert flow (`CatalogFlows.ensureAlertFlow`, startup)

- The connector comes from `-Debx.catalog.alertConnector` (default `ChatWebhook`). When it is missing, the code logs at info level and does nothing. Nothing is done either when the label already exists.
- **Outbound** `Catalog alert: ChatWebhook`, op `notify`, target `/root/Alert`:
  - inputs `text=${./message}` and `title=${./title}` (`notify` declares `text` as required, so a MappingInput is needed);
  - rules `./title → title` and `./message → text`.
- **Inbound twin** `Catalog alert: ChatWebhook (answer)`, op `notify`: rule `constant(SENT) → ./status`.
- The alert status lifecycle as written by code: `NEW → DISPATCHED` (trigger) → `SENT` (answer mapping). No backend code writes `FAILED`, `ACKNOWLEDGED`, `sentAt`, `acknowledgedBy` or `acknowledgedAt`.

---

### 2.7 Freshness (`Freshness`, `JobTrigger`)

- `refreshed(context, asset, when)`:
  - Returns false when the asset or date is null, or when the asset is no longer found (it re-reads the asset).
  - Moves `Asset.lastRefreshedAt` **only forward**: it writes only when the current value is null or `when` is strictly after it.
  - Then updates every `DataProduct` whose `assets` list contains the asset key. On each product, `lastRefreshedAt` moves forward only. All products are read on every call.
  - Returns true when the asset's date moved.
- `refreshedSince(asset, when)`: re-reads the asset and returns true when `lastRefreshedAt ≥ when`.
- `jobCompleted(context, job)`:
  - Does nothing unless `lastRunStatus = COMPLETE` and `lastRunAt` is set.
  - Targets = `job.asset` plus the `toAsset` of every active edge of the job.
  - Calls `refreshed(target, lastRunAt)` on each. Returns the number of dates that moved.
- **`JobTrigger`** (on `/root/Job`, property `enabled`):
  - afterCreate: always calls `jobCompleted`.
  - afterModify: calls it when `lastRunAt`, `lastRunStatus` or `asset` changed.
  - Exceptions are logged as a warning (`job N: last refresh of its assets not set: …`) and never block the write.
- A scan never refreshes anything. START, FAIL, ABORT and declarations refresh nothing.

---

### 2.8 Classification

#### 2.8.1 Sampling and the entry point (`ColumnSampleTrigger` on `/root/ColumnSample`, property `enabled`)

- Triggers on afterCreate, and on afterModify when `values` changed.
- Nothing happens when `enabled` is false or `values` is blank (already blanked).
- The column is resolved from `ColumnSample.column`.
  - If it is missing, the summary is "column not found in the catalog (scan the source first)".
  - Otherwise `values` is split on `\n` and `Tagging.classify` runs.
- The row is then updated: `values=null`, `processed=true`, `summary` = the classification summary (cut to 999 characters when longer than 1000).

#### 2.8.2 `Tagging.classify(context, dataset, column, values)`

1. Values are trimmed and blanks are dropped. `LlmTagging.remember(column, values)` keeps the reduced values in memory (see §8.4).
2. **Pattern pass**: runs only when at least one value remains. For each tag that is **active** and has a non-blank `detectionPattern`:
   - An invalid regex is skipped.
   - `matched` = values where `Pattern.matcher(v).matches()` (full match). `rate = matched*100/values.size()` (integer division).
   - `threshold` = `detectionThreshold`, or 80 when it is null.
   - A candidate is created when `matched > 0` and `rate ≥ min(threshold,100)/2` (integer division): origin `REGEX`, confidence = rate, evidence `<rate>% of <n> sampled values match the pattern; e.g. <mask(first match)>`.
3. **Name pass**: the column name is lower-cased and each hint group is tested for a **substring** match (`NAME_HINTS`). The first matching token of a group wins:

| Tag | tokens |
|---|---|
| EMAIL | email, e_mail, mail, courriel |
| PHONE | phone, tel, telephone, mobile, gsm |
| IBAN | iban, bank_account, rib |
| CARD_NUMBER | card_number, cardnumber, pan, credit_card, carte |
| NIR | nir, ssn, social_security, secu |
| SALARY | salary, salaire, wage, pay, compensation, bonus |
| DATE_OF_BIRTH | birth, naissance, dob |
| PERSON_NAME | first_name, last_name, firstname, lastname, full_name, surname, nom, prenom |
| POSTAL_ADDRESS | address, adresse, street, rue, zip, postal, city, ville |
| IP_ADDRESS | ip_address, ipaddr, client_ip |
| HEALTH | diagnos, health, medical, sante |
| SECRET | password, passwd, secret, token, api_key, apikey |

   The tag must exist (by code) and be active.
   - No candidate yet for that tag: a new candidate with origin `NAME`, confidence **60**, evidence `column name contains "<token>"`.
   - A pattern candidate already exists: its confidence is raised by 10 (capped at 100), its origin stays `REGEX`, and `; column name contains "<token>"` is appended to its evidence.
4. **No candidate at all**: the column is queued for the language model only when it has no tag (`LlmTagging.enqueue`). The summary is `no new suggestion[; queued for the language model]`.
5. Otherwise `Tagging.write` runs. Summary: `no new suggestion` or `N suggestion(s), M applied automatically`, plus `, K rejected before and not proposed again`.

#### 2.8.3 Writing suggestions (`Tagging.write`) and the rejection memory

For each candidate:
- **Skip** when the column already has the tag.
- **Skip** when an *open* suggestion exists for (column, tag). Open means any status other than REJECTED: PENDING, ACCEPTED or APPLIED.
- **Rejection memory**: take the REJECTED suggestion of (column, tag), read by primary key (one row per column and tag). When `confidence < rejectedConfidence + resuggestDelta`, the candidate is skipped and counted as kept-rejected. `resuggestDelta` = `-Debx.catalog.tagging.resuggestDelta`, default **20**, and 20 when unparsable.
- **Auto-apply** requires all of these: no previous rejection, the tag's `autoApply = true`, origin `REGEX`, and `confidence ≥ threshold` (threshold 80 when null).
- **Re-suggestion evidence** (when a rejection exists): `Suggested again: rejected[ on yyyy-MM-dd][ by <decidedBy>] at <rejConf>% confidence, now <conf>%. <evidence>`, cut to 1999 characters when longer than 2000.
- **Row written**: a new row, or, after a rejection, the rejected row itself, reopened (`decidedBy`, `decidedAt`, `decisionComment` and `onBehalfOf` cleared):
  - `column` (column key), `tag` (code), `origin`, `confidence`, `evidence`;
  - `status` = `APPLIED` when auto-applied, otherwise `PENDING`;
  - `suggestedAt = now`;
  - for an auto-applied row: `decidedBy = "catalog"` and `decidedAt = now`, then `Tagging.apply`.
- Returns `{suggested, applied, keptRejected}`.

#### 2.8.4 Applying and taking back a tag

**`Tagging.apply(context, dataset, column, tag)`** (the column is re-read):
- Adds the tag code to `Column.tags` when it is missing.
- If the tag's family is `PERSONAL_DATA`, the code is not `PERSONAL_DATA`, the column lacks the umbrella, **and** the `PERSONAL_DATA` tag row exists, the umbrella is added.
- `Column.sensitivity = max(current, tag.sensitivity)`, using the order `PUBLIC < INTERNAL < CONFIDENTIAL < RESTRICTED`. An unknown or null value ranks −1.
- Nothing is written when neither the tags nor the sensitivity changed.
- The asset's `sensitivity` is raised to max(asset, column) when that differs.

**`Tagging.unapply(context, dataset, column, tag)`**:
- Does nothing when the column is gone, or when another ACCEPTED or APPLIED suggestion still carries the tag (`stillApplied`).
- Removes the tag.
- If the tag's family is PERSONAL_DATA, the code is not the umbrella, the column has the umbrella, no ACCEPTED or APPLIED suggestion carries the umbrella, and no other tag of the PERSONAL_DATA family remains, the umbrella is removed.
- Nothing more happens if nothing changed.
- `remaining` = the maximum sensitivity of the remaining tags. The column sensitivity is lowered to `remaining` only when the current sensitivity **equals** the removed tag's sensitivity and `remaining` ranks lower. A sensitivity set higher by hand is kept.
- When the column sensitivity changed and the asset's sensitivity equals the column's old value, the asset is lowered to the maximum over the column's new value and all sibling columns, when that ranks lower.

**`Tagging.mask(value)`**:
- Characters kept: structural characters (`@ . space - + _ /`), the first and last character, and any character right after `@` or a space.
- Every other character becomes `*`, and runs of 3 or more `*` collapse to `***`.
- The result is `***` when nothing was kept.

#### 2.8.5 Language-model tagging (`LlmTagging`)

**Settings** (`LlmTagging.settings`). The `TaggingSettings` record `DEFAULT` is read at every pass. Without that record, system properties apply:

| Setting | Record field (clamp) | Property fallback (clamp) | Default |
|---|---|---|---|
| enabled | `llmEnabled = true` **and** connector not empty | connector not empty | false |
| connector | `llmConnector` (trimmed) | `ebx.catalog.llm.connector` | "" |
| values | `sampleValues` → `masked`/`none`/`raw` (case-insensitive; anything else → masked) | `ebx.catalog.llm.values` | masked |
| maxValues | 0..20 | `ebx.catalog.llm.maxValues` (≥ 0, no upper clamp) | 5 |
| batchSize | ≥ 1 | `ebx.catalog.llm.batchSize` (≥ 1) | 20 |
| minConfidence | 0..100 | `ebx.catalog.llm.minConfidence` (not clamped) | 50 |
| source (label) | "TaggingSettings DEFAULT" | "system properties" | — |

Technical properties that are always read from the system:

| property | default | meaning |
|---|---|---|
| `ebx.catalog.llm.debounceMs` | 5000 | delay after the last column of an asset before it is sent |
| `ebx.catalog.llm.recentValuesMinutes` | 60 (min 1) | how long the reduced values of the last sample are kept |
| `ebx.catalog.llm.timeoutMs` | 120000 | lower bound of the read timeout |
| `ebx.catalog.llm.maxTokens` | 4096 | lower bound of the output tokens requested |

**Value reduction (`examples`)**:
- Mode `none` (or null values) returns nothing.
- Otherwise values are trimmed, blanks dropped, cut to 80 characters, de-duplicated in order and kept up to `maxValues` distinct values.
- Each value is masked (`Tagging.mask`) unless the mode is `raw`.

**Automatic pass (queue)**:
- `enqueue(repository, session, column, values)` returns false in these cases:
  - the column is null;
  - the pass is disabled;
  - the column has no asset;
  - the asset is **held** (`holdAutomatic`, used during an on-demand sample).
- Otherwise it stores the reduced values in `PENDING[assetId][columnId]`, cancels the asset's previous scheduled flush, and schedules `Flush` after `debounceMs`. The flush runs on a single daemon thread named `ebx-data-catalog-llm-tagging`.
- `Flush.run` takes the asset's pending columns and calls `run(repository, session, asset, columns, connectorId(), dryRun=false)`. The connector is read at flush time. It logs `[data-catalog] language-model tagging of asset X: <summary>` at info level, or as a warning with the errors. A throwable is logged as an error.

**Memory for the on-demand pass**:
- `remember(repository, column, values)` stores the reduced values in `RECENT`, an access-ordered LRU map capped at `RECENT_MAX = 50,000` entries, with a timestamp.
- `recentValues(columnId)` returns null, and removes the entry, once it is older than the TTL. Everything is lost at restart.
- `holdAutomatic(assetId, ms)`, `releaseAutomatic(assetId)` and `held(assetId)` (expired holds are removed) manage the hold map `HELD`.

**`run(repository, session, assetId, columns, connector, dryRun, allColumns, minConfidence)`**:
1. Errors that stop the pass:
   - `no session yet: the module has not started`;
   - `dataset DataCatalog not found`;
   - `asset <asset key> not found`;
   - the `Provider.load` message;
   - `no active tag in the catalog`.
2. Tags = the active tags, keyed by upper-cased code.
3. A column is **eligible** when it exists, (`allColumns` or it has no tag), its status is null or `ACTIVE`, and (`allColumns` or it has no open suggestion). An open suggestion is any suggestion of the column whose status is not REJECTED. `columnsWithValues` counts the eligible columns that have values.
4. Columns are sent in batches of `batchSize`. Each batch is one call: `provider.ask(SYSTEM, prompt(...))`, then `parse`. The calls happen outside any transaction. A batch error adds its message to `errors` and the next batch is still sent.
5. **PERSONAL_DATA umbrella filter** (lot 19): for each column, a `PERSONAL_DATA` proposal is dropped when another proposed tag of the PERSONAL_DATA family exists, or when the column already carries a tag of that family.
6. `items` (`Proposal`: columnId, columnName, tag, confidence, reason = evidence without its prefix, evidence) are built after the filter. `proposals` (column, tag, confidence, reason) are recorded during parsing, **before** the filter and the duplicate or rejection checks.
7. When not a dry run and something was found, one procedure (with the caller's session and **without** `setAllPrivileges`) calls `Tagging.write` for each column. Because origin is `LLM`, nothing is auto-applied and every row is PENDING. `suggested` and `keptRejected` are summed. On failure `suggested` is reset to 0 and the error `writing the suggestions failed: …` is added.

Entry points:
- `runAsset(...)`: all columns of the asset with their recent values (REST), setting `minConfidence`, `allColumns=false`.
- `preview(repository, session, assetId, allColumns)`: dry run with the TaggingSettings connector and **minConfidence = 1**, so every answer with confidence ≥ 1 is returned (used by the TagReview service).
- `connectorId()` and `enabled()` read the settings.
- `unavailable(repository)` returns null when usable. Otherwise it returns `no language-model connector chosen in Tagging settings` or the `Provider.load` error.
- `columnCounts(asset)` returns {active (or null-status) columns, columns without tag and without open suggestion, columns with kept values}.
- `status(repository, connector)` returns JSON with `settings`, `automatic`, `configuredConnector`, `connector`, `values`, `maxValues`, `batchSize`, `minConfidence`, `debounceMs`, `queuedAssets`, `ready`, and either `provider`, `model`, `baseUrl` or `error`.

**Report JSON**: `connector`, `provider`, `model`, `values`, `dryRun`, `columnsSent`, `columnsWithValues`, `calls`, `suggested`,
`keptRejected`, `proposals[{column,tag,confidence,reason}]`, `errors[]`, `summary`. The summary reads
`N column(s) sent in C call(s), P tag(s) proposed, <dry run, nothing written | S suggestion(s) written>[, K rejected before and not proposed again]`.

**Prompt**:
- System message (`SYSTEM`): "You classify the columns of a data catalog against a fixed list of tags. You never invent a tag code. Answer with a single JSON object and nothing else."
- User message, in order:
  1. `Tags (code | family | sensitivity | label: meaning):` with one line per tag: `- CODE | family(40) | sensitivity(40) | label(120)[: description(300)]`.
  2. `Table: <qualifiedName(300)>[ (<businessName(200)>)]`, then `Table description: …(500)` when present.
  3. `Columns:`, one line per column:
     - `- name: <name(200)>`;
     - `; type: <dataType>[ (<nativeType>)]`, or the native type when there is no dataType;
     - `; business name: …`;
     - `; description: …(300)`;
     - `; current tags: a, b` when the column has tags;
     - `; sample values[ (masked, * hides characters)]: "v1", "v2"` (double quotes inside values become `'`).
  4. The instruction paragraph: tags that clearly apply, confidence 0–100, a one-sentence reason, an empty list when nothing applies, no vague resemblance, only the listed codes, and PERSONAL_DATA only when no more specific tag of that family describes the column. When the connector's `language` property is set, `Write the reasons in <language>.` is added; a value starting with "the language" is ignored.
  5. The answer schema: `{"columns": [{"name": "...", "tags": [{"code": "...", "confidence": <0-100>, "reason": "..."}]}]}`.
- `text()` collapses whitespace and cuts each value to its limit, appending `...`.

**Parsing (`parse`)**:
- The JSON is taken from the first `{` to the last `}`, so code fences and prose around it are tolerated.
- When there is no `columns` array, the error is `the model did not answer with the expected JSON: <first 200 chars>...`.
- Each column answer is matched by `name` (or `column`), case-insensitively. Unknown names are skipped.
- Tag code is upper-cased and must be an active tag. Confidence must be ≥ minConfidence.
- The reason is trimmed and cut to 500 characters.
- For each column, the highest confidence per tag wins.
- Evidence = `Language model <connector> (<model>): <reason|no reason given>`.
- **Confidence normalisation**: null gives 0. A text value is parsed with `%` removed. A value in (0,1), or exactly 1 written with a decimal point, is multiplied by 100. The result is rounded and clamped to 0..100.

**Provider (`LlmTagging.Provider.load`)**: reads the ebx-connectors `Connector` row as data. Errors:
- `no connector: set -Debx.catalog.llm.connector (or ?connector=) to the id of an llm connector of ebx-connectors`
- `ebx-connectors is not installed`
- `no connector '<id>' in ebx-connectors`
- `connector <id> is of type <t>, not llm`
- `connector <id> is inactive`
- `connector <id> has no base URL` (trailing slashes are removed first)
- `the API key of connector <id> is not set: enter it in the connector record (Connectors > Connector > <id>)`. This error is raised when `authType ≠ NONE` and the key is empty, `TO_BE_SET` or `A_RENSEIGNER`.
- Secret resolution, for `apiKey` and for every `ConnectorProperty` value:
  - the key is first decrypted with `PasswordTypeEncryption.decrypt`, falling back to the raw value;
  - `env:VAR` reads the environment variable (error `environment variable X is not set`);
  - `file:/path` reads the file as UTF-8, trimmed (error `secret file … cannot be read: …`);
  - `vault:` is refused (`vault: references are resolved by ebx-connectors only; use the encrypted key, env: or file: for the catalog`).
- `provider` property (default `auto`). With `auto`, the provider is chosen from the URL:

| URL contains | provider | default model |
|---|---|---|
| anthropic.com | anthropic | claude-sonnet-5 |
| generativelanguage.googleapis.com, aiplatform.googleapis.com | google | gemini-2.5-flash |
| services.ai.azure.com, models.inference.ai.azure.com, models.ai.azure.com | azure-ai | gpt-4o-mini |
| openai.azure.com, cognitiveservices.azure.com | azure | gpt-4o-mini |
| mistral.ai | mistral | mistral-small-latest |
| `:11434` or `ollama` | ollama | llama3.2 |
| anything else | openai | gpt-4o-mini |

- `model` property overrides the default. Timeouts: `connectTimeoutMs` (default 10,000 when missing or ≤ 0); read timeout = max(`readTimeoutMs`, `ebx.catalog.llm.timeoutMs`).

**Call (`Provider.ask`)**: POST JSON (`Content-Type` and `Accept: application/json`). HTTP status ≥ 300 gives `<provider> answered HTTP <s>: <first 300 chars>`. An answer without text gives `<provider> gave an unexpected answer: …`.
- `maxTokens` = max(`ebx.catalog.llm.maxTokens`, connector property `maxTokens`). Through the contract (wave 12): when
  `llm.connectors` lists the connection's own `maxTokens` and it is below `ebx.catalog.llm.maxTokens`, the pass is refused
  before any call (`llm.maxTokens.tooLow`); otherwise the larger of the two is asked. An answer with `capped` and
  `truncated` is refused with `llm.maxTokens.capped`. An empty connector choice takes `llm.connectors`' `default`.
- `temperature` property, default `0`. The value `none` leaves the field out.
- `jsonMode` property: `auto` means native JSON mode for google, mistral and ollama; `true` or `false` forces it.

| provider | URL | auth header | body specifics | answer text |
|---|---|---|---|---|
| google (Gemini) | `url("/<google.apiVersion=v1beta>/models/<model>:generateContent")`. Vertex: `<base>/v1/projects/<google.project>/locations/<google.location=us-central1>/publishers/google/models/<model>:generateContent` | `API_KEY_HEADER` → custom header (default `x-goog-api-key`); Vertex → `Authorization: Bearer`; otherwise `x-goog-api-key` | `systemInstruction.parts[].text`, `contents[{role:user,parts}]`, `generationConfig{maxOutputTokens, temperature, responseMimeType=application/json}`. A `models/` prefix is stripped from the model. | `candidates[0].content.parts[]`, text of parts that are not thoughts |
| ollama | `<base>/api/chat` | Bearer when there is a key | `model`, `stream:false`, messages system and user, `options{num_predict, temperature}`, `format:"json"` | `message.content` |
| anthropic | `<base>/v1/messages` | `x-api-key`, or the custom header with `API_KEY_HEADER`; `anthropic-version` = property `anthropic.version` (default `2023-06-01`) | `model`, `max_tokens`, `temperature`, `system`, `messages[{user}]` | `content[0].text` |
| azure | `azure.apiVersion` (default `2024-10-21`); `v1` → `<base>/openai/v1/chat/completions`; otherwise `<base>/openai/deployments/<model>/chat/completions?api-version=<v>` | `API_KEY_HEADER` → header (default `api-key`); otherwise Bearer | OpenAI chat body | `choices[0].message.content` (string, or an array of `type=text` parts) |
| azure-ai (Foundry) | `<base>/models/chat/completions?api-version=<azure.apiVersion, default 2024-05-01-preview>` | same as azure | OpenAI chat body | same |
| openai, mistral | `url(openai.path, default /v1/chat/completions)`; a version segment already at the end of the base URL is not repeated | same as azure | `model`, `temperature`, `<openai.maxTokensParam, default max_tokens>`, messages, `response_format{type:json_object}` when JSON mode is on | same |

#### 2.8.6 Tag review (`TagReviews`, `TagSuggestionTrigger`)

**Constants and properties**:

| name | value |
|---|---|
| `WORKFLOW_PROPERTY` / `DEFAULT_WORKFLOW` | `ebx.catalog.tagReviewWorkflow` / `CatalogTagReview` |
| `ebx.catalog.tagReview` | true (`false` opens no review) |
| `LAUNCH_GRACE_MS` | 600,000 (10 min) |
| `ebx.catalog.tagReview.openOnStartup` | true |
| `ebx.catalog.tagReview.startupDelaySeconds` | 120 (unparsable values also give 120, minimum 0) |
| `SAMPLE_WORKFLOW_PROPERTY` / `DEFAULT_SAMPLE_WORKFLOW` | `ebx.catalog.sampleWorkflow` / `CatalogSample` |
| `SAMPLE_HOLD_MS` | 600,000 (10 min) |

**`TagSuggestionTrigger`** (on `/root/TagSuggestion`):

| Event | Condition | Action |
|---|---|---|
| afterCreate | `enabled` and status = PENDING | `TagReviews.ensureReview(asset of the suggestion's column)` |
| afterModify | `enabled` and status changed to PENDING (a suggestion reopened) | `TagReviews.ensureReview(asset of the suggestion's column)` |
| beforeModify | `status` changed to ACCEPTED or REJECTED, and (`decidedAt` null or status changed) | `decidedAt = now`, `decidedBy = session user id`. When the model has `onBehalfOf`, it is set to `Stewardship.onBehalfOf(forTagReview(asset), userId)`, or null when there is no asset. |
| afterModify | status changed to ACCEPTED | `Tagging.apply(column, tag)` |
| afterModify | status changed to REJECTED from ACCEPTED or APPLIED | `Tagging.unapply(column, tag)` |

The before-modify handler and the ACCEPTED / REJECTED branches of the after-modify handler ignore the `enabled` property. A suggestion *created* directly as ACCEPTED does not fire `apply`, which is why `decideProposals` applies it explicitly.

**TagSuggestion status machine** (not enforced by code; these are the effects):
- `PENDING` → `ACCEPTED`: the tag is applied.
- `PENDING` → `REJECTED`: no tag effect; the rejection is remembered.
- `APPLIED` (auto) → `REJECTED`: taken back.
- `ACCEPTED` → `REJECTED`: taken back.
- `REJECTED` → `ACCEPTED`: applied.
- `APPLIED` → `ACCEPTED`: counted as unchanged by `decide`.

**`ensureReview(context, dataset, asset)`** never fails the transaction. When reviews are enabled and the asset exists:
- Returns when `reviewOpen(asset, engine)` is true:
  - false when `tagReviewInstance` is blank;
  - true when `tagReviewOpenedAt` is less than 10 minutes old;
  - true when there is no engine;
  - otherwise `engine.isProcessInstanceRunning(key)`, and false on a malformed or unknown key.
- Otherwise it launches the review publication with these inputs:
  - `dataspace`, `dataset`, `assetId` (the asset key);
  - `xpath = /root/Asset[./assetKey='<asset key>']`;
  - `assetLabel` = `qualifiedName`, or the asset key;
  - `reviewer` = `Stewardship.forTagReview(...).name`.
- The process label is `Tag review: <assetLabel>`. The asset gets `tagReviewInstance` = the key and `tagReviewOpenedAt = now`.
- A failure is logged as a warning: `tag review of asset <asset key> not opened (publication 'X', …): …`.

**`close(context, asset)`**: sets `tagReviewInstance` and `tagReviewOpenedAt` to null, unless both are already null. `TagReviewBean` calls it.

**`suggestions(dataset, asset, statuses…)`**: suggestions of the asset's columns filtered by status, most recent `suggestedAt` first.

**`decide(context, dataset, ids, status, comment)`**:
- Status must be ACCEPTED or REJECTED. Otherwise `OperationException "A decision is ACCEPTED or REJECTED, not <status>"` is thrown.
- `ids` are suggestion primary keys as EBX formats them (column key and tag code, read with `PrimaryKey.parseString`). A blank or unknown key is skipped.
- A suggestion is counted as unchanged when its status already equals the target, or when the target is ACCEPTED and the current status is APPLIED.
- Otherwise the status is set, and `decisionComment` = the trimmed comment (cut to 1000) when given.
- Returns {changed, unchanged}.

**On-demand language model (lot 19)**:
- `canAskModel(asset, session)`: true for administrators, members of the governance fallback profile, and users who act for the responsible person of the tag review (`People.actsFor`).
- `sampleFlow(asset)`: the source's `Catalog sample: S` mapping, or null when the asset has no source, no `qualifiedName`, or the source has no sample flow.
- `launchSample(session, asset)`:
  - Without a flow it throws `The source of this asset has no sample flow.`
  - It launches the `CatalogSample` publication with inputs `dataspace`, `dataset` and `tablePath` taken from the mapping row, `mappings = <mapping id>`, `inputs = tables=<qualifiedName>`, and the label `Catalog sample: <label>`.
  - It holds the automatic pass for 10 minutes and releases the hold if the launch fails.
- `running(repository, session, instance)`: true while the workflow instance runs.
- `proposalState(dataset, columnId, tag, confidence, minConfidence)` returns `[state, n]`:

| state | condition |
|---|---|
| GONE | the column is missing |
| IN_PLACE | the column has the tag, or a suggestion with status ACCEPTED or APPLIED exists |
| PENDING | a pending suggestion exists |
| REJECTED | n = the highest rejected confidence |
| LOW | confidence < minConfidence |
| NEW | none of the above |

- `decideProposals(context, dataset, choices, comment)` handles each `Choice` (columnId, tag, action ACCEPT/REVIEW/REJECT, confidence, evidence). The comment is trimmed and cut to 1000. The function returns {accepted, sent to review, rejected, unchanged}.
  - The choice is **unchanged** when the column or tag is missing, or the column already has the tag.
  - **ACCEPT** (when not in place): a pending suggestion is set to ACCEPTED with the comment, and the trigger applies it. With no pending suggestion, an `LLM` suggestion is created with status ACCEPTED and `Tagging.apply` runs.
  - **REVIEW** (when not in place and nothing is pending): an `LLM` suggestion is created with status PENDING, which opens the review through the trigger. REVIEW is allowed even after an earlier rejection.
  - **REJECT** (when not in place and (a suggestion is pending or the strongest rejection is below this confidence)): a pending suggestion is set to REJECTED, otherwise a REJECTED `LLM` suggestion is created.
  - Anything else counts as unchanged.
- `createFromModel` writes a new row, or rewrites the existing row of the same (column, tag), decision fields cleared first:
  - `column`, `tag`, `origin=LLM`;
  - `confidence` clamped to 0..100;
  - `evidence` = `<choice evidence | "Language model"> (asked on demand by <user id>)`, cut to 1999;
  - `status`, `suggestedAt`;
  - for a decided choice (ACCEPTED or REJECTED): `decidedBy`, `decidedAt`, `decisionComment`, and `onBehalfOf` (when the field exists).

**Startup sweep**: `install` schedules `StartupSweep` after the delay, on a daemon thread named `data-catalog-tag-reviews`. `openAll(repository, session)`:
- finds the assets of every PENDING suggestion's column;
- runs `ensureReview` for each asset in its own transaction, with all privileges, counting a review as opened when `tagReviewInstance` changed;
- logs `tag reviews at startup: N asset(s) with pending suggestions, M review(s) opened`;
- returns {assets, opened}.

---

### 2.9 Trust score

Since audit D2-03 the trust scores are **stored**, not computed on read. `TrustScoreFunction` (`Asset.trustScore`) and
`ProductTrustScoreFunction` (`DataProduct.trustScore`) are still `osd:function` fields, but they return the stored figure
(`trustScoreStored`, written with `trustScoreAt`); a record with no stored figure shows an empty score until the first
computation. `TrustScoreStore` computes the figure where the data changes:

- when a column changes a field the score reads (`ColumnTrigger` → `TrustScoreStore.columnChanged`), for its asset and then
  the products that hold the asset; `-Debx.catalog.trust.recomputeOnWrite=false` switches this off for a bulk load;
- when an asset changes a field the score reads (the asset trigger → `TrustScoreStore.assetChanged`);
- in the scheduled task `TrustScoreRefreshTask` (properties `maxAgeHours`, default 24, and `limit`, default
  `-Debx.catalog.trust.refreshLimit`): rows with no score, and scores older than `maxAgeHours`, because the score compares
  dates with the clock. A write is made only when the figure changed or none was stored.

The `TrustSettings` weights and thresholds are not read: the points below are fixed in the code.

#### 2.9.1 Asset score (`TrustScoreFunction.score`, called by `TrustScoreStore`)

One request reads the asset's columns. The score is capped at 100.

| Block | Criterion | Points |
|---|---|---|
| Documentation | `description` not blank | 10 |
| | `owner` not blank | 10 |
| | at least one column, and described columns × 2 ≥ column count (a column counts as described when its `description` **or** `businessName` is not blank) | 10 |
| Freshness | `lastSeen` within 2 × 86,400,000 ms | 15 |
| | `lastRefreshedAt` set, the frequency has a period P > 0, and now − refreshed ≤ 2P | 10 |
| | otherwise, **only if** `lastRefreshedAt` is null or P = 0: seen within 2 days **or** refreshed within 2 days | 5 |
| Quality | the newest `Column.lastProfiledAt` is within 7 days | 10 |
| | no column with `driftFlag = true` (this includes an asset with no columns) | 15 |
| | `status = ACTIVE` | 5 |
| Governance | `domain` not blank | 5 |
| | `steward` not blank | 5 |
| | `Asset.sensitivity` set, or at least one column with a sensitivity or a non-empty tag list | 5 |

Periods (`periodMs`): REALTIME = 1 h, HOURLY = 1 h, DAILY = 1 day, WEEKLY = 7 days, MONTHLY = 31 days. ON_DEMAND, UNKNOWN and null give 0.
An asset refreshed with a known frequency but older than 2P gets 0 freshness points for the refresh criterion. The 5-point fallback does not apply to it.

The data quality score of an asset (`dqScore`, 3.14) is a separate figure and does not enter the trust score.

#### 2.9.2 Product score (`ProductTrustScoreFunction.score`)

- The score is 0 when `assets` is empty or not a list.
- Otherwise it is the integer average of the stored scores of the member assets that still exist. It is 0 if none exists.
- 10 is subtracted when `description` is blank, 10 more when `owner` is blank, and 10 more when the product has an
  `ACTIVE` output port that is not `NATIVE` and is late or never run (`OutputPorts.lateByProduct`).
- The result is clamped to 0..100.

---

### 2.10 People, stewardship and routing

#### 2.10.1 Person table helpers (`People`)

- `dataset(repository)` returns the DataCatalog dataset. `enabled(dataset)` is true when the model has `/root/Person`.
- `read(record, path)` returns null when the node is missing or the value is blank.
- `find(dataset, code)` returns the Person row.
- `name(code)` returns the Person's `displayName`, else the code, else "". `contact(code)` returns the Person's `email`, else the code.
- `Cache` reads every Person once and offers `get`, `name` and `contact`.
- `profile(repository, person)` returns the EBX profile that can receive work:
  - null when the person is null, `active = false`, or `ebxProfile` is blank or unparsable;
  - a **user** only if defined in the directory;
  - a **specific role** only if defined **and** it has users;
  - otherwise only the built-in administrator. Other built-in profiles give null.
- `actsFor(repository, person, user)`: false when there is no usable profile. For a user profile it compares equality. For a role it checks membership; errors give false.

#### 2.10.2 Who decides (`Stewardship`)

- Route constants: `EBX_USER`, `EBX_ROLE`, `ON_BEHALF`, `EXTERNAL_LINK`, `NO_APPROVER`.
- **Settings** (`Stewardship.settings(dataset)`, the GovernanceSettings `DEFAULT` record; defaults when the table or record is missing):

| field | read rule | default |
|---|---|---|
| fallbackProfile | trimmed when not blank; `fallback()` parses it, and a parse error gives `Profile.ADMINISTRATOR` | `Badministrator` |
| notifyExternal | true unless explicitly false | true |
| externalLinks (`externalApprovalLinks`) | true only if TRUE | false |
| linkValidityDays | clamped 1..90 when numeric | 7 |
| publicBaseUrl | trimmed, trailing `/` removed | `http://localhost:8080` |
| linkSecret | `PasswordTypeEncryption.decrypt`; on failure the raw value; "" when blank | "" |
| fromRecord | true when the record exists | false |

- **Responsible resolution**. The first **filled** candidate wins, whether or not that person is active or has EBX access:
  - `forTagReview(asset)`: asset `steward` → asset `owner` → domain `steward` → domain `owner`. The domain is the asset's `domain`.
  - `forAccessRequest(request)`: asset `owner` → data product `owner` → domain `owner`. The domain is the asset's domain, else the product's.
  - With no candidate, `none()`: code null, name "".
- `Responsible` holds `code`, `person` (row or null), `responsibility` (owner or steward), `level` (asset, product or domain), `profile` (`People.profile`) and `name` (`People.nameOf`).
  - `route()`: `NO_APPROVER` when the code is null; `ON_BEHALF` when the profile is null (no Person row, inactive, no profile, unknown user, empty role); otherwise `EBX_USER` for a user profile or `EBX_ROLE`.
  - `email()` returns the Person's email or "".
- `workItem(responsible, settings)`:
  - user profile: `CreationWorkItemSpec.forAllocationWithPossibleReallocation(user, [fallback])`;
  - other profile: `forOfferring(profile)`;
  - no profile: `forOfferring(fallback)`.
- `labelSuffix`: ON_BEHALF gives ` (on behalf of <name>, no EBX access)`, NO_APPROVER gives ` (nobody responsible)`, the other routes give "".
- `onBehalfOf(repository, responsible, deciderUserId)` returns the responsible's **code**, except that it returns null when:
  - there is no responsible Person row;
  - the decider id is blank;
  - the decider id equals the code (the link case);
  - `People.actsFor(person, Profile.forUser(decider))` is true.
- `notifyByAlert(context, dataset, responsible, asset, title, message)`: returns false when the Person has no e-mail. Otherwise it creates an Alert with kind `ACCESS`, severity `INFO` and recipients = the e-mail.
- `describeRequest(dataset, request)` builds: `<requester> → <qualifiedName>[ (data product <name>)]`, then `\nPurpose: <purpose|-> , for <durationDays|90> days`, then `\nReason: <reason>` when not blank.
- `systemSession()` returns the session stored at startup.

#### 2.10.3 Migration of free-text responsibilities (`People.migrate`, every startup)

- Fields scanned (`People.FIELDS`), taking only those that exist in the loaded model:
  - Domain: owner, steward;
  - GlossaryTerm: owner;
  - Source: owner;
  - Asset: owner, steward, technicalExpert;
  - Job: owner;
  - DataProduct: owner, technicalExpert.
- Every distinct non-blank value without a Person row gets a new Person, in one procedure with all privileges:
  - `code` = the value;
  - `displayName`: the local part before `@` is split on `[._\-\s]+`, each part gets an upper-case first letter and the parts are joined with spaces. It falls back to the trimmed code and is cut to 120. Examples: "marie.martin@corp.example" → "Marie Martin", "crm-team@…" → "Crm Team".
  - `kind` = `TEAM` when the local part contains no `.`, otherwise `PERSON`. This also applies to values that are not e-mails.
  - `email` = the trimmed code when it matches `[^@\s]+@[^@\s]+\.[A-Za-z]{2,}`.
  - `ebxProfile`: from the default directory only, the index maps the lower-cased login and e-mail of each user to `U<login>`. The full code is looked up first. When the code contains no `@`, the local part (the code itself) is looked up as well. Null when nothing matches.
  - `active = true`, `notes` = `Created from the free-text responsibility "<code>" (lot 17 migration).`
- The log line is `people: N person(s) created from the free-text owners, stewards and experts`. The function returns 0 when the model has no Person table or nothing is missing.

#### 2.10.4 Enumerations

- **`ProfileEnumeration`** (on `Person.ebxProfile` and `GovernanceSettings.fallbackProfile`; never blocks commit):
  - Values: `Badministrator`, then every specific role (`R…`), then every user (`U…`), read from `DirectoryDefault`. Only the administrator is listed when the directory cannot enumerate.
  - Display: a role shows as `Role <name> (N member(s))` (French: `Rôle … membre(s)`); other profiles show `displayProfile`.
  - Errors: `'<v>' is not an EBX profile (Badministrator, R<role> or U<login>).`; `'<v>' is not defined in the EBX directory.`; `The role '<v>' has no member: its tasks would never reach anybody.`
  - Documentation: "A user or a role of the EBX directory." (French provided).
- **`LlmConnectorEnumeration`** (on `TaggingSettings.llmConnector`; never blocks commit):
  - Values: ids of the Connectors `Connector` rows whose type is `llm`, case-insensitive, active or not.
  - Display: `<label> (<id>)`, or the id, plus ` - inactive` (French ` - inactif`).
  - Error: `'<v>' is not an llm connector of ebx-connectors.`
  - Documentation: "An llm connector of ebx-connectors (Claude, OpenAI, Azure OpenAI)."

---

### 2.11 Access requests (backend part)

#### 2.11.1 `AccessRequests`

- Mapping labels: `grantLabel(S)` = `Catalog access grant: S`, `revokeLabel(S)` = `Catalog access revoke: S`.
- `defaultDbUser(requester)`: takes the local part before `@`, replaces non-alphanumeric runs with `_`, strips leading and trailing `_`, and upper-cases. Returns null when empty. Example: `marie.martin@corp.example` → `MARIE_MARTIN`.
- `asset(request)`: the request's `asset`, else the **first** asset of its `dataProduct.assets`, else null.
- `source(request)` returns the Source of that asset. `label(request)` returns `<requester> → <qualifiedName | ?>`.
- `transition(row, status, user, comment)` always sets `status`, plus:

| status | extra fields |
|---|---|
| APPROVED, REJECTED | `decidedAt = now`; `decidedBy = user` (if not null); `decisionComment` = trimmed comment (if not blank) |
| GRANTED | `grantedAt = now`; `revokeAt = now + durationDays` days (90 when null or ≤ 0) |
| REVOKED, EXPIRED | `revokedAt = now` |
| FAILED | `decisionComment` = trimmed comment (if not blank) |
| other | none |

- `expired(dataset)` returns the `GRANTED` requests whose `revokeAt` is before now.

#### 2.11.2 `AccessRequestTrigger` (on `/root/AccessRequest`, property `enabled`)

- **beforeCreate**:
  - `requestedAt = now` when null;
  - `dbUser = defaultDbUser(requester)` when blank;
  - `status = PENDING` when null.
- **beforeModify**: when `status` changes to GRANTED with `grantedAt` null, or to REVOKED or EXPIRED with `revokedAt` null, it runs `transition(row, status, null, null)`, which fills the timestamps. A manual change to APPROVED or REJECTED gets no timestamps from this trigger.
- **afterCreate** (`enabled`, status PENDING):
  - launches the publication `-Debx.catalog.accessWorkflow` (default `CatalogAccessRequest`);
  - inputs: `requestId`, `dataspace`, `dataset`, `xpath = /root/AccessRequest[./id=<id>]`, `requester`, `requestLabel`;
  - label `Access request #<id>: <label>`;
  - writes `workflowInstance`;
  - a failure is logged as a warning `access request #N not routed (publication 'X'): …`.
- **Status values**: PENDING, APPROVED, REJECTED, GRANTED, REVOKED, EXPIRED, FAILED. The backend enforces no transitions; the workflows drive them.

#### 2.11.3 Signed approval links (`ExternalApprovals`)

- `PATH = /ebx-data-catalog/rest/v1/approvals/`.
- `open(repository, session, requestId, resumeId)` (called by `ExternalApprovalWaitTask`):
  - Errors:
    - `Access request <id> not found`;
    - `Access request <id>: no approval link possible (secret, approver or e-mail missing)`, when the secret is empty, the responsible Person is missing, or it has no e-mail;
    - `Access request <id>: approval link not sent: …`.
  - `expires` = now in epoch seconds + `linkValidityDays` × 86,400.
  - URL = `publicBaseUrl + PATH + token`.
  - In one procedure with all privileges, the request gets `externalResumeId = resumeId`, `externalLinkExpiresAt`, `approver` = the responsible's code and `approvalRoute = EXTERNAL_LINK`.
  - `notifyByAlert` sends title `Access request #<id> needs your decision` and the message `describeRequest` + `\n\nApprove or refuse (no ON EBX login needed, valid until yyyy-MM-dd HH:mm): <url>\nThis link is personal: do not forward it.` The date uses the server time zone.
- **Token**: `base64url(requestId + ":" + expires)` + `.` + `base64url(HMAC-SHA256(secret UTF-8, requestId|resumeId|approver|expires))`. Base64url is used without padding.
- `verify(dataset, token, settings)` returns `Verified(request, error)`. The error is **INVALID** in all of these cases, without saying which:
  - no dataset, no token, empty secret, or token length > 400;
  - no `.` in the token;
  - an undecodable payload, or `requestId` not matching `[0-9]{1,18}`;
  - an unknown request;
  - `externalResumeId` or `approver` missing;
  - status not PENDING;
  - a signature mismatch. The recomputed full token is compared with `MessageDigest.isEqual`, using the approver **currently stored** on the request.

  The error is **EXPIRED** only for a correctly signed token past `expires`. A usable token gives error null.
- `decide(repository, session, dataset, request, decision, decidedBy, comment)` (synchronized):
  - Errors:
    - `The decision is APPROVED or REJECTED`;
    - `The request is not waiting for an answer through its approval link` (no resume id, or not PENDING).
  - Erases `externalResumeId` first, in its own transaction, which makes the link single use. A failure here gives `Recording the answer failed: …`.
  - Resumes the wait task with output parameters `decision`, `decidedBy` ("" if null) and `comment` (cut to 2000).
  - A refusal gives `The workflow refused the answer: <reason>`, and the resume id is restored so the request can be answered again.
  - Returns null on success.

#### 2.11.4 `AccessRevocationTask` (scheduled task, registered in the UI)

- Property `publication`, default `CatalogAccessRevoke`.
- Throws `Dataset DataCatalog not found` when the dataset is missing.
- For each request from `AccessRequests.expired`, it launches the publication with inputs `requestId`, `dataspace=DataCatalog`, `dataset=DataCatalog`, `xpath=/root/AccessRequest[./id=<id>]` and the label `Access revocation #<id>: <label>`.
- Execution information: `N expired access(es), M revocation workflow(s) launched`.
- It does **not** check whether a revocation workflow is already running for the request. Every run relaunches one for each request still GRANTED.

---

### 2.12 Identifiers and keys

| Kind | Rule |
|---|---|
| Auto-increment `xs:int` (`osd:autoIncrement`, named type `id`) | Job, Run, ColumnSample, AccessRequest, TermSuggestion, ProcessWorkflow, OutputPort, ProductField |
| Natural primary keys (audit D-07, formulas in `core/CatalogKeys`) | Asset `assetKey`, Column `columnKey`, LineageEdge `edgeKey`, Alert `alertKey`; composite: ProfileSnapshot (`column`, `profileDate`), TagSuggestion (`column`, `tag`). A foreign key to an asset or a column holds the key itself; `ebx/CatalogRecords` reads these rows by primary key, `ebx/trigger/KeyDefaults` fills a key a writer left empty before creation. |
| Business codes (strings) | Domain.code (40), Tag.code (40), TaggingSettings.code (40), GovernanceSettings.code (40), Person.code (120), GlossaryTerm.code (60), DataProduct.code (60), Source.id (40) |
| `Asset.assetKey` | primary key, `<sourceId>:<qualifiedName>`, max 560 (the connector's `assetKey`; the OpenLineage importer builds the same shape) |
| `Column.columnKey` | primary key, `<assetKey>.<columnName>`, max 820 |
| `LineageEdge.edgeKey` | primary key, `<from columnKey or assetKey>><to columnKey or assetKey>`, max 1700 |
| `Alert.alertKey` | primary key, `kind\|subject\|occurrence`, max 1200 (§2.6.1) |
| OpenLineage source ids | `OL_<NAMESPACE_SANITISED>` (see §5.1) |
| Settings singletons | `DEFAULT` (`TaggingSettings.DEFAULT_CODE`, `GovernanceSettings.DEFAULT_CODE`) |

No ULID or UUID is generated in this scope.

---

### 2.13 Consolidated system properties and bean properties

| Property | Default | Read by |
|---|---|---|
| `ebx.catalog.seedConfig` | true | CatalogInstaller.seed (tags, domains, TaggingSettings and GovernanceSettings DEFAULT, one catalog-wide ProcessWorkflow row per process) |
| `ebx.catalog.seedDemo` | false | CatalogInstaller.seedDemoSource |
| `ebx.catalog.alertConnector` | ChatWebhook | CatalogFlows.ensureAlertFlow |
| `ebx.catalog.alertWorkflow` | CatalogAlertDispatch | ProcessWorkflows.resolve (AlertTrigger), only where no ProcessWorkflow row matches |
| `ebx.catalog.accessWorkflow` | CatalogAccessRequest | ProcessWorkflows.resolve (AccessRequestTrigger), only where no ProcessWorkflow row matches |
| `ebx.catalog.collibra.connector` | Collibra | CollibraFlows |
| `ebx.catalog.tagReview` | true | TagReviews |
| `ebx.catalog.tagReviewWorkflow` | CatalogTagReview | TagReviews.ensureReview |
| `ebx.catalog.tagReview.openOnStartup` | true | TagReviews.install |
| `ebx.catalog.tagReview.startupDelaySeconds` | 120 | TagReviews.install |
| `ebx.catalog.sampleWorkflow` | CatalogSample | TagReviews.launchSample |
| `ebx.catalog.tagging.resuggestDelta` | 20 | Tagging.write |
| `ebx.catalog.llm.connector` / `.values` / `.maxValues` / `.batchSize` / `.minConfidence` | "" / masked / 5 / 20 / 50 | LlmTagging (fallback when there is no DEFAULT record, and seed values for that record) |
| `ebx.catalog.llm.debounceMs` / `.recentValuesMinutes` / `.timeoutMs` / `.maxTokens` | 5000 / 60 / 120000 / 4096 | LlmTagging |
| `ebx.catalog.drift.nullRateDelta` / `.ratio` / `.rowsDrop` / `.rowsRise` / `.meanShift` | 0.05 / 3 / 0.5 / 3 / 0.5 | ProfileSnapshotTrigger |
| `ebx.catalog.drift.historyDays` | 400 (0 = the whole history, by request) | ProfileSnapshotTrigger (days of history read by key) |
| Trigger bean property `enabled` (XSD `<enabled>`) | "true" | every trigger |
| `AccessRevocationTask.publication` | CatalogAccessRevoke | scheduler |
| `AccessRevocationTask.retryMinutes` | one day (`AccessRequests.DEFAULT_REVOCATION_RETRY_MINUTES`) | scheduler: a request still GRANTED after a launch (`AccessRequest.revocationLaunchedAt`) is launched again only after this delay |

Since September the module reads many more system properties (about seventy in 1.6.0). The operations guide lists them all with their defaults (`docs/OPERATIONS.md`, *Configuration reference › JVM properties*). The rows below are the ones this reference relies on in chapters 3 and 4.

| Property | Default | Read by |
|---|---|---|
| `ebx.catalog.portPublishWorkflow` | CatalogPortPublish | ProcessWorkflows (PORT_PUBLISH), where no ProcessWorkflow row matches |
| `ebx.catalog.portMaxRecords` | 10000 (at most 200,000) | OutputPorts (rows per table of a publication, when the port sets no cap) |
| `ebx.catalog.perspective` | true | PerspectiveInstaller: `false` installs nothing, `replace` installs the packaged perspective again at this start (3.9) |
| `ebx.catalog.mcp` | true | CatalogMcpEndpoint: `false` turns the MCP endpoint off (3.6) |
| `ebx.catalog.role.consumer` / `.steward` / `.owner` / `.admin` | CatalogConsumer / CatalogSteward / CatalogOwner / CatalogAdmin | CatalogRights (names of the default roles) |
| `ebx.catalog.trust.recomputeOnWrite` | true | TrustScoreStore (recompute on a column write) |
| `ebx.catalog.trust.refreshLimit` | (code default) | TrustScoreStore (assets per refresh pass) |
| `ebx.catalog.dq.maxRecords` | 2000000 | DQEngine (records read at most per exact run; above it the run is partial) |
| `ebx.catalog.dq.localNamespaces` | (none) | DQEngine (lineage namespaces, besides localhost, that name this EBX instance) |
| `ebx.catalog.dq.exceptionRoot` | (none: no failed-rows file) | DQOperations (root folder of the failed-rows files) |
| `ebx.catalog.dq.exceptionDays` | 7 | DQOperations (age after which failed-rows files are deleted) |
| `ebx.catalog.gate.recordMinutes` | 15 | PipelineGate (minimum interval between two logged checks with the same answer) |
| `ebx.catalog.seedAutomationExamples` | false | DQSeed (creates the two example automation rules, inactive) |
| `ebx.catalog.push.role` | (none) | MetadataPushes, DQSeed (platform role of an ACCESS push) |
| `ebx.catalog.migrate.closeDecidedAccessAlerts` | false | DQSeed (one-time acknowledgement of ACCESS alerts of decided requests) |
| `ebx.catalog.usage.recordViews` | false | UsageEvents (AssetView rows) |
| `ebx.catalog.jobs.retentionDays` | 30 | CatalogJobs (finished BackgroundTask rows; 0 keeps them) |
| `ebx.catalog.retention.days` / `.activityDays` / `.<table>Days` / `.keepProfileSnapshots` | 0 (off) / 0 (off) / the group age / 90 (never below 30) | Retention (purge of history tables, see chapter 4 per table) |
| `ebx.catalog.search.engineText` / `.narrowNames` | true / true | CatalogSearch (free text and names given to the EBX request instead of a scan in Java) |
| `ebx.catalog.locale` / `.searchLocales` | (deployment locale) / (none) | CatalogLocales (language of texts written without a reader; languages searched) |

Connector properties read by `LlmTagging` from `ConnectorProperty`: `provider`, `model`, `language`, `maxTokens`,
`temperature`, `jsonMode`, `google.project`, `google.location`, `google.apiVersion`, `anthropic.version`,
`azure.apiVersion`, `openai.maxTokensParam` and `openai.path`. Connector fields read: `type`, `active`, `baseUrl`,
`authType`, `apiKeyHeader`, `apiKey`, `connectTimeoutMs` and `readTimeoutMs`.

Other hard-coded constants:
- Lineage: `MAX_DEPTH=4`, `BATCH=40`.
- Drift: history of 7 snapshots; absolute distinct delta ≥ 10.
- Tagging: name confidence 60 (+10 when combined with a pattern); threshold fallback 80; pattern candidate from half the threshold.
- LLM: `RECENT_MAX=50000`, reason cut to 500, value cut to 80, maxValues clamp 20 (record only).
- Tag review: `LAUNCH_GRACE_MS=SAMPLE_HOLD_MS=10 min`.
- Sample flow limit 100.
- Alert truncation: title 255, message 4000, recipients 1000.
- Evidence cut to 2000; comments cut to 1000 (tag decisions) and 2000 (link decisions).
- Default access duration 90 days.
- Connector connect timeout 10 s.
- `warnOnce` interval 1 h.

### 2.14 Columns gone at the source (`ColumnPresence`)

A scan only upserts, so a column the source no longer has used to stay in `/root/Column` as if present (for instance a CSV first
scanned with the wrong separator: the merged column `card_number,civilite,...` stayed next to the 13 real ones, and the MDM
Factory planned it as an empty landing field).

- **Asset.columnsComplete** (boolean) and **Asset.columnsScannedAt** (dateTime): written by two rules of the scan flow from the
  `columnsComplete` and `scannedAt` of the connector's table document. `columnsComplete` is true only when that scan re-read ALL
  the columns of the asset (today: the file connectors, for a file really read, without error, below the 200-field cap and
  within `columnsMax`). Empty or false: the columns of the asset are never marked gone.
- **Column.goneSince** (dateTime): empty = present. Set by `ColumnPresence.sweep`, called by `SourceTrigger` when the source's
  `lastScanAt` changes (Connectors writes `lastScanAt` / `lastScanStatus` once the whole run is over) and `lastScanStatus` is
  `OK` (PARTIAL and ERROR never mark). For each asset of the source with `columnsComplete = true`, a column whose `lastSeen` is
  older than `columnsScannedAt` gets `goneSince = columnsScannedAt` and `status = DELETED` ("Deleted at source", which
  `describe_asset`, the data contract and the MDM Factory's `CatalogReader` already skip). Nothing is deleted: glossary term,
  tags, description and lineage stay on the row. A column without any `lastSeen` is not judged.
- **Come back**: `ColumnTrigger` clears `goneSince` (and restores `status = ACTIVE` when it was DELETED) when a scan writes a
  `lastSeen` later than the mark; the scan flow writes `status = ACTIVE` on every pass anyway.
- **Consumers**: skip a column when `status = DELETED` (already the rule) or `goneSince` is not empty; Java: `ColumnPresence.isGone(row)`.
- **Model change, restart** (when this was added, 2026-10-17): `Asset.columnsComplete`, `Asset.columnsScannedAt` and `Column.goneSince` are new fields of the
  module XSD `DataCatalog.xsd` (additive evolution): they need a Tomcat restart. The two scan rules are added to existing scan flows
  by the same start (flow edit) or by saving the source.
- Test: `ColumnPresenceTest`, and the flow assertions of `ConnectorsContractClientTest`.

---

## 3. User interface, workflows, REST API and tooling

### 3.1 Module wiring

#### 3.1.1 `module.xml`

| Item | Value |
|---|---|
| Module name / public path | `ebx-data-catalog` / `ebx-data-catalog` |
| `<services>` | empty — no module-level service; all user services are schema-level (3.1.3) |
| Declared beans | `AccessRequestStatusBean`, `AccessRouteBean`, `ExternalApprovalWaitTask`, `TagReviewBean`, `PortPublishedBean` (with en-US and fr-FR labels and property documentation) |
| Ajax component | `DataQuality` = `com.on.ebx.catalog.ebx.ui.DataQualityAjax`: draws the Data quality tab of a record when the tab is opened (3.14) |

Bean properties declared in `module.xml`:

| Bean | Inputs | Outputs |
|---|---|---|
| `AccessRequestStatusBean` | `requestId`, `status`, `comment`, `decidedBy` | `grantMapping`, `revokeMapping`, `requestLabel`, `dbUser`, `owner` |
| `AccessRouteBean` | `requestId` | `route`, `approver` |
| `ExternalApprovalWaitTask` | none (reads data-context variable `requestId`) | none as properties; writes context variables `externalDecision`, `externalDecidedBy`, `externalComment` on resume |
| `TagReviewBean` | `assetId`, `close` | `pending` |
| `PortPublishedBean` | `portId`, `runId`, `status`, `message`, `rowCount` | none (writes the outcome on the `OutputPort` and the `ProductField` rows) |

The two `UserTask` extensions (`AccessApprovalUserTask`, `TagReviewUserTask`) are not declared in `module.xml`; they
are referenced by the workflow models' `userTaskBean.osdClass`. The wait-task bean must be declared there and
referenced with the module prefix `ebx-data-catalog@…`.

#### 3.1.2 `web.xml`

- Jakarta EE 5.0 descriptor, display name `ebx-data-catalog`.
- No servlet since 1.4.2: `CatalogModuleRegistration.handleContextInitialized` registers the REST API with
  `ModuleInitializedContext.registerRESTApplication(CatalogRestApplication.class)`, the documented call of the EBX REST
  Toolkit. Until 1.4.1 a servlet `JAX-RS-REST` named an internal class of EBX here.
- `CatalogRestApplication` is `@ApplicationPath("/rest")` and registers `CatalogResource`, `ApprovalResource`, the MCP endpoint
  `CatalogMcpEndpoint` (section 3.6) and the request filter `CsrfGuard` (section 3.7.1);
  resulting base URL `/ebx-data-catalog/rest/v1/...`. Authentication is EBX's (HTTP Basic, token, SSO) except the
  two `@AnonymousAccessEnabled` approval-link endpoints.

#### 3.1.3 Service registration

`CatalogSchemaExtensions` (declared by `osd:extensions` in `DataCatalog.xsd`) registers 19 user services, each from its own `*ServiceDeclaration` class of `com.on.ebx.catalog.ebx.ui`. The right is the catalog right the service asks (`CatalogRights`); without it the service is not offered.

| Service key | Kind | Activated on | Right | What it opens |
|---|---|---|---|---|
| `CatalogHome` | `OnTableView` | /root/Asset | CONSUME | Home page of the catalog |
| `CatalogSearch` | `OnTableView` | /root/Asset | CONSUME | Search page (3.16) |
| `CatalogDashboard` | `OnTableView` | /root/Asset | CONSUME | Personal dashboard (3.16) |
| `DataMarketplace` | `OnTableView` | /root/Asset, /root/DataProduct | CONSUME | Data marketplace (3.2) |
| `AssetExplorer` | `OnTableView` | /root/Asset | CONSUME | Asset explorer (3.5) |
| `SourceExplorer` | `OnTableView` | /root/Source | CONSUME | Source explorer (3.5) |
| `ProductExplorer` | `OnTableView` | /root/DataProduct | CONSUME | Data product explorer |
| `BusinessGlossary` | `OnTableView` | /root/GlossaryTerm | CONSUME | Glossary page (3.16) |
| `MyFavorites` | `OnTableView` | /root/Favorite | CONSUME | The reader's favorites |
| `About` | `OnTableView` | /root/Asset | CONSUME | Version and documentation of the module |
| `TagReview` | `OnRecord` | /root/Asset | STEWARD | Tag and term review of one asset (3.4) |
| `GlossaryReview` | `OnTableView` | /root/TermSuggestion, /root/GlossaryTerm | STEWARD | Catalog-wide review of term suggestions |
| `GlossaryEdit` | `OnRecord` | /root/GlossaryTerm | STEWARD | Request to edit a term |
| `DataQuality` | `OnTableView` | /root/Asset, /root/Column, /root/DQRuleTemplate, /root/DQRuleOccurrence, /root/DQScorecard, /root/Alert | STEWARD | Data quality actions on the selected records (3.14) |
| `CatalogTools` | `OnTableView` | /root/Asset, /root/LineageEdge, /root/Source, /root/MetadataPush, /root/StructureChange | STEWARD | Curation, lineage suggestions, gate check, pushes (3.14) |
| `CatalogUsage` | `OnTableView` | /root/Asset | STEWARD | Usage analytics (3.16) |
| `ProductWizard` | `OnTableView` | /root/DataProduct | OWN | Creation of a data product with its output port |
| `SourceWizard` | `OnTableView` | /root/Source | ADMINISTER | Creation of a source (3.15) |
| `BulkGovernance` | `OnTableView` | /root/Asset, /root/Column, /root/LineageEdge, /root/Tag | ADMINISTER | Custom attributes, annotations and policy bindings on the selected records |

In a perspective, their service key is `ebx-data-catalog@/WEB-INF/ebx/schemas/DataCatalog.xsd@<ServiceName>` (see
`DataMarketplace.json`).

The same class also registers the record-level access rules `ProcessWorkflowAccessRule`, `FavoriteAccessRule`, `AlertAccessRule` and `BackgroundTaskAccessRule`, on top of the table rights of `CatalogTableRights` (chapter 4).

Record form: 41 of the 44 tables of `DataCatalog.xsd` declare `<recordForm osd:class="com.on.ebx.catalog.ebx.ui.CatalogForm"/>` (set by `build_xsd.py`); `AccessRight`, `BackgroundTask` and `DQScoreSnapshot` declare none.

#### 3.1.4 Localisation (`Messages`)

- `Messages.get(class, locale, key, args)` loads the bundle `<package of class>.Messages` with the class's
  classloader, falls back to English, then to the key itself; arguments are formatted with `MessageFormat` (on a
  formatting error the raw pattern is returned).
- `Messages.getInfo(...)` returns a `UserMessage` resolved lazily in the viewer's locale (used for service labels).
- Bundles: `Messages_en.properties` and `Messages_fr.properties` (2,374 keys each in 1.6.0, the same key set in both).
  ASCII with `\uXXXX` escapes.

#### 3.1.5 Shared HTML helpers (`FormHtml`)

| Helper | Behaviour |
|---|---|
| `value(record, path)` | Returns null when the record's schema has no such node (avoids `PathAccessException` that blanked forms of tables lacking `./url`, `./id`, `./status`…). |
| `predicate(record)` | Builds `./assetKey='S:SALES.ORDERS'` for a string key, `./id=12` for a number, `date-equal(./profileDate,'yyyy-MM-dd')` for a date (multiple keys joined by `and`); rewrites `/x` from `getPrimaryKeySpec()` into `./x`. Quotes doubled. |
| `tableURI(dataset, table)` | `/ebx-ui/ui/advanced/data/<dataspace>/<dataset><tablePath>` (URL-encoded segments). |
| `recordURI(record)` | `tableURI + ?workspaceDisplay=record:<predicate>` (encoded). |
| `display(record, path, locale)` | Boolean → check mark or em dash; date → `DateFormat` MEDIUM date / SHORT time in the locale; foreign key → link to the target record with its label; enumeration → schema label; list → comma-separated. |
| `enumChip` | Chip with CSS class `ftdc-v-<field>-<value>`; booleans show the field label only when true. |
| `trustBadge(score, label)` | Level `high` ≥ 75, `mid` ≥ 50, `low` otherwise. |
| `pct(rate)` | Rate × 100 rounded to one decimal, trailing zeros stripped, `" %"`. |
| `sparkline(history, locale)` | Inline SVG, one bar per snapshot (4 px wide, 2 px gap, 18 px high), height = null rate, amber `#b54708` on drift days, blue `#9ccbdc` otherwise, per-bar tooltip date + rate (+ drift reason). Empty when fewer than 2 snapshots. Legend key `assetForm.col.sparkLegend`. |
| `history(dataset, columnId, max)` | Last `max` `ProfileSnapshot` rows of a column, oldest first. |
| `head(writer, session)` | Adds the storage helper (`BrowserStorage.open`), `catalog/record-form.css?v=5` and `perspectiveLinks(user)`. |
| `perspectiveLinks(user)` | Also keeps, on a click on a service link, the current page under `ftServiceReturn:<user>`. If `window.top` is under `/ui/custom/<perspective>/`, rewrites every link containing `/ui/advanced/data/` to `/ui/custom/<perspective>/data/`, except links already marked `data-ftdc-rewritten`. |
| `contextualReturn(writer, session, record)` | If the sessionStorage key `ftdcOrigin:<user>` holds `{id: "<tablePath>|<pk>", url}` matching this record and a same-origin `/ebx-ui/` URL, intercepts the last button of `.ebx_ActionsBack` (the form's Close) and navigates the top window back to that URL (binding retried with a `MutationObserver`). |

---

### 3.2 Data marketplace (`MarketplaceUserService`)

User service `DataMarketplace` on a table view of `Asset` or `DataProduct`. One server-rendered HTML page with
client-side filtering; stylesheet `catalog/marketplace.css?v=3`.

#### 3.2.1 Buttons of the service frame

| Button | Behaviour |
|---|---|
| Submit `request.send` ("Send the access request"), id `ftmkSubmit` | Left. Hidden by the page script (`display:none`); clicked programmatically by the modal's Send button. Its event runs `createRequest`. |
| Close | Right. `setAskBeforeLeavingModifiedForm(false)`. |

Title: `marketplace.label` ("Data marketplace").

#### 3.2.2 Data loaded server-side

- `Domain` rows sorted by `displayOrder` (a missing value sorts as 999).
- `Tag` rows → label and family per code.
- `GlossaryTerm` rows → label + synonyms per code (search text).
- `Source` rows by id; `Column` rows grouped by asset.
- All `DataProduct` rows (any status).
- `Asset` rows with XPath `./status='ACTIVE'` only, sorted by `trustScore` descending.

#### 3.2.3 Page layout

1. **Notice** (after a submit): green (`ok`) or amber (`warn`) banner with the message and a link "View my requests"
   (`request.viewAll`) to the native `AccessRequest` table (opens in the top window). The link is not filtered on the
   current user.
2. **Tool bar** (sticky): search box (placeholder `marketplace.search`), sort select, result counter.
   - Sort values: `trust` (default), `popularity`, `name`, `recent`.
   - Kind chips: All, Data products (`PRODUCT`), Table, View, Dashboard, Other. "Other" keeps every card whose kind is
     not PRODUCT, TABLE, VIEW or DASHBOARD (so REPORT, TOPIC, FILE, API, MODEL… are under Other).
   - Domain chips: All + one per domain (domain label).
3. **Empty state** `marketplace.empty` shown when no card matches.
4. **Data products section** (always first; heading `marketplace.products`, hint `marketplace.productsHint`).
5. **One section per domain** (in display order) holding its active assets, then a section "Without domain"
   (`marketplace.noDomain`) for assets whose domain is empty or unknown. A section is omitted when it has no asset.
6. **Request modal** (hidden until opened).

#### 3.2.4 Product card

| Element | Source |
|---|---|
| Kind badge | `kind.PRODUCT` |
| Trust badge | `DataProduct.trustScore` (high ≥ 75, mid ≥ 50, low), tooltip `card.trust` |
| Title (link) | `name`, else `code`; opens the product record (`workspaceDisplay=record:./code='<code>'`) in the top window |
| Description | `description`, else `marketplace.noDescription` |
| Facts | Domain (label), Owner (`People.name` of `owner`), Refresh (`refresh.<frequency>` unless empty/UNKNOWN, joined with `slaDescription` by " — "), Assets (member count; omitted when 0) |
| Chips | status chip unless `PUBLISHED` (`status.DRAFT`/`status.DEPRECATED`); up to 4 tag chips coloured by family, then "+N" |
| Actions | **Open** (same link as the title); **Request access** (`data-request-product=<code>`) |
| Data attributes | `data-kind=PRODUCT`, `data-domain`, `data-trust`, `data-popularity` = number of member assets, `data-name`, `data-recent` = `lastRefreshedAt` epoch seconds |
| Search text | name, description, owner name, domain label, tag labels, and for every member asset: qualified name, business name, and glossary label + synonyms of each of its columns' terms |

#### 3.2.5 Asset card

| Element | Source |
|---|---|
| Kind badge | `kind.<Asset.kind>` (missing kind → OTHER), CSS class per kind |
| Trust badge | `Asset.trustScore` |
| Title (link) | `businessName`, else `qualifiedName`; opens `record:./assetKey='<asset key>'` (`FormHtml.predicate`) |
| Qualified name line | shown when different from the title |
| Description | `description`, else `marketplace.noDescription` |
| Facts | Source (source label, else raw id), Owner (person name), Refresh (as for products), Columns (count; omitted when 0) |
| Chips | sensitivity (`sensitivity.<value>`, coloured), drift chip `card.drift` = number of columns with `driftFlag=true`, reads chip `card.reads` = `queryCount30d` when > 0, tag chips (asset tags plus distinct tags of its columns, max 4 then "+N") |
| Actions | **Open**; **Request access** (`data-request-asset=<asset key>`, modal label = qualified name) |
| Data attributes | `data-kind`, `data-domain`, `data-trust`, `data-popularity` = `queryCount30d` (0 when missing), `data-name`, `data-recent` = `lastSeen` epoch |
| Search text | name, qualified name, description, owner name, steward name, source label, domain label, kind label, tag labels, glossary label + synonyms of the columns' terms, column names |

#### 3.2.6 Client-side behaviour

- Search is a case-insensitive substring match on `data-search` (lower-cased English); kind, domain and search
  combine with AND.
- Sorting happens inside each grid: `name` ascending; `popularity`, `recent`, `trust` descending.
- Sections without visible cards are hidden; the counter reads "N result" / "N results".
- Links written as `/ui/advanced/data/` are rewritten to the current perspective (same mechanism as 1.5).

#### 3.2.7 Request-access modal and submit

Fields (posted as request parameters through the hidden submit button):

| Field | Name | Default / constraint |
|---|---|---|
| Target (hidden) | `ftmkAsset` or `ftmkProduct` | set by the card button; the other one emptied |
| Requester | `ftmkRequester` | pre-filled with the session user id; editable free text |
| Purpose | `ftmkPurpose` | select ANALYTICS (Analysis), REPORTING, ML (Machine learning), OPERATIONS, AUDIT, OTHER |
| Reason | `ftmkReason` | textarea, placeholder `request.reasonHint` |
| Duration (days) | `ftmkDays` | number input, value 90, `min=1`, `max=730` (client only) |

Buttons: **Cancel** (closes the modal), **Send the access request** (clicks `ftmkSubmit`; if absent just closes).
Hint text: `request.hint`.

Server processing (`createRequest`):

1. Parameters are trimmed; missing ones become empty.
2. No asset and no product → warn `request.nothingSelected`, nothing written.
3. Empty reason → warn `request.reasonRequired`, nothing written.
4. Requester = the typed value, else the session user id.
5. In a `ProgrammaticService` for the session on the catalog dataspace, creates an `AccessRequest` with
   `requester`, `asset` or `dataProduct` (the other null), `purpose` (empty → `ANALYTICS`), `reason`,
   `durationDays` = `max(1, parsed ftmkDays)` or 90 when unparsable (no upper bound server-side), `requestedAt` = now,
   `status` = `PENDING`.
6. Failure → warn `request.failed` with the exception message. Success → ok `request.sent` ("Access request #N sent to
   the data owner.").

The request is written with the user's own permissions (no `setAllPrivileges`). `AccessRequestTrigger` then derives
`dbUser` and launches `CatalogAccessRequest` (section 8.1).

---

### 3.3 Record forms (`CatalogForm`, `RelatedPane`, `AssetPanes`, `SourcePanes`)

#### 3.3.1 General structure

`CatalogForm extends UIForm`; the layout is picked from the current table path (`layoutFor`). The body is a
`UIFormPaneWithTabs`:

- **Home tab** (`OverviewPane`):
  - On an existing record (not in creation):
    - `contextualReturn` binding (1.5);
    - **hero band**: table label + `#id` when the record has a numeric `./id`; title (layout title paths, first
      non-empty, else record label; lineage edges show `fromAsset[.fromColumn] → toAsset[.toColumn]` with column
      names); subtitle (subtitle paths joined by " · ", HTML allowed so foreign keys are links); enumeration chips;
      trust badge when the layout has a score path holding a number; **Open in its tool ↗** (`form.openInTool`) when
      the record has a `./url` starting with `http://` or `https://` (opens a new tab, `rel=noopener`);
    - **counter strip** (section 3.3) when the layout defines counters.
  - **Panels**: one `<section>` per layout section whose paths exist in the table (association nodes skipped); each
    panel holds a single `startTableFormRow()` … `endTableFormRow()` block with one native `addFormRow` per field, so
    EBX validation, permissions, history and Save / Revert apply. Wide sections span the grid.
  - **"Other fields" panel** (`form.section.other`, wide): every non-association field of the table not named by a
    section. `./id` is excluded when the record has a numeric id, or in creation mode on every table except `Source`
    (whose `id` is typed by the user).
- **Related tabs**: one tab per layout tab, title `form.tab.<key>`.

A table without a layout gets no hero content beyond the table label and shows all its fields in the "Other fields"
panel.

*Updated for 1.6.0:* 41 of the 44 tables declare `CatalogForm` (`AccessRight`, `BackgroundTask` and `DQScoreSnapshot`
have no record form); ten of them have no layout (`TaggingSettings`, `TrustSettings`, `Favorite`, `AssetView`,
`AssetAuditLog`, `CustomAttributeDefinition`, `Policy`, `ProductField`, `SavedSearch`, `DashboardWidget`). The tabs of
each table are listed in its section of chapter 4. The *Data quality* tab of an asset, column, glossary term, domain,
data product and scorecard is computed only when it is opened: the tab writes an empty box, and its script asks the AJAX
component `ebx-data-catalog@DataQuality` (`DataQualityAjax`, declared in `module.xml`) once the box is displayed. The
subsections 3.3.2 to 3.3.7 describe the layouts as of September and were not re-checked. *1.7.0:* the Data preview and
Governance policies tabs and the Model tab of a source are described in section 3.17.

#### 3.3.2 Layouts per table

Columns lists used by related tabs (`CatalogForm` constants):

| Constant | Columns |
|---|---|
| `ASSET_COLUMNS` | qualifiedName, kind, businessName, domain, owner, trustScore, sensitivity, status, lastSeen |
| `COLUMN_COLUMNS` | name, asset, dataType, glossaryTerm, sensitivity, tags, lastNullRate, driftFlag |
| `PRODUCT_COLUMNS` | name, code, domain, owner, trustScore, status |
| `TERM_COLUMNS` | label, code, status, owner |
| `SUGGESTION_COLUMNS` | tag, column, origin, confidence, status, suggestedAt, decidedBy |
| `REQUEST_COLUMNS` | requester, asset, dataProduct, purpose, status, requestedAt, revokeAt, decidedBy |
| `ALERT_COLUMNS` | title, severity, kind, asset, column, status, createdAt, sentAt |
| `SNAPSHOT_COLUMNS` | profileDate, rowCount, nullRate, distinctCount, uniqueRate, minValue, maxValue, meanValue, driftFlag, driftReason |
| `RUN_COLUMNS` | externalRunId, status, startedAt, endedAt, producer, message |
| `EDGE_COLUMNS` | fromAsset, fromColumn, toAsset, toColumn, transformationType, job, origin, active, lastSeen |
| `SAMPLE_COLUMNS` | sampledAt, sampleSize, processed, summary |

| Table | Title / subtitle / chips / score | Panels (section key: fields) | Tabs (key: content, filter, sort) |
|---|---|---|---|
| `Asset` | businessName → qualifiedName / qualifiedName / kind, status, sensitivity / trustScore | identity: source, kind, schemaName, physicalName, qualifiedName, url · documentation: businessName, description, domain · people: owner, steward, technicalExpert · service: refreshFrequency, slaDescription, lastRefreshedAt · health: trustScore, sensitivity, tags, status · technical: rowCount, queryCount30d, assetKey, firstSeen, lastSeen | columns: `AssetPanes.ColumnsPane` · lineage: `AssetPanes.LineagePane` · requests: AccessRequest `./asset={key}`, requestedAt desc · alerts: Alert `./asset={key}`, createdAt desc |
| `Source` | label / id / platform, environment, lastScanStatus, active | identity: id, label, description, platform, environment, active · connection: connector, schemaFilter, lineageNamespace, owner · access: grantSql, revokeSql · scan: lastScanAt, lastScanStatus, lastScanMessage | assets: Asset `./source={key}`, qualifiedName asc · model (1.7.0): `SourceModelPane` (section 3.17.3) · flows: `SourcePanes.FlowsPane` |
| `Column` | businessName → name / columnKey / dataType, sensitivity, status, driftFlag, primaryKey | identity: asset, name, position, dataType, nativeType, nullable, primaryKey, expression · documentation: businessName, description, glossaryTerm · classification: sensitivity, tags · profile: lastProfiledAt, lastNullRate, lastDistinctCount, driftFlag, driftReason · changes: previousDataType, dataTypeChangedAt, status, columnKey, firstSeen, lastSeen | history: ProfileSnapshot `./column={key}`, profileDate desc, with a header sparkline of the last 30 profiles · lineage (title key `form.rel.edges`): LineageEdge `./fromColumn={key} or ./toColumn={key}`, lastSeen desc · suggestions: TagSuggestion `./column={key}`, suggestedAt desc · alerts: Alert `./column={key}` · samples: ColumnSample `./column={key}`, sampledAt desc |
| `Domain` | label / code / — | identity: code, label, description · governance: owner, steward, displayOrder | assets: `./domain={key}` · products: DataProduct `./domain={key}`, name asc · terms: GlossaryTerm `./domain={key}`, label asc |
| `Tag` | label / code / family, sensitivity, autoApply, active | identity: code, label, family, sensitivity, description · detection: detectionPattern, detectionThreshold, autoApply, active | taggedColumns: Column whose multi-valued `tags` contains the tag code (Java matcher), name asc · taggedAssets: Asset whose `tags` contains it · suggestions: TagSuggestion `./tag={key}` |
| `GlossaryTerm` | label / code / status | definition: code, label, definition, synonyms · governance: domain, owner, status, relatedTerms | columns (title `form.rel.linkedColumns`): Column `./glossaryTerm={key}`, name asc |
| `Job` | name / namespace / orchestrator, lastRunStatus | identity: namespace, name, orchestrator, description, sourceCodeLocation, owner · runs: lastRunAt, lastRunStatus | runs: Run `./job={key}`, startedAt desc · edges: LineageEdge `./job={key}` |
| `Run` | externalRunId / job / status | identity: job, externalRunId, producer · execution: status, startedAt, endedAt, message | edges: LineageEdge `./run={key}` |
| `LineageEdge` | computed "from → to" / — / transformationType, origin, active | endpoints: fromAsset, fromColumn, toAsset, toColumn · transformation: transformationType, transformation, job, run, confidence · tracking: origin, active, edgeKey, firstSeen, lastSeen | none |
| `ProfileSnapshot` | columnKey / profileDate / driftFlag | identity: column, asset, columnKey, profileDate, profiledAt, runId · volumes: rowCount, nullCount, nullRate, distinctCount, uniqueRate · statistics: minValue, maxValue, meanValue, stdDev, minLength, maxLength, avgLength · drift: driftFlag, driftScore, driftReason | none (method / sampleSize fall into "Other fields") |
| `TagSuggestion` | tag / column / status, origin | suggestion: column, tag, origin, confidence, suggestedAt · decision: status, decidedBy, onBehalfOf, decidedAt, decisionComment · evidence (wide): evidence | none |
| `Alert` | title / asset / severity, kind, status | what: kind, severity, title, asset, column · message (wide): message · dispatch: recipients, status, createdAt, sentAt, workflowInstance · acknowledgement: acknowledgedBy, acknowledgedAt | none |
| `ColumnSample` | columnKey / sampledAt / processed | identity: column, asset, columnKey, sampledAt, sampleSize, processed · content (wide): values, summary | none |
| `DataProduct` | name / code / status / trustScore | identity: code, name, description, domain, url · people: owner, technicalExpert, refreshFrequency, slaDescription, lastRefreshedAt · health: trustScore, tags, status · members: assets | members: Asset rows whose key is listed in the product's `assets` (Java matcher), qualifiedName asc · requests: AccessRequest `./dataProduct={key}`, requestedAt desc |
| `AccessRequest` | requester / asset · dataProduct / status, purpose | request: requester, dbUser, asset, dataProduct, purpose, durationDays, requestedAt · reason (wide): reason · decision: status, decidedBy, onBehalfOf, decidedAt, decisionComment · routing: approver, approvalRoute, externalLinkExpiresAt, externalResumeId · access: grantedAt, revokeAt, revokedAt, grantRunId, workflowInstance | none |
| `Person` | displayName / code / kind, active | identity: code, displayName, kind, organisation, email, active · ebxAccess: ebxProfile · documentation (wide): notes | ownedAssets: Asset `./owner={key}` · stewardedAssets: `./steward={key}` · expertAssets: `./technicalExpert={key}` · ownedProducts: DataProduct `./owner={key} or ./technicalExpert={key}` · approvals: AccessRequest `./approver={key}`, requestedAt desc |
| `GovernanceSettings` | code / — / — | standIn: fallbackProfile, notifyExternal · approvalLinks: externalApprovalLinks, linkValidityDays, publicBaseUrl, linkSecret | none |

#### 3.3.3 Counter strips (`CatalogForm.stats`)

Keys are `form.stat.<label>`; `ftdc-warn` / `ftdc-bad` classes colour a counter.

| Table | Counters |
|---|---|
| Asset | columns (count); rows (`rowCount`, formatted `12.3k` ≥ 10 000, `1.2M` ≥ 1 000 000, "—" when missing); reads / 30 d (`queryCount30d`); upstream edges (active edges `toAsset` = asset); downstream edges (active edges `fromAsset` = asset); columns in drift (bad when > 0); pending requests (`status='PENDING'`, warn); open alerts (`NEW`, `DISPATCHED` or `SENT`, warn) |
| Source | assets; schemas (distinct `schemaName`); columns (sum over its assets); domains (distinct); flows (`SourcePanes.flows` count; warn when 0 and a connector is set) |
| Column | daily profiles (snapshot count); null rate (`lastNullRate` as %); distinct values; lineage edges (active, either end); suggestions to review (pending, warn) |
| Domain | assets; data products; glossary terms |
| DataProduct | assets (member count); access requests; pending requests (warn) |
| Job | runs; failed runs (`status='FAIL'`, bad); lineage edges |
| Tag | tagged columns (full scan of Column.tags); suggestions to review (pending, warn) |
| GlossaryTerm | linked columns |
| Person | assets owned; assets stewarded; requests waiting (`approver` = person and PENDING, warn); EBX access = the usable EBX profile (`People.profile`) formatted, or "—" with warn when none |

#### 3.3.4 Generic related tab (`RelatedPane`)

- Loads rows of the target table with the XPath filter (`{key}` replaced by the quoted primary key of the current
  record) and/or a Java matcher, optional sort; stops at **500 rows** (`limit`).
- In creation mode shows `form.saveFirst`.
- Header: `form.rel.<key>` with the row count, help text `form.rel.<key>.help`, optional header pane (column
  sparkline).
- Empty: `form.related.empty` ("Nothing yet.").
- More than **8 rows**: a quick filter box (`form.related.filter`) with a "shown / total" counter, substring match on
  the plain text of all cells.
- Table headers are the schema labels; cells rendered through `FormHtml.display`; the first cell is always a link to
  the row (label when empty); numeric cells right-aligned.
- Row highlighting (`rowClass`): `driftFlag=true` → warn; status `FAIL`, `FAILED`, `ERROR`, `REJECTED` → bad;
  `PENDING`, `PARTIAL` → warn.
- Tabs are read-only; they never modify data.

#### 3.3.5 Asset › Columns tab (`AssetPanes.ColumnsPane`)

Content, top to bottom:

1. Title `assetForm.columns.title` ("N columns") and help.
2. Stats: columns; classified (columns with at least one tag); suggestions to review (pending `TagSuggestion` rows
   of the asset's columns, warn); in drift (bad).
3. **Tag review bar** — shown when pending > 0, or classified > 0, or a language-model connector is configured
   (`LlmTagging.connectorId()` non-empty): text `assetForm.review.pending` (N waiting) or `assetForm.review.none`,
   button **Review tag suggestions** linking to the `TagReview` service for the asset (URL in 4.1).
4. **Freshness bar** (`AssetPanes.freshness`): `assetForm.fresh.summary` with
   - last profiled = most recent `Column.lastProfiledAt` of the asset's columns (else "never"),
   - last seen by a scan = `Asset.lastSeen` (else "never"),
   - last refreshed at source = `Asset.lastRefreshedAt` (else "unknown").
   When the source has a profile flow (`CatalogFlows.profileFlow(repository, sourceId)`), a **Re-profile this table**
   button (tooltip `assetForm.fresh.reprofile.title`) opens the ebx-connectors run service
   (`SourcePanes.runURI`) with `serviceParams` = base64 JSON `{"mapping":"<flow id>","inputs":"tables=<qualifiedName>","dryRun":"false"}`.
   The run itself still needs a click on **Run** in the Connectors screen. Without a profile flow the bar appends
   `assetForm.fresh.noFlow` and shows no button.
5. **Estimated-profile banner** (`sampledNotice`, lot 20) when at least one column's latest snapshot has
   `method = SAMPLE`: `assetForm.sampled.partial` (sample size < row count; figures marked ≈) or
   `assetForm.sampled.whole`; for `kind = TOPIC` adds `assetForm.sampled.topic`. Sample size / rows are the maxima
   over the sampled columns.
6. Empty state `assetForm.columns.empty` when no column.
7. **Columns table** sorted by `position`:

| Column | Content |
|---|---|
| # | position |
| Column | name (link to column record), **PK** badge when `primaryKey`, business name or description below |
| Type | `dataType`; `nativeType` below when different (case-insensitive); expression (DAX/SQL) truncated to 117 chars + "..." with full text as tooltip; "was <previousDataType>" when it differs; "NOT NULL" when `nullable=false`; (1.7.0) "FK → table" or "FK → table.column" when the scan stored `referencedTable` (the column is left out when several tables are named) |
| Glossary term | term label, else code |
| Classification | sensitivity chip; one chip per tag (label, family colour); "N to review" chip for pending suggestions |
| Nulls | `lastNullRate` as %, prefixed "≈" when estimated; "—" when missing |
| Distinct | `lastDistinctCount`, "≈" when estimated |
| Health | Drift chip + drift reason; else OK when profiled; else "not profiled"; then a null-rate sparkline of the **last 14** snapshots |

Estimated = latest snapshot `method = SAMPLE` and `sampleSize < rowCount`.

#### 3.3.6 Asset › Lineage tab (`AssetPanes.LineagePane` + `lineage.js`)

Server side:

- Upstream edges: `LineageEdge` with `toAsset` = asset and `active=true`; downstream: `fromAsset` = asset and active.
- Impact: `Lineage.downstream(dataset, columns of the asset, [asset], IMPACT_LIMIT)` (breadth-first, depth up to
  `Lineage.MAX_DEPTH`).
- Per-render cache (`Lookups`) of assets, columns, jobs and sources.

Constants:

| Constant | Value | Meaning |
|---|---|---|
| `MAP_FLAT_MAX` | 8 | a map side lists assets flat up to 8, grouped by source above |
| `GROUP_PAGE` | 8 | assets per source group before "Show more" |
| `EDGE_PAGE` | 50 | edge rows before "Show more"; grouped pairs start collapsed above this count |
| `PAIR_PAGE` | 25 | asset pairs per page when edges are grouped |
| `GROUP_EDGES_ABOVE` | 20 | edge tables group rows by linked asset above this count (only if some asset has several edges) |
| `IMPACT_PAGE` | 50 | impact items before "Show more" |
| `IMPACT_LIMIT` | 500 | impact walk stops at 500 columns/assets ("500+" and `assetForm.lineage.impactTruncated`) |
| `EDGE_RENDER_LIMIT` | 2000 | maximum edge rows written per direction; the rest counted in `assetForm.lineage.edgesTruncated` with a link to the LineageEdge table |

Content:

1. Title + help (`assetForm.lineage.title` / `.help`).
2. **Toolbar** (only when there is at least one edge): text filter (asset, column, owner, transformation, job); one
   toggle chip per `origin` (with count) when there are 2+ origins; job select ("All jobs" + jobs sorted by name,
   shown as `name (orchestrator)`) when 2+ jobs; depth select "Impact up to N hop(s)" 1..MAX_DEPTH (default
   MAX_DEPTH) when there is an impact; live counter "X of Y links match".
3. **Map**: Upstream column | the asset (kind + qualified name) | Downstream column, with arrow glyphs. Each node is a
   link to the asset (kind, qualified name, owner name). Nodes sorted by `queryCount30d` desc then qualified name.
   Above 8 assets per side: collapsible `<details>` per source (platform label, source label, count; largest group
   first; open when there is only one group). "nothing recorded" when a side is empty.
4. **Impact**: "Impact: N downstream column(s) or asset(s)", help text, list nearest first with owner and "N hops"
   when depth > 1; paged.
5. **Incoming edges (N)** and **Outgoing edges (N)** tables: From, arrow, To (`qualifiedName.columnName`),
   Transformation (type code + expression), Job, Origin (chip + lastSeen). Sorted by linked asset name, asset key, then
   endpoints. Grouped mode: one `<tbody>` per linked asset with a clickable header (twisty, asset link, "N link(s)")
   that toggles collapse. "No edge." when empty.

Client side (`lineage.js`, inlined, cached once per classloader, empty string if the resource is missing — the tab
then shows everything unfiltered):

- Filters apply to every `.ftln-page` block: text term against `data-q`; origin chips switch an origin off/on;
  job select matches the job part of `ORIGIN|jobId` link keys; depth select hides impact items deeper than chosen.
- A map node matches when at least one of its link keys passes the origin/job filters.
- Paging: each block shows `data-page` items; "Show N more (M left)" increases the limit by one page.
- Groups (`<details>`) are hidden when nothing matches and auto-open when a text search matches inside.
- "Nothing matches the filters." per block; group counters show "matched/total".

#### 3.3.7 Source › Flows tab (`SourcePanes.FlowsPane`)

- Reads the Connectors dataset as data (`CatalogFlows.connectorsDataset`), table `/root/Mapping`, filter
  `./connector='<Source.connector>'`, keeping mappings whose label ends with `": <sourceId>"` or contains
  `": <sourceId> /"` (child flows).
- Empty: `form.flows.noConnector` when the source has no connector, else `form.flows.empty`.
- One card per mapping: direction chip (`OUTBOUND` → out, else in), Active/Inactive chip, label, description,
  operation, target table; **Edit** (mapping record) and **Run** (only when the mapping has dataspace, dataset and
  table path).
- `runURI(mapping[, params])` = `/ebx-ui/ui-node/data/B<dataspace>/<dataset><tablePath>?service=ebx-connectors@ConnectorSync&serviceMode=TABLE_VIEW&serviceParams=<base64 JSON>`,
  JSON always containing `"mapping":"<id>"` plus extra params. Plain query parameters are not used because ebx-ui
  routes drop them.
- `scanFlow(flows, sourceId)` = the mapping labelled exactly `Catalog scan: <sourceId>`.

---

### 3.4 Tag review service (`TagReviewUserService`)

Record service `TagReview` on an `Asset` record. Stylesheets `record-form.css?v=14`, `tag-review.css?v=2`.

#### 3.4.1 Entry points

- Toolbar action on an asset record.
- Columns tab button (3.5). URL built by `TagReviewUserService.uri(asset)`:
  `/ebx-ui/ui-node/data/<dataspace>/<dataset>/root/Asset?predicate=./assetKey%3D'<asset key>'&service=TagReview&serviceMode=RECORD`
  (the predicate, built by `FormHtml.predicate`, is URL-encoded except its slash, which must stay unencoded; `%2F` fails to load).
- `CatalogTagReview` work item (the user task opens the asset record; its description tells the reviewer to use this
  service).

#### 3.4.2 Frame

- Title `review.title` ("Tag review: <qualified name or asset key>").
- Left: submit button labelled `review.accept`, id `ftrvSubmit`, hidden by script; every page action posts through it
  with a hidden `ftrvAction`.
- Right: Close (no "leave modified form" prompt).
- No asset (record missing) → `review.noAsset`.

#### 3.4.3 Page content

1. **Header**: asset label; help `review.help`; reviewer line:
   - route `NO_APPROVER` → `review.reviewer.none` (governance profile named);
   - route `ON_BEHALF` → `review.reviewer.external` (person name + governance profile);
   - otherwise `review.reviewer` (person name).
   Responsible = `Stewardship.forTagReview`: asset steward → asset owner → domain steward → domain owner.
   When a review workflow is open (`TagReviews.reviewOpen`: `Asset.tagReviewInstance` set and either opened less than
   10 minutes ago, engine unavailable, or instance still running), appends "review task open since
   <tagReviewOpenedAt yyyy-MM-dd HH:mm>". Link **Back to the asset**.
2. **Notice** banner (ok / warn).
3. **Stats**: to review (pending, warn when > 0), tags in place (ACCEPTED + APPLIED), rejected.
4. **Language-model panel** (4.5).
5. **Toolbar**: Select: All pending / Pending 80 % and more / None; "N selected" counter; comment textarea
   (`ftrvComment`, "stored with each decision"); **Accept selected** / **Reject selected** (disabled while nothing is
   ticked).
6. Done banner when nothing is pending: `review.allDone` (a review is open: "complete the task in your inbox (Done)")
   or `review.nothingPending`.
7. Three sections: **Waiting for a decision (N)**, **Tags in place (N)**, **Rejected (N)** — suggestions of the
   asset's columns (`TagReviews.suggestions`, most recent first). Table columns: checkbox, Column (link + data type),
   Tag (chip by family + tag sensitivity), Detected from (`review.origin.REGEX|NAME|LLM|MANUAL`, empty = Manual),
   Confidence (bar + %, clamped 0–100), Evidence, Decision (pending: suggested date; decided: status label, decidedBy
   · decidedAt, comment). Every row has a checkbox, so tags in place and rejected ones can be selected too.

#### 3.4.4 Bulk decision (`decide`)

- `ftrvAction` = `ACCEPT` → status `ACCEPTED`, `REJECT` → `REJECTED`; `ftrvIds` = comma-separated suggestion keys, each URL-encoded (`TagReviewUserService.formId`: the key holds the column key, which can contain commas and spaces).
- No key, unknown action or no dataset → warn `review.nothingSelected`.
- One transaction (`ProgrammaticService`, user session, no privilege elevation) calling `TagReviews.decide`:
  - unknown keys skipped;
  - a suggestion already in the target status, or ACCEPT on an APPLIED one, is counted unchanged;
  - otherwise sets `status`, and `decisionComment` (trimmed, max 1000 chars) when a comment is given.
  - Applying / taking back the tag, `decidedBy`, `decidedAt`, `onBehalfOf` are handled by the suggestion trigger
    (backend).
- Result: ok `review.done.ACCEPTED` / `review.done.REJECTED` with the changed count, plus `review.unchanged` when some
  were already in that state; warn `review.failed` on error.

Client selection rules: "All pending" ticks only PENDING rows; "Pending 80 % and more" ticks PENDING rows with
confidence ≥ `STRONG_CONFIDENCE` (80); "None" unticks all.

#### 3.4.5 Language model on demand (lot 19)

Shown only when `LlmTagging.connectorId()` is non-empty (the `TaggingSettings DEFAULT` record's `llmConnector`, else
system property `ebx.catalog.llm.connector`) — independent of whether the automatic pass is enabled.

**Permission** (`TagReviews.canAskModel`): administrators; members of the governance profile
(`GovernanceSettings.fallbackProfile`); users acting for the asset's tag-review responsible person (their EBX user, or a
member of their EBX role). Others see `review.llm.notAllowed`.

**States of the panel** (instance fields kept between requests: `llmReport`, `llmRows`, `llmToken`, `sampleInstance`,
`sampleSince`, `sampleAllColumns`):

| State | Display |
|---|---|
| Waiting for a sample | spinner + `review.llm.waiting` (elapsed seconds); page auto-posts `LLM_WAIT` every `SAMPLE_POLL_MS` = 3000 ms |
| No proposal yet | form (below) |
| Proposals returned | preview table (below) |

**Form** (`writeModelForm`):

- Scope radio `ftrvLlmScope`: `UNTAGGED` (default; "Columns without a tag or a pending suggestion (N)") or `ALL`
  ("All active columns, tagged ones included (N)"). Counts from `LlmTagging.columnCounts` = {active columns, untagged
  without open suggestion, columns whose recent sample values are still kept in memory}.
- Checkbox `ftrvLlmResample` "Re-sample this table first": enabled only when the source has a sample flow and the
  settings send values (`values` ≠ `none`); pre-ticked when additionally fewer columns have kept values than active
  columns.
- Button **Ask the model** → `LLM_ASK`.
- Note: `review.llm.values.none` when values are not sent; else `review.llm.values` (kept for X of Y columns, sent
  masked / as they are) plus `review.llm.noSampleFlow` when there is no sample flow.

**Actions** (`decideModel`):

| Action | Behaviour |
|---|---|
| `LLM_DISCARD` | Clears proposals and the notice. No permission check. |
| `LLM_DECIDE` | `saveModel` (below). No permission re-check (the token protects the list). |
| `LLM_ASK` | Requires `canAskModel`. With resample ticked: `TagReviews.launchSample` launches the published workflow `CatalogSample` (property `ebx.catalog.sampleWorkflow`) with `dataspace`, `dataset`, `tablePath`, `mappings` (flow id) of the source's sample flow and `inputs=tables=<qualifiedName>`, label "Catalog sample: <asset>"; holds the automatic LLM pass off the asset for 10 minutes; notice `review.llm.sampling`; launch error → `review.llm.sampleFailed`. Without resample: asks the model at once. |
| `LLM_WAIT` | Requires `canAskModel` and a pending sample. While the instance runs and less than `SAMPLE_WAIT_MS` = 180 000 ms elapsed, does nothing (page polls again). Then releases the automatic hold and asks the model; if the sample was still running, the notice is a warning with `review.llm.sampleLate`. |

**Asking** (`ask`): `LlmTagging.unavailable` (no connector, or connector cannot be loaded) → warn
`review.llm.unavailable`. Otherwise `LlmTagging.preview(repository, session, assetId, allColumns)` — nothing is
written. Each proposal gets a state from `TagReviews.proposalState`:

| State | Condition |
|---|---|
| `GONE` | column no longer exists |
| `IN_PLACE` | tag already on the column, or an ACCEPTED/APPLIED suggestion exists |
| `PENDING` | a pending suggestion for that column and tag exists |
| `REJECTED` | rejected before (label shows the highest rejected confidence) |
| `LOW` | new, confidence under `minConfidence` (settings, default 50) |
| `NEW` | new |

Rows are sorted by column name then confidence desc; a fresh random token (UUID) is issued. Model errors → warn
`review.llm.errors` (errors joined by " | "); otherwise ok `review.llm.asked` (N proposals for M columns).

**Preview**: meta line `review.llm.meta` (provider or connector, model, columns sent, calls, columns with values,
minimum confidence). No proposal → `review.llm.nothing` and **Ask again** (`LLM_DISCARD`). Otherwise bulk setters:
"Accept new and pending 80 % and more" (NEW or PENDING rows with confidence ≥ 80 that offer ACCEPT), "Send new ones to
review" (NEW or LOW rows offering REVIEW), "Ignore all"; table Column, Tag, Confidence, Reason given by the model,
Where it stands, Decision select:

| State | Options |
|---|---|
| `IN_PLACE`, `GONE` | disabled ("—") |
| `PENDING` | Ignore, Accept, Reject |
| `REJECTED` | Ignore, Accept, To review |
| `NEW`, `LOW` | Ignore, Accept, To review, Reject |

Rows are coloured by the chosen decision; comment textarea `ftrvLlmComment`; **Save decisions (N)** (disabled at 0)
→ `LLM_DECIDE` with `ftrvLlmChoices` = `index:ACTION;…`; **Discard**.

**Saving** (`saveModel`): the posted token must equal the current one and proposals must still be in memory, else warn
`review.llm.expired`. Choices with bad index or action are ignored; none left → `review.llm.nothingChosen`. One
transaction `TagReviews.decideProposals` (comment trimmed, max 1000):

| Choice | Effect |
|---|---|
| any, column or tag gone, or tag already on the column | unchanged |
| ACCEPT, no in-place suggestion | pending suggestion → ACCEPTED (with comment); else creates an `LLM` suggestion ACCEPTED (decidedBy = user, decidedAt, comment, onBehalfOf) and applies the tag (`Tagging.apply`) |
| REVIEW, nothing in place and nothing pending | creates an `LLM` suggestion PENDING (no decider) — the normal review workflow opens |
| REJECT, nothing in place, and a pending one exists or the previous rejection had lower confidence | pending → REJECTED; else creates an `LLM` suggestion REJECTED (rejection memory) |
| other combinations | unchanged |

Created suggestions carry `evidence` = model evidence (or "Language model") + " (asked on demand by <user>)", max 2000
chars, `confidence` clamped 0–100, `suggestedAt` now. Result `review.llm.saved` ({accepted}, {sent to review},
{rejected}, {unchanged}); proposals cleared.

---

### 3.5 Explorers (`CatalogExplorerUserService`)

One class, two modes (`assets`, `sources`), services `AssetExplorer` and `SourceExplorer`. *Updated for 1.6.0:* a third
mode, `products`, serves the service `ProductExplorer` on `/root/DataProduct`, and the source explorer has a *+ New source*
button (section 3.15); the subsections below describe the first two modes as of September. Stylesheets
`marketplace.css?v=3` + `explorer.css?v=2`. Read-only (no submit button; Close only). Title
`explorer.<mode>.label`.

#### 3.5.1 Navigation between pages

- `setupObjectContext` computes the URL of the other explorer: if the service runs in a perspective, the perspective
  action item (walking section items recursively) whose parameter `service` equals the service name or whose service
  key ends with `@<name>` → `/ebx-ui/ui/custom/<perspective>/action/<itemId>`; otherwise the native table view with
  `?service=<name>&serviceMode=TABLE_VIEW`.
- Tool bar links: the other explorer; **Table view** (native table, marked `data-ftdc-rewritten` so it is **not**
  rewritten into the perspective — an unmatched `/ui/custom/.../data/` URL collapses the perspective menu).
- Browser storage is keyed by the EBX user (`BrowserStorage`, `user-storage.js`, OPERATIONS.md section 4.3).
- Every card with `data-origin` stores `ftdcOrigin:<user>` = `{id: "<tablePath>|<pk>", url: top location}` in sessionStorage
  when one of its top-window links is clicked, so the record form's Close returns to the explorer.
- View toggle Cards / List (localStorage `ftcxView:<user>`). "More filters" / "Fewer filters" toggle (localStorage
  `ftcxMoreOpen:<user>`; badge = number of active folded filters; opens automatically when a folded filter is pre-selected).
- Filter handoff: sessionStorage `ftcxFilter:<user>` is read once and removed (`take`); the asset page pre-selects `source`, the
  source page looks for `platform` (never set by any button).

#### 3.5.2 Asset explorer

- Data: sources sorted by label; domains by display order; tags; column statistics per asset (count, drift count,
  profiled count, names, distinct column tags); **all** assets (every status) sorted by qualified name.
- Sorts: name (asc), trust, columns, rows, recent (`lastSeen`), popularity (`queryCount30d`) — all descending except
  name.
- Visible filters: Source (label, count), Kind (schema label, count). Folded: Domain (count), Sensitivity
  (PUBLIC, INTERNAL, CONFIDENTIAL, RESTRICTED; no count), Status (count; missing → ACTIVE), Health flags (no count):
  `drift` (≥ 1 drifting column), `unclassified` (no asset/column tag and no sensitivity), `undocumented` (no
  description or no owner), `notProfiled` (no profiled column), `noDomain`.
- Groups: one section per source (platform badge, source label linking to the source record, environment badge,
  visible-card count, description), then "Without source" for unknown/empty sources.
- Card: kind; trust badge (omitted when no score); title = business name or qualified name (record link); qualified
  name when different; description or `marketplace.noDescription`; facts Schema, Columns, Rows (formatted), Owner,
  Domain, Last seen; chips status (unless ACTIVE), sensitivity, drift count, "Not profiled" (columns exist but none
  profiled), up to 3 tags then "+N"; actions **Open** (primary) and **Source** (source record, when known).
  Status CSS: DEPRECATED dashed border, DELETED faded.
- Search: name, qualified name, description, owner, steward, schema, source label, domain label, kind label, tag
  labels, column names.

#### 3.5.3 Source explorer

- Data: all sources by label; per source asset count, kinds, schemas, domains, words (qualified and business names,
  capped at 4000 chars), column and drift counts.
- Sorts: name, assets, columns, recent (`lastScanAt`).
- Visible filters: Platform (count), Environment (count). Folded: State (active / inactive, `active` null counts as
  active), Last scan (status labels; missing → NEVER).
- Single section "N sources" + hint.
- Card: platform badge, environment badge, Active/Inactive chip (inactive cards faded); label (record link) and id;
  description; numbers grid assets / columns / schemas / in drift (red when > 0); facts Connector (or
  `explorer.noConnector`), Owner, Last scan (status label + date), Domains, Lineage namespace, Flows ("N flow(s)");
  chips last-scan status + up to 4 "N <kind>" breakdown chips; actions **Open**, **Browse N assets** (when assets
  exist: stores `{source:id}` in `ftcxFilter`, navigates to the asset explorer), **Scan now** (when a
  `Catalog scan: <id>` flow exists with a target table: link to the Connectors run service on it, tooltip
  `explorer.card.scanHint`; the Connectors screen still requires Run).
- Search: label, id, description, platform label, connector, owner name, lineage namespace, schema filter, domain
  names, asset names.

---

### 3.6 MCP endpoint (`CatalogMcpEndpoint`)

`POST /ebx-data-catalog/rest/mcp`: MCP over streamable HTTP (JSON-RPC 2.0, one JSON answer per request, no server-sent
events), authenticated like any EBX REST call (Basic, token, session). A custom module cannot register a native EBX MCP
server, hence this endpoint. `GET` and `DELETE` answer 405. Turned off with `-Debx.catalog.mcp=false`.

The tools are read-only, return metadata and never data values, and answer with the caller's permissions;
`tools/list` shows only the tools the caller may call (`CatalogRights` TOOLS):

| Tool | Right | Answers |
|---|---|---|
| `catalog_search` | CONSUME | data products, assets, columns and glossary terms that match words; a term or one of its synonyms also finds the columns linked to it (`query`, `kinds`, `limit`) |
| `describe_product` | CONSUME | a data product and its contract: owner, status, trust score, SLA, member tables, output ports and their contract fields |
| `describe_asset` | CONSUME | a table, view, file or report: owner, steward, domain, sensitivity, tags, trust score, products, and its columns with business name, term, sensitivity, tags and profile |
| `explain_term` | CONSUME | a glossary term: definition, synonyms, domain, owner, status, tags, the columns that hold it and the products that publish it |
| `get_lineage` | CONSUME | upstream and downstream links of a table or column, with transformation and job (`direction`, `depth` default 2, at most 5) |
| `check_freshness` | CONSUME | a verdict on a product or table: freshness of each table and output port against its frequency, trust score, open data-health alerts |
| `get_contract` | CONSUME | the data contract of an output port, or of every port of a product, in ODCS v3 |

Bounds: `-Debx.catalog.mcp.maxBodyBytes`, `.maxBatch`, `.searchScanRows`.

---

### 3.7 REST API

Base: `/ebx-data-catalog/rest/v1`. Default media type JSON. Errors from `CatalogResource.fail` and
`ApprovalResource.json` are `{"error": "<message>"}`.

#### 3.7.1 `CatalogResource` and the right of each route

Every route asks a catalog right (`CatalogRights.ROUTES`); some ask more on top (the EBX permission on the record, the asset's reviewer, the governance profile), as the code comments of that map say. A state-changing request must also pass `CsrfGuard`: an `X-Requested-With` header (the module's screens send `X-Requested-With: ebx-catalog-client`), an `Origin` or `Referer` naming this server, or an `Authorization` header without a foreign origin.

| Method + path | Right | Query parameters | What it does |
|---|---|---|---|
| `GET /v1/lineage/neighbors` | CONSUME | `asset`, `direction` (default down), `offset` (default 0), `limit` (default 25) | upstream or downstream assets of an asset, one page at a time (lineage screens) |
| `GET /v1/lineage/links` | CONSUME | `asset`, `other`, `column`, `limit` (default 300) | the column links between two assets |
| `GET /v1/lineage/attributes` | CONSUME | `asset` | the columns of an asset as the lineage screens show them |
| `GET /v1/ports/{id}/contract` | CONSUME | `format` (default yaml) | the data contract of an output port (`format`, default `yaml`) |
| `GET /v1/tagging/llm` | STEWARD | `connector` | state of the language-model tagging (connector, provider, model) |
| `POST /v1/tagging/llm` | STEWARD | `asset`, `connector`, `dryRun` (default false), `async` (default false) | language-model tagging of the active untagged columns of one asset; `async=true` answers 202 with a background job |
| `POST /v1/glossary/suggestions` | STEWARD | `asset`, `llm` (default false), `connector`, `dryRun` (default false), `all` (default false), `async` (default false) | term suggestions for one asset (`asset`) or the whole catalog (`all`), optionally with the language model (`llm`) |
| `POST /v1/approvals/requests/{id}/decision` | STEWARD | — | answer on an approver's behalf while the request waits on its link |
| `GET /v1/approvals/requests/{id}/link` | STEWARD | — | the approval link of a waiting request |
| `POST /v1/products/{code}/usage/draft` | OWN | `dryRun` (default false), `connector`, `async` (default false) | language-model draft of the usage questions and limits of a product |
| `POST /v1/ports/{id}/publish` | OWN | `dryRun` (default false) | launches the publication of a port (`dryRun=true`: a simulation) |
| `POST /v1/openlineage` | ADMINISTER | `dryRun` (default false) | imports OpenLineage RunEvents and JobEvents (one object or an array; `dryRun`) |
| `POST /v1/tagging/reviews` | ADMINISTER | — | opens the tag review of every asset with pending suggestions |
| `GET /v1/status` | ADMINISTER | — | version, build, routes, bounds and settings of the module |
| `GET /v1/jobs/{id}` | CONSUME | — | state of a background job (its owner or a catalog administrator only) |
| `POST /v1/jobs/{id}/cancel` | CONSUME | — | cancels a background job |
| `GET /v1/dq/rules/{id}/failing.csv` | CONSUME | — | the failing records of a rule, as CSV, values masked as on the rule page |
| `POST /v1/preview` | CONSUME | `asset` | the first 20 rows of a table of this EBX instance, read with the caller's permissions: `columns` (name, label, type, `shown`, `reason`), `counts`, `rows` (arrays aligned with `columns`: a text, null, or `{"hidden":true}`), `truncated`; 409 for any other asset |
| `GET /v1/preview/plan` | CONSUME | `asset` | what a preview would show, without any value: `local`, `columns` with `shown` and `reason`, `counts`, `problem` |
| `GET /v1/sources/{id}/model` | CONSUME | `schema` (repeated), `deduce` | the model of a source for its diagram: `schemas`, `tables` with their `columns`, `relations` (`DECLARED` or `NAMED`), `outside` (relations to tables of schemas not drawn) |
| `GET /v1/policies/sources/{id}.sql` | STEWARD | `role` | the classification of a source as Snowflake or Databricks policy SQL (`role`), to review |
| `GET /v1/structures/{id}.sql` | STEWARD | | the DDL of a planned structure change, in the dialect of its source (never run by the module) |
| `GET /v1/structures/{id}.dbt.yml` | STEWARD | | a dbt schema of the new tables of a planned change |
| `GET /v1/structures/{id}.odcs.yaml` | STEWARD | | an ODCS v3 contract of the new tables of a planned change |
| `GET /v1/gate` | CONSUME | `asset`, `job`, `strict` | the pipeline gate of an asset (3.14) |
| `GET /v1/search` | CONSUME | `q`, `offset`, `limit` | catalog search with the search syntax (`q`, `offset`, `limit`) |
| `GET /v1/searches` | CONSUME | — | the reader's saved searches and the shared ones |
| `POST /v1/searches` | CONSUME | — | saves a search |
| `DELETE /v1/searches/{id}` | CONSUME | — | deletes one of the reader's saved searches |
| `GET /v1/dashboard` | CONSUME | — | the reader's dashboard, computed |
| `POST /v1/dashboard/widgets` | CONSUME | — | adds a widget to the reader's dashboard |
| `DELETE /v1/dashboard/widgets/{id}` | CONSUME | — | removes one of the reader's widgets |

Routes that ask no catalog right (`CatalogRights.OPEN_ROUTES`):

| Route | Why |
|---|---|
| `GET /v1/openlineage` | health check of an OpenLineage emitter: the module's contract and the caller's login, no catalog content |
| `GET /v1/approvals/{token}` | the approval page of a person without EBX access: the signed, single-use link is the authorization |
| `POST /v1/approvals/{token}` | the answer of that page: the signed, single-use link is the authorization |
| `POST /mcp` | MCP transport: each tool asks its own right and tools/list shows only the tools the caller may call |
| `GET /mcp` | MCP transport probe answered 405, no content |
| `DELETE /mcp` | MCP transport probe answered 405, no content |
| `OPTIONS /mcp` | MCP transport probe, no content |

The two approval-link routes are described in 3.7.2; `/mcp` in 3.6.

#### 3.7.2 `ApprovalResource` — approval links (lot 17)

| Method + path | Auth | Input | Behaviour | Responses |
|---|---|---|---|---|
| `GET /approvals/{token}` | anonymous | token | Verifies the token; renders the approval page. Never changes data. | 200 HTML form; 410 HTML "Link not valid" or "Link expired" |
| `POST /approvals/{token}` | anonymous | form `application/x-www-form-urlencoded`: `decision=APPROVED|REJECTED`, `comment` | Verifies token; `ExternalApprovals.decide` with `decidedBy` = the request's `approver` (person code) | 410 invalid/expired; 400 "Incomplete answer" (bad decision or module session missing); 409 "Answer not recorded"; 200 "Request approved" / "Request refused" |
| `POST /approvals/requests/{id}/decision` | authenticated | JSON `{"decision":"APPROVED","comment":"…"}` (any content type) | Governance answer on the owner's behalf while the request waits on its link; `decidedBy` = session user | 404 unknown request / id not 1–18 digits / no dataset; 403 caller neither in the governance profile nor administrator; 400 body not JSON; 409 decide error (including invalid decision, request not waiting); 200 `{"request","decision","decidedBy"}` |

HTML responses: self-contained page "ON EBX Data catalog", headers `Cache-Control: no-store`,
`Referrer-Policy: no-referrer`, `X-Frame-Options: DENY`,
`Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'`.
Language French when the request locale is `fr`, English otherwise.

Approval page content: "Access request #<id>", "You are <approver name>, the data owner…", Requester, Data product
(name, when set), Asset (qualified name; the request's asset or the product's first member), Purpose (raw code),
Duration (days, default 90), Reason; comment textarea (max 2000, label "Comment (required to refuse)"); buttons
Approve / Refuse; note "This link is personal and works once. Do not forward it."

**Token** (`ExternalApprovals`):

- Format `base64url(requestId:expiresEpochSeconds)` + `.` + `base64url(HMAC-SHA256(secret, requestId|resumeId|approverCode|expires))`,
  no padding.
- `verify`: INVALID when no dataset, no secret, token > 400 chars, malformed, request id not 1–18 digits, request
  missing, no `externalResumeId` or `approver`, status not PENDING, or signature mismatch (constant-time compare);
  EXPIRED only for a correctly signed token past its expiry.
- `decide` (synchronized): decision must be APPROVED or REJECTED; the request must be PENDING with a resume id;
  erases `externalResumeId` first (single use), then resumes the wait task with output parameters `decision`,
  `decidedBy`, `comment` (comment truncated to 2000); if the engine refuses, the resume id is restored.
- Link URL = `GovernanceSettings.publicBaseUrl` + `/ebx-data-catalog/rest/v1/approvals/` + token.

#### 3.7.3 Webhooks

No inbound webhook endpoint in this scope. Alerts are pushed out by the ebx-connectors outbound mapping
`Catalog alert: ChatWebhook` (workflow `CatalogAlertDispatch`, 8.3). `tools/demo/webhook_receiver.py` is a local
stand-in for the Slack / Teams incoming webhook.

---

### 3.8 Workflows

All models in `tools/workflows/*.json` (workflow-modeling MCP import format). Every model: owner `Badministrator`,
`permissionsOnInstances` administrate / view / `agentAccessForAdmin` / `agentAccessForInbox` = `Badministrator`,
`creatorIsViewer=true`, orientation 0, asynchronous launching.

| Model | moduleName | Quick launch | Launched by | Publication name property | Notes |
|---|---|---|---|---|---|
| `CatalogAccessRequest` | ebx-data-catalog | yes | `AccessRequestTrigger` after create of a PENDING request | `ebx.catalog.accessWorkflow` | — |
| `CatalogAccessRevoke` | ebx-data-catalog | yes | `AccessRevocationTask` (scheduler, property `publication`) or by hand | task property `publication` | — |
| `CatalogAlertDispatch` | ebx-connectors | yes | `AlertTrigger` after create of a NEW alert | `ebx.catalog.alertWorkflow` | import + publish required (README lot 3) |
| `CatalogSample` | ebx-connectors | yes | `TagReviews.launchSample` (tag review panel) | `ebx.catalog.sampleWorkflow` | — |
| `CatalogTagReview` | ebx-data-catalog | no | `TagReviews.ensureReview` (first pending suggestion), startup sweep, `POST /tagging/reviews` | `ebx.catalog.tagReviewWorkflow` | — |
| `CatalogPortPublish` | ebx-data-catalog | yes | `OutputPorts.launchPublication`: the *Publish* and *Simulate* buttons of an output port, `POST /v1/ports/{id}/publish` | `ebx.catalog.portPublishWorkflow` | — |

**Choosing another publication (lot 23).** Every launch point resolves its publication through `ProcessWorkflows`:
the active `ProcessWorkflow` row of the process whose scope matches the subject with the most precision (domain and
source > domain > source > none; lowest id on a tie; the subject's domain and source are those of its asset, a data
product's domain when that asset has none, a column alert's asset), else the property above, else the model name.
For `ACCESS_REVOKE`, `AccessRevocationTask.publication` changed from its default comes before a catalog-wide row.
Each input listed in the tables below is set **only when the chosen publication declares it**
(`ProcessWorkflows.input` → `ProcessLauncher.isDefinedAsInputParameter`): EBX refuses a launch carrying an
undeclared input ("This variable 'requester' name is not declared in the process definition of data context").

| Process code | Inputs passed (when declared) | Identifying inputs (at least one required on an active row) |
|---|---|---|
| `ACCESS_REQUEST` | `requestId`, `dataspace`, `dataset`, `xpath`, `requester`, `requestLabel` | `requestId`, `xpath` |
| `ACCESS_REVOKE` | `requestId`, `dataspace`, `dataset`, `xpath` | `requestId`, `xpath` |
| `TAG_REVIEW` | `dataspace`, `dataset`, `assetId`, `xpath`, `assetLabel`, `reviewer` | `assetId`, `xpath` |
| `SAMPLE` | `dataspace`, `dataset`, `tablePath`, `mappings`, `inputs` | `inputs` |
| `ALERT_DISPATCH` | `mappings`, `dataspace`, `dataset`, `xpath` | `xpath` |
| `PORT_PUBLISH` | `portId`, `mappings`, `schema`, `product`, `contractVersion`, `dryRun`, `recreate`, `maxRecords`, `title`, `description`, `owner`, `domain` | `portId` |

`ProcessWorkflowTrigger` (before create / modify) trims the publication, writes `contractCheck` ("Checked on
yyyy-MM-dd HH:mm", label, declared inputs, inputs passed but not declared, "Can run <process>" or the problem) and,
for an active row only, throws: publication not found ("…does not exist on this instance. Publish it first, or save
this row inactive."), no identifying input declared ("…declares none of the input variables requestId or xpath…"),
another active row with the same process, domain and source ("Row N already chooses the workflow of <process> for
<scope>…"). `WorkflowPublicationEnumeration` lists `WorkflowEngine.getPublishedKeys()` (no session), skips disabled
keys, displays "<label> (<name>)", never blocks. At each start (`ebx.catalog.seedConfig`), `ProcessWorkflows.seed` creates the shipped row of each process when its
publication is published, or refreshes it (catalog-wide, active, publication = the system property or the shipped model,
notes, contract check), and recomputes the contract check of every other row. Shipped rows are read only (see the table
`ProcessWorkflow`); a row of one's own with a narrower scope chooses another publication.
Launch failures log `(publication 'X', <origin>)`, origin = `process workflow row N, <scope>`, `system property …`,
`publication property of the scheduled task` or `shipped default`.

#### 3.8.1 `CatalogAccessRequest`

Purpose: route an access request to its data owner, take the decision (inbox, governance profile, or signed link),
run the GRANT through ebx-connectors, record the outcome.

Variables:

| Name | Dir | Default | Set by |
|---|---|---|---|
| `dataspace` | in | `DataCatalog` | trigger (request's dataspace) |
| `dataset` | in | `DataCatalog` | trigger |
| `xpath` | in | — | trigger `/root/AccessRequest[./id=<id>]` |
| `requestId` | in | — | trigger |
| `requester` | in | — | trigger |
| `requestLabel` | in | — | trigger (`<requester> → <asset qualified name>`) |
| `grantMapping`, `dbUser`, `owner` | out | — | node 3 |
| `grantStatus`, `grantReport` | out | — | node 4 |
| `route`, `approver` | out | — | node 9 |
| `externalDecision`, `externalDecidedBy`, `externalComment` | out | — | node 11 on resume |

The trigger labels the instance "Access request #<id>: <label>" and stores its key in `AccessRequest.workflowInstance`;
a launch failure is only logged (`[data-catalog] access request #N not routed`).

Steps (start node 9):

| # | Kind | Label | Configuration | Next |
|---|---|---|---|---|
| 9 | script | Route the request | `ebx-data-catalog@…AccessRouteBean`, library mode; `requestId=${requestId}`; outputs `route`, `approver` | → 10 |
| 10 | condition | Approval link? | `ConditionIsValueEqualsTo` `${route}` = `EXTERNAL_LINK` | true → 11, false → 1 |
| 11 | wait | Wait for the owner's answer | `ebx-data-catalog@…ExternalApprovalWaitTask`, resumption profile `Badministrator` | → 12 |
| 12 | condition | Approved through the link? | `${externalDecision}` = `APPROVED` | true → 3, false → 8 |
| 1 | user task | Review the access request | service `ebx-root-1.0@default` with `branch=${dataspace}`, `instance=${dataset}`, `xpath=${xpath}`, `firstCallDisplay=record`; profiles / offered to `Badministrator` (overridden by the extension); extension `AccessApprovalUserTask`; reject enabled; confirmation request enabled; comment `requiredIfRejected`; Accept label "Approve"/"Approuver", Reject label "Refuse"/"Refuser"; completion `allWorkItemsCompleted`, rejection threshold 0; agent access allowed, guidance `askHuman`, instruction to approve when the purpose justifies reading the asset | → 2 |
| 2 | condition | Approved? | `ConditionIsLastUserTaskAccepted` | true → 3, false → 8 |
| 3 | script | Record the approval | `AccessRequestStatusBean` `requestId`, `status=APPROVED`, `decidedBy=${externalDecidedBy}`, `comment=${externalComment}`; outputs `grantMapping`, `dbUser`, `owner` | → 4 |
| 4 | script | Open the access | `ebx-connectors@com.on.ebx.connect.ebx.workflow.ConnectorScriptTaskBean`: `dataspace`, `dataset`, `xpath`, `mappings=${grantMapping}`, `failOnError=false`; outputs `status → grantStatus`, `report → grantReport` | → 5 |
| 5 | condition | Access opened? | `${grantStatus}` = `OK` | true → 6, false → 7 |
| 6 | script | Mark granted | `AccessRequestStatusBean` `status=GRANTED` | end |
| 7 | script | Mark failed | `AccessRequestStatusBean` `status=FAILED`, `comment=${grantReport}` | end |
| 8 | script | Mark rejected | `AccessRequestStatusBean` `status=REJECTED`, `decidedBy=${externalDecidedBy}`, `comment=${externalComment}` | end |

Status transitions on `AccessRequest.status`: `PENDING` → (`APPROVED` → `GRANTED` | `FAILED`) | `REJECTED`; later
`GRANTED` → `REVOKED` | `FAILED` (8.2). `EXPIRED` is supported by the bean/trigger but set by no workflow.

#### 3.8.2 `CatalogAccessRevoke`

Variables: `dataspace` (in, `DataCatalog`), `dataset` (in, `DataCatalog`), `xpath` (in), `requestId` (in),
`revokeMapping`, `revokeStatus`, `revokeReport` (out). The scheduler passes `requestId`, `dataspace`/`dataset` =
`DataCatalog`, `xpath`, label "Access revocation #<id>: <label>".

| # | Kind | Label | Configuration | Next |
|---|---|---|---|---|
| 1 | script | Resolve the revoke mapping | `AccessRequestStatusBean` `requestId` only (no status change); output `revokeMapping` | → 2 |
| 2 | script | Close the access | `ConnectorScriptTaskBean` `dataspace`, `dataset`, `xpath`, `mappings=${revokeMapping}`, `failOnError=false`; outputs `revokeStatus`, `revokeReport` | → 3 |
| 3 | condition | Access closed? | `${revokeStatus}` = `OK` | true → 4, false → 5 |
| 4 | script | Mark revoked | `status=REVOKED` | end |
| 5 | script | Mark failed | `status=FAILED`, `comment=${revokeReport}` | end |

`AccessRevocationTask`: for every `GRANTED` request whose `revokeAt` is past (`AccessRequests.expired`) launches the
publication (default `CatalogAccessRevoke`); throws when the `DataCatalog` dataset is missing; reports "N expired
access(es), M revocation workflow(s) launched". Registration in Administration › Task scheduler is manual.

#### 3.8.3 `CatalogAlertDispatch`

Variables: `dataspace` (in, `DataCatalog`), `dataset` (in, `DataCatalog`), `xpath` (in), `mappings` (in, default
`Catalog alert: ChatWebhook`), `report`, `okCount`, `errorCount`, `status`, `runId` (out).

Single step 1 "Post the alert": `ConnectorScriptTaskBean` with `dataspace`, `dataset`, `xpath`, `mappings`,
`failOnError=false`; the five outputs mapped to the same-named variables. No links.

`AlertTrigger` passes `mappings = CatalogFlows.ALERT_FLOW_LABEL`, `dataspace`, `dataset`,
`xpath=/root/Alert[./alertKey='<alert key>']`, label "Alert: <title>", then sets `Alert.status = DISPATCHED` and
`workflowInstance`. The answer mapping of the Connectors flow sets `SENT` (GUIDE §5.3).

#### 3.8.4 `CatalogSample`

Variables: `dataspace` (in, `DataCatalog`), `dataset` (in, `DataCatalog`), `tablePath` (in, `/root/ColumnSample`),
`mappings` (in), `inputs` (in), `maxRecords` (in, `10000`), `dryRun` (in, `false`), `report`, `okCount`, `errorCount`,
`status`, `runId` (out).

Single step 1 "Sample the table": `ConnectorScriptTaskBean` with `dataspace`, `dataset`, `tablePath`, `mappings`,
`inputs`, `maxRecords`, `dryRun`, `failOnError=false`; five outputs. Launched with `inputs=tables=<qualifiedName>`.

#### 3.8.5 `CatalogTagReview`

Variables: `dataspace` (in, `DataCatalog`), `dataset` (in, `DataCatalog`), `xpath` (in), `assetId` (in, the asset key), `assetLabel`
(in), `reviewer` (in; informational, not read by the beans), `pending` (out).

`TagReviews.ensureReview` passes `dataspace`, `dataset`, `assetId`, `xpath=/root/Asset[./assetKey='<asset key>']`, `assetLabel`
(qualified name), `reviewer` (responsible name), label "Tag review: <asset>", and stores `Asset.tagReviewInstance` +
`tagReviewOpenedAt`. It does nothing when the feature is off (`-Debx.catalog.tagReview=false`) or a review is open;
failures are logged only.

| # | Kind | Label | Configuration | Next |
|---|---|---|---|---|
| 1 | user task | Review the tag suggestions | service `ebx-root-1.0@default` on the asset record (`firstCallDisplay=record`); extension `TagReviewUserTask` with `fallbackProfile=Badministrator`; reject enabled, no confirmation request, comment optional; Accept label "Done"/"Terminé", Reject label "Later"/"Plus tard"; `allWorkItemsCompleted`; agent access allowed, `askHuman` | → 2 |
| 2 | condition | Done? | `ConditionIsLastUserTaskAccepted` | true → 3, false → 5 |
| 3 | script | Count what is left | `TagReviewBean` `assetId=${assetId}`, `close=false`; output `pending` | → 4 |
| 4 | condition | Nothing left? | `${pending}` = `0` | true → 5, false → 1 (task comes back) |
| 5 | script | End the review | `TagReviewBean` `close=true`; output `pending` | end |

#### 3.8.6 Workflow beans

##### `AccessRouteBean` (script task)

- Requires `requestId` (error "requestId is required"); dataset via `People.dataset` (error "Dataset DataCatalog not
  found"); request lookup (error "Access request N not found").
- Responsible = `Stewardship.forAccessRequest`: owner of the asset → owner of the data product → owner of the domain
  (asset's domain, else product's). First non-empty wins, whether or not the person can log in.
- Route = `Responsible.route()`: `NO_APPROVER` (nobody), `ON_BEHALF` (no usable EBX profile), `EBX_USER`, `EBX_ROLE`.
  `ON_BEHALF` becomes `EXTERNAL_LINK` when `GovernanceSettings.externalApprovalLinks=true`, a link secret exists and
  the person has an e-mail.
- Outputs `route`, `approver` (person name).
- With all privileges: when the `approver` field exists, writes `approver` (person code, null when no Person row) and
  `approvalRoute`. For final route `ON_BEHALF` with `notifyExternal=true`, creates an alert (kind ACCESS, severity
  INFO, recipient = person e-mail; nothing if no e-mail) titled "Access request #N needs your decision" with the
  request description and "…tell the data governance team (<profile>) whether to approve or refuse…".
- Failure → "Access request N: routing failed: …".

"Usable EBX profile" (`People.profile`): Person active; `ebxProfile` parses; a user that exists in the directory, a
specific role that exists and has members, or the built-in administrator.

##### `AccessApprovalUserTask` (user task extension)

- Reads `requestId` and `requestLabel`; resolves the same responsible person.
- Work item (`Stewardship.workItem`): EBX user → allocated to the user with possible reallocation to the governance
  profile; EBX role → offered to the role; otherwise offered to the governance profile (`fallbackProfile`, default
  `Badministrator`; unparsable → administrator).
- Label "Access request #<id>[: <label>]" + suffix " (on behalf of <name>, no EBX access)" for ON_BEHALF or
  " (nobody responsible)" for NO_APPROVER.

##### `ExternalApprovalWaitTask` (wait task)

- `onStart`: requires the module's system session (set at repository startup; error otherwise); calls
  `ExternalApprovals.open(repository, session, requestId, resumeId)`, which fails when there is no secret, no Person or
  no e-mail; computes expiry = now + `linkValidityDays` (1–90, default 7); writes `externalResumeId`,
  `externalLinkExpiresAt`, `approver`, `approvalRoute=EXTERNAL_LINK`; sends an alert to the owner's e-mail with the
  link, "valid until yyyy-MM-dd HH:mm" and "This link is personal: do not forward it."
- `onResume`: `externalDecision` = `APPROVED` only when the output parameter `decision` is exactly `APPROVED`,
  otherwise `REJECTED` (including a forced resume); `externalDecidedBy` = `decidedBy` or empty; `externalComment` =
  `comment` or empty, or "Resumed by an administrator without an answer from the approver." when forced without a
  decision.

##### `AccessRequestStatusBean` (script task)

- Inputs `requestId` (required), `status` (optional), `comment`, `decidedBy`. Dataspace/dataset = `CatalogPaths`
  constants (`DataCatalog`).
- Always outputs: `grantMapping` = `Catalog access grant: <sourceId>` and `revokeMapping` = `Catalog access revoke:
  <sourceId>` (empty when the request has no source; the source is that of the request's asset, else of the product's
  first member asset); `requestLabel`; `dbUser`; `owner` = responsible person name, else the asset owner's name.
- Empty `status` → returns without writing (used by `CatalogAccessRevoke` node 1).
- Target status upper-cased. For `APPROVED` / `REJECTED`:
  - decider = `decidedBy` when non-empty (link answer: person code, or governance user id), else the user of the most
    recently completed work item of the process instance; comment = `comment` when non-empty, else that work item's
    comment; else the session user.
  - `onBehalfOf` = responsible person code when the decider is neither that code nor an EBX user acting for the
    person; null otherwise.
- Writes with all privileges via `AccessRequests.transition`:
  - `APPROVED`/`REJECTED`: `decidedAt` = now, `decidedBy` (when known), `decisionComment` (when non-empty);
    plus `onBehalfOf`, and `externalLinkExpiresAt` cleared unless the route is `EXTERNAL_LINK`.
  - `GRANTED`: `grantedAt` = now, `revokeAt` = now + `durationDays` (default 90 when missing or ≤ 0).
  - `REVOKED` / `EXPIRED`: `revokedAt` = now.
  - `FAILED`: `decisionComment` = comment when non-empty (overwrites the approval comment).
- Errors: "requestId is required", "Dataset DataCatalog not found", "Access request N not found",
  "Access request N: <exception>".

##### `TagReviewBean` (script task)

- Requires `assetId`. Missing asset → `pending = "0"`, nothing else.
- `pending` = count of PENDING suggestions of the asset's columns.
- When `pending > 0` and `close` is not `true` (case-insensitive): returns.
- Otherwise (nothing pending, or `close=true`): `TagReviews.close` clears `Asset.tagReviewInstance` and
  `tagReviewOpenedAt` (with all privileges), so the next pending suggestion opens a new review.

##### `TagReviewUserTask` (user task extension)

- Parameter `fallbackProfile` (default `Badministrator`) applies only when no `GovernanceSettings DEFAULT` record
  exists.
- Responsible = `Stewardship.forTagReview` (asset steward → asset owner → domain steward → domain owner).
- Work item as for access approval (allocate / offer to role / offer to governance profile).
- Label "Review the tag suggestions of <assetLabel>" + route suffix, only when `assetLabel` is set.

---

### 3.9 Perspective `DataMarketplace`

#### 3.9.1 Created by the module at start-up (`PerspectiveInstaller`)

Since 1.6.0 the module creates its advanced perspective itself. `CatalogModuleRegistration` calls `PerspectiveInstaller.install` at each start, with the system session `data-catalog-perspective`. The definition is packaged with the module (`com/on/ebx/catalog/ebx/perspective/DataMarketplace.json`, an identical copy of `tools/perspective/DataMarketplace.json`; the test `PerspectiveDefinitionTest` keeps the two equal).

- `-Debx.catalog.perspective=true` (default): the perspective is created when no perspective with the key `DataMarketplace` exists. One that exists is never read nor written: what an administrator changed, moved or removed stays. Deleting it is how to get the packaged one back, at the next start.
- `false`: nothing is installed.
- `replace`: the existing perspective is deleted (in a separate transaction) and installed again at this start; the property must then be set back, or each start replaces it.
- What is written, with the public procedure API: a child dataset of ON EBX's `ebx-manager` dataset with key `DataMarketplace`, its name in English and French, the menu rows (sections, actions, separators, icons), `activated`, the perspective type, the default entry (the action whose English label is the `defaultSelection` of the file) and the theme (the `customCSS` settings, Atlas icon included). Settings that this ON EBX version does not have are left out with a WARN.
- An action placed at the root of the menu, next to sections, is not drawn on 6.3.0: the installer refuses such a definition.
- `allowedProfiles` is not set: a new perspective inherits the value of the `ebx-manager` root.
- Kernel log lines: `perspective DataMarketplace installed (N menu items, M theme settings)`, `… already there, left as it is`, `… replaced (…)`, `… not installed: …`.

#### 3.9.2 Menu (`DataMarketplace.json`)

Key `DataMarketplace`, name "Data Catalog" (French "Data Catalogue"), type `Simplified`, `activated: true`, default entry "Data marketplace". 8 sections and 51 actions (59 menu items). Service keys of the module are written `ebx-data-catalog@/WEB-INF/ebx/schemas/DataCatalog.xsd@<Service>` with the parameters `service`, `branch` (`DataCatalog`), `instance` (`DataCatalog`) and `xpath`; table entries use `ebx-root-1.0@default` (`service=@default`) on the table path, and EBX shows the table label when the entry has none. Every icon is a colour SVG served by the module at `/ebx-data-catalog/www/common/images/catalog/<name>.svg`.

| Section | Entry (en / fr) | What it opens | Icon |
|---|---|---|---|
| Workflow | To-do list / Liste de tâches | `ebx-root-1.0@workflow`, `workflowView=inbox` | `inbox.svg` |
|  | Launch a workflow / Lancer un workflow | `ebx-root-1.0@workflow`, `workflowView=launcher` | `workflowlaunch.svg` |
|  | Ongoing workflows / Workflows en cours | `ebx-root-1.0@workflow`, `workflowView=monitoringWorkItems` | `workflows.svg` |
|  | Completed workflows / Workflows terminés | `ebx-root-1.0@workflow`, `workflowView=completedWorkflows` | `workflowdone.svg` |
| Marketplace | Home / Accueil | `CatalogHome` on `/root/Asset` | `home.svg` |
|  | My favorites / Mes favoris | `MyFavorites` on `/root/Favorite` | `favorite.svg` |
|  | Data marketplace / Marketplace de données | `DataMarketplace` on `/root/Asset` | `marketplace.svg` |
|  | Search / Recherche | `CatalogSearch` on `/root/Asset` | `search.svg` |
|  | My dashboard / Mon tableau de bord | `CatalogDashboard` on `/root/Asset` | `dashboard.svg` |
|  | Data products / Produits de données | `ProductExplorer` on `/root/DataProduct` | `dataproduct.svg` |
|  | Glossary terms / Termes du glossaire | `BusinessGlossary` on `/root/GlossaryTerm` | `glossary.svg` |
|  | Glossary review / Revue du glossaire | `GlossaryReview` on `/root/GlossaryTerm` | `glossaryreview.svg` |
| Catalog | Sources / Sources | `SourceExplorer` on `/root/Source` | `source.svg` |
|  | New source / Nouvelle source | `SourceWizard` on `/root/Source` | `sourcenew.svg` |
|  | Assets / Actifs | `AssetExplorer` on `/root/Asset` | `asset.svg` |
|  | (table label) | table `/root/Domain` | `domain.svg` |
|  | Asset table / Table des actifs | table `/root/Asset`, separator above | `assettable.svg` |
|  | (table label) | table `/root/Column` | `column.svg` |
|  | (table label) | table `/root/LineageEdge` | `lineage.svg` |
|  | Source table / Table des sources | table `/root/Source` | `sourcetable.svg` |
| Quality and observability | (table label) | table `/root/Alert` | `alert.svg` |
|  | (table label) | table `/root/ProfileSnapshot` | `profile.svg` |
|  | (table label) | table `/root/ColumnSample` | `columnsample.svg` |
| Data quality | (table label) | table `/root/DQRuleOccurrence` | `dqrule.svg` |
|  | (table label) | table `/root/DQIssue` | `dqissue.svg` |
|  | (table label) | table `/root/DQScorecard` | `dqscorecard.svg` |
|  | (table label) | table `/root/DQRuleTemplate` | `dqtemplate.svg` |
|  | (table label) | table `/root/DQDimension` | `dqdimension.svg` |
|  | (table label) | table `/root/DQRuleRun` | `dqrun.svg` |
|  | (table label) | table `/root/AssetVolumeSnapshot` | `dqvolume.svg` |
|  | Usage analytics / Usage du catalogue | `CatalogUsage` on `/root/Asset` | `usage.svg` |
|  | (table label) | table `/root/AutomationRule` | `automationrule.svg` |
|  | (table label) | table `/root/AutomationRun` | `automationrun.svg` |
|  | (table label) | table `/root/MetadataPush` | `metadatapush.svg` |
|  | (table label) | table `/root/PipelineGateCheck` | `gatecheck.svg` |
| Governance | (table label) | table `/root/AccessRequest` | `accessrequest.svg` |
|  | (table label) | table `/root/TagSuggestion` | `tagsuggestion.svg` |
|  | (table label) | table `/root/Tag` | `tag.svg` |
|  | People / Personnes | table `/root/Person` | `person.svg` |
|  | Policies (catalog only) / Politiques (catalogue uniquement) | table `/root/Policy` | `settings.svg` |
| Pipelines | (table label) | table `/root/Job` | `job.svg` |
|  | (table label) | table `/root/Run` | `run.svg` |
|  | Connectors / Connecteurs | `ebx-connectors@/WEB-INF/ebx/schemas/Connectors.xsd@ConnectorCatalog`, separator above | `connector.svg` |
|  | (table label) | table `/root/Mapping` | `mapping.svg` |
|  | (table label) | table `/root/SyncLog` | `synclog.svg` |
| Settings | Governance settings / Paramètres de gouvernance | table `/root/GovernanceSettings` | `governancesettings.svg` |
|  | (table label) | table `/root/TaggingSettings` | `taggingsettings.svg` |
|  | Process workflows / Workflows des processus | table `/root/ProcessWorkflow` | `processworkflow.svg` |
|  | Custom attribute definitions / Définitions des attributs personnalisés | table `/root/CustomAttributeDefinition` | `customattribute.svg` |
|  | Trust and data quality settings / Paramètres de confiance et de qualité | table `/root/TrustSettings` | `trustsettings.svg` |
|  | About / À propos | `About` on `/root/Asset` | `about.svg` |

#### 3.9.3 `perspective.py`

Still shipped in `tools/perspective/`, for an instance where the perspective must be completed without a restart:
- Environment `EBX_URL` (default `http://localhost:8080`), `EBX_AUTH` (default `admin:admin`).
- Reads the live menu via Data Services `GET /ebx-dataservices/rest/data/v1/Bebx-manager/<key>/domain/menuItem?pageSize=10000`
  (404 = perspective absent).
- **Install (default)**: absent → `perspective_create` with the whole definition through the ebx-perspective-admin
  JSON-RPC endpoint `POST /ebx-perspective-admin/rest/mcp` (404 → exit "ebx-perspective-admin is not deployed");
  present → completes: sections matched on en-US label, actions matched on signature (service key + parameters
  without `service`; shorthand = `ebx-root-1.0@default` with branch/instance/xpath), missing items added one by one
  with `perspective_add_items` after their previous sibling (or before the first sibling), re-reading the menu after
  each addition. Nothing deleted, moved or relabelled.
- `--dry-run`: prints what would be created/added.
- `--export [file]`: rewrites the definition (default `DataMarketplace.json`) from the live menu, using the shorthand for
  unlabelled Access-data actions.
- `--key OtherKey`: same menu under another dataset key.
- Not covered: per-profile permissions and the default item. Unlike `PerspectiveInstaller`, it does not write the theme.

---

### 3.10 Configuration kit (`tools/config`)

#### 3.10.1 `catalog-config.json`

The file is packaged with the module: `ebx-data-catalog/src/main/resources/com/on/ebx/catalog/catalog-config.json` (there is no copy under `tools/config` any more). It holds three sections: `Tag` (58 rows), `Domain` (11 rows) and `GlossaryTerm` (5 rows). At startup `CatalogInstaller.seed` reads the `Tag` and `GlossaryTerm` sections (missing rows created, nothing overwritten); the `Domain` section is read only by `load_config.py` (the startup seed creates its own six domains, see the table Domain). All tags are `active: true`.

| Code | Family | Sensitivity | Detection pattern | Threshold | Auto apply | Name hints |
|---|---|---|---|---|---|---|
| ANONYMISED | OTHER | INTERNAL | — | 80 | no | — |
| BANK_ACCOUNT | PAYMENT | CONFIDENTIAL | — | 80 | no | yes |
| BIC | PAYMENT | INTERNAL | — | 80 | no | yes |
| BIOMETRIC | PERSONAL_DATA | RESTRICTED | — | 80 | no | yes |
| CARD_EXPIRY | PAYMENT | CONFIDENTIAL | — | 80 | no | yes |
| CARD_NUMBER | PAYMENT | RESTRICTED | yes | 80 | no | yes |
| CARD_SECURITY_CODE | PAYMENT | RESTRICTED | — | 80 | no | yes |
| CERTIFIED | QUALITY | INTERNAL | — | 80 | no | — |
| CHILD_DATA | PERSONAL_DATA | RESTRICTED | — | 80 | no | yes |
| COMPANY_REGISTRATION | BUSINESS | PUBLIC | — | 80 | no | yes |
| CONTRACT_TERMS | CONFIDENTIAL | CONFIDENTIAL | — | 80 | no | yes |
| COST_AND_MARGIN | CONFIDENTIAL | CONFIDENTIAL | — | 80 | no | yes |
| CRIMINAL_RECORD | PERSONAL_DATA | RESTRICTED | — | 80 | no | yes |
| DATE_OF_BIRTH | PERSONAL_DATA | CONFIDENTIAL | — | 80 | no | yes |
| DEPRECATED | QUALITY | INTERNAL | — | 80 | no | — |
| DRIVING_LICENCE | PERSONAL_DATA | RESTRICTED | — | 80 | no | yes |
| EMAIL | PERSONAL_DATA | CONFIDENTIAL | yes | 80 | **yes** | yes |
| ETHNIC_ORIGIN | PERSONAL_DATA | RESTRICTED | — | 80 | no | yes |
| EXTERNAL_DATA | BUSINESS | INTERNAL | — | 80 | no | — |
| GENDER | PERSONAL_DATA | CONFIDENTIAL | — | 80 | no | yes |
| GENETIC | PERSONAL_DATA | RESTRICTED | — | 80 | no | yes |
| GEOLOCATION | PERSONAL_DATA | CONFIDENTIAL | — | 80 | no | yes |
| GOLDEN_SOURCE | QUALITY | INTERNAL | — | 80 | no | — |
| GTIN | BUSINESS | PUBLIC | — | 80 | no | yes |
| HEALTH | PERSONAL_DATA | RESTRICTED | — | 80 | no | yes |
| IBAN | PAYMENT | CONFIDENTIAL | yes | 80 | no | yes |
| IP_ADDRESS | PERSONAL_DATA | INTERNAL | yes | 90 | **yes** | yes |
| KNOWN_ISSUE | QUALITY | INTERNAL | — | 80 | no | — |
| KPI | BUSINESS | INTERNAL | — | 80 | no | — |
| LEGAL_HOLD | OTHER | CONFIDENTIAL | — | 80 | no | — |
| LEI | BUSINESS | PUBLIC | yes | 90 | no | yes |
| MASTER_DATA | BUSINESS | INTERNAL | — | 80 | no | — |
| NATIONALITY | PERSONAL_DATA | CONFIDENTIAL | — | 80 | no | yes |
| NATIONAL_ID | PERSONAL_DATA | RESTRICTED | — | 80 | no | yes |
| NIR | PERSONAL_DATA | RESTRICTED | yes | 80 | no | yes |
| ONLINE_IDENTIFIER | PERSONAL_DATA | CONFIDENTIAL | — | 80 | no | yes |
| OPEN_DATA | BUSINESS | PUBLIC | — | 80 | no | — |
| PASSPORT_NUMBER | PERSONAL_DATA | RESTRICTED | — | 80 | no | yes |
| PERSONAL_DATA | PERSONAL_DATA | CONFIDENTIAL | — | 80 | no | — |
| PERSONAL_TAX_ID | PERSONAL_DATA | RESTRICTED | — | 80 | no | yes |
| PERSON_IDENTIFIER | PERSONAL_DATA | INTERNAL | — | 80 | no | yes |
| PERSON_NAME | PERSONAL_DATA | CONFIDENTIAL | — | 80 | no | yes |
| PHONE | PERSONAL_DATA | CONFIDENTIAL | yes | 90 | no | yes |
| POLITICAL_OPINION | PERSONAL_DATA | RESTRICTED | — | 80 | no | yes |
| POSTAL_ADDRESS | PERSONAL_DATA | CONFIDENTIAL | — | 80 | no | yes |
| PSEUDONYMISED | PERSONAL_DATA | CONFIDENTIAL | — | 80 | no | yes |
| REFERENCE_DATA | BUSINESS | INTERNAL | — | 80 | no | — |
| REGULATORY_REPORTING | OTHER | INTERNAL | — | 80 | no | — |
| RELIGIOUS_BELIEF | PERSONAL_DATA | RESTRICTED | — | 80 | no | yes |
| SALARY | CONFIDENTIAL | RESTRICTED | — | 80 | no | yes |
| SECRET | CONFIDENTIAL | RESTRICTED | — | 80 | no | yes |
| SEX_LIFE_ORIENTATION | PERSONAL_DATA | RESTRICTED | — | 80 | no | yes |
| TRADE_SECRET | CONFIDENTIAL | RESTRICTED | — | 80 | no | yes |
| TRADE_UNION | PERSONAL_DATA | RESTRICTED | — | 80 | no | yes |
| TRANSACTIONAL_DATA | BUSINESS | INTERNAL | — | 80 | no | — |
| UDI | BUSINESS | PUBLIC | — | 80 | no | yes |
| UNPUBLISHED_FINANCIALS | CONFIDENTIAL | RESTRICTED | — | 80 | no | — |
| VAT_NUMBER | BUSINESS | PUBLIC | yes | 80 | no | yes |

Glossary terms: VAT_NUMBER (VAT number, carries VAT_NUMBER); GTIN (GTIN, carries GTIN); LEI (Legal Entity Identifier, carries LEI); REGISTRATION_NUMBER (Registration number, carries COMPANY_REGISTRATION); UDI_DI (UDI-DI, carries UDI). Domains (code, owner Person, display order): CUSTOMER crm-team@corp.example 10; SALES sales-ops@corp.example 20; FINANCE finance-bi@corp.example 30; PRODUCT product-data@corp.example 40; MARKETING marketing-ops@corp.example 50; HR hr-data@corp.example 60; PARTY party-data@corp.example 70; LOCATION retail-network@corp.example 80; REFERENCE data-office@corp.example 90; MEDICAL_DEVICES regulatory-affairs@corp.example 100; GOVERNANCE data-office@corp.example 110.

#### 3.10.2 `load_config.py`

| Option | Effect |
|---|---|
| (none) | loads the module's packaged file, `ebx-data-catalog/src/main/resources/com/on/ebx/catalog/catalog-config.json`, found under `EBX_WORKSPACE` (default: two folders above the script) |
| `<file>` | loads another file |
| `--update` | also overwrites existing rows with `PUT` (default: create missing only, existing ones "kept") |
| `--export [file]` | writes the instance's `Person`, `Tag`, `Domain`, `GlossaryTerm` rows (non-empty values, associations skipped) to the file (default `catalog-config.json`) |

- Endpoint `EBX_URL/ebx-dataservices/rest/data/v1/BDataCatalog/DataCatalog/root`, Basic auth `EBX_AUTH`.
- Tables processed in order `Person`, `Tag`, `Domain`, `GlossaryTerm` (primary key `code`); People first because
  owners are foreign keys (a missing Person makes the Domain insert fail). `GovernanceSettings` is deliberately left
  out (it holds the link secret).
- Skipped (read-only associations): `Domain.assets`, `Domain.dataProducts`, `GlossaryTerm.columns`.
- Values wrapped in the Data Services envelope; lists become arrays of `{"content": v}`.
- Output per table: "N created, N updated, N kept"; failing calls printed.
- Note: the shipped domain owners (e.g. `party-data@corp.example`) must exist as Person rows; on an instance without
  them the loader's Domain inserts fail unless the startup migration or `seed_people.py` created them first.

#### 3.10.3 Related system properties (read by backend code)

| Property | Default | Effect |
|---|---|---|
| `ebx.catalog.seedConfig` | true | seed the tags and glossary terms of `catalog-config.json`, the six domains of `CatalogInstaller.DOMAINS`, the settings rows and the shipped process-workflow rows at startup |
| `ebx.catalog.seedDemo` | false | opt-in: create connector `CatalogDemoH2` and source `DEMO_H2` at startup |
| `ebx.catalog.accessWorkflow` | `CatalogAccessRequest` | publication launched per PENDING request |
| `ebx.catalog.alertWorkflow` | `CatalogAlertDispatch` | publication launched per NEW alert |
| `ebx.catalog.tagReviewWorkflow` | `CatalogTagReview` | review publication |
| `ebx.catalog.tagReview` | true | false = no review workflow opened |
| `ebx.catalog.tagReview.openOnStartup` | true | startup sweep of pending suggestions |
| `ebx.catalog.tagReview.startupDelaySeconds` | 120 | delay of that sweep |
| `ebx.catalog.sampleWorkflow` | `CatalogSample` | on-demand sample publication |
| `ebx.catalog.llm.connector` / `values` / `maxValues` / `batchSize` / `minConfidence` | "" / masked / 5 / 20 / 50 | LLM settings used only when no `TaggingSettings DEFAULT` record exists |

---

### 3.11 Demo kit (`tools/demo`)

Prerequisites (from scripts): ON EBX running with ebx-connectors and ebx-data-catalog; the H2 TCP server of the
FastTrack instance on port 9092 (`-baseDir …/ebxRepository/h2`); `admin:admin` (overridable with `EBX_URL`/`EBX_AUTH` in the
scripts that read them; several older scripts hard-code `http://localhost:8080` and `admin:admin`); Java + `h2.jar` of
the server project (`EBX_WORKSPACE`, default a FastTrack 6.3.0 workspace path); Python 3; `curl`;
ebx-perspective-admin for step 11. Nothing in the kit runs inside the module: all writes go through Data Services,
the Connectors REST API or the catalog REST API.

#### 3.11.1 `install_demo.sh` — one-shot installation (idempotent)

| Step | Action |
|---|---|
| 1/11 | H2 warehouse: `load_demo.sh` (full when Tomcat is stopped; `--more-only` when running). Skipped with `--no-h2`. |
| 2/11 | `seed_people.py`, then `seed_source.py` (creating the source generates its flows) |
| 3/11 | `run_flow.sh scan` |
| 4/11 | `run_flow.sh sample` |
| 5/11 | `run_flow.sh profile` |
| 6/11 | `seed_lineage.py`, `seed_products.py`, `seed_more.py` |
| 7/11 | `openlineage_events.py`, `openlineage_more.py` |
| 8/11 | `seed_history.py`, then `run_flow.sh profile` again |
| 9/11 | `seed_ebx.py --quiet` |
| 10/11 | `seed_publication.py`; then `run_flow.sh scan 500 EBX_TEST` and `lineage 500 EBX_TEST` (skipped with a message when the scan fails) |
| 11/11 | `perspective/perspective.py` (message when not installable) |

#### 3.11.2 Scripts

| Script | What it loads / does | Volumes |
|---|---|---|
| `load_demo.sh [--more-only]` | `catalogdemo.sql` in embedded mode (`jdbc:h2:file:…/catalogdemo;AUTO_SERVER=TRUE`, only safe with EBX stopped), then `catalogdemo_more.sql` through TCP `jdbc:h2:tcp://localhost:9092/catalogdemo` (user `sa`, empty password); prints tables and row counts | base: SALES.CUSTOMER 400, SALES.ORDERS 3000, HR.EMPLOYEE 60, view FINANCE.REVENUE, users ANALYST1, ANALYST2, MARKETING. More: REFERENCE.CURRENCY 5, REFERENCE.COUNTRY, HR.DEPARTMENT, PRODUCT.SUPPLIER 40, PRODUCT.PRODUCT 250, PRODUCT.INVENTORY 500, SALES.ORDER_LINE 9000, FINANCE.INVOICE, FINANCE.PAYMENT, MARKETING.CAMPAIGN 30, MARKETING.LEAD 1500, views FINANCE.MONTHLY_REVENUE, SALES.CUSTOMER_LTV, MARKETING.CAMPAIGN_PERFORMANCE, PRODUCT.PRODUCT_MARGIN, users DATASCIENCE, CONTROLLING, AUDIT, table REFERENCE.COMPANY (publication target) |
| `seed_people.py` | Creates or refreshes Person rows (name, kind, organisation, e-mail, EBX profile, active); exits if `Person` table unreachable; `ensure()` reused by `seed_lineage_volume.py` | 30 people; `crm-team@corp.example` → `RSteward` role; `data-office@corp.example` → `Badministrator`; everyone else without EBX access |
| `seed_source.py` | Connector `CatalogDemoH2` (type h2, `jdbc:h2:tcp://localhost:9092/catalogdemo`, authType NONE, user sa, trust 60, category DATABASE) and source `DEMO_H2` (platform H2, env DEV, schema filter `SALES,FINANCE,HR,PRODUCT,MARKETING,REFERENCE`, namespace `h2://localhost:9092/catalogdemo`, `grantSql` `GRANT SELECT ON ${asset} TO ${user}`, `revokeSql` `REVOKE SELECT ON ${asset} FROM ${user}`, owner data-platform@corp.example, lastScanStatus NEVER). Existing source: schema filter realigned only. | 1 connector, 1 source |
| `run_flow.sh scan|profile|sample|lineage [max] [SOURCE]` | Finds the mapping id by label `Catalog <op>: <SOURCE>` via `GET /ebx-connectors/rest/v1/mappings`, runs `POST /ebx-connectors/rest/v1/sync/<id>?max=<max>` and prints the report head | default max 500, source `DEMO_H2` |
| `seed_lineage.py` | After the first scan: owner, steward, expert, domain, refresh, SLA on 4 assets; 10 MANUAL column edges into FINANCE.REVENUE (confidence 100), skipping existing endpoint pairs | 4 assets, 10 edges |
| `seed_products.py` | 4 glossary terms (CUSTOMER, NET_REVENUE incl. "chiffre d'affaires", ORDER, EMPLOYEE; APPROVED, owner data-office) linked to 6 columns; 3 products (CUSTOMER_360 PUBLISHED, REVENUE_KPI PUBLISHED, HEADCOUNT DRAFT); popularity and business names on 4 assets | 4 terms, 3 products |
| `seed_more.py` | Domain descriptions (7 domains incl. MARKETING); ownership, business names, descriptions, SLA, popularity, tags on 18 assets (ORDER_LINE and INVENTORY left undocumented on purpose); 16 more glossary terms and 38 column links; 10 column descriptions; 7 products; 53 MANUAL edges; 6 access requests and 5 alerts in final states (nothing launched) | as listed |
| `openlineage_events.py [--dry-run]` | POSTs START + COMPLETE of dbt model `model.catalogdemo.finance_revenue` with column lineage of FINANCE.REVENUE, and a Power BI COMPLETE `refresh.RevenueDashboard` creating a new "Revenue dashboard" asset | 3 events |
| `openlineage_more.py [--dry-run]` | dbt runs building FINANCE.MONTHLY_REVENUE, SALES.CUSTOMER_LTV, MARKETING.CAMPAIGN_PERFORMANCE (COMPLETE with column lineage); PRODUCT_MARGIN START + FAIL with an `errorMessage` facet; Airflow loads Salesforce `Lead` → MARKETING.LEAD and PIM `products` → PRODUCT.PRODUCT (new namespaces → new sources/assets); Power BI refreshes of the Marketing dashboard and the Revenue dashboard | 11 events |
| `seed_history.py` | For every column with only today's snapshot, back-fills 13 days (`DAYS=13`) of snapshots copied from today with a deterministic ±1.5 % jitter on null rate and distinct count (distinct only when > 20), `driftFlag=false`, `runId=seed-history`, `profiledAt` 03:00 | 13 × eligible columns |
| `seed_ebx.py [--quiet]` | ON EBX itself as source `EBX_TEST` (platform EBX, no connector): 11 domain descriptions/owners; 23 functional datasets → one asset per business table (178 per GUIDE) with columns from `?includeMetamodel=true` and row counts from `:count`; personal-data / IBAN / secret tags from column names (15 name patterns); 23 glossary terms with 53 column links; 8 products; lineage = cross-dataset foreign keys (PLATFORM) + 7 publication edges to the warehouse REFERENCE schema (job `publish_reference_data`, orchestrator EBX) + 12 internal edges; 4 access requests and 3 alerts in final states. Never deletes. | as listed |
| `seed_publication.py` | (1) connector `EBX` (type ebx, Data Services of this instance, Basic with `EBX_AUTH`, property `dataspacePrefix=B`) and source `EBX_TEST` attached to it (namespace `ebx://localhost:8080`) → its flows are generated; (2) connector `CatalogOpenLineage` (type openlineage → `/ebx-data-catalog/rest/v1/openlineage`, property `ebx.namespace`) — skipped with a message when the type is not registered; (3) outbound mapping "Companies -> warehouse REFERENCE.COMPANY" (upsert on `CatalogDemoH2`, inputs `table=REFERENCE.COMPANY`, `key=MDM_ID`, 5 rules) | 2 connectors, 1 mapping |
| `demo_break.sh <incident>` | `type-change` / `type-restore` (FINANCE.INVOICE.AMOUNT_INCL_TAX VARCHAR(20) ↔ DECIMAL(12,2), then scan → TYPE_CHANGE alert); `drift` / `drift-restore` (SALES.CUSTOMER.PHONE nulled for ids not divisible by 3, then profile → DRIFT alert, needs a previous day's snapshot); `new-column` / `new-column-drop` (MARKETING.LEAD.GDPR_DELETE_REQUESTED_AT, then scan) | — |
| `seed_lineage_volume.py [--undo]` | Not part of the installer. 7 inactive sources `VOLUME_*` without connector, 7 team people, 6 jobs (namespace `volume-test`), hub `VOLUME.HUB_ORDERS` (8 columns), 60 upstream assets (120 column edges), 80 downstream (240 edges), 20 reports (depth 2), 5 spreadsheets (depth 3), origins MANUAL / OPENLINEAGE / PLATFORM; prints the hub URL in the DataMarketplace perspective. `--undo` deletes everything record by record. | as listed |
| `webhook_receiver.py [port]` | HTTP server on 127.0.0.1 (default 8766): logs every POST body to stdout and `webhook_receiver.log`, answers 200 "ok"; GET answers "webhook receiver up". Point the `ChatWebhook` connector `baseUrl` at it. | — |

---

### 3.12 Other tools

| File | Role |
|---|---|
| `tools/install.sh [connectors-classes] [catalog-classes]` | Copies compiled classes (defaults `/tmp/conn-classes`, `/tmp/catalog-classes`) into `ebx-connectors/target/classes` and `ebx-data-catalog/target/classes` of `EBX_WORKSPACE` with `rsync --delete` (excluding `META-INF/services`), then re-copies `src/main/resources`. Refuses to run while Tomcat (`org.apache.catalina.startup.Bootstrap`) is running (exit 1); missing source dir exit 2. |
| `tools/build_xsd.py` | Generates `DataCatalog.xsd` (header with `osd:extensions` `CatalogSchemaExtensions`, `validationMessageThreshold` 1000, no dataset inheritance, shared `id` auto-increment type); maps `long` to `xs:decimal`; shared vocabularies (REFRESH, LIFECYCLE, SENSITIVITY, GOVERNANCE_STATUS); sets `recordForm = CatalogForm` on every table. Output path from `EBX_WORKSPACE` (default the parent of `tools/`). "Never edit the XSD by hand." |
| `tools/extend_xsd.py` | Emitter library imported by `build_xsd.py` (`F`, `T`, `table`, `esc`, `XS`). Its own `__main__` is a one-off patch of a Companies.xsd at the path given by `COMPANIES_XSD` (Companies rev 2, 2026-09-04), unrelated to the catalog. |

---

### 3.13 Defaults and constants (by name)

| Constant / default | Value | Where |
|---|---|---|
| `MarketplaceUserService.EBX_UI_BASE_URI` | `/ebx-ui/` | UI |
| Marketplace duration default / client range | 90 / 1–730 days | `MarketplaceUserService` |
| Marketplace default purpose | `ANALYTICS` | `MarketplaceUserService` |
| Tag chips per card | 4 (marketplace), 3 (asset explorer) | UI |
| Trust levels | high ≥ 75, mid ≥ 50 | `trustBadge` |
| `MarketplaceUserService.number` for non-numbers | 999 | UI |
| `CatalogExplorerUserService.FILTER_KEY` | `ftcxFilter` (key `ftcxFilter:<user>`) | sessionStorage, via `ftdcStore` |
| `FormHtml.ORIGIN_KEY` | `ftdcOrigin` (key `ftdcOrigin:<user>`) | sessionStorage, via `ftdcStore` |
| `FormHtml.STYLESHEET` / `VERSION` | `catalog/record-form.css` / `?v=5` | UI |
| `RelatedPane.limit` / quick filter threshold | 500 rows / > 8 rows | UI |
| Column form sparkline | last 30 profiles | `CatalogForm.SparklinePane` |
| Columns tab sparkline | last 14 profiles | `AssetPanes.ColumnsPane` |
| Lineage constants | see 3.6 | `AssetPanes` |
| `TagReviewUserService.STRONG_CONFIDENCE` | 80 | UI |
| `SAMPLE_WAIT_MS` / `SAMPLE_POLL_MS` | 180 000 / 3 000 ms | UI |
| `TagReviews.LAUNCH_GRACE_MS` | 10 min | review counted open |
| `TagReviews.SAMPLE_HOLD_MS` | 10 min | automatic LLM hold |
| Comment truncation (tag decisions) | 1000 chars | `TagReviews` |
| LLM evidence truncation | 2000 chars | `TagReviews.createFromModel` |
| `Stewardship.Settings` defaults | fallbackProfile `Badministrator`, notifyExternal true, externalLinks false, linkValidityDays 7 (clamped 1–90), publicBaseUrl `http://localhost:8080` (trailing slashes stripped), linkSecret "" | `Stewardship` |
| Route codes | `EBX_USER`, `EBX_ROLE`, `ON_BEHALF`, `EXTERNAL_LINK`, `NO_APPROVER` | `Stewardship` |
| `ExternalApprovals.PATH` | `/ebx-data-catalog/rest/v1/approvals/` | backend |
| Token max length | 400 | `ExternalApprovals.verify` |
| Answer comment max | 2000 | `ExternalApprovals.decide`, page textarea |
| `TagReviewUserTask.fallbackProfile` | `Badministrator` | workflow |
| `AccessRevocationTask.publication` | `CatalogAccessRevoke` | scheduler |
| Grant / revoke mapping labels | `Catalog access grant: <source>` / `Catalog access revoke: <source>` | `AccessRequests` |
| Default duration when granting | 90 days | `AccessRequests.transition` |
| `dbUser` derivation | local part before `@`, non-alphanumerics → `_`, trimmed, upper-cased | `AccessRequests.defaultDbUser` |
| LLM settings defaults | values masked, maxValues 5 (0–20), batchSize 20, minConfidence 50 | `LlmTagging.Settings` |

### 3.14 Data quality and automation (since 1.5.0)

#### 3.14.1 Rules, runs and scores

- **Model.** A *dimension* (`DQDimension`, seven shipped by `DQSeed`), a reusable *template* (`DQRuleTemplate`: a business rule
  for the columns of some glossary terms or classifications), a *rule* on one column (`DQRuleOccurrence`), its *runs*
  (`DQRuleRun`), *tickets* (`DQIssue`), *scorecards* (`DQScorecard`) and the daily score history (`DQScoreSnapshot`).
  Chapter 4 describes each table.
- **Rule types.** NOT_NULL, UNIQUE, RANGE_CHECK, FORMAT_REGEX, ENUM_WHITELIST, STRING_MAX_LENGTH, STRING_MIN_LENGTH,
  REFERENCE_CHECK, CROSS_FIELD, FRESHNESS, XPATH_PREDICATE (an EBX XPath condition, created or changed by a catalog
  administrator only) and EXTERNAL. `DQRuleParser` reads a type and its parameters from a sentence in English or French
  (the *Build the rule from its description* action).
- **Templates.** An APPROVED template with automation on applies itself (`DQAutomation.applyTemplate`, from
  `DQRuleTemplateTrigger`) to every column that carries one of its glossary terms or tags, and to a column that later gets
  one (`ColumnTrigger` → `DQAutomation.columnClassified`). Rules a template no longer applies to are switched off, never
  deleted. `DQAutomation.importModelConstraints` turns the constraints of an EBX data model into rules (origin EBX_MODEL).
- **Running** (`DQEngine`). Methods: EBX_EXACT reads every record of a table of this EBX instance and keeps up to 50 failing
  keys; above `-Debx.catalog.dq.maxRecords` (default 2,000,000) with no profile the run is EBX_PARTIAL; PROFILE_ESTIMATE
  estimates from the latest profile (also the fallback of an exact rule on a column outside this instance); EXTERNAL and
  MANUAL take a score sent by a tool or typed by a person (DQRuleOccurrenceTrigger records it as a run). A local table is
  recognised by the lineage namespace of its source (localhost, or `-Debx.catalog.dq.localNamespaces`). The rules of one
  table share one read. A run is made with the runner's rights; a run refused for lack of rights is not recorded.
- **Status.** A score at or above `target` is GOOD, at or above `acceptable` ACCEPTABLE, below it BAD; NOT_RUN and ERROR
  otherwise. A rule falling to BAD raises a DATA_QUALITY alert, at most once a day per rule.
- **Roll-up.** Each run writes `dqScore`, `dqStatus`, `dqRuleCount`, `dqDimensions` and `dqUpdatedAt` on the column, the asset,
  the glossary terms, the data products, the domain and the scorecards concerned: the average of the latest rule scores
  weighted by criticality (low 1, medium 2, high 3, critical 5); the status is BAD when a high or critical rule is below
  acceptable. Each write also writes the score of the day in `DQScoreSnapshot` (`DQOperations.snapshot`).
- **When rules run.** On demand (data quality service, *Run quality rules*, on the selected rules, templates, scorecards,
  assets or columns); by the scheduled task `com.on.ebx.catalog.ebx.scheduler.DQRunTask` (registered by hand in the Task
  scheduler; properties `limit`, default 500 rules per run, and `includeOnScan`, default false), which runs the rules due by
  their frequency, then observes the volume and freshness of up to 1000 assets not observed today when the watch is on.
- **Tickets and notifications** (`DQOperations`, switches of `TrustSettings`). `dqAutoTickets`: a rule turning BAD opens a
  ticket (priority from criticality, assignee from the template owner, then the column, asset or domain steward; due in
  `dqTicketDueDays`); the ticket becomes RECOVERED when the rule is good again and OPEN again if it falls back. `dqAlerts`:
  DQ_CHANGE alerts and notifications to the followers of a rule when its score moves by `dqNotifyChange` points or more.
  `dqExceptionFolder` (under `-Debx.catalog.dq.exceptionRoot`): every exact run writes a CSV of the failing records,
  masked as on the rule page, deleted after `-Debx.catalog.dq.exceptionDays` (default 7). The same records are served by
  `GET /v1/dq/rules/{id}/failing.csv`.
- **Volume and freshness** (`DQObservability`, switch `TrustSettings.obsEnabled`). One reading a day per asset
  (`AssetVolumeSnapshot`): exact for an EBX table of this instance, else the row count of the last scan. The expected range is
  the median of the previous readings ± the band width × the median absolute deviation (at least 5 % of the median), judged
  once `obsMinHistory` readings exist. Freshness: data older than twice the median gap between updates, and at least six hours
  late, is stale. Anomalies raise VOLUME_ANOMALY or FRESHNESS_ANOMALY alerts. A steward answers *Expected* (the band widens and
  the reading becomes a new baseline) or *Real issue*; `DQObservability.learn` reads the answer (`Alert.feedback`).
- **Screens.** The *Data quality* tab of assets, columns, glossary terms, data products, domains and scorecards
  (`DataQualityPane`) is computed only when the tab is opened: the form writes an empty box and a script asks the Ajax component
  `DataQuality` (`DataQualityAjax`, declared in `module.xml`) once the box is displayed. The rule form has *Score*, *Tickets*
  and *Runs* tabs (`RuleScorePane`); the run form a *Run* tab (`DQRunPane`). Failing keys and other source values are shown to
  stewards and above only (`RawValues`). The data quality service (`DataQualityUserService`, steward right) offers, on the
  selected records: Run quality rules, Import rules from the EBX data model, Check volume and freshness, Raise a ticket,
  Download failing records, Build the rule from its description, Apply to glossary terms, and the anomaly answers Expected /
  Real issue.

#### 3.14.2 Pipeline gate (`PipelineGate`)

`GET /v1/gate?asset=<key or table name>&job=<pipeline>&strict=<true|false>` (CONSUME, and read access to the asset). The answer
comes from what the catalog knows of the asset now: a high or critical rule below acceptable, a score under the asset's
`gateMinScore`, a volume or freshness anomaly, an urgent ticket still open. The asset's `gateMode` decides the verdict: OFF
passes (the reasons are still given), WARN passes with the reasons, BLOCK stops; with `strict=true` a BLOCK answers HTTP 409. A
table name that matches several sources answers 409. Each check is logged in `PipelineGateCheck` when the answer is new or
older than `-Debx.catalog.gate.recordMinutes` (default 15), and `Asset.gateVerdict` / `gateCheckedAt` are written. A block raises
a GATE_BLOCKED alert and fires the automation rules, once a day per asset.

#### 3.14.3 Automation rules (`Automation`)

An `AutomationRule` listens for one event: COLUMN_CLASSIFIED, COLUMN_TERM_LINKED, DQ_RULE_BAD, DQ_RULE_RECOVERED,
ANOMALY_RAISED or GATE_BLOCKED. When its conditions match (`ifSensitivity`, `ifGlossaryTerms`, `ifDomain`,
`ifMinCriticality`), it acts: `notify` (people), `notifyOwners` (owner and steward of the asset), `openTicket`, `setGate`
(gate mode of the asset), `preparePush` with `pushRole`. Each firing writes an `AutomationRun` row (DONE, PARTLY, FAILED) and an
AUTOMATION alert, and counts on the rule (`fireCount`, `lastFiredAt`). Rules never fire from inside another rule's actions.
Rules are written by stewards; two inactive examples are created only with `-Debx.catalog.seedAutomationExamples=true`.

#### 3.14.4 Pushes to platforms (`MetadataPushes`)

A `MetadataPush` holds SQL that would write catalog metadata back to a platform: DESCRIPTIONS (descriptions, terms and
classification as comments), TAGS (classification as platform tags), ACCESS (masking or column access for the role of the push,
default `-Debx.catalog.push.role`). It is prepared from the catalog tools service (*Prepare a push to the platform*) or by an
automation rule, always as a DRAFT of whoever prepares it, and approved or rejected (*Approve*, *Reject*) by another steward:
`MetadataPushes.decide` refuses the person who prepared it and, for a push of an automation rule, the person who last edited that
rule (`AutomationRule.editedBy`). A change of the SQL by hand makes the editor its author and sends it back to DRAFT
(`MetadataPushTrigger`, which recognises the module's own writes with `ModuleWrites.active()`). **The catalog never runs the
SQL**: APPLIED, FAILED, `appliedAt` and `result` are not written by any code.

#### 3.14.5 Curation tools (`CatalogToolsUserService`, steward right)

On the selected records of the activated tables: *Suggest missing lineage* (`LineageInference`: inactive INFERRED edges with
reviewStatus SUGGESTED, confirmed or rejected by a steward), *Check the pipeline gate*, *Prepare a push to the platform*,
*Profile values and patterns* (`CatalogCuration.profileValues`: `ProfileSnapshot.topValues` and `patterns`, read with the
session and masked), *Certify* / *Remove certification* (`Asset.certified*`), *Approve onboarding* / *Reject onboarding*
(`GovernanceSettings.assetApproval`: a new asset waits in `approvalStatus` PENDING; a rejected one becomes DEPRECATED),
*Confirm* / *Reject* (a suggested lineage edge), *Policies as SQL* (`GET /v1/policies/sources/{id}.sql`), *Approve* / *Reject*
(a push).

### 3.15 Source wizard (`SourceWizard`, since 1.5.0; filled from an OpenLineage file since 1.6.0)

Service `SourceWizard` on `/root/Source` (catalog right ADMINISTER), opened by the entry *New source* of the perspective and by
the *+ New source* button of the source explorer. Classes `SourceWizard` (rules and creation), `ui.SourceWizardPage`,
`ui.SourceWizardUserService`, `ui.SourceWizardServiceDeclaration`; page script `source-wizard.js`, stylesheet
`source-wizard.css`. Four steps:

1. **Connection.** Cards of the connections of ebx-connectors, read from the Connectors dataset as data with the user's
   session (`ConnectorsContract`), the ones that can scan first; a card *without connection* (lineage only); a card
   *OpenLineage file*.
2. **Description.** Identifier (`[A-Z][A-Z0-9_]{0,39}`, proposed from the connection), label (≤ 255), description (≤ 4000),
   platform (proposed from the connection type, or from the namespace of the file: `platformForNamespace`), environment
   (PROD, PREPROD, TEST, DEV), owner (a Person).
3. **Scope.** Schema filter (≤ 255, with a label per platform family), lineage namespace (≤ 500, must contain `://`; required
   for a file source), grant and revoke statements (≤ 4000; a grant needs a revoke) when the connection can run a statement.
4. **Review.** The flows the catalog will create (`CatalogFlows.DECLARED_OPERATIONS` of the connection), or, for a source
   without connection, that its tables appear when pipelines send lineage events for its namespace.

`SourceWizard.create` writes the `Source` with the user's rights; `SourceTrigger` then creates the flows (2.2).

**OpenLineage file.** The browser reads the file (a JSON array, `{"events": [...]}` or NDJSON, at most 200 MB), sums it up and
proposes the namespace, name, identifier and platform. The file waits in the browser's IndexedDB, keyed by the EBX user
(`ftdcStore(user).file(...)`, prefix `ftswOl`, kept 24 hours), until the source exists; the page that follows the creation then
posts it to `POST /rest/v1/openlineage` in batches of 500 events or 8 MB, with `X-Requested-With: ebx-catalog-client` and the
user's session, and removes it. The import (2.5.1) also sets an asset's description from the `documentation` facet and its owner
from the `ownership` facet (a Person found by code, then by e-mail) when the asset has none; its report counts them
(`assetsDocumented`, `ownersSet`). A file gives a lineage-only source: the tables its jobs touch, their columns and types,
lineage and jobs, not an inventory, values or access statements.

### 3.16 Other pages added since September

- **Search** (`CatalogSearch` service, `CatalogFindUserService` + `SearchViews` + `CatalogSearch`): a query language over the assets
  the reader may read (free words, quoted phrases, field filters such as `kind:`, `sensitivity:`, `domain:`, `tag:`, `term:`,
  `column:`, `certified:`, `dq:`, comparisons such as `trust>=70` or `updated>2026-11-01`, lineage filters such as
  `downstream:`, custom attributes `attr.<key>=`; every clause must hold, `-` or `!=` negates); `GET /v1/search`. Free words are given to the EBX request (`osd:search` on runs of letters and digits)
  unless `-Debx.catalog.search.engineText=false`; assets reached only through a column or a glossary term are read by key
  afterwards. Searches can be saved (`SavedSearch`, shared or not).
- **Dashboard** (`CatalogDashboard` service): widgets of the reader (`DashboardWidget`: COUNT, LIST, BREAKDOWN on a saved search,
  DQ, PENDING); three starter widgets that are not stored when the reader has none.
- **Usage analytics** (`CatalogUsage` service, steward right, `UsageAnalyticsUserService`): page views from `AssetView` (only with
  `-Debx.catalog.usage.recordViews=true`), and figures from the catalog's own tables.
- **Business glossary page** (`BusinessGlossary` service, `GlossaryUserService`, `glossary.js`, `glossary.css`): terms as cards or
  as a table. The *Card* / *Table* switch hides one view with the `hidden` attribute; `glossary.css` carries
  `.ft-glossary [hidden] { display: none !important; }` so that the grid layout of the page does not show the hidden view.
  The view, the search text, the status and the letter are kept per user in the browser (`ftdcStore(user)`).
- **My favorites** (`MyFavorites` service, `FavoritesUserService`): the reader's favorites; drawing the page deletes those whose
  target is gone.
- **Home** (`CatalogHome` service) and **About** (`About` service: version, build and the help pages).

### 3.17 Data preview, Governance policies tab, model of a source (1.7.0)

#### 3.17.1 Data preview of an asset (`DataPreviewPane`, `preview.js`, `DataPreview`, `PreviewRules`)

- **Tab** `dataPreview` of the Asset form (`DataPreviewPane`, stylesheet `catalog/preview.css`), shown with the pane right
  `PANE_DATA_PREVIEW` (CONSUME). The tab holds no value and no column name. Its script (`preview.js`, read from the class path by
  `ClasspathText`) asks `GET /v1/preview/plan` when the tab is first displayed, and the rows only on the button **Show the
  first rows**. Every call carries `X-Requested-With` and `cache: no-store`.
- **Two origins.** A table of this repository (`plan.local = true`) is read by the module: `POST /v1/preview`
  (`DataPreview.rows`). Any other table is read at its source by ebx-connectors (`POST <connectors>/rest/v1/catalog/preview?asset=`),
  which answers EBX administrators only: the button is enabled for those when the reader holds `PANE_DATA_PREVIEW_SOURCE`
  (ADMINISTER) and the EBX role administrator; other readers see the plan and the reason (`remoteReserved`).
- **Plan** (`DataPreview.plan`, no value): `local`, `columns` (name, label, type, `shown`, `reason`), `counts` (`columns`, `shown`, `masked`,
  `hidden` = hidden by EBX), `problem` (`NO_CONNECTION`, `SOURCE_INACTIVE`, `NO_COLUMNS`, `TABLE_HIDDEN`, `NOT_A_TABLE`). A column whose
  field EBX hides from the reader is counted, not named.
- **Rule** (`PreviewRules`, pure, fail closed). A column is shown (`SHOWN`) only when its sensitivity is PUBLIC or INTERNAL,
  none of its tags is protected and no protected tag is waiting for a review on it. A tag is protected when its own
  sensitivity is not PUBLIC or INTERNAL, when its family is personal data, or when the reader cannot read it. Reasons of a
  masked column: `UNCLASSIFIED`, `CONFIDENTIAL`, `RESTRICTED`, `PERSONAL_DATA`, `SENSITIVE_TAG`, `UNKNOWN_TAG`,
  `PENDING_REVIEW`, `TABLE_PROTECTED` (a table read at its source whose own classification or tags are protected: masked as a
  whole), `NOT_A_VALUE` (a file, a picture, a group of fields).
- **Rows of a table of this repository** (`DataPreview.rows`): the reader's own permissions on the dataspace, the dataset and
  the table node (`DQEngine.readableTable`), on each record, and on each field of each record; the values of a masked column
  are not read; a foreign key is sent as its raw key; a list shows its first `LIST_VALUES` (5) values. `rows` are arrays
  aligned with `columns`: a text, `null`, or `{"hidden": true}` for a field EBX hides on that record. Answer 409 for a table
  that is not of this repository.
- **Bounds** (`PreviewRules`): `ROWS` 20 (the first ones, no offset), `COLUMNS` 200, `VALUE_CHARS` 256.
- **Trace and storage.** Nothing is stored. Each read that returns rows writes one line to the kernel log:
  `[data-catalog] data preview: user= asset= rows= columnsShown= columnsMasked=`. Both routes answer with
  `Cache-Control: no-store, private`, `Pragma: no-cache` and `X-Content-Type-Options: nosniff`.
- **Screen.** Masked columns are folded (**Show the masked columns**, each cell reading *masked*); **Table** or **One record
  at a time**; **Hide values (screen sharing)** replaces the displayed values by dots (display only); **Clear** removes the
  rows from the page.

#### 3.17.2 Governance policies tab (`PolicyAssociationsPane`)

Tab `policies` of the Asset, Column and Tag forms (title "Governance policies", stylesheet `catalog/policies.css`), read with
the pane right `PANE_POLICIES` (STEWARD). It lists, for each tag of the record, the versions of `/root/Policy` the tag is
bound to (`Tag.policyBindings`, written by bulk governance in mode `bindPolicies`) as `PolicyRegistry.effectiveForRecord`
returns them: policy and version, type, state in words (in force, not active, incomplete in the register, dates to correct, not in force yet, expired, version not in
the register, old link never checked, tag switched off), accountable
owner, period, authoritative reference (a link only for an `http(s)` address), and the conflicts between versions of the
same type. It documents: nothing is enforced at a source and nothing is changed from the tab. With nothing to list, the
tab says why (no policy registered, no tag on the record, or tags without a binding) and how a binding is made. The menu
entry of the register keeps its label "Policies (catalog only)".

#### 3.17.3 Model of a source (`SourceModelPane`, `source-model.js`, `SourceModel`, `ModelRelations`)

- **Tab** `model` of the Source form, between Assets and Flows (stylesheet `catalog/source-model.css`), shown with the pane
  right `PANE_SOURCE_MODEL` (CONSUME). The tab holds nothing of the model: its script asks
  `GET /v1/sources/{id}/model?schema=&deduce=` when the tab is first displayed.
- **Answer** (`SourceModel.model`, metadata only, read under the reader's session, no call to the source): `schemas` (name,
  tables, `shown`), `tables` (key, schema, name, label, kind, description, sensitivity, rows, `columns` with name, type, key,
  what the catalog says of them), `relations` (`from`, `fromColumn`, `to`, `toColumn`, `kind`), `outside` (relations to tables
  of schemas not drawn), `truncated`, `limit`, `deduced`. An asset or a column EBX hides from the reader is not in the
  answer. Assets without a schema name are grouped by the part of their qualified name before `/root/` (`dataspace/dataset` for an
  EBX source), the others under "(no schema)" (`ModelRelations.group`).
- **Bounds**: `TABLES` 80 and `COLUMNS` 300 per table in one answer. With no schema asked, a source of at most `WHOLE` (40)
  tables is drawn whole, a larger one starts with its largest schema; the reader then picks schemas.
- **Relations** (`ModelRelations`, pure). `DECLARED`: the column's `referencedTable` (qualified name of the table pointed to,
  several separated by commas) and `referencedColumn`, written by the scan (section 2.2). A column scanned before the two
  fields existed is still read the old way: an EBX foreign key from its native type `foreignKey -> [dataspace/][dataset]/root/Table`,
  a Salesforce reference from the native type `reference` and a description ending with `→ Target`. `NAMED`: deduced from
  names when nothing declares the relation: a column carrying the name of the single-column primary key of exactly one other
  table, or named after one other table followed by `id`. Deduced relations are drawn dotted and can be switched off
  (`deduce=false`).
- **Screen** (`source-model.js`): one card per table grouped by schema, relation lines between cards. A long card is cut, the key
  columns and the columns of a relation being kept first; **Keys only** reduces every card to those. Tools: search, schema picker,
  **Tidy up**, **Fit**, zoom, **Deduced relations** (on / off), **Full screen**; a card can be dragged. Read-only: nothing is written and the positions
  of a session are not kept. The layout, the routing of the lines and the grouping are the part of the script between
  `// -- pure` and `// -- end pure`, tested by `tools/test_source_model.cjs`.

---

## 4. Data model reference

Every table and attribute of `DataCatalog.xsd`: 46 tables, generated by `tools/build_xsd.py`. Cardinality `0..1` means optional, `1..1` mandatory, `0..n` a repeatable (multi-valued) field and `0..0` an association (computed by EBX, never stored). *Constraints* lists schema facets (maximum length, pattern), foreign keys, enumerations, computed values and the Java constraint classes; *Default* is the value declared in the schema — defaults applied by code at run time are given in the definition.

The catalog rights (CONSUME < STEWARD < OWN < ADMINISTER, given by the table `AccessRight` or the default roles) also apply to the tables themselves, through `CatalogTableRights` and the access rules it drives: each section says what a table asks. The EBX permissions of the dataspace and dataset still apply on top, and the module's own writes (triggers, workflow steps, the installer) run with all privileges.

| Table | Label | Primary key | Attributes |
|---|---|---|---|
| [`Domain`](#table-domain) | Domains | `/code` | 14 |
| [`Tag`](#table-tag) | Tags | `/code` | 14 |
| [`TaggingSettings`](#table-taggingsettings) | Tagging settings | `/code` | 7 |
| [`Person`](#table-person) | People | `/code` | 8 |
| [`GovernanceSettings`](#table-governancesettings) | Governance settings | `/code` | 8 |
| [`TrustSettings`](#table-trustsettings) | Trust settings | `/code` | 19 |
| [`Favorite`](#table-favorite) | Favorites | `/userLogin` `/targetType` `/targetKey` | 4 |
| [`ProcessWorkflow`](#table-processworkflow) | Process workflows | `/id` | 9 |
| [`GlossaryTerm`](#table-glossaryterm) | Glossary terms | `/code` | 29 |
| [`Source`](#table-source) | Sources | `/id` | 18 |
| [`Asset`](#table-asset) | Assets | `/assetKey` | 99 |
| [`Column`](#table-column) | Columns | `/columnKey` | 48 |
| [`Job`](#table-job) | Jobs | `/id` | 13 |
| [`Run`](#table-run) | Runs | `/id` | 11 |
| [`LineageEdge`](#table-lineageedge) | Lineage edges | `/edgeKey` | 19 |
| [`ProfileSnapshot`](#table-profilesnapshot) | Profile snapshots | `/column` `/profileDate` | 25 |
| [`Alert`](#table-alert) | Alerts | `/alertKey` | 19 |
| [`TagSuggestion`](#table-tagsuggestion) | Tag suggestions | `/column` `/tag` | 11 |
| [`TermSuggestion`](#table-termsuggestion) | Term suggestions | `/id` | 11 |
| [`ColumnSample`](#table-columnsample) | Column samples | `/id` | 9 |
| [`DataProduct`](#table-dataproduct) | Data products | `/code` | 26 |
| [`AccessRequest`](#table-accessrequest) | Access requests | `/id` | 26 |
| [`AssetView`](#table-assetview) | Page views | `/id` | 5 |
| [`AssetAuditLog`](#table-assetauditlog) | Asset audit log | `/id` | 9 |
| [`CustomAttributeDefinition`](#table-customattributedefinition) | Custom attribute definitions | `/key` | 8 |
| [`Policy`](#table-policy) | Policies | `/id` `/version` | 9 |
| [`DQRuleRun`](#table-dqrulerun) | DQ Rule Runs | `/id` | 20 |
| [`OutputPort`](#table-outputport) | Output ports | `/id` | 31 |
| [`ProductField`](#table-productfield) | Product fields | `/id` | 15 |
| [`AccessRight`](#table-accessright) | Access rights | `/profile` | 3 |
| [`BackgroundTask`](#table-backgroundtask) | Background tasks | `/id` | 11 |
| [`DQDimension`](#table-dqdimension) | Data quality dimensions | `/code` | 5 |
| [`DQRuleTemplate`](#table-dqruletemplate) | Data quality rule templates | `/code` | 23 |
| [`DQRuleOccurrence`](#table-dqruleoccurrence) | Data quality rules | `/id` | 32 |
| [`DQScoreSnapshot`](#table-dqscoresnapshot) | Data quality score history | `/scope` `/scopeKey` `/day` | 7 |
| [`DQIssue`](#table-dqissue) | Data quality tickets | `/id` | 18 |
| [`DQScorecard`](#table-dqscorecard) | Data quality scorecards | `/code` | 12 |
| [`AssetVolumeSnapshot`](#table-assetvolumesnapshot) | Volume and freshness readings | `/asset` `/day` | 7 |
| [`PipelineGateCheck`](#table-pipelinegatecheck) | Pipeline gate checks | `/id` | 9 |
| [`MetadataPush`](#table-metadatapush) | Pushes to platforms | `/id` | 17 |
| [`AutomationRule`](#table-automationrule) | Automation rules | `/code` | 19 |
| [`AutomationRun`](#table-automationrun) | Automation log | `/id` | 9 |
| [`SavedSearch`](#table-savedsearch) | Saved searches | `/id` | 6 |
| [`DashboardWidget`](#table-dashboardwidget) | Dashboard widgets | `/id` | 8 |
| [`StructureChange`](#table-structurechange) | Planned structure changes | `/id` | 12 |
| [`StructureChangeItem`](#table-structurechangeitem) | Planned tables and columns | `/id` | 21 |

### Table `Domain` — Domains

*Schema description:* Business domains used to group assets and data products in the marketplace.

**Purpose.** A business domain (Customer, Sales, Finance...) that groups assets, data products and glossary terms. It organises the marketplace and the asset explorer, and supplies the last-resort people for decisions: its steward and owner are used when an asset has no responsible person of its own. A domain may have a parent domain, and it carries the data quality score of its assets (dq* fields, written by DQEngine).

**Life cycle.** Created and maintained by administrators in the UI or over Data Services. At startup, CatalogInstaller.seed adds any of its 6 default domains that are missing (never updates or deletes existing rows; skipped entirely with -Debx.catalog.seedConfig=false). The configuration kit tools/config/load_config.py loads, when someone runs it, the 11 domains of the packaged file catalog-config.json (creates missing rows, overwrites only with --update). The Collibra glossary flow only looks domains up by label; no module code deletes a domain.

**Identification.** Primary key /code (string, max 40). Default label ${./label}. Record form CatalogForm.

**Default data.** Installer seed (CatalogInstaller.DOMAINS, code / label / displayOrder): CUSTOMER / Customer / 10; SALES / Sales / 20; FINANCE / Finance / 30; HR / Human resources / 40; PRODUCT / Product / 50; REFERENCE / Reference data / 90 (no owner or steward). Packaged file catalog-config.json (loaded only by running load_config.py; the startup seed does not read its domains): CUSTOMER 10, SALES 20, FINANCE 30, PRODUCT (Product & supply) 40, MARKETING 50, HR 60, PARTY 70, LOCATION 80, REFERENCE 90, MEDICAL_DEVICES 100, GOVERNANCE 110, each with an owner Person code (e.g. crm-team@corp.example, data-office@corp.example) that must exist as a Person first.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields, then the tabs Assets, Data products, Glossary terms, Data quality. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with ADMINISTER, deleted with ADMINISTER.

**Technical properties.** path `/root/Domain`; primary key `/code`; record label `${./label}`; record form `CatalogForm`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `code` | Code | string | 1..1 |  | maxLength=40 | Stable business identifier of the domain (e.g. CUSTOMER, FINANCE), mandatory, max 40 characters. It is the value stored in Asset.domain, DataProduct.domain and GlossaryTerm.domain, and the key the marketplace and explorer filters use. Written by the administrator (or the installer seed); not changed by any module code. |
| `label` | Label | string | 1..1 |  | maxLength=120 | Display name of the domain, mandatory, max 120 characters; also the record label. Shown on the domain filter buttons and section headings of the marketplace and in the asset explorer, and included in the explorer's search text. The Collibra glossary flow matches a Collibra term's domain against this label to set GlossaryTerm.domain. |
| `description` | Description | text | 0..1 |  | maxLength=2000 | Free-text scope of the domain (up to 2000 characters), written by the administrator or the seed. Shown under the domain heading in the marketplace; not used in any computation. |
| `owner` | Domain owner | string | 0..1 |  | Foreign key → /root/Person | Person (foreign key to Person) accountable for the domain. Last fallback of the approval chain: an access request whose asset and data product have no owner is routed to the domain owner (Stewardship.forAccessRequest), and a tag review falls back to it after the asset steward, asset owner and domain steward (Stewardship.forTagReview). Written by the administrator; the startup People.migrate turns a legacy free-text value into a Person. |
| `steward` | Domain steward | string | 0..1 |  | Foreign key → /root/Person | Person (foreign key to Person) who reviews the tags of the domain's assets that have no steward or owner of their own: third in the tag-review chain (asset steward, asset owner, domain steward, domain owner). Not used for access approval. Written by the administrator. |
| `displayOrder` | Display order | int | 0..1 | `100` |  | Integer sort key of the domain in the marketplace and asset explorer (ascending). Schema default 100; the installer seeds 10 to 90 and the config kit 10 to 110. Written by the administrator; display only. |
| `assets` | Assets | string | 0..0 |  | Association (inverse of /root/Asset/domain) | Read-only association listing the assets whose Asset.domain is this domain (inverse of /root/Asset/domain). Computed by EBX, never stored. |
| `dataProducts` | Data products | string | 0..0 |  | Association (inverse of /root/DataProduct/domain) | Read-only association listing the data products whose DataProduct.domain is this domain (inverse of /root/DataProduct/domain). Computed by EBX, never stored. |
| `dqScore` | Data quality score (%) | decimal | 0..1 |  |  | Weighted average of the latest scores of the quality rules of this domain (all its assets) (criticality weights: low 1, medium 2, high 3, critical 5). Empty: no rule has run. |
| `dqStatus` | Data quality status | string | 0..1 |  | maxLength=40; Values: `GOOD` (Good (meets target)), `ACCEPTABLE` (Acceptable (below target)), `BAD` (Bad (below acceptable)), `NOT_RUN` (Not run yet), `ERROR` (Could not run) | Worst status of its rules that matter: BAD if a high or critical rule is below its acceptable threshold. |
| `dqRuleCount` | Quality rules | int | 0..1 |  |  | Number of rules with a score that the roll-up counted. Written by DQEngine with the score; 0 when no rule has a score. |
| `dqDimensions` | Scores by dimension (JSON) | text | 0..1 |  | maxLength=4000 | {"COMPLETENESS": 98.5, ...}: written with the score. |
| `dqUpdatedAt` | Quality score updated at | dateTime | 0..1 |  |  | When DQEngine last wrote the score. Each write also writes the score of the day in DQScoreSnapshot. |
| `parent` | Parent domain | string | 0..1 |  | Foreign key → /root/Domain | Empty for a top-level domain; set for a sub-domain. |

### Table `Tag` — Tags

*Schema description:* Classification tags: GDPR, PCI, confidentiality, quality. Some carry a detection pattern used by the automatic tagging.

**Purpose.** A classification label that can be put on columns (and, by hand, on assets): GDPR personal data, PCI payment data, confidential data, quality markers. A tag carries the sensitivity it implies and, optionally, a Java regular expression that lets the automatic classification suggest it from sampled values.

**Life cycle.** Maintained by catalog administrators. At startup CatalogInstaller.seed creates the tags of the packaged file catalog-config.json that are missing (never overwrites or deletes; skipped with -Debx.catalog.seedConfig=false); the only update is a one-time one: while no tag has name hints yet, the existing tags of the file get their nameHints, dataTypes and peopleOnly. Tags are read by Tagging.classify (patterns, exact-value dictionaries, name hints), by LlmTagging (the active tags sent to the language model), and by the tag review; applying or removing them on columns is done by Tagging.apply / Tagging.unapply. Policy bindings are changed only by a catalog administrator (TagPolicyBindingTrigger). No module code creates or deletes tags beyond the seed.

**Identification.** Primary key /code (string, max 40). Default label ${./label}. Record form CatalogForm.

**Default data.** 58 tags read from the packaged file `catalog-config.json` (module resources, section `Tag`) and created by the installer when missing, by family: OTHER (3): ANONYMISED, LEGAL_HOLD, REGULATORY_REPORTING; PAYMENT (6): BANK_ACCOUNT, BIC, CARD_EXPIRY, CARD_NUMBER, CARD_SECURITY_CODE, IBAN; PERSONAL_DATA (28): BIOMETRIC, CHILD_DATA, CRIMINAL_RECORD, DATE_OF_BIRTH, DRIVING_LICENCE, EMAIL, ETHNIC_ORIGIN, GENDER, GENETIC, GEOLOCATION, HEALTH, IP_ADDRESS, NATIONALITY, NATIONAL_ID, NIR, ONLINE_IDENTIFIER, PASSPORT_NUMBER, PERSONAL_DATA, PERSONAL_TAX_ID, PERSON_IDENTIFIER, PERSON_NAME, PHONE, POLITICAL_OPINION, POSTAL_ADDRESS, PSEUDONYMISED, RELIGIOUS_BELIEF, SEX_LIFE_ORIENTATION, TRADE_UNION; QUALITY (4): CERTIFIED, DEPRECATED, GOLDEN_SOURCE, KNOWN_ISSUE; BUSINESS (11): COMPANY_REGISTRATION, EXTERNAL_DATA, GTIN, KPI, LEI, MASTER_DATA, OPEN_DATA, REFERENCE_DATA, TRANSACTIONAL_DATA, UDI, VAT_NUMBER; CONFIDENTIAL (6): CONTRACT_TERMS, COST_AND_MARGIN, SALARY, SECRET, TRADE_SECRET, UNPUBLISHED_FINANCIALS. All active. A detection pattern on CARD_NUMBER, EMAIL, IBAN, IP_ADDRESS, LEI, NIR, PHONE, VAT_NUMBER; automatic application on EMAIL and IP_ADDRESS only; threshold 80 except IP_ADDRESS 90, LEI 90, PHONE 90. 43 tags carry name hints (nameHints, dataTypes, peopleOnly).

**Form and rights.** Record form `CatalogForm`: the home tab with the fields, then the tabs Governance policies, Tagged columns, Tagged assets, Suggestions. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with ADMINISTER, deleted with ADMINISTER. A change of policyBindings asks ADMINISTER (TagPolicyBindingTrigger).

**Technical properties.** path `/root/Tag`; primary key `/code`; record label `${./label}`; record form `CatalogForm`; trigger `TagPolicyBindingTrigger`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `policyBindings` | Policy bindings (JSON) | string | 0..1 |  | maxLength=100000 | JSON array of the exact policy versions bound to the tag (at most 50), each naming a Policy id and version. A binding added must name an ACTIVE version in effect now (TagPolicyBindingTrigger); only a catalog administrator changes it, by hand or through BulkGovernance. Read by the Policies (catalog only) tab of tags, assets and columns. No policy is enforced. |
| `code` | Code | string | 1..1 |  | maxLength=40 | Stable identifier of the tag, mandatory, max 40 characters; the value stored in Column.tags, Asset.tags, DataProduct.tags, TagSuggestion.tag and GlossaryTerm.tags. PERSONAL_DATA is the umbrella tag added with any PERSONAL_DATA-family tag (Tagging.apply). Which tags a column name suggests is data of each tag (nameHints, dataTypes, peopleOnly) since the vocabulary moved from the code to this table. |
| `label` | Label | string | 1..1 |  | maxLength=120 | Display name of the tag, mandatory, max 120 characters; record label. Shown in the column and asset panes, the explorer filters and the tag review, and sent to the language model with the tag list. |
| `family` | Family | string | 1..1 | `OTHER` | maxLength=40; Values: `PERSONAL_DATA` (Personal data (GDPR)), `PAYMENT` (Payment data (PCI)), `CONFIDENTIAL` (Confidential), `QUALITY` (Data quality), `BUSINESS` (Business classification), `OTHER` (Other) | Classification family, mandatory, schema default OTHER. Values: PERSONAL_DATA (personal data under GDPR), PAYMENT (payment data, PCI), CONFIDENTIAL (confidential business data), QUALITY (data quality markers), BUSINESS (business classification), OTHER. Behavioural rule: applying a PERSONAL_DATA-family tag also adds the PERSONAL_DATA umbrella tag to the column (when that tag exists), and taking back the last such tag removes the umbrella (Tagging.apply / unapply); the family is also sent to the language model and used for grouping in the UI. |
| `sensitivity` | Sensitivity | string | 0..1 | `INTERNAL` | maxLength=40; Values: `PUBLIC` (Public), `INTERNAL` (Internal), `CONFIDENTIAL` (Confidential), `RESTRICTED` (Restricted) | Sensitivity implied by the tag; schema default INTERNAL. Values, in increasing order: PUBLIC, INTERNAL, CONFIDENTIAL, RESTRICTED. When the tag is applied, Column.sensitivity is raised to the highest of its current value and this one, and Asset.sensitivity to the highest of its columns; when it is taken back, a column sensitivity that came from this tag falls back to the highest remaining tag's (a value set higher by hand is kept). Empty: applying the tag changes no sensitivity. |
| `description` | Description | text | 0..1 |  | maxLength=2000 | Explanation of what the tag means (up to 2000 characters). Sent to the language model as part of the tag list so it can pick tags; otherwise display only. |
| `detectionPattern` | Detection pattern (regex) | string | 0..1 |  | maxLength=500 | Java regular expression that must match a whole sampled value (Matcher.matches) for the tag to be detected; empty means the tag is never suggested from values (it can still come from the column name or the language model). An invalid regex is silently skipped. Written by the administrator; only active tags are tried. |
| `detectionThreshold` | Detection threshold (%) | int | 0..1 | `80` |  | Match rate, in percent of non-empty sampled values, used with the pattern; schema default 80, and 80 is also the code fallback when empty. A suggestion (origin REGEX, confidence = match rate) is created as soon as at least one value matches and the rate reaches half the threshold; the full threshold is required for automatic application. |
| `dictionaryConfig` | Value dictionary (versioned JSON) | text | 0..1 |  | maxLength=100000 | Optional exact full-value dictionary: {"version":"v1","normalization":"TRIM_CASE_FOLD","values":["approved value"]}. Normalization is NONE, TRIM or TRIM_CASE_FOLD (Locale.ROOT lowercase, no substring matching). At most 1000 values of 256 characters. Minimum detectionThreshold match rate creates a pending suggestion only, never auto-applied. No default dictionary is inferred. |
| `nameHints` | Column-name hints | string | 0..n |  | maxLength=120 | Words that suggest the tag when a column name contains them, on whole words (FIRST_NAME, firstName and first-name all read "first name"). "bank account": words in a row; "diagnos*": any word starting with the stem; "=pan": the whole name only; "-web": never when the name has this word; "@line1": a part that counts only under a group matching another hint (Address/Line1). A name ending with a qualifier (PhoneType, EmailOptIn) matches only a hint ending with that word. Empty: never suggested from the name. |
| `dataTypes` | Accepted data types | string | 0..n |  | maxLength=40; Values: `STRING` (Text), `INTEGER` (Integer), `DECIMAL` (Decimal), `BOOLEAN` (Boolean), `DATE` (Date), `TIMESTAMP` (Date and time), `BINARY` (Binary), `JSON` (JSON), `OTHER` (Other) | Column types the name hints apply to (no IBAN on a boolean, no salary on a date). A column of unknown type is always accepted. Empty: any type. |
| `peopleOnly` | Only on data about people? | boolean | 0..1 | `false` |  | true: suggested from the column name only when the table describes people (its name, the group path or another column of the group says so). The e-mail or the address of a store or a company is not personal data. |
| `autoApply` | Apply automatically? | boolean | 0..1 | `false` |  | true: a REGEX suggestion whose match rate reaches the threshold is created as APPLIED (decidedBy catalog) and the tag is applied at once; false (schema default): the suggestion waits as PENDING and opens a tag review. Never applies to NAME or LLM suggestions, nor to a tag a steward already rejected on that column. Seeded true only for EMAIL and IP_ADDRESS. |
| `active` | Active? | boolean | 0..1 | `true` |  | Whether the tag takes part in automatic classification; schema default true, seeded true. An inactive tag is skipped by the pattern pass and the column-name pass and is not offered to the language model; tags already on columns are left in place. |

### Table `TaggingSettings` — Tagging settings

*Schema description:* Settings of the automatic tagging. One record, DEFAULT; without it, the system properties -Debx.catalog.llm.* apply.

**Purpose.** Holds the settings of the optional language-model pass of the automatic tagging: whether it runs, which ebx-connectors llm connector it calls, and how much data leaves ON EBX. Only the record DEFAULT is read; it is read again at every pass, so changes need no restart.

**Life cycle.** Record DEFAULT created at startup by CatalogInstaller.seed when missing, carrying over the -Debx.catalog.llm.* system properties (connector, values, maxValues, batchSize, minConfidence) through LlmTagging.propertySettings; skipped with -Debx.catalog.seedConfig=false. Afterwards edited by an administrator (perspective Governance). Read by LlmTagging.settings for the automatic pass, the on-demand REST pass (POST /ebx-data-catalog/rest/v1/tagging/llm) and the Ask the language model panel of the TagReview service. When the record is missing, the system properties apply. No code updates or deletes it.

**Identification.** Primary key /code (string, max 40, default DEFAULT). Default label ${./code}. Record form CatalogForm.

**Default data.** One record DEFAULT seeded by the installer: llmEnabled = true only if -Debx.catalog.llm.connector is set (else false), llmConnector = that property or empty, sampleValues = MASKED (or the -Debx.catalog.llm.values mode), maxValues 5, batchSize 20, minConfidence 50 (or the matching system properties). Not part of catalog-config.json.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields only. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with ADMINISTER, deleted with ADMINISTER.

**Technical properties.** path `/root/TaggingSettings`; primary key `/code`; record label `${./code}`; record form `CatalogForm`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `code` | Code | string | 1..1 | `DEFAULT` | maxLength=40 | Record key; schema default DEFAULT. The tagging engine reads only the record DEFAULT (LlmTagging.settings); any other record is ignored. |
| `llmEnabled` | Language-model pass active? | boolean | 0..1 | `false` |  | true: after each sampling, the active columns that no pattern and no column name settled and that have no tag yet are queued (per asset, debounced 5 s by -Debx.catalog.llm.debounceMs) and sent to the connector; the answers become PENDING suggestions of origin LLM, never applied automatically. Schema default false. Effective only when llmConnector is also filled. The automatic pass is also held for 10 minutes on an asset re-sampled from the review panel. |
| `llmConnector` | Language-model connector | string | 0..1 |  | maxLength=40; Dynamic enumeration: LlmConnectorEnumeration | Identifier of an llm connector of ebx-connectors (value list LlmConnectorEnumeration, read from the Connectors dataset as data; a connector deleted later only shows a validation error). Its URL, credentials and model are set on the connector. Also the default connector of the on-demand REST pass and of the review panel, even when llmEnabled is false; empty disables both unless a connector is passed explicitly (REST ?connector=). |
| `sampleValues` | Sample values sent | string | 1..1 | `MASKED` | maxLength=40; Values: `MASKED` (Masked (shape only: u***2@e***.fr)), `NONE` (None (names, types and descriptions only)), `RAW` (Raw values) | What sampled values accompany the metadata sent to the model, mandatory, schema default MASKED. MASKED: shape only, e.g. u***2@e***.fr (Tagging.mask); NONE: no values, only names, types and descriptions; RAW: the values themselves. Any other or empty value is treated as MASKED; values are cut to 80 characters. Also governs the reduced values kept in memory for an hour for the review panel. |
| `maxValues` | Values per column | int | 0..1 | `5` |  | Maximum number of distinct sampled values sent per column; schema default 5, clamped by code to 0..20 (empty falls back to 5). |
| `batchSize` | Columns per call | int | 0..1 | `20` |  | Number of columns of one table sent in a single model call; schema default 20, minimum 1 enforced by code (empty falls back to 20). |
| `minConfidence` | Minimum confidence (0-100) | int | 0..1 | `50` |  | Confidence (0-100) under which a model answer is dropped; schema default 50, clamped to 0..100 (empty falls back to 50). In the on-demand review preview, answers below it are still shown, marked new, weak. |

### Table `Person` — People

*Schema description:* Data owners, stewards and technical experts. A person with an EBX user or role receives the workflow tasks meant for them; a person without one is represented by the governance profile, and the decision is recorded on their behalf.

**Purpose.** A person or team named as a responsible in the catalog: data owner, steward, technical expert, domain owner, term owner, source owner, approver. A person may or may not have ON EBX access; the linked EBX user or role decides whether workflow tasks reach them directly or go to the governance profile, which decides on their behalf.

**Life cycle.** Created by administrators, or at every startup by People.migrate (called from CatalogInstaller.install regardless of seedConfig), which creates one Person for each distinct owner/steward/technical-expert value of Domain, GlossaryTerm, Source, Asset, Job and DataProduct that has no Person yet (never updates existing ones). Data Services writers must create the Person before writing a responsibility (blocking foreign key): tools/demo/seed_people.py and tools/config/load_config.py do so. Read by Stewardship (routing of tag reviews and access requests), People (names, contacts), Lineage.recipients and the UI. No code deletes a person; set active=false when someone leaves.

**Identification.** Primary key /code (string, max 120). Default label ${./displayName}. Record form CatalogForm.

**Default data.** None seeded by the installer and none in catalog-config.json. Rows appear through the startup migration of existing free-text responsibilities (e.g. the owners of the config-kit domains once loaded), or from the demo kit seed_people.py (team mailboxes such as crm-team@corp.example with EBX profile RSteward, data-office@corp.example with Badministrator, the other teams without EBX access).

**Form and rights.** Record form `CatalogForm`: the home tab with the fields, then the tabs Owned assets, Stewarded assets, Expert of, Data products, Access approvals. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with ADMINISTER, deleted with ADMINISTER.

**Technical properties.** path `/root/Person`; primary key `/code`; record label `${./displayName}`; record form `CatalogForm`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `code` | Code | string | 1..1 |  | maxLength=120 | Stable key of the person or team, mandatory, max 120 characters: an e-mail address, a login or a team name. It is the value stored in every responsibility field (owner, steward, technicalExpert, approver). People.migrate uses the former free-text value unchanged as code, so existing records resolve without rewriting. When no Person row exists, the UI shows the code itself as name and contact. |
| `displayName` | Name | string | 1..1 |  | maxLength=120 | Human-readable name, mandatory, max 120 characters; record label. Shown wherever a responsibility is displayed (People.name) and in work-item labels such as (on behalf of <name>, no EBX access). The migration derives it from the code: marie.martin@corp.example becomes Marie Martin. |
| `kind` | Kind | string | 1..1 | `PERSON` | maxLength=40; Values: `PERSON` (Person), `TEAM` (Team or mailbox) | Whether the entry is an individual or a shared mailbox, mandatory, schema default PERSON. Values: PERSON (a person), TEAM (a team or mailbox). The migration sets TEAM when the local part of the code has no dot (crm-team@...). Informational: not used in routing. |
| `email` | E-mail | string | 0..1 |  | maxLength=255 | Address where the catalog reaches the person (max 255). Used as the contact in impact and drift alert recipients (falling back to the code), as the recipient of the ACCESS alert sent when an access request is routed on their behalf, and required for signed approval links. The migration fills it when the code is an e-mail address. |
| `organisation` | Team / department | string | 0..1 |  | maxLength=120 | Team or department of the person (max 120). Informational: shown on the form only. |
| `ebxProfile` | EBX user or role | string | 0..1 |  | maxLength=120; Dynamic enumeration: ProfileEnumeration | EBX profile acting for the person in workflows: U<login> for a user, R<role> for a role, or Badministrator (value list ProfileEnumeration; never blocks a save). Routing (People.profile): an existing user gets the task allocated (route EBX_USER, the governance profile may reallocate); a defined role with members gets it offered (EBX_ROLE); empty, a user or role gone from the directory, or an empty role count as no access and the task goes to the governance profile (ON_BEHALF). Also decides who may act for the person in the tag review. The migration fills it when an EBX user's login or e-mail matches the code. |
| `active` | Active? | boolean | 0..1 | `true` |  | false: the person left; People.profile then returns no profile, so tasks meant for them go to the governance profile (ON_BEHALF). Schema default true; the migration sets true. |
| `notes` | Notes | text | 0..1 |  | maxLength=2000 | Free-text notes (up to 2000 characters). The migration writes Created from the free-text responsibility "<code>" (lot 17 migration). Not read by module code (informational). |

### Table `GovernanceSettings` — Governance settings

*Schema description:* Who stands in for the people without EBX access, and how they are reached. One record, DEFAULT.

**Purpose.** Decides who stands in for people without ON EBX access and how those people are reached: the governance profile that receives and decides their tasks, whether they are notified, and whether access requests may instead wait for a signed approval link. Only the record DEFAULT is read.

**Life cycle.** Record DEFAULT created at startup by CatalogInstaller.seed when missing, with a freshly generated signing secret (skipped with -Debx.catalog.seedConfig=false). Edited by an administrator afterwards (perspective Governance). Read at each use by Stewardship.settings from AccessRouteBean, ExternalApprovals, ApprovalResource, TagReviewUserTask and TagReviews; without the record the same defaults apply in code (and TagReviewUserTask then uses its own fallbackProfile parameter). load_config.py deliberately does not export or load it because it holds the secret. No code updates or deletes it.

**Identification.** Primary key /code (string, max 40, default DEFAULT). Default label ${./code}. Record form CatalogForm.

**Default data.** One record DEFAULT seeded by the installer: fallbackProfile Badministrator, notifyExternal true, externalApprovalLinks false, linkValidityDays 7, publicBaseUrl http://localhost:8080, linkSecret = 32 random bytes (base64url), stored encrypted.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields only. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with ADMINISTER, deleted with ADMINISTER.

**Technical properties.** path `/root/GovernanceSettings`; primary key `/code`; record label `${./code}`; record form `CatalogForm`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `code` | Code | string | 1..1 | `DEFAULT` | maxLength=40 | Record key; schema default DEFAULT. The workflows read only the record DEFAULT; any other record is ignored. |
| `fallbackProfile` | Governance profile | string | 1..1 | `Badministrator` | maxLength=120; Dynamic enumeration: ProfileEnumeration | The governance profile (value list ProfileEnumeration: Badministrator, R<role>, U<login>), mandatory, schema and code default Badministrator; an unparsable value falls back to the built-in administrator. Receives the tag reviews and access requests whose responsible person has no usable EBX access or when nobody is responsible, may reallocate tasks allocated to a user, may decide on the approver's behalf through POST /approvals/requests/<id>/decision, and may use the tag review and its language-model panel for any asset. Decisions it takes record onBehalfOf. |
| `notifyExternal` | Notify people without EBX access? | boolean | 0..1 | `true` |  | true (schema default; an empty value is also treated as true): when an access request is routed ON_BEHALF (owner without EBX access), an alert of kind ACCESS, severity INFO, is sent to the owner's e-mail through the alert channel, asking them to answer the governance team. Nothing is sent when the person has no e-mail. In code it applies to access-request routing (AccessRouteBean), not to tag reviews. |
| `externalApprovalLinks` | Approval links for people without EBX access? | boolean | 0..1 | `false` |  | true: an access request whose owner has no EBX access, but has an e-mail, is routed EXTERNAL_LINK instead of ON_BEHALF: no work item, the request waits (ExternalApprovalWaitTask) for the owner to approve or refuse through a signed link sent by alert. Requires a non-empty linkSecret. Schema and code default false. The link is a bearer secret: enable only when the alert channel delivers privately (e-mail), never to a shared chat channel. |
| `linkValidityDays` | Link validity (days) | int | 0..1 | `7` |  | Lifetime of an approval link in days; schema and code default 7, clamped by code to 1..90. Encoded as the expiry inside the signed token. |
| `publicBaseUrl` | Public base URL | string | 0..1 | `http://localhost:8080` | maxLength=255 | Scheme, host and port recipients use to reach ON EBX; the link is <publicBaseUrl>/ebx-data-catalog/rest/v1/approvals/<token>. Schema and code default http://localhost:8080; trailing slashes are removed. |
| `linkSecret` | Link signing secret | string | 0..1 |  | maxLength=512; Password field, reversible encryption | HMAC-SHA256 key that signs approval-link tokens, stored with EBX reversible encryption (PasswordTypeEncryption; a clear-text value written by an import is used as is). Generated by the installer; empty disables approval links. Changing it invalidates every link already sent. |
| `assetApproval` | New assets wait for a steward | boolean | 0..1 | `false` |  | On: an asset found by a scan is marked waiting until a steward approves it. |

### Table `TrustSettings` — Trust settings

*Schema description:* Scoring weights, DQ profiling thresholds and SLA tolerances. One record, DEFAULT.

**Purpose.** Holds the switches and thresholds of data quality: tickets, alerts, the failed-rows folder and the volume and freshness watch. Only the record DEFAULT is read, at each use. The trust-score weights and thresholds it also carries are not read by any code: the trust score uses its built-in points (2.9).

**Life cycle.** Record DEFAULT created at startup by DQSeed.trustSettings when the table has none, with dqAutoTickets, dqAlerts and obsEnabled set to false; a deleted row comes back the same way, switched off (skipped with -Debx.catalog.seedConfig=false, like the rest of CatalogInstaller.seed). Edited by a catalog administrator (perspective Settings › Trust and data quality settings). Read by DQOperations (tickets, alerts, failed-rows file, notify threshold) and DQObservability (watch, history, band width). No code deletes it.

**Identification.** Primary key `/code` (string, max 40). Record label `${./code}`.

**Default data.** One record DEFAULT, all three switches off, every other field empty (the code then uses its own defaults: ticket due in 5 days, minimum history and band width of DQObservability).

**Form and rights.** Record form `CatalogForm`: the home tab with the fields only. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with ADMINISTER, deleted with ADMINISTER.

**Technical properties.** path `/root/TrustSettings`; primary key `/code`; record label `${./code}`; record form `CatalogForm`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `code` | Code | string | 1..1 | `DEFAULT` | maxLength=40 | The record DEFAULT holds the settings. The trust weights and thresholds below are not read yet: the trust score uses its built-in weights. |
| `documentationWeight` | Documentation weight (pts) | int | 0..1 | `30` |  | Points allocated to documentation (description, owner, column descriptions). Not read by any code of the module: the trust score uses its built-in points and the drift detection its system properties. |
| `freshnessWeight` | Freshness weight (pts) | int | 0..1 | `25` |  | Points allocated to scan and refresh cadence adherence. Not read by any code of the module: the trust score uses its built-in points and the drift detection its system properties. |
| `qualityWeight` | Quality weight (pts) | int | 0..1 | `30` |  | Points allocated to recent profiling and zero schema/data drift. Not read by any code of the module: the trust score uses its built-in points and the drift detection its system properties. |
| `governanceWeight` | Governance weight (pts) | int | 0..1 | `15` |  | Points allocated to domain, steward and sensitivity tagging. Not read by any code of the module: the trust score uses its built-in points and the drift detection its system properties. |
| `profileRecencyDays` | Profile recency (days) | int | 0..1 | `7` |  | Maximum days since last column profiling before quality penalty. Not read by any code of the module: the trust score uses its built-in points and the drift detection its system properties. |
| `freshnessSlaDays` | Freshness SLA (days) | int | 0..1 | `2` |  | Maximum days without scan/refresh before freshness penalty. Not read by any code of the module: the trust score uses its built-in points and the drift detection its system properties. |
| `nullRateDeltaThreshold` | Null rate drift delta | decimal | 0..1 | `0.05` |  | Absolute change in null rate to flag statistical drift (0-1, default 0.05 / 5%). Not read by any code of the module: the trust score uses its built-in points and the drift detection its system properties. |
| `rowDropRatioThreshold` | Row count drop ratio | decimal | 0..1 | `0.5` |  | Allowed row drop ratio before alerting (default 0.5 / 50%). Not read by any code of the module: the trust score uses its built-in points and the drift detection its system properties. |
| `highTrustThreshold` | High trust threshold (pts) | int | 0..1 | `75` |  | Minimum score for High Trust certification badge. Not read by any code of the module: the trust score uses its built-in points and the drift detection its system properties. |
| `moderateTrustThreshold` | Moderate trust threshold (pts) | int | 0..1 | `50` |  | Minimum score for Moderate Trust tier. Not read by any code of the module: the trust score uses its built-in points and the drift detection its system properties. |
| `dqAutoTickets` | Open a ticket when a rule turns bad | boolean | 0..1 | `false` |  | A rule falling below its acceptable threshold opens a remediation ticket for its owner (or the column, asset or domain steward). |
| `dqAlerts` | Raise data quality alerts | boolean | 0..1 | `false` |  | A rule falling below acceptable, and a change of score for its followers, raise an alert (sent to the chat channel when one is configured). Off by default. |
| `dqTicketDueDays` | Ticket due in (days) | int | 0..1 | `5` |  | Days between the opening of a ticket and its due date. Read by DQOperations and DQIssueTrigger; empty: 5. |
| `dqNotifyChange` | Notify followers of a change of (points) | decimal | 0..1 | `1` |  | Followers of a rule are told when its score moves by at least this many points between two runs. |
| `dqExceptionFolder` | Failed rows folder | string | 0..1 |  | maxLength=500 | Folder, under the root the administrator set with -Debx.catalog.dq.exceptionRoot, where every exact run writes the failing records of each rule (CSV, masked as on the rule page). Empty or outside that root: not written. |
| `obsEnabled` | Watch volume and freshness | boolean | 0..1 | `false` |  | The scheduled data quality task also measures the volume and freshness of every asset once a day and raises anomalies. Off by default. |
| `obsMinHistory` | History before alerting (points) | int | 0..1 | `5` |  | Number of row-count readings an asset needs before its volume is judged. |
| `obsSensitivity` | Default band width | decimal | 0..1 | `3` |  | Expected range = median ± this many median absolute deviations (at least 5% of the median). Answering "expected" on an alert widens the band of that asset. |

### Table `Favorite` — Favorites

*Schema description:* Sources, assets and data products each user pinned for quick access. Maintained by the star of the explorers; read-only here.

**Purpose.** The shortcuts each user pinned with the star of the marketplace and the explorers: a source, an asset or a data product. A favorite gives no access: the target is resolved with the reader's own rights.

**Life cycle.** Written only by Favorites.toggle (the star of the marketplace, the explorers and the My favorites page), with all privileges: one row is added, or removed when it exists; at most 200 favorites per user (Favorites.MAX_PER_USER). Favorites.pruneDangling, called when the My favorites page is drawn, deletes the reader's favorites whose target no longer exists. FavoriteAccessRule shows each user their own rows only.

**Identification.** Primary key `/userLogin` (string, max 120) + `/targetType` (string, max 40) + `/targetKey` (string, max 255). Record label `${./userLogin} - ${./targetType} - ${./targetKey}`.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields only. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with ADMINISTER, deleted with ADMINISTER. FavoriteAccessRule shows each user their own favorites; rows are written only by the star.

**Technical properties.** path `/root/Favorite`; primary key `/userLogin`, `/targetType`, `/targetKey`; record label `${./userLogin} - ${./targetType} - ${./targetKey}`; record form `CatalogForm`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `userLogin` | User | string | 1..1 |  | maxLength=120 | EBX login of the user the shortcut belongs to. Each user only sees their own favorites. |
| `targetType` | Kind | string | 1..1 |  | maxLength=40; Values: `SOURCE` (Source), `ASSET` (Asset), `DATA_PRODUCT` (Data product) | What the favorite points to: SOURCE, ASSET or DATA_PRODUCT. Written by Favorites.toggle. |
| `targetKey` | Target key | string | 1..1 |  | maxLength=255 | Primary key of the source, asset or data product. No foreign key: a favorite whose target is gone is ignored, then cleaned up. |
| `createdAt` | Added on | dateTime | 0..1 |  |  | When the star was set; the My favorites page lists favorites newest first. |

### Table `ProcessWorkflow` — Process workflows

*Schema description:* Which workflow runs each catalog process, for the whole catalog, a domain or a source. Each process has one shipped row, read-only: duplicate it to run another workflow for a domain, a source or the whole catalog.

**Purpose.** Chooses the workflow publication each catalog process launches — access request, access revocation, tag review, sampling, alert dispatch, output port publication — for the whole catalog, one domain, one source, or one domain on one source, so a customer can run their own process while the shipped models stay the default.

**Life cycle.** Each process has one shipped row (shipped = true): catalog-wide, active, created and refreshed at every start by `ProcessWorkflows.seed` (inside CatalogInstaller.seed, skipped with -Debx.catalog.seedConfig=false) with the system property of the process or the shipped model, when that publication is published; rows written by an earlier seed become the shipped rows. `ProcessWorkflowTrigger` refuses any change or deletion of a shipped row outside the seed (duplicate it instead: a copy is never shipped), rewrites `contractCheck` on every create and modify, and refuses an active row whose publication is missing, declares none of the identifying inputs, or duplicates the scope of another active row. Edited by an administrator (perspective Settings › Process workflows). Read at every launch by `ProcessWorkflows` (AccessRequestTrigger, AccessRevocationTask, TagReviews, AlertTrigger, OutputPorts.launchPublication). For the same scope a row of the administrator wins over the shipped row.

**Identification.** Primary key /id (auto-increment). Default label ${./process} → ${./publication}. Record form CatalogForm (sections Workflow, Scope, Contract with the catalog, Documentation). Trigger ProcessWorkflowTrigger.

**Default data.** Six shipped rows: ACCESS_REQUEST → CatalogAccessRequest, ACCESS_REVOKE → CatalogAccessRevoke, TAG_REVIEW → CatalogTagReview, SAMPLE → CatalogSample, ALERT_DISPATCH → CatalogAlertDispatch, PORT_PUBLISH → CatalogPortPublish (or the publication named by the system property of the process), no scope, active, each created only when its publication is published.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields only. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with ADMINISTER, deleted with ADMINISTER. Shipped rows are read only for everybody (ProcessWorkflowAccessRule, ProcessWorkflowTrigger).

**Technical properties.** path `/root/ProcessWorkflow`; primary key `/id`; record label `${./process} → ${./publication}`; record form `CatalogForm`; trigger `ProcessWorkflowTrigger`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `id` | Id | id (int) | 1..1 |  | autoIncrement | Technical key; a refused insert still consumes a value. Lowest id wins a tie between rows of equal precision. |
| `process` | Process | string | 1..1 |  | maxLength=40; Values: `ACCESS_REQUEST` (Access request), `ACCESS_REVOKE` (Access revocation), `TAG_REVIEW` (Tag suggestion review), `SAMPLE` (Sampling for classification), `ALERT_DISPATCH` (Alert dispatch), `PORT_PUBLISH` (Output port publication) | The catalog process the row chooses a workflow for: ACCESS_REQUEST, ACCESS_REVOKE, TAG_REVIEW, SAMPLE, ALERT_DISPATCH, PORT_PUBLISH. Mandatory. The inputs each process passes are listed in 3.8. |
| `domain` | Domain | string | 0..1 |  | Foreign key → /root/Domain | Empty: every domain. Set: only subjects whose domain is this one — the asset's domain; for an access request, the data product's domain when the asset has none; for an alert, the domain of its asset or of its column's asset. |
| `source` | Source | string | 0..1 |  | Foreign key → /root/Source | Empty: every source. Set: only subjects whose asset belongs to this source. Precision order: domain and source (3) > domain (2) > source (1) > none (0). |
| `publication` | Workflow publication | string | 1..1 |  | maxLength=120; Dynamic enumeration: WorkflowPublicationEnumeration | Name of the workflow publication launched (trimmed on save). The value list is the enabled publications of the instance, shown "<label> (<name>)"; a value that is no longer published is a non-blocking validation error. |
| `active` | Active? | boolean | 0..1 | `true` |  | false: ignored by the resolution and not refused on save whatever its publication, so a choice can be prepared before its workflow is published. An empty value counts as active. |
| `shipped` | Shipped with the catalog? | boolean | 0..1 | `false` |  | true: the default row of the process, created and refreshed by the catalog at each start (publication = the system property of the process, else the shipped model). Read-only: duplicate it to run another workflow; for the same scope a row of yours wins over it. Set by the catalog only. |
| `contractCheck` | Contract check | text | 0..1 |  | maxLength=4000 | Written by the trigger on every save: check date, publication label and availability, declared inputs, inputs passed but not declared (not received), then "Can run <process>" or the reason an active row is refused. Not re-computed when the workflow is republished later. |
| `notes` | Notes | text | 0..1 |  | maxLength=2000 | Free text; seeded rows say which publication and origin they were created from. |

### Table `GlossaryTerm` — Glossary terms

*Schema description:* Business glossary: one approved definition per term, with the synonyms search should understand and the tags the term carries to its columns.

**Purpose.** The business glossary: one agreed definition per business term, with the synonyms users search for. Columns point to a term, which makes assets and data products findable by business vocabulary in the marketplace.

**Life cycle.** Created and maintained by stewards in the UI, through the glossary pages (BusinessGlossary, GlossaryEdit) or over Data Services. At startup CatalogInstaller.seed creates the terms of the packaged file that are missing. When a Collibra connector exists, CollibraFlows.ensure (at startup) creates the inbound flow Catalog glossary: <connector>; a term-store source gets a glossary flow that writes the sourceTerm* fields. GlossaryTermTrigger proposes the term to matching columns (GlossaryMatching.sweep) when a term is created or its label, synonyms or tags change. DQEngine writes its data quality score. No module code deletes terms.

**Identification.** Primary key /code (string, max 60). Default label ${./label}. Record form CatalogForm (tab Columns).

**Default data.** 5 terms read from the section `GlossaryTerm` of the packaged file `catalog-config.json` and created by the installer when missing, status APPROVED, each carrying one tag: VAT_NUMBER (VAT number, tag VAT_NUMBER); GTIN (GTIN, tag GTIN); LEI (Legal Entity Identifier, tag LEI); REGISTRATION_NUMBER (Registration number, tag COMPANY_REGISTRATION); UDI_DI (UDI-DI, tag UDI). An existing term with the same code that carries no tag yet only gets the file's tags.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields, then the tabs Columns, Term suggestions, Data quality. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with STEWARD, rows created with STEWARD, deleted with STEWARD.

**Technical properties.** path `/root/GlossaryTerm`; primary key `/code`; record label `${./label}`; record form `CatalogForm`; trigger `GlossaryTermTrigger`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `sourceTermId` | Source term ID | string | 0..1 |  | maxLength=4000 | Identifier of the term in the source term store. Written by the glossary flow of a source (CatalogFlows.GLOSSARY_SOURCE_FIELDS: a term-store source); empty for a term created in the catalog. |
| `sourceTermSetId` | Source term set ID | string | 0..1 |  | maxLength=4000 | Identifier of the term set that holds it in the source. Written by the glossary flow of a source (CatalogFlows.GLOSSARY_SOURCE_FIELDS: a term-store source); empty for a term created in the catalog. |
| `sourceTermGroupId` | Source term group ID | string | 0..1 |  | maxLength=4000 | Identifier of the term group in the source. Written by the glossary flow of a source (CatalogFlows.GLOSSARY_SOURCE_FIELDS: a term-store source); empty for a term created in the catalog. |
| `sourceTermStoreId` | Source term store ID | string | 0..1 |  | maxLength=4000 | Identifier of the term store in the source. Written by the glossary flow of a source (CatalogFlows.GLOSSARY_SOURCE_FIELDS: a term-store source); empty for a term created in the catalog. |
| `sourceTermParentId` | Source parent term ID | string | 0..1 |  | maxLength=4000 | Identifier of the parent term in the source. Written by the glossary flow of a source (CatalogFlows.GLOSSARY_SOURCE_FIELDS: a term-store source); empty for a term created in the catalog. |
| `sourceTermSource` | Catalog source ID | string | 0..1 |  | maxLength=4000 | Identifier of the catalog Source the term was read from. Written by the glossary flow of a source (CatalogFlows.GLOSSARY_SOURCE_FIELDS: a term-store source); empty for a term created in the catalog. |
| `sourceTermObservedAt` | Source term observed at | dateTime | 0..1 |  |  | When the glossary flow last read the term in the source. Written by the glossary flow of a source (CatalogFlows.GLOSSARY_SOURCE_FIELDS: a term-store source); empty for a term created in the catalog. |
| `sourceTermDefinition` | Source term definition (JSON) | string | 0..1 |  | maxLength=100000 | The term as the source describes it (JSON). Written by the glossary flow of a source (CatalogFlows.GLOSSARY_SOURCE_FIELDS: a term-store source); empty for a term created in the catalog. |
| `code` | Code | string | 1..1 |  | maxLength=60 | Stable identifier of the term, mandatory, max 60 characters (e.g. CUSTOMER, NET_REVENUE); the value stored in Column.glossaryTerm and relatedTerms. The Collibra glossary flow uses the Collibra term id as code (written only when empty) and finds terms again by it. |
| `label` | Term | string | 1..1 |  | maxLength=120 | The term as business users say it, mandatory, max 120; record label. Included in the marketplace search text of every asset and data product whose columns point to the term, and shown in the asset's column list. Overwritten by the Collibra flow (term name, trimmed, 120 characters). |
| `definition` | Definition | text | 0..1 |  | maxLength=4000 | The approved definition (up to 4000 characters). Written by the steward, or by the Collibra flow (definition, else description when empty). Display only. |
| `synonyms` | Synonyms | string | 0..n |  | maxLength=120 | Other words users search for (repeatable, max 120 each), e.g. turnover for Net revenue. The marketplace appends them to the term label in the search text of the assets and data products linked through their columns. |
| `domain` | Domain | string | 0..1 |  | Foreign key → /root/Domain | Domain of the term (foreign key to Domain). Lists the term on the domain's Terms tab. The Collibra flow sets it only when empty, by matching the Collibra domain name to Domain.label. |
| `owner` | Term owner | string | 0..1 |  | Foreign key → /root/Person | Business owner of the definition (foreign key to Person). Not used in any routing; the startup migration turns a legacy free-text value into a Person. |
| `status` | Status | string | 0..1 | `DRAFT` | maxLength=40; Values: `DRAFT` (Draft), `APPROVED` (Approved), `DEPRECATED` (Deprecated) | Lifecycle of the definition; schema default DRAFT. Values: DRAFT (being written), APPROVED (the agreed definition), DEPRECATED (no longer to be used). The Collibra flow maps Accepted/Approved to APPROVED, Obsolete/Rejected to DEPRECATED and anything else to DRAFT. Not read by module code otherwise (the marketplace search does not filter on it). |
| `relatedTerms` | Related terms | string | 0..n |  | Foreign key → /root/GlossaryTerm | Other terms connected to this one (repeatable foreign key to GlossaryTerm). Not read by module code (informational, shown on the form). |
| `concept` | Ontology concept | string | 0..1 |  | maxLength=500 | IRI of the ontology concept this term means (skos:exactMatch), e.g. https://example.org/onebx/demo#Car. When the reference ontology is installed, search also finds this term through the concept's labels and its narrower concepts, and explain_term returns its ancestors, synonyms and relations. Plain text: the catalog installs without the ontology. |
| `tags` | Carried tags | string | 0..n |  | Foreign key → /root/Tag | Tags every column linked to this term gets (origin TERM): linking a column to "VAT number" classifies it. A column that carries one of these tags, or has it suggested, gets this term suggested when no other term carries the same tag. |
| `columns` | Columns | string | 0..0 |  | Association (inverse of /root/Column/glossaryTerm) | Read-only association listing the columns whose Column.glossaryTerm is this term (inverse of /root/Column/glossaryTerm). Computed by EBX, never stored. |
| `termSuggestions` | Suggested columns | string | 0..0 |  | Association (inverse of /root/TermSuggestion/term) | Read-only association listing the term suggestions that propose this term (inverse of /root/TermSuggestion/term). Computed by EBX, never stored. |
| `dqScore` | Data quality score (%) | decimal | 0..1 |  |  | Weighted average of the latest scores of the quality rules of this term (all the columns that carry it) (criticality weights: low 1, medium 2, high 3, critical 5). Empty: no rule has run. |
| `dqStatus` | Data quality status | string | 0..1 |  | maxLength=40; Values: `GOOD` (Good (meets target)), `ACCEPTABLE` (Acceptable (below target)), `BAD` (Bad (below acceptable)), `NOT_RUN` (Not run yet), `ERROR` (Could not run) | Worst status of its rules that matter: BAD if a high or critical rule is below its acceptable threshold. |
| `dqRuleCount` | Quality rules | int | 0..1 |  |  | Number of rules with a score that the roll-up counted. Written by DQEngine with the score; 0 when no rule has a score. |
| `dqDimensions` | Scores by dimension (JSON) | text | 0..1 |  | maxLength=4000 | {"COMPLETENESS": 98.5, ...}: written with the score. |
| `dqUpdatedAt` | Quality score updated at | dateTime | 0..1 |  |  | When DQEngine last wrote the score. Each write also writes the score of the day in DQScoreSnapshot. |
| `termType` | Type | string | 0..1 | `BUSINESS_TERM` | maxLength=40; Values: `BUSINESS_TERM` (Business term), `METRIC` (Metric), `KPI` (Key performance indicator) | Kind of term: BUSINESS_TERM (default), METRIC or KPI. Entered by hand; no code of the module reads it. |
| `criticalDataElement` | Critical data element | boolean | 0..1 | `false` |  | Data the business cannot run without: its columns get stricter quality and review. |
| `formula` | Formula (metrics) | text | 0..1 |  | maxLength=4000 | How a metric is computed, in words or as an expression. Entered by hand; no code of the module reads it. |
| `unit` | Unit (metrics) | string | 0..1 |  | maxLength=80 | Unit of a metric (for example EUR or %). Entered by hand; no code of the module reads it. |

### Table `Source` — Sources

*Schema description:* A system the catalog inventories: a warehouse, a database, an application, a BI tool. Creating one creates its ebx-connectors scan and profile flows.

**Purpose.** A system the catalog inventories: a database or warehouse, an application, an ON EBX instance, a Kafka cluster, a BI tool. It names the ebx-connectors connector that reads it, the scope to scan, its OpenLineage namespace and the SQL used to grant and revoke access; every asset belongs to exactly one source.

**Life cycle.** Created by administrators (UI or Data Services, e.g. tools/demo/seed_source.py). Creating a source fires SourceTrigger, which calls CatalogFlows.ensure to create in the Connectors dataset the flows the connector offers: Catalog scan: <id> (+ Catalog scan columns), Catalog profile, Catalog sample, Catalog usage / lineage / jobs for platform types, and access grant/revoke flows when grantSql is set. Changing connector, schemaFilter, grantSql or revokeSql re-runs it (adds missing flows, re-aligns the schemas input, deactivates flows whose operation is no longer offered); at every startup CatalogFlows.ensureAll does the same for active sources. OpenLineageImporter creates a source OL_<NAMESPACE> for an unknown namespace. With -Debx.catalog.seedDemo=true the installer creates the demo source DEMO_H2 (and connector CatalogDemoH2). Since 1.6.0 a source can also be created with the source wizard (SourceWizard, 3.15), from a connection, without one, or from an OpenLineage file. No module code deletes a source or its flows.

**Identification.** Primary key /id (string, max 40). Default label ${./label} (${./id}). Record form CatalogForm. Trigger SourceTrigger.

**Default data.** None by default. Only with -Debx.catalog.seedDemo=true: DEMO_H2 (label Demo warehouse (H2), platform H2, environment DEV, connector CatalogDemoH2, schemaFilter SALES,FINANCE,HR,PRODUCT,MARKETING,REFERENCE, lineageNamespace h2://localhost:9092/catalogdemo, grantSql GRANT SELECT ON ${asset} TO ${user}, revokeSql REVOKE SELECT ON ${asset} FROM ${user}, lastScanStatus NEVER, active). The same source is created without restart by tools/demo/seed_source.py; not part of catalog-config.json.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields, then the tabs Assets, Model, Flows. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with ADMINISTER, deleted with ADMINISTER.

**Technical properties.** path `/root/Source`; primary key `/id`; record label `${./label} (${./id})`; record form `CatalogForm`; trigger `SourceTrigger`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `id` | Identifier | string | 1..1 |  | maxLength=40 | Identifier of the source, mandatory, max 40 characters (e.g. DWH_PROD, CRM_SALESFORCE); stored in Asset.source and part of every Asset.assetKey (<id>:<qualifiedName>). The generated Connectors flows are found by label (Catalog scan: <id>, Catalog profile: <id>...), so changing the id of an existing source orphans its flows. Sources created from OpenLineage get OL_ followed by the upper-cased namespace. |
| `label` | Label | string | 1..1 |  | maxLength=120 | Display name of the source, mandatory, max 120. Shown in the asset explorer, marketplace cards and asset form, and part of the search text. OpenLineage-created sources use the namespace as label. |
| `description` | Description | text | 0..1 |  | maxLength=2000 | Free-text description (up to 2000). Written by the administrator; OpenLineageImporter writes a note asking to set the connector and scan. Display only. |
| `platform` | Platform | string | 1..1 | `OTHER` | maxLength=40; Values: `SNOWFLAKE` (Snowflake), `DATABRICKS` (Databricks), `BIGQUERY` (Google BigQuery), `POSTGRESQL` (PostgreSQL), `ORACLE` (Oracle), `SQLSERVER` (SQL Server), `MYSQL` (MySQL), `H2` (H2), `SAP` (SAP), `SALESFORCE` (Salesforce), `EBX` (EBX), `KAFKA` (Kafka), `FILES` (Files (S3, SFTP, blob)), `BI` (BI tool (Power BI, Tableau)), `PURVIEW` (Microsoft Purview), `OTHER` (Other) | Technology of the source, mandatory, schema default OTHER. Values: SNOWFLAKE, DATABRICKS, BIGQUERY (Google BigQuery), POSTGRESQL, ORACLE, SQLSERVER (SQL Server), MYSQL, H2, SAP, SALESFORCE, EBX (ON EBX), KAFKA, FILES (S3, SFTP, blob), BI (Power BI, Tableau), OTHER. Descriptive: which flows are created depends on the connector's type and operations, not on this field. OpenLineageImporter guesses it from the namespace scheme. |
| `environment` | Environment | string | 0..1 | `PROD` | maxLength=40; Values: `PROD` (Production), `PREPROD` (Pre-production), `TEST` (Test), `DEV` (Development) | Environment of the system; schema default PROD. Values: PROD (production), PREPROD (pre-production), TEST, DEV (development). Display only (form chips, explorer); OpenLineage-created sources get PROD, the demo source DEV. |
| `connector` | Connector | string | 0..1 |  | maxLength=40 | Id of the Connector row in the ebx-connectors Connectors dataset that scans this source (free text: the modules share no foreign key). Required for any flow: empty, a missing connector or a missing Connectors module means no flow is created, which is logged but never blocks the save. The flows created depend on the operations the connector offers (catalog, profile, sample, usage, lineage, refreshes, execute). Watched by SourceTrigger. |
| `lineageNamespace` | Lineage namespace | string | 0..1 |  | maxLength=500 | OpenLineage dataset namespace of the source (e.g. postgres://dwh:5432/analytics). OpenLineageImporter resolves an event dataset to an asset of the source whose namespace equals the event's (then by qualified name); an unknown namespace makes a new source OL_... with this field set. For a Kafka source, set it to the cluster namespace so topics published by Connectors resolve to the scanned assets. |
| `schemaFilter` | Schema filter | string | 0..1 |  | maxLength=255 | Comma-separated scope of the scan, profile, sample, usage, lineage and jobs flows (their schemas input); empty = everything the connector account sees. Its meaning follows the connector: database schemas, EBX dataspace keys (or dataspace/dataset), Power BI workspaces, Kafka topics or patterns. Watched by SourceTrigger: a change is copied to the existing flows. |
| `owner` | Source owner | string | 0..1 |  | Foreign key → /root/Person | Team or person operating the platform (foreign key to Person). Not used in routing (access approval uses asset, product and domain owners); the startup migration turns a legacy free-text value into a Person. |
| `grantSql` | Grant statement | string | 0..1 |  | maxLength=1000 | SQL statement run through the connector's execute operation when an access request is approved; ${asset} becomes the asset's qualified name and ${user} the request's database account. When filled and the connector offers execute, an OUTBOUND flow Catalog access grant: <id> is created on AccessRequest. Empty: no automatic grant. Watched by SourceTrigger, but the SQL input of an already existing flow is not updated when the statement changes (flows are idempotent by label). |
| `revokeSql` | Revoke statement | string | 0..1 |  | maxLength=1000 | SQL statement run when an access expires or is revoked, same placeholders. Creates the flow Catalog access revoke: <id> only when grantSql is also set and the connector offers execute. Same rule: an existing flow keeps the statement it was created with. |
| `lastScanAt` | Last scan | dateTime | 0..1 |  |  | Date and time of the last scan. Not written by this module: SourceTrigger expects ebx-connectors to write it, with lastScanStatus, once a whole scan run is over, and a change of it starts ColumnPresence.sweep (2.14). Shown on the form and used for the recent sort of the source explorer. |
| `lastScanStatus` | Last scan status | string | 0..1 | `NEVER` | maxLength=40; Values: `NEVER` (Never scanned), `OK` (OK), `PARTIAL` (Partial), `ERROR` (Error) | Outcome of the last scan; schema default NEVER. Values: NEVER (never scanned), OK, PARTIAL, ERROR. The installer and OpenLineageImporter set NEVER on creation; this module does not write it after a scan (SourceTrigger expects ebx-connectors to). Only OK lets ColumnPresence mark columns gone. Shown as a chip and filter in the source explorer. |
| `lastScanMessage` | Last scan message | string | 0..1 |  | maxLength=1000 | Message of the last scan (max 1000). Not written by module code (manual or demo script); shown on the form. |
| `dbtManifestUrl` | dbt manifest URL (optional) | string | 0..1 |  | maxLength=2000 | URL of a dbt manifest for the source. No code of the module reads or writes it. |
| `dbtManifestFetchedAt` | dbt manifest last fetched | dateTime | 0..1 |  |  | When the dbt manifest was last read. No code of the module reads or writes it. |
| `active` | Active? | boolean | 0..1 | `true` |  | Whether the source is maintained; schema default true. At startup CatalogFlows.ensureAll skips sources set to false (no flow creation or alignment); SourceTrigger still acts on a change. It does not deactivate existing flows or hide the assets. |
| `assets` | Assets | string | 0..0 |  | Association (inverse of /root/Asset/source) | Read-only association listing the assets of this source (inverse of /root/Asset/source). Computed by EBX, never stored. |

### Table `Asset` — Assets

*Schema description:* Everything the catalog can describe: tables, views, topics, files, dashboards, reports.

**Purpose.** Anything the catalog describes at object level: a table, view, topic, file, semantic model, report or dashboard of a source. It carries the technical identity found by scans, the business documentation and responsibilities entered by people, freshness and usage figures, the classification rolled up from its columns and a trust score.

**Life cycle.** Created and refreshed by the Connectors scan flow Catalog scan: <source> (INBOUND catalog operation, found again by assetKey, createIfMissing), and by OpenLineageImporter for datasets named in events that match no asset (then touched with lastSeen). The usage flow updates only queryCount30d (never creates). Freshness (OpenLineage COMPLETE events, JobTrigger on Power BI refreshes) moves lastRefreshedAt forward; Tagging.apply/unapply adjusts sensitivity; TagReviews writes the open review fields. Documentation, domain, people, frequency, SLA and asset tags are entered by users or scripts. Collibra publish flows read assets outbound. No module code deletes assets or marks them DELETED: an object that vanished simply stops getting lastSeen updates; CatalogCuration.decideApproval marks an asset DEPRECATED when its onboarding is rejected. Since September: the stored trust score is written by TrustScoreStore (2.9); the data quality roll-up (dq*) by DQEngine; the volume and freshness watch (obs*) by DQObservability; the gate verdict by PipelineGate and the gate mode by stewards or automation rules; certification and onboarding approval by CatalogCuration (with GovernanceSettings.assetApproval on, AssetAuditTrigger puts a new asset in PENDING); the last-load fields by OpenLineageImporter; customAttributes and governanceHistory by BulkGovernance; the source-owned metadata (source*, origin*) and readRecipe, scanOrigin, scanState by the scan flow. AssetAuditTrigger logs the changes of thirteen fields in AssetAuditLog.

**Identification.** Primary key /assetKey (string, max 560) = <source id>:<qualifiedName> (audit D-07; no integer id). Default label ${./qualifiedName}. Record form CatalogForm.

**Default data.** None seeded by the installer or the config kit. Assets appear when a source is scanned or OpenLineage events arrive; the demo kit produces them by scanning DEMO_H2 and via seed_ebx.py.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields, then the tabs Columns, Lineage, Data preview, Governance policies, End-to-end lineage, Access requests, Alerts, Data quality, Gate checks, Pushes. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with STEWARD, rows created with ADMINISTER, deleted with ADMINISTER. Below ADMINISTER, a STEWARD writes only `businessName`, `description`, `sensitivity`, `tags`, `scanState`, `scanConfirmedBy`, `scanConfirmedAt`, `gateMode`, `gateMinScore`. Deletion is refused by the table's trigger below ADMINISTER.

**Technical properties.** path `/root/Asset`; primary key `/assetKey`; record label `${./qualifiedName}`; record form `CatalogForm`; trigger `AssetAuditTrigger`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `sourceExtendedProperties` | source Extended Properties | string | 0..1 |  | maxLength=100000 | Extra properties of the object as the source returns them (JSON). Written by the scan flow of the source (CatalogFlows.SCAN_SOURCE_FIELDS) from the connector's catalog document; empty when the connector does not provide it. |
| `sourceExtendedPropertiesStatus` | source Extended Properties Status | string | 0..1 |  | maxLength=100 | Whether the extra properties could be read (status of the retrieval). Written by the scan flow of the source (CatalogFlows.SCAN_SOURCE_FIELDS) from the connector's catalog document; empty when the connector does not provide it. |
| `sourceUsage` | source Usage | string | 0..1 |  | maxLength=100000 | Usage figures of the object as the source returns them (JSON). Written by the scan flow of the source (CatalogFlows.SCAN_SOURCE_FIELDS) from the connector's catalog document; empty when the connector does not provide it. |
| `sourceUsageStatus` | source Usage Status | string | 0..1 |  | maxLength=100 | Whether the usage figures could be read (status of the retrieval). Written by the scan flow of the source (CatalogFlows.SCAN_SOURCE_FIELDS) from the connector's catalog document; empty when the connector does not provide it. |
| `originProvider` | Source provider | string | 0..1 |  | maxLength=4000 | The service the object lives in (for example a document library). Written by the scan flow of the source (CatalogFlows.SCAN_SOURCE_FIELDS) from the connector's catalog document; empty when the connector does not provide it. |
| `originTenantId` | Source tenant ID | string | 0..1 |  | maxLength=4000 | Tenant of that service. Written by the scan flow of the source (CatalogFlows.SCAN_SOURCE_FIELDS) from the connector's catalog document; empty when the connector does not provide it. |
| `originContainerId` | Source drive ID | string | 0..1 |  | maxLength=4000 | Identifier of the drive that holds the file. Written by the scan flow of the source (CatalogFlows.SCAN_SOURCE_FIELDS) from the connector's catalog document; empty when the connector does not provide it. |
| `originContainerName` | Source drive name | string | 0..1 |  | maxLength=4000 | Name of that drive. Written by the scan flow of the source (CatalogFlows.SCAN_SOURCE_FIELDS) from the connector's catalog document; empty when the connector does not provide it. |
| `originItemId` | Source file ID | string | 0..1 |  | maxLength=4000 | Identifier of the file in the source. Written by the scan flow of the source (CatalogFlows.SCAN_SOURCE_FIELDS) from the connector's catalog document; empty when the connector does not provide it. |
| `originSiteId` | SharePoint site ID | string | 0..1 |  | maxLength=4000 | Identifier of the SharePoint site. Written by the scan flow of the source (CatalogFlows.SCAN_SOURCE_FIELDS) from the connector's catalog document; empty when the connector does not provide it. |
| `originSiteName` | SharePoint site name | string | 0..1 |  | maxLength=4000 | Name of the SharePoint site. Written by the scan flow of the source (CatalogFlows.SCAN_SOURCE_FIELDS) from the connector's catalog document; empty when the connector does not provide it. |
| `originSiteUrl` | SharePoint site URL | string | 0..1 |  | maxLength=4000 | URL of the SharePoint site. Written by the scan flow of the source (CatalogFlows.SCAN_SOURCE_FIELDS) from the connector's catalog document; empty when the connector does not provide it. |
| `originPath` | Source path / parent IDs | string | 0..1 |  | maxLength=4000 | Path of the file, or the identifiers of its parents. Written by the scan flow of the source (CatalogFlows.SCAN_SOURCE_FIELDS) from the connector's catalog document; empty when the connector does not provide it. |
| `originListId` | Source library ID | string | 0..1 |  | maxLength=4000 | Identifier of the document library. Written by the scan flow of the source (CatalogFlows.SCAN_SOURCE_FIELDS) from the connector's catalog document; empty when the connector does not provide it. |
| `originContentTypeId` | Source content type ID | string | 0..1 |  | maxLength=4000 | Identifier of the content type of the file. Written by the scan flow of the source (CatalogFlows.SCAN_SOURCE_FIELDS) from the connector's catalog document; empty when the connector does not provide it. |
| `originContentTypeName` | Source content type name | string | 0..1 |  | maxLength=4000 | Name of that content type. Written by the scan flow of the source (CatalogFlows.SCAN_SOURCE_FIELDS) from the connector's catalog document; empty when the connector does not provide it. |
| `sourceRetention` | File retention (source) | string | 0..1 |  | maxLength=4000 | Retention label the source gives the file. Written by the scan flow of the source (CatalogFlows.SCAN_SOURCE_FIELDS) from the connector's catalog document; empty when the connector does not provide it. |
| `sourceRetentionStatus` | Retention retrieval status | string | 0..1 |  | maxLength=4000 | Whether the retention label could be read. Written by the scan flow of the source (CatalogFlows.SCAN_SOURCE_FIELDS) from the connector's catalog document; empty when the connector does not provide it. |
| `sourceRetentionDetails` | Retention source details (JSON) | string | 0..1 |  | maxLength=100000 | Details of the retention label (JSON). Written by the scan flow of the source (CatalogFlows.SCAN_SOURCE_FIELDS) from the connector's catalog document; empty when the connector does not provide it. |
| `sourceSensitivity` | File sensitivity (source) | string | 0..1 |  | maxLength=4000 | Sensitivity label the source gives the file. Written by the scan flow of the source (CatalogFlows.SCAN_SOURCE_FIELDS) from the connector's catalog document; empty when the connector does not provide it. |
| `sourceSensitivityStatus` | Sensitivity retrieval status | string | 0..1 |  | maxLength=4000 | Whether the sensitivity label could be read. Written by the scan flow of the source (CatalogFlows.SCAN_SOURCE_FIELDS) from the connector's catalog document; empty when the connector does not provide it. |
| `sourceSensitivityDetails` | Sensitivity source details (JSON) | string | 0..1 |  | maxLength=100000 | Details of the sensitivity label (JSON). Written by the scan flow of the source (CatalogFlows.SCAN_SOURCE_FIELDS) from the connector's catalog document; empty when the connector does not provide it. |
| `sourceMetadataObservedAt` | Metadata observed at | dateTime | 0..1 |  |  | When the scan last read these source metadata. Written by the scan flow of the source (CatalogFlows.SCAN_SOURCE_FIELDS) from the connector's catalog document; empty when the connector does not provide it. |
| `sourceMetadataStatus` | Source metadata status | string | 0..1 |  | maxLength=4000 | Overall status of the reading of the source metadata. Written by the scan flow of the source (CatalogFlows.SCAN_SOURCE_FIELDS) from the connector's catalog document; empty when the connector does not provide it. |
| `sourceMetadataStructure` | Source metadata structure (JSON) | string | 0..1 |  | maxLength=100000 | Structure of the object as the source describes it (JSON). Written by the scan flow of the source (CatalogFlows.SCAN_SOURCE_FIELDS) from the connector's catalog document; empty when the connector does not provide it. |
| `lastLoadAt` | Last successful load | dateTime | 0..1 |  |  | End of the last successful run (COMPLETE event) that wrote the asset. Written by OpenLineageImporter from the run events of jobs that write the asset; shown read only in the Operational metadata section. |
| `lastLoadRowsWritten` | Rows written by last successful load | decimal | 0..1 |  |  | Rows written by that run, from the output statistics of the event (emptied when the event gives none). rowCount is also set from the event, only when a total can be found. Written by OpenLineageImporter from the run events of jobs that write the asset; shown read only in the Operational metadata section. |
| `lastLoadEventAt` | Latest load event | dateTime | 0..1 |  |  | Time of the latest run event that names the asset as an output, whatever its state. Written by OpenLineageImporter from the run events of jobs that write the asset; shown read only in the Operational metadata section. |
| `lastLoadStatus` | Latest load state | string | 0..1 |  | maxLength=4000 | State of that latest run event (for example COMPLETE or FAIL). Written by OpenLineageImporter from the run events of jobs that write the asset; shown read only in the Operational metadata section. |
| `lastLoadRun` | Latest load run | string | 0..1 |  | maxLength=4000 | OpenLineage run id (run.runId) of that latest event. Written by OpenLineageImporter from the run events of jobs that write the asset; shown read only in the Operational metadata section. |
| `customAttributes` | Custom attributes (JSON) | string | 0..1 |  | maxLength=100000 | JSON object of typed custom attributes (at most 100 plain values), each allowed by an active CustomAttributeDefinition for assets. Checked by CustomAttributeValueTrigger, which asks the catalog right ADMINISTER; written by hand or by BulkGovernance. |
| `governanceHistory` | Governance change history (JSON) | string | 0..1 |  | maxLength=100000 | JSON log of the changes BulkGovernance made to the custom attributes of the record (who, when, what). Written by BulkGovernance only. |
| `source` | Source | string | 1..1 |  | Foreign key → /root/Source | The source the object belongs to (foreign key to Source), mandatory. Written by the scan flow only when empty, or by OpenLineageImporter. Used to find the source's grant flow for access requests and its sample flow for re-sampling from the tag review. |
| `kind` | Kind | string | 1..1 | `TABLE` | maxLength=40; Values: `TABLE` (Table), `VIEW` (View), `MATERIALIZED_VIEW` (Materialized view), `TOPIC` (Topic / stream), `FILE` (File / dataset), `DASHBOARD` (Dashboard), `REPORT` (Report), `MODEL` (Model (dbt, ML)), `SEMANTIC_MODEL` (Semantic model (Power BI, cube)), `DATAFLOW` (Dataflow), `API` (API), `OTHER` (Other) | Type of object, mandatory, schema default TABLE. Values: TABLE, VIEW, MATERIALIZED_VIEW, TOPIC (topic / stream), FILE (file / dataset), DASHBOARD, REPORT, MODEL (dbt, ML), SEMANTIC_MODEL (Power BI, cube), DATAFLOW, API, OTHER. Overwritten by every scan; OpenLineageImporter guesses DASHBOARD for BI namespaces, TOPIC for Kafka, FILE for object stores, else TABLE. Shown as a badge; TOPIC adds a note in the sampled-values banner; mapped to Collibra asset types on publish. |
| `schemaName` | Schema | string | 0..1 |  | maxLength=255 | Database schema, dataset, workspace or folder containing the object (max 255). Written by every scan (empty becomes null) and by OpenLineageImporter from the part of the event dataset name before its last dot. Included in the explorer search text. |
| `physicalName` | Physical name | string | 1..1 |  | maxLength=255 | Name of the object in its source, without schema, mandatory, max 255. Overwritten by every scan; set by OpenLineageImporter on creation. |
| `qualifiedName` | Qualified name | string | 1..1 |  | maxLength=500 | schema.name as the source spells it, mandatory, max 500; record label. Overwritten by every scan. It identifies the object across the module: OpenLineageImporter matches event dataset names against it (exact, upper, lower case, within the namespace's source), ${asset} of grant/revoke SQL resolves to it, the Re-profile and Re-sample actions pass tables=<qualifiedName>, and alerts name columns by it. |
| `assetKey` | Asset key | string | 1..1 |  | maxLength=560 | Primary key <source id>:<qualifiedName> (max 560), what every foreign key to the asset holds (Column.asset, Job.asset, LineageEdge from/toAsset, ProfileSnapshot.asset, ColumnSample.asset, DataProduct.assets, AccessRequest.asset, Alert.asset). Key predicate of the scan and usage flows; the profile, sample, lineage and jobs flows resolve it with lookup(/root/Asset,./assetKey,./assetKey); prefix of Column.columnKey. Written by the scan only when empty, by OpenLineageImporter on creation, and before creation by KeyDefaults (from source and qualifiedName) when a form or REST client leaves it empty. |
| `businessName` | Business name | string | 0..1 |  | maxLength=255 | Business-friendly name entered by a user (max 255). Replaces the qualified name as display name in the marketplace and explorer, is part of their search text, is sent to the language model, and is published to Collibra as displayName. |
| `description` | Description | text | 0..1 |  | maxLength=4000 | Description of the object (up to 4000). The scan writes the source comment only when empty; OpenLineageImporter writes Discovered from OpenLineage events; not scanned yet. on assets it creates (which a later scan then keeps, since it only fills empty descriptions); users edit it. Worth 10 trust-score points when filled; sent to the language model (500 characters) and shown in the marketplace. |
| `domain` | Domain | string | 0..1 |  | Foreign key → /root/Domain | Business domain (foreign key to Domain). Written by users or scripts. Worth 5 trust-score points; groups the asset in the marketplace; supplies the domain steward and owner as fallbacks for tag reviews and the domain owner for access approvals. |
| `concept` | Ontology concept | string | 0..1 |  | maxLength=500 | IRI of the ontology class whose instances this table holds (one row per Car, per Supplier...), e.g. https://example.org/onebx/demo#Car. Search on a broader concept (Vehicle) then finds this table. Plain text: the catalog installs without the ontology. |
| `owner` | Data owner | string | 0..1 |  | Foreign key → /root/Person | Data owner accountable for the data (foreign key to Person). Worth 10 trust-score points. First approver of access requests on the asset, second in the tag-review chain (after the steward), and a recipient of impact and drift alerts on the asset. Written by users; migrated from free text at startup. |
| `steward` | Data steward | string | 0..1 |  | Foreign key → /root/Person | Data steward maintaining documentation and tags (foreign key to Person). Worth 5 trust-score points; first in the tag-review chain (Stewardship.forTagReview); recipient of impact alerts. |
| `technicalExpert` | Technical expert | string | 0..1 |  | Foreign key → /root/Person | Person to ask about the pipeline (foreign key to Person). Only a recipient of type-change and drift impact alerts (Lineage.recipients) and listed on the person's Expert assets tab; not used in routing or scoring. |
| `refreshFrequency` | Refresh frequency | string | 0..1 | `UNKNOWN` | maxLength=40; Values: `REALTIME` (Real time), `HOURLY` (Hourly), `DAILY` (Daily), `WEEKLY` (Weekly), `MONTHLY` (Monthly), `ON_DEMAND` (On demand), `UNKNOWN` (Unknown) | Declared reload rhythm; schema default UNKNOWN. Values: REALTIME (real time), HOURLY, DAILY, WEEKLY, MONTHLY, ON_DEMAND, UNKNOWN. Trust score: lastRefreshedAt within twice the period earns 10 points (REALTIME and HOURLY 1 hour, DAILY 1 day, WEEKLY 7 days, MONTHLY 31 days); ON_DEMAND, UNKNOWN or empty have no period, and then recent evidence (seen by a scan or refreshed within 2 days) earns 5. Shown with the SLA in the marketplace. |
| `slaDescription` | SLA | string | 0..1 |  | maxLength=500 | Free-text service level (max 500), e.g. available by 07:00 every working day. Shown next to the refresh frequency in the marketplace; not computed. |
| `lastRefreshedAt` | Last refreshed at source | dateTime | 0..1 |  |  | End of the last successful run that reloaded the data. Written by Freshness: an OpenLineage COMPLETE event naming the asset as an output, or a Job whose last run turns COMPLETE (the job's asset and the targets of its active lineage edges). Only moves forward, and propagates to DataProduct.lastRefreshedAt of products containing the asset. A scan never changes it; users may type it for sources that report no runs. Drives the freshness part of the trust score. |
| `rowCount` | Row count | decimal | 0..1 |  |  | Number of rows reported by the source at the last scan (decimal). Written by every scan when the connector provides it (e.g. JDBC ROW_COUNT). Display only (form technical section). |
| `queryCount30d` | Queries (30 days) | decimal | 0..1 |  |  | Reads over the last 30 days from the platform's query history. Written only by the usage flow Catalog usage: <source> (Snowflake, Databricks, Power BI connectors), which never creates assets. Drives the popularity sort of the asset explorer and is shown in the marketplace. |
| `trustScore` | Trust score (0-100) | int | 0..1 |  | Computed (function TrustScoreFunction) | Trust score 0-100 (osd:function TrustScoreFunction). Since audit D2-03 the function returns the stored figure (trustScoreStored); it is empty until the first computation. TrustScoreStore computes it when a column of the asset changes (ColumnTrigger), when a scored field of the asset changes (asset trigger), and in the scheduled task TrustScoreRefreshTask (rows with no score, and scores older than maxAgeHours, default 24). Points: documentation 30 (description 10, owner 10, at least half the columns with a description or business name 10), freshness 25 (lastSeen within 2 days 15; lastRefreshedAt within twice the declared frequency 10, or 5 when no frequency or no refresh is known but the asset was seen or refreshed within 2 days), quality 30 (a column profiled within 7 days 10, no column in drift 15, status ACTIVE 5), governance 15 (domain 5, steward 5, asset sensitivity set or at least one column with a sensitivity or tag 5). Sorts the marketplace; averaged into DataProduct.trustScore. |
| `trustScoreStored` | Trust score (stored) | int | 0..1 |  |  | The trust score as the module last computed it (audit D2-03): written when a column of the table changes and by the refresh pass, read by the trust score field and by every list, so that no read of an asset scans its columns. Empty until the first computation. |
| `trustScoreAt` | Trust score computed at | dateTime | 0..1 |  |  | When the stored trust score was computed; the refresh pass recomputes the scores older than a day (the score compares dates with the clock). |
| `sensitivity` | Sensitivity | string | 0..1 |  | maxLength=40; Values: `PUBLIC` (Public), `INTERNAL` (Internal), `CONFIDENTIAL` (Confidential), `RESTRICTED` (Restricted) | Highest sensitivity among the columns. Values: PUBLIC, INTERNAL, CONFIDENTIAL, RESTRICTED. Raised by Tagging.apply to the highest of its columns when a tag is applied, lowered by Tagging.unapply only when the removed value came from that column; not recomputed otherwise, and editable by hand. A value earns the 5 classification points of the trust score; shown as a chip and filter. |
| `tags` | Tags | string | 0..n |  | Foreign key → /root/Tag | Tags put directly on the asset (repeatable foreign key to Tag), e.g. GOLDEN_SOURCE, CERTIFIED, DEPRECATED. No module code writes it (manual or scripts); shown as chips and in the search text of the marketplace and explorer and on the tag's Tagged assets tab. It does not count in the trust score (column tags do). |
| `status` | Status | string | 0..1 | `ACTIVE` | maxLength=40; Values: `ACTIVE` (Active), `DEPRECATED` (Deprecated), `DELETED` (Deleted at source) | Lifecycle state; schema default ACTIVE. Values: ACTIVE, DEPRECATED (do not build new usages), DELETED (deleted at source). Every scan run writes ACTIVE (constant rule), OpenLineageImporter creates assets ACTIVE; CatalogCuration.decideApproval sets DEPRECATED when an onboarding is rejected; otherwise DEPRECATED and DELETED are set by users and are reset to ACTIVE if a later scan still finds the object. Only ACTIVE earns the 5 status points of the trust score; non-ACTIVE shows a chip in the explorer; mapped to Collibra statuses on publish. |
| `url` | URL | string | 0..1 |  | maxLength=1000 | Link to the object in its own tool (max 1000). Written by every scan when the connector provides it (EBX connector: instance URL + table path; Kafka: kafka://bootstrap/topic; Power BI: report URL). The form shows an Open in tool button when it starts with http:// or https://; published to Collibra as an attribute. |
| `tagReviewInstance` | Open tag review | string | 0..1 |  | maxLength=80 | Process instance key of the running CatalogTagReview workflow for the asset's pending suggestions (max 80). Set by TagReviews.ensureReview when the first PENDING suggestion opens a review, emptied when the review ends (Done with nothing left, or Later); while filled no second review is launched for the asset. |
| `tagReviewOpenedAt` | Tag review opened at | dateTime | 0..1 |  |  | Date and time the current tag review was opened; set and emptied together with tagReviewInstance by TagReviews. Shown in the TagReview service. |
| `watchers` | Watchers | string | 0..n |  | Foreign key → /root/Person | People who follow the asset. DQOperations adds them to the people told when a rule of the asset turns bad, changes or recovers, and DQObservability to the recipients of its anomaly alerts. A change of the field is logged by AssetAuditTrigger. |
| `readRecipe` | Read recipe | text | 0..1 |  | maxLength=8000 | JSON: {"connector","operation","inputs":{...},"itemsPath"}. How a Connectors inbound feed reads every row of this asset. Written by an official catalog scan, or by a confirmed deduced scan; empty when the catalog does not know how to read this asset. |
| `scanOrigin` | Scan origin | string | 0..1 |  | maxLength=40; Values: `OFFICIAL` (Official (a catalog operation of the connector)), `DEDUCED` (Deduced (no catalog operation; proposed by the language model)) | Empty on a row scanned before this field existed: treated as OFFICIAL. |
| `scanState` | Scan state | string | 0..1 |  | maxLength=40; Values: `CONFIRMED` (Confirmed), `TO_CONFIRM` (To confirm), `LEFT_OUT` (Left out) | An OFFICIAL asset is always CONFIRMED. A DEDUCED asset starts TO_CONFIRM; a person moves it to CONFIRMED or LEFT_OUT. Empty on a row written before this field existed: treated as CONFIRMED. |
| `scanConfidence` | Scan confidence (0-100) | int | 0..1 |  |  | DEDUCED only: the language model's confidence in the proposed table name and key. No code of this module writes or reads it. |
| `scanRationale` | Scan rationale | text | 0..1 |  | maxLength=2000 | DEDUCED only: one sentence from the language model on why this name and this key. No code of this module writes or reads it. |
| `scanConfirmedBy` | Scan confirmed by | string | 0..1 |  | maxLength=120 | EBX user id. |
| `scanConfirmedAt` | Scan confirmed at | dateTime | 0..1 |  |  | When scanState was confirmed by a person; a field a steward may write. |
| `columnsComplete` | Columns complete? | boolean | 0..1 |  |  | Set by the scan: true when the last scan re-read ALL the columns of this asset (no error, no truncation). Only then may a column the scan no longer returns be marked gone. Empty or false: the columns are never marked gone. |
| `columnsScannedAt` | Columns scanned at | dateTime | 0..1 |  |  | Set by the scan: the time of the scan that wrote the columns of this asset. A column of a complete asset whose last seen is older than this was not returned by that scan. |
| `firstSeen` | First seen | dateTime | 0..1 |  |  | When the object was first found. Written by the scan only when empty (scannedAt), or by OpenLineageImporter on creation (event time). Display only. |
| `lastSeen` | Last seen | dateTime | 0..1 |  |  | When the object was last found at the source. Overwritten by every scan (scannedAt); OpenLineageImporter also sets it on assets an event names. A stale value means the object vanished. Worth 15 trust-score points within 2 days (and allows the 5 fallback freshness points); drives the recent sort of the marketplace and explorer. |
| `columns` | Columns | string | 0..0 |  | Association (inverse of /root/Column/asset) | Read-only association listing the asset's columns (inverse of /root/Column/asset). Computed by EBX, never stored. |
| `lineageIn` | Upstream (fed by) | string | 0..0 |  | Association (inverse of /root/LineageEdge/toAsset) | Read-only association listing the lineage edges that end at this asset (inverse of /root/LineageEdge/toAsset): what feeds it. Computed by EBX, never stored. |
| `lineageOut` | Downstream (feeds) | string | 0..0 |  | Association (inverse of /root/LineageEdge/fromAsset) | Read-only association listing the lineage edges that start from this asset (inverse of /root/LineageEdge/fromAsset): what it feeds. Computed by EBX, never stored. |
| `accessRequests` | Access requests | string | 0..0 |  | Association (inverse of /root/AccessRequest/asset) | Read-only association listing the access requests on this asset (inverse of /root/AccessRequest/asset). Computed by EBX, never stored. |
| `dqScore` | Data quality score (%) | decimal | 0..1 |  |  | Weighted average of the latest scores of the quality rules of this asset (all its columns) (criticality weights: low 1, medium 2, high 3, critical 5). Empty: no rule has run. |
| `dqStatus` | Data quality status | string | 0..1 |  | maxLength=40; Values: `GOOD` (Good (meets target)), `ACCEPTABLE` (Acceptable (below target)), `BAD` (Bad (below acceptable)), `NOT_RUN` (Not run yet), `ERROR` (Could not run) | Worst status of its rules that matter: BAD if a high or critical rule is below its acceptable threshold. |
| `dqRuleCount` | Quality rules | int | 0..1 |  |  | Number of rules with a score that the roll-up counted. Written by DQEngine with the score; 0 when no rule has a score. |
| `dqDimensions` | Scores by dimension (JSON) | text | 0..1 |  | maxLength=4000 | {"COMPLETENESS": 98.5, ...}: written with the score. |
| `dqUpdatedAt` | Quality score updated at | dateTime | 0..1 |  |  | When DQEngine last wrote the score. Each write also writes the score of the day in DQScoreSnapshot. |
| `dqOccurrences` | Quality rules | string | 0..0 |  | Association (inverse of /root/DQRuleOccurrence/asset) | Read-only association listing the data quality rules of the asset (inverse of /root/DQRuleOccurrence/asset). Computed by EBX, never stored. |
| `obsStatus` | Observability | string | 0..1 | `LEARNING` | maxLength=40; Values: `LEARNING` (Learning (not enough history)), `NORMAL` (Normal), `ANOMALY` (Anomaly), `OFF` (Not monitored) | State of the volume and freshness watch for the asset: LEARNING (not enough readings yet, default), NORMAL, ANOMALY or OFF. Written by DQObservability. |
| `obsExpectedMin` | Expected rows from | decimal | 0..1 |  |  | Lower bound of the expected row count, learned from the readings (median minus the band). Written by DQObservability. |
| `obsExpectedMax` | Expected rows to | decimal | 0..1 |  |  | Upper bound of the expected row count. Written by DQObservability. |
| `obsSensitivity` | Band width | decimal | 0..1 |  |  | Empty: the default of the trust settings. Raised by one step each time a steward answers "expected" to a volume alert. |
| `obsExpectedRefreshHours` | Expected refresh every (hours) | decimal | 0..1 |  |  | Learned from the history of updates; empty while learning. |
| `obsLastCheckAt` | Last observed | dateTime | 0..1 |  |  | When DQObservability last read the asset's volume and last update. |
| `obsMessage` | Observability message | text | 0..1 |  | maxLength=2000 | What the last observation found, in words. Written by DQObservability. |
| `gateMode` | Pipeline gate | string | 0..1 | `OFF` | maxLength=40; Values: `OFF` (Off (always pass)), `WARN` (Warn (pass, with the reasons)), `BLOCK` (Block (stop the pipeline)) | What a pipeline that asks the catalog before running hears when this asset is unhealthy. |
| `gateMinScore` | Gate: minimum quality score (%) | decimal | 0..1 |  |  | Empty: only critical or high rules below acceptable, freshness anomalies and urgent tickets count. |
| `gateVerdict` | Gate: last verdict | string | 0..1 |  | maxLength=40; Values: `PASS` (Pass), `WARN` (Pass with warnings), `BLOCK` (Blocked) | Verdict of the last pipeline gate check: PASS, WARN or BLOCK. Written by PipelineGate. |
| `gateCheckedAt` | Gate: last checked | dateTime | 0..1 |  |  | When the gate was last asked about the asset. Written by PipelineGate. |
| `certified` | Certified | boolean | 0..1 | `false` |  | Whether a steward certified the asset. Set by CatalogCuration.certify, cleared by uncertify (catalog tools service, steward right). |
| `certifiedBy` | Certified by | string | 0..1 |  | maxLength=120 | Who certified the asset. Written by CatalogCuration.certify. |
| `certifiedAt` | Certified on | dateTime | 0..1 |  |  | When the asset was certified. Written by CatalogCuration.certify. |
| `certifiedUntil` | Certified until | date | 0..1 |  |  | Empty: no end date. After this date the certification lapses. |
| `certificationNote` | Certification note | text | 0..1 |  | maxLength=2000 | Why the asset was certified, as typed by the steward. Written by CatalogCuration.certify. |
| `approvalStatus` | Onboarding approval | string | 0..1 | `APPROVED` | maxLength=40; Values: `PENDING` (Waiting for a steward), `APPROVED` (Approved), `REJECTED` (Rejected) | When asset approval is on, an asset a scan brings in waits here until a steward approves it. |
| `approvalDecidedBy` | Approval decided by | string | 0..1 |  | maxLength=120 | Who approved or rejected the onboarding of the asset. Written by CatalogCuration.decideApproval. |

### Table `Column` — Columns

*Schema description:* One row per column or field of an asset, with its current type, classification and latest profile figures. A data type change is recorded (previous type) and raises an impact alert.

**Purpose.** One row per column or field of an asset, with its current structure (type, nullability, key), its documentation and glossary link, its classification (sensitivity, tags) and the figures of its latest profile. It is the level at which classification, profiling, drift detection, type-change impact analysis and column lineage operate.

**Life cycle.** Created and refreshed by the child flow Catalog scan columns: <source> of the scan (matched by asset and name, deleteMissing false), and by OpenLineageImporter for fields named in events. ColumnTrigger records type changes and raises TYPE_CHANGE alerts; ProfileSnapshotTrigger copies the newest snapshot's figures and drift; Tagging.apply/unapply (automatic tagging after sampling, TagSuggestionTrigger on decisions) maintains tags and sensitivity. Users document business name, description and glossary term. ColumnPresence.sweep marks DELETED, with goneSince, the columns a complete scan of their asset no longer returns (2.14). OpenLineageImporter deletes, through ColumnPlaceholders.prune, the placeholder columns created by lineage events that a scan of their table did not confirm and that nothing else uses, with their inactive edges; the same sweep runs once at each start. No other module code deletes columns. DQEngine writes the data quality roll-up (dq*); ColumnTrigger also applies the matching rule templates (DQAutomation.columnClassified), fires automation rules and moves the stored trust score of the asset.

**Identification.** Primary key /columnKey (string, max 820) = <assetKey>.<name> (audit D-07; no integer id). Default label ${./asset}.${./name}. Record form CatalogForm. Trigger ColumnTrigger.

**Default data.** None seeded by the installer or config kit; columns appear with scans and OpenLineage events.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields, then the tabs Governance policies, Profile history, Lineage, Suggestions, Term suggestions, Alerts, Samples, Data quality. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with STEWARD, rows created with ADMINISTER, deleted with ADMINISTER. Below ADMINISTER, a STEWARD writes only `businessName`, `description`, `glossaryTerm`, `sensitivity`, `tags`. Deletion is refused by the table's trigger below ADMINISTER.

**Technical properties.** path `/root/Column`; primary key `/columnKey`; record label `${./asset}.${./name}`; record form `CatalogForm`; trigger `ColumnTrigger`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `sourceExtendedProperties` | source Extended Properties | string | 0..1 |  | maxLength=100000 | Extra properties of the column as the source returns them (JSON). Written by the scan-columns flow of the source (CatalogFlows.COLUMN_SOURCE_FIELDS); empty when the connector does not provide it. |
| `sourceExtendedPropertiesStatus` | source Extended Properties Status | string | 0..1 |  | maxLength=100 | Whether those properties could be read. Written by the scan-columns flow of the source (CatalogFlows.COLUMN_SOURCE_FIELDS); empty when the connector does not provide it. |
| `sourceDefinitionId` | Source column definition ID | string | 0..1 |  | maxLength=100000 | Identifier of the column definition in the source. Written by the scan-columns flow of the source (CatalogFlows.COLUMN_SOURCE_FIELDS); empty when the connector does not provide it. |
| `sourceDefinition` | Source column definition (JSON) | string | 0..1 |  | maxLength=100000 | The column definition as the source describes it (JSON). Written by the scan-columns flow of the source (CatalogFlows.COLUMN_SOURCE_FIELDS); empty when the connector does not provide it. |
| `sourceTermAssignments` | Source managed terms (JSON) | string | 0..1 |  | maxLength=100000 | Terms the source itself assigns to the column (JSON). Written by the scan-columns flow of the source (CatalogFlows.COLUMN_SOURCE_FIELDS); empty when the connector does not provide it. |
| `sourceRetention` | File retention (source) | string | 0..1 |  | maxLength=4000 | Retention label the source gives the column. Written by the scan-columns flow of the source (CatalogFlows.COLUMN_SOURCE_FIELDS); empty when the connector does not provide it. |
| `sourceSensitivity` | File sensitivity (source) | string | 0..1 |  | maxLength=4000 | Sensitivity label the source gives the column. Written by the scan-columns flow of the source (CatalogFlows.COLUMN_SOURCE_FIELDS); empty when the connector does not provide it. |
| `customAttributes` | Custom attributes (JSON) | string | 0..1 |  | maxLength=100000 | JSON object of typed custom attributes allowed for columns by CustomAttributeDefinition. Checked by CustomAttributeValueTrigger (catalog right ADMINISTER); written by hand or by BulkGovernance. |
| `governanceHistory` | Governance change history (JSON) | string | 0..1 |  | maxLength=100000 | JSON log of the changes BulkGovernance made to the custom attributes of the column. Written by BulkGovernance only. |
| `asset` | Asset | string | 1..1 |  | Foreign key → /root/Asset | The asset the column belongs to (foreign key to Asset), mandatory; the parent link of the scan's column flow. Set by the scan or OpenLineageImporter. |
| `name` | Name | string | 1..1 |  | maxLength=255 | Column or field name as the source spells it, mandatory, max 255; with asset, the key the scan uses to find the column again (overwritten each scan). Also matched by the column-name vocabulary of the automatic tagging (email, iban, salary, birth...) and sent to the language model. |
| `columnKey` | Column key | string | 1..1 |  | maxLength=820 | Primary key <assetKey>.<name> (max 820), what every foreign key to the column holds (ProfileSnapshot.column, ColumnSample.column, TagSuggestion.column, TermSuggestion.column, LineageEdge from/toColumn, ProductField.sourceColumn, Alert.column). The profile, sample and lineage flows find the column with lookup(/root/Column,./columnKey,./columnKey). Written by the scan only when empty, or by OpenLineageImporter; filled before creation by ColumnTrigger (KeyDefaults, from asset and name) when a writer leaves it empty. |
| `position` | Position | int | 0..1 |  |  | Ordinal position in the object. Overwritten by every scan; orders the asset's Columns tab. |
| `dataType` | Data type | string | 0..1 |  | maxLength=120 | Normalised type produced by the connector: STRING, INTEGER, DECIMAL, BOOLEAN, DATE, TIMESTAMP, BINARY, JSON, OTHER (the normaliser can also emit TIME). Overwritten by every scan. When a scan changes a non-empty type to another non-empty value, ColumnTrigger stores the old one in previousDataType, the time in dataTypeChangedAt, and creates a TYPE_CHANGE alert (CRITICAL if downstream lineage exists, else WARNING). Sent to the language model. |
| `nativeType` | Native type | string | 0..1 |  | maxLength=255 | Type as the source declares it, e.g. VARCHAR(80), NUMBER(18,2) (max 255). Overwritten by every scan; quoted in the type-change alert message and sent to the language model. |
| `expression` | Expression | text | 0..1 |  | maxLength=4000 | Definition of a derived column (up to 4000): DAX of a Power BI measure or calculated column, SQL of a view column when known. Written by every scan (the Power BI scan fills it); shown in the Columns pane and published to Collibra as a note. |
| `previousDataType` | Previous data type | string | 0..1 |  | maxLength=120 | Data type before the last type change. Set only by ColumnTrigger (before-modify) when dataType changes between two non-empty values; the alert and the column pane read it. |
| `dataTypeChangedAt` | Type changed at | dateTime | 0..1 |  |  | When the last type change was detected; set together with previousDataType by ColumnTrigger. |
| `nullable` | Nullable? | boolean | 0..1 |  |  | Whether the column accepts nulls, as reported by the scan (JDBC: IS_NULLABLE). Overwritten by every scan; the Columns pane treats an empty value as nullable. Display only. |
| `primaryKey` | Primary key? | boolean | 0..1 | `false` |  | Whether the column is part of the object's primary key; schema default false. Overwritten by every scan: the ON EBX connector reports the model's keys, a database (JDBC) scan the primary keys of its tables, the Salesforce scan the `Id` field; the Kafka and file scans always report false. Display only (key badge in the Columns pane). |
| `referencedTable` | Points to (table) | string | 0..1 |  | maxLength=500 | Set by the scan: the qualified name of the table this column points to, as the source declares it (a foreign key of a database, of an EBX model, a Salesforce reference field), spelled as the qualified name of an asset of the same source; several targets separated by commas. Emptied when the scan no longer finds the relation. Read by the model diagram of the source (declared relations). |
| `referencedColumn` | Points to (column) | string | 0..1 |  | maxLength=255 | Set by the scan: the column of that table, when the source says it; empty: the key of the table is meant. |
| `businessName` | Business name | string | 0..1 |  | maxLength=255 | Business-friendly name entered by a user (max 255). A column with a business name or a description counts as described for the trust score (at least half the columns described earns 10 points); sent to the language model. |
| `description` | Description | text | 0..1 |  | maxLength=4000 | Description of the column (up to 4000). The scan writes the source comment only when empty; OpenLineageImporter writes a placeholder on columns it creates; users edit it. Counts toward the described-columns share of the trust score; sent to the language model. |
| `glossaryTerm` | Glossary term | string | 0..1 |  | Foreign key → /root/GlossaryTerm | Business term the column represents (foreign key to GlossaryTerm), set by users or scripts. Adds the term's label and synonyms to the marketplace search text of the asset and of data products containing it; shown in the Columns pane; published to Collibra. |
| `sensitivity` | Sensitivity | string | 0..1 |  | maxLength=40; Values: `PUBLIC` (Public), `INTERNAL` (Internal), `CONFIDENTIAL` (Confidential), `RESTRICTED` (Restricted) | Sensitivity of the column. Values: PUBLIC, INTERNAL, CONFIDENTIAL, RESTRICTED. Raised by Tagging.apply to the highest of its current value and the applied tag's, lowered by Tagging.unapply only when it came from the removed tag (a value set higher by hand is kept); editable by hand. Rolled up into Asset.sensitivity; a value counts as classified for the trust score. |
| `tags` | Tags | string | 0..n |  | Foreign key → /root/Tag | Tags on the column (repeatable foreign key to Tag). Written by Tagging.apply when a REGEX suggestion is auto-applied or a suggestion is ACCEPTED (plus the PERSONAL_DATA umbrella for that family), and by Tagging.unapply when an accepted or applied suggestion is rejected; users may edit it. A column that already has any tag is not queued for the automatic language-model pass; a tag already present is never suggested again. Counts as classified for the trust score. |
| `lastProfiledAt` | Last profiled | dateTime | 0..1 |  |  | Time of the newest profile snapshot of the column, copied by ProfileSnapshotTrigger (an older snapshot never overwrites a newer one). The most recent value among an asset's columns earns 10 trust-score points when within 7 days. |
| `lastNullRate` | Null rate (last) | decimal | 0..1 |  |  | Null rate (0-1) of the newest snapshot, copied by ProfileSnapshotTrigger. Display only. |
| `lastDistinctCount` | Distinct values (last) | decimal | 0..1 |  |  | Distinct-value count of the newest snapshot, copied by ProfileSnapshotTrigger. Display only. |
| `sampleFilled` | Filled (deduced sample) | int | 0..1 |  |  | Out of the deduced-scan sample (25 items max): how many were not null/missing. No code of this module writes or reads it. |
| `sampleExample` | Example (deduced sample) | string | 0..1 |  | maxLength=200 | One value taken from the deduced-scan sample. No code of this module writes or reads it. |
| `driftFlag` | Drift? | boolean | 0..1 | `false` |  | true when the newest snapshot was flagged as drift by ProfileSnapshotTrigger (change of null rate, row count, distinct count or mean beyond the -Debx.catalog.drift.* thresholds); set false by the next normal snapshot. Schema default false. Any column in drift costs the asset the 15 no-drift trust-score points; counted in the marketplace and explorer; a drift also raises a DRIFT alert. |
| `driftReason` | Drift reason | string | 0..1 |  | maxLength=500 | Explanation of the drift from the newest snapshot (max 500); copied by ProfileSnapshotTrigger when driftFlag is true, emptied otherwise. |
| `lastTagSyncAt` | Last tag sync | dateTime | 0..1 |  |  | When the tags were last synchronised with the platform. No code of the module reads or writes it. |
| `tagSyncStatus` | Tag sync status | string | 0..1 |  | maxLength=100 | Result of that synchronisation. No code of the module reads or writes it. |
| `status` | Status | string | 0..1 | `ACTIVE` | maxLength=40; Values: `ACTIVE` (Active), `DEPRECATED` (Deprecated), `DELETED` (Deleted at source) | Lifecycle state; schema default ACTIVE. Values: ACTIVE, DEPRECATED, DELETED (deleted at source). Every scan writes ACTIVE; OpenLineageImporter creates columns ACTIVE; ColumnPresence.sweep sets DELETED (with goneSince) when a complete scan no longer returns the column, and ColumnTrigger sets ACTIVE again when a scan returns it; DEPRECATED is set only by users. Only columns with an empty or ACTIVE status are sent to the language model and counted as active in the review panel. |
| `goneSince` | Gone since | dateTime | 0..1 |  |  | Set (to the time of the scan) when a complete scan of the asset no longer returned this column; cleared when a scan returns it again. The row, its glossary term, tags and lineage are kept. Empty: the column is present. |
| `firstSeen` | First seen | dateTime | 0..1 |  |  | When the column was first found. Written by the scan only when empty (scannedAt), or by OpenLineageImporter on creation. Display only. |
| `lastSeen` | Last seen | dateTime | 0..1 |  |  | When the column was last found at the source. Overwritten by every scan; a stale value means it vanished. Display only (the trust score uses Asset.lastSeen). |
| `profiles` | Profile history | string | 0..0 |  | Association (inverse of /root/ProfileSnapshot/column) | Read-only association listing the profile snapshots of the column (inverse of /root/ProfileSnapshot/column). Computed by EBX, never stored. |
| `suggestions` | Tag suggestions | string | 0..0 |  | Association (inverse of /root/TagSuggestion/column) | Read-only association listing the tag suggestions made for the column (inverse of /root/TagSuggestion/column). Computed by EBX, never stored. |
| `termSuggestions` | Term suggestions | string | 0..0 |  | Association (inverse of /root/TermSuggestion/column) | Read-only association listing the term suggestions of the column (inverse of /root/TermSuggestion/column). Computed by EBX, never stored. |
| `lineageIn` | Upstream | string | 0..0 |  | Association (inverse of /root/LineageEdge/toColumn) | Read-only association listing the lineage edges ending at this column (inverse of /root/LineageEdge/toColumn). Computed by EBX, never stored. |
| `lineageOut` | Downstream | string | 0..0 |  | Association (inverse of /root/LineageEdge/fromColumn) | Read-only association listing the lineage edges starting from this column (inverse of /root/LineageEdge/fromColumn). Computed by EBX, never stored. |
| `dqScore` | Data quality score (%) | decimal | 0..1 |  |  | Weighted average of the latest scores of the quality rules of this column (criticality weights: low 1, medium 2, high 3, critical 5). Empty: no rule has run. |
| `dqStatus` | Data quality status | string | 0..1 |  | maxLength=40; Values: `GOOD` (Good (meets target)), `ACCEPTABLE` (Acceptable (below target)), `BAD` (Bad (below acceptable)), `NOT_RUN` (Not run yet), `ERROR` (Could not run) | Worst status of its rules that matter: BAD if a high or critical rule is below its acceptable threshold. |
| `dqRuleCount` | Quality rules | int | 0..1 |  |  | Number of rules with a score that the roll-up counted. Written by DQEngine with the score; 0 when no rule has a score. |
| `dqDimensions` | Scores by dimension (JSON) | text | 0..1 |  | maxLength=4000 | {"COMPLETENESS": 98.5, ...}: written with the score. |
| `dqUpdatedAt` | Quality score updated at | dateTime | 0..1 |  |  | When DQEngine last wrote the score. Each write also writes the score of the day in DQScoreSnapshot. |

### Table `Job` — Jobs

*Schema description:* A pipeline, model or script that moves data between assets — the OpenLineage job.

**Purpose.** A pipeline, model, script or BI refresh that moves or reloads data between catalog assets: the OpenLineage 'job'. It groups the executions (Run) and the lineage edges (LineageEdge) it produces, and carries the status and time of its last run. A job whose last run completes also drives the freshness (lastRefreshedAt) of the assets it reloads and of the data products that contain them.

**Life cycle.** Created or updated by OpenLineageImporter (REST POST /ebx-data-catalog/rest/v1/openlineage, including the events ebx-connectors emits for its own mappings), matched by namespace + name; a JobEvent (no run, no eventType) is a design-time declaration that updates the job without touching its last run. For Power BI sources, the Connectors INBOUND flow 'Catalog jobs: <source>' (operation refreshes, created by CatalogFlows.platformFlows) upserts one Job per semantic model or dataflow with key predicate namespace + name, and its child flow '... / runs' writes the Run rows. JobTrigger (after create, and after a modify of lastRunAt, lastRunStatus or asset) calls Freshness.jobCompleted, which moves forward Asset.lastRefreshedAt of the job's asset and of the targets of its active lineage edges when lastRunStatus is COMPLETE; a failure there is only logged. owner and manual edits are made in the UI. No module code deletes jobs.

**Identification.** Primary key: id (auto-increment integer). Business identity used by the importer and the jobs flow: namespace + name (not enforced as unique by the schema). Default label: '<namespace> / <name>'. Record form: CatalogForm (identity and runs sections, Runs and Lineage edges tabs, counters of runs, failed runs and edges).

**Statuses.** No workflow status of its own. lastRunStatus mirrors the latest run event: RUNNING (START/RUNNING event), COMPLETE, FAIL, ABORT, OTHER (any other event type); it is overwritten by every run event or jobs-flow refresh, in whatever order they arrive, and never changed by a declaration (JobEvent). Only the transition into COMPLETE (with a lastRunAt) has a side effect: JobTrigger refreshes the reloaded assets.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields, then the tabs Runs, Lineage edges. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with ADMINISTER, deleted with ADMINISTER.

**Technical properties.** path `/root/Job`; primary key `/id`; record label `${./namespace} / ${./name}`; record form `CatalogForm`; trigger `JobTrigger`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `id` | Id | id (int) | 1..1 |  | autoIncrement | Technical identifier generated by ON EBX (auto-increment). Referenced by Run.job and LineageEdge.job, and used by JobTrigger/Freshness to find the job's active edges. |
| `namespace` | Namespace | string | 1..1 |  | maxLength=255 | OpenLineage job namespace: the system or project that runs the job (dbt project, Airflow instance, Connectors instance, Power BI workspace...). Mandatory, max 255 characters. Written from job.namespace by OpenLineageImporter (empty string when the event has none) and from the connector's namespace field by the Power BI jobs flow; together with name it is the lookup key of both writers. |
| `name` | Name | string | 1..1 |  | maxLength=255 | Job name inside its namespace (dbt model, DAG task, mapping, semantic model...). Mandatory, max 255 characters; an OpenLineage event without job.name is refused ('job.name is required'). Written by OpenLineageImporter and by the Power BI jobs flow; shown as the record title. |
| `orchestrator` | Orchestrator | string | 0..1 | `OTHER` | maxLength=40; Values: `DBT` (dbt), `AIRFLOW` (Airflow), `TALEND` (Talend), `SPARK` (Spark), `SQL` (SQL script / stored procedure), `EBX` (EBX), `POWERBI` (Power BI refresh), `OTHER` (Other) | Technology that runs the job. Values: DBT (dbt), AIRFLOW (Airflow), TALEND (Talend), SPARK (Spark), SQL (SQL script / stored procedure), EBX (ON EBX), POWERBI (Power BI refresh), OTHER. Schema default OTHER. OpenLineageImporter recomputes it on every event from the producer URI, the namespace and the jobType.integration facet (first keyword found among dbt, airflow, talend, spark, ebx, sql; else OTHER), so it never yields POWERBI; the Power BI jobs flow writes the connector's value only when the field is empty (IF_EMPTY). Informational (form chip, lineage pane label). |
| `description` | Description | text | 0..1 |  | maxLength=2000 | Free-text description of what the job does (max 2000 characters). OpenLineageImporter overwrites it with the job's documentation facet description (cut to 2000) whenever an event carries one; otherwise it is typed in the UI. |
| `sourceCodeLocation` | Source code | string | 0..1 |  | maxLength=1000 | URL of the repository or file holding the job's code (max 1000 characters). OpenLineageImporter writes it from the sourceCodeLocation facet url (cut to 1000) whenever an event carries one; otherwise entered by hand. Informational (form only). |
| `asset` | Refreshed asset | string | 0..1 |  | Foreign key → /root/Asset | Foreign key to Asset: the asset a run of this job reloads when no lineage edge says so, typically the semantic model or dataflow of a Power BI refresh. Written by the Power BI jobs flow (assetKey resolved with lookup(/root/Asset,./assetKey,./assetKey), policy ALWAYS; jobs flows created before lot 18 lack this rule) or by hand; OpenLineageImporter does not set it. When lastRunStatus is COMPLETE, Freshness.jobCompleted refreshes this asset (and the targets of the job's active edges) at lastRunAt; a change of this field also fires JobTrigger. |
| `owner` | Owner | string | 0..1 |  | Foreign key → /root/Person | Foreign key to Person: the team or person operating the job. Entered by hand; no module code writes it and no routing reads it (shown in the identity section of the form). |
| `lastRunAt` | Last run | dateTime | 0..1 |  |  | Time of the latest run event received for the job. OpenLineageImporter writes the event's eventTime for every run event (not for a declaration); the Power BI jobs flow writes the connector's lastRunAt. Used by Freshness.jobCompleted as the refresh date given to the reloaded assets (dates only move forward, so a late or replayed event never makes an asset look older). |
| `lastRunStatus` | Last run status | string | 0..1 |  | maxLength=40; Values: `RUNNING` (Running), `COMPLETE` (Complete), `FAIL` (Failed), `ABORT` (Aborted), `OTHER` (Other) | Status of the latest run event: RUNNING, COMPLETE, FAIL, ABORT or OTHER (mapping of OpenLineage eventType START/RUNNING, COMPLETE, FAIL, ABORT, anything else). No schema default. Written by OpenLineageImporter on every run event (never by a declaration) and by the Power BI jobs flow. COMPLETE with a lastRunAt makes JobTrigger refresh the job's asset and the targets of its active edges. |
| `externalId` | External id | string | 0..1 |  | maxLength=200 | Set by the importer from the run facet ebx_connectors: "mapping:<id>" for a Connectors mapping run, "publication:<product>" for a whole-product publication. |
| `runs` | Runs | string | 0..0 |  | Association (inverse of /root/Run/job) | Association (inverse of Run.job): the executions of this job. Not stored; displayed in the Runs tab of the form, sorted by startedAt descending, with a failed-runs counter. |
| `edges` | Lineage edges | string | 0..0 |  | Association (inverse of /root/LineageEdge/job) | Association (inverse of LineageEdge.job): the lineage edges this job produces or declares. Not stored; displayed in the Lineage edges tab. Freshness.jobCompleted reads the active ones to know which target assets a completed run reloaded, and a declaration (JobEvent) deactivates the ones it no longer lists. |

### Table `Run` — Runs

*Schema description:* One execution of a job, as reported by OpenLineage events.

**Purpose.** One execution of a job, as reported by OpenLineage run events or by the Power BI refresh history. It records when the execution started and ended, how it finished and which integration reported it. Runs let a user see the execution history and failures of a job, and a lineage edge points to the run that last confirmed it.

**Life cycle.** Created or updated by OpenLineageImporter for every run event that carries run.runId, matched by job + externalRunId (START creates it, later COMPLETE/FAIL/ABORT events of the same runId update it). For Power BI sources, the child Connectors flow 'Catalog jobs: <source> / runs' (sub-object of the jobs flow, created by CatalogFlows.platformFlows) writes one Run per refresh, linked through ./job and keyed by ./externalRunId. OpenLineageImporter also writes durationMs and lastEventAt, and RunLineageSnapshots the lineageSnapshot. No trigger is declared on the table. Retention deletes finished runs (COMPLETE, FAIL, ABORT) that no lineage edge names, older than runDays or ebx.catalog.retention.days (off unless set).

**Identification.** Primary key: id (auto-increment integer). Business identity: job + externalRunId. Default label: '<job label> #<externalRunId>'. Record form: CatalogForm (identity and execution sections, Lineage edges tab filtered on ./run).

**Statuses.** status takes the value implied by the latest event written for the run: RUNNING (START or RUNNING event; also the schema default), COMPLETE, FAIL, ABORT, or OTHER for any other event type. There is no guarded transition: each event overwrites the status, so an out-of-order event can move a COMPLETE run back to RUNNING. COMPLETE, FAIL and ABORT also set endedAt. For Power BI runs the connector supplies the status directly. No trigger reacts to a run's status (freshness is driven by Job.lastRunStatus).

**Form and rights.** Record form `CatalogForm`: the home tab with the fields, then the tabs Lineage edges. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with ADMINISTER, deleted with ADMINISTER.

**Technical properties.** path `/root/Run`; primary key `/id`; record label `${./job} #${./externalRunId}`; record form `CatalogForm`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `durationMs` | Duration (milliseconds) | decimal | 0..1 |  |  | Duration of the run in milliseconds, from its start to its last event. Written by OpenLineageImporter. |
| `lastEventAt` | Latest event time | dateTime | 0..1 |  |  | Time of the latest event received for the run. Written by OpenLineageImporter. |
| `lineageSnapshot` | Run lineage snapshot (JSON) | string | 0..1 |  | maxLength=1000000 | JSON picture of the inputs and outputs the run named, kept for the lineage journey of that run. Written by RunLineageSnapshots. |
| `id` | Id | id (int) | 1..1 |  | autoIncrement | Technical identifier generated by ON EBX (auto-increment). Referenced by LineageEdge.run. |
| `job` | Job | string | 1..1 |  | Foreign key → /root/Job | Foreign key to Job (mandatory): the job this run executes. Set by OpenLineageImporter to the job it just upserted, and by the Power BI runs flow through its parent link field ./job. |
| `externalRunId` | Run id | string | 1..1 |  | maxLength=120 | Identifier of the run in the reporting system: OpenLineage run.runId (a UUID; ebx-connectors derives a stable one per Connectors run and mapping), or the refresh id for Power BI. Mandatory, max 120 characters. With job it is the lookup key of the importer and of the runs flow, so repeated events for the same run update one row. |
| `startedAt` | Started | dateTime | 0..1 |  |  | When the run started. OpenLineageImporter sets it to eventTime when the run is created, when it was still empty, or on a START event (a later START overwrites it). Written from the connector by the Power BI runs flow. |
| `endedAt` | Ended | dateTime | 0..1 |  |  | When the run ended. OpenLineageImporter sets it to eventTime on a COMPLETE, FAIL or ABORT event; it stays empty while the run is RUNNING. Written from the connector by the Power BI runs flow. |
| `status` | Status | string | 0..1 | `RUNNING` | maxLength=40; Values: `RUNNING` (Running), `COMPLETE` (Complete), `FAIL` (Failed), `ABORT` (Aborted), `OTHER` (Other) | Outcome of the run. Values: RUNNING (Running), COMPLETE (Complete), FAIL (Failed), ABORT (Aborted), OTHER. Schema default RUNNING. Overwritten by OpenLineageImporter on every event (START/RUNNING -> RUNNING, COMPLETE, FAIL, ABORT, anything else -> OTHER) and by the Power BI runs flow. The job form counts runs in FAIL. |
| `producer` | Producer | string | 0..1 |  | maxLength=500 | OpenLineage producer URI: the integration that emitted the event (max 500 characters, cut by the importer). Written by OpenLineageImporter when the event has a producer; the Power BI runs flow writes the constant 'powerbi' when empty. Informational. |
| `message` | Message | string | 0..1 |  | maxLength=2000 | Error or status message of the run (max 2000 characters). OpenLineageImporter writes run.facets.errorMessage.message (cut to 2000) when present; the Power BI runs flow writes the connector's message. Informational (form and runs tab). |

### Table `LineageEdge` — Lineage edges

*Schema description:* A directed dependency between two assets or two columns; the transformation when it is known.

**Purpose.** A directed dependency from one asset or column to another: data of the source feeds the target, with the transformation when it is known. Column-level edges (both columns set) and table-level edges (columns empty) together form the lineage graph. Active edges are what the impact analysis (Lineage.downstream), the lineage tab of assets and columns, the freshness propagation of completed jobs and the Collibra publication read.

**Life cycle.** Written by three paths. (1) OpenLineageImporter: for each output of a run event, one column-level edge per columnLineage input field, or one table-level edge per input x output when no column lineage is given; upsert by edgeKey, the primary key; origin OPENLINEAGE, confidence 100, active true. (2) The same importer for a JobEvent (declared lineage, e.g. emitted by ebx-connectors when a mapping is declared): origin DECLARED, confidence 90 unless the edge was already OPENLINEAGE or PLATFORM; the job's active edges no longer listed are set active=false (retired, kept for history). (3) The Connectors INBOUND flow 'Catalog lineage: <source>' (operation lineage, Snowflake/Databricks lineage views, Power BI scan, ON EBX foreign keys), created by CatalogFlows.platformFlows, upserting by edgeKey. Manual edges can be entered in the UI. The OUTBOUND Collibra flow created by CollibraFlows publishes edges as 'is source for' relations. The table's CustomAttributeValueTrigger fills an empty edgeKey before creation (KeyDefaults); LineageInference writes suggested edges (origin INFERRED, inactive, reviewStatus SUGGESTED) that a steward confirms or rejects, and deletes the pending suggestions of an asset before suggesting again; ColumnPlaceholders.prune deletes the edges of the placeholder columns it removes. No other module code deletes edges.

**Identification.** Primary key: edgeKey (string, max 1700) = <from column key or asset key>><to column key or asset key> (audit D-07; no integer id), written by the importer and the platform flows alike, so both origins meet on one row. Default label: '<fromAsset>.<fromColumn> -> <toAsset>.<toColumn>'. Record form: CatalogForm (title edgeKey; endpoints, transformation and tracking sections).

**Statuses.** No status enumeration; the active flag acts as the life cycle. true (schema default) = the edge is part of the current lineage: set on every write by the importer and by the platform flow (constant(true)). false = retired: set only by OpenLineageImporter.retireEdges when a declaration of the edge's job no longer lists it; a later run event, declaration or platform scan that reports the edge again sets it back to true. Inactive edges are ignored by impact analysis, freshness propagation and the upstream/downstream counters.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields only. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with STEWARD, rows created with ADMINISTER, deleted with ADMINISTER. Below ADMINISTER, a STEWARD writes only `reviewStatus`.

**Technical properties.** path `/root/LineageEdge`; primary key `/edgeKey`; record label `${./fromAsset}.${./fromColumn} → ${./toAsset}.${./toColumn}`; record form `CatalogForm`; trigger `CustomAttributeValueTrigger`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `annotation` | Steward annotation | string | 0..1 |  | maxLength=4000 | Note of a steward on the edge (at most 4000 characters). Written by hand or by BulkGovernance. |
| `customAttributes` | Custom attributes (JSON) | string | 0..1 |  | maxLength=100000 | JSON object of typed custom attributes allowed for lineage edges by CustomAttributeDefinition. Checked by CustomAttributeValueTrigger (catalog right ADMINISTER). |
| `governanceHistory` | Governance change history (JSON) | string | 0..1 |  | maxLength=100000 | JSON log of the changes BulkGovernance made to the custom attributes of the edge. |
| `edgeKey` | Edge key | string | 1..1 |  | maxLength=1700 | Primary key 'fromKey>toKey', where each side is the columnKey of the endpoint column, or the assetKey of the endpoint asset for a table-level side (max 1700 characters). The platform lineage flows use it as key predicate (./edgeKey='${edgeKey}', rule IF_EMPTY: never rewritten on an existing row); OpenLineageImporter computes it (CatalogKeys.edgeKey), finds the edge by it and writes it on creation, so that both origins converge on one row; KeyDefaults fills it from the four ends when a writer leaves it empty. Shown as the record title. |
| `fromAsset` | From asset | string | 1..1 |  | Foreign key → /root/Asset | Foreign key to Asset (mandatory): the upstream asset whose data feeds the target. Written by OpenLineageImporter (input dataset resolved through Source.lineageNamespace, else by qualified name; unknown datasets become assets of a source created for the namespace) and by the platform flow via lookup(/root/Asset,./assetKey,./assetKey). Lineage.downstreamOfAsset follows table-level edges from it. |
| `fromColumn` | From column | string | 0..1 |  | Foreign key → /root/Column | Foreign key to Column: the upstream column. Empty means a table-level edge. Written by OpenLineageImporter from columnLineage inputFields (unknown fields become columns) and by the platform flow via lookup on columnKey. Lineage.downstreamOfColumn follows edges from it to name impacted columns in drift and type-change alerts. |
| `toAsset` | To asset | string | 1..1 |  | Foreign key → /root/Asset | Foreign key to Asset (mandatory): the downstream asset fed by the edge. Written like fromAsset. Freshness.jobCompleted refreshes the toAsset of every active edge of a job whose last run completed; impact analysis lists it with its owner. |
| `toColumn` | To column | string | 0..1 |  | Foreign key → /root/Column | Foreign key to Column: the downstream column; empty for a table-level edge. Written by OpenLineageImporter (the columnLineage field of the output) and by the platform flow. |
| `job` | Job | string | 0..1 |  | Foreign key → /root/Job | Foreign key to Job: the job that produces or declares this edge. Set by OpenLineageImporter to the event's job on every write; empty for platform or manual edges unless entered. Used to retire edges on a declaration and to find the targets refreshed by a completed job. |
| `run` | Last run | string | 0..1 |  | Foreign key → /root/Run | Foreign key to Run: the run that last confirmed this edge. Set by OpenLineageImporter when the event carries a runId (declarations do not change it). Informational (form, Run's Lineage edges tab). |
| `transformationType` | Transformation type | string | 0..1 | `UNKNOWN` | maxLength=40; Values: `IDENTITY` (Identity (copied as is)), `TRANSFORMATION` (Transformation), `AGGREGATION` (Aggregation), `JOIN` (Join), `FILTER` (Filter), `UNKNOWN` (Unknown) | Kind of transformation along the edge. Values: IDENTITY (copied as is), TRANSFORMATION, AGGREGATION, JOIN, FILTER, UNKNOWN. Schema default UNKNOWN. OpenLineageImporter maps the OpenLineage transformation subtype/type (IDENTITY; AGGREG*; JOIN; FILTER or CONDITION -> FILTER; TRANSFORM, INDIRECT, GROUP, WINDOW, SORT -> TRANSFORMATION; else UNKNOWN) and writes UNKNOWN only when creating the edge, so a known type is never downgraded; table-level edges without column lineage get UNKNOWN. The platform flow writes the connector's value IF_EMPTY (ALWAYS for Power BI). |
| `transformation` | Transformation | text | 0..1 |  | maxLength=4000 | The transformation expression or description when known, e.g. net_revenue = gross_price - discount (max 4000 characters). Written by OpenLineageImporter from the transformation description (or legacy transformationDescription) when non-empty, cut to 4000, and by the platform flow IF_EMPTY (ALWAYS for Power BI: Power Query / DAX). Shown in the lineage panes. |
| `origin` | Origin | string | 0..1 | `OPENLINEAGE` | maxLength=40; Values: `OPENLINEAGE` (OpenLineage event), `PLATFORM` (Platform lineage views), `DBT` (dbt manifest), `MANUAL` (Manual), `DECLARED` (Declared by a data flow definition (before or between runs)), `INFERRED` (Inferred by the catalog (to review)) | How the edge became known. Values: OPENLINEAGE (observed in an OpenLineage run event), PLATFORM (read from the platform's lineage views or model: Snowflake, Databricks, Power BI, EBX foreign keys), DBT (dbt manifest), MANUAL (entered by hand), DECLARED (declared by a data flow definition before or between runs), INFERRED (suggested by LineageInference, to review). Schema default OPENLINEAGE. The importer writes OPENLINEAGE for run events and DECLARED for declarations, but a declaration never downgrades an OPENLINEAGE or PLATFORM edge; the platform flow writes the connector's origin (PLATFORM) only when empty. No module code writes DBT or MANUAL. Displayed as a chip and used to group edges in the asset lineage pane. |
| `confidence` | Confidence (0-100) | int | 0..1 | `100` |  | Confidence in the edge, 0-100. Schema default 100. OpenLineageImporter writes 100 for observed edges and 90 for declared ones (not when the existing edge is OPENLINEAGE or PLATFORM); the platform flow writes the connector's value, else 90, only when empty. Informational: not read by impact analysis or freshness. |
| `active` | Active? | boolean | 0..1 | `true` |  | Whether the edge belongs to the current lineage. Schema default true. Set true on every write by OpenLineageImporter and by the platform flow (constant(true)); set false only when a declaration (JobEvent) of the edge's job no longer lists it. A platform scan that stops reporting an edge does not deactivate it in the current code. Only active edges are followed by Lineage (impact alerts, lineage tab), Freshness.jobCompleted and the upstream/downstream counters of the asset form. |
| `reviewStatus` | Review | string | 0..1 |  | maxLength=40; Values: `SUGGESTED` (Suggested, to review), `CONFIRMED` (Confirmed by a steward), `REJECTED` (Rejected by a steward) | For an inferred edge: confirming it makes it active lineage; rejecting it keeps it out of future suggestions. |
| `inferredFrom` | Why it was suggested | text | 0..1 |  | maxLength=1000 | Why LineageInference suggested the edge (matching names and types of the two ends). Written only for edges of origin INFERRED. |
| `firstSeen` | First seen | dateTime | 0..1 |  |  | When the edge was first observed. Set on creation (or when still empty) by OpenLineageImporter to the event time (current time when the event has none) and by the platform flow from seenAt (IF_EMPTY). |
| `lastSeen` | Last seen | dateTime | 0..1 |  |  | When the edge was last confirmed. OpenLineageImporter updates it on every run event; a declaration only fills it when empty. The platform flow writes seenAt on every run (ALWAYS). A stale value means the edge is no longer reported at the source; it is used to sort the lineage tabs. |

### Table `ProfileSnapshot` — Profile snapshots

*Schema description:* Daily health figures per column; the drift trigger compares each new row with the previous ones.

**Purpose.** Daily health figures of one column: row and null counts, distinct values, min/max/mean and value lengths. The history of snapshots feeds the null-rate sparklines, the drift detection and, through the column's last-profile fields, the asset trust score. Each new snapshot is compared with the previous ones and flags a sudden change as drift, which raises an alert naming the downstream impact.

**Life cycle.** Written by the Connectors INBOUND flow 'Catalog profile: <source>' (operation profile, created by CatalogFlows.ensure for non-BI sources whose connector offers profile), one row per column per calendar day with key predicate columnKey + date-equal(profileDate): a second run the same day updates the day's row. The flow runs from the Connectors run service (e.g. the 'Re-profile this table' button with run-time input tables=<qualified name>), a scheduled ConnectorScheduledTask, a workflow (ConnectorScriptTaskBean) or REST. JDBC-type connectors compute the figures with one aggregate query per table (method FULL_SCAN); ON EBX and Kafka sources get figures computed by ON EBX on the records read (RecordProfiler, method SAMPLE). ProfileSnapshotTrigger: before create/modify computes driftFlag/driftScore/driftReason; after create/modify copies the newest snapshot onto the Column (lastProfiledAt, lastNullRate, lastDistinctCount, driftFlag, driftReason) and creates a DRIFT Alert when drift is flagged. Retention deletes snapshots older than profileSnapshotDays or ebx.catalog.retention.days (off unless set), but always keeps the newest keepProfileSnapshots of each column (default 90, never below 30). CatalogCuration.profileValues (catalog tools service Profile values and patterns, steward right) writes topValues and patterns. RawValues empties minValue, maxValue and meanValue unless the column is numeric or a date, and shows these values to stewards and above only.

**Identification.** Primary key: (column, profileDate) (audit D-07; no integer id): one snapshot per column per day, enforced by the schema; the profile flow finds the day's row by columnKey + profileDate. Default label: '<column> @ <profileDate>'. Record form: CatalogForm (identity, volumes, statistics and drift sections); the column form shows the history tab with a sparkline.

**Statuses.** none (driftFlag is a computed indicator, recomputed by ProfileSnapshotTrigger whenever nullRate, rowCount, distinctCount or meanValue change).

**Form and rights.** Record form `CatalogForm`: the home tab with the fields only. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with ADMINISTER, deleted with ADMINISTER.

**Technical properties.** path `/root/ProfileSnapshot`; primary key `/column`, `/profileDate`; record label `${./column} @ ${./profileDate}`; record form `CatalogForm`; trigger `ProfileSnapshotTrigger`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `column` | Column | string | 1..1 |  | Foreign key → /root/Column | Foreign key to Column (mandatory), first part of the primary key: the profiled column. The profile flow resolves it from the connector's columnKey with lookup(/root/Column,./columnKey,./columnKey), at creation only (rule IF_EMPTY), so the column must have been scanned first. ProfileSnapshotTrigger reads the history of this column and updates its last-profile fields; nothing is propagated when the column cannot be found. |
| `asset` | Asset | string | 1..1 |  | Foreign key → /root/Asset | Foreign key to Asset (mandatory), denormalised from the column for table-level queries: resolved by the profile flow with lookup(/root/Asset,./assetKey,./assetKey). Used by the asset form's Columns pane to load the last 14 snapshots per column (sparklines, estimated-profile banner) and to attach the drift alert. |
| `columnKey` | Column key | string | 0..1 |  | maxLength=820 | Business key of the column copied from the connector output (max 820 characters): '<assetKey>.<column name>'. With profileDate it is the profile flow's key predicate, which makes the snapshot idempotent per day. |
| `profiledAt` | Profiled at | dateTime | 1..1 |  |  | Timestamp at which the statistics were measured, set by the connector for the whole run. A change of it fires the column propagation; it becomes Column.lastProfiledAt, which counts for the asset trust score (profiled within 7 days: 10 points). |
| `profileDate` | Profile date | date | 1..1 |  |  | Calendar day of the profile (the local date of profiledAt, set by the connector), second part of the primary key (rule IF_EMPTY); one snapshot per column per day. The drift history is the up to 7 snapshots of the column with a strictly earlier profileDate, most recent first, read by primary key day by day over ebx.catalog.drift.historyDays (default 400); only a snapshot at least as recent as the column's lastProfiledAt day updates the column. |
| `rowCount` | Rows | decimal | 0..1 |  |  | Number of rows in the table at profile time. FULL_SCAN: counted by the source; SAMPLE: the source's own count when known, else the number of records read. Drift: rows drift when the new count is at most rowsDrop (default 0.5, -Debx.catalog.drift.rowsDrop) or at least rowsRise (default 3, -Debx.catalog.drift.rowsRise) times the baseline average. |
| `nullCount` | Nulls | decimal | 0..1 |  |  | Number of rows where the column is null. FULL_SCAN: exact; SAMPLE: the sampled null rate scaled to rowCount. Informational (volumes section). |
| `nullRate` | Null rate | decimal | 0..1 |  |  | Share of null values, 0-1 (rounded to 4 decimals by the connectors; 0 for an empty table). Copied to Column.lastNullRate and drawn in the sparklines. Drift: flagged when the absolute change against the baseline average is at least nullRateDelta (default 0.05) and either the baseline is 0 or the ratio between new and baseline (either way) reaches ratio (default 3); the score contribution is that absolute change. |
| `distinctCount` | Distinct values | decimal | 0..1 |  |  | Number of distinct non-null values (for SAMPLE, among the records read). Copied to Column.lastDistinctCount. Drift: flagged when it differs from the baseline average by at least 10 values and by a factor of at least ratio (default 3, -Debx.catalog.drift.ratio) either way; score contribution = relative change. |
| `uniqueRate` | Unique rate | decimal | 0..1 |  |  | Uniqueness, 0-1. The schema describes it as distinct / rows; the Connectors profilers (JdbcConnector, RecordProfiler) actually compute distinct values / non-null values, rounded to 4 decimals. Informational. |
| `minValue` | Minimum | string | 0..1 |  | maxLength=500 | Smallest value of the column, as text (max 500 characters). Estimated on the records read when method is SAMPLE. Informational. Kept only for a numeric or date column: RawValues empties it on write for any other type, and the record form shows it to stewards and above only. |
| `maxValue` | Maximum | string | 0..1 |  | maxLength=500 | Largest value of the column, as text (max 500 characters). Estimated on the records read when method is SAMPLE. Informational. Kept only for a numeric or date column: RawValues empties it on write for any other type, and the record form shows it to stewards and above only. |
| `meanValue` | Mean | decimal | 0..1 |  |  | Arithmetic mean for numeric columns (rounded to 4 decimals); empty otherwise. Drift: flagged when the relative shift against the baseline average mean is at least meanShift (default 0.5, -Debx.catalog.drift.meanShift) and the baseline is not 0; score contribution = relative shift. Kept only for a numeric or date column: RawValues empties it on write for any other type, and the record form shows it to stewards and above only. |
| `stdDev` | Standard deviation | decimal | 0..1 |  |  | Standard deviation of the values. No profile flow rule writes it and no module code reads it (shown in the statistics section only); filled only if entered or loaded by other means. |
| `minLength` | Min length | int | 0..1 |  |  | Shortest value length, computed by the connector. Informational. |
| `maxLength` | Max length | int | 0..1 |  |  | Longest value length, computed by the connector. Informational. |
| `avgLength` | Average length | decimal | 0..1 |  |  | Average value length (rounded to 4 decimals), computed by the connector. Informational. |
| `method` | Method | string | 0..1 |  | maxLength=40; Values: `FULL_SCAN` (Full scan (computed by the source)), `SAMPLE` (Sample (computed by EBX)) | How the figures were obtained. Values: FULL_SCAN (computed by the source with an aggregate query, e.g. JDBC databases), SAMPLE (the source has no query engine the catalog can use, e.g. an ON EBX instance or a Kafka topic, so ON EBX computed them on the records it read: null rate, distinct values, minimum and maximum are estimates). No default; empty on snapshots taken before lot 20 (CatalogFlows.ensure adds the method and sampleSize rules to older profile flows). When SAMPLE, the drift reason gets ' (on a sample of N records)' and the asset's Columns pane shows an estimated-profile notice for columns whose sampleSize is below rowCount. |
| `sampleSize` | Records read | decimal | 0..1 |  |  | Number of records the statistics were computed on when method is SAMPLE (written by the connector through the sampleSize rule). Quoted in the drift reason and compared with rowCount to decide whether the asset pane calls the profile an estimate. |
| `driftFlag` | Drift? | boolean | 0..1 | `false` |  | True when this snapshot shows a sudden change against the previous ones. Schema default false. Computed by ProfileSnapshotTrigger before the write: false when the column has no earlier snapshot, otherwise true when any of the null-rate, row-count, distinct-count or mean rules fires (baseline = average of up to the 7 previous snapshots). Copied to Column.driftFlag (a column in drift costs its asset 15 trust-score points) and, when true, raises a DRIFT alert. |
| `driftScore` | Drift score | decimal | 0..1 |  |  | Size of the largest change detected, 0 = none: the maximum of the absolute null-rate change and the relative changes of row count, distinct count and mean that triggered a drift reason, rounded to 2 decimals. Computed by ProfileSnapshotTrigger (0 when there is no history). A score of 1 or more, or any downstream impact, makes the drift alert CRITICAL instead of WARNING. |
| `driftReason` | Drift reason | string | 0..1 |  | maxLength=500 | Human-readable reasons of the drift, joined with '; ', e.g. 'null rate 1% -> 40%', 'rows 1200 -> 300', 'distinct values 50 -> 400', 'mean 12 -> 30' (the left value is the last snapshot, not the baseline), suffixed with the sample size when method is SAMPLE. Empty when no drift. Computed by ProfileSnapshotTrigger; copied to Column.driftReason and used in the alert title and message. |
| `runId` | Run id | string | 0..1 |  | maxLength=120 | Intended to hold the Connectors run that produced the snapshot. The profile flow created by CatalogFlows has no rule for it and no module code writes or reads it (displayed on the form only). |
| `topValues` | Most frequent values | text | 0..1 |  | maxLength=8000 | One line per value: value, count. The 20 most frequent. Filled only for a column classified Public or Internal. Written by CatalogCuration.profileValues (catalog tools service, steward right); shown to stewards and above only (RawValues). |
| `patterns` | Patterns | text | 0..1 |  | maxLength=8000 | One line per pattern: pattern (A letter, a lower-case letter written a, 9 digit), count. Written by CatalogCuration.profileValues. |

### Table `Alert` — Alerts

*Schema description:* Impact and quality alerts raised by the catalog; each new alert launches the dispatch workflow that posts it through ebx-connectors (Slack, Teams...).

**Purpose.** An impact, quality or operational alert raised by the catalog: a data drift, a data type change, an access request that needs an owner without ON EBX access, a data quality rule below its threshold or whose score changed, a volume or freshness anomaly, a late output port, a pipeline gate that blocked, or an automation rule that fired. It says what changed, how serious it is, which asset/column is concerned and who is impacted. Each new alert launches a dispatch workflow that posts it to a chat channel (Slack, Teams...) through ebx-connectors.

**Life cycle.** Created by CatalogAlerts.create (status NEW, createdAt now, title/message/recipients cut to 255/4000/1000) from: ProfileSnapshotTrigger (kind DRIFT), ColumnTrigger (kind TYPE_CHANGE), Stewardship.notifyByAlert (kind ACCESS, severity INFO) called by AccessRouteBean (owner without EBX access, route ON_BEHALF, notifications on) and ExternalApprovals.open (signed approval link), DQEngine (DATA_QUALITY, at most once a day per rule), DQOperations (DQ_CHANGE, with TrustSettings.dqAlerts on), DQObservability (VOLUME_ANOMALY, FRESHNESS_ANOMALY), PortSlaTask (SLA), PipelineGate (GATE_BLOCKED, once a day per asset) and Automation (AUTOMATION). Alerts can also be created by hand or by the demo seeds (SCHEMA_CHANGE, OTHER). AlertTrigger (after create, status NEW) launches the publication given by -Debx.catalog.alertWorkflow (default CatalogAlertDispatch) with mappings 'Catalog alert: ChatWebhook' and the alert's xpath, then sets status DISPATCHED and workflowInstance; if the launch fails the alert stays NEW and a warning is logged. The workflow's ConnectorScriptTaskBean runs the OUTBOUND mapping (title -> title, message -> text on connector ChatWebhook, -Debx.catalog.alertConnector) created by CatalogFlows.ensureAlertFlow; its INBOUND answer mapping sets status SENT when the channel accepts. Acknowledgement is done by a steward, by the Expected / Real issue answers of the data quality service on anomalies (which also write feedback, read by DQObservability.learn through AlertTrigger), and by AccessRequestTrigger on the ACCESS alerts of a request once it is decided. Retention deletes acknowledged alerts other than SLA after alertDays or ebx.catalog.retention.days, and AUTOMATION alerts after automationAlertDays or ebx.catalog.retention.activityDays (off unless set).

**Identification.** Primary key: alertKey (string, max 1200) = kind|subject|occurrence (audit D-07; no integer id): the same event raised twice is one alert. Default label: '<kind>: <title>'. Record form: CatalogForm (what, message, dispatch and acknowledgement sections); alert tabs on Asset and Column forms; the asset form counts NEW, DISPATCHED and SENT alerts as open.

**Statuses.** NEW (default; set by CatalogAlerts.create) -> DISPATCHED when AlertTrigger has launched the dispatch workflow (stays NEW if the publication is missing or the launch fails; an alert created with another status is not dispatched). DISPATCHED -> SENT when the Connectors answer mapping of the alert flow reports that the channel accepted the message. FAILED (Sending failed) is not set by any module code (the dispatch workflow runs with failOnError=false and has no failure branch, so a failed post leaves the alert DISPATCHED). ACKNOWLEDGED is set by a steward, by the anomaly answers of the data quality service, by AccessRequestTrigger, and once by the migration DQSeed.closeDecidedAccessAlerts when -Debx.catalog.migrate.closeDecidedAccessAlerts=true. No trigger reacts to status changes after creation.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields only. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with STEWARD, rows created with ADMINISTER, deleted with ADMINISTER. Below ADMINISTER, a STEWARD writes only `status`, `acknowledgedBy`, `acknowledgedAt`, `feedback`. AlertAccessRule keeps an ACCESS alert with the people who decide the request.

**Technical properties.** path `/root/Alert`; primary key `/alertKey`; record label `${./kind}: ${./title}`; record form `CatalogForm`; trigger `AlertTrigger`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `alertKey` | Alert key | string | 1..1 |  | maxLength=1200 | Primary key kind\|subject\|occurrence (CatalogKeys.alertKey). Subject: the column key, else the asset key, else the output port. Occurrence: DRIFT = the profile date (yyyy-MM-dd); TYPE_CHANGE = <before>><after>\|<day>; SLA = the port's last publication instant, or NEVER; ACCESS = request <id>\|<responsible>\|<route> (route EXTERNAL_LINK adds \|<resumeId>). CatalogAlerts.create returns the alert already there for a key instead of writing a second one (same event, one alert, one dispatch). An alert created without a key (by hand, by a REST client) gets kind\|subject\|<creation instant> from AlertTrigger (KeyDefaults). A key over 1200 characters is cut and ends with # and 16 hex digits of its SHA-256. Used in the dispatch workflow xpath (/root/Alert[./alertKey='<key>']). |
| `kind` | Kind | string | 1..1 | `OTHER` | maxLength=40; Values: `TYPE_CHANGE` (Data type changed), `DRIFT` (Data drift), `SCHEMA_CHANGE` (Schema changed), `ACCESS` (Access request), `SLA` (SLA breached), `DATA_QUALITY` (Data quality below threshold), `VOLUME_ANOMALY` (Volume anomaly), `FRESHNESS_ANOMALY` (Freshness anomaly), `DQ_CHANGE` (Data quality score changed), `GATE_BLOCKED` (Pipeline blocked by the catalog), `AUTOMATION` (Automation rule), `METADATA_PUSH` (Push to a platform), `OTHER` (Other) | Category of the alert, mandatory, schema default OTHER. Values and creators: TYPE_CHANGE (ColumnTrigger), DRIFT (ProfileSnapshotTrigger), ACCESS (Stewardship.notifyByAlert), SLA (PortSlaTask, late output port), DATA_QUALITY (DQEngine), VOLUME_ANOMALY and FRESHNESS_ANOMALY (DQObservability), DQ_CHANGE (DQOperations), GATE_BLOCKED (PipelineGate), AUTOMATION (Automation). No module code creates SCHEMA_CHANGE, METADATA_PUSH or OTHER alerts (manual entry, demo data). |
| `severity` | Severity | string | 1..1 | `WARNING` | maxLength=40; Values: `INFO` (Information), `WARNING` (Warning), `CRITICAL` (Critical) | Seriousness. Values: INFO, WARNING, CRITICAL. Mandatory, schema default WARNING. Code: DRIFT is CRITICAL when the drift score is at least 1 or the column has downstream impacts, else WARNING; TYPE_CHANGE is CRITICAL when downstream impacts exist, else WARNING; ACCESS is INFO. Informational chip. |
| `asset` | Asset | string | 0..1 |  | Foreign key → /root/Asset | Foreign key to Asset: the asset concerned (the drifting or retyped column's asset, or the requested asset for ACCESS). Filters the Alerts tab of the asset form and its open-alert counter. |
| `column` | Column | string | 0..1 |  | Foreign key → /root/Column | Foreign key to Column: the column concerned for DRIFT and TYPE_CHANGE alerts; empty for ACCESS alerts. Filters the Alerts tab of the column form. |
| `outputPort` | Output port | string | 0..1 |  | Foreign key → /root/OutputPort | Output port the alert is about (SLA alerts of PortSlaTask). Written by CatalogAlerts.create. |
| `title` | Title | string | 1..1 |  | maxLength=255 | Short title of the alert, mandatory, max 255 characters (longer titles are cut with an ellipsis by CatalogAlerts.create), e.g. 'Drift on SALES.ORDERS.AMOUNT: null rate 1% -> 40%' or 'Access request #12 needs your decision'. Sent as the title input of the chat post and used in the dispatch workflow label. |
| `message` | Message | text | 0..1 |  | maxLength=4000 | Body of the alert, sent as is to the channel as the text input (max 4000 characters, cut with an ellipsis). For DRIFT/TYPE_CHANGE it states the change and lists the downstream impacts with their owners (Lineage.describe); for ACCESS it describes the request and gives the decision instructions or the signed approval link. |
| `titleText` | Title (text) | string | 0..1 |  | maxLength=255 | The title rendered as plain text in the default locale of the instance; filled by the alert trigger, read by the dispatch mapping. |
| `messageText` | Message (text) | text | 0..1 |  | maxLength=4000 | The message rendered as plain text in the default locale of the instance; filled by the alert trigger, sent to the channel. |
| `recipients` | Recipients | string | 0..1 |  | maxLength=1000 | Comma-separated contacts of the people to inform (max 1000 characters; empty when none). DRIFT and TYPE_CHANGE: owner, steward and technical expert of the impacted downstream assets, each given by the e-mail of its Person, else its code (Lineage.recipients). ACCESS: the approver's e-mail (no alert is created when they have none). Informational for the channel mapping as generated (only title and message are mapped). |
| `status` | Status | string | 0..1 | `NEW` | maxLength=40; Values: `NEW` (New), `DISPATCHED` (Dispatched (workflow launched)), `SENT` (Sent), `FAILED` (Sending failed), `ACKNOWLEDGED` (Acknowledged) | Dispatch state. Values: NEW (created, not dispatched), DISPATCHED (dispatch workflow launched), SENT (channel accepted the message), FAILED (sending failed), ACKNOWLEDGED (someone took it into account). Schema default NEW. Written NEW by CatalogAlerts.create, DISPATCHED by AlertTrigger, SENT by the Connectors answer mapping; ACKNOWLEDGED by a steward, by the anomaly answers of the data quality service, by AccessRequestTrigger once the request is decided and by the one-time migration DQSeed.closeDecidedAccessAlerts; FAILED by no module code. AlertTrigger dispatches only rows created in NEW. |
| `createdAt` | Created at | dateTime | 0..1 |  |  | Creation time, set to now by CatalogAlerts.create; used to sort the alert tabs. |
| `sentAt` | Sent at | dateTime | 0..1 |  |  | When the alert was sent to the channel. No module code writes it (the answer mapping only sets status SENT); filled by hand or by the demo seeds. Shown in the alert lists. |
| `acknowledgedBy` | Acknowledged by | string | 0..1 |  | maxLength=120 | Who acknowledged the alert (max 120 characters): the login of the steward (by hand or through the anomaly answers of the data quality service), or `decision: <status>` when AccessRequestTrigger or the migration DQSeed.closeDecidedAccessAlerts closes an ACCESS alert. |
| `acknowledgedAt` | Acknowledged at | dateTime | 0..1 |  |  | When the alert was acknowledged; written with acknowledgedBy. |
| `workflowInstance` | Workflow instance | string | 0..1 |  | maxLength=80 | Key of the CatalogAlertDispatch workflow instance launched for the alert (ProcessInstanceKey.format(), max 80 characters). Written by AlertTrigger together with status DISPATCHED; informational (trace to the workflow and the Connectors run). |
| `feedback` | Your answer | string | 0..1 |  | maxLength=40; Values: `EXPECTED` (Expected (widen the band)), `REAL_ISSUE` (Real issue (keep the band)) | For a volume or freshness anomaly: what the catalog learns from. |
| `dqIssue` | Ticket | string | 0..1 |  | Foreign key → /root/DQIssue | Ticket the alert is about, when DQOperations opened one for the failing rule. |

### Table `TagSuggestion` — Tag suggestions

*Schema description:* Tags proposed by the automatic classification, waiting for a steward unless the tag auto-applies. ACCEPTED applies the tag to the column; REJECTED on an accepted or applied suggestion removes it again; a rejection is remembered and the tag is not proposed again unless the confidence rises clearly.

**Purpose.** A classification tag (e-mail, IBAN, salary, personal data...) proposed for a column by the automatic classification, with its origin, confidence and masked evidence. It waits for a steward unless the tag auto-applies; accepting it applies the tag to the column, rejecting an accepted or applied one takes the tag back. Rejected suggestions are kept as a memory so the same tag is not proposed again unless the confidence rises clearly.

**Life cycle.** Created by Tagging.write, called from ColumnSampleTrigger (Tagging.classify: REGEX candidates from the tags' detectionPattern on the sampled values, NAME candidates from a column-name vocabulary) and from the background language-model pass LlmTagging (origin LLM, always PENDING, runs only when an llm connector is configured in TaggingSettings or -Debx.catalog.llm.connector). Tagging.write skips a tag the column already has, a tag with an open (non-rejected) suggestion, and a previously rejected tag whose new confidence is below the strongest rejection + resuggestDelta (default 20). A tag suggested again after a rejection reopens the rejected row (status back to PENDING, decision fields cleared, the rejection told in the evidence) instead of adding one. Created (or rewritten, when a row of the same column and tag exists) also by TagReviews.createFromModel when a steward decides on on-demand model proposals in the tag review (ACCEPTED, PENDING or REJECTED). A glossary term carrying the tag (GlossaryLinks) turns a rejected row into its own (origin TERM, APPLIED) and settles a PENDING one (ACCEPTED). Updated by the tag review (TagReviewUserService -> TagReviews.decide / decideProposals) or by direct record edits. TagSuggestionTrigger: after create of a PENDING row, or after a modify that sets a row back to PENDING (reopened), opens the CatalogTagReview workflow of the asset when none is running (TagReviews.ensureReview); before modify to ACCEPTED/REJECTED stamps decidedAt, decidedBy and onBehalfOf; after modify applies (ACCEPTED) or takes back (REJECTED from ACCEPTED/APPLIED) the tag. Tagging.withdrawStale deletes the PENDING NAME suggestions of a column whose name no longer suggests the tag, and GlossaryLinks.removeTags deletes the TERM rows of a column that leaves its term. Decided suggestions are never deleted (the rejection memory depends on them), and Retention does not purge the table.

**Identification.** Primary key: (column, tag) (audit D-07; no integer id): one row per column and tag whatever its history; a re-suggestion after a rejection reopens that row. Default label: '<column>: <tag> (<status>)'. Record form: CatalogForm (suggestion and decision sections, evidence); suggestion tabs on Column and Tag forms with pending counters.

**Statuses.** Created as PENDING (review needed) or APPLIED (auto-applied: tag.autoApply, origin REGEX, confidence >= tag.detectionThreshold (default 80) and never rejected before; decidedBy 'catalog') - on-demand model decisions can also create ACCEPTED or REJECTED directly. PENDING -> ACCEPTED (steward accepts): trigger applies the tag (column tags, PERSONAL_DATA umbrella for the personal-data family, column and asset sensitivity raised). PENDING -> REJECTED (steward rejects): decision recorded, remembered for re-suggestion. REJECTED -> PENDING when the tag is suggested again with a clearly higher confidence (the same row, reopened). ACCEPTED or APPLIED -> REJECTED: trigger calls Tagging.unapply (tag removed unless another accepted/applied suggestion still carries it; sensitivity lowered to the highest remaining). Accepting an APPLIED or already-ACCEPTED suggestion is a no-op in TagReviews.decide. Each change to ACCEPTED/REJECTED stamps decidedAt/decidedBy/onBehalfOf. The CatalogTagReview workflow ends when no PENDING suggestion is left for the asset (TagReviewBean).

**Form and rights.** Record form `CatalogForm`: the home tab with the fields only. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with STEWARD, rows created with STEWARD, deleted with STEWARD.

**Technical properties.** path `/root/TagSuggestion`; primary key `/column`, `/tag`; record label `${./column}: ${./tag} (${./status})`; record form `CatalogForm`; trigger `TagSuggestionTrigger`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `column` | Column | string | 1..1 |  | Foreign key → /root/Column | Foreign key to Column (mandatory), first part of the primary key: the column the tag is proposed for. Its asset determines which tag review (and which steward) handles the suggestion. |
| `tag` | Tag | string | 1..1 |  | Foreign key → /root/Tag | Foreign key to Tag (mandatory), second part of the primary key: the proposed tag code. The tag's autoApply, detectionThreshold, family (PERSONAL_DATA umbrella) and sensitivity drive auto-application and what applying or taking back does to the column. |
| `origin` | Origin | string | 0..1 | `REGEX` | maxLength=40; Values: `REGEX` (Pattern on sampled values), `LLM` (Language model), `DICTIONARY` (Exact value dictionary), `NAME` (Column name), `MANUAL` (Manual), `TERM` (Carried by the glossary term) | What produced the suggestion. Values: REGEX (the tag's detection pattern matched sampled values), LLM (language model), DICTIONARY (a sampled value is in the tag's exact-value dictionary), NAME (the column name matches a name hint of the tag), MANUAL (manual), TERM (the glossary term of the column carries the tag; written APPLIED by GlossaryLinks). Schema default REGEX. Written by Tagging.write and TagReviews.createFromModel; no code writes MANUAL (the review page shows an empty origin as Manual). Only REGEX suggestions can auto-apply. |
| `confidence` | Confidence (0-100) | int | 0..1 |  |  | Confidence 0-100. REGEX: the percentage of non-empty sampled values matching the pattern (a candidate needs at least one match and a rate of at least half the tag's threshold). NAME: 60, or a REGEX candidate's rate + 10 (max 100) when the name also matches. LLM: the model's confidence, clamped 0-100 (the background pass drops answers below its minimum confidence). Compared with the tag's detectionThreshold for auto-apply and with the strongest rejection (+ resuggestDelta, default 20) for re-suggestion. |
| `evidence` | Evidence | text | 0..1 |  | maxLength=2000 | Why the tag was proposed, never containing raw values (max 2000 characters): e.g. '85% of 100 sampled values match the pattern; e.g. j***@c***.com' (examples masked by Tagging.mask), 'column name contains "email"', or the model's reason ('(asked on demand by <user>)' for on-demand proposals). A re-suggestion after a rejection is prefixed 'Suggested again: rejected on <date> by <user> at X% confidence, now Y%.' |
| `status` | Status | string | 0..1 | `PENDING` | maxLength=40; Values: `PENDING` (Pending review), `ACCEPTED` (Accepted), `REJECTED` (Rejected), `APPLIED` (Applied automatically) | Review state. Values: PENDING (pending review), ACCEPTED (accepted by a steward, tag applied), REJECTED (rejected; kept as memory), APPLIED (applied automatically). Schema default PENDING. See statusMachine for the transitions and trigger effects. |
| `suggestedAt` | Suggested at | dateTime | 0..1 |  |  | Creation time, set to now by Tagging.write and TagReviews.createFromModel; sorts the suggestion lists (most recent first). |
| `decidedBy` | Decided by | string | 0..1 |  | maxLength=120 | User id of whoever took the decision (max 120 characters). Stamped by TagSuggestionTrigger with the session user when the status becomes ACCEPTED or REJECTED; set to 'catalog' for auto-applied suggestions and to the deciding user for decided on-demand model proposals. Quoted in the evidence of a later re-suggestion. |
| `onBehalfOf` | On behalf of | string | 0..1 |  | Foreign key → /root/Person | Foreign key to Person: the responsible steward (or owner) the decision stands for when someone else took it, e.g. the governance profile for a steward without EBX access. Computed by Stewardship.onBehalfOf against the tag-review responsible (asset steward, else asset owner, else domain steward, else domain owner): empty when nobody is responsible, when the decider is that person or acts for them, else the person's code. Written by TagSuggestionTrigger at decision time and by TagReviews.createFromModel. |
| `decidedAt` | Decided at | dateTime | 0..1 |  |  | When the decision was taken. Stamped to now by TagSuggestionTrigger when the status becomes ACCEPTED or REJECTED (if empty or the status actually changes); set at creation for auto-applied and decided on-demand suggestions. Quoted in re-suggestion evidence. |
| `decisionComment` | Decision comment | text | 0..1 |  | maxLength=1000 | Why the suggestion was accepted or rejected, entered in the tag review (trimmed, max 1000 characters). Written by TagReviews.decide / decideProposals; optional. |

### Table `TermSuggestion` — Term suggestions

*Schema description:* Glossary terms proposed for a column (its name, a tag the term carries, or the language model), never applied without a person. ACCEPTED links the column to the term (and gives it the tags the term carries); REJECTED on an accepted suggestion unlinks it; a rejection is remembered and the term is not proposed again unless the confidence rises clearly.

**Purpose.** A glossary term proposed for a column, decided by a person. Accepting it links the column to the term; the term is never linked automatically.

**Life cycle.** Created by GlossaryMatching.write: from the column name or business name (origin NAME), from a tag the column carries or has pending that the term carries (TAG), or from the language-model pass GlossaryLlm (LLM). GlossaryMatching runs after each classification of a column (Tagging, after sampling), when a term is created or its label, synonyms or tags change (GlossaryTermTrigger, a sweep of the catalog), and through POST /v1/glossary/suggestions. Decided in the asset review (TagReview) and the glossary review (GlossaryReview) through GlossaryReviews. TermSuggestionTrigger: ACCEPTED links the column to the term, REJECTED on an accepted row unlinks it, and both stamp decidedBy and decidedAt. When a column gets a term (GlossaryLinks), its other pending suggestions become SUPERSEDED. Deleted by KeyMigration.sweepOnce at each start when the column is gone, and by Retention when SUPERSEDED (termSuggestionDays or ebx.catalog.retention.days, off unless set).

**Identification.** Primary key `/id` (auto-increment int). Record label `${./column}: ${./term} (${./status})`.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields only. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with STEWARD, rows created with STEWARD, deleted with STEWARD.

**Technical properties.** path `/root/TermSuggestion`; primary key `/id`; record label `${./column}: ${./term} (${./status})`; record form `CatalogForm`; trigger `TermSuggestionTrigger`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `id` | Id | id (int) | 1..1 |  | autoIncrement | Technical key assigned by EBX (auto-increment). |
| `column` | Column | string | 1..1 |  | Foreign key → /root/Column | The column the term is proposed for. Mandatory. A suggestion whose column is gone is deleted at the next start (KeyMigration.sweepOnce). |
| `term` | Glossary term | string | 1..1 |  | Foreign key → /root/GlossaryTerm | The glossary term proposed. Mandatory. DEPRECATED terms are never proposed. |
| `origin` | Origin | string | 0..1 | `NAME` | maxLength=40; Values: `NAME` (Column name is the term or a synonym), `TAG` (Tag carried by the term), `LLM` (Language model), `MANUAL` (Manual) | What produced the suggestion: NAME (column name or business name matches the label or a synonym), TAG (the column carries or has pending a tag the term carries), LLM (language model, GlossaryLlm), MANUAL. Default NAME. No code writes MANUAL. |
| `confidence` | Confidence (0-100) | int | 0..1 |  |  | Confidence 0-100 given by GlossaryMatching (65 for the label, 60 for a synonym, 70 when the business name says it, 50 for label plus an identifier word, 75 or 55 for a tag; both kinds together: the stronger plus 10, at most 90) or by the language model. |
| `evidence` | Evidence | text | 0..1 |  | maxLength=2000 | Why the term is proposed, in words. |
| `status` | Status | string | 0..1 | `PENDING` | maxLength=40; Values: `PENDING` (Pending review), `ACCEPTED` (Accepted), `REJECTED` (Rejected), `SUPERSEDED` (Superseded (another term was chosen)) | PENDING (default), ACCEPTED (the column is linked to the term), REJECTED, or SUPERSEDED (the column got another term). Set by the reviews and by GlossaryLinks; a rejected term comes back only when its confidence rises by the resuggest delta. |
| `suggestedAt` | Suggested at | dateTime | 0..1 |  |  | When the suggestion was written. Written by GlossaryMatching. |
| `decidedBy` | Decided by | string | 0..1 |  | maxLength=120 | Who decided. Stamped by TermSuggestionTrigger on ACCEPTED, REJECTED and SUPERSEDED. |
| `decidedAt` | Decided at | dateTime | 0..1 |  |  | When it was decided. Stamped by TermSuggestionTrigger. |
| `decisionComment` | Decision comment | text | 0..1 |  | maxLength=1000 | Comment given with the decision in the review. |

### Table `ColumnSample` — Column samples

*Schema description:* Transient landing table of the sample flow: sampled values of a column, classified by the tag patterns then blanked.

**Purpose.** Transient landing table of the sample flow: a sample of the values of one text column, used only to run the automatic classification. As soon as the values arrive they are classified into TagSuggestion rows and blanked, so the catalog never keeps raw data. What stays is the sample date, its size, a processed flag and a one-line summary of the classification.

**Life cycle.** Written by the Connectors INBOUND flow 'Catalog sample: <source>' (operation sample, created by CatalogFlows.ensure for non-BI sources whose connector offers sample), with key predicate columnKey (one row per column, overwritten at each run), input limit=100 values per table and run-time input tables. Runs on schedule, from the Connectors run service, or through the CatalogSample workflow launched by the on-demand language-model pass of the tag review. ColumnSampleTrigger (after create, and after a modify of values): if values are present it classifies them (Tagging.classify, which also keeps the values in memory for the on-demand model pass via LlmTagging.remember), then sets values to empty, processed to true and summary. Retention deletes processed samples older than columnSampleDays or ebx.catalog.retention.days (off unless set).

**Identification.** Primary key: id (auto-increment integer). Business identity: columnKey (the sample flow's key predicate). Default label: '<columnKey>'. Record form: CatalogForm (identity section, content with values and summary); samples tab on the Column form.

**Statuses.** none as an enumeration; processed acts as a two-state flag: the sample flow writes processed=false with fresh values, ColumnSampleTrigger sets processed=true while blanking the values in the same transaction.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields only. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with ADMINISTER, deleted with ADMINISTER.

**Technical properties.** path `/root/ColumnSample`; primary key `/id`; record label `${./columnKey}`; record form `CatalogForm`; trigger `ColumnSampleTrigger`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `id` | Id | id (int) | 1..1 |  | autoIncrement | Technical identifier generated by ON EBX (auto-increment). |
| `columnKey` | Column key | string | 1..1 |  | maxLength=820 | Business key of the sampled column, '<assetKey>.<column name>' (mandatory, max 820 characters), written by the sample flow; key predicate of the flow, so each run rewrites the column's single sample row. |
| `column` | Column | string | 0..1 |  | Foreign key → /root/Column | Foreign key to Column, resolved by the sample flow with lookup(/root/Column,./columnKey,./columnKey). When empty (column not scanned yet) ColumnSampleTrigger skips classification and writes the summary 'column not found in the catalog (scan the source first)'. |
| `asset` | Asset | string | 0..1 |  | Foreign key → /root/Asset | Foreign key to Asset, resolved by the sample flow with lookup(/root/Asset,./assetKey,./assetKey). Informational (form). |
| `sampledAt` | Sampled at | dateTime | 0..1 |  |  | When the sample was taken, from the connector. Sorts the samples tab of the column. |
| `sampleSize` | Sample size | int | 0..1 |  |  | Number of records read to build the sample, from the connector. Informational. |
| `values` | Sampled values | text | 0..1 |  | maxLength=20000 | The sampled values, one per line (max 20000 characters), written by the sample flow from the connector's valuesText. BLANKED (set to empty) by ColumnSampleTrigger right after classification: the catalog never keeps raw values. A modify that leaves values empty does nothing; rewriting values re-runs the classification. |
| `processed` | Processed? | boolean | 0..1 | `false` |  | Whether the sample has been classified. Schema default false; the sample flow writes constant(false); ColumnSampleTrigger sets true when it blanks the values. |
| `summary` | Classification summary | string | 0..1 |  | maxLength=1000 | One-line result of the classification (max 1000 characters, cut by the trigger), e.g. '3 suggestion(s), 1 applied automatically', ', 2 rejected before and not proposed again', 'no new suggestion; queued for the language model', or the column-not-found message. Written by ColumnSampleTrigger. |

### Table `DataProduct` — Data products

*Schema description:* What the marketplace shows: a finished product with an owner, an SLA and a trust score, not raw tables.

**Purpose.** What the data marketplace shows: a finished data product (a set of tables, views or dashboards) with an accountable owner, a technical expert, a refresh commitment and a trust score, rather than raw tables. Consumers browse products and request access to them. A product's freshness and trust score are derived from its member assets.

**Life cycle.** Created by the product wizard (ProductWizard, owner right: status DRAFT or PUBLISHED, with one TABLE output port and, when a member comes from an EBX source, a NATIVE port), by hand by data owners, or by the demo seeds (seed_products.py, seed_more.py); no module code deletes products. CatalogJobs can draft usageQuestions and usageLimitations with the language model (usageStatus DRAFT until the owner checks them); DQEngine writes the data quality roll-up. Freshness.products moves lastRefreshedAt forward each time a member asset's lastRefreshedAt moves (OpenLineage COMPLETE events, completed jobs). trustScore is an osd:function (ProductTrustScoreFunction) that returns the stored score (trustScoreStored), computed by TrustScoreStore when a member asset's score changes and by TrustScoreRefreshTask (2.9). The DataMarketplace user service (MarketplaceUserService) lists all products regardless of status and creates AccessRequest rows for them; Stewardship.forAccessRequest uses the product owner and domain to route requests.

**Identification.** Primary key: code (string, max 60, typed by the user). Default label: '<name>'. Record form: CatalogForm (identity, people, health and members sections; score badge from trustScore).

**Statuses.** status DRAFT (default), PUBLISHED or DEPRECATED, set at creation by the product wizard, then changed only by hand; no trigger or workflow moves it and nothing blocks access requests on a DRAFT or DEPRECATED product. The marketplace lists every product and shows a status chip when it is not PUBLISHED.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields, then the tabs Member assets, Access requests, Output ports, Data quality. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with OWN, rows created with OWN, deleted with OWN.

**Technical properties.** path `/root/DataProduct`; primary key `/code`; record label `${./name}`; record form `CatalogForm`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `code` | Code | string | 1..1 |  | maxLength=60 | Business identifier of the product, typed by the owner (mandatory, max 60 characters); primary key referenced by AccessRequest.dataProduct. Used as name fallback in the marketplace. |
| `name` | Name | string | 1..1 |  | maxLength=255 | Display name of the product (mandatory, max 255 characters); record label, marketplace card title, and shown on the anonymous approval page and in access-request descriptions. |
| `description` | Description | text | 0..1 |  | maxLength=4000 | What the product contains and is for (max 4000 characters). Shown in the marketplace. An empty description costs the product 10 trust-score points. |
| `domain` | Domain | string | 0..1 |  | Foreign key → /root/Domain | Foreign key to Domain: the business domain of the product. Shown in the marketplace; used by access-request routing to find the domain owner when the requested asset has no domain. |
| `owner` | Data owner | string | 0..1 |  | Foreign key → /root/Person | Foreign key to Person: the data owner accountable for the product. Second level of access-request approval (asset owner, else product owner, else domain owner). An empty owner costs the product 10 trust-score points. Shown in the marketplace and on the Person form. |
| `technicalExpert` | Technical expert | string | 0..1 |  | Foreign key → /root/Person | Foreign key to Person: who to ask about how the product is built. Informational (form; the Person form lists products where the person is owner or technical expert). |
| `assets` | Assets | string | 0..n |  | Foreign key → /root/Asset | Foreign keys to Asset (multi-valued): the tables, views or dashboards that make up the product. Drives the trust score (average of the members' Asset trust scores), lastRefreshedAt (latest member refresh), the Members tab, and, for an access request on the product without an asset, the first member asset decides the source whose grant and revoke statements are run. |
| `refreshFrequency` | Refresh frequency | string | 0..1 | `UNKNOWN` | maxLength=40; Values: `REALTIME` (Real time), `HOURLY` (Hourly), `DAILY` (Daily), `WEEKLY` (Weekly), `MONTHLY` (Monthly), `ON_DEMAND` (On demand), `UNKNOWN` (Unknown) | Declared refresh cadence. Values: REALTIME, HOURLY, DAILY, WEEKLY, MONTHLY, ON_DEMAND, UNKNOWN. Schema default UNKNOWN. Shown in the marketplace combined with the SLA text (UNKNOWN shows nothing). Not used in the product trust score (asset frequencies are used at asset level). |
| `slaDescription` | SLA | string | 0..1 |  | maxLength=500 | Service-level commitment in free text (max 500 characters), e.g. 'available by 7:00 on business days'. Shown in the marketplace after the refresh frequency. |
| `lastRefreshedAt` | Last refreshed | dateTime | 0..1 |  |  | Latest refresh among the member assets. Written by Freshness.products whenever a member asset's lastRefreshedAt moves forward (only ever forward, so a late event never makes the product look older); never needs typing. Used by the marketplace's 'recently refreshed' ordering. |
| `trustScore` | Trust score (0-100) | int | 0..1 |  | Computed (function ProductTrustScoreFunction) | Trust score 0-100 (osd:function ProductTrustScoreFunction). Since audit D2-03 it returns the stored figure (trustScoreStored), empty until the first computation: the integer average of the stored scores of the member assets that exist, minus 10 without a description, minus 10 without an owner, minus 10 when an ACTIVE port that is not NATIVE is late or never run, clamped to 0-100; 0 when the product has no assets. Computed by TrustScoreStore. Shown as the score badge and in the marketplace. |
| `trustScoreStored` | Trust score (stored) | int | 0..1 |  |  | The trust score as the module last computed it (audit D2-03), from the stored scores of the member assets. Empty until the first computation. |
| `trustScoreAt` | Trust score computed at | dateTime | 0..1 |  |  | When the stored trust score was computed. |
| `tags` | Tags | string | 0..n |  | Foreign key → /root/Tag | Foreign keys to Tag (multi-valued): tags of the product itself (e.g. a domain or a classification). Displayed in the marketplace; not applied or read by the classification logic. |
| `status` | Status | string | 0..1 | `DRAFT` | maxLength=40; Values: `DRAFT` (Draft), `PUBLISHED` (Published), `DEPRECATED` (Deprecated) | Publication state. Values: DRAFT (default), PUBLISHED, DEPRECATED. Set by hand; the marketplace shows a chip for non-published products but does not hide them. |
| `url` | Documentation URL | string | 0..1 |  | maxLength=1000 | Link to the product documentation (max 1000 characters). Displayed on the form only; not read by module code. |
| `usageQuestions` | Questions it answers | string | 0..n |  | maxLength=300 | Business questions this product is meant to answer, one per line, written the way people ask them ("Which customers ordered in the last 30 days?"). |
| `usageLimitations` | Limits and caveats | text | 0..1 |  | maxLength=4000 | What the product does not cover or must not be used for: scope, known gaps, lag, grain, definitions that differ from other sources. |
| `usageStatus` | Usage guidance status | string | 0..1 |  | maxLength=40; Values: `DRAFT` (Draft (proposed, to be checked)), `APPROVED` (Approved by the owner) | DRAFT when the questions and limits were proposed (by the language model or anyone) and not yet checked by the owner; APPROVED once checked. Agents are told which. |
| `accessRequests` | Access requests | string | 0..0 |  | Association (inverse of /root/AccessRequest/dataProduct) | Association (inverse of AccessRequest.dataProduct): the access requests made on this product. Not stored; shown in the Access requests tab with request and pending-request counters. |
| `outputPorts` | Output ports | string | 0..0 |  | Association (inverse of /root/OutputPort/dataProduct) | Read-only association listing the output ports of the product (inverse of /root/OutputPort/dataProduct). Computed by EBX, never stored. |
| `dqScore` | Data quality score (%) | decimal | 0..1 |  |  | Weighted average of the latest scores of the quality rules of this product (all its member assets) (criticality weights: low 1, medium 2, high 3, critical 5). Empty: no rule has run. |
| `dqStatus` | Data quality status | string | 0..1 |  | maxLength=40; Values: `GOOD` (Good (meets target)), `ACCEPTABLE` (Acceptable (below target)), `BAD` (Bad (below acceptable)), `NOT_RUN` (Not run yet), `ERROR` (Could not run) | Worst status of its rules that matter: BAD if a high or critical rule is below its acceptable threshold. |
| `dqRuleCount` | Quality rules | int | 0..1 |  |  | Number of rules with a score that the roll-up counted. Written by DQEngine with the score; 0 when no rule has a score. |
| `dqDimensions` | Scores by dimension (JSON) | text | 0..1 |  | maxLength=4000 | {"COMPLETENESS": 98.5, ...}: written with the score. |
| `dqUpdatedAt` | Quality score updated at | dateTime | 0..1 |  |  | When DQEngine last wrote the score. Each write also writes the score of the day in DQScoreSnapshot. |

### Table `AccessRequest` — Access requests

*Schema description:* The "Request access" button: who asked, for what, for how long, and what happened. Creating a request launches the approval workflow; approval runs the grant statement of the source through ebx-connectors.

**Purpose.** The trace of a 'Request access' click in the marketplace: who asked for which asset or data product, why, for how long, who decided and what happened. Creating a request launches the approval workflow, routed to the data owner (EBX user, EBX role, governance profile on their behalf, or a signed link by e-mail). Approval runs the source's grant statement through ebx-connectors, and a scheduled task revokes the access when its duration is over.

**Life cycle.** Created by the DataMarketplace user service (MarketplaceUserService.createRequest: requester, asset and/or product, optionally an output port, purpose, reason, duration, PENDING) or by hand. AccessRequestTrigger refuses a request filed for someone else by anyone but an administrator (requestedBy then names the administrator) and an account (dbUser) that is not a plain identifier; a request whose workflow cannot be launched becomes NOT_ROUTED, with the cause in its decision comment, and setting it back to PENDING routes it again. Once a request leaves PENDING, the ACCESS alerts that asked for its decision are acknowledged. AccessRequestTrigger: before create defaults requestedAt, dbUser and status PENDING; after create of a PENDING request launches the publication -Debx.catalog.accessWorkflow (default CatalogAccessRequest) and stores workflowInstance (a failed launch is only logged); before modify stamps grantedAt/revokeAt or revokedAt when status is set by hand to GRANTED, REVOKED or EXPIRED. Workflow CatalogAccessRequest: AccessRouteBean records approver and approvalRoute (and an ACCESS alert for an owner without EBX access); route EXTERNAL_LINK -> ExternalApprovalWaitTask (ExternalApprovals.open records externalResumeId/externalLinkExpiresAt and alerts the owner with the link; answered through ApprovalResource GET/POST /ebx-data-catalog/rest/v1/approvals/<token>, or on the owner's behalf through POST .../approvals/requests/<id>/decision) ; other routes -> user task (AccessApprovalUserTask allocates/offers the work item). Then AccessRequestStatusBean APPROVED -> ConnectorScriptTaskBean runs mapping 'Catalog access grant: <source>' -> GRANTED or FAILED; refusal -> REJECTED. AccessRevocationTask (Task scheduler) launches CatalogAccessRevoke for GRANTED requests whose revokeAt is past (stamping revocationLaunchedAt, and launching again only after its retryMinutes, default one day, while the request stays GRANTED): mapping 'Catalog access revoke: <source>' -> REVOKED or FAILED. No module code deletes requests.

**Identification.** Primary key: id (auto-increment integer). Default label: '<requester> -> <asset><dataProduct> (<status>)'. Work items and alerts use AccessRequests.label: '<requester> -> <asset qualified name>'. Record form: CatalogForm (request, reason, decision, routing and access sections); tabs on Asset, DataProduct and Person (approvals) forms.

**Statuses.** PENDING (default; set by the marketplace and by the trigger); NOT_ROUTED when the approval workflow could not be launched (back to PENDING by hand to route it again). PENDING -> APPROVED by AccessRequestStatusBean after the owner (or someone on their behalf) accepts the user task or answers APPROVED through the link; -> REJECTED by AccessRequestStatusBean after a refusal (user task rejected, link answer REJECTED, or an administrator forcing the wait step without an answer). APPROVED -> GRANTED when the Connectors grant step returns status OK (grantedAt = now, revokeAt = now + durationDays); APPROVED -> FAILED otherwise (connector report stored as decisionComment). GRANTED -> REVOKED when the scheduled AccessRevocationTask finds revokeAt past and CatalogAccessRevoke's revoke step returns OK (revokedAt = now); GRANTED -> FAILED when that revoke step fails (the request then no longer matches the GRANTED filter and is not retried). EXPIRED is not set by any workflow: only by hand (the trigger then stamps revokedAt). Setting GRANTED/REVOKED/EXPIRED by hand also gets the timestamps from AccessRequestTrigger. Only PENDING requests accept a link answer.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields only. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with CONSUME, deleted with ADMINISTER.

**Technical properties.** path `/root/AccessRequest`; primary key `/id`; record label `${./requester} → ${./asset}${./dataProduct} (${./status})`; record form `CatalogForm`; trigger `AccessRequestTrigger`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `id` | Id | id (int) | 1..1 |  | autoIncrement | Technical identifier generated by ON EBX (auto-increment); passed to the workflows as requestId, used in the xpath /root/AccessRequest[./id=<id>] and signed in the approval-link token. |
| `requester` | Requester | string | 1..1 |  | maxLength=120 | Who asks for access (mandatory, max 120 characters): the value typed in the marketplace form, else the session user id. Basis of the default dbUser, of the work-item and alert label, and passed to the approval workflow. |
| `requestedBy` | Filed by | string | 0..1 |  | maxLength=120 | The EBX user who filed the request on behalf of the requester; empty when the requester filed it. Only an administrator files a request for someone else. |
| `dbUser` | Account to grant | string | 0..1 |  | maxLength=120; pattern=`[A-Za-z0-9_$]+` | The database or platform account that receives the access (max 120 characters), used as ${user} in the source's grant and revoke statements (${./dbUser}). If empty at creation, AccessRequestTrigger derives it from the requester: the part before '@', every run of non-alphanumeric characters replaced by '_', leading/trailing '_' removed, upper-cased (marie.martin@corp.example -> MARIE_MARTIN); empty if nothing remains. |
| `asset` | Asset | string | 0..1 |  | Foreign key → /root/Asset | Foreign key to Asset: the requested asset. The marketplace requires an asset or a product. It resolves ${asset} (qualified name) in the grant/revoke SQL, selects the source (and thus the 'Catalog access grant/revoke: <source>' mappings), and its owner is the first approver candidate. When empty, the first member asset of dataProduct is used. |
| `dataProduct` | Data product | string | 0..1 |  | Foreign key → /root/DataProduct | Foreign key to DataProduct: the requested product. When the request has no asset, the product's first member asset stands for it (source, SQL); the product owner is the second approver candidate and its domain is used when the asset has none. Shown on the approval page. |
| `outputPort` | Output port | string | 0..1 |  | Foreign key → /root/OutputPort | The channel (output port) access is requested on; when set, the grant goes to its target platform instead of the asset's own source. |
| `purpose` | Purpose | string | 0..1 | `ANALYTICS` | maxLength=40; Values: `ANALYTICS` (Analysis), `REPORTING` (Reporting), `ML` (Machine learning), `OPERATIONS` (Operations), `AUDIT` (Audit), `OTHER` (Other) | Declared use of the data. Values: ANALYTICS (Analysis), REPORTING, ML (Machine learning), OPERATIONS, AUDIT, OTHER. Schema default ANALYTICS, and the marketplace writes ANALYTICS when none is chosen. Shown to the approver (work item record, approval page, alert text); not used for routing. |
| `reason` | Reason | text | 1..1 |  | maxLength=2000 | Why access is needed, e.g. 'Q3 marketing analysis' (mandatory, max 2000 characters); the marketplace refuses a request without it. Shown to the approver. |
| `durationDays` | Duration (days) | int | 0..1 | `90` |  | Requested access duration in days. Schema default 90; the marketplace stores the typed number (at least 1), else 90. At GRANTED, revokeAt = grant time + durationDays (90 when empty or not positive). Shown on the approval page. |
| `requestedAt` | Requested at | dateTime | 0..1 |  |  | When the request was made: set to now by the marketplace, or by AccessRequestTrigger when empty at creation. Sorts the request tabs. |
| `status` | Status | string | 0..1 | `PENDING` | maxLength=40; Values: `PENDING` (Pending approval), `NOT_ROUTED` (Not routed (no approval workflow)), `APPROVED` (Approved), `REJECTED` (Rejected), `GRANTED` (Granted (access open)), `REVOKED` (Revoked), `EXPIRED` (Expired), `FAILED` (Grant failed) | Life-cycle state. Values: PENDING (pending approval), APPROVED, REJECTED, GRANTED (access open), REVOKED, EXPIRED, FAILED (grant failed; also used when a revoke fails). Schema default PENDING. Transitions and writers are listed in statusMachine; each is applied with its timestamps by AccessRequests.transition. NOT_ROUTED (set by AccessRequestTrigger when the approval workflow could not be launched; set back to PENDING to route the request again). |
| `decidedBy` | Decided by | string | 0..1 |  | maxLength=120 | Who decided (max 120 characters). Written by AccessRequestStatusBean at APPROVED/REJECTED: the decidedBy parameter when given (link answer: the approver's Person code; on-behalf REST answer: the calling user id), else the user of the most recently completed work item of the workflow instance, else the workflow session user. |
| `decidedAt` | Decided at | dateTime | 0..1 |  |  | When the request was approved or rejected: set to now by AccessRequests.transition at APPROVED/REJECTED. |
| `decisionComment` | Decision comment | text | 0..1 |  | maxLength=2000 | Comment on the decision (max 2000 characters). At APPROVED/REJECTED: the comment parameter (link or on-behalf answer), else the last completed work item's comment (the user task requires a comment to refuse). At FAILED: replaced by the connector report of the failed grant or revoke step. |
| `approver` | Approver | string | 0..1 |  | Foreign key → /root/Person | Foreign key to Person: the data owner who must decide, set when the request is routed by AccessRouteBean (and again by ExternalApprovals.open): owner of the asset, else of the data product, else of the domain; empty when that owner code has no Person record. Signed into the approval-link token and named on the approval page; the Person form lists requests awaiting them. |
| `approvalRoute` | Approval route | string | 0..1 |  | maxLength=40; Values: `EBX_USER` (Task allocated to the approver), `EBX_ROLE` (Task offered to the approver's role), `ON_BEHALF` (Task offered to the governance profile, on behalf of the approver), `EXTERNAL_LINK` (Waiting for the approver through a signed link), `NO_APPROVER` (No approver: task offered to the governance profile) | How the decision is obtained, set by AccessRouteBean. Values: EBX_USER (the owner's EBX user exists: task allocated to them, re-allocatable by the governance profile), EBX_ROLE (the owner maps to an EBX role: task offered to that role), ON_BEHALF (owner without usable EBX access: task offered to the governance profile of GovernanceSettings, and an ACCESS alert tells the owner when notifications are on), EXTERNAL_LINK (instead of ON_BEHALF when GovernanceSettings enables approval links, a link secret exists and the owner has an e-mail: the workflow waits for the signed link), NO_APPROVER (no owner at any level: task offered to the governance profile). The workflow condition 'Approval link?' tests EXTERNAL_LINK. |
| `onBehalfOf` | On behalf of | string | 0..1 |  | Foreign key → /root/Person | Foreign key to Person: the approver, when the decision was taken by someone else (governance profile member, administrator). Written by AccessRequestStatusBean at APPROVED/REJECTED via Stewardship.onBehalfOf: empty when the approver has no Person record, when the decider is the approver's code (link answer) or acts for them in EBX; otherwise the approver's code. |
| `externalLinkExpiresAt` | Approval link expires at | dateTime | 0..1 |  |  | Expiry of the signed approval link: link creation time + GovernanceSettings linkValidityDays (default 7, clamped 1-90), written by ExternalApprovals.open. After it the link page answers 'Link expired' (HTTP 410) while the governance profile can still decide through the on-behalf endpoint. Cleared at the decision when the route is not EXTERNAL_LINK. |
| `externalResumeId` | Waiting step | string | 0..1 |  | maxLength=120 | Technical: resume id of the ExternalApprovalWaitTask step waiting for the answer (max 120 characters), written by ExternalApprovals.open and part of the HMAC signature of the link. Erased when an answer is taken, which makes the link single-use (any later use is 'not valid'); put back if the workflow engine refuses the resume so the answer can be given again. |
| `grantedAt` | Granted at | dateTime | 0..1 |  |  | When the access was opened: set to now by AccessRequests.transition at GRANTED (workflow step 'Mark granted', or a manual status change when empty). |
| `revokeAt` | Revoke at | dateTime | 0..1 |  |  | When the access must be closed: grant time + durationDays (90 when missing), computed at GRANTED. AccessRevocationTask launches the revocation workflow for every GRANTED request whose revokeAt is in the past. |
| `revocationLaunchedAt` | Revocation launched at | dateTime | 0..1 |  |  | Technical: when the expiry task launched the revocation workflow of this request. While the request stays granted, the task launches it again only after its retry delay. |
| `revokedAt` | Revoked at | dateTime | 0..1 |  |  | When the access was closed: set to now by AccessRequests.transition at REVOKED or EXPIRED (revocation workflow, or a manual status change when empty). |
| `grantRunId` | Grant run id | string | 0..1 |  | maxLength=120 | Intended to hold the Connectors run that executed the GRANT (max 120 characters). No module code or generated mapping writes or reads it (form display only); the grant step's run id is not copied back. |
| `workflowInstance` | Workflow instance | string | 0..1 |  | maxLength=60 | Key of the CatalogAccessRequest workflow instance launched for the request (max 60 characters), written by AccessRequestTrigger after creation; the revocation workflow's instance is not recorded. Informational trace. |

### Table `AssetView` — Page views

*Schema description:* Append-only log of every time a user opens an Asset record form. Drives the "Page visits" counter in the At a Glance panel. One row per (session, asset) pair — duplicate opens within the same session are ignored. *(The schema description is out of date: rows are written once per user, asset and day (not per session), only with the property above, and no "At a Glance" panel reads them.)*

**Purpose.** Who opened which asset, once a day per user. The usage analytics page (CatalogUsage) reads it.

**Life cycle.** Written only when -Debx.catalog.usage.recordViews=true (default false): CatalogForm calls UsageEvents.recordView when an asset form is drawn, and a row is created, with all privileges, unless one already exists for the same asset and sessionRef (login and day). Without the property nothing is written and the usage page says that views read zero. Deleted by Retention (assetViewDays or ebx.catalog.retention.activityDays, off unless set). A reader below the steward right sees only their own rows (OwnRowsAccessRule).

**Identification.** Primary key `/id` (auto-increment int). Record label `${./asset} @ ${./viewedAt}`.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields only. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with ADMINISTER, deleted with ADMINISTER.

**Technical properties.** path `/root/AssetView`; primary key `/id`; record label `${./asset} @ ${./viewedAt}`; record form `CatalogForm`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `id` | ID | id (int) | 1..1 |  | autoIncrement | Technical key assigned by EBX (auto-increment). |
| `asset` | Asset | string | 1..1 |  | Foreign key → /root/Asset | The asset opened. |
| `viewedBy` | Viewed by | string | 0..1 |  | Foreign key → /root/Person | The Person of the user, when one matches the login (People.find); empty otherwise. |
| `viewedAt` | Viewed at | dateTime | 0..1 |  |  | When the asset form was drawn. |
| `sessionRef` | Session reference | string | 0..1 |  | maxLength=200 | `<login>\|<yyyy-MM-dd>`: one row per user, asset and day. Also tells OwnRowsAccessRule whose row it is. |

### Table `AssetAuditLog` — Asset audit log

*Schema description:* Append-only field-level change log for Asset records. Written by AfterModifyOccurrenceTrigger. Powers the Activity timeline tab with named, attributed, reversible change events. *(The schema description is out of date: the log is written by AssetAuditTrigger for thirteen fields, and no Activity timeline tab reads it.)*

**Purpose.** A field-by-field log of the changes people and code make to the main fields of assets.

**Life cycle.** Written by AssetAuditTrigger inside the transaction that changes the asset: one CREATE row (field qualifiedName) when an asset is created, and one UPDATE row per changed field among businessName, description, owner, steward, technicalExpert, domain, sensitivity, status, tags, refreshFrequency, slaDescription, url and watchers when it is modified (values cut to 4000 characters). No code writes DELETE. No screen of the module reads the table. Deleted by Retention (assetAuditLogDays or ebx.catalog.retention.activityDays, off unless set).

**Identification.** Primary key `/id` (auto-increment int). Record label `${./asset} / ${./fieldPath} @ ${./changedAt}`.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields only. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with ADMINISTER, deleted with ADMINISTER.

**Technical properties.** path `/root/AssetAuditLog`; primary key `/id`; record label `${./asset} / ${./fieldPath} @ ${./changedAt}`; record form `CatalogForm`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `id` | ID | id (int) | 1..1 |  | autoIncrement | Technical key assigned by EBX (auto-increment). |
| `asset` | Asset | string | 1..1 |  | Foreign key → /root/Asset | The asset changed. |
| `changedBy` | Changed by | string | 0..1 |  | maxLength=200 | Display name of the Person of the user who saved, else the login. |
| `changedAt` | Changed at | dateTime | 0..1 |  |  | When the change was saved. |
| `fieldPath` | Field path | string | 0..1 |  | maxLength=200 | Path of the changed field, for example ./businessName (./qualifiedName for a creation). |
| `fieldLabel` | Field label | string | 0..1 |  | maxLength=200 | Label of that field. |
| `previousValue` | Previous value | text | 0..1 |  | maxLength=4000 | Value before the change, as text (empty for a creation). |
| `newValue` | New value | text | 0..1 |  | maxLength=4000 | Value after the change, as text. |
| `changeType` | Change type | string | 0..1 | `UPDATE` | maxLength=40; Values: `UPDATE` (Updated), `CREATE` (Created), `DELETE` (Deleted) | UPDATE (default) or CREATE. DELETE is never written. |

### Table `CustomAttributeDefinition` — Custom attribute definitions

*Schema description:* Catalog-only typed attribute definitions. Values are literal metadata, never expressions. Sensitivity is a designation, not per-key masking enforcement.

**Purpose.** The typed attributes an administrator allows in the customAttributes JSON of assets, columns and lineage edges. Values are plain values, never expressions; the sensitivity is a label, not masking.

**Life cycle.** Created and changed by a catalog administrator. CustomAttributeDefinitionTrigger refuses anyone else and checks the definition (CustomAttributeRegistry.definitionValues): a namespaced key, one of the four value types, an owner, at most 100 allowed values of that type, one to three entity types. Read by CustomAttributeRegistry when a customAttributes value is written (CustomAttributeValueTrigger, BulkGovernance). No code creates or deletes definitions.

**Identification.** Primary key `/key` (string, max 100). Record label `${./key}`.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields only. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with ADMINISTER, deleted with ADMINISTER. CustomAttributeDefinitionTrigger refuses any write by someone below ADMINISTER.

**Technical properties.** path `/root/CustomAttributeDefinition`; primary key `/key`; record label `${./key}`; record form `CatalogForm`; trigger `CustomAttributeDefinitionTrigger`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `key` | Namespaced key | string | 1..1 |  | maxLength=100 | Namespaced key, for example finance.costCentre: letters, digits, _ and -, at least two parts separated by dots, at most 100 characters (CustomAttributeRegistry.key). |
| `valueType` | Value type | string | 1..1 |  | maxLength=40; Values: `STRING` (String), `BOOLEAN` (Boolean), `INTEGER` (Integer), `DECIMAL` (Decimal) | Type every value must have: STRING, BOOLEAN, INTEGER or DECIMAL. |
| `allowedValues` | Allowed values (JSON array) | text | 0..1 |  | maxLength=20000 | JSON array of the allowed values (at most 100, each of the value type). Empty or []: any value of the type. |
| `entityTypes` | Applicable entity types | string | 1..n |  | maxLength=40; Values: `Asset` (Asset), `Column` (Column), `LineageEdge` (Lineage edge) | Records the attribute may be set on: Asset, Column, LineageEdge (one to three). |
| `owner` | Accountable owner | string | 1..1 |  | maxLength=200 | Who answers for the attribute (free text, mandatory). |
| `active` | Active? | boolean | 0..1 | `true` |  | Default true. An inactive definition refuses new values. |
| `sensitivity` | Sensitivity designation | string | 1..1 | `INTERNAL` | maxLength=40; Values: `PUBLIC` (Public), `INTERNAL` (Internal), `CONFIDENTIAL` (Confidential), `RESTRICTED` (Restricted) | Sensitivity of the values (PUBLIC, INTERNAL default, CONFIDENTIAL, RESTRICTED). A label only: values are not masked by it. |
| `description` | Description | text | 0..1 |  | maxLength=2000 | What the attribute means. |

### Table `Policy` — Policies

*Schema description:* Versioned catalog-only policy registry. No source enforcement. Bind exact active, currently effective versions; overlapping same-type policies require review, not automatic precedence.

**Purpose.** A register of versioned policies that tags can be bound to (Tag.policyBindings). The catalog only records and shows them: it enforces nothing in the sources.

**Life cycle.** Created and changed by a catalog administrator only (PolicyRegistryTrigger refuses everyone else, including for deletion). A binding added to a tag must name an existing ACTIVE version whose effective period includes now (TagPolicyBindingTrigger, PolicyRegistry.validateBindingChange); bindings already there are kept. The Governance policies tab of tags, assets and columns (PolicyAssociationsPane, steward right) lists the versions that apply. No code creates or deletes policies.

**Identification.** Primary key `/id` (string, max 100) + `/version` (string, max 80). Record label `${./id} (${./version})`.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields only. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with ADMINISTER, deleted with ADMINISTER. PolicyRegistryTrigger refuses any write by someone below ADMINISTER.

**Technical properties.** path `/root/Policy`; primary key `/id`, `/version`; record label `${./id} (${./version})`; record form `CatalogForm`; trigger `PolicyRegistryTrigger`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `id` | Policy ID | string | 1..1 |  | maxLength=100 | Identifier of the policy; with version, the primary key. |
| `version` | Version | string | 1..1 |  | maxLength=80 | Version of the policy. A binding names one exact version. |
| `type` | Policy type | string | 1..1 |  | maxLength=100 | Kind of policy, free text. Policies of the same type that overlap are shown for review, never ranked. |
| `owner` | Accountable owner | string | 1..1 |  | maxLength=200 | Who answers for the policy (free text, mandatory). |
| `status` | Status | string | 1..1 | `DRAFT` | maxLength=40; Values: `DRAFT` (Draft), `ACTIVE` (Active), `RETIRED` (Retired) | DRAFT (default), ACTIVE or RETIRED. Only an ACTIVE version can be bound. |
| `effectiveFrom` | Effective from | dateTime | 1..1 |  |  | Start of the period in which the version applies. Mandatory. |
| `effectiveTo` | Effective until (exclusive) | dateTime | 0..1 |  |  | End of that period, excluded; empty: no end. |
| `description` | Description | text | 0..1 |  | maxLength=4000 | What the policy says. |
| `authoritativeReference` | Authoritative reference | string | 1..1 |  | maxLength=2000 | Where the authoritative text of the policy is (a URL or a document reference). Mandatory. |

### Table `DQRuleRun` — DQ Rule Runs

*Schema description:* Automated data quality rule execution records, failure logs, and pass rates. *(The schema description says "failure logs and pass rates"; the failing records themselves are kept only as up to 50 keys (failedKeys) and in the failed-rows file.)*

**Purpose.** The record of each run of a data quality rule: what was measured, how, and with what result.

**Life cycle.** Created by DQEngine, one row per rule and run, when a run is recorded (a run refused to its runner for lack of rights is not recorded), and by DQRuleOccurrenceTrigger when a score is typed by hand on a manual or external rule. Read by the rule form (Runs and Score tabs, RuleScorePane, DQRunPane) and the Data quality tab. Deleted by Retention (dqRuleRunDays or ebx.catalog.retention.activityDays, off unless set), which keeps the newest keepProfileSnapshots runs of each rule (default 90, never below 30) whatever their age.

**Identification.** Primary key `/id` (auto-increment int). Record label `${./ruleLabel} on ${./asset} (${./status})`.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields, then the tabs Run. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with ADMINISTER, deleted with ADMINISTER.

**Technical properties.** path `/root/DQRuleRun`; primary key `/id`; record label `${./ruleLabel} on ${./asset} (${./status})`; record form `CatalogForm`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `id` | ID | id (int) | 1..1 |  | autoIncrement | Technical key assigned by EBX (auto-increment). |
| `ruleLabel` | Rule label | string | 1..1 |  | maxLength=255 | Name of the rule at the time of the run. |
| `ruleType` | Rule type | string | 1..1 | `NOT_NULL` | maxLength=40; Values: `NOT_NULL` (Mandatory (not null)), `UNIQUE` (Unique key candidate), `RANGE_CHECK` (Numeric range), `FORMAT_REGEX` (Format / regex), `ENUM_WHITELIST` (Enumeration whitelist), `STRING_MAX_LENGTH` (Maximum string length), `STRING_MIN_LENGTH` (Minimum string length), `REFERENCE_CHECK` (Value exists in a reference column), `CROSS_FIELD` (Comparison with another column), `FRESHNESS` (Date not older than), `XPATH_PREDICATE` (EBX XPath condition), `EXTERNAL` (Measured by an external tool) | Type of the rule at the time of the run (same values as DQRuleOccurrence.ruleType). |
| `asset` | Asset | string | 1..1 |  | Foreign key → /root/Asset | Asset of the rule. |
| `column` | Column | string | 0..1 |  | Foreign key → /root/Column | Column of the rule. |
| `executedAt` | Executed at | dateTime | 1..1 |  |  | When the run ended. |
| `status` | Execution status | string | 1..1 | `PASSED` | maxLength=40; Values: `PASSED` (Passed), `FAILED` (Failed), `ERROR` (Error), `SKIPPED` (Skipped) | PASSED (no failing record), FAILED, ERROR (the run could not measure) or SKIPPED (not measurable). Default PASSED. |
| `recordsEvaluated` | Records evaluated | decimal | 0..1 |  |  | Records the run read (empty on error). |
| `recordsFailed` | Records failed | decimal | 0..1 |  |  | Records that failed the rule (empty on error). |
| `passRate` | Pass rate (%) | decimal | 0..1 |  |  | Share of the evaluated records that pass, in percent; the same value as score. |
| `failureSamples` | Failure samples (JSON) | text | 0..1 |  | maxLength=20000 | Failing values kept by runs of earlier builds (JSON). DQEngine no longer writes it: it writes up to 50 keys of failing records to failedKeys. Shown to stewards and above only (RawValues). |
| `executionMessage` | Execution message | text | 0..1 |  | maxLength=4000 | What the run found, or why it failed (at most 4000 characters). |
| `triggeredAlert` | Triggered alert | string | 0..1 |  | Foreign key → /root/Alert | The DATA_QUALITY alert the run raised, if any. |
| `occurrence` | Rule occurrence | string | 0..1 |  | Foreign key → /root/DQRuleOccurrence | The rule that ran. |
| `dimension` | Dimension | string | 0..1 |  | Foreign key → /root/DQDimension | Dimension of the rule at the time of the run. |
| `method` | Measured | string | 0..1 | `PROFILE_ESTIMATE` | maxLength=40; Values: `EBX_EXACT` (Exact, every record in EBX), `PROFILE_ESTIMATE` (Estimated from the profile and samples), `EXTERNAL` (Measured by an external tool), `MANUAL` (Entered by hand), `EBX_PARTIAL` (Partial: the first records in EBX only) | How the run measured: EBX_EXACT (every record of a table of this EBX instance), PROFILE_ESTIMATE (from the latest profile), EXTERNAL (score sent by a tool), MANUAL (typed by hand), EBX_PARTIAL (a table above -Debx.catalog.dq.maxRecords, default 2,000,000, with no profile). |
| `score` | Score (%) | decimal | 0..1 |  |  | Share of the evaluated records that pass. |
| `scoreStatus` | Against target | string | 0..1 |  | maxLength=40; Values: `GOOD` (Good (meets target)), `ACCEPTABLE` (Acceptable (below target)), `BAD` (Bad (below acceptable)), `NOT_RUN` (Not run yet), `ERROR` (Could not run) | The score against the targets of the rule: GOOD (at or above target), ACCEPTABLE, BAD (below acceptable), NOT_RUN or ERROR. |
| `failedKeys` | Failing records (JSON) | text | 0..1 |  | maxLength=20000 | Primary keys of up to 50 failing records, for an EBX table (exact method). |
| `exceptionFile` | Failed rows file | string | 0..1 |  | maxLength=500 | Name of the failed-rows CSV file written by that run, when TrustSettings.dqExceptionFolder is set. |

### Table `OutputPort` — Output ports

*Schema description:* One channel that publishes a whole data product against a versioned contract, with one cut-off and one atomic commit: a Snowflake schema, an EBX-native read, or another platform.

**Purpose.** One channel that publishes a whole data product against a versioned contract: the ON EBX-native read (kind NATIVE), a platform schema such as Snowflake (TABLE), a topic, files, an API or a BI tool.

**Life cycle.** Created by the product wizard (ProductWizard: one TABLE port, PROPOSED, ON_REQUEST, and the NATIVE port when a member asset comes from an EBX source), at startup by OutputPorts.ensureNativePorts (a NATIVE port for every product with an EBX member and none yet), or by an owner. OutputPortTrigger refuses a rows cap the publisher cannot honour, stamps lastChangedBy/At when the definition changes and puts back any hand edit of the stamps the module writes. OutputPorts.launchPublication launches the workflow of the PORT_PUBLISH process (default CatalogPortPublish) and stamps lastLaunchedBy/At; PortPublishedBean writes the outcome (lastRunId, lastStatus, lastMessage, and for a real run rowsPublished, lastPublishedAt, tables). PortSlaTask raises an SLA alert for a late ACTIVE port, and republishes it when autoPublish is on (slaLaunchedAt). The status is never changed by code: activation is a decision of the owner. No code deletes ports.

**Identification.** Primary key `/id` (auto-increment int). Record label `${./code}`.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields, then the tabs Contract fields. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with OWN, rows created with OWN, deleted with OWN.

**Technical properties.** path `/root/OutputPort`; primary key `/id`; record label `${./code}`; record form `CatalogForm`; trigger `OutputPortTrigger`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `id` | Id | id (int) | 1..1 |  | autoIncrement | Technical key assigned by EBX (auto-increment). |
| `code` | Code | string | 1..1 |  | maxLength=120 | e.g. COMPANY_360.SNOWFLAKE. |
| `name` | Name | string | 0..1 |  | maxLength=120 | Display name of the port. |
| `description` | Description | text | 0..1 |  | maxLength=2000 | What the port delivers, in words. |
| `dataProduct` | Data product | string | 1..1 |  | Foreign key → /root/DataProduct | The product the port publishes. Mandatory. |
| `kind` | Kind | string | 1..1 | `TABLE` | maxLength=40; Values: `NATIVE` (Native (EBX read)), `TABLE` (Table(s)), `TOPIC` (Topic / stream), `FILE` (File), `API` (API), `BI` (BI (dashboard, report)) | NATIVE (read in ON EBX itself, authoritative), TABLE (default; tables on a platform), TOPIC, FILE, API or BI. A NATIVE port is never published nor checked for freshness. |
| `contractVersion` | Contract version | string | 0..1 | `1` | maxLength=40 | Version of the contract the port publishes (default 1); passed to the publication and stamped on the ProductField rows. |
| `targetSource` | Target platform | string | 0..1 |  | Foreign key → /root/Source | The platform receiving the product on this channel; empty for a NATIVE port. |
| `targetSchema` | Target schema | string | 0..1 |  | maxLength=255 | e.g. SNOWFLAKE_LEARNING_DB.DATA_PRODUCTS. |
| `connectorsMappings` | Connectors mappings | string | 0..1 |  | maxLength=255 | Comma-separated ids of the ebx-connectors root outbound mappings that publish this port, one table each. Free text: the two modules share no foreign key. |
| `authoritative` | Authoritative? | boolean | 0..1 | `false` |  | true only for the NATIVE port of a product: the source of truth every other port is a read-only copy of. |
| `format` | Format | string | 0..1 |  | maxLength=60 | Free text, e.g. "Snowflake tables", "Avro on Kafka". |
| `schemaUrl` | Contract schema URL | string | 0..1 |  | maxLength=500 | Where the schema of the contract is published, when it is published elsewhere. |
| `maxLagMinutes` | Maximum lag (minutes) | int | 0..1 |  |  | Empty: freshness is not checked for this port. |
| `maxRecords` | Rows per table (cap) | int | 0..1 |  |  | Most rows a publication sends for each table (1 to 200,000; the publisher caps there). Empty: the default of the module, 10,000 or -Debx.catalog.portMaxRecords. A table cut at the cap ends the publication with the status TRUNCATED, never as a plain success. |
| `autoPublish` | Publish automatically | boolean | 0..1 | `false` |  | The SLA task republishes this port when its lag approaches the maximum lag. Off: the task only raises an alert when the port is late. |
| `slaLaunchedAt` | Last automatic launch | dateTime | 0..1 |  |  | Written by the SLA task only: when it last launched a publication for this port. |
| `accessMode` | Access mode | string | 0..1 | `ON_REQUEST` | maxLength=40; Values: `OPEN` (Open), `ON_REQUEST` (On request), `RESTRICTED` (Restricted) | OPEN, ON_REQUEST (default) or RESTRICTED: how a consumer gets access to the port. |
| `status` | Status | string | 0..1 | `PROPOSED` | maxLength=40; Values: `PROPOSED` (Proposed), `ACTIVE` (Active), `DEPRECATED` (Deprecated), `RETIRED` (Retired) | PROPOSED (default), ACTIVE, DEPRECATED or RETIRED. Changed only by people. Only ACTIVE ports are watched by PortSlaTask and count in the product trust score. |
| `lastRunId` | Last run id | string | 0..1 |  | maxLength=160 | Run id of the last publication or simulation. Written by PortPublishedBean. |
| `lastPublishedAt` | Last published at | dateTime | 0..1 |  |  | Cut-off of the last successful publication. |
| `lastStatus` | Last publication status | string | 0..1 |  | maxLength=40 | Status of that run (OK, TRUNCATED when a table was cut at the cap, DRY_RUN, ERROR...). Written by PortPublishedBean. |
| `lastMessage` | Last publication message | text | 0..1 |  | maxLength=2000 | Message of that run (at most 2000 characters). Written by PortPublishedBean. |
| `rowsPublished` | Rows published | decimal | 0..1 |  |  | Rows sent by the last successful publication. Not changed by a simulation or a failed run. |
| `tables` | Tables | string | 0..1 |  | maxLength=2000 | TABLE=rows, comma-separated, from the last successful publication. |
| `freshness` | Freshness | string | 0..1 |  | maxLength=40; Values: `ON_TIME` (On time), `LATE` (Late), `NEVER_RUN` (Never run), `NOT_APPLICABLE` (Not applicable); Computed (function OutputPortFreshnessFunction) | NATIVE: not applicable. No lastPublishedAt: never run. maxLagMinutes set and exceeded: late. Else on time. |
| `lastLaunchedBy` | Last launched by | string | 0..1 |  | maxLength=120 | EBX user who launched the last publication or simulation of this port; "system" for the SLA task. Written by the module only. |
| `lastLaunchedAt` | Last launched at | dateTime | 0..1 |  |  | When that publication or simulation was launched. Written by the module only. |
| `lastChangedBy` | Definition last changed by | string | 0..1 |  | maxLength=120 | EBX user who last created the port or changed what it publishes (kind, contract version, target, mappings, cap, format, access mode, status...). Set by the module on save. |
| `lastChangedAt` | Definition last changed at | dateTime | 0..1 |  |  | When that change was saved. Set by the module on save. |
| `fields` | Contract fields | string | 0..0 |  | Association (inverse of /root/ProductField/outputPort) | Read-only association listing the contract fields of the port (inverse of /root/ProductField/outputPort). Computed by EBX, never stored. |

### Table `ProductField` — Product fields

*Schema description:* One row per exposed column of a port's contract, snapshotted from its last successful publication: what the contract actually publishes, not the member tables.

**Purpose.** One exposed column of a port's contract, as its last successful publication really published it.

**Life cycle.** Created by PortPublishedBean after a successful publication, from the report of the Connectors Publication row: one row per (port, contract version, table, name), written once. A later run only refreshes the business name and description, and the glossary term while it is empty. GlossaryLinks keeps glossaryTerm in step with the source column's term while it is empty or equal to that term; CatalogInstaller.seed fills it once for older rows (backfillProductFieldTerms). Read by the data contract (GET /v1/ports/{id}/contract, MCP get_contract). No code deletes rows.

**Identification.** Primary key `/id` (auto-increment int). Record label `${./outputPort}.${./name}`.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields only. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with OWN, rows created with OWN, deleted with OWN.

**Technical properties.** path `/root/ProductField`; primary key `/id`; record label `${./outputPort}.${./name}`; record form `CatalogForm`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `id` | Id | id (int) | 1..1 |  | autoIncrement | Technical key assigned by EBX (auto-increment). |
| `outputPort` | Output port | string | 1..1 |  | Foreign key → /root/OutputPort | The port whose contract holds the field. Mandatory. |
| `contractVersion` | Contract version | string | 0..1 |  | maxLength=40 | Contract version of the publication that created the row. |
| `tableName` | Table | string | 0..1 |  | maxLength=120 | Table of the target that holds the column. |
| `name` | Exposed name | string | 1..1 |  | maxLength=120 | Name of the column in the target. Mandatory. |
| `businessName` | Business name | string | 0..1 |  | maxLength=120 | Business name of the column, from the source column; refreshed by later publications. |
| `type` | Native type | string | 0..1 |  | maxLength=60 | e.g. VARCHAR(120), NUMBER(38,0), VARIANT. |
| `kind` | Kind | string | 0..1 |  | maxLength=40 | Kind of the column as the publication report gives it. |
| `key` | Key? | boolean | 0..1 | `false` |  | Whether the column is part of the key of its table. Default false. |
| `sourcePath` | Source path | string | 0..1 |  | maxLength=255 | The EBX field path the column was built from. |
| `sourceTable` | Source table | string | 0..1 |  | maxLength=255 | EBX qualified table name of the mapping (dataspace/dataset/tablePath). |
| `sourceColumn` | Source column | string | 0..1 |  | Foreign key → /root/Column | Resolved when the catalog scanned this EBX table and column; best effort. |
| `glossaryTerm` | Glossary term | string | 0..1 |  | Foreign key → /root/GlossaryTerm | The meaning of the exposed column. Copied from the source column's term and kept in step with it while it is empty or equal to that term; a term chosen here by a person (a computed or constant field has no source column) is never overwritten. |
| `description` | Description | text | 0..1 |  | maxLength=2000 | Description of the column, from the source column; refreshed by later publications. |
| `position` | Position | int | 0..1 |  |  | Order of the column in its table. |

### Table `AccessRight` — Access rights

*Schema description:* Who may use the data catalog: one row gives a role of the directory one right on the module's screens, MCP tools and REST routes. Nobody but the EBX administrator has a right until a row (or one of the default roles CatalogConsumer, CatalogSteward, CatalogOwner, CatalogAdmin) gives it. Only an EBX administrator edits this table; a change applies within a few seconds.

**Purpose.** Who may use the catalog: each row gives one role of the directory one catalog right. The rights are CONSUME < STEWARD < OWN < ADMINISTER; each includes the previous ones.

**Life cycle.** Edited by the EBX administrator only (the table has no catalog right that allows writing). Read by AccessRightTable, kept 5 seconds, so a change applies within that delay. The default roles CatalogConsumer, CatalogSteward, CatalogOwner and CatalogAdmin give their right without a row (names changed with -Debx.catalog.role.*). A row that cannot be read gives no right. No code writes the table.

**Identification.** Primary key `/profile` (string, max 120). Record label `${./profile} - ${./right}`.

**Form and rights.** No record form is declared: EBX draws its default form. Rights (`CatalogTableRights`): only the EBX administrator writes this table; no catalog right reads or writes it.

**Technical properties.** path `/root/AccessRight`; primary key `/profile`; record label `${./profile} - ${./right}`; no record form.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `profile` | Role | string | 1..1 |  | maxLength=120; Dynamic enumeration: CatalogRoleEnumeration | A role of the EBX directory. Its members receive the right of this row. "Everyone" gives the right to every authenticated user. |
| `right` | Right | string | 1..1 |  | maxLength=40; Values: `CONSUME` (Consumer (search, read, lineage, request access)), `STEWARD` (Steward (also review tags and terms, govern)), `OWN` (Owner (also build and publish data products)), `ADMINISTER` (Administrator (also ingestion, bulk changes, settings)) | Each right includes the previous ones. Consumer: the marketplace, the home, the explorers, the glossary, favorites, lineage, the MCP tools and data contracts, access requests. Steward: also the tag and term reviews, glossary edit requests, the language model on one reviewed asset, policy inspection, decisions on an approver's behalf. Owner: also the product wizard, usage-notes drafts and output-port publication. Administrator: also OpenLineage ingestion, the review sweep, bulk governance, the rules pass over the whole catalog, the choice of the language-model connector, the module status, the data preview and the settings tables. A right opens a screen, a tool or a route; what the user then reads or writes is still decided by the EBX permissions of the catalog dataset. |
| `comment` | Comment | string | 0..1 |  | maxLength=500 | Why this role has this right. |

### Table `BackgroundTask` — Background tasks

*Schema description:* The background tasks of the catalog (language-model passes started from a screen or with async=true): who launched what, when, how far it got and how it ended. Written by the module only; each user reads their own tasks, a catalog administrator all of them. Finished tasks are deleted after 30 days (-Debx.catalog.jobs.retentionDays).

**Purpose.** The record of the background jobs of the catalog (language-model passes started from a screen or with async=true): who launched what, when, how far it got and how it ended.

**Life cycle.** Written only by CatalogJobs (through BackgroundTasks), with all privileges, at each move and checkpoint. At startup, tasks still QUEUED or RUNNING become INTERRUPTED. Finished tasks are deleted after -Debx.catalog.jobs.retentionDays days (default 30, 0 keeps them). Each user reads their own tasks, a catalog administrator all of them (BackgroundTaskAccessRule).

**Identification.** Primary key `/id` (string, max 40). Record label `${./kind} - ${./target} (${./state})`.

**Form and rights.** No record form is declared: EBX draws its default form. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with ADMINISTER, deleted with ADMINISTER. Each user reads their own tasks, ADMINISTER all of them (BackgroundTaskAccessRule).

**Technical properties.** path `/root/BackgroundTask`; primary key `/id`; record label `${./kind} - ${./target} (${./state})`; no record form.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `id` | Id | string | 1..1 |  | maxLength=40 | Identifier of the task, the one the screens and GET /v1/jobs/{id} use. |
| `kind` | Kind | string | 1..1 | `TAGGING` | maxLength=40; Values: `TAGGING` (Tag proposals (language model)), `SEMANTIC` (Business meanings and glossary links (language model)), `GLOSSARY` (Glossary term proposals (language model)), `USAGE_DRAFT` (Usage notes of a data product (language model)) | TAGGING (tag proposals of one asset), SEMANTIC (business meanings and glossary links of one asset), GLOSSARY (glossary term proposals of one asset) or USAGE_DRAFT (usage questions and limits of a data product). Default TAGGING. |
| `state` | State | string | 1..1 | `QUEUED` | maxLength=40; Values: `QUEUED` (Waiting), `RUNNING` (Running), `DONE` (Done), `FAILED` (Failed), `CANCELLED` (Cancelled), `INTERRUPTED` (Interrupted by a restart) | INTERRUPTED: the server stopped while the task was waiting or running; nothing it would have written was written. Launch it again. |
| `target` | Target | string | 0..1 |  | maxLength=1000 | The asset or the data product the task works on (its key). |
| `launchedBy` | Launched by | string | 0..1 |  | maxLength=120 | Login of the user who started the task. |
| `createdAt` | Launched at | dateTime | 0..1 |  |  | When the task was submitted. |
| `startedAt` | Started at | dateTime | 0..1 |  |  | When it started running. |
| `finishedAt` | Finished at | dateTime | 0..1 |  |  | When it ended (done, failed, cancelled or interrupted). |
| `done` | Steps done | int | 0..1 | `0` |  | Language-model calls done. |
| `total` | Steps in all | int | 0..1 | `0` |  | Language-model calls planned. Default 0. |
| `message` | Message | text | 0..1 |  | maxLength=2000 | Why the task failed or was interrupted. |

### Table `DQDimension` — Data quality dimensions

*Schema description:* The axes data quality is measured on; every rule belongs to one.

**Purpose.** The axes data quality is measured on. Every rule belongs to one dimension, and scores are also given per dimension.

**Life cycle.** The seven shipped dimensions are created at startup by DQSeed.dimensions when missing; an edited row is never touched. An administrator may add others. The rule form and the Data quality tab show the shipped label in the reader's language while the row keeps the shipped label. No code deletes dimensions.

**Identification.** Primary key `/code` (string, max 40). Record label `${./label}`.

**Default data.** COMPLETENESS, VALIDITY, UNIQUENESS, CONFORMITY, CONSISTENCY, ACCURACY, TIMELINESS, positions 1 to 7, with the labels and descriptions of DQSeed.DIMENSIONS.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields, then the tabs Rules. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with ADMINISTER, deleted with ADMINISTER.

**Technical properties.** path `/root/DQDimension`; primary key `/code`; record label `${./label}`; record form `CatalogForm`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `code` | Code | string | 1..1 |  | maxLength=40 | COMPLETENESS, VALIDITY, UNIQUENESS, CONFORMITY, CONSISTENCY, ACCURACY, TIMELINESS, or your own. |
| `label` | Label | string | 1..1 |  | maxLength=120 | Name of the dimension. Mandatory. |
| `description` | Description | text | 0..1 |  | maxLength=2000 | What the dimension measures. |
| `position` | Position | int | 0..1 |  |  | Order on the quality tabs. |
| `templates` | Rule templates | string | 0..0 |  | Association (inverse of /root/DQRuleTemplate/dimension) | Read-only association listing the rule templates of the dimension (inverse of /root/DQRuleTemplate/dimension). Computed by EBX, never stored. |

### Table `DQRuleTemplate` — Data quality rule templates

*Schema description:* Reusable business data quality rules: what good data means, for which glossary terms, with target, criticality and schedule.

**Purpose.** A reusable business rule: what good data means for the columns of some glossary terms or classifications, with its target, criticality and schedule.

**Life cycle.** Written by stewards. DQRuleTemplateTrigger: when an APPROVED template with automation on is saved, DQAutomation applies it to every column that carries one of its glossary terms or tags (one DQRuleOccurrence each), and the occurrences it created follow its later edits; occurrences are switched off, never deleted, when they no longer apply. When a column is created or its term or tags change, ColumnTrigger calls DQAutomation.columnClassified, which applies the matching templates to it. The data quality service can build a template's type and parameters from its description (DQRuleParser). No code creates or deletes templates.

**Identification.** Primary key `/code` (string, max 80). Record label `${./name}`.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields, then the tabs Rules. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with STEWARD, rows created with STEWARD, deleted with STEWARD.

**Technical properties.** path `/root/DQRuleTemplate`; primary key `/code`; record label `${./name}`; record form `CatalogForm`; trigger `DQRuleTemplateTrigger`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `code` | Code | string | 1..1 |  | maxLength=80 | e.g. LEI_FORMAT, COUNTRY_ISO2. |
| `name` | Name | string | 1..1 |  | maxLength=200 | The business rule in plain words: "A legal entity identifier has 20 characters". |
| `description` | Description | text | 0..1 |  | maxLength=4000 | The rule in words. The data quality service can read the type and parameters from it (DQRuleParser), and keeps the words in parsedFrom. |
| `dimension` | Dimension | string | 1..1 |  | Foreign key → /root/DQDimension | Dimension the rule measures. Mandatory. |
| `ruleType` | Rule type | string | 1..1 | `NOT_NULL` | maxLength=40; Values: `NOT_NULL` (Mandatory (not null)), `UNIQUE` (Unique key candidate), `RANGE_CHECK` (Numeric range), `FORMAT_REGEX` (Format / regex), `ENUM_WHITELIST` (Enumeration whitelist), `STRING_MAX_LENGTH` (Maximum string length), `STRING_MIN_LENGTH` (Minimum string length), `REFERENCE_CHECK` (Value exists in a reference column), `CROSS_FIELD` (Comparison with another column), `FRESHNESS` (Date not older than), `XPATH_PREDICATE` (EBX XPath condition), `EXTERNAL` (Measured by an external tool) | What the rule checks: NOT_NULL, UNIQUE, RANGE_CHECK, FORMAT_REGEX, ENUM_WHITELIST, STRING_MAX_LENGTH, STRING_MIN_LENGTH, REFERENCE_CHECK, CROSS_FIELD, FRESHNESS, XPATH_PREDICATE (an EBX XPath condition, created or changed by a catalog administrator only) or EXTERNAL (measured by another tool). Default NOT_NULL. |
| `expression` | Expression | text | 0..1 |  | maxLength=2000 | Regex for a format, allowed values separated by \| for an enumeration, an EBX XPath condition, or a comparison operator (<, <=, =, !=, >=, >) for a comparison. |
| `minValue` | Minimum | string | 0..1 |  | maxLength=80 | Lower bound (range), minimum length, or maximum age in days (freshness). |
| `maxValue` | Maximum | string | 0..1 |  | maxLength=80 | Upper bound (range) or maximum length. |
| `glossaryTerms` | Glossary terms | string | 0..n |  | Foreign key → /root/GlossaryTerm | With automation on, every column that carries one of these terms gets this rule. |
| `automation` | Apply automatically | boolean | 0..1 | `true` |  | Create a rule occurrence on every column linked to one of the glossary terms, now and whenever a column gets the term. |
| `policy` | Policy | string | 0..1 |  | maxLength=100 | Policy this rule evidences (Policy id). |
| `criticality` | Criticality | string | 1..1 | `MEDIUM` | maxLength=40; Values: `LOW` (Low), `MEDIUM` (Medium), `HIGH` (High), `CRITICAL` (Critical) | LOW, MEDIUM (default), HIGH or CRITICAL. Weight in the roll-ups: 1, 2, 3, 5; HIGH and CRITICAL rules below acceptable make a score BAD; it also sets the ticket priority (P4 to P1). |
| `target` | Target (%) | int | 1..1 | `95` |  | Score at or above which the rule is Good. |
| `acceptable` | Acceptable from (%) | int | 1..1 | `80` |  | Below this score the rule is Bad and raises an alert. |
| `frequency` | Run | string | 1..1 | `DAILY` | maxLength=40; Values: `ON_SCAN` (After every scan), `DAILY` (Daily), `WEEKLY` (Weekly), `MONTHLY` (Monthly), `MANUAL` (On demand) | When its rules run: ON_SCAN, DAILY (default), WEEKLY, MONTHLY or MANUAL. Read by DQRunTask through DQEngine.due. |
| `method` | Measured | string | 1..1 | `EBX_EXACT` | maxLength=40; Values: `EBX_EXACT` (Exact, every record in EBX), `PROFILE_ESTIMATE` (Estimated from the profile and samples), `EXTERNAL` (Measured by an external tool), `MANUAL` (Entered by hand) | EBX_EXACT falls back to PROFILE_ESTIMATE for a column outside this EBX instance. |
| `status` | Status | string | 1..1 | `DRAFT` | maxLength=40; Values: `DRAFT` (Draft), `APPROVED` (Approved), `DEPRECATED` (Deprecated) | Only approved templates are applied and run. |
| `owner` | Rule owner | string | 0..1 |  | Foreign key → /root/Person | Who answers for this rule. |
| `occurrences` | Occurrences | string | 0..0 |  | Association (inverse of /root/DQRuleOccurrence/template) | Read-only association listing the rules made from the template (inverse of /root/DQRuleOccurrence/template). Computed by EBX, never stored. |
| `secondaryTerm` | Second glossary term | string | 0..1 |  | Foreign key → /root/GlossaryTerm | For a two-column rule (comparison, cross-field): the column of the same table carrying this term is the second input. |
| `tags` | Classifications | string | 0..n |  | Foreign key → /root/Tag | With automation on, every column classified with one of these tags also gets this rule. |
| `followers` | Followers | string | 0..n |  | Foreign key → /root/Person | Told when a rule of this template turns bad, changes or recovers. |
| `parsedFrom` | Built from the words | text | 0..1 |  | maxLength=2000 | The plain-words description the rule type and parameters were read from. |

### Table `DQRuleOccurrence` — Data quality rules

*Schema description:* A quality rule on one column, with its latest score: a rule occurrence.

**Purpose.** One data quality rule on one column, with its latest score: the unit that runs and is scored.

**Life cycle.** Created by a steward, by DQAutomation from a template (origin TEMPLATE), or by DQAutomation.importModelConstraints from the constraints of an EBX data model (origin EBX_MODEL). DQRuleOccurrenceTrigger: before create, sets the asset from the column, the dimension from the rule type, a name and status NOT_RUN; a condition (XPATH_PREDICATE) rule may be created or changed only by a catalog administrator; after modify, a score typed by hand is recorded as a run, and a change of enabled, criticality, column or asset rolls the scores up again; after delete, the column and asset lose the rule from their score. DQEngine writes score, previousScore, totalRows, failedRows, status, lastRunAt, lastMethod, message and exceptionFile at each run. Run by the data quality service (Run quality rules), by the scheduled task DQRunTask (rules due by their frequency) and after a scan (ON_SCAN, with includeOnScan). No code deletes rules.

**Identification.** Primary key `/id` (auto-increment int). Record label `${./name}`.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields, then the tabs Score, Tickets, Runs. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with STEWARD, rows created with STEWARD, deleted with STEWARD. A condition (XPATH_PREDICATE) rule is created or changed by ADMINISTER only (DQRuleOccurrenceTrigger).

**Technical properties.** path `/root/DQRuleOccurrence`; primary key `/id`; record label `${./name}`; record form `CatalogForm`; trigger `DQRuleOccurrenceTrigger`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `id` | Id | id (int) | 1..1 |  | autoIncrement | Technical key assigned by EBX (auto-increment). |
| `name` | Name | string | 1..1 |  | maxLength=255 | Name of the rule; set by DQRuleOccurrenceTrigger when empty. Mandatory. |
| `column` | Column | string | 1..1 |  | Foreign key → /root/Column | The primary data element the rule checks. |
| `asset` | Asset | string | 0..1 |  | Foreign key → /root/Asset | Set from the column. |
| `secondaryColumn` | Secondary column | string | 0..1 |  | Foreign key → /root/Column | Reference column (reference check) or the column compared with (comparison). |
| `template` | Rule template | string | 0..1 |  | Foreign key → /root/DQRuleTemplate | Template the rule was made from (origin TEMPLATE); empty for a rule made by hand. |
| `dimension` | Dimension | string | 1..1 |  | Foreign key → /root/DQDimension | Dimension of the rule; set from the rule type when empty. Mandatory. |
| `ruleType` | Rule type | string | 1..1 | `NOT_NULL` | maxLength=40; Values: `NOT_NULL` (Mandatory (not null)), `UNIQUE` (Unique key candidate), `RANGE_CHECK` (Numeric range), `FORMAT_REGEX` (Format / regex), `ENUM_WHITELIST` (Enumeration whitelist), `STRING_MAX_LENGTH` (Maximum string length), `STRING_MIN_LENGTH` (Minimum string length), `REFERENCE_CHECK` (Value exists in a reference column), `CROSS_FIELD` (Comparison with another column), `FRESHNESS` (Date not older than), `XPATH_PREDICATE` (EBX XPath condition), `EXTERNAL` (Measured by an external tool) | What the rule checks: NOT_NULL, UNIQUE, RANGE_CHECK, FORMAT_REGEX, ENUM_WHITELIST, STRING_MAX_LENGTH, STRING_MIN_LENGTH, REFERENCE_CHECK, CROSS_FIELD, FRESHNESS, XPATH_PREDICATE (an EBX XPath condition, created or changed by a catalog administrator only) or EXTERNAL (measured by another tool). Default NOT_NULL. |
| `expression` | Expression | text | 0..1 |  | maxLength=2000 | Regex for a format, allowed values separated by \| for an enumeration, an EBX XPath condition, or a comparison operator (<, <=, =, !=, >=, >) for a comparison. |
| `minValue` | Minimum | string | 0..1 |  | maxLength=80 | Lower bound (range), minimum length, or maximum age in days (freshness). |
| `maxValue` | Maximum | string | 0..1 |  | maxLength=80 | Upper bound (range) or maximum length. |
| `criticality` | Criticality | string | 1..1 | `MEDIUM` | maxLength=40; Values: `LOW` (Low), `MEDIUM` (Medium), `HIGH` (High), `CRITICAL` (Critical) | LOW, MEDIUM (default), HIGH or CRITICAL; roll-up weight 1, 2, 3, 5. |
| `target` | Target (%) | int | 1..1 | `95` |  | Score at or above which the rule is GOOD. Default 95. |
| `acceptable` | Acceptable from (%) | int | 1..1 | `80` |  | Score below which the rule is BAD. Default 80. |
| `frequency` | Run | string | 1..1 | `DAILY` | maxLength=40; Values: `ON_SCAN` (After every scan), `DAILY` (Daily), `WEEKLY` (Weekly), `MONTHLY` (Monthly), `MANUAL` (On demand) | When the rule runs: ON_SCAN, DAILY (default), WEEKLY, MONTHLY or MANUAL. |
| `method` | Measured | string | 1..1 | `EBX_EXACT` | maxLength=40; Values: `EBX_EXACT` (Exact, every record in EBX), `PROFILE_ESTIMATE` (Estimated from the profile and samples), `EXTERNAL` (Measured by an external tool), `MANUAL` (Entered by hand) | How the rule is measured: EBX_EXACT (default; every record of a table of this EBX instance), PROFILE_ESTIMATE (from the latest profile), EXTERNAL (score sent by a tool) or MANUAL (typed by hand). An exact rule on a column outside this instance is estimated; lastMethod says what really happened. |
| `enabled` | Enabled | boolean | 0..1 | `true` |  | Default true. A disabled rule does not run and leaves the roll-ups; a template switches off, never deletes, the rules it no longer applies to. |
| `origin` | Origin | string | 1..1 | `MANUAL` | maxLength=40; Values: `MANUAL` (Created by hand), `TEMPLATE` (From a template linked to a glossary term), `SUGGESTION` (From an accepted suggestion), `EBX_MODEL` (Enforced by the EBX data model), `IMPORT` (Imported from another tool) | How the rule was created: MANUAL (default), TEMPLATE, SUGGESTION, EBX_MODEL (from a constraint of an EBX data model) or IMPORT. |
| `externalProvider` | External tool | string | 0..1 |  | maxLength=80 | For example DBT or GREAT_EXPECTATIONS: the tool that sent the score. |
| `technicalReference` | Technical rule reference | string | 0..1 |  | maxLength=255 | The rule in the tool that measures it (external method). |
| `score` | Score (%) | decimal | 0..1 |  |  | Latest score. With the manual method, type it here: a run is recorded. |
| `previousScore` | Previous score (%) | decimal | 0..1 |  |  | Score of the run before the latest. Written by DQEngine; used for the change notification (TrustSettings.dqNotifyChange). |
| `totalRows` | Rows evaluated | decimal | 0..1 |  |  | Records evaluated by the latest run. |
| `failedRows` | Rows failed | decimal | 0..1 |  |  | Records that failed the latest run. |
| `status` | Against target | string | 0..1 | `NOT_RUN` | maxLength=40; Values: `GOOD` (Good (meets target)), `ACCEPTABLE` (Acceptable (below target)), `BAD` (Bad (below acceptable)), `NOT_RUN` (Not run yet), `ERROR` (Could not run) | The latest score against the targets: GOOD, ACCEPTABLE, BAD, NOT_RUN (default) or ERROR. Written by DQEngine. |
| `lastRunAt` | Last run | dateTime | 0..1 |  |  | When the rule last ran. Written by DQEngine; read by DQEngine.due. |
| `lastMethod` | Last measured | string | 0..1 |  | maxLength=40; Values: `EBX_EXACT` (Exact, every record in EBX), `PROFILE_ESTIMATE` (Estimated from the profile and samples), `EXTERNAL` (Measured by an external tool), `MANUAL` (Entered by hand), `EBX_PARTIAL` (Partial: the first records in EBX only) | How the last run really measured the rule: an exact rule on a column outside this instance is estimated, and a table above the record cap is partial. |
| `message` | Last message | text | 0..1 |  | maxLength=2000 | What the latest run found, or why it failed (at most 2000 characters). |
| `runs` | Runs | string | 0..0 |  | Association (inverse of /root/DQRuleRun/occurrence) | Read-only association listing the runs of the rule (inverse of /root/DQRuleRun/occurrence). Computed by EBX, never stored. |
| `followers` | Followers | string | 0..n |  | Foreign key → /root/Person | Told when the rule turns bad, changes by the notify threshold, or recovers (with the template followers and the asset watchers). |
| `exceptionFile` | Failed rows file | string | 0..1 |  | maxLength=500 | Written by the latest exact run. |
| `issues` | Tickets | string | 0..0 |  | Association (inverse of /root/DQIssue/occurrence) | Read-only association listing the tickets of the rule (inverse of /root/DQIssue/occurrence). Computed by EBX, never stored. |

### Table `DQScoreSnapshot` — Data quality score history

*Schema description:* One score a day per column, asset, term, product, domain and scorecard: the trend charts.

**Purpose.** One score a day for each column, asset, glossary term, data product, domain and scorecard: the trend charts of the Data quality tab.

**Life cycle.** Written by DQOperations.snapshot each time DQEngine writes a score: the row of the day for that scope and key is created or replaced. Read by DataQualityPane. Deleted by Retention (dqScoreSnapshotDays or ebx.catalog.retention.activityDays, off unless set), which keeps the newest keepProfileSnapshots rows of each scope and key.

**Identification.** Primary key `/scope` (string, max 20) + `/scopeKey` (string, max 255) + `/day` (date). Record label `${./scope} ${./scopeKey} ${./day}`.

**Form and rights.** No record form is declared: EBX draws its default form. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with ADMINISTER, deleted with ADMINISTER.

**Technical properties.** path `/root/DQScoreSnapshot`; primary key `/scope`, `/scopeKey`, `/day`; record label `${./scope} ${./scopeKey} ${./day}`; no record form.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `scope` | Scope | string | 1..1 |  | maxLength=20; Values: `COLUMN` (Column), `ASSET` (Asset), `TERM` (Glossary term), `PRODUCT` (Data product), `DOMAIN` (Domain), `SCORECARD` (Scorecard) | What the score is of: COLUMN, ASSET, TERM, PRODUCT, DOMAIN or SCORECARD. |
| `scopeKey` | Key | string | 1..1 |  | maxLength=255 | Key of that record. |
| `day` | Day | date | 1..1 |  |  | Day of the score; one row per scope, key and day. |
| `score` | Score (%) | decimal | 0..1 |  |  | Score of the day, in percent (the latest written that day). |
| `status` | Status | string | 0..1 |  | maxLength=40; Values: `GOOD` (Good (meets target)), `ACCEPTABLE` (Acceptable (below target)), `BAD` (Bad (below acceptable)), `NOT_RUN` (Not run yet), `ERROR` (Could not run) | Status of the day (GOOD, ACCEPTABLE, BAD, NOT_RUN, ERROR); empty when no rule had a score. |
| `ruleCount` | Rules | int | 0..1 |  |  | Rules counted in that score. |
| `dimensions` | Scores by dimension (JSON) | text | 0..1 |  | maxLength=4000 | Scores by dimension (JSON), as in dqDimensions. |

### Table `DQIssue` — Data quality tickets

*Schema description:* Remediation tickets: a failing rule assigned to someone, with a due date, until its data is fixed.

**Purpose.** A remediation ticket: a failing rule given to someone to fix, with a due date, until its data is fixed.

**Life cycle.** Opened automatically by DQOperations when TrustSettings.dqAutoTickets is on and a rule falls below its acceptable threshold (origin AUTO), or by an automation rule with openTicket, or by hand (origin MANUAL). DQIssueTrigger fills a ticket made by hand from its rule (asset, column, score, assignee, due date, priority and title when empty) and stamps resolvedAt when it is RESOLVED or WONT_FIX. At each run of the rule DQOperations updates latestScore, sets RECOVERED when the rule is good again and OPEN again when it falls back. Deleted by Retention when closed (dqIssueDays or ebx.catalog.retention.activityDays, off unless set), unless an alert names it.

**Identification.** Primary key `/id` (auto-increment int). Record label `#${./id} ${./title}`.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields only. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with STEWARD, rows created with STEWARD, deleted with STEWARD.

**Technical properties.** path `/root/DQIssue`; primary key `/id`; record label `#${./id} ${./title}`; record form `CatalogForm`; trigger `DQIssueTrigger`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `id` | Id | id (int) | 1..1 |  | autoIncrement | Technical key assigned by EBX (auto-increment). |
| `title` | Title | string | 1..1 |  | maxLength=255 | Title of the ticket: the rule name and the failing count for an automatic ticket, the rule name for one made by hand when empty. Mandatory. |
| `occurrence` | Rule | string | 1..1 |  | Foreign key → /root/DQRuleOccurrence | The failing rule. Mandatory. |
| `asset` | Asset | string | 0..1 |  | Foreign key → /root/Asset | Asset of the rule; filled from the rule. |
| `column` | Column | string | 0..1 |  | Foreign key → /root/Column | Column of the rule; filled from the rule. |
| `status` | Status | string | 1..1 | `OPEN` | maxLength=40; Values: `OPEN` (Open), `IN_PROGRESS` (In progress), `RECOVERED` (Score recovered, to verify), `RESOLVED` (Resolved), `WONT_FIX` (Won't fix (accepted)) | OPEN (default), IN_PROGRESS, RECOVERED (the score is good again, to verify; set by DQOperations), RESOLVED or WONT_FIX. A RECOVERED ticket goes back to OPEN when the rule fails again. |
| `priority` | Priority | string | 1..1 | `P3` | maxLength=40; Values: `P1` (P1 - urgent), `P2` (P2 - high), `P3` (P3 - normal), `P4` (P4 - low) | P1 to P4 (default P3), from the criticality of the rule: CRITICAL P1, HIGH P2, MEDIUM P3, LOW P4. |
| `assignee` | Assigned to | string | 0..1 |  | Foreign key → /root/Person | Who fixes the data. |
| `origin` | Opened | string | 0..1 | `MANUAL` | maxLength=40; Values: `AUTO` (Automatically (rule below acceptable)), `MANUAL` (By hand) | AUTO (opened by the module) or MANUAL (default). |
| `openedBy` | Opened by | string | 0..1 |  | maxLength=120 | Who opened the ticket: the login, or data-catalog for a ticket the module opened. |
| `openedAt` | Opened at | dateTime | 0..1 |  |  | When the ticket was opened. |
| `dueDate` | Due | date | 0..1 |  |  | Due date: the opening day plus TrustSettings.dqTicketDueDays (default 5). |
| `scoreAtOpen` | Score when opened (%) | decimal | 0..1 |  |  | Score of the rule when the ticket was opened. |
| `failedAtOpen` | Failing rows when opened | decimal | 0..1 |  |  | Failing records when the ticket was opened. |
| `latestScore` | Latest score (%) | decimal | 0..1 |  |  | Score of the latest run of the rule; updated by DQOperations at each run. |
| `description` | Description | text | 0..1 |  | maxLength=4000 | What is wrong, in words. |
| `resolution` | Resolution | text | 0..1 |  | maxLength=4000 | What was done. |
| `resolvedAt` | Resolved at | dateTime | 0..1 |  |  | When the ticket was RESOLVED or closed as WONT_FIX; stamped by DQIssueTrigger, cleared if it is reopened. |

### Table `DQScorecard` — Data quality scorecards

*Schema description:* A named set of rules across tables, terms and products, with its score and trend: a report for a regulation, a project or a team.

**Purpose.** A named set of rules across assets, glossary terms and single rules, with its score and trend: a report for a regulation, a project or a team.

**Life cycle.** Written by stewards. DQScorecardTrigger scores the scorecard as soon as it is saved (DQEngine.scoreScorecard); DQEngine scores it again when its rules run. No code creates or deletes scorecards.

**Identification.** Primary key `/code` (string, max 80). Record label `${./name}`.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields, then the tabs Data quality. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with STEWARD, rows created with STEWARD, deleted with STEWARD.

**Technical properties.** path `/root/DQScorecard`; primary key `/code`; record label `${./name}`; record form `CatalogForm`; trigger `DQScorecardTrigger`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `code` | Code | string | 1..1 |  | maxLength=80 | Identifier of the scorecard. Mandatory. |
| `name` | Name | string | 1..1 |  | maxLength=200 | Name of the scorecard. Mandatory. |
| `description` | Description | text | 0..1 |  | maxLength=4000 | What the scorecard reports on. |
| `owner` | Owner | string | 0..1 |  | Foreign key → /root/Person | Who answers for this scorecard. |
| `assets` | Assets | string | 0..n |  | Foreign key → /root/Asset | Every rule of these assets counts. |
| `glossaryTerms` | Glossary terms | string | 0..n |  | Foreign key → /root/GlossaryTerm | Every rule on a column carrying one of these terms counts. |
| `rules` | Rules | string | 0..n |  | Foreign key → /root/DQRuleOccurrence | Rules added one by one. |
| `dqScore` | Data quality score (%) | decimal | 0..1 |  |  | Weighted average of the latest scores of the quality rules of this scorecard (criticality weights: low 1, medium 2, high 3, critical 5). Empty: no rule has run. |
| `dqStatus` | Data quality status | string | 0..1 |  | maxLength=40; Values: `GOOD` (Good (meets target)), `ACCEPTABLE` (Acceptable (below target)), `BAD` (Bad (below acceptable)), `NOT_RUN` (Not run yet), `ERROR` (Could not run) | Worst status of its rules that matter: BAD if a high or critical rule is below its acceptable threshold. |
| `dqRuleCount` | Quality rules | int | 0..1 |  |  | Number of rules with a score that the roll-up counted. Written by DQEngine with the score; 0 when no rule has a score. |
| `dqDimensions` | Scores by dimension (JSON) | text | 0..1 |  | maxLength=4000 | {"COMPLETENESS": 98.5, ...}: written with the score. |
| `dqUpdatedAt` | Quality score updated at | dateTime | 0..1 |  |  | When DQEngine last wrote the score. Each write also writes the score of the day in DQScoreSnapshot. |

### Table `AssetVolumeSnapshot` — Volume and freshness readings

*Schema description:* Daily row count and last update of each asset: the history data observability learns its expected ranges from.

**Purpose.** The daily row count and last update of each asset: the history from which the volume and freshness watch learns what to expect.

**Life cycle.** Written by DQObservability when the watch is on (TrustSettings.obsEnabled): the scheduled task DQRunTask observes every asset once a day (up to 1000), and the data quality service can check one asset. One row per asset and day; anomaly marks a reading outside the expected band. A steward's answer Expected to a volume alert marks the reading as a new baseline (DQObservability.learn, called by AlertTrigger). Deleted by Retention (assetVolumeSnapshotDays or ebx.catalog.retention.activityDays, off unless set), which keeps the newest keepProfileSnapshots readings of each asset.

**Identification.** Primary key `/asset` (string) + `/day` (date). Record label `${./asset} ${./day}`.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields only. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with ADMINISTER, deleted with ADMINISTER.

**Technical properties.** path `/root/AssetVolumeSnapshot`; primary key `/asset`, `/day`; record label `${./asset} ${./day}`; record form `CatalogForm`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `asset` | Asset | string | 1..1 |  | Foreign key → /root/Asset | The asset read. |
| `day` | Day | date | 1..1 |  |  | Day of the reading; one row per asset and day. |
| `rowCount` | Rows | decimal | 0..1 |  |  | Row count read that day. |
| `lastUpdatedAt` | Data last updated | dateTime | 0..1 |  |  | When the data of the asset was last updated, as far as the catalog knows. |
| `origin` | Read from | string | 0..1 |  | maxLength=40; Values: `EBX_EXACT` (EBX table (exact)), `PROFILE` (Profile), `SCAN` (Scan) | Where the reading came from: EBX_EXACT (counted in a table of this EBX instance), PROFILE (the latest profile) or SCAN (the row count of the last scan). |
| `anomaly` | Anomaly | boolean | 0..1 | `false` |  | true when the reading was outside the expected band. Default false. |
| `baseline` | New level confirmed | boolean | 0..1 | `false` |  | A steward answered Expected to the volume alert of that day: the expected range is learned again from this reading. |

### Table `PipelineGateCheck` — Pipeline gate checks

*Schema description:* Every time a pipeline asked the catalog whether it may run on an asset, and what it was told.

**Purpose.** The log of the questions pipelines asked the catalog before running on an asset (GET /v1/gate), and the answer they got.

**Life cycle.** Written by PipelineGate, with all privileges, when the answer is new or the last check of the same asset and job is older than -Debx.catalog.gate.recordMinutes (default 15). Read by the Gate checks tab of the asset and the Data quality tab. Deleted by Retention (pipelineGateCheckDays or ebx.catalog.retention.activityDays, off unless set).

**Identification.** Primary key `/id` (auto-increment int). Record label `${./asset} ${./checkedAt}`.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields only. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with ADMINISTER, deleted with ADMINISTER.

**Technical properties.** path `/root/PipelineGateCheck`; primary key `/id`; record label `${./asset} ${./checkedAt}`; record form `CatalogForm`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `id` | Id | id (int) | 1..1 |  | autoIncrement | Technical key assigned by EBX (auto-increment). |
| `asset` | Asset | string | 1..1 |  | Foreign key → /root/Asset | Asset the pipeline asked about. |
| `job` | Pipeline or job | string | 0..1 |  | maxLength=255 | Pipeline or job named in the question (parameter job), at most 255 characters. |
| `checkedAt` | Checked at | dateTime | 1..1 |  |  | When the question was answered. |
| `verdict` | Verdict | string | 1..1 |  | maxLength=40; Values: `PASS` (Pass), `WARN` (Pass with warnings), `BLOCK` (Blocked) | PASS, WARN (pass with reasons) or BLOCK. |
| `mode` | Gate mode | string | 0..1 |  | maxLength=40; Values: `OFF` (Off (always pass)), `WARN` (Warn (pass, with the reasons)), `BLOCK` (Block (stop the pipeline)) | Gate mode of the asset at that time: OFF, WARN or BLOCK. |
| `score` | Quality score (%) | decimal | 0..1 |  |  | Data quality score of the asset at that time. |
| `reasons` | Reasons | text | 0..1 |  | maxLength=4000 | Why the verdict is not PASS: the rules below acceptable, open anomalies. |
| `caller` | Asked by | string | 0..1 |  | maxLength=120 | Login of the caller, at most 120 characters. |

### Table `MetadataPush` — Pushes to platforms

*Schema description:* Catalog metadata to write back to a platform: prepared by one steward and approved by another, with its SQL. The catalog does not run it; the statuses Applied and Failed and the fields Applied at and Result are not used yet.

**Purpose.** Catalog metadata to write back to a platform (descriptions and classifications as comments, platform tags, masking or column access for a role), prepared by one steward and approved by another, with its SQL. The catalog never runs the SQL.

**Life cycle.** Prepared by MetadataPushes (catalog tools service Prepare a push to the platform, or an automation rule with preparePush): status DRAFT, the SQL built for the source's platform (at most 200,000 characters). MetadataPushTrigger: a push is always created as a DRAFT of the person who creates it; status, approval and result change only through the Approve and Reject actions (MetadataPushes.decide), which refuse the person who prepared the push and, for a push of an automation rule, the person who last edited that rule; a change of the SQL by hand makes the editor its author and sends it back to DRAFT. Nothing sets APPLIED or FAILED, appliedAt or result. No code deletes pushes.

**Identification.** Primary key `/id` (auto-increment int). Record label `${./title}`.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields only. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with STEWARD, rows created with STEWARD, deleted with STEWARD. Status and approval change only through the Approve and Reject actions, never by the person who prepared the push (MetadataPushTrigger).

**Technical properties.** path `/root/MetadataPush`; primary key `/id`; record label `${./title}`; record form `CatalogForm`; trigger `MetadataPushTrigger`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `id` | Id | id (int) | 1..1 |  | autoIncrement | Technical key assigned by EBX (auto-increment). |
| `title` | Title | string | 1..1 |  | maxLength=255 | Title of the push, built from the source label and what is written. Mandatory. |
| `source` | Platform (source) | string | 1..1 |  | Foreign key → /root/Source | The platform the SQL is for. Mandatory. |
| `asset` | Asset | string | 0..1 |  | Foreign key → /root/Asset | Empty: every asset of the source. |
| `kinds` | What is written | string | 0..n |  | maxLength=40; Values: `DESCRIPTIONS` (Descriptions, terms and classification as comments), `TAGS` (Classification as platform tags), `ACCESS` (Masking or column access for a role) | What the push writes: DESCRIPTIONS (descriptions, terms and classification as comments), TAGS (classification as platform tags), ACCESS (masking or column access for a role). |
| `role` | Role | string | 0..1 |  | maxLength=120 | The platform role whose access is restricted (ACCESS). |
| `status` | Status | string | 1..1 | `DRAFT` | maxLength=40; Values: `DRAFT` (To approve), `APPROVED` (Approved, to apply), `APPLIED` (Applied on the platform), `FAILED` (Failed on the platform), `REJECTED` (Rejected) | DRAFT (default), APPROVED or REJECTED, set by the Approve and Reject actions only. APPLIED and FAILED are never set: the catalog does not run the SQL. |
| `origin` | Prepared | string | 0..1 | `MANUAL` | maxLength=40; Values: `MANUAL` (By hand), `AUTOMATION` (By an automation rule) | MANUAL (default) or AUTOMATION (prepared by an automation rule). |
| `automationRule` | Automation rule | string | 0..1 |  | Foreign key → /root/AutomationRule | The automation rule that prepared the push. |
| `statements` | Statements | int | 0..1 |  |  | Number of SQL statements in sqlText; recomputed when the SQL is changed by hand. |
| `sqlText` | SQL | text | 0..1 |  | maxLength=200000 | The SQL to run on the platform, one statement per line. A change by hand makes the editor the author and puts the push back to DRAFT. |
| `preparedBy` | Prepared by | string | 0..1 |  | maxLength=120 | Who prepared the push (or changed its SQL last). |
| `preparedAt` | Prepared at | dateTime | 0..1 |  |  | When. |
| `approvedBy` | Decided by | string | 0..1 |  | maxLength=120 | Who approved or rejected the push: never who prepared it. |
| `approvedAt` | Decided at | dateTime | 0..1 |  |  | When the push was approved or rejected. |
| `appliedAt` | Applied at | dateTime | 0..1 |  |  | Not written by any code. |
| `result` | Result | text | 0..1 |  | maxLength=8000 | Not written by any code. |

### Table `AutomationRule` — Automation rules

*Schema description:* When something happens in the catalog and the conditions match, the catalog acts: notify, open a ticket, set the pipeline gate, prepare a push to the platform.

**Purpose.** When something happens in the catalog and the conditions match, the catalog acts: it notifies people, opens a ticket, sets the pipeline gate of the asset or prepares a push to the platform.

**Life cycle.** Written by stewards. AutomationRuleTrigger records who last changed the rule by hand (editedBy). Automation fires the active rules on six events and writes fireCount and lastFiredAt; a firing does not start another firing. Two example rules, inactive, are created at startup only with -Debx.catalog.seedAutomationExamples=true (DQSeed.automationRules), and are not created again once deleted. No code deletes rules.

**Identification.** Primary key `/code` (string, max 80). Record label `${./name}`.

**Default data.** None by default. With -Debx.catalog.seedAutomationExamples=true: CONFIDENTIAL_TO_PLATFORM (a column classified CONFIDENTIAL or RESTRICTED: notify the owners and prepare a push of descriptions, plus ACCESS for the role of -Debx.catalog.push.role when it is set) and CRITICAL_RULE_BLOCKS (a HIGH or CRITICAL rule falls below acceptable: notify the owners and set the gate to BLOCK). Both inactive.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields, then the tabs Firings. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with STEWARD, rows created with STEWARD, deleted with STEWARD.

**Technical properties.** path `/root/AutomationRule`; primary key `/code`; record label `${./name}`; record form `CatalogForm`; trigger `AutomationRuleTrigger`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `code` | Code | string | 1..1 |  | maxLength=80 | Identifier of the rule. Mandatory. |
| `name` | Name | string | 1..1 |  | maxLength=200 | Name of the rule. |
| `active` | Active | boolean | 0..1 | `true` |  | Only active rules fire. |
| `description` | Description | text | 0..1 |  | maxLength=4000 | What the rule does, in words. |
| `event` | When | string | 1..1 |  | maxLength=40; Values: `COLUMN_CLASSIFIED` (A column is classified), `COLUMN_TERM_LINKED` (A column gets a glossary term), `DQ_RULE_BAD` (A quality rule falls below acceptable), `DQ_RULE_RECOVERED` (A quality rule recovers), `ANOMALY_RAISED` (A volume or freshness anomaly is raised), `GATE_BLOCKED` (A pipeline gate blocks) | What makes the rule fire: COLUMN_CLASSIFIED, COLUMN_TERM_LINKED, DQ_RULE_BAD, DQ_RULE_RECOVERED, ANOMALY_RAISED or GATE_BLOCKED. |
| `ifSensitivity` | If the classification is | string | 0..n |  | maxLength=40; Values: `PUBLIC` (Public), `INTERNAL` (Internal), `CONFIDENTIAL` (Confidential), `RESTRICTED` (Restricted) | Condition: the sensitivity of the column (or asset) is one of these. |
| `ifGlossaryTerms` | If the glossary term is | string | 0..n |  | Foreign key → /root/GlossaryTerm | Condition: the column carries one of these glossary terms. |
| `ifDomain` | If the domain is | string | 0..1 |  | Foreign key → /root/Domain | Condition: the asset belongs to this domain. |
| `ifMinCriticality` | If the rule is at least | string | 0..1 |  | maxLength=40; Values: `LOW` (Low), `MEDIUM` (Medium), `HIGH` (High), `CRITICAL` (Critical) | Condition on quality events: the rule is at least this critical. |
| `notify` | Notify | string | 0..n |  | Foreign key → /root/Person | People told when the rule fires. |
| `notifyOwners` | Notify the owner and steward of the asset | boolean | 0..1 | `false` |  | Also tell the owner and steward of the asset. |
| `openTicket` | Open a quality ticket | boolean | 0..1 | `false` |  | Open a data quality ticket for the failing rule. |
| `setGate` | Set the pipeline gate to | string | 0..1 |  | maxLength=40; Values: `OFF` (Off (always pass)), `WARN` (Warn (pass, with the reasons)), `BLOCK` (Block (stop the pipeline)) | Set the gate mode of the asset (OFF, WARN or BLOCK). |
| `preparePush` | Prepare a push to the platform | string | 0..n |  | maxLength=40; Values: `DESCRIPTIONS` (Descriptions, terms and classification as comments), `TAGS` (Classification as platform tags), `ACCESS` (Masking or column access for a role) | Prepare a push to the platform of these kinds (DESCRIPTIONS, TAGS, ACCESS); it waits for the approval of another steward. |
| `pushRole` | Role for the push | string | 0..1 |  | maxLength=120 | Platform role an ACCESS push restricts. |
| `fireCount` | Fired | int | 0..1 | `0` |  | How many times the rule fired. Written by Automation. |
| `lastFiredAt` | Last fired | dateTime | 0..1 |  |  | When it last fired. Written by Automation. |
| `editedBy` | Last edited by | string | 0..1 |  | maxLength=120 | Who last changed this rule by hand (firing it does not count). They may not approve a push the rule prepares. |
| `owner` | Owner | string | 0..1 |  | Foreign key → /root/Person | Who answers for this rule. |

### Table `AutomationRun` — Automation log

*Schema description:* Every time an automation rule fired: on what, and what it did.

**Purpose.** The log of every firing of an automation rule: on what, and what it did.

**Life cycle.** Written by Automation, with all privileges, one row per firing (outcome DONE, PARTLY or FAILED). Deleted by Retention (automationRunDays or ebx.catalog.retention.activityDays, off unless set).

**Identification.** Primary key `/id` (auto-increment int). Record label `${./rule} ${./firedAt}`.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields only. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with ADMINISTER, deleted with ADMINISTER.

**Technical properties.** path `/root/AutomationRun`; primary key `/id`; record label `${./rule} ${./firedAt}`; record form `CatalogForm`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `id` | Id | id (int) | 1..1 |  | autoIncrement | Technical key assigned by EBX (auto-increment). |
| `rule` | Rule | string | 1..1 |  | Foreign key → /root/AutomationRule | The rule that fired. |
| `event` | Event | string | 0..1 |  | maxLength=40; Values: `COLUMN_CLASSIFIED` (A column is classified), `COLUMN_TERM_LINKED` (A column gets a glossary term), `DQ_RULE_BAD` (A quality rule falls below acceptable), `DQ_RULE_RECOVERED` (A quality rule recovers), `ANOMALY_RAISED` (A volume or freshness anomaly is raised), `GATE_BLOCKED` (A pipeline gate blocks) | The event that made it fire. |
| `firedAt` | Fired at | dateTime | 1..1 |  |  | When. |
| `asset` | Asset | string | 0..1 |  | Foreign key → /root/Asset | Asset of the event. |
| `column` | Column | string | 0..1 |  | Foreign key → /root/Column | Column of the event, when there is one. |
| `subject` | About | string | 0..1 |  | maxLength=500 | What the event was about, in words (at most 500 characters). |
| `actions` | What it did | text | 0..1 |  | maxLength=4000 | What the rule did, one line per action (at most 4000 characters). |
| `outcome` | Outcome | string | 0..1 |  | maxLength=40; Values: `DONE` (Done), `PARTLY` (Partly done), `FAILED` (Failed) | DONE, PARTLY (some actions failed) or FAILED. |

### Table `SavedSearch` — Saved searches

*Schema description:* A catalog search kept by a user, to run again or to feed a dashboard widget.

**Purpose.** A catalog search a user kept, to run it again or to feed a widget of their dashboard.

**Life cycle.** Written by SearchViews through POST /v1/searches (the search page) and deleted through DELETE /v1/searches/{id}, by its owner only. Each user sees their own searches and the shared ones (OwnRowsAccessRule).

**Identification.** Primary key `/id` (auto-increment int). Record label `${./name}`.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields only. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with ADMINISTER, deleted with ADMINISTER.

**Technical properties.** path `/root/SavedSearch`; primary key `/id`; record label `${./name}`; record form `CatalogForm`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `id` | Id | id (int) | 1..1 |  | autoIncrement | Technical key assigned by EBX (auto-increment). |
| `name` | Name | string | 1..1 |  | maxLength=200 | Name the user gave the search (at most 200 characters). |
| `query` | Query | text | 1..1 |  | maxLength=4000 | The search text, in the syntax of the search page (at most 4000 characters). |
| `owner` | Owner (login) | string | 0..1 |  | maxLength=120 | Login of the user who saved it. |
| `shared` | Shared with everyone | boolean | 0..1 | `false` |  | Whether every catalog user sees it. |
| `createdAt` | Created on | dateTime | 0..1 |  |  | When it was saved. |

### Table `DashboardWidget` — Dashboard widgets

*Schema description:* A widget on a user's catalog dashboard.

**Purpose.** One widget of a user's catalog dashboard (CatalogDashboard).

**Life cycle.** Written by SearchViews through POST /v1/dashboard/widgets and deleted through DELETE /v1/dashboard/widgets/{id}, by its owner only. A COUNT, LIST or BREAKDOWN widget must be built on a saved search of the owner or a shared one. Each user sees their own widgets (OwnRowsAccessRule). When a user has none, the dashboard shows three starter widgets that are not stored (what waits for me, data quality, certified assets).

**Identification.** Primary key `/id` (auto-increment int). Record label `${./title}`.

**Form and rights.** Record form `CatalogForm`: the home tab with the fields only. Rights (`CatalogTableRights`): hidden without a catalog right; read with any catalog right; written with ADMINISTER, rows created with ADMINISTER, deleted with ADMINISTER.

**Technical properties.** path `/root/DashboardWidget`; primary key `/id`; record label `${./title}`; record form `CatalogForm`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `id` | Id | id (int) | 1..1 |  | autoIncrement | Technical key assigned by EBX (auto-increment). |
| `owner` | Owner (login) | string | 0..1 |  | maxLength=120 | Login of the user whose dashboard it is. |
| `title` | Title | string | 1..1 |  | maxLength=200 | Title of the widget (at most 200 characters). |
| `kind` | Shows | string | 1..1 | `COUNT` | maxLength=40; Values: `COUNT` (A count), `LIST` (A list), `BREAKDOWN` (A breakdown by a field), `DQ` (Data quality scores), `PENDING` (What waits for me) | COUNT, LIST, BREAKDOWN (by a field), DQ (data quality scores) or PENDING (what waits for me). Default COUNT. |
| `search` | Saved search | string | 0..1 |  | Foreign key → /root/SavedSearch | Saved search the widget is built on (COUNT, LIST, BREAKDOWN). |
| `breakdownBy` | Breakdown by | string | 0..1 |  | maxLength=40; Values: `kind` (Kind), `domain` (Domain), `sensitivity` (Classification), `source` (Source), `dqStatus` (Quality status), `certified` (Certified) | Field of a BREAKDOWN widget: kind, domain, sensitivity, source, dqStatus or certified. |
| `position` | Position | int | 0..1 | `0` |  | Order on the dashboard. |
| `width` | Width | string | 0..1 | `1` | maxLength=40; Values: `1` (One column), `2` (Two columns), `3` (Full width) | 1 (one column, default), 2 or 3 (full width). |

---

### Table `StructureChange` — Planned structure changes

*Schema description:* Tables and columns planned on a source, prepared by one steward and approved by another. The catalog writes their DDL, ODCS contract and dbt schema; it never runs the DDL.

**Purpose.** A set of tables and columns a source does not have yet, designed in the catalog (planned structures, lots 1 and 2 of the framing note of 2026-12-03).

**Life cycle.** StructureChangeTrigger: created as DRAFT with the creator as `preparedBy`, whatever the creation says; status, decision and delivery change only through `StructureChanges.decide` / `deliver` (catalog tools service: Approve, Reject, Mark as delivered); a change of `title`, `source` or `reason` by hand makes the editor the author and sends the change back to DRAFT. Approve: a steward other than `preparedBy`, and `PlannedStructures.problems` empty. Mark as delivered: an APPROVED change, any steward. Deleting a change deletes its rows (`handleAfterDelete`).

**Identification.** Primary key `/id` (auto-increment int). Record label `${./title}`.

**Form and rights.** Record form `CatalogForm`: fields, tab **Tables and columns** (its rows), tab **DDL and files** (`StructureArtifactsPane`, STEWARD). Rights (`CatalogTableRights`): read with any catalog right; written, created and deleted with STEWARD.

**Technical properties.** path `/root/StructureChange`; primary key `/id`; record label `${./title}`; record form `CatalogForm`; trigger `StructureChangeTrigger`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `id` | Id | id (int) | 1..1 |  | autoIncrement |  |
| `title` | Title | string | 1..1 |  | maxLength=255 |  |
| `source` | Source | string | 1..1 |  | Foreign key → /root/Source | The platform the tables and columns are planned on: its type gives the dialect of the DDL. |
| `reason` | Why | text | 0..1 |  | maxLength=4000 | What the change is for: read by the person who approves it. |
| `status` | Status | string | 1..1 | `DRAFT` | maxLength=40; Values: `DRAFT` (Draft, to approve), `APPROVED` (Approved, to deliver), `DELIVERED` (Delivered to the platform team), `REJECTED` (Rejected) |  |
| `preparedBy` | Prepared by | string | 0..1 |  | maxLength=120 |  |
| `preparedAt` | Prepared at | dateTime | 0..1 |  |  |  |
| `approvedBy` | Decided by | string | 0..1 |  | maxLength=120 | Who approved or rejected the change: never who prepared it. |
| `approvedAt` | Decided at | dateTime | 0..1 |  |  |  |
| `deliveredBy` | Delivered by | string | 0..1 |  | maxLength=120 |  |
| `deliveredAt` | Delivered at | dateTime | 0..1 |  |  |  |
| `items` | Tables and columns | string | 0..0 |  | Association ← /root/StructureChangeItem/change |  |

### Table `StructureChangeItem` — Planned tables and columns

*Schema description:* One table or column of a planned structure change.

**Purpose.** A New table row per planned table, then a New column row per column with the same schema and table; New column on a table the source has, Change of type and New reference work on existing tables. Read by `PlannedStructures` (DDL, dbt schema, ODCS contract) and by the Model tab of the source.

**Life cycle.** StructureChangeItemTrigger: names trimmed, `columnName` emptied on a New table row; refused when the change is APPROVED or DELIVERED; a row created, changed or deleted by hand in a DRAFT or REJECTED change makes the editor the change's author and sends it back to DRAFT.

**Identification.** Primary key `/id` (auto-increment int). Record label `${./operation} ${./schemaName} ${./tableName} ${./columnName}`.

**Form and rights.** Record form `CatalogForm`, fields only. Rights (`CatalogTableRights`): read with any catalog right; written, created and deleted with STEWARD.

**Technical properties.** path `/root/StructureChangeItem`; primary key `/id`; record form `CatalogForm`; trigger `StructureChangeItemTrigger`.

| Attribute | Label | Type | Card. | Default | Constraints | Definition |
|---|---|---|---|---|---|---|
| `id` | Id | id (int) | 1..1 |  | autoIncrement |  |
| `change` | Change | string | 1..1 |  | Foreign key → /root/StructureChange |  |
| `operation` | What | string | 1..1 | `ADD_COLUMN` | maxLength=40; Values: `ADD_TABLE` (New table), `ADD_COLUMN` (New column), `CHANGE_TYPE` (Change of type), `ADD_REFERENCE` (New reference (foreign key)) | New table: one row for the table, then one New column row per column with the same schema and table. New column on a table the source has: ALTER TABLE. |
| `schemaName` | Schema | string | 0..1 |  | maxLength=255 | As the source spells it (DB.SCHEMA for another database). |
| `tableName` | Table | string | 1..1 |  | maxLength=255 |  |
| `columnName` | Column | string | 0..1 |  | maxLength=255 | Empty on a New table row. |
| `position` | Position | int | 0..1 |  |  |  |
| `dataType` | Type | string | 0..1 |  | maxLength=40; Values: `STRING` (Text), `INTEGER` (Integer), `DECIMAL` (Decimal), `BOOLEAN` (Yes / no), `DATE` (Date), `TIMESTAMP` (Date and time), `BINARY` (Binary), `JSON` (JSON) |  |
| `length` | Length | int | 0..1 |  |  | Text: maximum characters; empty: the platform default. |
| `precision` | Precision | int | 0..1 |  |  | Decimal: total digits. |
| `scale` | Scale | int | 0..1 |  |  | Decimal: digits after the point. |
| `nativeType` | Native type | string | 0..1 |  | maxLength=120 | Written as is in the DDL instead of the type the catalog derives (e.g. VARIANT, GEOGRAPHY). |
| `nullable` | Nullable? | boolean | 0..1 | `true` |  |  |
| `primaryKey` | Primary key? | boolean | 0..1 | `false` |  |  |
| `referencedTable` | Points to (table) | string | 0..1 |  | maxLength=500 | Qualified name of the table this column points to (schema.table), a table of the source or one planned in the same change. |
| `referencedColumn` | Points to (column) | string | 0..1 |  | maxLength=255 | Empty: the key of that table. |
| `businessName` | Business name | string | 0..1 |  | maxLength=255 |  |
| `description` | Description | text | 0..1 |  | maxLength=4000 |  |
| `glossaryTerm` | Glossary term | string | 0..1 |  | Foreign key → /root/GlossaryTerm |  |
| `sensitivity` | Sensitivity | string | 0..1 |  | maxLength=40; Values: `PUBLIC` (Public), `INTERNAL` (Internal), `CONFIDENTIAL` (Confidential), `RESTRICTED` (Restricted) |  |
| `owner` | Data owner | string | 0..1 |  | Foreign key → /root/Person | New table: who will be accountable for the data. |

## 5. Known gaps and documentation discrepancies

Points where the handover guides and the code disagree, or where a feature is incomplete.

*Note for 1.6.0:* items 1 to 34 and the tables of 5.2 were recorded on revision `34913fb` (2026-09-14) against the guides
of that date; the guide sections they cite (GUIDE, USER-GUIDE, README lots) have been rewritten since, so a cited section
number may no longer match. For 1.6.0 only the points marked *1.6.0* were checked again against the code; the others
were not re-checked.

### 5.1 Catalog engine: scanning, profiling, lineage, classification, governance
#### 5.1.1 Documentation versus code

1. **GUIDE §5.2 (startup)** lists five steps. The code does more: `Stewardship.install`, `People.migrate` (runs even with `seedConfig=false`), `CollibraFlows.ensure`, `LlmTagging.install` and `TagReviews.install` (startup sweep).
2. **`seedConfig=false` also skips the `TaggingSettings` and `GovernanceSettings` DEFAULT records.** GUIDE §5.2 speaks only of tags and domains. Without the governance record the link secret is empty, so approval links can never be issued or verified. The GUIDE statement "signing secret generated at installation" then does not hold.
3. **GUIDE §4** says "Triggers declared: Source, Column, ProfileSnapshot, Alert, AccessRequest, TagSuggestion, ColumnSample". `JobTrigger` is also declared in the XSD. It says "CatalogForm on all fifteen tables" although the model has eighteen. The service list omits `TagReview`.
4. **GUIDE §5.1** says `CatalogSchemaExtensions` "registers the marketplace service". It registers four services. The §5.1 trigger list also omits `Job`, and it omits all lot 14–19 classes (People, Stewardship, ExternalApprovals, Freshness, TagReviews, LlmTagging, enumerations).
5. **GUIDE §5.3** gives "11 rules" for the scan and scan-columns flows. The code writes **12** each (the `url` and `expression` rules were added later).
6. **GUIDE §3.3**: "A manual edge confirmed by an event becomes OPENLINEAGE". In code, **any** existing edge with the same endpoints becomes OPENLINEAGE/100 on a run event, including a `PLATFORM` edge. Only declarations protect PLATFORM and OPENLINEAGE origins. A run event also re-attaches the edge's `job`.
7. **GUIDE §3.3**: "assets are not marked as seen" for declarations. That holds for existing assets. Assets and columns **created** by a declaration get `firstSeen`/`lastSeen = now`, and so do edge `firstSeen`/`lastSeen` for new edges.
8. **GUIDE §3.2** (drift): "a distinct count that changes 3×". The code also requires an absolute change ≥ 10, which is hard-coded. The reason text shows *last → now*, but detection compares with the *average of up to 7 previous days*. The null-rate score is an absolute delta while the other scores are relative, so `driftScore ≥ 1` (CRITICAL) can hardly come from the null rate.
9. **GUIDE §3.6 and the `TrustScoreFunction` javadoc**. The javadoc says the 5-point fallback applies "when the frequency is unknown but the asset was seen recently". In code it applies when no refresh is known or no period applies, **and** the asset was seen or refreshed within 2 days. An asset refreshed with a known frequency but late gets 0, not 5. The governance classification point also counts `Asset.sensitivity`, not only columns. An asset with no columns still gets "no column in drift" (+15).
10. **`Tagging` javadoc**: "off unless `-Debx.catalog.llm.connector` is set". Since lot 16 the `TaggingSettings` record governs, and the property is only a fallback.
11. **`LlmTagging` javadoc and `LlmConnectorEnumeration` documentation** mention Claude, OpenAI, Azure OpenAI and OpenAI-compatible endpoints. The code also supports Google Gemini/Vertex, Azure AI Foundry, Mistral and Ollama. GUIDE §1 lists them all.
12. **`TagReviews` class javadoc and GUIDE §3.5 ("Deciding the suggestions")**: "offered to the asset's steward, else its owner, when that is an EBX user, else to the administrators". This is superseded by lot 17 `Stewardship`: domain steward and owner are fallbacks, roles are supported, and the governance profile replaces "administrators". GUIDE §8 still says "offered profile of the review task (`Badministrator` today; the data owner is a string, not an EBX profile)", which is stale.
13. **`AlertTrigger` javadoc** talks of the mapping "Catalog alert: <channel>". The label is the fixed constant `Catalog alert: ChatWebhook`, even when `-Debx.catalog.alertConnector` points to another connector. The flow is created on that connector under the same label.
14. **GUIDE §3.14 / `People.migrate` javadoc**: "kind TEAM for a mailbox without a dot in its local part". The code applies the rule to **any** value without a dot, e-mail or not ("jdoe", "Finance BI" → TEAM).
15. **The `CatalogInstaller.seed` log line** says "the tagging settings" when only the governance record was created, because both use one counter.
16. **GUIDE §3.15 / §5.3**: "the lineage flow … confidence from the feed, else 90". The code adds two IF_EMPTY rules on `./confidence` (the feed value, then constant 90). The effective result depends on the order in which Connectors applies rules.

#### 5.1.2 Behaviour worth documenting as limits

17. **`TagSuggestionTrigger`**: `handleBeforeModify` and `handleAfterModify` ignore the `enabled` property. Only `handleAfterCreate` honours it.
18. **`SourceTrigger`** does not check `Source.active` (flows are created for an inactive source on create). A change of `grantSql` or `revokeSql` does not update the `sql` input of an existing access flow, and a change of `active` is not watched.
19. **`CatalogFlows.syncInput`** *creates* a `schemas` input on usage, lineage and jobs flows that were created without one (non-BI usage and lineage). The creation code deliberately omitted it.
20. **`AccessRevocationTask`** launches a new revocation workflow at every run for every request still GRANTED past `revokeAt`, with no guard against an instance already running. *1.6.0: corrected.* A launch is stamped on the request (`revocationLaunchedAt`); while the request stays GRANTED it is launched again only after the task property `retryMinutes` (default one day).
21. **`Tagging` name hints are substring matches** on short tokens (`tel`, `pay`, `pan`, `rib`, `nom`, `rue`, `zip`, `mail`, `city`, `secu`, `dob`). They yield NAME suggestions on unrelated names (for example "hotel_id", "company", "nominal", "attribute"), all PENDING with confidence 60.
22. **Language-model queueing** happens only when no candidate at all was found. A column whose candidates were all filtered out by `write` (open suggestion or remembered rejection) is not queued.
23. **`LlmTagging.run` write procedure** runs without `setAllPrivileges`, unlike the other background procedures. It relies on the permissions of the module system session or of the calling user.
24. **`LlmTagging.Report.proposals`** is filled before the PERSONAL_DATA filter and the duplicate or rejection checks. Its count (the "tag(s) proposed" summary) can exceed what `items` holds.
25. **`Stewardship.onBehalfOf`** returns null when the responsible code has no Person row. A decision taken by someone else for a free-text responsible is then not recorded as "on behalf".
26. **`ExternalApprovals.verify`** re-signs with the `approver` stored on the request. Re-routing the request to another approver invalidates links already sent (safe, but undocumented).
27. **Drift and type-change alerts** have recipients only when downstream impacts exist. The owner of the drifted or changed asset itself is never a recipient.
28. **`Freshness.products`** reads every DataProduct row on each refreshed asset (a scan of the whole table).
29. **`OpenLineageImporter`** never updates an existing column (type, lastSeen) and matches edges by endpoints rather than by `edgeKey`.
30. **`normalisedType`** maps `INTERVAL` and `POINT` to INTEGER ("contains INT").

#### 5.1.3 Unwritten or unused model and code elements

31. No backend code writes these fields (*1.6.0: list checked again*):
    - Source: `lastScanMessage` (`lastScanAt` and `lastScanStatus` are written by the scan flow in Connectors, as the
      comment of `SourceTrigger` says; the catalog reacts to the change, section 2.14);
    - Alert: `sentAt`; status FAILED; kinds METADATA_PUSH, SCHEMA_CHANGE and OTHER (ACKNOWLEDGED, `acknowledgedBy` and
      `acknowledgedAt` are written since September: see the table Alert);
    - AccessRequest: `grantRunId`;
    - ProfileSnapshot: `stdDev`, `runId`;
    - Asset: `tags`, `scanConfidence`, `scanRationale` (Asset DEPRECATED is now written by a rejected onboarding,
      `CatalogCuration`; Column DELETED by `ColumnPresence.sweep`);
    - Column: `sampleFilled`, `sampleExample`, `lastTagSyncAt`, `tagSyncStatus`;
    - LineageEdge: origins DBT and MANUAL; TagSuggestion: origin MANUAL;
    - GlossaryTerm: `termType`, `formula`, `unit`; Source: `dbtManifestUrl`, `dbtManifestFetchedAt`;
    - TrustSettings: the weight and threshold fields (the stored trust score uses fixed points, section 2.9);
    - MetadataPush: `appliedAt`, `result`, statuses APPLIED and FAILED (a push is prepared and approved, never applied
      by the module);
    - DQRuleRun: `failureSamples` (kept for old rows; new runs write `failedKeys`).
32. `CatalogFlows.flowIds` is dead code, and `CatalogFlows.platformFlows(…)` without an operations set (the 6-argument overload) is unused within scope.
33. `GovernanceSettings.notifyExternal` is read into `Stewardship.Settings` but only used outside this scope (`AccessRouteBean`).
34. **Status per GUIDE §1 and §8**: The access-revocation schedule must be registered by hand. Data-product output ports (§8.1) are design only. *1.6.0:* output ports exist (table `OutputPort`, process `PORT_PUBLISH`, workflow `CatalogPortPublish`, section 3.8).
35. *1.6.0:* two schema descriptions contradict the code: `AssetView` (rows are written only with `-Debx.catalog.usage.recordViews=true`, one per user, asset and day) and `AssetAuditLog` (13 audited fields and a CREATE row, no DELETE row, no screen reads it). The table sections of chapter 4 give the code's behaviour.

### 5.2 User interface, workflows, REST API and tooling
#### 5.2.1 Documentation vs code

| Topic | Documentation | Code |
|---|---|---|
| Perspective sections | USER-GUIDE §2: four sections (Marketplace, Catalog, Governance, Pipelines), Governance = 5 items | *1.6.0:* eight sections (Workflow, Marketplace, Catalog, Quality and observability, Data quality, Governance, Pipelines, Settings), 59 menu items, installed by the module at start-up (section 3.9) |
| Reviewing tag suggestions | USER-GUIDE §7: open a suggestion and set its status by hand; `form.rel.suggestions.help` says "accept or reject them from the suggestion record" | The `TagReview` service (bulk decisions, LLM panel) and the `CatalogTagReview` workflow are the intended path since lot 14; the guide and the help text were not updated |
| Tag review routing | `TagReviews` Javadoc and README lot 14: steward else owner "when that is an EBX user, else to the administrators" | Since lot 17: asset steward → asset owner → domain steward → domain owner, role offering and governance profile (`Stewardship`) |
| Access request flow | USER-GUIDE §6: the reviewer finds the task in the inbox | Also role offering, governance stand-in and signed approval links (not mentioned in the user guide) |
| Stylesheets | GUIDE §5.1 lists `marketplace`, `record-form`, `explorer` css | `tag-review.css` also exists |
| `module.xml` | GUIDE §5.1: "the AccessRequestStatusBean declaration" | *1.6.0:* five beans and one AJAX component (section 3.1.1) |
| REST resources | GUIDE §5.1: `rest/{CatalogRestApplication, CatalogResource}` `/openlineage` | *1.6.0:* `CatalogResource`, `ApprovalResource`, the MCP endpoint and the `CsrfGuard` filter (sections 3.6, 3.7) |
| Workflow models | GUIDE §5.1 / §5.4: "the three workflow models" | *1.6.0:* six models (`CatalogPortPublish` added, section 3.8) |
| UI class list | GUIDE §5.1 omits `TagReviewUserService`, `TagReviewServiceDeclaration` | Present |
| Record forms count | README lot 12: CatalogForm declared on the 15 tables | *1.6.0:* 41 `recordForm` declarations on 44 tables; 31 layouts (section 3.3.1) |
| Companion material location | GUIDE §5.1/§5.5: a local folder outside the repository | Shipped in the repository under `tools/` |
| Approval page | Label "Comment (required to refuse)" | No server-side check: a refusal without comment is accepted |
| Marketplace duration | Modal `max=730` | Server enforces only ≥ 1 |
| "View my requests" | Link label | Opens the whole `AccessRequest` table, not filtered on the user |
| Config kit | GUIDE §5.5: `--export` captures tags, domains and glossary | Also exports `Person`; *1.6.0:* `catalog-config.json` holds Tag, Domain and GlossaryTerm, and is packaged with the module (section 3.10.1) |

#### 5.2.2 Code-level observations

- `MarketplaceUserService.number` returns 999 for a missing number; the marketplace shows a trust badge of 999 ("high")
  for a record with no score (the explorer handles 999, the marketplace does not). *1.6.0:* trust scores are stored
  (section 2.9); a record never scored yet has none until its first computation. Not re-checked in the marketplace code.
- Source explorer calls `script(pWriter, "platform")`: the sessionStorage handoff looks for `platform`, which no button
  sets; only the asset explorer's `source` handoff is used. The `data-jump-source` handler has no emitting element
  (dead code).
- `LLM_DISCARD` and `LLM_DECIDE` do not re-check `canAskModel`; they are protected only by the panel being rendered
  and the per-list token.
- The marketplace creates requests and the tag review writes decisions with the user's own permissions (no privilege
  elevation): users without write rights on `AccessRequest` / `TagSuggestion` get the failure notice.
- A forced resume of `ExternalApprovalWaitTask` always refuses the request.
- `AccessRequestStatusBean` with `FAILED` overwrites the approval's decision comment with the connector report.
- `EXPIRED` status is handled by `transition` and the trigger but no workflow or task sets it.
- `CatalogAlertDispatch` and `CatalogSample` declare `moduleName: ebx-connectors`; the other three
  `ebx-data-catalog`.
- `CatalogTagReview` variable `reviewer` is passed at launch but read by no step.
- `extend_xsd.py` main block patches a Companies.xsd at the path given by `COMPANIES_XSD`; only its helpers are
  used by the catalog.
- Several demo scripts hard-code `http://localhost:8080` and `admin:admin` (`seed_source.py`, `seed_products.py`,
  `seed_history.py`, `seed_lineage.py`, `seed_more.py`, `openlineage_*.py`, `seed_lineage_volume.py`) while others
  honour `EBX_URL` / `EBX_AUTH`; `install_demo.sh` exports the variables anyway.

#### 5.2.3 Unfinished (per README / GUIDE)

- `AccessRevocationTask`: code done, Task-scheduler registration manual (GUIDE §8).
- Per-profile perspective permissions: UI only, not automated by `perspective.py`.
- Approval links are a bearer secret; GUIDE §3.14 recommends keeping them off while the alert channel is a shared chat
  webhook (the demo default).
- Data products published as a whole (contract, output ports, per-port access requests, port chips on marketplace
  cards): design only (GUIDE §8.1), nothing in the UI code. *1.6.0:* output ports, their contract and their
  publication exist (sections 3.7.1, 3.8, tables `DataProduct` and `OutputPort`); per-port access requests and
  marketplace port chips were not re-checked.
