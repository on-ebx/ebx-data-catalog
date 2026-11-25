# ebx-data-catalog

> This repository is published automatically from ON EBX's development repository at every change of its main
> branch. A change made here is overwritten by the next publication: report issues and propose changes to ON EBX.

An **active data catalog for ON EBX 6.3**: it inventories the tables, views, dashboards and files of
the systems around EBX (and EBX itself), profiles them daily, detects drift and type changes,
follows column-level **lineage** (OpenLineage, platform lineage views, foreign keys), classifies
personal and sensitive data with **tag suggestions**, computes a **trust score**, publishes **data
products** in a **marketplace** where users **request access** through an approval workflow that
opens the grant on the source, and exposes everything to AI agents through the `data-access` MCP
server of EBX. Ingestion and diffusion go through the
[ebx-connectors](https://github.com/on-ebx/ebx-connectors) module (JDBC, Snowflake,
Databricks, Power BI, Collibra, chat webhooks…): the catalog never calls Connectors in Java, it
writes flows into its dataset and lets them run.

| Folder | Content |
|---|---|
| [`ebx-data-catalog/`](ebx-data-catalog/) | the EBX module: Java sources (`com.on.ebx.catalog`), data model (`DataCatalog.xsd`), stylesheets and icons, [`README.md`](ebx-data-catalog/README.md) (what each lot adds) and [`GUIDE.md`](ebx-data-catalog/GUIDE.md) (the complete reference: scope, architecture, functional tour, model, technical reference, build and deploy rules, platform rules learned) |
| [`tools/`](tools/) | `build_xsd.py` (regenerates the data model — never edit the XSD by hand), `install.sh`, `package.sh` (release war and zip, versioned from git), `smoke.sh` (post-install check), `config/` (the seeded tags and domains, exportable and loadable with `load_config.py`), `demo/` (an H2 warehouse, seed scripts, OpenLineage events, live incidents with undo, the EBX instance described in its own catalog), `workflows/` (the six workflow models — access request, access revocation, alert dispatch, tag review, sample, output-port publish — importable with the workflow MCP tools), `perspective/` (the `DataMarketplace` perspective as a file) |

Operators: see [`ebx-data-catalog/docs/OPERATIONS.md`](ebx-data-catalog/docs/OPERATIONS.md) (install, every JVM property and stored setting, production security settings, background work, upgrade, diagnosis, known limits).

## Highlights

- **Model**: 27 flat tables under `/root` — Domain, Tag, TaggingSettings, Person, GovernanceSettings, Favorite,
  ProcessWorkflow, GlossaryTerm, Source, Asset, Column, Job, Run, LineageEdge, ProfileSnapshot, Alert, TagSuggestion,
  TermSuggestion, ColumnSample, DataProduct, AccessRequest, CustomAttributeDefinition, Policy, OutputPort, ProductField,
  AccessRight, BackgroundTask.
- **Sources and scanning**: creating a `Source` on a Connectors connector generates the flows its
  connector actually offers (scan, columns, profile, sample, usage, lineage, jobs, grant, revoke),
  idempotent by label. SQL databases, the EBX instance itself and Kafka topics (fields inferred from
  the latest messages) are all profiled; a sampled profile is shown as an estimate.
- **Profiling and drift**: one `ProfileSnapshot` per column per day; drift against the previous day
  and the 7-day mean raises an `Alert` with the downstream impact computed from the lineage.
  **Re-profile this table** from an asset's *Columns* tab, with run-time inputs passed to Connectors.
- **Lineage**: OpenLineage receiver (`POST /ebx-data-catalog/rest/v1/openlineage`), Snowflake and
  Databricks access history, Power BI, Collibra, foreign keys of EBX models, and the Connectors flows
  (observed on every run, declared as soon as a mapping exists); asset-level map grouped and filtered
  for hubs with hundreds of links, column-level edges on every record.
- **Freshness**: `lastRefreshedAt` set by completed runs and carried to the data products; it feeds
  the trust score.
- **Classification**: regex on sampled values and column-name hints, both data of the Tag table →
  `TagSuggestion`, auto-applied when confident; sensitivity rolled up to the asset. An optional
  language-model pass (any `llm` connector: Claude, OpenAI, Gemini, Azure OpenAI, Mistral, Ollama)
  classifies what rules left open, automatically or on demand with a decision per proposal.
- **Tag review**: workflow per asset with bulk accept / reject, remembered rejections and tags taken
  back.
- **People and who decides**: owners, stewards and experts are `Person` rows, optionally tied to an
  EBX user or role; tag reviews and access approvals go to them, or to a governance profile deciding
  on their behalf, or through a signed single-use approval link.
- **Marketplace**: products first, then assets by domain; word search understands glossary synonyms;
  "Request access" → `AccessRequest` → approval workflow → `GRANT` executed by Connectors →
  timed revocation.
