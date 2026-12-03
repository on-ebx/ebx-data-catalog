# ebx-data-catalog — operator guide

For the person who installs, configures, upgrades and runs the `ebx-data-catalog` module on an ON EBX 6.3 server and
did not write it. This guide describes **version 1.4.3** (the code of 1.4.2: 1.4.3 changes documents only). Where the code and a guide disagree, the code is followed and the disagreement is
stated in one line. What changed from one version to the next is in
[RELEASE-NOTES.md](RELEASE-NOTES.md), and how to move an installation is in [UPGRADE.md](UPGRADE.md).

What the catalog does is in the [user guide](USER-GUIDE.md), the functional and technical [GUIDE](../GUIDE.md) and the
per-lot [README](../README.md); [REFERENCE.md](REFERENCE.md) has the data model. This file is only about running it and
links to those sections instead of repeating them.

## 0. Prerequisite: ebx-connectors (read this before you install)

**ebx-connectors is a firm prerequisite for everything the catalog does by itself**, not an option. The catalog stores, shows,
searches and governs metadata; it does not read any source, send any message, run any SQL or call any model: every one of
those acts is a Connectors flow, a Connectors script step in a catalog workflow, or a call through Connectors' contract
(`ebx-connectors.sibling`). Without the module the catalog is a passive store. Verified in the code
(`CatalogFlows.java`, `CollibraFlows.java`, `LlmTagging.java`, `ConnectorsContract.java`) and in the six workflow models of
`tools/workflows/`: five of the six name a Connectors bean (`ConnectorScriptTaskBean`, `ProductPublishTaskBean`); only
`CatalogTagReview` does not.

| | Without ebx-connectors |
|---|---|
| **Works** (read in the code) | The dataset and its seed; the rights; every screen (home, marketplace, explorers, glossary, favorites); the seven MCP tools and the REST routes; **`POST /v1/openlineage`**, so another emitter (dbt, Airflow, Spark, a script) can feed assets, columns, lineage, jobs and runs; manual entry and editing of sources, assets, columns, terms, tags; the tag review and glossary review screens and the `CatalogTagReview` workflow (its steps are the catalog's own); the product wizard (it writes `DataProduct` and `OutputPort` rows); the triggers (drift, type change, trust score, alert rows); retention; the status route. |
| **Does not work** | **Scans, profiles, samples, usage, lineage and job flows of a source**: saving a `Source` creates no flow (`CatalogFlows.ensure` answers "no flow created: ...", WARN `[data-catalog] source S: flows not created: ...`), so nothing is ever read from a database, a BI tool or a file. The demo source (`ebx.catalog.seedDemo`) is not seeded (INFO `demo source not seeded`). **Alert delivery**: an `Alert` row is created, the `CatalogAlertDispatch` workflow has only a Connectors step and the alert flow is not created (silently: no log line when the Connectors dataset is absent), so the alert stays `NEW`. **Access requests**: a request can be filed, routed and approved or rejected by the catalog's own steps, but the step "Open the access" of `CatalogAccessRequest` is a Connectors step that runs the source's `grantSql`, and the step "Close the access" of `CatalogAccessRevoke` runs `revokeSql`, so an approved request never reaches `GRANTED` and nothing is revoked. **Publication of a data product** (`CatalogPortPublish`: the Publish button, the route, `PortSlaTask`): the publication itself is `ProductPublishTaskBean`. **Language-model passes** (tagging, glossary suggestions, usage draft, semantic classification): they need an `llm` connector, read from the Connectors dataset or asked through its contract (`LlmTagging.unavailable`). **Sampling** (`CatalogSample`). **Collibra flows**. |

With ebx-connectors present but older than the contract `ebx-connectors.sibling` 1.x the catalog falls back to writing mapping
rows and reading connector rows itself (section 1, "Other modules it needs"); that path still needs the Connectors dataset.
Install and start ebx-connectors first, then the catalog; upgrade the two together (section 7.1).

## 1. What the module is and what it needs

`ebx-data-catalog` (Java package `com.on.ebx.catalog`, module name `ebx-data-catalog`, web context
`/ebx-data-catalog`) inventories the tables, columns, jobs and lineage of the systems around EBX, profiles and
classifies them, publishes data products, and runs an access-request approval workflow. Its data is in the dataspace
and dataset `DataCatalog` (44 tables, `DataCatalog.xsd`). **The module pulls nothing by itself**: scans, profiles and
samples run as Connectors flows that the catalog writes into the Connectors dataset and that someone or something
starts (GUIDE §3.15).

| Item | What was read |
|---|---|
| EBX version | ON EBX 6.3. `web.xml` is Jakarta EE and the REST layer uses `jakarta.ws.rs`: an EBX 6 build on Tomcat 10 or later. |
| Java level | `ebx-data-catalog/build.sh` compiles with `javac --release 8` against `$EBX_LIB_DIR/*` only (default `<module>/../ebx-ps-fasttrack-server/lib`); the Eclipse `.classpath` points at JRE 21. Do not mix the two compilers in one `target/classes` (they name inner-class accessors differently, GUIDE §6). |
| Other modules it needs | `ebx-connectors` (**firm prerequisite**, section 0: without it nothing is scanned, sent, granted or published). **Since audit D-18 (wave 11)**, when ebx-connectors offers its contract `ebx-connectors.sibling` 1.x (start log `[data-catalog] ebx-connectors contract ebx-connectors.sibling 1.0.0 offered: ...`), the catalog declares its flows through it (`flows.get`/`flows.put`, by label) and asks the language model through it (`llm.ask`): it reads no API key and writes no mapping row. With an older ebx-connectors (WARN `[data-catalog] ebx-connectors contract not usable: ...`) it falls back to what it did before: it writes flows, as data, into the Connectors dataset and reads connector rows (including the stored API key of an `llm` connector) as data. Without it the catalog is a passive store fed by the OpenLineage route: what that means, feature by feature, is section 0. **Since audit D-18 (wave 10)** every table and field of
the Connectors model the catalog reads or writes is named in one class, `ConnectorsContract`, grouped by feature (`FLOWS`:
Connector, Mapping, MappingInput, MappingRule; `LANGUAGE_MODEL`: Connector with its key and timeouts, ConnectorProperty;
`PUBLICATION_REPORT`: Publication.report; `CONNECTOR_PROPERTIES`: ConnectorProperty). The start logs one line
`[data-catalog] ebx-connectors contract: ...` (INFO when all is there, WARN naming what is missing), the status route reports
it (`connectors`, section 8), and a feature whose structures are missing is off with a message on screen (the Flows tab of a
source, the language-model passes, the validation of `TaggingSettings.llmConnector`) instead of failing later. `ebx-perspective-admin`: only to create the `DataMarketplace` perspective the first time (`tools/perspective/perspective.py`). The EBX workflow engine and six workflow models (section 2.3). |
| Other modules that depend on it | `ebx-connectors` posts OpenLineage events to `POST /ebx-data-catalog/rest/v1/openlineage`; `ebx-mdm-factory` posts its declared lineage there and writes `DataProduct`/`OutputPort` rows as data. |
| Jars | **Five, in the war's `WEB-INF/lib`** (since 1.4.0, audit X3-07; replaced in 1.4.1, audit X3-08): `jackson-core`, `jackson-databind`, `jackson-annotations`, `jackson-dataformat-yaml` **2.18.12** and `snakeyaml` **2.3** (1.4.0 had 2.14.2 and 1.33, with 15 OSV advisories), pinned by SHA-256 and Maven coordinates in `tools/embedded-jars.sha256`, Apache License 2.0 (`THIRD-PARTY-NOTICES.md`, `META-INF/licenses/` in the war, `licenses/` in the zip). A standard ON EBX `lib/` has none of them; the FastTrack `lib/` has Jackson 2.14.2, so on a FastTrack workspace `tools/install.sh` puts the five jars in the module's own `WEB-INF/lib` (section 2.1); Tomcat's default class loading (the web application's own jars before the shared `lib/`, `delegate="false"`) makes the module's copy the one used. Reading limits that come with them: section 3.1 "JSON read bounds". Section 2.6. |

## 2. Installing on a server

**Versioned package.** `tools/package.sh` builds a war and a release zip (section 2.4). The module knows its version: `build.sh` stamps
`com/on/ebx/catalog/version.properties` (version, commit, build time, from `git describe`; `0.0.0-<hash>` without a tag) next to the
classes, and the MCP `serverInfo.version` and `GET /rest/v1/status` (`version` object) report it (`unknown` for a build that was not
stamped, e.g. compiled by the IDE). Continuous integration runs the offline suite (`.github/workflows/offline-tests.yml`, section 2.1).

### 2.1 What the scripts really do

- `ebx-data-catalog/build.sh [out]`: `javac --release 8` of `src/main/java` into `target/classes` (or `out`), then copies
  `src/main/resources` there and writes `version.properties` (`tools/version.sh`). Exit 2 if `$EBX_LIB_DIR` holds neither `ebx-lib.jar` (FastTrack's name) nor `ebx.jar` (the standard distribution's name; same jar). No packaging step. **Since 1.4.2 the copy of `build.sh` that `tools/install.sh` leaves in a workspace compiles on its own** (it has no `tools/` beside it): it uses the five pinned jars that `install.sh` put in `src/main/webapp/WEB-INF/lib` and refuses with `CAT-BUILD-2` when they are not there (run `install.sh` of the checkout); `EBX_JAR_SOURCE_DIR` is then not read. **Since 1.4.1 (X3-08) it compiles against the five embedded jars placed ahead of the server `lib/`** (checked against `tools/embedded-jars.sha256`), read from `EBX_JAR_SOURCE_DIR`; without that variable it refuses (exit 2, `CAT-BUILD-1`) rather than fall back on the Jackson 2.14.2 of the server `lib/`: the code uses Jackson 2.15+ (`JsonReadBounds`), so it would not compile, and a green build on 2.14.2 would say nothing about what ships.
- `EBX_WORKSPACE=<workspace> tools/install.sh [connectors-classes-dir [catalog-classes-dir]]` (rewritten for 1.4.0, audit D3-05; it
  used to install ebx-connectors too and to copy classes only). It installs **the data catalog, into an Eclipse/FastTrack workspace**
  (a folder that holds `ebx-ps-fasttrack-server/`; it is not an installer for another kind of server, section 2.6). In this order:
  1. `EBX_WORKSPACE` is **mandatory** (without it exit 3, `CAT-INSTALL-1`; not a folder: exit 3, `CAT-INSTALL-2`). One checkout
     deploys at a time: the workspace keeps `.ebx-data-catalog-install-stamp` (source folder, commit, version, time); run from
     another checkout (another worktree) the script exits 4 with `CAT-INSTALL-3` naming the checkout that installed last, unless
     `EBX_INSTALL_TAKE_OVER=1`.
  2. **Tomcat guard**: it refuses (exit 1, `CAT-INSTALL-5`) only when the Tomcat whose `-Dcatalina.base` is
     `<workspace>/ebx-ps-fasttrack-server/` is running. Another Tomcat on the machine (a second instance, a 6.2.3 demo) does not
     block it. Not a workspace (no `ebx-lib.jar` under `ebx-ps-fasttrack-server/lib` and no compiled classes given): exit 2, `CAT-INSTALL-4`.
  2b. **Since 1.4.1 (X3-08) `EBX_JAR_SOURCE_DIR` is mandatory** (exit 2, `CAT-INSTALL-9`): the folder holding the five jars of `tools/embedded-jars.sha256`
     (Maven Central coordinates are in that file; the FastTrack `lib/` has Jackson 2.14.2, not these). They are checked by SHA-256 (`CAT-PACKAGE-3` / `CAT-PACKAGE-4`
     printed above `CAT-INSTALL-9`) **before anything is written**.
  3. **It compiles the checkout it runs from**, with the jars of that workspace and the pinned jars ahead of them (`build.sh` into a temporary folder), before
     anything is written: a compile error leaves the previous install untouched (exit 2, `CAT-INSTALL-8`). So `version.properties`
     names the commit that is installed. With a second argument (classes compiled elsewhere) it installs those instead.
  4. It prints the version; on a tree with uncommitted changes it still installs but prints a `WARNING`: the version ends in
     `-dirty` and what runs cannot be rebuilt from the commit. Acceptable on a development machine, never for a delivery.
  5. It delivers **everything the module serves** into `<workspace>/ebx-data-catalog/`: sources and docs (`rsync -a --delete`
     of the checkout's module folder, without `.project`, `.classpath`, `.settings`, `target` and `WEB-INF/lib`), hence
     `src/main/webapp` with **`DataCatalog.xsd`**, `web.xml`, `module.xml`, the pages and the help pages (the old script left
     the previous XSD in place), then `target/classes` (classes, bundles, scripts, `version.properties`, again `--delete`: **the
     previous classes are not kept**). ebx-connectors classes are installed **only when the first argument names them**.
  5c. **It amends the workspace's `<workspace>/ebx-data-catalog/.classpath`** (`tools/amend_classpath.py`; the file stays the workspace's, it is never copied over): one
     `kind="lib"` entry per pinned jar, placed BEFORE the `/ebx-ps-fasttrack-server` project entry (Eclipse takes the first jar that holds a class, and the server project exports Jackson 2.14.2);
     a `lib` entry naming another version of the same artifact is removed, every other entry is left; a copy `.classpath.bak-<date>` is kept the first time the file changes; a second
     run changes nothing (`already lists`). No `.classpath` (installation without Eclipse): none is created and the output says so. The tracked `ebx-data-catalog/.classpath` carries the same entries.
  5b. **It delivers the five jars into `<workspace>/ebx-data-catalog/src/main/webapp/WEB-INF/lib`** (folder created when missing): a missing jar is added
     (`WEB-INF/lib: <jar> installed`), another version of the same artifact is replaced and named (`installed, replaced jackson-core-2.14.2.jar`), a jar
     already identical is reported `already there`, and **any other jar is never touched**; the output lists those under `left alone, not known to this
     script`. The module's classes and the `rsync --delete` above never remove what is in that folder. The Tomcat context of the workspace mounts
     `src/main/webapp` as the docBase, so these are the module's `WEB-INF/lib`. `tools/test_install_guard.sh` checks it on a fictitious workspace (add,
     replace, leave alone, idempotent second run).
  6. It writes `<workspace>/ebx-ps-fasttrack-server/conf/Catalina/localhost/ebx-data-catalog.xml` (docBase on the workspace's
     `src/main/webapp`, `target/classes` mounted at `/WEB-INF/classes`, `reloadable="false"`) **only when the file does not exist**.
  7. The stamp is written last. Then: refresh the project in Eclipse (F5), start Tomcat.
  Redirect the output to a file, never pipe it into `head` (a closed pipe kills the script half way). `tools/test_install_guard.sh`
  (part of the offline suite) proves the refusals, the delivery and the Tomcat guard against a fictitious workspace in a temporary folder.
- `tools/package.sh [since]`, `tools/smoke.sh <base-url>` and `tools/itest.sh <base-url>`: the release package, the post-install check and the integration suite, sections 2.4 and 2.5.
- `tools/test_local.sh` (the delivery gate): the install guard test, schema generation check, perspective test, the seven JavaScript
  checks (`tools/test_*.cjs`, through `tools/run_js.sh`, see below), `build_help.py --check`, compile, then
  ONE JVM: `com.on.ebx.catalog.TestRunner` finds every `*Test` class of the test folder, runs it, counts passes and failures and exits
  non-zero at the first failure (D2-16; `--keep-going` runs them all; tests that read sources take `Name=path` arguments, see the script).
  Variables: `EBX_LIB_DIR` (the server `lib/`), **`EBX_JAR_SOURCE_DIR` (since 1.4.1, mandatory for the Java part: the folder holding the five pinned jars; without it
  `CAT-TEST-1`)**, `TMPDIR`. The Java classes are compiled and the tests run with the pinned jars AHEAD of the server `lib/`; `PinnedJarsTest` fails if any
  of the five was loaded from elsewhere and prints `PASS: tests run on the pinned jars: jackson-core PackageVersion 2.18.12; loaded jackson-core-2.18.12.jar ...`.
  Offline: `tools/test_deps_check.sh` (the advisory check on recorded OSV answers, `tools/testdata/`). `EBX_SKIP_JAVA=1` stops after the Python and JavaScript checks (a partial
  run: CI without the proprietary jar uses it; `package.sh` refuses it). Not an installer.
- `tools/deps_check.sh` (audit X3-08): asks OSV (`POST https://api.osv.dev/v1/querybatch`, by `curl`; only the Maven coordinates and versions of the five jars
  are sent) for the advisories on the embedded jars, lists each (id, CVE, severity, fixed version) and exits 1 on any that `tools/DEPS-KNOWN.txt` does not
  accept. An acceptance is one line `<advisory id> <group:artifact:version> | <why> | <YYYY-MM-DD>`, for that jar version only; a line without reason or
  date is refused (`CAT-DEPS-3`); a line whose advisory is gone is reported `STALE`. The file is empty at 1.4.1. OSV unreachable: exit 3, `CAT-DEPS-2`,
  unless `EBX_DEPS_OFFLINE_WAIVER="<reason>"` is set (then exit 0 and the outcome says `WAIVED`); an answer that is paged, short or unreadable also
  refuses (`CAT-DEPS-4`). `tools/package.sh` runs it first and writes its output into the package. Run it by hand at any time: `bash tools/deps_check.sh`.
- `tools/run_js.sh <check.cjs>` (audit D3-04): runs one JavaScript check with `node` when the machine has it (GitHub's runners),
  otherwise with macOS's own JavaScriptCore (`osascript -l JavaScript` and the small `tools/js_shim.js`, which provides only what the
  checks use: `fs`, `path`, `vm`, `assert`, `process.argv`, timers, `URL`), so the workstation that builds a package needs nothing
  installed. With neither engine it stops with `JS-RUN-1` instead of skipping. The gate counts the checks and ends with
  `JavaScript checks: 7 of 7 ran and passed (engine: ...)`; any other count fails it. `JS_ENGINE=node|osascript` forces an engine.
- Continuous integration (D2-16): `.github/workflows/offline-tests.yml` runs `tools/test_local.sh` on every push and pull request. The Java
  part needs the proprietary `ebx-lib.jar`, which the repository cannot hold: set the repository secret **`EBX_LIB_URL`** to a URL (reachable
  from GitHub runners) serving a zip of the server `lib/` folder, or a single `ebx-lib.jar`. Without the secret the job runs the Python and node
  checks only and prints a warning that the Java build and tests were skipped. **Since 1.4.1 the Java mode also needs the pinned jars (`EBX_JAR_SOURCE_DIR`), which the workflow
  does not fetch: with `EBX_LIB_URL` set the job would stop at `CAT-TEST-1` until a step supplies them. The workflow runs in partial mode (`EBX_SKIP_JAVA=1`).**
- Theme (D2-14): no colour literal stands outside `var(--token, #fallback)` in `FormHtml`, `CatalogHomeUserService` and `radial-lineage.js`
  (`tools/test_theme_colours.py`). The donut palette, the drift bar and the lineage colours are the tokens `--ftdc-chart-1..6`, `--ftdc-warning`,
  `--ftdc-up/down/observed/declared/structural/…`: a perspective stylesheet can override them; none is derived from `--ebx-main` yet.

### 2.2 What must end up where on another Tomcat

**Eclipse and the module's Jackson (1.4.1).** After `tools/install.sh`, refresh the project in Eclipse (F5). If someone opens Eclipse on a workspace whose `.classpath` was NOT amended (installed by 1.4.0 or earlier, or a workspace copied by hand), its builder recompiles `target/classes` on the server project's Jackson 2.14.2, cannot resolve `JsonReadBounds` and writes classes with "Unresolved compilation problem" into the `target/classes` that Tomcat serves: the module fails at the next start (errors on `JsonReadBounds` / `StreamReadConstraints` in the Problems view and in `kernel.log`). Remedy: stop Tomcat, run `tools/install.sh` again (it amends the `.classpath` and recompiles `target/classes` on the pinned jars), refresh with F5, clean-build if the Problems view keeps the errors.

| What | Where | Source |
|---|---|---|
| Web application | Tomcat context `/ebx-data-catalog`: `WEB-INF/web.xml`, `WEB-INF/ebx/module.xml`, `WEB-INF/ebx/schemas/DataCatalog.xsd`, `www/common/...` | `ebx-data-catalog/src/main/webapp` |
| Classes and resources | `WEB-INF/classes` (compiled classes plus `src/main/resources`, including `catalog-config.json`, the bundles and the lineage page scripts) | `build.sh` |
| Context | In the development workspace: `docBase = src/main/webapp` with `target/classes` mounted at `/WEB-INF/classes`, `reloadable="false"` (written by `install.sh` when missing). On another server: section 2.6. **Never reloaded on a running server** (section 2.6, "Hot reload") | GUIDE §6, README |
| `module.xml` | name `ebx-data-catalog`, five workflow beans (`AccessRequestStatusBean`, `AccessRouteBean`, `ExternalApprovalWaitTask`, `TagReviewBean`, `PortPublishedBean`) and one AJAX component (`DataQuality`, class `DataQualityAjax`: the content of the Data quality tab, asked for when the tab is shown). Read only at startup. | in the web application |
| JVM options | section 3.1 | — |

`tools/package.sh` builds a WAR in this layout (section 2.4).
The two Tomcat-restart rules: any class change needs a restart; an XSD change is applied at the start (the
development-mode reload on the next `ebx-manager` navigation is not a deployment procedure; the trigger and function classes load only with the model).

### 2.3 Manual steps after the first start

1. **Start Tomcat.** At repository startup the module creates the dataspace `DataCatalog` (child of the reference
   dataspace, owner `administrator`) and its dataset, then seeds (section 3.2): the tags of the packaged
   `catalog-config.json`, 6 domains, glossary terms, the `DEFAULT` rows of `TaggingSettings` and `GovernanceSettings`
   (the latter with a freshly generated link-signing secret), one `ProcessWorkflow` row per process. Look for the
   `[data-catalog]` lines (section 7.3).