- **Record forms on every table** (`CatalogForm`): hero band, computed counters, themed panels,
  related-record tabs (columns, lineage, flows, runs, requests, alerts, profile history…).
- **Explorers**: the whole inventory by source with health filters (drift, unclassified,
  undocumented, not profiled), and the sources with their counters, scan state and flows.
- **Perspective** `DataMarketplace`: Workflow / Marketplace / Catalog / Quality and observability /
  Governance / Pipelines / Settings sections with coloured SVG icons, defined in `tools/perspective/DataMarketplace.json` and installed
  by `tools/perspective/perspective.py` (needs the `ebx-perspective-admin` module to create it).

## Requirements and build

- ON EBX 6.3 (developed against a 6.3.0-dev build) with the **ebx-connectors** module deployed.
- Java 8 target (`javac --release 8`); the module compiles against the jars of an EBX server
  project only — no Maven: `ebx-data-catalog/build.sh [output-dir]` with `EBX_LIB_DIR` pointing at
  the server's `lib/` folder (it must hold `ebx-lib.jar`, FastTrack's name, or `ebx.jar`, the standard distribution's: same jar). The `.project` / `.classpath` are Eclipse files referencing a sibling
  server project named `ebx-ps-fasttrack-server`; adapt the reference to your own server project.
- Deploy as a Tomcat context with `docBase = src/main/webapp` and `target/classes` mounted as
  `WEB-INF/classes` (see `GUIDE.md` §6). A full Tomcat restart is required after every class change.
- **Release war** (`tools/package.sh`): self-sufficient on a standard ON EBX `lib/`. It embeds Jackson 2.18.12 (core, databind, annotations,
  dataformat-yaml) and SnakeYAML 2.3 in `WEB-INF/lib` (1.4.1; 1.4.0 had 2.14.2 and 1.33), pinned by SHA-256 and Maven coordinates in `tools/embedded-jars.sha256` (no jar is committed;
  they are read from `EBX_JAR_SOURCE_DIR`, which `build.sh`, `tools/test_local.sh`, `tools/install.sh` and `tools/package.sh` all need), with their Apache 2.0 notices
  (`THIRD-PARTY-NOTICES.md`), asks OSV about them before building (`tools/deps_check.sh`, accepted advisories in `tools/DEPS-KNOWN.txt`), and checks the war it writes
  with `tools/check_war_selfcontained.sh`. Install it together with the ebx-connectors war; the catalog also starts without it (reduced, see
  `OPERATIONS.md` section 0). Details and what was measured: `OPERATIONS.md` section 2.6.
- Startup (`CatalogInstaller`) creates the `DataCatalog` dataspace and dataset and seeds the
  configuration (`-Debx.catalog.seedConfig=false` to skip); sample data is opt-in
  (`-Debx.catalog.seedDemo=true` or `tools/demo/install_demo.sh`).

The demo scripts default to `http://localhost:8080` and `admin:admin` (`EBX_URL`, `EBX_AUTH`); the
shell helpers that locate the server take `EBX_WORKSPACE`.

## Status

Lots 1 to 26 are delivered and were run on a test instance (see `ebx-data-catalog/README.md`, one
entry per lot): inventory and profiling (SQL, EBX, Kafka), drift alerts, OpenLineage and the
journey / radial / attribute lineage views, tag suggestions and their review, people and approval
routing, freshness, the marketplace with favorites and the data product explorer, and the
language-model pass against OpenAI and Ollama.

Data product publication (lots 25 and 26) was run end to end against a real Snowflake account:
publishing a product to a table and to an organizational listing, and the SLA sweep of output ports
(republication before a breach, one alert per breach). The scheduled sweep is registered in
simulation (`dryRun=true`) until it is switched on, and the fix that re-arms an alert after a
republication (PR #14) is merged and deployed but has not been seen running yet. Since 2026-10-04 a publication also carries the
glossary into Snowflake: column comments and tags, and a semantic view with the synonyms (`GUIDE.md` §3.17).

What has not been run against the real system:

- **Power BI**: recorded scan and a fake tenant only. **Collibra**: an in-memory Collibra only.
  **Databricks**: offline tests only.
- **Language-model providers**: Gemini / Vertex AI, Azure OpenAI and AI Foundry, and Mistral were
  never called (OpenAI and Ollama were).
- **Snowflake usage and lineage flows** (`ACCOUNT_USAGE`): offline only; the scan, profile, sample
  and publication flows ran on a real account.
- **Incremental publication** and deletions of a published data product: not implemented (full
  reload only).

`GUIDE.md` §3.17 and §8.1 describe data product publication; the per-lot status is in
`ebx-data-catalog/README.md`.

## License

Copyright 2026 ON EBX. Apache License 2.0 — see [LICENSE](LICENSE) and [NOTICE](NOTICE).