2. **Import and publish the six workflow models** from `tools/workflows/` (`CatalogAccessRequest`, `CatalogAccessRevoke`,
   `CatalogAlertDispatch`, `CatalogPortPublish`, `CatalogSample`, `CatalogTagReview`) with the `workflow-modeling` MCP
   tool `workflow_model_import` and `workflow_publication_publish`. Nothing does it for you. Each model sets
   `agentAccessForAdmin` and `agentAccessForInbox` to `administrator`. A missing publication used to fail silently for
   access requests and is reported since 2026-10-06 (audit D-15, access requests only). Each process may run another publication: row of the `ProcessWorkflow` table, or a JVM property
   (section 3.1).
3. **Register four scheduled tasks** in Administration > Task scheduler (they are not in `module.xml`; the third was missing from this list until 1.4.0, audit D3-17, and the fourth, `DQRunTask`, comes with data quality):
   `com.on.ebx.catalog.ebx.scheduler.AccessRevocationTask` (parameters `publication` default `CatalogAccessRevoke`,
   `retryMinutes` default 1440; launches the revoke workflow for every GRANTED request past `revokeAt`) and
   `com.on.ebx.catalog.ebx.scheduler.PortSlaTask` (parameters `leadPercent` 10, `retryMinutes` 60, `dryRun` false;
   republishes an output port before its SLA is breached and raises one alert per breach), and
   `com.on.ebx.catalog.ebx.scheduler.TrustScoreRefreshTask` (parameters `maxAgeHours` 24, `limit` 2000 assets per run, also
   `-Debx.catalog.trust.refreshLimit`; stores the trust score of the assets and products that have none and recomputes those older
   than `maxAgeHours`; **schedule it daily, and once right after the first start**).
   **Data quality (2026-11-25):** `com.on.ebx.catalog.ebx.scheduler.DQRunTask` (parameters `limit` 500 rules per run,
   `includeOnScan` false) runs the enabled data quality rules that are due by their field Run (DAILY, WEEKLY, MONTHLY; an
   ON_SCAN rule runs once, the first time, and afterwards only with `includeOnScan` true, then at every run of the task: no
   scan or profile starts a rule; a MANUAL rule never runs here, nor a rule whose measure is entered by hand or reported by
   an external tool). Section 5 says what one run does. A rule on a column of an EBX table of
   this instance (source platform EBX, lineage namespace `ebx://localhost…` or listed in `ebx.catalog.dq.localNamespaces`) is checked exactly on every record;
   any other column is estimated from its latest profile, or reported as not measurable. **Schedule it daily.** The rules of one EBX
   table share one read of it; a table above `ebx.catalog.dq.maxRecords` is not read: its rules are estimated from the profile (or,
   without one, read on the first records and marked Partial). The task also measures the volume and freshness of every asset
   once a day, **only when** "Watch volume and freshness" (`TrustSettings.obsEnabled`) is on: it is off by default, like
   automatic tickets (`dqAutoTickets`) and quality alerts (`dqAlerts`). Back to `TrustScoreRefreshTask`: since audit D2-03 the trust score is a
   stored field, not computed at each read: without this task the part of a score that compares dates with the clock is never
   recomputed, and a data product's own edits are not caught (an asset's edits and its columns' are, by triggers); the start-up pass
   only fills the scores that are missing. Nothing alerts when it is not scheduled. Through the Scheduler REST API the body is a
   bare JSON array, never set `userReference`, a schedule's `start` is read as UTC.
   **Audit D2-11:** a sweep reads the `SLA` alerts once (one request on `Alert`), not once per port, and the start-up review
   sweep (`TagReviews.openAll`) reads the columns of the pending suggestions in requests of 100 keys instead of one lookup per suggestion.
   **Audit D2-12 (alerts):** the title and message of an SLA alert are stored as a key and its arguments (JSON in the same
   `title` / `message` fields, keys `alert.*` of the bundles) and shown in the reader's language by `CatalogAlerts.render(text, locale)`;
   alerts stored as plain text by earlier builds are shown as they are. A screen, e-mail or MCP answer that prints `Alert.title` /
   `Alert.message` must pass it through `render` (L7b: forms and lists via `FormHtml.displayOne`, the evidence pane, `check_freshness` in the caller's locale and the dispatch workflow label per bundle locale do; `AlertRenderReadersTest` fails on a new reader that does not). **L7c:** the chat-webhook flow no longer reads the coded fields: two fields added to `/root/Alert` by the model, `titleText` and `messageText`, hold the plain text, rendered by the alert trigger at creation and at every change of `title` / `message` in the default locale of the instance (`Repository.getDefaultLocale()`; an older plain-text alert is copied as it is), and the mapping "Catalog alert: ChatWebhook" reads `${./titleText}` / `${./messageText}`. A start-up pass (`AlertTextRepair`, log `plain texts filled on N alert(s)`, at most 5,000 rows per start) fills the alerts that existed before the fields. **The model change is additive and applied by EBX at the restart that loads the new build** (nothing to run). **Migration of an existing mapping:** `CatalogFlows.ensureAll` / `ensureAlertFlow` do NOT rewrite it: they create the flow only when its label is missing (direct route) or when `flows.get` finds none (contract route); an existing "Catalog alert: ChatWebhook" keeps `${./title}` / `${./message}` and goes on posting the JSON. After the restart, update it once, by `connectors_mapping_upsert` on the outbound mapping (inputs `text` = `${./messageText}`, `title` = `${./titleText}`; rules `sourcePath` `./messageText` → `text`, `./titleText` → `title`), or delete the mapping and its "(answer)" twin and restart so the catalog recreates them.
   **A fresh installation has no scheduled task at all**, so scan, profile, sample and usage flows only run when started.
4. **Create the sources**: a `Source` row naming a Connectors connector makes `SourceTrigger` write its flows (scan,
   columns, profile, sample, usage, lineage, jobs, grant, revoke; idempotent by label) into the Connectors dataset.
5. **Perspective**: the module creates the `DataMarketplace` perspective at start-up when none exists (menu, theme, entry opened
   first; `-Debx.catalog.perspective=false|replace`; delete the perspective and restart to get the packaged one back). By hand,
   `tools/perspective/perspective.py` installs `DataMarketplace.json` (env `EBX_URL`, `EBX_AUTH`; the
   script has a built-in development default account: always set `EBX_AUTH` explicitly), through the
   `ebx-perspective-admin` module the first time, only adding what is missing afterwards. Per-profile permissions on the
   perspective are not set by it (Administration > the perspective > Actions > Permissions).
6. **Configuration data**: `tools/config/load_config.py` loads an exported tag/domain configuration through Data Services.
7. **Rights (audit D-09)**: until you act, only EBX administrators can use the catalog's screens, MCP tools and REST
   routes. Map existing roles to the rights CONSUME, STEWARD, OWN, ADMINISTER in the table **Access rights** of the
   catalog dataset, or create the roles `CatalogConsumer`, `CatalogSteward`, `CatalogOwner`, `CatalogAdmin`; then set
   the EBX permissions of the `DataCatalog` dataspace and dataset for those roles (section 4.1).
8. **Access requests** need, per source, a `grantSql` and `revokeSql` on the `Source`, and the `llm`/alert connectors you
   want (`ChatWebhook` by default for alerts).
9. **Set the retention (audit D3-01, D3-05)**: the tables of data quality and activity (rule runs, score history, volume readings,
   closed tickets, gate checks, page views, the asset change log, the automation log) follow their own general age,
   `-Debx.catalog.retention.activityDays`, never `retention.days` (section 6). For the others: the purge is **off** until `-Debx.catalog.retention.days` (or one of the per-table
   ages) is set in the JVM options of the server. Which tables grow, and how fast, is in section 6; the property is read at start,
   so it goes into the options before the first start of a production server, not after the tables are large. Start-up line
   to look for: `[data-catalog] retention: ...` (set) or `[data-catalog] retention is off ...` (not set); the status route says
   `retentionEnabled`.

### 2.4 Release package and post-install check

- `tools/package.sh [since]` first runs the advisory check on the embedded jars (`tools/deps_check.sh`, section 2.1; refuses an advisory that is not accepted, and a build with no network unless `EBX_DEPS_OFFLINE_WAIVER` names the reason; the output goes to `DEPS-CHECK.txt` in the zip and into its generated `RELEASE-NOTES.md`), then runs `tools/test_local.sh`, compiles with `build.sh`, and writes into `dist/` (git-ignored):
  `ebx-data-catalog-<version>.war` (the content of `src/main/webapp` plus `WEB-INF/classes`, the five pinned jars in `WEB-INF/lib` and the licences in `META-INF/licenses/`; the jars are read from `EBX_JAR_SOURCE_DIR` (mandatory since 1.4.1, `CAT-PACKAGE-7`; no default) and checked against `tools/embedded-jars.sha256`: `CAT-PACKAGE-3` when one is missing (the message gives the Maven Central coordinates), `CAT-PACKAGE-4` when its hash differs, `CAT-PACKAGE-8` if the war would hold anything else than the pinned jars; then `tools/check_war_selfcontained.sh` runs on the war that was just written and refuses with `CAT-WAR-1` if any class it references is in neither the war, the JDK, ON EBX nor Tomcat),
  `ebx-data-catalog-<version>.zip` (the war, `docs/OPERATIONS.md`, `docs/UPGRADE.md`, `docs/RELEASE-NOTES.md` (the hand-written notes), `licenses/`, `LICENSE`, a `RELEASE-NOTES.md` **generated from the git
  log** since the latest `v*` tag or the commit you give, the six workflow models and the perspective files to import by hand, `smoke.sh`,
  `itest.sh`, `DEPS-CHECK.txt`, `SHA256SUMS`) and `ebx-data-catalog-<version>.zip.sha256`. The hand-written notes of a version are
  [RELEASE-NOTES.md](RELEASE-NOTES.md) in `docs/` (read them first; the zip carries that file as `docs/RELEASE-NOTES.md` since 1.4.0). **It builds only from a
  clean commit** (audit D3-02): a modified tracked file or an untracked file that is not ignored refuses with `CAT-VERSION-1` (before
  the gate, and again after it, because nothing may change while the gate runs); `ALLOW_DIRTY` is no longer honoured
  (`CAT-PACKAGE-1`) and a partial gate (`EBX_SKIP_JAVA=1`) refuses too (`CAT-PACKAGE-2`). `tools/version.sh release` is the same
  test on its own. The version comes from `git describe`; with no tag it is `0.0.0-<short hash>`: **tag the release first**
  (`git tag v1.4.0`, then build from that commit) to get a real number. The script deploys nothing.
- `tools/smoke.sh <base-url>` after a start: read requests only. `EBX_AUTH=user:password` (required; passed to curl through a
  mode-600 temporary file), optionally `EBX_AUTH_NOROLE` (an account without write access: it must get 403 on
  `POST /rest/v1/openlineage?dryRun=true`, which writes nothing) and `EXPECT_VERSION`. It checks `/ebx/`, the status route (fields,
  dataset verified, installer completed, version), the OpenLineage health route and the MCP `tools/list` and `serverInfo.version`.
  Exit 0 when all pass, 1 on a FAIL, 2 without credentials.

### 2.5 Integration tests (audit D-17)

`tools/test_local.sh` never touches EBX. `tools/itest.sh <base-url>` is the suite that does: it drives the real REST routes,
the MCP endpoint and Data Services of a running instance and checks the critical paths of the audit finding D-17 (approval
links, OpenLineage import, rights). **It writes. Run it on a disposable or staging instance, never on production.** It is
Python 3 standard library only (`python3`, no `pip`); the release zip carries `itest.sh` and `itest/` next to `smoke.sh`.

```
EBX_AUTH='admin:secret' EBX_AUTH_NOROLE='nobody:secret' tools/itest.sh https://staging.example.com
```

| Variable | Meaning |
|---|---|
| `EBX_AUTH` | `user:password` of an EBX administrator. Required (exit 2 without it). |
| `EBX_AUTH_NOROLE` | `user:password` of an account that holds **no** catalog right (member of none of the four default roles, no row for one of its roles, and Everyone has no row yet). Optional: without it the rights scenario is SKIPPED. |
| `EBX_ITEST_HIDDEN_COLUMN=1` | Optional. Set it after hiding the scratch column `total amount` from the no-role account with a record rule on `Column` (no REST route writes one): the CONSUME phase then checks that `/lineage/attributes` and its pairs name neither the column's key nor its counts (audit D2-01; since L1 the attribute view reads under the reader's session). Neighbor pages are also kept 60 s per reader and edge-table change (audit D2-18). |
| `ITEST_ALLOW_CLEAR_HTTP=1` | Sends the passwords over plain `http` to a host that is not this machine. Refused otherwise; prefer `https` (`SSL_CERT_FILE` names a CA file for a private certificate). |

The passwords stay in the environment of the Python process: never in a command line, a URL or an output line. No redirect is
ever followed, so a credential cannot leave the host named on the command line. Output is one `PASS` / `FAIL` / `SKIP` line per
check and a summary; exit 0 when nothing FAILed (a SKIP is not a failure, read each one), 1 on a FAIL, 2 on usage or missing credentials.
It takes about half a minute on a small catalog, 13 seconds of it waiting for the 5-second rights cache (twice).

**What it creates, and removes at the end (also after a failure, a Ctrl-C or a SIGTERM).** Everything carries a unique code
`ITEST_<UTC timestamp>`:

- one `Source` `ITEST_<ts>` (lineage namespace `itest://<ts>`), written through Data Services;
- what two OpenLineage events (START and COMPLETE of one run) create under it: 3 assets
  (`ITEST_<ts>:itest_<ts>.raw_orders`, `...Café d'été` with an accent, a quote and a space, `...audit_trail`), 5 columns (among them
  `o'brien café` and `unit price`), 3 lineage edges (two column-level, one table-level), 1 job, 1 run;
- for the rights scenario only, one row of the table Access rights, **Everyone -> CONSUME**, with a comment starting with the scratch
  code. If a row for Everyone already exists the suite never changes it: with the same right it is used as is and left alone, with
  another right the CONSUME phase is SKIPPED.

The clean-up deletes through Data Services in foreign-key order (edges, runs, jobs, then suggestions, snapshots, samples and alerts
that an import could have raised, columns, assets, the source) and deletes only rows that carry the scratch code themselves: a row
the filter returns without it is left alone and reported. Scenario 6 then counts what is left. If anything remains the suite says
which table and the filter to use; nothing else on the instance is modified or deleted. A crash of the machine between creation
and clean-up leaves the scratch rows: delete the rows whose key starts with `ITEST_<ts>` (and, in Access rights, Everyone when its
comment starts with it).

| # | Scenario | What it checks |
|---|---|---|
| 1 | Status, version, contract | `GET /v1/status` refused anonymously, 200 for an administrator with its fields, dataset `VERIFIED`, installer completed, a version; `GET /v1/openlineage` names the module, announces `runEvents`, `jobEvents`, `sources` and `naturalKeys`; `GET /mcp` answers 405 with `Allow: POST,OPTIONS`; `serverInfo.version` equals the status version; the seven tools are listed. |
| 2 | OpenLineage import | A dry run answers 200 and writes nothing. The real import creates 3 assets, 5 columns and no extra source; the rows have the natural keys `source:qualifiedName`, `assetKey.name`, `from>to` (a name with a quote, a space and an accent kept as written); one job and one run; the same events posted again create nothing and no row appears (idempotence). |
| 3 | Lineage routes and MCP | As administrator, `/lineage/neighbors` (both directions), `/links`, `/attributes`, an unknown key (404), and the MCP tools `catalog_search` (by name, and without the accents), `describe_asset`, `get_lineage` (table level and column level on a column with a space) find the scratch objects. |
| 4 | Rights | No role: 403 on status, the lineage routes, `POST /openlineage`, the approval link and decision routes; the health check stays open; empty `tools/list`; `catalog_search` refused; no scratch row through Data Services. Then, with the temporary row Everyone -> CONSUME (the suite waits 6.5 s for the cache): the tools appear and find the scratch table, the lineage route answers 200, but status, `POST /openlineage`, `GET /tagging/llm` and the approval routes stay 403, and a no-op `PUT` on the scratch `Source` and on an existing `Domain` is refused (403). After the row is removed the account is refused again. |
| 5 | Approval links | Forged tokens (well formed with a random signature, expired, empty signature, garbage, oversize): `GET` answers 410 with no approval form, `POST` of an approval answers 410, and a forged past-expiry token is told "not valid", never "expired". The administrator's link route answers 404 for an unknown request. |
| 6 | Clean-up | No row with the scratch code remains in `Source`, `Asset`, `Column`, `LineageEdge`, `Job`, `Run` (nor in the other tables the sweep covers), and the temporary Access rights row is gone. |

**What a SKIP means.** The suite does not grant EBX permissions. Since audit D-09 the catalog right opens an entry point and EBX's
own permission on the `DataCatalog` dataspace and dataset still decides the data behind it (section 4.1). When EBX itself refuses the
no-role account (`Access to dataspace/dataset ... is not allowed`, or the MCP answer "You have no access to the data catalog") the
checks that would prove the module's table rules cannot run, and each says SKIP with that reason: give the account read permission
on the dataspace and dataset in Administration (and on the tables you want it to read) and run again to exercise them. Note that
a 403 on the no-op `PUT` proves the module's rule only when the account holds EBX write permission on that table; the suite prints
EBX's message so you can tell. Two checks are always SKIPPED: the replay and expiry of a **genuine** approval link, which needs a
pending access request waiting on a signed link (governance settings `externalApprovalLinks`, `linkSecret`, `publicBaseUrl`, and a
running `CatalogAccessRequest` workflow) that the suite neither reads nor creates; and, without `EBX_AUTH_NOROLE`, the rights
scenario. The single-use rule, the expiry and the switch-off are covered offline by `ExternalApprovalsTest`.

The pure parts of the suite (names, keys, events, filters, the guard that limits the clean-up, forged tokens, the HTTP client against
a throw-away server on `127.0.0.1`) are unit tested by `tools/itest/test_itest_lib.py`, which `tools/test_local.sh` runs. When the
shape of a Data Services answer differs from what the suite expects, the failing line says what it received.

### 2.6 Installing on an instance that is not a FastTrack workspace

A standard ON EBX `lib/` holds `ebx.jar`, the database driver and `jakarta.mail` only; `ebx.jar` has Jackson only relocated
(`com.onwbp.com.fasterxml.jackson`), not under its own name: the war carries the five pinned jars in its `WEB-INF/lib`.

- **Two wars, installed together.** The catalog needs ebx-connectors for its flows and its language-model calls (an in-memory contract
  that exchanges text; section 0). Install both. The catalog **also starts without it**: its view of Connectors goes to `ABSENT`
  (reported in `/rest/v1/status`, `connectors`), the fallback is announced there and in the log, and it returns to compatible when
  ebx-connectors comes back. Without
  it nothing is scanned, sent, granted or published (section 0).

**1. Build the war from the tag.** On a build machine, in a clean checkout of the tag (`git checkout v1.4.3`, or the tag of the version you install; the tag is put by the person who releases):
`EBX_LIB_DIR=<a lib/ folder holding ebx.jar or ebx-lib.jar> EBX_JAR_SOURCE_DIR=<a folder holding the five pinned jars> tools/package.sh`. It runs the whole gate (section 2.1),
compiles with `javac --release 8`, embeds the five jars, checks the war (`CAT-WAR-1`) and writes `dist/ebx-data-catalog-<version>.war`, the zip and
its `.sha256`; it refuses a modified tree (`CAT-VERSION-1`). It needs a JDK (with `jdeps`), `python3`, `zip`, `unzip`. The five jars (Jackson 2.18.12, SnakeYAML 2.3) are NOT in the `lib/` of the FastTrack server (it has 2.14.2): download them from Maven Central
(`https://repo1.maven.org/maven2/`, coordinates and SHA-256 in `tools/embedded-jars.sha256`) into any folder and set `EBX_JAR_SOURCE_DIR` (the package refuses any jar whose SHA-256
is not the one in that file). It also needs network access to `api.osv.dev` for the advisory check, or the named waiver (section 2.1). For a class-by-class check of what ON EBX and Tomcat must provide, set `EBX_STANDARD_JAR`
(default: the `ebx.jar` or `ebx-lib.jar` of `EBX_LIB_DIR`) and `CATALINA_LIB_DIR`; without the latter the servlet classes are accepted by
package name and the check says so. Copy the war and check its checksum on the server (`shasum -a 256`).

**2. What the server must offer.** An ON EBX 6.3 on Tomcat 10 or later (`web.xml` is Jakarta EE 5.0, the REST layer is
`jakarta.ws.rs`) with **its standard `lib/` and nothing more**: the war carries what the standard `lib/` lacks. Established by
`tools/check_war_selfcontained.sh` (jdeps over the classes and the jars of the war, against the `ebx.jar` of the 6.3.0 standard distribution and
the `lib/` of a Tomcat 10.1.25):

| Needed | Where it comes from | Used for |
|---|---|---|
| The EBX runtime and API | `ebx.jar` of the server (the jar FastTrack names `ebx-lib.jar`; it holds `jakarta.ws.rs` and the REST Toolkit, `com.orchestranetworks.rest`, through which the module registers its REST application: section 9) | `com.orchestranetworks.*`, `com.onwbp.*`, `jakarta.ws.rs.*`. `build.sh` accepts either name. |
| Jackson 2.18.12 and SnakeYAML 2.3 | **the war** (`WEB-INF/lib`, five jars, Apache License 2.0) | every JSON answer, the MCP endpoint, OpenLineage (core, databind, annotations); the YAML data contract of an output port (dataformat-yaml, snakeyaml). |
| Servlet API | Tomcat's own `servlet-api.jar` (10.1) | `jakarta.servlet.annotation.WebListener` (the one `@WebListener`, `CatalogModuleRegistration`). |
| The JDK | `java.management` (`javax.management`), `javax.crypto`, `java.base` | The MBean lookup of ebx-connectors' contract; the approval-link signature (HMAC). |

What the check found beyond the three Jackson jars (core, databind, annotations): **`com.fasterxml.jackson.dataformat.yaml.YAMLMapper`**, used by
`CatalogResource.contract` (the YAML form of `GET /v1/ports/{id}/contract`). It needs `jackson-dataformat-yaml` and, through it,
`snakeyaml`: both are embedded for that reason. Without them the route would fail with a `NoClassDefFoundError` (an Error, not caught by the
route's `catch (Exception)`). The check reads class references only: a class loaded from a string would not be seen (the module loads one by
reflection, a class of EBX itself).

**Not needed:** any FastTrack jar (`ebx-ps-*`, `ebx-cs-*`, `ebx-layout-designer-runtime.jar`, `ebx-addons.jar`...). No Match and Merge, no
Digital Asset Manager, no Layout Designer. Do not add jars to a shared `lib/`: the war's own copies make that unnecessary. Compatible JDK:
the one the server runs on (the module's bytecode is Java 8 level). **Known limit:** the jars are as current as the day they were pinned (2026-11-12). New advisories appear: run `tools/deps_check.sh` before every release. To move
Jackson or SnakeYAML to another version, edit `tools/embedded-jars.sha256` in its own commit (`ContractYamlTest` and the
rest of the suite then say whether anything moved).

**3. The context file.** A Tomcat context file in `<tomcat>/conf/Catalina/localhost/ebx-data-catalog.xml` (the file name gives the
path `/ebx-data-catalog`, which the module's links assume unless you set `ebx.catalog.path.*`, section 3.1):

```
<Context docBase="/opt/ebx/modules/ebx-data-catalog-<version>.war" reloadable="false"/>
```

`reloadable="false"` is not a style choice, see "Hot reload" below. Put the war outside `webapps/` so that Tomcat does not also
deploy it by itself under another name.

**4. JVM options.** Nothing is mandatory for a start. For a production start decide, before the first start: `-Debx.catalog.retention.days`
(step 7); leave unset `-Debx.catalog.csrf.openlineageCookieOnlyUntil` (closed), `-Debx.catalog.seedDemo` and `-Debx.catalog.mcp`;
set `-Debx.connectors.secrets.dir` / `-Debx.connectors.secrets.envAllowed` only if a connector key is an `env:` or `file:` reference
and the catalog calls the model itself (section 4.2); set `-Debx.catalog.path.*` if a proxy publishes the applications under another
prefix. The whole list is section 3.1.

**5. Install, in this order.** ebx-connectors first (section 0; both wars are installed together, the catalog starts without it but does nothing useful). Stop Tomcat, put the context file and the war, start Tomcat. Do not
touch the context file while the server is still booting (step "Hot reload"). Then the manual steps of section 2.3 (workflow models,
four scheduled tasks, sources, rights, perspective, retention), then `tools/smoke.sh` and, on a staging instance only, `tools/itest.sh`.

**6. Hot reload is forbidden in production.** Every deployment is a Tomcat restart: do not `touch` the context file, do not replace the
war under a running Tomcat, do not undeploy the module from the manager, and never do any of this while EBX is booting. Why:

- *The class loader is held by EBX.* A reload of this module leaves EBX holding the old class loader: the next write to a table
  with a trigger fails with `this web application instance has been stopped already` (section 8), and only a restart repairs it
  (first met on ebx-connectors on 2026-09-12; the same message appears in this guide's failure table).
- *Tomcat reloads without being asked.* `autoDeploy` (the Host's default is `true`) redeploys a context when its war or its context
  file changes. On a production server set `autoDeploy="false"` on the `Host` in `server.xml`, or replace the war only with Tomcat
  stopped. (Tomcat's documented behaviour.)
- *Two incidents on sibling modules, same family*: a module that launches workflows from its own code poisoned the
  workflow engine when its context was reloaded (ebx-privacy, 2026-10-22); the removal of a module whose threads had read the
  repository during the boot killed the instance, "marked as dead", and only a restart repaired it (ebx-observability, 2026-11-11);
  and a context file rewritten while the server was still booting froze the boot in a three-way deadlock (2026-11-10).
  The catalog launches workflows from triggers (alerts, access requests, tag reviews) and runs its own threads (section 5), and the
  audit of 2026-11-12 (D3-03) found that its threads and workflow launches do not set the EBX class loader as their context class
  loader and that some start-up passes read the repository right after the start. The rule above is a precaution.
- *Guards.* `tools/install.sh` refuses while the workspace's Tomcat runs (`CAT-INSTALL-5`). Nothing guards a war copied by hand.

**7. Retention: set it before the tables grow.** The purge is **off by default** (section 6): with `-Debx.catalog.retention.days`
unset nothing is ever deleted except finished `BackgroundTask` rows (30 days). Decide an age for the history tables and put it in the JVM
options of the server (for example `-Debx.catalog.retention.days=365`: an example, not a recommendation; the right age is
yours and depends on what you must be able to show). The tables of data quality and of the catalog's own activity are a second
group with its own general age, `-Debx.catalog.retention.activityDays` (section 6 lists them and their growth): `retention.days`
never purges them. Which tables grow, read from the code, and the rate:

| Table | Grows by | Rate (upper bound, from the code) | Purged by `retention.days` |
|---|---|---|---|
| `ProfileSnapshot` | one row per profiled column **per day** (primary key: column, profile date) | profiled columns x days: 7,000 profiled columns profiled daily is about 2.5 million rows a year (arithmetic) | yes, beyond the newest 90 of each column (`keepProfileSnapshots`, never below 30) and older than the age |
| `Run` | one row per run reported by an OpenLineage event (`externalRunId`: ebx-connectors reports its flow runs this way, other emitters their job runs) | one per execution of every scheduled flow and every emitter job: unbounded | finished ones, not named by an edge |
| `LineageEdge` | one row per distinct from>to pair | bounded by the lineage graph, but retired edges are never deleted | no |
| `Alert` | one row per event; a drift is one alert per column and day | up to the number of drifting columns per day | acknowledged ones, never `SLA` |
| `Job` | one row per job seen | bounded by the number of jobs | no |
| `TagSuggestion` | one row per column and tag (a rejection is kept as memory) | bounded by columns x tags | never (by design) |
| `TermSuggestion`, `ColumnSample` | per classification pass / per sampled column | bounded by columns | superseded / processed ones only |
| `BackgroundTask` | one row per language-model job from a screen or `async=true` | by usage | **always on**: 30 days (`ebx.catalog.jobs.retentionDays`, 0 keeps them) |

The catalog's flows also write into Connectors' own tables (`SyncLog`, `FieldProvenance`, `ExecutionRun`, `OutboundState`), which the
catalog does not purge: see the Connectors guide. Watch the row counts of `ProfileSnapshot`, `Run`, `LineageEdge` and `Alert` (section 6, "What to watch"); no alert fires
by itself.

## 3. Configuration reference

### 3.1 JVM properties

Searched in `src/main/java`: `System.getProperty`, `System.getenv`, `Boolean.getBoolean`, `Integer.getInteger`,
`Long.getLong`; the table was checked against that search again on 2026-11-12 (audit D3-17: five names were missing) and on
2026-12-01 for the data quality lot (one name was missing, `ebx.catalog.search.narrowNames`, and one default was wrong,
`ebx.catalog.dq.localNamespaces`). About seventy
property names, all JVM `-D` options (the module reads nothing from `ebx.properties`). A JVM option is read when the JVM starts: a
property "read at each request" still needs a restart to be set. The only
`System.getenv` call resolves an `env:NAME` reference in an `llm` connector's API key. "At use" means read at each call.

**Where the catalog lives and what the start seeds**

| Property | Default | Effect | Read |
|---|---|---|---|
| `ebx.catalog.dataspace` | `DataCatalog` | Dataspace key. Other modules read their own copy of the same name (Connectors, Factory). | Class load (`static final`): restart |
| `ebx.catalog.dataset` | `DataCatalog` | Dataset name. An existing dataset of that name on another model stops the installation and is never written. | Class load: restart |
| `ebx.catalog.seedConfig` | `true` | `false` skips the whole seed: tags, domains, glossary terms **and also** the `DEFAULT` rows of `TaggingSettings` and `GovernanceSettings` (so no link secret is generated) and the `ProcessWorkflow` rows. README and GUIDE §5.2 only mention tags and domains: **the code wins**. Create those rows yourself if you set it. | Each start |
| `ebx.catalog.seedDemo` | `false` | `true` creates the `CatalogDemoH2` connector and the `DEMO_H2` source at start. | Each start |
| `ebx.catalog.mcp` | `true` | `false` turns off the catalog's own MCP endpoint `/ebx-data-catalog/rest/mcp`. | At each call |
| `ebx.catalog.promotion` | `true` | `false` does not register the promotion provider (the MBean `com.on.ebx.promotion:type=Provider,module=ebx-data-catalog` the export and import screens of ebx-connectors call): the catalog's configuration then cannot be moved between environments from those screens. Section 3.3. | Each start |
| `ebx.catalog.promotion.maxRequestChars` | `67108864` (64 million characters) | Longest request the promotion provider reads (an export request or a section to check or import); a longer one is refused `INVALID_REQUEST`, saying to move fewer items at a time. | At each call |
| `ebx.catalog.ontology.dataspace` / `ebx.catalog.ontology.dataset` | `AccelOntologies` / `ReferenceOntologies` | Where the reference ontology lives. Optional: when the dataset is absent, of another shape or hidden from the caller, the MCP tools answer as before. `none` as the dataspace turns the link off. The ontology is read under the caller's session and kept per user until one of its tables changes; at most 20,000 rows per table are read. | Class load: restart |
| `ebx.catalog.index.maxBytes` | `268435456` (256 MB) | Audit D2-04: ceiling of the estimated heap held by the per-reader explorer indexes (the least recently used are dropped first; the newest always stays). An index is rebuilt only when the change token of its tables moves; since D2-03 stores the trust score no kind ages out any more. Each build writes a DEBUG line `index <kind> for <user> built in N ms, M rows, ~K bytes` (kernel log): read it to size this value. | Class load: restart |
| `ebx.catalog.index.maxEntries` | `24` | Audit D2-04: indexes kept (and build locks: they are dropped with them). | Class load: restart |
| `ebx.catalog.trust.recomputeOnWrite` | `true` | Audit D2-03: `false` stops the trigger of `Column` from recomputing the stored trust score of the asset (and of its products) when a column changes in a field the score reads (description, business name, drift, sensitivity, tags, profiling date, asset); use it for a bulk load, then let `TrustScoreRefreshTask` catch up. Each recompute reads the asset's columns once. | At each write |
| `ebx.catalog.fieldRuleSample` | `0` | Audit D2-04: `0` (default) evaluates the access rule of every field on every record during an index build, so counts, facets and search are exactly what the reader sees. `N` > 0 is an acceleration that RELAXES that exactness: per (table, field) the first N records are evaluated, then one in 64; a field with no hiding record in that sample is taken as visible, so a rule hiding only records outside it is missed by the counts (the cards drawn still re-check each record). Enable it only after measuring (DEBUG build lines) that the exact build is too slow on a large catalog, and only where record-level field rules are known not to exist or to hit early records. | At each index build |
| `ebx.catalog.access.maxDurationDays` | `730` | Audit D2-08 (lot L6): the longest duration of an access request, in days, enforced by the access request trigger (REST, import, form) and by the "Request access" form; a longer one is refused with the coded message `access.refusal.duration`. Never above 3650. The model's `maxInclusive` facet on `durationDays` is not added (it would fix the bound in the XSD). | Class load: restart |
| `ebx.catalog.approval.maxFailuresPerAddress` / `…PerRequest` / `…Total` | `20` / `10` / `300` | Audit D2-07 (lot L6): failed attempts per minute on the anonymous approval page, per caller address (first `X-Forwarded-For`, else one shared "direct" key), per request number named by the link, and for the whole page. Beyond a bound the page answers 429 (`Retry-After: 60`) before any read. Only links that do not verify count. A token is also refused, before any read, unless its signature on the request number and expiry is right. | Class load: restart |
| Approval links issued before lot L6 | | Audit D2-07: the link now has a third segment (a signature that needs no read); two-segment links already sent are refused ("Link not valid"). Re-issue them with `GET /v1/approvals/requests/{id}/link`. Requester of a request filed by an administrator (D2-17): must exist in the EBX directory, else refused with `access.refusal.requesterUnknown` (the system user, i.e. workflows and imports, is not checked). Decisions are serialised per request, no longer globally. | |
| `ebx.catalog.jobs.retentionDays` | `30` | Days a finished background task stays in the table `BackgroundTask` (wave 10); `0` keeps them; an unreadable value is the default. | At start and after each job, at most once a day |
| `ebx.catalog.path.catalog` / `.ui` / `.connectors` | `/ebx-data-catalog/` / `/ebx-ui/` / `/ebx-connectors/` | The web context paths the module writes into the links, scripts and frames of its screens: for a reverse proxy that publishes the applications under another prefix, or a war deployed under another name. A value is a plain path (letters, digits, `. _ ~ - /`); anything else is ignored and the default kept; a missing leading or trailing slash is added. The JavaScript files and the two static pages keep their own paths. (Until 1.4.0 this guide said the paths were hard-coded, audit D-29: they are not.) | Each use |
| `ebx.catalog.drift.historyDays` | `400` | How far back (days) the drift check reads the snapshots it compares a new profile with (it wants the 7 before the new one); `0` reads the whole history. | At each snapshot |
| `ebx.catalog.trust.refreshLimit` | `2000` | Assets scored per run by the start-up pass (50 rounds at most) and by `TrustScoreRefreshTask` (the task's `limit` parameter defaults to it). | Each run |
| `ebx.catalog.ui.marketplacePage` | `48` | Cards the marketplace draws at once (12 at least, never above `ebx.catalog.ui.windowRows`). | Each display |
| `ebx.catalog.dq.localNamespaces` | unset | Data quality: comma-separated lineage namespaces of the EBX sources that are **this** instance, in addition to the ones always taken as local: any `ebx://` namespace whose host is `localhost`, `127.0.0.1` or `::1`, whatever the port. A value is compared whole, case ignored. Set it when the sources that describe this instance carry its public name (`ebx://mdm.example.com`): without it their rules are estimated from the profile instead of being checked in place, and the value profile, the volume watch and the failing-records file do not read the table. (Until 2026-12-01 this guide gave `ebx://localhost:8080` as a default: the code has none.) | Each run |
| `ebx.catalog.dq.maxRecords` | `2000000` (at least 1) | Data quality: the largest EBX table a rule scans exactly, counted as the runner sees it. Above it the table is not read whole: each rule is first estimated from the latest profile of its column and, when that gives a score, recorded as Estimated with a message naming this property; a rule the profile cannot answer (no profile, a rule type a profile does not estimate, or a profile that does not settle it) is checked on the first `maxRecords` records and recorded as Partial. A condition (XPath) rule is not bounded by it. Also the number of records the value profile reads, and the number of reference values a reference check loads (cut there without a notice). | Each run |
| `ebx.catalog.dq.exceptionRoot` | unset | Data quality: the server folder under which the "Failed rows folder" setting (`TrustSettings.dqExceptionFolder`, section 3.2) may write the CSV of failing records (masked as on the rule page). A relative setting is taken under this folder; an absolute one must lie inside it. Unset, or a folder outside it: no file is written and nothing says so. With both set, an exact run that finds failing records writes `dq-rule-<rule id>-<yyyyMMdd-HHmmss>.csv` there, with the permissions of whoever runs, and keeps up to 1,000,000 failing keys for it instead of 50. | Each run |
| `ebx.catalog.dq.exceptionDays` | `7` | Days a failed-rows CSV (`dq-rule-*.csv`) is kept in that folder before a run deletes it. | Each run |
| `ebx.catalog.seedAutomationExamples` | `false` | Creates, at the next start, the two example automation rules, **inactive**. Unset: never created; a deleted example is not re-created. | Start |
| `ebx.catalog.push.role` | unset | The platform role a push restricts (ACCESS) and that the example automation names. A role is a name (letters, digits, `_ . @ -`); anything else counts as no role. Unset: a push writes comments, and tags when asked, never a masking policy or a grant. | Each push |
| `ebx.catalog.migrate.closeDecidedAccessAlerts` | `false` | One-time migration: closes the alerts asking for the decision of an access request that has since been decided. Set it for one start, then remove it. | Start |
| `ebx.catalog.usage.recordViews` | `false` | Logs who opened which asset, once a day per user (`AssetView`), and shows Page visits. Off: nothing is written. | Each view |
| `ebx.catalog.locale` | the instance's default locale | The language of texts the catalog stores for later (alerts, comments prepared for a platform, audit entries). Screens use the reader's language. A value is mapped to the instance's locale of the same language (`en` gives `en-US`); a language the instance does not declare falls back to the instance's default, because EBX logs an error and returns no label for a locale it does not have. | Each use |
| `ebx.catalog.searchLocales` | every locale of the instance | The languages whose labels search matches, each mapped to a locale of the instance; a language the instance does not declare is ignored. | Each search |
| `ebx.catalog.search.narrowNames` | `true` | Search page and `GET /v1/search`: `true` lets the EBX engine narrow the candidates by name (columns for a query with free words, `column:`, `term:` or `cde:`; assets for a lineage filter) before the module checks each one. `false` reads every column, and every asset for a lineage filter, and checks them in Java: slower, for an instance where the engine's case-insensitive "contains" would miss what the search's own folding of accents finds. | Each search |
| `ebx.catalog.search.engineText` | `true` | Search page and `GET /v1/search`: `true` gives free words, phrases, `name:` and `description:` to the EBX full-text index before the module checks each asset returned (section 9, "Search: what the engine answers"). `false` reads every asset the reader may see and checks it in Java, as before 2026-12-01: slower, for an instance whose index would miss what the module's own "contains" finds. The answer is the same either way on the instance it was measured on. | Each search |
| `ebx.catalog.gate.recordMinutes` | `15` | `GET /v1/gate`: minutes during which the same answer (verdict and mode) on the same asset, whatever job name the caller gives (the name is free text: it is recorded, it does not open a new window) is answered without being written again: no `PipelineGateCheck` row, no update of the asset, no alert, no automation rule. A changed verdict is always written at once. `0` writes every call. | Each call |

**Processes and workflows** (each names the publication to launch; it overrides the shipped default and is itself
overridden by a `ProcessWorkflow` row for a given domain or source)

| Property | Default | Process |
|---|---|---|
| `ebx.catalog.tagReviewWorkflow` | `CatalogTagReview` | Tag review of an asset |
| `ebx.catalog.sampleWorkflow` | `CatalogSample` | Sampling of a table |
| `ebx.catalog.alertWorkflow` | `CatalogAlertDispatch` | Alert dispatch |
| `ebx.catalog.accessWorkflow` | `CatalogAccessRequest` | Access request (the revoke workflow has no property: the task parameter or a row) |
| `ebx.catalog.portPublishWorkflow` | `CatalogPortPublish` | Output port publication |
| `ebx.catalog.mcp.searchScanRows` | `10000` | Rows of one table (assets, columns, glossary terms, tags, products) that a single MCP `catalog_search` reads; 100 to 200,000. A table of at most that many rows is read whole, as before; a larger one is read through the words of the query and the answer carries `complete:false` and a `note` (counts such as `moreAssets` are then lower bounds). Audit D-05, MCP part. The lookup of a table by name (`describe_asset`, `get_lineage`, `check_freshness`) follows the same rule, and `get_lineage` reads the active links hop by hop (at most 5,000 links and 500 nodes per hop) and answers `complete:false` with a note when it cut. |
| `ebx.catalog.ui.windowRows` / `ebx.catalog.ui.maxRows` | `300` / `1500` | Rows of one table that a screen (asset, source and product explorers, marketplace, home, product wizard) draws at first and at most. A larger table is shown in a window: the page says "Showing the first N of M", the facets and counts cover those N, and the user can search the whole table on the server or widen the window up to the maximum. Audit D-05 / D-06. |
| `ebx.catalog.portMaxRecords` | `10000` | Rows per table a publication sends when the port sets no cap of its own (1 to 200,000: the publisher of ebx-connectors clamps there). Audit D-19. |
| `ebx.catalog.glossaryEditWorkflow` | empty | Glossary edit action: empty = the action tells the user none is configured |

**Rights (audit D-09)** — section 4.1

| Property | Default | Effect | Read |
|---|---|---|---|
| `ebx.catalog.role.consumer` | `CatalogConsumer` | Name of the role that holds CONSUME without any row of the table Access rights. | At use |
| `ebx.catalog.role.steward` | `CatalogSteward` | Same for STEWARD. | At use |
| `ebx.catalog.role.owner` | `CatalogOwner` | Same for OWN. | At use |
| `ebx.catalog.role.admin` | `CatalogAdmin` | Same for ADMINISTER. | At use |

**Tag review, tagging, drift, flows**

| Property | Default | Effect | Read |
|---|---|---|---|
| `ebx.catalog.tagReview` | `true` | `false` disables the review workflows. | At use |
| `ebx.catalog.tagReview.openOnStartup` | `true` | At startup, open the review of every asset that has pending suggestions and no running review. | Start |
| `ebx.catalog.tagReview.startupDelaySeconds` | `120` | Delay of that catch-up after start. | Start |
| `ebx.catalog.tagging.resuggestDelta` | `20` | Points of confidence above its strongest rejection a suggestion needs to be proposed again. | At use |
| `ebx.catalog.drift.nullRateDelta` / `.ratio` / `.rowsDrop` / `.rowsRise` / `.meanShift` | `0.05` / `3` / `0.5` / `3` / `0.5` | Thresholds of a drift alert on a new profile snapshot (null-rate change, ratio of null rate or distinct count, row-count drop and rise, relative change of the mean). An unreadable value falls back to the default. | At each snapshot |
| `ebx.catalog.alertConnector` | `ChatWebhook` | Connector of the alert flow. | Start and each flow check |
| `ebx.catalog.collibra.connector` | `Collibra` | Connector of the Collibra flows. | At use |

**Language-model tagging** (used only when `TaggingSettings` `DEFAULT` does not exist: the record, once created at
the first start from these properties, wins. See section 3.2.)

| Property | Default | Effect |
|---|---|---|
| `ebx.catalog.llm.connector` | empty = off | An `llm` connector of Connectors. Since wave 12, empty with the contract offered (`llm.via` below) and the pass turned on in `TaggingSettings`: the default connection of ebx-connectors. Without the `TaggingSettings` record, empty still means off. |
| `ebx.catalog.llm.values` | `masked` | Sample values sent: `masked`, `none`, `raw`. |
| `ebx.catalog.llm.maxValues` / `.batchSize` / `.minConfidence` | `5` / `20` / `50` | Values per column, columns per call, answers below this confidence are dropped. |
| `ebx.catalog.llm.glossaryMaxTerms` | `200` | Most glossary terms sent in ONE call of the glossary language-model pass (audit D3-10, 1.4.2). Up to the cap every call carries the whole glossary, as before; above it each call keeps the `glossaryMaxTerms` terms closest to its columns (words of code, label, synonyms and tags against name, business name and tags), and the report says `termsInGlossary`, `termsPerCall` and `termsNotSent`. The pass runs only when the language-model pass is turned on (off by default). |
| `ebx.catalog.llm.debounceMs` | `5000` | Quiet period before the columns of an asset are sent. Read in the technical settings only (never in the table). |
| `ebx.catalog.llm.recentValuesMinutes` | `60` | How long the kept values of a column's last sample stay usable. |
| `ebx.catalog.llm.timeoutMs` | `120000` | Read timeout of the provider call (the catalog's own client: the larger of this and the connector's own read timeout; through the contract: this value, bounded to 1 000..600 000 ms). |
| `ebx.catalog.llm.maxTokens` | `4096` | Answer size every pass needs, and asks of the model (the larger of this and the connector's `maxTokens` property, either route; an answer cut at that size is an error through the contract). Since wave 12, with an ebx-connectors that caps an answer at the connection's own `maxTokens` and lists it in `llm.connectors`: a connection below this value is refused **before** any call ("raise maxTokens of connection X to at least 4096", on the screen that launched the pass and in the background task's message), and an answer cut at a lower cap (`capped`) says the same. With contract 1.0.0 (no such field) nothing is checked. Every pass keeps 4096 (see GUIDE.md). |
| `ebx.catalog.llm.via` | `auto` | Audit D-18 (wave 11). `auto`: through ebx-connectors' contract (`llm.ask`) when it offers a compatible one, else the catalog's own client. `connectors`: the contract only (a pass fails with a message naming the reason when it is not offered). `direct`: the catalog's own client always (it decrypts the key from the connector row, as before wave 11). Through the contract the call carries `maxTokens` (above), `json: true` and `timeoutMs` (above), and the asker's session: **a person who starts a pass needs the Connectors right RUN** (role `ConnectorsOperator`, or a row of Connectors' Access rights table); the automatic pass runs as the module. The model, URL and key are those of the connector in Connectors, and its outbound rules apply. Read at each pass. |
| `ebx.catalog.flows.via` | `auto` | Audit D-18 (wave 11). `auto`: the flows of the sources, the alert flow and the Collibra flows are declared through ebx-connectors' contract (`flows.get`, `flows.put`, by label) when it offers a compatible one, else written as mapping rows. `connectors`: the contract only. `tables`: rows only (as before wave 11). Through the contract the write runs under the session's Connectors rights: **saving a source creates its flows only if the person holds the Connectors right MANAGE** (role `ConnectorsDesigner`); otherwise the Flows tab of the source says so, and the module creates them at the next start (it runs as the system user). Read at each use. |

**Ingestion bounds and startup passes (robustness lot L5, audits D2-05, D2-06, D2-09, D2-15)**

| Property | Default | Meaning |
|---|---|---|
| `ebx.catalog.openlineage.maxBodyBytes` | `16777216` (16 MiB) | Largest `POST /v1/openlineage` body. The caller's right is checked first; a declared `Content-Length` over the bound is refused unread, and a body is read at most one byte past it. Over: **413** `CAT-BODY-TOO-LARGE`. |
| `ebx.catalog.openlineage.maxEvents` | `500` | Events per call (array, or an `events` array). Over: **413** `CAT-EVENTS-TOO-MANY` - split the batch. |
| `ebx.catalog.openlineage.maxFieldsPerEvent` | `20000` | Schema fields plus column-lineage fields of the inputs and outputs of one event. Over: **413** `CAT-FIELDS-TOO-MANY`. |
| `ebx.catalog.openlineage.maxJsonDepth` | `64` | Nesting of the JSON, measured on the token stream before any tree is built. Over: **400** `CAT-JSON-TOO-DEEP`. |
| `ebx.catalog.mcp.maxBodyBytes` | `1048576` (1 MiB) | Largest body of the MCP endpoint. Over: **413** `CAT-BODY-TOO-LARGE` as a JSON-RPC error. |
| `ebx.catalog.mcp.maxBatch` | `20` | Messages in one JSON-RPC batch. Over: **400** `CAT-MCP-BATCH-TOO-LARGE` (JSON-RPC error -32600). |

**JSON read bounds (audit X3-08, 1.4.1).** Two layers, both published by `GET /rest/v1/status` in `jsonReadLimits` (module bounds and Jackson's, with the Jackson version
that is loaded). (1) The module's own, the properties above: a body is read at most one byte past its size bound, then its nesting is counted on the token stream (64 levels) before
any tree is built. (2) Since Jackson 2.15, the library's read constraints, which the module **keeps at their defaults and does not set**: nesting 1000, a string 20,000,000
characters, a number 1000 characters, a name 50,000 characters, no limit on the document length. Why the defaults are right here: the JSON the module reads comes from its two
entries, the MCP endpoint (1 MiB) and `POST /v1/openlineage` (16 MiB), from the approval decision body, from answers of a language model or of ebx-connectors, and from its own tables, which it cuts first
(100 KB for policies and bulk requests, 1 MB for run snapshots). A 20-million-character string needs a body over 20 MB, so with the default body bounds it cannot arrive
(`stringBoundReachable: false` in `/status`); no legitimate input does. An operator who raises `ebx.catalog.openlineage.maxBodyBytes` past 20 MB sees `stringBoundReachable: true` and
gets a 400 parse error for such a string, never a 500. Every reader of external JSON catches `IOException` or `Exception`, and Jackson's `StreamConstraintsException` is an
`IOException`, so a document over a bound is a 400 (MCP: JSON-RPC -32700 or `CAT-JSON-TOO-DEEP`). `JsonBodyBoundsTest` covers the MCP endpoint and the OpenLineage body (depth 65, 1001, 5000, 60000, and a 21-million-character string). The approval
decision route (`POST /v1/approvals/requests/{id}/decision`) has no size or depth bound of its own: its body is limited by the server and by Jackson's defaults, and a refusal there is the 400 `approval.bodyNotJson`.
| `ebx.catalog.startup.sweeps` | `deferred` | The one-time repair passes that read whole tables (lineage placeholder columns, term suggestions left without a column by the natural-key change, approval links in old access alerts) run once per server start on a daemon thread, **after** the installation has returned: the start no longer waits for them whatever the number of columns. `off` skips them (safe once one start of this version has run on the catalog). Read at each start. |
| `ebx.catalog.rawValues.purgeMax` | `50000` | Most `ProfileSnapshot` rows the start-up purge empties of `minValue`/`maxValue`/`meanValue` per start (rows of text columns written by versions before 1.3.0); `0` switches the pass off. Since 1.4.2 the cap counts rows emptied, not rows read (section 4.2, D2-02). |
| `ebx.catalog.csrf.openlineageCookieOnlyUntil` | not set = **closed** (D3-12) | Set it to a date (`yyyy-MM-dd`, inclusive, UTC) to open, until that date, the exception that accepts `POST /v1/openlineage` with a session cookie and none of `Authorization`, `X-Requested-With`, `Origin`, `Referer`, `Sec-Fetch-Site`, and every such call logs a WARN, and the start-up logs one WARN saying it is open. Absent, `never` or any unreadable value: closed. Read at each request. `GET /rest/v1/status` shows `csrfOpenLineageCookieOnly {open, until, property}`. **ebx-mdm-factory older than 1.3.0 posts its lineage with the session cookie only and needs this property** (a date a few weeks ahead) until it is upgraded; from 1.3.0 it sends `X-Requested-With` and needs nothing. |

Every refusal above is a JSON answer `{"code", "property", "limit", "error"}`; the text is in the caller's language (`Accept-Language`
for the CSRF refusal, the EBX session locale elsewhere) and names the bound and the property to raise.

### 3.2 Settings stored in EBX

Dataset `DataCatalog`. Table keys: section 7.

| Table | Fields that matter to an operator | Read |
|---|---|---|
| `TaggingSettings` (`DEFAULT`) | `llmEnabled` (false), `llmConnector` (an `llm` connector), `sampleValues` (`MASKED` default, `NONE`, `RAW`), `maxValues` (5; 0 to 20), `batchSize` (20), `minConfidence` (50; 0 to 100). When the record exists it replaces the `ebx.catalog.llm.*` properties above (shown in the start-up line as the source). The pass runs only when `llmEnabled` is true **and** a connector is set, or (wave 12) no connector is set and ebx-connectors offers its contract: its default connection (Connectors' own setting) is then used, and the start-up line says `with the default connector of ebx-connectors`. | At every pass |
| `GovernanceSettings` (`DEFAULT`) | `fallbackProfile` (`Badministrator`: receives tag reviews and access requests whose responsible person has no EBX access, and may decide for them), `notifyExternal` (true), `externalApprovalLinks` (**false**), `linkValidityDays` (7, clamped 1 to 90), `publicBaseUrl` (`http://localhost:8080`), `linkSecret` (generated, EBX-encrypted; changing it kills every link already sent). | At each use |
| `TrustSettings` (label "Trust settings", menu Settings › "Trust and data quality settings"; key `code`, row `DEFAULT`) | **The module creates the row `DEFAULT` at the start when it is missing, with every switch off** (kernel line `created the data quality settings row DEFAULT, with tickets, alerts and the volume and freshness watch off`): on a new catalog as on an upgraded one nothing is switched on until an administrator ticks it. A row an administrator deletes comes back at the next start, again with everything off. Fields the module reads: `dqAutoTickets` "Open a ticket when a rule turns bad" (false); `dqAlerts` "Raise data quality alerts" (false); `dqTicketDueDays` "Ticket due in (days)" (5, at least 1); `dqNotifyChange` "Notify followers of a change of (points)" (1); `dqExceptionFolder` "Failed rows folder" (empty; needs `ebx.catalog.dq.exceptionRoot`, section 3.1); `obsEnabled` "Watch volume and freshness" (false); `obsMinHistory` "History before alerting (points)" (5, at least 2); `obsSensitivity` "Default band width" (3). Fields **not read yet** (the trust score keeps its built-in weights): the four weights, `profileRecencyDays`, `freshnessSlaDays`, `nullRateDeltaThreshold`, `rowDropRatioThreshold`, `highTrustThreshold`, `moderateTrustThreshold`. Written by ADMINISTER only. | At each run, observation and ticket |
| `GovernanceSettings.assetApproval` ("New assets wait for a steward", false) | On: every asset created afterwards, whoever creates it, starts with the onboarding approval `PENDING`, until a steward approves or rejects it (Catalog tools). A waiting asset is not hidden. | At each asset creation |
| `AutomationRule` (label "Automation rules", key `code`) | What the catalog does by itself on an event: `active`, `event`, the conditions, the actions (`setGate`, `openTicket`, `preparePush` + `pushRole`, `notify`, `notifyOwners`). No rule exists unless a steward writes one or `ebx.catalog.seedAutomationExamples` created the two examples (inactive). Written by STEWARD. | At each event |
| `DQDimension` | The seven shipped dimensions (seeded when absent, an edited row is never touched); ADMINISTER adds or renames. | At use |
| `ProcessWorkflow` (key `id`) | `process`, optional `domain` and `source` (a row for a more specific scope wins), `publication`, `active`, `shipped` (shipped rows are read-only for everybody: duplicate to override), `contractCheck`, `notes`. | At each launch |
| `Source` | `connector`, schema filter, `grantSql` / `revokeSql` (executed by Connectors with `${asset}` = qualified name, `${user}` = the request's `dbUser`), per-source flow settings. | At use |
| `Tag`, `Domain`, `GlossaryTerm`, `Policy`, `CustomAttributeDefinition`, `Person` | Classification and governance content. Tag name hints and data types drive detection. `Person` rows link owners and stewards to an EBX user or role and an e-mail. | At use |
| `DataProduct`, `OutputPort`, `ProductField` | Products and publication channels: `maxLagMinutes`, `autoPublish`; the publication caps each table at the port's `maxRecords` (field "Rows per table (cap)", 1 to 200,000), else `-Debx.catalog.portMaxRecords`, else 10,000. **A table cut at the cap ends the publication with the port status `TRUNCATED`** (the rows sent are committed and counted, the message says the copy is partial), never as `OK`; a `TRUNCATED` port that is late raises its SLA alert as CRITICAL. Raise the cap and publish again (audit D-19). | At use |
| `Favorite` | Per user. | — |
| `BackgroundTask` (label "Background tasks", key `id`) | The language-model passes started from a screen or with `async=true`: `kind`, `state` (`QUEUED`, `RUNNING`, `DONE`, `FAILED`, `CANCELLED`, `INTERRUPTED`), `target`, `launchedBy`, `createdAt` / `startedAt` / `finishedAt`, `done` / `total`, `message` (the error of a failed task; since wave 12 also the errors a pass that ended `DONE` reported, such as a connection whose `maxTokens` is too low). Written by the module only. A task left waiting or running by a stop reads `INTERRUPTED` after the next start. | Each start, each job |
| `AccessRight` (label "Access rights", key `profile`) | `profile` (a role of the directory, or Everyone: `R<role>`, `Beveryone`), `right` (`CONSUME`, `STEWARD`, `OWN`, `ADMINISTER`; each includes the previous), `comment`. Only an EBX administrator writes it (records read-only and creation closed for everybody else, the catalog administrator included). Section 4.1. | Within 5 s (cache), no restart |

Since audit D-09 the settings tables `TaggingSettings`, `GovernanceSettings`, `Policy` and `CustomAttributeDefinition` are
read-only for whoever does not hold ADMINISTER (an access rule on their records, and on each field of a new record); the
EBX permissions of the dataset still apply on top.

### 3.3 Promotion between environments

ebx-connectors hosts two screens, **Export for another environment** and **Import from another environment**, that move
configuration from one ON EBX environment to another one piece at a time; each module with configuration worth moving is a
*provider* (contract `ebx-promotion.provider` 1.0.0, `docs/PROMOTION.md` of ebx-connectors). The catalog registers its provider at
startup, MBean `com.on.ebx.promotion:type=Provider,module=ebx-data-catalog`, and unregisters it when the module stops; a start-up
line says so (`promotion provider registered`). `-Debx.catalog.promotion=false` registers nothing.

- **Rights.** `describe` needs no right; `inventory`, `export`, `check` and `import` ask the catalog right **ADMINISTER** and run
  with the caller's session: a row or a field the session may not read is not offered, and the import writes nothing EBX would not
  let that session write (`FORBIDDEN` without the right, `UNAVAILABLE` without the DataCatalog dataset).
- **What moves and its key** (`core/PromotionModel.java`; `PromotionModelTest` fails when a table of the model is neither moved
  nor listed as never moved):

| Kind | Table | Key |
|---|---|---|
| `person`, `domain`, `tag`, `glossaryTerm`, `dqDimension`, `dqRuleTemplate`, `customAttribute`, `dataProduct`, `dqScorecard`, `automationRule` | Person, Domain, Tag, GlossaryTerm, DQDimension, DQRuleTemplate, CustomAttributeDefinition, DataProduct, DQScorecard, AutomationRule | the table's code |
| `policy` | Policy | `id\|version` |
| `source` | Source | source id |
| `outputPort` (with its ProductField rows) | OutputPort | `product code\|port code` |
| `dqRule` | DQRuleOccurrence | `column key\|rule name` |
| `processWorkflow` (rows added by an administrator; the shipped rows never move) | ProcessWorkflow | `process\|domain\|source` |
| `taggingSettings`, `governanceSettings`, `trustSettings` | TaggingSettings, GovernanceSettings, TrustSettings | the row's code (`DEFAULT`) |

- **Never moved**: scan, run and observation results (Asset, Column, Job, Run, LineageEdge, ProfileSnapshot, ColumnSample, Alert,
  DQRuleRun, DQScoreSnapshot, DQIssue, AssetVolumeSnapshot, PipelineGateCheck, MetadataPush, AutomationRun), suggestions, access
  requests, usage and audit history, personal rows (favourites, saved searches, dashboard widgets), background tasks, planned
  structure changes (four-eyes approvals of one environment) and AccessRight (each environment's administrator decides who uses
  the catalog). Inside a moved row, the fields the module or the runs write never move either: scores (`dq*`, trust score),
  last scan, publication results and stamps of a port, a rule's last run, an automation rule's counters and `editedBy`, the
  contract check of a process workflow.
- **Environment-local values, not moved:** `OutputPort.connectorsMappings` (Connectors mapping numbers: set them on the target;
  an updated port keeps its own), `GovernanceSettings.publicBaseUrl`, and the secret `GovernanceSettings.linkSecret` (exported as
  `TO_BE_SET`, never written; `secretsToEnter` names it when the target has none).
- **References.** Inside an item a reference is a business key: the asset and column keys of the scans stay as they are (a
  warning when the target has not scanned them; the option `dataspaces` rewrites the dataspace part of the keys of EBX sources),
  the scorecards' rules (numbers in the table) are written as rule keys and turned back into the target's numbers. A reference
  to an item that is neither on the target nor in the section is a warning (the value is kept; EBX's validation lists it), or a
  refusal of the item when it is useless without it (a port's product, a tag's policy binding).
- **Dependencies on Connectors.** A source item names its connection (`{"module":"ebx-connectors","kind":"connection"}`) and its
  root flows by label (`Catalog scan: <id>`, `Catalog profile: <id>`, `Catalog sample: <id>`, usage, lineage, jobs, glossary, and
  the grant and revoke flows when the source has the statement); when the Connectors contract answers (`flows.get`), only the flows
  that exist are named. The tagging settings name the language-model connection. The catalog never reads the Connectors tables
  for this.
- **check** reads only (no procedure, no log line). **import** computes the same plan, then writes every `created` and `updated`
  item in one procedure with the caller's session, in dependency order (people, policies… settings last): all or nothing, the
  error says why. The triggers of the tables apply as to a write made in the screens: a created source creates its missing
  Connectors flows (`SourceTrigger`: import the ebx-connectors section first), a glossary term suggests itself on matching
  columns, a rule takes its asset from its column, an automation rule records the importer in `editedBy`, a port records the
  importer in `lastChangedBy`, an active process workflow is refused by its trigger when its workflow is not published (the check
  refuses it first). One kernel line per import: `promotion import by <user>: N item(s) created, M updated`.
- **keepExisting** (default `true`) applies to every kind: an item the target has, different, is `kept`.

## 4. Security settings for production

Two layers decide what a user gets, since audit D-09: the **catalog right** opens an entry point (a screen, an MCP tool,
a REST route, a part of a record form), and **EBX's own permissions** on the `DataCatalog` dataspace and dataset still
decide which records and fields that entry point shows or writes. A right never widens what EBX lets the user read or
write. Section 4.1 is the reference; the table after it covers the other settings.

### 4.1 Rights (audit D-09)

**The rights.** Each includes the ones before it.

| Right | What it opens |
|---|---|
| `CONSUME` | Search and browse: the marketplace (and its "Request access"), the home page, the asset, source and product explorers, the business glossary, "My favorites", the lineage journey and the lineage views, the seven MCP tools, the data contract route. Since the data quality lot: the services "Search the catalog" and "My catalog dashboard" with their routes (search, saved searches, dashboard widgets), the pipeline gate route, the failing-records file of a rule and the preview of a table of this instance (each as far as EBX lets the caller read the data). Since 1.7.0: the Data preview tab itself for such a table, and the Model tab of a source with its route `GET /v1/sources/{id}/model` (metadata the caller already reads in the catalog). |
| `STEWARD` | Also govern: the tag review and glossary review screens, "Request glossary edit", the language-model pass on one asset (REST, for an asset the caller reads and reviews), the rules pass on one asset, the policy inspection tab, deciding an access request on an approver's behalf and reading its approval link (REST, also the governance profile). Since the data quality lot: the services "Data quality", "Catalog tools" and "Usage analytics", the policy script of a source, writing rules, rule templates, scorecards, tickets, automation rules, pushes and business processes, and reading the raw values the catalog keeps (below). |
| `OWN` | Also build and run data products: the product wizard, the usage-notes draft of a product (also its owner or the governance profile), the Publish / Simulate buttons and route of an output port (also the EBX permission to modify the port). |
| `ADMINISTER` | Also run the catalog: OpenLineage ingestion (`POST /openlineage`, also the EBX permission to create in the six tables it writes), opening the tag reviews of the whole catalog, bulk governance, the rules pass over the whole catalog, choosing another language-model connector (`connector=`), the module status, the data preview of a table read at its source (the button is offered to EBX administrators only: the preview service of ebx-connectors answers nobody else), filing an access request for someone else, editing the settings tables (`TrustSettings` and `DQDimension` among them), the service "New source", creating, changing and running a condition (XPath) quality rule. |

**Who holds what.** Nothing is granted by default: an authenticated user without a right gets no catalog screen, an
empty MCP tool list and 403 on every route except the three open ones below. The **EBX administrator** and the **system
user** (workflow steps, scheduled tasks, the module's startup) hold every right. Two ways to give a right, which add up
(a session holds the widest right any of its roles brings):

- the **default roles** `CatalogConsumer`, `CatalogSteward`, `CatalogOwner`, `CatalogAdmin`: create them in the
  directory and put users in them; `-Debx.catalog.role.consumer|steward|owner|admin` renames them (section 3.1);
- the table **Access rights** of the catalog dataset (Administration of the data, `DataCatalog` > Access rights): one
  row per role that **already exists** in the directory (the list offers the directory's roles and Everyone), with its
  right. `Everyone -> CONSUME` gives every authenticated user the reading they had in v1.1.0. Only an EBX administrator
  can write this table (a catalog administrator cannot give rights); a change applies within 5 seconds, without restart.
  A row naming a role that does not exist is flagged in the validation report and gives nothing.

**Refusals.** A refused call answers `Access denied: <what> requires the data catalog right <RIGHT>. An EBX administrator
gives it to one of your roles in the table 'Access rights' ... (the role '<default role>' has it by default).` (REST 403,
MCP tool error, disabled service), and writes one `kernel.log` line `[data-catalog] access denied: user U, <entry point>
(needs RIGHT)`. A service the user may not run is neither in the Actions menus nor runnable by its URL. At each start
one line says how many rows the table holds and which default roles exist, and a warning says so when nobody but the
EBX administrator can use the catalog.

**Every entry point and its right** (the decisions live in `CatalogRights`; `CatalogRightsTest` fails the build when a
tool, route or service has no decision, and checks that each route answers 403 below its right before doing anything).
An entry point nobody classified asks ADMINISTER.

| Entry point | Right | Also checked |
|---|---|---|
| MCP `catalog_search`, `describe_product`, `describe_asset`, `explain_term`, `get_lineage`, `check_freshness`, `get_contract` | CONSUME | The reads run under the caller's session (records and fields EBX hides are left out). `tools/list` lists only the tools the caller may call. |
| `GET /v1/lineage/neighbors`, `/lineage/links`, `/lineage/attributes`, `GET /v1/ports/{id}/contract` | CONSUME | Same: what EBX lets the caller read. |
| `GET /v1/tagging/llm`, `POST /v1/tagging/llm` | STEWARD | The asset must be readable, and the caller its reviewer, the governance profile or an administrator; `connector=` asks ADMINISTER. |
| `POST /v1/glossary/suggestions` | STEWARD | One asset: readable (with `llm=true`: also its reviewer or the governance profile); the whole catalog: ADMINISTER or the governance profile. |
| `POST /v1/approvals/requests/{id}/decision`, `GET /v1/approvals/requests/{id}/link` | STEWARD | And a member of the governance profile (or an administrator). |
| `POST /v1/products/{code}/usage/draft` | OWN | The product readable, and the caller its owner, the governance profile or an administrator. |
| `POST /v1/ports/{id}/publish` | OWN | The EBX permission to modify the port. |
| `POST /v1/openlineage`, `POST /v1/tagging/reviews` | ADMINISTER | They write with all privileges: also the EBX permission to create in the tables they write (or an EBX administrator). |
| `GET /v1/status` | ADMINISTER | — |
| `GET /v1/jobs/{id}`, `POST /v1/jobs/{id}/cancel` | CONSUME | Only the user who started the job, or a catalog administrator (404 for anyone else). A job itself asks the right of the route or screen that starts it (tagging, semantic and glossary passes: STEWARD; usage draft: OWN; `CatalogRights.jobs()`), checked again when it is submitted. |
| `GET /v1/search`; `GET`, `POST /v1/searches`, `DELETE /v1/searches/{id}`; `GET /v1/dashboard`, `POST /v1/dashboard/widgets`, `DELETE /v1/dashboard/widgets/{id}` | CONSUME | The search reads under the caller's session (hidden assets, tables and fields are left out, with a warning). A user reads their own saved searches and the shared ones, and removes only their own rows (404 otherwise, a catalog administrator included). `limit` of the search: 200 by default, 2,000 at most. |
| `GET /v1/gate?asset=&job=&strict=` | CONSUME | The asset must be readable by the caller (404 otherwise). The reasons named are the ones the caller may read; the others are counted (`reasonsNotVisible`). The check row is written by the module. 409 for a qualified name carried by several sources, and for a blocked gate with `strict=true`. |
| `GET /v1/dq/rules/{id}/failing.csv` | CONSUME | The rule readable (404), on a table of this instance (409), and the measure allowed to this caller (403 with the engine's reason: table or field not readable, field hidden on some records, condition rule without ADMINISTER). Measured at the call with the caller's session; records the caller may not open are left out; a value is written only for a readable field of a column classified Public or Internal, `[MASKED]` otherwise. Nothing is recorded. |
| `POST /v1/preview` | CONSUME | A table of this instance, read in place: also EBX's read permission on the asset, the dataspace, the dataset, the table, each record and each field; at most 20 rows, never an offset; a column is shown only when classified Public or Internal with no protected tag, applied or pending (`PreviewRules`); answer marked `no-store`; one kernel log line per read (`[data-catalog] data preview: user= asset= rows= columnsShown= columnsMasked=`), never a value. |
| `GET /v1/preview/plan` | CONSUME | The asset readable by the caller (404). What a preview would show, column by column, with the reason of each mask; no value. |
| `GET /v1/sources/{id}/model` | CONSUME | The source readable (404). Tables, columns and relations of the source for its diagram: catalog metadata only, limited to the assets and columns the caller reads; 80 tables and 300 columns per table at most. |
| `GET /v1/policies/sources/{id}.sql?role=` | STEWARD | The source readable (404). Text only: the catalog runs nothing. |
| `GET /v1/structures/{id}.sql` | STEWARD | The planned change readable (404). The DDL in the dialect of its source; the catalog runs nothing. |
| `GET /v1/structures/{id}.dbt.yml` | STEWARD | The planned change readable (404). A dbt schema of its new tables. |
| `GET /v1/structures/{id}.odcs.yaml` | STEWARD | The planned change readable (404). An ODCS v3 contract of its new tables. |
| `GET /v1/openlineage` | open (authenticated) | Health check of an emitter: the contract and the caller's login, no catalog content. |
| `GET` / `POST /v1/approvals/{token}` | open (anonymous) | The signed, single-use approval link is the authorization. |
| `POST /mcp`; `GET`, `DELETE`, `OPTIONS /mcp` | open (authenticated) | Transport; each tool asks its right. |
| Services Catalog home, Data marketplace, Asset / Source / Product explorer, Business glossary, My favorites | CONSUME | Read under the user's session. |
| Services Review tag suggestions (TagReview), Glossary review, Request glossary edit | STEWARD | TagReview is also open to the asset's reviewer and the governance profile, who receive its work item from the `CatalogTagReview` workflow. Since the table rules (below) they need at least CONSUME to see the asset; without STEWARD the screen writes their decisions with all privileges, limited to the suggestions of that asset. |
| Services Search the catalog (`CatalogSearch`), My catalog dashboard (`CatalogDashboard`) | CONSUME | Table services of `Asset` (Actions menu; also usable as perspective actions: **the shipped perspective file has no entry for them**). |
| Services Data quality (`DataQuality`), Catalog tools (`CatalogTools`), Usage analytics (`CatalogUsage`) | STEWARD | Data quality: on `Asset`, `Column`, `DQRuleTemplate`, `DQRuleOccurrence`, `DQScorecard`, `Alert`. Catalog tools: on `Asset`, `LineageEdge`, `Source`, `MetadataPush`. At most 250 selected records each. A rule is measured with the user's session (below). Certify, remove certification and the onboarding decision check STEWARD again, then the module writes the administrator-only fields. Approve / Reject of a push: STEWARD **and** not the person who prepared it, nor the creator or last hand editor of the automation rule that prepared it. |
| Service New source (`SourceWizard`) | ADMINISTER | And EBX's permission to create a source. |
| Service Product wizard | OWN | The product is created with the user's EBX permissions. |
| Service Bulk governance | ADMINISTER | — |
| Record-form tabs: Lineage journey / Governance policies / usage-notes draft button / port Publish and Simulate buttons / Data preview / Data preview of a table read at its source / Model of a source | CONSUME / STEWARD / OWN / OWN / CONSUME / ADMINISTER (and EBX administrator: the rule of ebx-connectors) / CONSUME | The rest of a record form is opened by EBX's own permission on the record; its counters, related tabs, columns, lineage and evidence read under the user's session. |
| Workflow steps and scheduled tasks | system user | They act for nobody: the work items go to the persons Stewardship chooses (section 3.14 of the guide). |

**The rights now also apply to the tables** (audit D-09, wave 7, `CatalogTableRights`). Until wave 6 the rights guarded
the module's entry points only: a user with CONSUME, given write access to the dataset by EBX, could still change any
row through the EBX forms or Data Services (a no-op rewrite of a `Domain` label answered 204). Every table of the
`DataCatalog` dataset now carries an access rule that follows the catalog right of the session, on top of the EBX
permissions (it only restricts):

| Table | No right | CONSUME | STEWARD | OWN | ADMINISTER | Create | Delete |
|---|---|---|---|---|---|---|---|
| `Domain`, `Tag`, `Person`, `Source`, `Job`, `Run`, `ProfileSnapshot`, `ColumnSample`, `TaggingSettings`, `GovernanceSettings`, `Policy`, `CustomAttributeDefinition`, `ProcessWorkflow` | hidden | read | read | read | write | ADMINISTER | ADMINISTER |
| `Favorite` | hidden | own rows, read | own rows, read | own rows, read | own rows, read (the EBX administrator sees all) | nobody by hand: the star writes them | — |
| `BackgroundTask` (wave 10) | hidden | own rows, read | own rows, read | own rows, read | all rows, read | nobody by hand: the module writes them | the module's retention |
| `Asset` | hidden | read | write `businessName`, `description`, `sensitivity`, `tags`, `scanState`, `scanConfirmedBy`, `scanConfirmedAt`, and since the data quality lot `gateMode`, `gateMinScore`; the rest read (certification and onboarding approval are written by the module after its STEWARD check) | same as STEWARD | write | ADMINISTER | ADMINISTER |
| `Column` | hidden | read | write `businessName`, `description`, `glossaryTerm`, `sensitivity`, `tags`; the rest read | same as STEWARD | write | ADMINISTER | ADMINISTER |
| `Alert` | hidden (and `ACCESS` alerts only for their decider, as before) | read | write `status`, `acknowledgedBy`, `acknowledgedAt`, `feedback` (the answer to a volume or freshness alert); the rest read | same as STEWARD | write | ADMINISTER | ADMINISTER |
| `LineageEdge` (since the data quality lot; it was in the first row) | hidden | read | write `reviewStatus` (confirm or reject a suggested edge); the rest read | same as STEWARD | write | ADMINISTER | ADMINISTER |
| `DQRuleTemplate`, `DQRuleOccurrence`, `DQScorecard`, `DQIssue`, `AutomationRule`, `MetadataPush` | hidden | read | write | write | write | STEWARD | STEWARD |
| `DQDimension`, `TrustSettings` | hidden | read | read | read | write | ADMINISTER | ADMINISTER |
| `DQRuleRun`, `DQScoreSnapshot`, `AssetVolumeSnapshot`, `PipelineGateCheck`, `AutomationRun`, `AssetAuditLog` (rows written by the module) | hidden | read | read | read | write | ADMINISTER | ADMINISTER |
| `SavedSearch` | hidden | own rows and the shared ones, read | same | same | all rows, read | nobody by hand: the search page and its routes write them | the owner, through the route |
| `DashboardWidget` | hidden | own rows, read | same | same | all rows, read | nobody by hand: the dashboard and its routes write them | the owner, through the route |
| `AssetView` (page views, only with `ebx.catalog.usage.recordViews`) | hidden | own views, read | all rows, read | all rows, read | all rows, read | nobody by hand: the module writes them | the module's retention |
| `GlossaryTerm`, `TagSuggestion`, `TermSuggestion` | hidden | read | write | write | write | STEWARD | STEWARD |
| `DataProduct`, `OutputPort`, `ProductField` | hidden | read | read | write | write | OWN | OWN |
| `AccessRequest` | hidden | read; **files** a request (for themselves, `PENDING`, no decision field set: `AccessRequestTrigger`) | same | same | write | CONSUME | ADMINISTER |
| `AccessRight` | hidden | read | read | read | read (the EBX administrator writes) | EBX administrator | EBX administrator |

The EBX administrator and the system user always write (except where a rule of the module says otherwise for everybody:
favorites, shipped process workflows). Rows are made read only by a rule on the records; creation is closed field by
field (a creation rule on the table node itself would put the whole model in error); a read-only record cannot be
deleted, and on `Asset`, `Column`, `LineageEdge` and `Alert`, whose steward fields keep the record writable for a
steward, the triggers refuse a deletion below ADMINISTER. Custom attribute values (`customAttributes`) and the
governance history stay ADMINISTER (they already were, through their trigger and bulk governance). A session's right
is looked up once per 5 seconds. `CatalogTableRightsTest` fails the build when a table of the model has no decision.

**What the table rules of the data quality lot add** (`CatalogTableRights`, `OwnRowsAccessRule`, `RawValues`, the triggers):

- **Own-rows tables.** `SavedSearch`, `DashboardWidget` and `AssetView` are filtered record by record: a user sees their own rows
  (and shared saved searches; STEWARD and above see every page view, which the usage page needs). A catalog administrator, the
  EBX administrator and the system user see every row. The rows are read-only for everybody in the EBX forms: the module writes
  them, with all privileges, after its own checks.
- **Raw values are STEWARD and above.** Besides the minimum, maximum and mean of a profile and the sampled values (section 4.2,
  D2-02), three fields hold what the source holds and are hidden below STEWARD: `ProfileSnapshot.topValues` (the most frequent
  values of a column, kept only for columns classified Public or Internal), `DQRuleRun.failedKeys` (the keys of the records that
  failed a rule: a key can be an e-mail address) and `DQRuleRun.failureSamples` (values kept by runs of earlier builds).
- **Condition (XPath) rules.** `DQRuleOccurrence` is a steward's table, but creating a rule of type `XPATH_PREDICATE`, or
  changing its type or expression, is refused below ADMINISTER by its trigger (the condition can read any field of the table),
  and the engine runs such a rule only for a holder of ADMINISTER.
- **Pushes.** `MetadataPush` is a steward's table, but its trigger refuses a hand change of the status, of the approval and of
  the outcome fields ("…change only through its Approve and Reject actions"), forces a row created by hand to `DRAFT` in its
  creator's name, and sends an approved push back to `DRAFT` when its SQL, title, source, asset, kinds or role change.
- **A quality rule is measured with the session of whoever runs it** (the steward in the Data quality service, the scheduler
  entry for `DQRunTask`), never with all privileges. A runner who may not read the dataspace, the dataset, the table or the
  field, who has the field hidden on some records, or who does not see every record of the table, gets a refusal and **nothing
  is recorded**. The two record-level checks are skipped for the system user only (`Session.isSystemUser()`).

**Who writes the tables, and the right each writer needs.**

| Writer | Session | Tables | Right needed |
|---|---|---|---|
| Startup installer, seeds, `KeyMigration`, placeholder sweep | the module's (administrator / system), all privileges | all | none (unchanged) |
| Workflow steps (approval, revocation, publication, tag review close, alert dispatch, glossary edit) and the Connectors flows they run | system user | `AccessRequest`, `Alert`, `OutputPort`, `Asset`... | none (unchanged) |
| Scheduled tasks of the catalog (SLA sweep, access revocation) | the scheduler entry's user, all privileges | `OutputPort`, `AccessRequest`, `Alert` | none (unchanged) |
| `DQRunTask` (section 5) | the scheduler entry's session; the business tables are read **with that session's EBX permissions**, the catalog rows are written by the module | `DQRuleOccurrence`, `DQRuleRun`, `DQScoreSnapshot`, `DQIssue`, `Alert`, `AssetVolumeSnapshot`, the quality fields of `Column`, `Asset`, `GlossaryTerm`, `DataProduct`, `Domain`, `DQScorecard` | none for the system user; an entry that names a user needs EBX read access to every table its rules check, and ADMINISTER to run condition rules |
| Data quality service, Catalog tools, the gate route, the search and dashboard routes | the user; rows written by the module after the check of the right | the tables of the data quality lot, `PipelineGateCheck`, `SavedSearch`, `DashboardWidget`, `MetadataPush`, `LineageEdge` (suggestions) | STEWARD (services), CONSUME (routes) |
| Automation rules | the session of the write that fired them (a column change, a rule run, a gate call) | `Asset.gateMode`, `DQIssue`, `MetadataPush`, `Alert`, `AutomationRun` | none: the module writes; a push it prepares is in the name of the person whose action fired the rule, or `automation: <code>` for the system user |
| Retention (module thread) | system user, all privileges | history tables, acknowledged `Alert` rows (delete) | none (the alert trigger lets the system user delete) |
| Triggers of the catalog (tags applied from an accepted suggestion, review opened, alert raised, column type change, profile figures, glossary links, access request routed) | the session of the write that fired them | `Column`, `Asset`, `Alert`, `TagSuggestion`, `TermSuggestion`, `ProductField`, `AccessRequest`, `Job` | none: since wave 7 their follow-up writes run with all privileges (`ModuleWrites`); the write that fired them is checked |
| Marketplace "Request access" | the user | `AccessRequest` (create) | CONSUME |
| Favorites star | the user, all privileges | `Favorite` | CONSUME (the service) |
| Tag review screen, glossary review screen, language-model and glossary REST passes, rules pass on one asset, semantic classification | the user | `TagSuggestion`, `TermSuggestion`, `GlossaryTerm` (drafts), `Column` steward fields | STEWARD; the asset's reviewer or the governance profile without STEWARD: CONSUME, the tag review screen then writes with all privileges for that asset only |
| Product wizard, usage-notes draft | the user | `DataProduct` (then ports with all privileges) | OWN |
| Port publication (button, route, workflow) | the user, all privileges after the OWN check | `OutputPort` | OWN |
| On-behalf decision, approval link page | the user / anonymous, all privileges | `AccessRequest` | STEWARD + governance profile / the signed link |
| Bulk governance | the user | `Asset`, `Column`, `Tag`, `LineageEdge` | ADMINISTER |
| `POST /v1/openlineage`, `POST /v1/tagging/reviews` | the posting account, all privileges | lineage tables, `Asset` | ADMINISTER (wave 6, unchanged) |
| **ebx-connectors: a catalog scan, profile, sample, lineage or Collibra flow** run by a person (screen, MCP `connectors_sync`, REST), by its asynchronous worker (same user), by a scheduler entry or by a webhook account | that user, **without** all privileges (the mapping engine writes and looks rows up under the session) | `Asset`, `Column` (create, modify, delete of missing columns), `ProfileSnapshot`, `ColumnSample`, `LineageEdge`, `Job`, `Run`, `GlossaryTerm` | **catalog ADMINISTER**, in addition to the Connectors right RUN. A RUN holder with only CONSUME sees the rows but every write is refused (the run reports field errors); without a catalog right the rows are hidden, the lookups find nothing and every creation is refused. The scan bookkeeping on `Source` (`lastScan*`) is written with all privileges and needs nothing. |
| ebx-connectors: `connectors_catalog_source apply=true`, `POST /lineage/catalog-source` | the user (Connectors MANAGE) | `Source` | catalog ADMINISTER |
| ebx-connectors: accepting a trust conflict on a catalog record | the user | the record's field | the right of that field (STEWARD for a steward field, ADMINISTER otherwise) |
| ebx-connectors: OpenLineage events (runs, publications, declared lineage) | the stored account of the `openlineage` sink connector, over HTTP | lineage tables | ADMINISTER (wave 6) |
| MDM Factory: deduced-scan Confirm / Leave out | the user | `Asset` (`scanState`, `scanConfirmedBy`, `scanConfirmedAt`) | STEWARD |
| MDM Factory: deduced-scan Rename, registering a source for a deduced scan from the wizard | the user | `Asset`, `Column` (create, delete), `Source` (create) | ADMINISTER |
| MDM Factory: data product publication (wizard step 8, `POST .../distribution/product`) | the user | `DataProduct`, `OutputPort` | OWN |
| MDM Factory: deduced-scan writer, onboarding and scan jobs started from the wizard | system (job queue) | `Asset`, `Column`, `Source` | none |
| MDM Factory: reads of the catalog (landing plan, review, product detection) | no session | — | none (reads without a session are not filtered: the Factory shows catalog content to its users whatever their catalog right) |

**Who needs which Connectors role** (decided 2026-10-07, wave 12). The catalog calls ebx-connectors' contract under the
person's **own session**, never with a stored account, so Connectors checks its own rights (`ConnectorsAccess`: roles,
or a row of Connectors' table Access rights) on top of the catalog right. A refusal names the Connectors right and the
role that holds it.

| What the person does in the catalog | Catalog right | Connectors right (default role) |
|---|---|---|
| Asks the language model: "Ask the model" and semantic classification in the tag review, glossary suggestions with `llm=true`, the usage-guidance draft, `POST /v1/tagging/llm` | STEWARD (usage draft: OWN) | **RUN** (`ConnectorsOperator`) |
| Creates or edits the flows of a source: saving a `Source` (its flows are declared or updated then), or editing a flow in Connectors' screens from the source's Flows tab | ADMINISTER | **MANAGE** (`ConnectorsDesigner`, which includes RUN) |
| Runs a catalog flow (Scan now, Run on the Flows tab: Connectors' own screen) | ADMINISTER (the flow writes the catalog under that session) | **RUN** (`ConnectorsOperator`) |
| Everything else (search, review, decide, publish a port) | as above | none |
| The automatic language-model pass, the flows the module declares at start, workflow steps | none (the module, system user) | none |

A steward who should both edit flows and run the language-model passes is given `ConnectorsDesigner`; one who only asks the
model, `ConnectorsOperator`. The language-model connection itself (its key, URL, `maxTokens`, and the default connection)
is set in ebx-connectors by its administrators, not by the catalog.

**What the module does not set: the EBX permissions.** The dataspace `DataCatalog` and its dataset are created owned by
`administrator` and the module writes no permission (EBX has no documented API to write them, and a wrong rule could
lock the administrator out). The catalog right opens the entry point; EBX decides the data behind it. Set, in
Administration > the `DataCatalog` dataspace and dataset > Permissions, for each role you mapped:

| Role holding | Dataspace `DataCatalog` | Dataset `DataCatalog`, tables |
|---|---|---|
| CONSUME | Read | Read on the tables you want consumers to see (typically `Domain`, `Tag`, `GlossaryTerm`, `Source`, `Asset`, `Column`, `LineageEdge`, `Job`, `Run`, `DataProduct`, `OutputPort`, `ProductField`, `Person`, `ProfileSnapshot`); **create** on `AccessRequest` (the marketplace files the request under the user's rights); hide `ColumnSample`, `TaggingSettings`, `GovernanceSettings`, `AccessRight` if they should not see them. Hidden records stay hidden in every screen and tool. |
| STEWARD | Read-write | Write on `Asset`, `Column`, `GlossaryTerm`, `TagSuggestion`, `TermSuggestion`, `Alert` (decisions are written with the user's rights; the table rules above then leave only the steward fields of `Asset`, `Column` and `Alert` writable). `Domain`, `Tag` and `Person` are ADMINISTER since wave 7. |
| OWN | Read-write | Write on `DataProduct`, `OutputPort`, `ProductField` (the wizard creates the product with the user's rights; publishing needs write on the port). |
| ADMINISTER | Read-write | Write on everything, including the settings tables; for an ingestion account: create on `Source`, `Asset`, `Column`, `Job`, `Run`, `LineageEdge`; the same for the users (or scheduler entries) that run catalog scans in ebx-connectors. |

**The dataspace AND the dataset.** A role needs EBX's permission on both. A
role holding a catalog right but no permission on the **dataspace** `DataCatalog` gets 403 on every route, with EBX's own
message about the "permissions for selecting the dataspace"; adding a profile in the permissions screen of the **dataset**
gives it read-write by default, and the module's own table rights (above) then decide what it really writes. So for a
steward: add the role on the dataspace, add it on the dataset, and leave the table rules of the module to narrow the writing.
The tables of the data quality lot need no permission of their own beyond that: `CatalogTableRights` hides, opens or closes
each of them by catalog right.

**The business tables a rule checks are another matter.** A quality rule, the value profile, the volume watch and the
failing-records file read the EBX table the asset describes (another dataspace and dataset of this instance) with the
permissions of the person, or of the scheduler entry, who runs them: give those people read access there, or let the
scheduled run measure.

Without a read permission on the dataspace, a user with a right sees empty screens and an MCP answer "You have no access
to the data catalog". Never remove the administrator's own access; the table Access rights and the four settings tables
stay writable by the EBX administrator whatever the rights. Tests: `CatalogRightsTest`,
`CatalogTableRightsTest`, `ScreenReadsTest`.

### 4.2 Other security settings

| Setting | Default | What to do, and why |
|---|---|---|
| Who may post lineage | `POST /v1/openlineage` and `POST /v1/tagging/reviews` write with **all privileges**. They answer 403 unless the caller holds the catalog right ADMINISTER (audit D-09) **and** is an administrator, the system user, or has EBX's permission to create records in every table the route writes (`Source`, `Asset`, `Column`, `Job`, `Run`, `LineageEdge` for lineage; `Asset` for reviews); the refusal names the missing right or tables and logs a line. | Give each emitter (Connectors, the Factory, dbt, Airflow) a dedicated account in a role mapped to ADMINISTER and grant it create rights on exactly those tables, never administrator. The same rule protects the one-off installer: an ordinary caller never runs it (audit D-28). |
| The three routes that call the language model | `POST /v1/tagging/llm`, `POST /v1/glossary/suggestions?llm=true`, `POST /v1/products/{code}/usage/draft`. Since 2026-10-06 they answer only a caller who can read the asset and may ask the model about it (the review screen's rule); since audit D-09 also the catalog right STEWARD (`usage/draft`: OWN); the `connector` override needs ADMINISTER; `usage/draft` answers a privileged caller, or a caller who reads the product and is its owner, the governance profile or an administrator (403 otherwise). | Nothing to set. Know that these routes send catalog metadata outside EBX. |
| What leaves EBX to the model | The tag list; table name, kind, source, domain, row count, description and **all column names**; per column its name, type, business name, description and up to `maxValues` sampled values, `MASKED` by default (**shape only** since audit D3-11: the length and, per character, `a` lower-case letter, `A` upper-case letter, `9` digit, ASCII separators as they are, `*` for anything else; no real letter or digit is sent, not even the first, so `06 12 34 56 78` leaves as `99 99 99 99 99`; a value of one or two characters leaves as its own one- or two-character shape; values are cut to 80 characters before, and the prompt says so: "masked: shape only, a = lower-case letter, A = upper-case letter, 9 = digit, separators kept"). Names and descriptions are sent as they are scanned (a hostile column name can steer the classification; answers are limited to known tag codes and stay `PENDING`). | Keep `sampleValues` at `MASKED` or `NONE` for an external provider; `RAW` only with the data protection officer's agreement. Limit who may edit `TaggingSettings` and the connector row. |
| Outbound traffic of the language-model pass | The catalog calls the provider **itself** (`LlmTagging` reads the connector row as data and speaks the provider's chat API over its own `HttpURLConnection`). The Connectors outbound allow-list (`ebx.connectors.allowedHosts`) and its secret confinement (`ebx.connectors.secrets.dir`, `.envAllowed`) are **not applied** to this call (searched: no allow-list check in `LlmTagging`). | Whoever can edit the `llm` connector's URL can send prompts, metadata and the API key to a host of their choice. Restrict who may edit the Connectors tables (see the Connectors guide), and control egress at the network level. `env:`/`file:` references in that key are **refused by default** since audit D3-13, as in Connectors and the Factory: set `-Debx.connectors.secrets.dir` (one directory for `file:`) and `-Debx.connectors.secrets.envAllowed` (names or `PREFIX_*` for `env:`), the same properties as ebx-connectors; the refusal is coded `CAT-SECRET` and names the property; `/rest/v1/status` `secretReferences` reads `env` and `file` as `refused`, `allowed (listed names)` or `allowed (one directory)`, with the name of the property in `envProperty` and `fileProperty` (never the names, the directory or any value), and the start logs one INFO line `secret references on the direct language-model path: ...`. A reference to a name that is not in the list, or a file outside the directory, is refused too, with its own message and without the `CAT-SECRET` code. This path serves only when ebx-connectors offers no contract or `ebx.catalog.llm.via=direct`. |
| Approval links for data owners without EBX access | Off (`externalApprovalLinks=false`). When on: a signed link `<publicBaseUrl>/ebx-data-catalog/rest/v1/approvals/<token>` (HMAC-SHA256 with `linkSecret`, `requestId`, resume id, approver, expiry; single use because the resume id is erased when the answer is taken; the page is a GET that changes nothing, the answer a POST). The link is anonymous and a bearer secret. **Nothing that is a token is stored**: the link is recomputed from the secret and the request (so no table holds anything replayable), and since audit D-11 it is **no longer written into the `Alert` message or posted to the chat channel**: the alert only names the request. The governance profile (or an administrator) reads the link back with `GET /ebx-data-catalog/rest/v1/approvals/requests/<id>/link` (JSON `{request, url, expiresAt}`) and sends it to the owner by its own means; no per-person channel is shipped (the only delivery is the chat webhook, which ignores `recipients`). A refusal needs a comment (server side: the page, the link and the on-behalf route all answer 400 without one, and the link is not consumed). Alerts of kind `ACCESS` are hidden (access rule on `Alert`) from everybody but administrators, the system user, the governance profile and the person the alert is addressed to. | Set `publicBaseUrl` to the address recipients really use (the default is `http://localhost:8080`; the paths `/ebx-data-catalog/`, `/ebx-ui/`, `/ebx-connectors/` that the screens write into their links are the defaults of `ebx.catalog.path.catalog|ui|connectors`, section 3.1, so a proxy with a path prefix is handled, the approval link included). **Switching `externalApprovalLinks` off now refuses every link already sent** (the setting is checked at each use); the governance profile can still answer through `POST .../requests/<id>/decision`. Links sent before this version keep the same format and still work while the setting is on, the request is pending and the secret is unchanged. The startup removes the link from the text of the `ACCESS` alerts earlier versions wrote (one log line, `[data-catalog] approval links removed from N access alert(s)`); a link already posted to a chat channel stays there: change `linkSecret` to refuse it. |
| Access requests | A request gets `requester` = the signed-in user (a holder of ADMINISTER may file for another, then `requestedBy` says who; audit D-09, was the EBX administrator). The database account `dbUser` goes into the grant statement and now accepts only letters, digits, `_` and `$`. The asset name inserted by `${asset}` is not quoted on the Connectors side (audit D-04, open). | Write `grantSql`/`revokeSql` conservatively; test with a throw-away account. |
| Cross-site protection | Always on (`CsrfGuard`): a POST, PUT, PATCH or DELETE on the REST API needs `X-Requested-With`, or an `Origin`/`Referer` naming the same host and port, or (no origin) an `Authorization` header. The approval POST and an OpenLineage POST that carries none of the headers a browser adds are let through on purpose. | A script using a session cookie must send `X-Requested-With`. |
| Cross-site protection of `POST /v1/openlineage` (D2-15) | A program that posts lineage must send `Authorization` (Basic or token) or `X-Requested-With: ebx-catalog-client`. The old exception for a request with no browser header at all (the Factory's session cookie) is **closed by default** (audit D3-12) and opens only for a **time-limited tolerance** that an operator sets, `ebx.catalog.csrf.openlineageCookieOnlyUntil` (section 3.1), logged at each use and at start-up. | ebx-connectors already sends `Authorization` (its `openlineage` connector uses EBX Basic). A Factory older than 1.3.0 (cookie only) is refused with 403 `CAT-CSRF` until you upgrade it or set the property to a date; the Factory 1.3.0 sends the header. If you set the property, check the kernel log for `accepted with a session cookie only`, upgrade the Factory, then remove it. |
| Values of the source in the catalog (D2-02) | `ProfileSnapshot.minValue/maxValue/meanValue` are stored only for a column whose type is numeric or a date/time (`NUMBER`, `INT`, `DECIMAL`, `FLOAT`, `DATE`, `TIMESTAMP`…); for text, an unknown type or a column the catalog does not know, a trigger empties them on write (the smallest and largest e-mail address are real data). The column form, its history tab and the snapshot form show these three fields, and the sampled values of `ColumnSample.values` (always blanked by `ColumnSampleTrigger`; with `enabled=false` the values are discarded without being classified, audit D2-02 a, so the form shows nothing for rows written since this version; **rows written while the trigger was disabled by an earlier version keep their raw values**: no start-up pass touches `ColumnSample.values`, and retention deletes only processed samples, which these are not: delete those `ColumnSample` rows by hand if you ever ran with `enabled=false`), **only to STEWARD and above**; CONSUME sees volumes, rates and the sample summary. The MCP tools expose none of them. **Rows written by earlier versions** are emptied by a start-up pass (`StartupPasses`, log `profile snapshot(s) of text columns emptied`), bounded to `-Debx.catalog.rawValues.purgeMax` snapshots EMPTIED per start (default 50000, `0` switches it off). Since 1.4.2 (audit D3-09) it walks the columns, and for each column that cannot keep statistics empties only ITS snapshots that still hold a value, in batches of 500; the snapshots of numeric and date columns are never read, so they no longer use up the cap (before, they did, and the snapshots of text columns behind them were never reached). A backlog above the cap is finished by the following starts (an emptied row no longer matches, so no cursor is stored), and the pass always logs one line: columns examined, snapshots emptied, and whether it stopped at the cap. A start with nothing left to empty still reads the `Column` table once, in lots. `-Debx.catalog.startup.sweeps=off` skips it with the other passes. `LlmTagging` keeps the last sampled values of up to 50 000 columns in JVM memory for `ebx.catalog.llm.recentValuesMinutes` (default 60), masked unless `ebx.catalog.llm.values=raw`: treat that memory as personal data in `raw` mode. | To purge by hand what the pass has not reached yet, delete the old `ProfileSnapshot` rows of text columns (retention, section 6) or raise `purgeMax`. Give STEWARD only to people who may see the data itself. |
| Lineage views | A holder of CONSUME sees the lineage views, limited to what they may read (audit D-10, D-09). | — |
| Seeded configuration | Added at every start when missing. | `ebx.catalog.seedConfig=false` (section 3.1, with its side effects) to manage your own. |
| Audit trail | No EBX history profile on the model; decisions are `decidedBy`/`decidedAt` fields. Since audit D-20 an output port records **who launched** its last publication or simulation (`lastLaunchedBy`, `lastLaunchedAt`; `system` for the SLA task) and **who last created it or changed what it publishes** (`lastChangedBy`, `lastChangedAt`: kind, contract version, target, mappings, cap, format, access mode, status, auto-publish, maximum lag). Both are written by the module (an `OutputPortTrigger` stamps the change from the session of the save and puts back a hand edit of the stamps; the launch is stamped before it starts and refused if the stamp fails). They keep the LAST actor only. | For the full history (every previous value), turn on EBX history on the governance tables: not done by the module. The tables to turn on: `OutputPort` (what a port publishes, contract version), `ProductField` (the contract itself), `DataProduct`, `AccessRequest` (decisions and approvers), `GovernanceSettings` (who may approve, link settings), `ProcessWorkflow`, `Tag`, `GlossaryTerm`, `TagPolicyBinding`. Setting: `set_history_profile` of the data-model MCP, or the table's history in the model. |

### 4.3 Browser storage is keyed by the EBX user

The custom screens keep a few things in the browser: where a record was opened from (so that its Close button comes back to
the explorer), the search and position of the glossary, the filter handed from a source card to the asset explorer, and the
look of the explorers (cards or list, filter rail shown, folded filters open). `sessionStorage` belongs to the browser
**tab** and survives an EBX logout; `localStorage` is shared by every tab and survives closing the browser. A key without
the user would therefore hand one user's search or return address to the next one who logs in in the same tab or browser.

Rule, applied to every screen of the module (`BrowserStorage`, `user-storage.js`; the test `tools/test_user_storage.cjs`
refuses any other access to the browser's storage in the module sources):

1. The server writes the id of the signed-in user (`Session.getUserReference().getUserId()`) into the page: a `data-user`
   attribute on the pane container (glossary, product wizard) or a string literal in the script it builds (explorers,
   marketplace, record forms).
2. Every key is `<prefix>:<user>[:<extra>]`, the user URL-encoded (`ftcxFilter:alice`, `ftg:alice:/ebx-ui/ui/custom/p/action/1`).
   Opening any screen **deletes**, in both storages, the module's keys that belong to another user, and the names used
   before this rule (`ftdcOrigin`, `ftcxFilter`, `ftcxView`, `ftcxMoreOpen`, `ftcxRail`, `ftServiceReturn`, `ftg:<path>`).
3. A value passed from one page to another through storage (the filter of a source card, `ftcxFilter`) is read and deleted
   at once (`take`).

| Prefix | Storage | What it holds | Written / read by |
|---|---|---|---|
| `ftdcOrigin` | session | The explorer page a record or the wizard was opened from (`{id, url}`), for Close and Cancel | Explorer cards, "New data product", glossary terms, the wizard; record forms (`FormHtml.contextualReturn`), the wizard |
| `ftcxFilter` | session | A source or product filter handed from one explorer to the next, read once | Explorer buttons "browse"; the explorer at opening |
| `ftServiceReturn` | session | The page a service link (Re-profile, a flow's Run) was clicked on, for the service's Back button | `FormHtml.serviceReturnJs`; read by `ConnectorSyncUserService` in ebx-connectors |
| `ftg` (+ page path) | session | Glossary search, status, letter and the term to scroll back to | `glossary.js` |
| `ftcxView` | local | Cards or list in the explorers | `CatalogExplorerUserService` |
| `ftcxMoreOpen`, `ftcxRail` | local | Folded filters open, filter rail shown | `FacetedPage` (explorers and marketplace) |

The last three are visual preferences and reveal nothing; they are keyed by user all the same, so that two people sharing a
browser keep their own look. The data product wizard keeps no draft in the browser (what is typed is posted to the server
with the page); a pre-filled draft handed from another module is not implemented, and when it is, it must go through
`take`. `ftServiceReturn` is read by ebx-connectors: a Connectors build that still reads the bare name finds nothing and its
Back button goes one step back in the history; it must read `ftServiceReturn:<encodeURIComponent(user id)>`.

## 5. What runs in the background

The catalog has **three** `BackgroundWork` threads (language-model tagging, tag reviews, and retention, the last only when an age is set), single-thread daemon executors created at the first task and
stopped by `handleRepositoryShutdown` and `destroyBeforeUnregisterModule` (waiting tasks dropped, the running one
interrupted, 5 s wait each; a language-model call does not react to the interruption and ends on its own: the kernel log
then says `a background task was still running 5000 ms after the stop`). The system sessions kept in static fields are
released at the same time.

**One thread serves every language-model job of the instance:** the automatic pass, and every pass a screen or a REST route starts
(`CatalogJobs` runs its work on the `ebx-data-catalog-llm-tagging` executor). A long pass started by one steward delays the next job
of anybody, and the automatic pass; `BackgroundTask` shows what waits (`QUEUED`) and what runs.

Since lot L5 (audit D2-06) one more short-lived daemon thread, `data-catalog-startup-passes`, runs the one-time repair passes of the start
(`ebx.catalog.startup.sweeps`, section 3.1) after the installation has returned and ends with the last of them (a failing pass is logged as a WARN and the next one runs).
**Six passes in 1.4.0:** the approval links of old access alerts, the plain texts of existing alerts (`AlertTextRepair`), the lineage
placeholder columns (`ColumnPlaceholders.sweepOnce`), the term suggestions left without a column (`KeyMigration.sweepOnce`), the raw
statistics of text columns (`RawValues.purgeOnce`, bounded by `ebx.catalog.rawValues.purgeMax`), and the stored trust scores
(`TrustScoreStore.fillMissing`, up to 50 rounds of `ebx.catalog.trust.refreshLimit` assets).
It is not a `BackgroundWork` executor, so there is nothing to stop and no class loader stays held once it ends. No "already done" marker is stored in the catalog: it would need a
field in the data model; use `ebx.catalog.startup.sweeps=off` on a very large catalog once a start of this version has completed.

| Thread / hook | Started | What it does | Frequency / bound |
|---|---|---|---|
| `ebx-data-catalog-llm-tagging` | first queued column, if `TaggingSettings.llmEnabled` | Sends the columns that no pattern and no name settled, per asset after the debounce, in batches of `batchSize`; answers become `PENDING` `TagSuggestion` rows of origin `LLM`. The queue is in memory only: pending batches are lost at a restart (audit D-13). | 5 s after the last column of an asset |
| `data-catalog-retention` | start, only when an age is set by `-Debx.catalog.retention.*` (section 6) | Deletes old history by age, a bounded batch per transaction (section 6). | first pass 10 min after start, then every `intervalMinutes` (360) |
| `data-catalog-tag-reviews` | start, if tag reviews are enabled | The startup catch-up: opens the review of every asset with pending suggestions and no running review. Logs `tag reviews at startup: N asset(s) with pending suggestions, M review(s) opened`. | once, 120 s after start |
| Startup installer (the thread that boots EBX) | each start | Creates dataspace/dataset, seeds (section 2.3), `People.migrate`, the demo source if asked, creates missing flows for every active source (`CatalogFlows.ensureAll`; it also rewrites the pre-D-07 lookups of existing flows), `ProfileDates.repairOnce`, creates the alert flow, seeds native output ports (`[data-catalog] N native output port(s) seeded`) and the Collibra flows, then hands the six passes above to `data-catalog-startup-passes` (the placeholder and term-suggestion sweeps no longer run here, audit D2-06). | once, then the passes |
| Table triggers | on every write | `SourceTrigger` (flows), `ColumnTrigger` (walks downstream lineage inside the scan transaction, bounded since audit D-31: at most `Lineage.MAX_DEPTH` = 4 hops and `Lineage.MAX_IMPACTS` = 500 impacts, then the alert says the list stops there and the kernel log says it once per JVM; the drift alert of `ProfileSnapshotTrigger` walks the same way), `ColumnSampleTrigger` (classifies then blanks the sampled values), `ProfileSnapshotTrigger` (drift alerts), `AlertTrigger`, `AccessRequestTrigger` (launch the workflows), `JobTrigger` (freshness), `GlossaryTermTrigger`, `TagSuggestionTrigger`, `TermSuggestionTrigger`, `ProcessWorkflowTrigger`, `PolicyRegistryTrigger`, `TagPolicyBindingTrigger`, custom-attribute triggers. | per write |
| Scheduled tasks | only if you register them (section 2.3) | `AccessRevocationTask`, `PortSlaTask`, `TrustScoreRefreshTask`, `DQRunTask` on EBX's scheduler threads. `DQRunTask`: next paragraph. | your cron |
| Workflow steps | when a process is launched | The five beans of `module.xml` run with a system session. | per launch |
| Anonymous approval page | per request | `GET`/`POST /v1/approvals/<token>`, anonymous by design. | per request |

**The scheduled task of data quality: `com.on.ebx.catalog.ebx.scheduler.DQRunTask`.** Nothing measures a rule or watches a
volume on a schedule until this task is registered; the module declares no schedule of its own.

- **Registering it.** Administration > Task scheduler: a task of class `com.on.ebx.catalog.ebx.scheduler.DQRunTask` (the class
  is not declared in `module.xml`, like the three other tasks of section 2.3), then a schedule, **once a day**. Parameters:
  `limit` (rules per run, 500 by default, at least 1; an unreadable value is 500) and `includeOnScan` (`false` by default).
  The notes of section 2.3 on the Scheduler REST API apply (a bare JSON array as the body, no `userReference`, `start` in UTC).
- **Which session.** The task measures with the session the scheduler gives it. The checks that refuse a run to a person who
  does not see every record or every value of a table are skipped for the system user only, and a condition (XPath) rule needs
  ADMINISTER, which the system user holds. An entry that names a user measures with that user's EBX permissions and is refused
  like that user would be in the screen.
- **What one run does, in order.** (1) It lists the rules that are due: Enabled, not measured by hand or by an external tool,
  and due by their field Run (Daily: last run at least 23 hours ago; Weekly: 6 days 21 hours; Monthly: 29 days; After every
  scan: never run yet, or `includeOnScan` true; On demand: never), in table order, `limit` at most. (2) It runs them as one
  batch: the exact rules of one EBX table share one read of it, and the scores are rolled up once at the end (column, asset,
  glossary term, data products, domain, scorecards, with one `DQScoreSnapshot` row per scope and day). Each run that turns a
  rule bad or good again updates its ticket, raises the alerts and fires the automation rules as section 3.2 switches them.
  (3) When `TrustSettings.obsEnabled` is on, it observes the volume and freshness of the assets not yet observed that day
  (not deleted, not set to "Not monitored"), 1,000 at most per run: one `AssetVolumeSnapshot` row per asset and day, the
  expected range, and the alerts `VOLUME_ANOMALY` and `FRESHNESS_ANOMALY`. With the setting off, step 3 does nothing.
- **What its report says** (the execution report of the scheduler, in the language of `ebx.catalog.locale`): one line "Rule
  <id>: <message>" per rule that gave no measure (an error, a rule not measurable, a refusal), then "Data quality rules run: N."
  or "Data quality rules run: N, could not run: M.", "More are due (limit N per run): the next run continues." when the limit
  was reached, and "Assets observed: N, anomalies: M." when at least one asset was observed.
- **Sizing.** With more than `limit` rules due, the rest wait for the next run: raise `limit`, or schedule the task more than
  once a day (a rule already run that day is not due again). With more than 1,000 assets, the watch needs several runs a
  day to see each asset daily. A rule above `ebx.catalog.dq.maxRecords` is estimated or checked in part (section 3.1).
- **Not scheduled: what you see.** Rules stay "Not run yet" unless a steward runs them by hand, tickets and quality alerts never
  open by themselves, and the volume and freshness watch learns nothing. Nothing alerts on the missing schedule.

Nothing in the catalog runs on a clock of its own; everything else is a reaction to a write. Since audit D2-03 the trust score is
**stored** (`trustScoreStored`, `trustScoreAt`), recomputed by the trigger of `Column` when a field it reads changes, by the start-up
pass for the scores that are missing, and by `TrustScoreRefreshTask` for the rest: it is no longer recomputed at every read.

## 6. Tables that grow, and retention

**Retention exists (audit D-08) and is off by default** (`Retention`): nothing is deleted while
`ebx.catalog.retention.days` and `ebx.catalog.retention.activityDays` are unset or 0 and no per-table age is set; how long history is kept is the operator's
decision (set it at installation, section 2.3 step 9 and section 2.6 step 7, which also gives the growth of each table). When an age is set, one daemon task of the module (`data-catalog-retention`, started at repository startup,
stopped with it) purges, never the thread of a user or a scan. A pass goes through the tables in turn, reads what may go
(bounded per table and per pass) and deletes it a bounded batch per transaction, pausing between batches, so a backlog of
millions of rows is absorbed over several passes. JVM properties (`-D`, read at startup):

| Property | Default | Meaning |
|---|---|---|
| `ebx.catalog.retention.days` | unset (off) | General age in days of the **five tables the purge has always covered** (`ProfileSnapshot`, `Run`, `Alert`, `TermSuggestion`, `ColumnSample`) when they have no age of their own; unset or 0 keeps them. **It does not apply to the tables of data quality and activity** (next row). |
| `ebx.catalog.retention.activityDays` | unset (off) | General age in days of the **tables of data quality and of the catalog's own activity**: `DQRuleRun`, `DQScoreSnapshot`, `AssetVolumeSnapshot`, `DQIssue`, `PipelineGateCheck`, `AssetView`, `AssetAuditLog`, `AutomationRun` and the `AUTOMATION` alerts. They take this age or their own, and nothing else: an instance that had set `retention.days` before the upgrade does not start deleting its closed tickets and its quality history. Unset or 0, and no age of their own: kept for ever. |
| `ebx.catalog.retention.profileSnapshotDays` | the general age | `ProfileSnapshot`: only the snapshots **beyond the newest N of each column** and older than the age go. 0 keeps the table; a value set turns this table on alone. |
| `ebx.catalog.retention.keepProfileSnapshots` | 90 (never below 30) | N above: the newest snapshots of a column are kept whatever their age (the drift check reads 7, the sparkline and an alert's evidence 30). |
| `ebx.catalog.retention.runDays` | the general age | `Run`: finished runs only (`COMPLETE`, `FAIL`, `ABORT`, by `endedAt`), and never one a `LineageEdge` still names as its last run. |
| `ebx.catalog.retention.alertDays` | the general age | `Alert`: acknowledged ones only (by `acknowledgedAt`), never an `SLA` alert (the SLA sweep reads the latest one of a port). |
| `ebx.catalog.retention.termSuggestionDays` | the general age | `TermSuggestion`: `SUPERSEDED` ones only. |
| `ebx.catalog.retention.columnSampleDays` | the general age | `ColumnSample`: processed ones only (the values were already blanked). |
| `ebx.catalog.retention.dqRuleRunDays` | `activityDays` | `DQRuleRun`: runs beyond the newest N of each rule (N = `keepProfileSnapshots`) and older than the age. |
| `ebx.catalog.retention.dqScoreSnapshotDays` | `activityDays` | `DQScoreSnapshot`: daily scores beyond the newest N of each scope and older than the age. |
| `ebx.catalog.retention.assetVolumeSnapshotDays` | `activityDays` | `AssetVolumeSnapshot`: readings beyond the newest N of each asset and older than the age (the volume band reads them). |
| `ebx.catalog.retention.dqIssueDays` | `activityDays` | `DQIssue`: closed tickets only (`RESOLVED`, `WONT_FIX`), by `resolvedAt`, and never a ticket an `Alert` still names: delete or let the purge take the alert first. |
| `ebx.catalog.retention.pipelineGateCheckDays` | `activityDays` | `PipelineGateCheck`: by `checkedAt`. |
| `ebx.catalog.retention.assetViewDays` | `activityDays` | `AssetView`: page views, by `viewedAt`. |
| `ebx.catalog.retention.assetAuditLogDays` | `activityDays` | `AssetAuditLog`: the change log of the main asset fields (one row per created or changed asset), by `changedAt`. No screen reads it yet. |
| `ebx.catalog.retention.automationRunDays` | `activityDays` | `AutomationRun`: the automation log, one row per firing of a rule, by `firedAt`. |
| `ebx.catalog.retention.automationAlertDays` | `activityDays` | `Alert` of kind `AUTOMATION` (the notification of one firing), by `createdAt`, acknowledged or not. The other alerts follow `alertDays`. |
| `ebx.catalog.retention.intervalMinutes` | 360 | Time between two passes (the first one waits 10 minutes after the start). |
| `ebx.catalog.retention.batchSize` | 500 (at most 5,000) | Rows deleted per transaction. |
| `ebx.catalog.retention.maxRowsPerPass` | 50,000 | Rows a pass reads per table. |

Never purged, on purpose: `TagSuggestion` (pending is an open review, accepted and applied are the classification in place,
rejected is the memory that stops the same tag being proposed again), and every table not listed above. The start-up line
reads `[data-catalog] retention: …` with the ages in force, or `[data-catalog] retention is off (…)` naming both general
properties. Whether it is on is
reported by the status route (`retentionEnabled`, `backgroundWork.retention`, section 8). Besides the purge, the deletions of
the module are a user's dangling favourites, phantom lineage columns, stale pending name-based tag suggestions, a glossary
link case, and once per start the term suggestions left without a column by the natural-key change (audit D-07). The
tables:

| Table | Grows with | Note |
|---|---|---|
| `ProfileSnapshot` | one row per profiled column **per day** (key: column, profileDate) | The largest table over time; drift compares with the previous snapshot and the mean of the 7 before, read by primary key (audit D-07). Purged by retention when turned on. |
| `Column`, `Asset` | the scanned systems | — |
| `LineageEdge`, `Job`, `Run` | every OpenLineage event and every Connectors run | Runs are kept; edges are retired, not deleted. |
| `Alert` | drift, type-change, SLA and access alerts | One row per event (key kind\|subject\|occurrence, audit D-07): a drift is one alert per column and day. Acknowledged ones purged by retention when turned on. |
| `TagSuggestion`, `TermSuggestion` | each classification pass | A tag suggestion is one row per column and tag (audit D-07): a rejection is remembered on that row (`resuggestDelta`) and a re-suggestion reopens it. Superseded term suggestions purged by retention when turned on. |
| `ColumnSample` | one row per sampled column | The values are blanked after classification, the row stays. |
| `AccessRequest` | each request | — |
| `Favorite` | per user | — |
| `BackgroundTask` | each language-model job (screens, `async=true`) | Finished tasks deleted after `ebx.catalog.jobs.retentionDays` (30; 0 keeps them), at start and at most once a day. |
| `DQRuleRun` | one row per run of a rule: with `DQRunTask` daily, one per enabled daily rule and day | Purged by `dqRuleRunDays` or `activityDays`, always keeping the newest runs of each rule (the Score tab draws 60, the tab of a record 12). |
| `DQScoreSnapshot` | one row per scope (column, asset, term, product, domain, scorecard) and per day on which one of its rules ran | Purged the same way; the Data quality tab draws 90 days. |
| `AssetVolumeSnapshot` | one row per watched asset and day, once `obsEnabled` is on (a table of this instance also gets its past readings rebuilt at the first observation) | Purged the same way; the range is learned from the readings kept. |
| `DQIssue` | one ticket per rule that turns bad (with `dqAutoTickets`), reopened rather than duplicated | Closed tickets purged by `dqIssueDays` or `activityDays`. |
| `PipelineGateCheck` | at most one row per asset and `ebx.catalog.gate.recordMinutes` (15) for a pipeline that polls with an unchanged answer; one per change of verdict | Purged by `pipelineGateCheckDays` or `activityDays`. |
| `AssetView` | one row per user, asset and day, only with `ebx.catalog.usage.recordViews=true` | Purged by `assetViewDays` or `activityDays`; the usage page reads 84 days. |
| `AssetAuditLog` | one row per created or changed asset (main fields; scan-written fields excluded) | Purged by `assetAuditLogDays` or `activityDays`. |
| `AutomationRun`, `Alert` of kind `AUTOMATION` | one row per firing of an automation rule, and one alert when the rule notifies | Purged by `automationRunDays`, `automationAlertDays` or `activityDays`. |
| `MetadataPush`, `SavedSearch`, `DashboardWidget`, `LineageEdge` suggestions | what people prepare and decide | Never purged. A rejected push and a rejected suggested edge are the memory that stops the same proposal coming back. |

What to watch: row counts of `ProfileSnapshot`, `LineageEdge`, `Run`, `Alert`. The marketplace, the explorers, the home and the
product wizard no longer cut a table in silence (audit D-05 / D-06): they draw a window of `ebx.catalog.ui.windowRows` rows
(300; "Show more" widens it up to `ebx.catalog.ui.maxRows`, 1,500), say "Showing the first N of M" with the engine's count, and
offer a search of the whole table on the server. The home counts a table of more than 500 rows through the engine (record-level
access rules are not applied to those figures; a note on the page says so). Sorting a very large table by name or popularity is
done by the engine for every window: on a catalog of several hundred thousand assets measure the first opening.

## 7. Upgrading

**The procedure is in [UPGRADE.md](UPGRADE.md)**: what a start of a new build changes (the one-off steps of the installer), every primary key and when one
changed (the natural keys of audit D-07, the only change, with the tables they empty and the rescan), what to back up and how (database, snapshot, archive), rollback as the code really is, and a design
note for a migration ledger. The two subsections below are the short form.

### 7.1 What an upgrade does today

- **No schema version and no migration framework.** `DataCatalog.xsd` has no version; compatibility is handled by scattered
  `getNode(...) == null` guards and a few one-off additive upgrades in the installer (audit D-22). A new build
  recompiles the model at the next start and the installer adds missing seed rows without overwriting existing values.
- **Primary keys.** In EBX, changing a table's primary key empties that table. Current keys:
  `Domain(code)`, `Tag(code)`, `TaggingSettings(code)`, `Person(code)`, `GovernanceSettings(code)`,
  `Favorite(userLogin,targetType,targetKey)`, `AccessRight(profile)`, `BackgroundTask(id)`, `ProcessWorkflow(id)`, `GlossaryTerm(code)`, `Source(id)`, `Asset(assetKey)`,
  `Column(columnKey)`, `Job(id)`, `Run(id)`, `LineageEdge(edgeKey)`, `ProfileSnapshot(column,profileDate)`, `Alert(alertKey)`,
  `TagSuggestion(column,tag)`, `TermSuggestion(id)`, `ColumnSample(id)`, `DataProduct(code)`, `AccessRequest(id)`,
  `CustomAttributeDefinition(key)`, `Policy(id,version)`, `OutputPort(id)`, `ProductField(id)`. **The natural keys of
  audit D-07 change six of them: the first start of that build empties those tables and the foreign keys to `Asset` and
  `Column`, and every source must be rescanned** — the list and the procedure are in [UPGRADE.md](UPGRADE.md) section 3.
- With an ebx-connectors that offers its contract (wave 11), flows and language-model calls go through it, versioned;
  the catalog still reads a few Connectors structures with literal paths, named in `ConnectorsContract` (connector rows for
  the choice lists and the flows' existence checks, the value list of `Mapping/operation`, mapping rows on the screens,
  `/root/ConnectorProperty`, `/root/Publication`, and an operation table "to be kept in step" used when that value list
  cannot be read). With an older ebx-connectors the catalog falls back to writing mapping rows (audit D-18). Upgrade the
  two together and run a scan and a publication afterwards.

### 7.1b OpenLineage source identifiers (audit D2-09)

A source created for an OpenLineage namespace used to take `OL_` + the namespace's letters and digits, cut at 40 characters with
`hashCode` (two namespaces could end on the same source). **Existing sources are kept as they are** and still found by their
`lineageNamespace`; nothing is renamed or orphaned (the old long form is looked up too). A **new** source keeps the readable id when no other
namespace holds it, and otherwise (or for a namespace over 40 characters) gets the first 20 characters of the readable form, `_` and 16 hexadecimal digits of
the SHA-256 of the namespace. The report of the import says when it fell back (`source id X already belongs to namespace Y`).

### 7.2 What changes for a non-administrator (audit D-09)

Upgrading from v1.1.0 to a build with the role model **closes the catalog to every non-administrator until you give
rights** (section 4.1). Nothing in the data changes; the model only gains the table `AccessRight` (an additive change, no
key change). What a plain authenticated user, member of no catalog role, loses and gains:

| Before (v1.1.0) | After, with no row and no default role |
|---|---|
| Marketplace, home, asset / source / product explorers, glossary, favorites open to every user; the explorers read **without** the user's session, so they listed every asset, source and product whatever EBX permissions said | Not offered (services disabled). Once given CONSUME, the explorers show only what EBX lets the user read. |
| Lineage journey and lineage REST views open to every user who reads the asset (D-10) | 403 / tab replaced by a message until CONSUME. |
| MCP: seven tools listed and callable by every user who sees the dataset | `tools/list` empty, every call refused, until CONSUME. |
| `GET /v1/ports/{id}/contract` open | 403 until CONSUME. |
| `GET /v1/status` for whoever reads the dataset | ADMINISTER. |
| Tag review screen runnable on any asset by anybody with EBX access to it | STEWARD, or the asset's reviewer / the governance profile (the workflow's work item keeps working). |
| Glossary review, glossary edit request: anybody | STEWARD. |
| Product wizard: anybody with EBX create rights on `DataProduct` | OWN (and still the EBX rights). |
| Port Publish / Simulate buttons shown to everybody, the route checked write access on the port | OWN (and still write access). |
| Language-model and glossary REST passes: the asset's reviewer, the governance profile, administrators | Also STEWARD (usage draft: OWN). |
| On-behalf decision and approval link (REST): the governance profile | Also STEWARD: **give the governance profile's role STEWARD**, or its members lose the REST route (the work items are unaffected). |
| OpenLineage ingestion and the review sweep: an administrator or an account with EBX create rights on the tables | Also ADMINISTER: **map the emitters' role to ADMINISTER**, or ingestion stops with 403. |
| Data preview tab visible to all (the preview itself refused non-administrators in ebx-connectors) | Tab shown to ADMINISTER only until 1.6.0. Since 1.7.0: shown with CONSUME; a table of this instance is read with the reader's own EBX permissions, a table read at its source stays with ADMINISTER and EBX administrators (rights table above). |
| Bulk governance, policy inspection, filing an access request for someone else: EBX administrator only | ADMINISTER, STEWARD, ADMINISTER: a catalog role is enough (a gain). |
| Settings tables writable by whoever EBX permissions allowed | Also ADMINISTER. |

Since wave 7 (the table rules of section 4.1) the same rights also apply to the rows of the dataset, through the EBX
screens and Data Services:

| Before (wave 6) | After (wave 7) |
|---|---|
| A user with EBX write access to the dataset could change any table by hand, whatever their catalog right (a consumer rewrote a `Domain`) | Hidden without a catalog right; read only below the right each table asks (section 4.1). |
| The asset's reviewer and the governance profile could open the tag review without any catalog role | They need at least CONSUME to see the asset (and the governance profile, deciders of access requests and addressees of `ACCESS` alerts to see those records); without STEWARD the review screen still records their decisions. |
| A catalog scan in ebx-connectors wrote the catalog with the EBX permissions of whoever ran it | Also **catalog ADMINISTER** for that user (or the scheduler entry's user, or the webhook account). |
| `Domain`, `Tag`, `Person` writable by stewards if EBX allowed it | ADMINISTER. |
| A consumer could set any field of an access request when filing it | A request is filed `PENDING`, without decision fields; the requester can no longer modify it afterwards. |

To keep v1.1.0's reading for everybody right after the upgrade, add one row `Everyone -> CONSUME` to Access rights
(as an EBX administrator), then narrow it. Check the start-up line `[data-catalog] rights (audit D-09): ...`.

### 7.3 Before, rollback, after

1. Stop Tomcat (`install.sh` refuses while the workspace's Tomcat runs). Back up the EBX repository (the database) and
   `<workspace>/ebx-data-catalog/` whole, with its `target/classes` and its `src/main/webapp` (XSD and pages): `install.sh` replaces the
   sources, the web files and the classes with `--delete` and keeps no copy of the previous ones. With a war, keep the previous war. A catalog
   export: `tools/config/load_config.py` is for loading, the module has no data export of its own (use EBX's).
2. Roll back by restoring the previous classes and the repository backup if any table key or content changed.
   The catalog is read-mostly by other modules; stop emitters first.
3. After the start, `kernel.log` (`[data-catalog]` lines): first start `dataspace DataCatalog created`,
   `dataset DataCatalog created`, `seeded N tag(s), N domain(s), the tagging settings, ... process workflow row(s)`;
   every start `language-model tagging off (TaggingSettings DEFAULT; turn it on in Tagging settings)` or `language-model
   tagging with connector X, sampled values sent MASKED (...)`, `tag reviews at startup: ...`. Error lines:
   `installation failed`, `installation stopped: dataset DataCatalog/DataCatalog uses the data model ...`, `seed failed`,
   `catalog-config.json is missing` (`no tag seeded`). Then `GET /ebx-data-catalog/rest/v1/openlineage` (health check
   with the contract version for emitters), `GET /ebx-data-catalog/rest/v1/status` (the state of the module, see §8),
   `GET /ebx-data-catalog/rest/v1/tagging/llm` (settings and whether the connector
   is usable), a `tools/list` on `/ebx-data-catalog/rest/mcp`, and the marketplace screen. Every start also logs
   `rights (audit D-09): N row(s) in the table Access rights ...; default roles present in the directory: ...`, and warns
   when nobody but the EBX administrator can use the catalog.

### 7.4 From 1.4.5 to 1.5.0: data quality (short form)

The full section is [UPGRADE.md](UPGRADE.md) 3.14.

- **Model.** Additive only from 1.4.5: 44 tables in all (27 in 1.4.5), new fields, new enumeration values, one changed trigger binding
  (`Asset`: `AssetAuditTrigger`). Nothing is removed or renamed, no key changes. EBX applies it at the restart that loads the build.
- **Nothing starts by itself.** No scheduled task is registered, the `TrustSettings` row `DEFAULT` is created with its switches off (tickets, quality alerts and the
  watch read off), no automation rule exists, page views are not recorded, no failed-rows file is written, the new history
  tables are not purged.
- **To switch on, each on its own:** register `DQRunTask` (section 5); create the `TrustSettings` record `DEFAULT` and tick what
  you want (section 3.2); set `ebx.catalog.dq.localNamespaces` if the EBX sources of this instance are not named
  `ebx://localhost…` (section 3.1); `ebx.catalog.dq.exceptionRoot`, `ebx.catalog.push.role`, `ebx.catalog.usage.recordViews`,
  `ebx.catalog.retention.activityDays` as needed; give STEWARD to at least two people if pushes are to be approved.
- **Perspective.** `tools/perspective/perspective.py` adds the missing menu entries (the section Data quality, Trust and data
  quality settings). The search page and the dashboard have no entry in the shipped file: they are reached from the Actions
  menu of the asset table, or added by hand as perspective actions.

## 8. Diagnosing a failure

**Status route (audit D-32).** `GET /ebx-data-catalog/rest/v1/status`, for an administrator or any user EBX lets read the
catalog dataset (`403` otherwise; `404` when the dataset is not installed and the caller is not an administrator). Read only,
no secret, bounded. It answers `datasetState` (`VERIFIED`, `ABSENT`, `FOREIGN`) and `datasetPresent`; `installerCompleted`
(false after a start whose installation did not reach the dataset: see the error lines below); `backgroundWork` (`tagReviews`,
`languageModelTagging`, `retention`: `ready` = accepting, no thread yet, `working` = thread alive, `stopped` = the repository
shut down); `retentionEnabled` (an age is set by `-Debx.catalog.retention.*`); `connectors` (audit D-18: `installed`, and
per feature `available`, `off` when ebx-connectors is absent, or `{"state":"off","missing":[...]}` naming the tables and fields
the installed ebx-connectors lacks; and `contract` (wave 11): `name`, `needed` (1.0.0), `state` (`compatible`, `absent`,
`incompatible`), `offered`, `reason`, and for `languageModel` and `flows` the property's value (`via`) and the route taken
now (`route`: `contract`, `direct` or `tables`)); `pendingSuggestions.tags|terms`
(`{count, capped}`, counted up to 1,000); `lastRunEventAt` (the newest date a `Run` carries, any producer: one sorted row;
null without runs). A probe can alert on `datasetPresent=false`, `installerCompleted=false` or `backgroundWork.* = stopped`
while the server is up.

Where failures are recorded: the EBX `kernel.log` with the prefix `[data-catalog]` (since 1.4.4 the start-up lines too: until 1.4.3 they went to the
module category, `log.wbp.ebx-data-catalog.main`, which the standard `ebx.properties` sets to `FATAL`, and appeared in no file; EBX offers a module no logging category of
its own: the API has the kernel and workflow categories and the one the startup context hands the module, so the prefix
stays the way to find the module's lines; there is still no counter beyond the status route above); the `Alert` table; the `TagSuggestion`/`AccessRequest`
rows (status `FAILED`, report of the Connectors run in the request); the Connectors `SyncLog` and `ExecutionRun` for any
scan, profile, sample, grant or publication; `OutputPort`/Connectors `Publication` for a publication report;
`ebxLog/workflow.log` for the workflow beans.

| Message (REST body or log) | Meaning |
|---|---|
| `User 'X' may not use POST /openlineage: it writes the catalog with all privileges, so it needs the administrator role, or the permission to create records in tables ... (missing here ...)` | 403; grant the emitter account create rights on the named tables. |
| `[CAT-BODY-TOO-LARGE]`, `[CAT-EVENTS-TOO-MANY]`, `[CAT-FIELDS-TOO-MANY]`, `[CAT-JSON-TOO-DEEP]`, `[CAT-MCP-BATCH-TOO-LARGE]` | A call over an ingestion bound (section 3.1): 413 or 400 with the bound and the property. Split the call, or raise the property after checking the emitter. |
| `[CAT-CSRF]` / `POST /openlineage must carry an Authorization header or X-Requested-With` | 403: since 1.4.0 the cookie-only tolerance is closed unless `-Debx.catalog.csrf.openlineageCookieOnlyUntil` names a date (UPGRADE.md 3.8); the sender adds `X-Requested-With: ebx-catalog-client` (ebx-mdm-factory 1.3.0 and later does). |
| `OpenLineage source id ... is held by another namespace` | Two namespaces met on the same digest-based source id (practically impossible: 64 bits); rename one namespace at the emitter. |
| `This session is not authenticated: <route> needs an EBX user.` | Anonymous caller. |
| `... the catalog dataset DataCatalog/DataCatalog is not installed yet` | Startup installation did not finish; only an administrator's call or a restart installs it. |
| `Dataset DataCatalog not found` (scheduled task) | The task ran before the install, or the keys differ. |
| `No glossary edit workflow is configured. Publish the edit-item workflow and set ebx.catalog.glossaryEditWorkflow...` | Property empty. |
| `no approval link possible (secret, approver or e-mail missing)` | `linkSecret` empty (seed skipped), or the responsible person has no e-mail. |
| "Link not valid" on a link that was working | Approval links were switched off in the governance settings, the secret was changed, the request was answered, or the waiting step restarted. |
| `the API key of connector X is not set: enter it in the connector record` | The `llm` connector row still holds `TO_BE_SET`. |
| `... the language-model connection X answers at most 1024 tokens and this pass needs 4096. Raise maxTokens of connection X to at least 4096 ...` | Wave 12, ebx-connectors after contract 1.0.0: the connection's own `maxTokens` property (Connectors, the connection's properties) is below `ebx.catalog.llm.maxTokens`. Raise it; no model was called. |
| `... the answer of the language model was cut at N tokens, the most connection X allows ...` | Same cause, seen after the call (the listing did not give the value). |
| `no language-model connector chosen in Tagging settings, and ebx-connectors has no default one: ...` | No connector in `TaggingSettings` and none set as default in Connectors (or several usable ones): choose one on either side. |
| `Asking the language model was refused by ebx-connectors: your account needs the Connectors right RUN (role ConnectorsOperator) ...` | The person who started the pass lacks RUN in Connectors (table below §4.1). |
| `alert flow not created: connector 'X' does not exist in the Connectors dataset` | `ebx.catalog.alertConnector` names a missing connector. |
| `[CAT-SECRET] env: secret references are refused: set -Debx.connectors.secrets.envAllowed ...` (also `file:` with `-Debx.connectors.secrets.dir`) | A language-model pass on the catalog's own client (`llm.via=direct`, or no compatible contract) met an `llm` connector key written as `env:NAME` or `file:path` while the JVM property that says what such a reference may read is not set (default since 1.4.0, audit D3-13). Set the property (it is ebx-connectors' own, shared), or enter the key in the Connector form so that it is stored encrypted, or use the contract route. `/rest/v1/status` `secretReferences` shows the state. |
| `WARN  the installed version X-dirty comes from a tree with uncommitted changes` (`smoke.sh`), `version.fromModifiedTree: true` in `/rest/v1/status`, a note on the About page | Since 1.4.2 (D3-02): the installed build was made from a working tree with uncommitted changes (`install.sh` and `build.sh` allow it on a development machine, and say so). The commit named is not exactly what runs. Fine for development; for production reinstall from a tag (`EXPECT_VERSION=<version>` makes `smoke.sh` fail on the difference). |
| `CAT-BUILD-2` | The copy of `build.sh` in a workspace found no pinned jar in `src/main/webapp/WEB-INF/lib`: run `tools/install.sh` of the checkout (it delivers them). |
| `CAT-VERSION-1`, `CAT-PACKAGE-1`, `CAT-PACKAGE-2` (`package.sh`); `CAT-INSTALL-1` ... `CAT-INSTALL-8` (`install.sh`); `JS-RUN-1` ... `JS-RUN-3` (`run_js.sh`) | Build and install scripts, each message says what to do; they are listed in section 2.1 and 2.4. |

| Symptom | Where | Usual cause |
|---|---|---|
| Catalog stays empty after creating a source | Connectors dataset, `Mapping` labels `Catalog scan: <source>`; `SyncLog` | Connectors missing or the connector's `catalog` operation fails; flows are created by the trigger, but **run** only when started (no scheduled task). |
| A scan reports field errors on a dateTime | `SyncLog` | Seconds omitted by `LocalDateTime.toString()` when a scan starts in the first second of a minute (fixed in the Connectors engine). |
| Scan skips a Salesforce, Power BI or other column set | Connectors | Per-connector limits: see the Connectors guide; `max` bounds the import, not the source work. |
| An access request stays waiting | `AccessRequest`, workflow inbox | The publication is missing (error is now written on the request), no `agentAccess...` on the model, or the approver has no EBX access and links are off (the governance profile decides). |
| Access never expires | `AccessRevocationTask` | The task was never registered; it retries a request only after `retryMinutes` (1 day). |
| Output port not republished before an SLA breach | `PortSlaTask` execution report | Task not registered, or still on `dryRun=true`. |
| Tags are never suggested by the model | start-up line | `language-model tagging off`: `llmEnabled=false`, or no connector (and no ebx-connectors contract to name its default one), or no sampling has run. Otherwise the `BackgroundTask` messages and `kernel.log` say why a pass was refused (a connection whose `maxTokens` is below 4096, a missing Connectors right). |
| Proposals appear for columns you rejected | `TagSuggestion` | `resuggestDelta`: a rejected tag returns only 20 points above its strongest rejection. |
| `NoSuchMethodError` right after a deployment | `kernel.log` | Classes replaced under a running Tomcat, or Eclipse and `javac` classes mixed in `target/classes` (GUIDE §6). Stop, F5 the Eclipse project, restart. |
| "this web application instance has been stopped already" on writes to a table with a trigger | `kernel.log` | A context reload that is not a JVM restart (`reloadable` must be `false`); restart Tomcat. |
| MCP client silently drops the connection | `/ebx-data-catalog/rest/mcp` | `GET`/`DELETE` must answer 405 with `Allow: POST,OPTIONS`; the endpoint does; a front proxy may rewrite it. |
| `ebx-data-catalog` MCP tools absent | Administration > MCP servers | The catalog uses its own endpoint (custom modules cannot register a native MCP server); the native `data-access` server needs enabling separately. |
| Links in approval mails point at `localhost` | `GovernanceSettings.publicBaseUrl` | Default value. |
| Marketplace tags or trust scores wrong on a big catalog | the screen | The 2,000-row cap (section 6). |

## 9. Known limits

- **Role list of the Access rights table (D2-13), an accepted exception to "public Javadoc only".** The list of the directory's roles is
  read through `ProfileListContextBridge`, a public class that the Javadoc does not list, by reflection (`CatalogRoleEnumeration`; the same
  choice in ebx-connectors and the factory). When the class is missing or renamed (an EBX upgrade), the list offers only Everyone and the four
  default role names, and the kernel log carries once per start `CAT-ROLES-LIST`. What is accepted never depends on that call: the value is
  checked with `Profile.parse` and `DirectoryHandler.isSpecificRoleDefined` (public API). Check the class at every EBX upgrade (`docs/UPGRADE.md`).
- **Non-public EBX classes the module still depends on (inventory, audit D3-16).** One: `ProfileListContextBridge` above (reflection, falls back,
  announced in the log). There was a second until 1.4.1: `com.orchestranetworks.rest.internal.RESTRegistrationServlet`, named in `WEB-INF/web.xml` to
  mount the REST API. **Since 1.4.2** (commit `6806d04`) `web.xml` declares no servlet: `CatalogModuleRegistration.handleContextInitialized` calls
  `ModuleInitializedContext.registerRESTApplication(CatalogRestApplication.class)`, the registration the ON EBX 6.3.0 documentation prescribes (REST
  Toolkit, "Implementation") and the sibling module ebx-connectors has used since its audit C2-11. The routes are unchanged
  (`/ebx-data-catalog/rest/v1/...` and `/ebx-data-catalog/rest/mcp`).
  A 404 on `/rest/v1/status` after an install means the registration did not happen: `tools/smoke.sh` shows it.
- **A dry run of `POST /v1/openlineage?dryRun=true` writes one ERROR line with a stack to `kernel.log` per event** (`Error when executing the following action on
  home : branch "DataCatalog"`, then `DryRunRollback`). It is not a failure: the dry run runs the import for real and cancels the transaction by throwing
  `OpenLineageImporter.DryRunRollback`, and ON EBX logs every cancelled procedure at ERROR. The answer of the route is correct and nothing is kept. An alert
  on ERROR lines must ignore this one (1.4.2 does not change it; see RELEASE-NOTES). It is the only place in the module that cancels a procedure by an exception for a normal case.

**Data quality lot (after 1.4.5), read in the code on 2026-12-01:**

- **Search: what the engine answers, and what still reads every asset the reader may see.** The request on the assets carries
  every condition the engine can evaluate: stored codes (kind, classification, status, approval, quality status), the gate,
  `certified:yes` and `certified:no`, comparisons on `dq`, `rows` and `trust` (its stored field), the dates, domain, source,
  owner, steward, tag, the assets reached through `column:`, `term:`, `cde:yes` or a lineage filter, and since 2026-12-01
  **free words and phrases, `name:` and `description:`**: each run of letters and digits of the value is looked for by the
  full-text index (`osd:search(field,'*run*')`) in the names, the description and the tags, and for a free word also in the
  kind and in the domain, owner and source the asset points at. With a star on both sides the index finds the run inside a
  word and ignores case and accents, like the module's own check, which stays the final word on every asset returned. The
  assets a free word can only reach through a column name or a glossary term are read by key after the request: they come
  last in the answer.
  **What still reads every asset**, each checked in Java: a word of one character, a value with no letter or digit (`c++`), a
  word in a script other than Latin, Greek or Cyrillic, a free word when more than 2,000 assets have a matching column,
  custom attributes (`attr.*`), an equality on `dq` or `rows`, and any negated condition other than a stored code. Narrowing
  is also given up, for a wider read and never a cut result, above 200 keys in one filter, 500 matching glossary terms or a
  reference table of more than 5,000 rows. And **a query whose answer is most of the catalog costs the reading of that
  answer**: `certified:no` on a catalog with no certified asset, or a word such as "table". `-Debx.catalog.search.engineText=false` (section 3) puts the text back in the Java check.
  A lineage filter follows active edges up to 6 links from the named asset and says nothing beyond. The route answers 200
  results by default and 2,000 at most (`offset`, `limit`); the page asks for 500 and has no paging. A dashboard runs one
  search per widget at every opening: nothing is cached.
- **The Data quality tab is computed when it is shown.** EBX writes every tab of a record form when the record opens; the tab
  therefore holds an empty box, and its content (rules, last runs, failing records, tickets, watch, gate) is asked for by the page
  the first time the tab is displayed, through the AJAX component `ebx-data-catalog@DataQuality` of `module.xml`, with the session
  and the permissions of the reader. Opening an asset, a column, a domain, a term, a product or a scorecard reads nothing of the
  rules; opening the tab costs what the whole form cost before. A record that the reader may not see answers "not found".
- **Exact measure: 2,000,000 records** (`ebx.catalog.dq.maxRecords`). Above the cap a rule is estimated from the profile when
  the profile can answer, else checked on the first records and marked Partial; the order of those "first records" is the
  engine's and is not chosen by the module. A condition (XPath) rule is evaluated by the engine on the whole table whatever the
  cap.
- **`DQRunTask` runs 500 rules and observes 1,000 assets per run** (section 5). The Data quality service runs 500 rules per
  click and takes 250 selected records.
- **"After every scan" is not triggered by a scan.** No scan or profile starts a rule: such a rule runs once, then only when
  the task has `includeOnScan=true`.
- **"Run quality rules" does not test Enabled:** a steward who selects a disabled rule runs and records it; the scheduled task
  and every roll-up leave a disabled rule out.
- **An estimate reads the profile only** (`ProfileSnapshot`), although the label says "from the profile and samples"; it exists
  for mandatory, unique, range and length rules.
- **Pushes are never applied.** The catalog opens no connection to a platform: a push ends at "Approved, to apply", and the
  statuses "Applied on the platform" and "Failed on the platform", the fields "Applied at" and "Result" are never written. A
  database administrator runs the SQL. **Platforms covered:** PostgreSQL (comments; column grants for a role), Snowflake and
  Databricks (comments, tags, masking of text columns for a role); any other platform gets a script that says nothing was
  prepared. **A view, a file or any asset that is not a table gets no statement.** A classified column that is not a text
  column is listed "NOT MASKED". An asset whose qualified name contains `/` (an EBX table path, for instance) is skipped
  without a line. A script stops at 200,000 characters and says how many statements were left out. The policy script of a
  source (`GET /v1/policies/sources/{id}.sql`) covers Snowflake and Databricks. Have a prepared script reviewed on the platform before it
  is run.
- **`TrustSettings` is not seeded**, on a new catalog as on an upgraded one (section 3.2).
- **The search page and the dashboard are not in the shipped perspective** (section 7.4).
- **Volume and freshness.** The band and the lateness share one width per asset: answering "Expected" to either kind of alert
  widens both. An asset "already late when the watch first looked at it" raises no alert but reads Anomaly, which is a reason
  for its pipeline gate. No screen or action of the module sets an asset to "Not monitored": it is the value `OFF` of the
  asset's field Observability (`obsStatus`), which only a holder of ADMINISTER may write; the daily watch then skips the asset,
  while the button "Check volume and freshness" computes the status again. Deleted records are not counted in the past readings
  rebuilt for an EBX table.
- **A rejected push keeps who rejected it in "Approved by" / "Approved at"** (the same two fields serve both decisions).
- **Page views**: one row per user, asset and day, off by default; the description of the table still says "per session".
- **Texts stored for later** (alert texts, ticket titles, run messages, the automation log, gate reasons kept on a check, the
  SQL comments) are written once, in the language of `ebx.catalog.locale`; the SQL comment lines of a push and the names of
  the two example automation rules are English.

From the READMEs, `GUIDE.md` §8, and the audit of 2026-10-05:

- The audit's verdict is **not ready for production**. Treated since: D-01, D-02, D-03 (stored XSS in the radial
  lineage view), D-04 (partly: the account name is validated, the asset name is not quoted), D-10, D-12, D-13, D-14,
  D-15 (access requests only), D-28. Open: D-05 / D-06 treated (windows, server search, counts through the engine),
  D-07 (natural keys on the six ingestion tables: the upgrade empties them, UPGRADE.md section 3),
  D-08 (treated: retention, off by default, section 6), D-09 (treated: rights, Access rights table, screens read under the user's session; section 4.1),
  D-11 (treated: the link leaves the alert), D-16 (no package), D-17 (tests), D-18 (unversioned coupling to Connectors: since wave 10 named and checked in one class, `ConnectorsContract`; since wave 11 flows and language-model calls go through ebx-connectors' versioned contract when it is offered, mapping rows and the catalog's own model client remaining only as the fallback for an older ebx-connectors),
  D-19 and D-20 (treated), D-21, D-22, D-23 to D-27, D-29 to D-32 (D-32: the status route exists; EBX offers a module no logging category of its own).
- **A versioned package exists (`tools/package.sh`, audit D-16). There is no migration framework** (D-22, D3-01).
  `tools/install.sh` installs into an Eclipse/FastTrack workspace only (section 2.1); the install on any other server is described in section 2.6.
- Tests: the offline suite `tools/test_local.sh` runs the test classes in one JVM and the 7 JavaScript checks (none touches EBX). `FieldAccess` and `GlossaryLlm` have a test of their own since 1.4.2 (`FieldAccessTest`, `GlossaryLlmTest`).
  `tools/itest.sh` exercises the approval links (forged tokens), the OpenLineage import and the rights on a running instance
  (section 2.5).
- Incremental publication and deletions of a published data product are not
  implemented (full reload only).
- Table counts in the documents disagree with the model: the README says "18 flat tables"; `DataCatalog.xsd` defines 27
  (the README list omits `Policy`, `OutputPort`, `ProductField`, `ProcessWorkflow`, `TermSuggestion`, `Favorite`,
  `CustomAttributeDefinition`, `AccessRight`, `BackgroundTask`).
- Operations that block the request without progress (D-24), lineage views unusable by keyboard and not following the
  perspective theme (D-26), half-done localisation (D-23), a user guide behind the product (D-25).
- Single-node assumptions: sessions kept in static fields; queues in memory.

### Trust score stored, MCP reads bounded (audit D2-03, D2-10)

- **D2-03.** `Asset.trustScore` and `DataProduct.trustScore` no longer scan `Column` on every read: they answer the stored fields `trustScoreStored` / `trustScoreAt` (new, additive; empty until computed, which reads as an empty score). The trigger of `Column` recomputes the asset and its products when a field the score reads changes; the scheduled task `com.on.ebx.catalog.ebx.scheduler.TrustScoreRefreshTask` (Administration, Task scheduler, no `module.xml` declaration; parameters `maxAgeHours` = 24, `limit` = 2000 assets per run) stores the missing scores and recomputes those older than a day (the score compares dates with the clock, and an edit of the asset's own fields has no trigger of its own). Schedule it once right after the upgrade and then daily.
- **D2-10.** `describe_product`, `describe_asset`, `explain_term`, `get_contract` and `check_freshness` select by the foreign key or the id (in chunks of 50) instead of reading a whole table; every list that reaches a bound (200 products, ports or alerts per lookup, 2,000 columns, 200 tables) answers `truncated: true` and a `truncatedNote`.
- **D2-03 follow-up.** A startup pass ("stored trust scores", on the `StartupPasses` thread, so skipped by `-Debx.catalog.startup.sweeps=off`) scores every asset and product that has none, in rounds of `-Debx.catalog.trust.refreshLimit` assets (default 2000, also the task's default), at most 50 rounds. An edit of an asset's description, owner, domain, steward, sensitivity, status, refresh frequency or last refresh recomputes its score (same `recomputeOnWrite` guard); the scan date and row counts do not. A product's own edits are caught by the daily task.
