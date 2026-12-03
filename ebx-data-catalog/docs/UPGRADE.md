# ebx-data-catalog — upgrade, migration and rollback

For the operator who moves an existing installation to a newer build. It says what the code does today, not what a mature
product would do: there is **no schema version and no migration framework** (audit D-22). Facts below were read in the sources, in the git history of
`DataCatalog.xsd` and `tools/build_xsd.py`, and in the documentation shipped with the instance
(`ebx-manager/www/common/html/onHelp/advanced`).
Install and configuration: [OPERATIONS.md](OPERATIONS.md) (section 7 points here).

## 1. What identifies a build

Since audit D-16 a build knows its version: `build.sh` writes `com/on/ebx/catalog/version.properties` (`version`,
`commit`, `buildTime`) next to the classes, from `git describe --tags --always --dirty` (`0.0.0-<hash>` while the
repository has no tag). It is reported by `GET /ebx-data-catalog/rest/v1/status` (`version` object) and by the MCP
`serverInfo.version`; `tools/smoke.sh` prints it. A build compiled by the IDE has no stamp and reports `unknown`.
The version identifies the **code**. The **data model** has no version of its own: the dataset does not record which
build last wrote to it, so before an upgrade note the version of the running build (`/status`) in your change record.

## 2. What happens when a new build starts

1. **Model.** EBX recompiles `DataCatalog.xsd` at the start. Additive changes (a new table, a new field, a new
   enumeration value) are applied by EBX itself: the existing dataset follows the new model with no operation of yours.
   Removing or renaming a field, changing its type, or changing a primary key is **not** additive: see section 3.
2. **Installer (`CatalogInstaller.install`).** It runs at repository startup and again lazily on the first call of an
   administrator when it did not complete. Everything below is written with all privileges, under the system user, and is
   **idempotent: it runs at every start**, not once per upgrade. There is no record of "already done" except the state of
   the data itself.

| Step | What it changes in existing data | Skipped by |
|---|---|---|
| Seed of tags, glossary terms, 6 domains | Creates what is missing, never overwrites a value. Exceptions: once, while no tag carries a name hint, the tags of the packaged file get their `nameHints`, `dataTypes`, `peopleOnly`; a packaged glossary term whose `tags` is empty gets the packaged tags | `-Debx.catalog.seedConfig=false` |
| Backfill of the glossary term of product fields | Fills `ProductField.glossaryTerm` from the source column when empty | `seedConfig=false` |
| `TaggingSettings` / `GovernanceSettings` `DEFAULT` rows | Created when missing (the first one from the `-Debx.catalog.llm.*` properties; the second with a fresh link-signing secret, links off) | `seedConfig=false` |
| `ProcessWorkflows.seed` | Creates or **refreshes the shipped row** of each process (publication, notes, contract check), recomputes the contract check of every row; rows written by lot 23 without the shipped flag become the shipped rows | `seedConfig=false` |
| `People.migrate` | Creates a `Person` for every free-text owner, steward, expert without one; never updates one | — |
| `ExternalApprovals.scrubIssuedLinks` | Rewrites old `ACCESS` alerts that carried an approval link in clear (D-11). A link already posted to a chat stays there: rotate the link secret to refuse it | — |
| `ColumnPlaceholders.sweepOnce` | **Deletes** lineage placeholder columns (and the retired edges pointing at them) of tables that have been scanned | — |
| `KeyMigration.sweepOnce` (audit D-07) | **Deletes** the term suggestions whose `column` is empty: only the natural-key change of section 3.1 leaves such rows (EBX empties the foreign key, nothing ever fills it again). Logs `N term suggestion(s) deleted` | — |
| `CatalogFlows.ensureAll`, `ensureAlertFlow`, `CollibraFlows.ensure`, `OutputPorts.ensureNativePorts` | Creates the missing flows (mappings written into the **Connectors** dataset, idempotent by label) and one `NATIVE` output port per product with EBX assets. Since audit D-07 it also **rewrites in place** the rules and inputs of the catalog's own flows that still look up an integer id (`lookup(/root/Asset,./assetKey,./id)`, `lookup(/root/Column,./id,./name)`, the grant/revoke `${asset}`...), and turns `IF_EMPTY` the rules that write a primary-key field (`ProfileSnapshot` column and profileDate, `LineageEdge` edgeKey). Logs `source S: N rule(s) or input(s) of its flows now look assets and columns up by their natural key`; an administrator's own wording of a rule is left alone | — |
| `TagReviews.install` | After `-Debx.catalog.tagReview.startupDelaySeconds` (120) opens a review for every asset whose suggestions are pending | `-Debx.catalog.tagReview.openOnStartup=false` |
| `ProfileDates.repairOnce` (UX-004, wave 10) | Gives the profile snapshots stored without `profiledAt` the start of their profile day (at most 5,000 per start); the snapshot trigger then sets `lastProfiledAt` (and the latest figures) of their columns. Logs `N profile snapshot(s) had no profiling time`. | — |
| `AlertTextRepair.fillOnce` (L7c) | Fills the new `Alert.titleText` / `messageText` of the alerts that have none, from the stored title and message rendered in the instance's default locale (at most 5,000 per start). Logs `plain texts filled on N alert(s)`. **Does not touch the Connectors mapping "Catalog alert: ChatWebhook"**: an existing one must be updated by hand (OPERATIONS.md, D2-12 paragraph) | — |
| `CatalogJobs.install` (wave 10) | Uses the new table `BackgroundTask` (added by the model at this start, empty); marks `INTERRUPTED` the tasks a previous run left `QUEUED` or `RUNNING` (logs `N background task(s) were waiting or running when the server stopped`) and deletes the finished tasks older than `-Debx.catalog.jobs.retentionDays` (30) | retention `0` keeps every task |
| `Retention.install` | Starts the purge of old history only when an age is set by JVM property | off by default |

Consequences: a first start of a new build on a large catalog may take longer and may create review workflows; an
upgrade that is stopped halfway is simply finished by the next start; nothing in this list can be rolled back by
restarting the old build (section 6).

**Since audit D2-06 (1.3.0) six of these steps no longer run in the installation**: the scrub of old approval links, the fill of the
alert texts (`AlertTextRepair`), `ColumnPlaceholders.sweepOnce`, `KeyMigration.sweepOnce`, the purge of raw statistics of text columns
(`RawValues.purgeOnce`, 50,000 rows read per start at most) and the fill of the stored trust scores run once per start on the daemon
thread `data-catalog-startup-passes`, after the installation has returned; `-Debx.catalog.startup.sweeps=off` skips them. The
rest of the table still runs on the thread that boots EBX. No marker records that a pass is done.

3. **`module.xml`** (workflow beans) is read only at startup. A class change needs a Tomcat restart; an XSD change is
   also applied at the start (the development-mode reload on navigation is not a deployment procedure).
4. **Workflow models and the perspective are not part of the war.** The release zip carries the JSON files; compare them
   with what is published (`git diff <previous tag>..<this tag> -- tools/workflows tools/perspective` or `diff` of the
   two zips). A model republished under the same name needs `workflow_publication_unpublish` first, and
   instances already running keep the snapshot they started with.

**Browser storage (since wave 13).** The screens' keys in the browser changed
(`<prefix>:<user>` instead of `<prefix>`, OPERATIONS.md section 4.3). Nothing to do on the server or in the data: the first
screen opened after the upgrade deletes the old, user-less keys, so a "remembered" view (cards or list), filter rail or
glossary position is reset once, and a record opened from an explorer before the upgrade closes to the native table.
Upgrade ebx-connectors with it, otherwise its service Back button (`ftServiceReturn`) goes one step back in the history
instead of to the page the link was clicked on.

## 3. Primary keys, and changes that lose data

EBX rule (instance documentation, *Data model evolutions*): when the primary key of a table changes, the result is
**considered a new table**: the content is reset to empty in every dataset and dataspace (or to what existed when that key
was last used), and a type change of a key field is never converted. Renaming a field or changing its type is a
deletion plus a creation. The same page says that if the model is rolled back to its previous state, the previous data
is retrieved — which is the only built-in way back from a mistaken key change, and holds only while the old data has not
been cleaned.

**Current keys** (from `DataCatalog.xsd` of 1.7.0, 44 tables): `Domain`, `Tag`, `TaggingSettings`, `Person`,
`GovernanceSettings`, `TrustSettings`, `GlossaryTerm`, `DataProduct`, `DQDimension`, `DQRuleTemplate`, `DQScorecard`,
`AutomationRule`: `code`; `Source`, `Job`, `Run`, `TermSuggestion`, `ColumnSample`, `AccessRequest`, `ProcessWorkflow`,
`OutputPort`, `ProductField`, `AssetView`, `AssetAuditLog`, `DQRuleRun`, `DQRuleOccurrence`, `DQIssue`, `PipelineGateCheck`,
`MetadataPush`, `AutomationRun`, `SavedSearch`, `DashboardWidget`: `id`; `Asset`: `assetKey`; `Column`: `columnKey`;
`LineageEdge`: `edgeKey`; `ProfileSnapshot`: `column`, `profileDate`; `TagSuggestion`: `column`, `tag`; `Alert`: `alertKey`;
`CustomAttributeDefinition`: `key`; `Policy`: `id`, `version`; `Favorite`: `userLogin`, `targetType`, `targetKey`;
`AccessRight`: `profile`; `BackgroundTask` (wave 10): `id`; `DQScoreSnapshot`: `scope`, `scopeKey`, `day`;
`AssetVolumeSnapshot`: `asset`, `day`. The 17 tables after `BackgroundTask` came with 1.5.0, all new, so no key of an
existing table changed.

**History.** Checked on 2026-10-06 by parsing every revision of `DataCatalog.xsd` along the first-parent history of
this repository (22 revisions from `a63f2d4`, 2026-09-13, to `eeec641`), and by reading `git log -p` of
`tools/build_xsd.py` (every `T(...)` table line was only ever added):

- **Until audit D-07 no primary key was ever changed**, no table removed, no field removed, no field type changed. Changes
  were additive (new tables and fields); the one edit of an existing field is the owner, steward and technical-expert
  fields losing their 120-character limit in lot 17 (`9e0818a`).
- **Audit D-07 (2026-10-06) changes six primary keys** (decided: rescan, the loss is accepted): section 3.1.
  It is the first and only key change.
- Limits of that statement: the model existed before `a63f2d4` outside this repository; a parse of a
  whole-history listing that includes merged side branches shows tables and fields disappearing and coming back — those are
  artefacts of parallel branches, not evolutions. A key or field change made on an instance by hand is not in git.

### 3.1 The natural keys of audit D-07: what the first start empties

Only the primary key is indexed on EBX 6.3, and every writer of these tables already knew the business key, so the
auto-increment `/id` was replaced (and removed) on the six tables scans and lineage write:

| Table | New primary key | Built as |
|---|---|---|
| `Asset` | `assetKey` | `<source id>:<qualifiedName>`, the key the Connectors scan documents already carried |
| `Column` | `columnKey` | `<assetKey>.<name>` (a SharePoint/OneDrive scan keys its columns its own way: kept as the scan writes it) |
| `LineageEdge` | `edgeKey` | `<from>><to>`, each end the column key, or the asset key for a table-level end |
| `ProfileSnapshot` | `column`, `profileDate` | one snapshot per column and day, as the profile flow already ensured |
| `TagSuggestion` | `column`, `tag` | one row per column and tag: a re-suggestion after a rejection reopens that row |
| `Alert` | `alertKey` | `kind\|subject\|occurrence`: one alert per event (a drift: column and profile date) |

At the **first start of this build** EBX applies its rule ("considered a new table") and, in every dataset and dataspace
built on the model:

- **empties the six tables** — every asset and column (with their descriptions, business names, glossary links, owners,
  stewards, tags, sensitivity, custom attributes, governance history), every lineage edge (scanned, OpenLineage, declared,
  manual), the whole profile history, every tag suggestion and its decision (the classification memory), every alert;
- **empties the foreign keys to `Asset` and `Column` in the tables that keep their rows** ("the existing values will restart
  from empty"): `Job.asset`, `ColumnSample.column` and `.asset`, `TermSuggestion.column`, `DataProduct.assets` (**data
  products lose their member assets**), `AccessRequest.asset` (past and open requests lose their asset), `ProductField.sourceColumn`;
- leaves dangling what holds a key as plain text: `Favorite` rows of type `ASSET` (removed from a user's list the next time it
  is shown), the Connectors outbound states of the alert flow, and in other modules what stored an integer asset id (the MDM
  Factory's `LandingTable.catalogAsset`: see its own upgrade notes).

No table's primary key contains a foreign key to a re-keyed table other than `ProfileSnapshot` and `TagSuggestion`, which are
re-keyed themselves, so no further table is emptied by the rule "a primary key that references a modified key". The model
cannot be changed if a table had history: the catalog model declares none.

**Before installing:**

1. Back up (section 4); a snapshot or an archive of `DataCatalog` is the only copy of the curated metadata.
2. Note the members of each data product (`GET …/root/DataProduct?pageSize=10000`, then for each member id the asset's
   `source` and `qualifiedName`: its new key is `source:qualifiedName`), to re-attach them after the rescan.
3. Settle the access requests that are `GRANTED` with an expiry: after the start their asset is empty, and the revoke flow
   (`${asset}` resolved through the asset) cannot name the object any more. Revoke by hand, or note them.
4. Stop the emitters (OpenLineage senders, scheduled Connectors flows) until the rescan is done.

**After the first start: the rescan, in this order.**

1. In `kernel.log`: the model compiles without error; `[data-catalog] N term suggestion(s) deleted: their column was emptied by
   the natural-key change`; `source S: N rule(s) or input(s) of its flows now look assets and columns up by their natural key`
   once per source with flows (none on the next starts).
2. For every active source with a connector, run its Connectors flows (Source form, `tools/demo/run_flow.sh <kind> <max> <source>`,
   `POST /ebx-connectors/rest/v1/sync/<mapping id>` or the `connectors_sync` MCP tool), with a `max` large enough for the whole
   source (`max` cuts the import, the default of `run_flow.sh` is 500):
   1. `Catalog scan: S` — assets and columns. Its child `Catalog scan columns: S` runs with it; never run the child alone.
   2. `Catalog lineage: S` and `Catalog usage: S` (Snowflake, Databricks, Power BI, ON EBX sources): they only link the assets
      and columns the scan created, so after it.
   3. `Catalog jobs: S` (Power BI).
   4. `Catalog profile: S` — the first snapshot of every column. The drift check has no history until the following days.
   5. `Catalog sample: S` — the classification: tag suggestions, then the tag reviews open.
   6. `Catalog glossary: S` (SharePoint) at any time.
3. OpenLineage: send the run events and job declarations again (the emitters of your platforms, the Connectors declared
   lineage of each feed, the MDM Factory's lineage of each project), so that the `OPENLINEAGE` and `DECLARED` edges and the
   jobs' assets come back. An event that arrives before the scan creates the asset under the same key the scan gives it, when the
   event's namespace is the source's lineage namespace.
4. Re-attach the members of each data product (step 2 above), then publish each output port again (it writes
   `ProductField.sourceColumn` back).
5. Re-enter, or have the stewards re-enter, the curated metadata that matters (accepted loss).
6. Demo instance: `tools/demo/install_demo.sh --no-h2` replays steps 2 to 4 with the demo seeds (they use the new keys).

**What to check after the upgrade:** the six tables are empty and the other rows kept (`DataProduct`, `Job`...);
a scan writes assets and columns and a second scan of the same source creates nothing new; the profile flow writes one
snapshot per column and day and a same-day re-profile updates it (no duplicate-key error); the lineage flow and an
OpenLineage event between the same two columns meet on one edge; a drift raises one alert per column and day; a tag rejected
then suggested again at a clearly higher confidence reopens its row and the review; an asset created by hand in the EBX form
(empty key) gets `source:qualifiedName`; a record link and the Lineage tab open an asset whose qualified name holds a quote,
a slash or a space; the access grant flow names the asset.

**Before merging a change to `tools/build_xsd.py`**, regenerate the XSD and compare keys and fields with the previous
release; the check used above is a ten-line script over `git show <rev>:…/DataCatalog.xsd` (primary keys in
`osd:table/primaryKeys`; fields by table and path).

### 3.2 The role model of audit D-09: no key change, but access closes

This build adds **one table**, `AccessRight` ("Access rights", key `profile`, fields
`profile`, `right`, `comment`), at the end of the model. No other table, field, type or key changes: EBX applies it by
itself at the first start, nothing is emptied, nothing to rescan.

What does change is **who may use the module**: every screen, MCP tool and REST route now asks a catalog right
(CONSUME, STEWARD, OWN, ADMINISTER), and nobody but the EBX administrator and the system user holds one until it is
given. Right after the start, therefore, every non-administrator loses the marketplace, the explorers, the glossary,
the lineage views and the MCP tools, and an emitter account loses `POST /openlineage`. The complete list, and the gains
(bulk governance, policy inspection and on-behalf access requests no longer need the EBX administrator), is in
[OPERATIONS.md](OPERATIONS.md) section 7.2; the rights, the table and the EBX permissions to set are in section 4.1.

Plan it as part of the upgrade:

1. Before the start: decide which existing roles get which right, and which account each OpenLineage emitter uses (it
   needs ADMINISTER and its EBX create rights). The governance profile of `GovernanceSettings` needs STEWARD for the
   on-behalf REST routes.
2. Right after the start, as an EBX administrator: create the rows of Access rights (or the default roles
   `CatalogConsumer`, `CatalogSteward`, `CatalogOwner`, `CatalogAdmin` in the directory). `Everyone -> CONSUME` restores
   v1.1.0's reading for every user in one row. A row applies within 5 seconds.
3. Check the start-up line `[data-catalog] rights (audit D-09): ...` and run `tools/smoke.sh` with `EBX_AUTH` (an
   ADMINISTER account: the status route now asks it) and `EBX_AUTH_NOROLE` (an account without any right: refused
   everywhere, empty MCP tool list).

**Rollback.** The previous build does not know the table: its rows stay in the repository, unused, and come back with a
roll-forward (additive change, section 6). Rolling back reopens every entry point as v1.1.0 had them.

### 3.3 The table rules of audit D-09 (wave 7): no model change, a restart

This build changes **no table, field, type or key** of `DataCatalog.xsd`:
nothing is emptied, nothing to rescan. It changes Java only (the schema extension `CatalogSchemaExtensions` registers
the new access rules, the triggers and the review screen), so **a Tomcat restart is needed** for it to apply (EBX loads
the classes of a module once).

Behaviour changes, all described in [OPERATIONS.md](OPERATIONS.md) section 4.1 ("The rights now also apply to the
tables") and section 7.2:

1. Every table of the dataset follows the catalog right of the session: hidden without a right, read only below the
   right the table asks, through the EBX forms and Data Services too. Check that every person who works in the catalog
   holds a right, including the asset reviewers, the governance profile, the data owners who approve access requests
   and the people who receive alerts (CONSUME at least).
2. **Users who run catalog scans in ebx-connectors** (by hand, on a schedule, through a webhook account) need the catalog
   right **ADMINISTER**: the scan writes `Asset`, `Column`, `ProfileSnapshot`, `ColumnSample`, `LineageEdge`, `Job`, `Run`
   under their session. Map their role before the restart, or the first scan after it reports field errors.
3. MDM Factory: the deduced-scan Rename and the source registration of a deduced scan need ADMINISTER, Confirm / Leave
   out STEWARD, the data product publication OWN, for the person who clicks (its background jobs run as the system user).
4. A consumer files an access request `PENDING` without decision fields and cannot modify it afterwards; only a catalog
   administrator imports decided requests.

**Rollback.** The previous build has no table rules: rolling back (and restarting) reopens the tables to whatever the
EBX permissions allow. No data to restore.

### 3.4 Wave 10: one new table, a restart

This build **adds one table**, `BackgroundTask` (key `id`, every field optional or
with a default), and changes **no existing table, field, type or key**: EBX adds the empty table at the start, nothing is
emptied, nothing to rescan. Java changes too, so **a Tomcat restart is needed**. What the first start does:

1. `BackgroundTask` starts empty; from then on every language-model job is recorded there, and the tasks a stop leaves
   waiting or running read `INTERRUPTED` at the next start. Read only for everybody (own rows; ADMINISTER all rows).
2. Profile snapshots stored without `profiledAt` get the start of their profile day, and their columns their date (UX-004);
   nothing else of a snapshot changes, drift is not recomputed.
3. The Connectors data structures the catalog uses are checked (`ConnectorsContract`, log line `[data-catalog] ebx-connectors
   contract: ...`, status route `connectors`): a missing table or field turns off the features that need it, with a message
   on screen, instead of failing later. Nothing changes while the installed ebx-connectors has them all.

**Rollback.** The previous build does not know `BackgroundTask` (its rows stay in the repository and come back on a
roll-forward, as EBX documents for a model that returns to a previous state) and records nothing. The
`profiledAt` given to old snapshots stays: it is what they lacked.

### 3.5 Wave 11: the ebx-connectors contract, no model change, a restart

This build changes **no table, field, type or key**. Java changes, so **a Tomcat
restart is needed**. It is meant to run with the ebx-connectors build that offers the contract `ebx-connectors.sibling`
1.x (its `docs/CONTRACT.md`); with an older ebx-connectors it behaves as before (see the fallback below). What changes:

1. The start logs `[data-catalog] ebx-connectors contract ebx-connectors.sibling 1.0.0 offered: ...` (INFO) or
   `[data-catalog] ebx-connectors contract not usable: ...` (WARN), and again whenever that changes (ebx-connectors may
   start after the catalog). The status route reports it under `connectors.contract`.
2. **Language-model passes** (`-Debx.catalog.llm.via`, default now `auto`, was `direct`): through the contract
   (`llm.ask`), with the connector's key held by Connectors only. **A person who starts a pass (tag review, glossary
   suggestions, usage draft, semantic classification) now needs the Connectors right RUN** (role `ConnectorsOperator`, or a
   row of Connectors' Access rights table); without it the pass says so, naming the right. The automatic pass runs as the
   module and is not affected. The value `connectors` changes meaning: it was the opt-in bridge through
   `type=InJvmMcp` / `connectors_call` (removed); it now means "the contract only". To keep the pre-wave-11 behaviour, set
   `-Debx.catalog.llm.via=direct`.
3. **Flows** (`-Debx.catalog.flows.via`, new, default `auto`): the flows of the sources, the alert flow and the Collibra
   flows are declared through the contract, by the same labels, so **existing flows are found and keep their id**; one is
   written again only when the catalog has something to change in it (the same upgrades as before: schema filter, lookups,
   key policies, new rules, deactivation of an operation no longer offered). **Saving a source creates its flows only if the
   person holds the Connectors right MANAGE** (role `ConnectorsDesigner`); otherwise the Flows tab of the source names the
   right, and the module creates them at its next start. To keep the pre-wave-11 behaviour (rows written with all
   privileges), set `-Debx.catalog.flows.via=tables`.
4. Fallback: with an ebx-connectors that does not offer the contract (absent, or another major version), `auto` uses the
   older paths (the catalog calls the model with the key it decrypts, and writes mapping rows); at a start where the
   catalog starts before ebx-connectors registers its contract, the startup pass over the sources takes that path too.

**Rollback.** Nothing is stored differently: the previous build reads the same mappings. Mappings created through the
contract carry the same labels and fields as those the previous build wrote.

### 3.6 Wave 12: answer size and default connection, no model change, a restart

This build changes **no table, field, type or key**; Java and the message bundles
change, so **a Tomcat restart is needed**. It is meant for the ebx-connectors build that caps an `llm.ask` answer at the
connection's own `maxTokens` (fields `maxTokens` in `llm.connectors`, `capped` and `maxTokensApplied` in the answer); with
contract 1.0.0 (no such fields) it behaves as wave 11. What changes:

1. **A connection whose `maxTokens` is below 4096** (`ebx.catalog.llm.maxTokens`) is refused before any call of the model,
   with "raise maxTokens of connection X to at least 4096" on the screen that launched the pass and in the background
   task's message. Many connections keep Connectors' default of 1024: **raise `maxTokens` on the connection the catalog
   uses before upgrading ebx-connectors**, or every pass stops with that message. An answer cut at a lower cap gives the
   same message.
2. **No connector chosen** in `TaggingSettings` (with `llmEnabled` set): through the contract, the default connection of
   ebx-connectors is now used, by the automatic pass too; before, the pass was off. Leave `llmEnabled` off to keep it off.
3. A pass that ends with errors now leaves them in its `BackgroundTask` row's `message` (before: only on the screen).

**Rollback.** Nothing is stored differently.

### 3.7 Audit D2-03: stored trust score, a model evolution, a restart

Four fields are added (`Asset.trustScoreStored`, `Asset.trustScoreAt`, `DataProduct.trustScoreStored`, `DataProduct.trustScoreAt`): additive, no key, nothing is lost. **EBX applies the evolution when the module starts, so the new build needs a restart of the server.** Until the scores are computed they read empty: schedule `TrustScoreRefreshTask` (see OPERATIONS.md) once after the start. Rollback to the previous build leaves the fields unread in the dataset (the old function computes on read again).

### 3.8 From 1.3.0 to 1.4.0 (audit D3-02)

**What this section is.** A reading of what changed between `v1.3.0` (2026-10-24) and `v1.4.0` (`git diff v1.3.0..v1.4.0`: 47 files
at the base commit `51eedff`, the data model among them), checked against the sources and the offline suite.

**The war is now self-sufficient (audit X3-07).** Before this version the war had no `WEB-INF/lib` and the module ran on the Jackson of the
FastTrack server `lib/`; on a standard ON EBX `lib/` (which has `ebx.jar`, the database driver and `jakarta.mail` only) it started and
then died with `NoClassDefFoundError: com/fasterxml/jackson/databind/JsonNode`. The 1.4.0 war embeds `jackson-core`, `-databind`, `-annotations`, `-dataformat-yaml` 2.14.2 and `snakeyaml` 1.33 in
`WEB-INF/lib` (the same Jackson bytes the FastTrack `lib/` holds), so **nothing is added to the server's shared `lib/`**: if someone added
Jackson jars there for 1.3.0, leave them or remove them, the war no longer needs them. On a FastTrack development instance (`tools/install.sh`)
nothing changed in 1.4.0: it installed the sources and the classes, not the war, and the module kept using the server's Jackson (**since 1.4.1 it also delivers the module's own jars, section 3.9**). Install the
war together with ebx-connectors' (section 2.6 of OPERATIONS.md). The five jars and their licences are listed in `THIRD-PARTY-NOTICES.md`
(zip: `licenses/`).

**Order of work.** Back up (section 4) and keep the previous war or the previous `<workspace>/ebx-data-catalog/` folder; decide the
three defaults below; stop Tomcat; install 1.4.0 (section 5); start; read the checks below; do the manual steps that apply.
Nothing in the workflow models (`tools/workflows/`) or the perspective files changed since 1.3.0 (checked with `git diff`): do not
republish them for this move. Coming from a build older than 1.3.0, sections 3.1 to 3.7 apply first and in order.

#### Model: two optional fields, a restart

`GlossaryTerm.concept` and `Asset.concept` are new: optional text, at most 500 characters, the IRI of an ontology concept. Additive:
no key, no type and no existing field changes; nothing is emptied and nothing is rescanned. EBX applies the evolution when the module
starts, so **the new build needs a restart of the server** (the Java changed as well). The fields appear in the "Documentation"
section of the asset form and the "Definition" section of the term form.

- **The XSD must reach the server.** With `tools/install.sh` of 1.4.0 it does (the 1.3.0 script copied classes and resources only and
  left the previous XSD in place), and a war carries it. A server that gets the new classes with the old XSD does not fail (the code
  tolerates the absent field), but the concept link silently does nothing: check the form after the start.
- **The ontology link is optional.** `-Debx.catalog.ontology.dataspace` / `-Debx.catalog.ontology.dataset` (defaults `AccelOntologies` /
  `ReferenceOntologies`, class-load properties, a restart to change): when that dataset is absent, of another shape or hidden from the
  caller, the MCP tools answer exactly as in 1.3.0. `none` as the dataspace switches the link off. The ontology is read under the
  caller's session and kept per user until one of its tables changes (the 16 most recently used user-and-state entries; at most 20,000 rows per table).
- **Who may fill the fields.** `GlossaryTerm` is writable by STEWARD, so a steward fills a term's concept; `Asset.concept` is **not**
  in the asset fields a steward may change (`CatalogTableRights`), so only ADMINISTER sets it (audit D3-15: nothing on screen says so).

#### Three defaults changed: what breaks, for whom, what to set

| | 1.3.0 | 1.4.0 | What breaks, for whom | What you set |
|---|---|---|---|---|
| **Values sent to the language model** (audit D3-11, D2-02 a) | `MASKED` kept the first and last character and the first character after `@` or a space (`u***@e***.*r`); a value of two characters or fewer gave `***` | `MASKED` sends **the shape only**: the length and, per character, `a` (lower-case letter), `A` (upper-case), `9` (digit), the ASCII separators as they are, `*` for the rest, so `user42@example.fr` leaves as `aaaa99@aaaaaaa.aa` and `06 12 34 56 78` as `99 99 99 99 99`. `NONE` and `RAW` are unchanged. A `ColumnSample` whose trigger parameter `enabled` is false now has its values **blanked** (summary "values discarded: sample classification is disabled"); before they stayed in the row | Nothing stops working. The model sees less: a column whose class only its letters would tell (a first name from a last name) may no longer be proposed, or with less confidence. Whoever disabled `ColumnSampleTrigger` to keep raw samples for another use loses that from now on | Nothing, to get the safer behaviour. To get the content back on purpose, an ADMINISTER holder sets `sampleValues` to `RAW` in `TaggingSettings`, with the data protection officer's agreement. Rows written by an earlier version while the trigger was disabled **keep their raw values** (no pass touches them): delete those `ColumnSample` rows by hand |
| **CSRF tolerance of `POST /v1/openlineage`** (audit D3-12) | Open by default **until 2026-12-31** with no property: a call carrying a session cookie and none of `Authorization`, `X-Requested-With`, `Origin`, `Referer`, `Sec-Fetch-Site` was accepted | **Closed.** The same call answers 403 `{"code":"CAT-CSRF", ...}` in the caller's language | An emitter that posts lineage with a session cookie alone: **an ebx-mdm-factory older than 1.3.0** (checked: its commit that sends `X-Requested-With: ebx-catalog-client` is in its tag `v1.3.0`). ebx-connectors sends `Authorization` and is not affected; so is any program that sends one of the two headers | Upgrade the Factory to 1.3.0 or later (preferred). Until then, and only then, `-Debx.catalog.csrf.openlineageCookieOnlyUntil=yyyy-MM-dd` (inclusive, UTC; a date a few weeks ahead): every such call logs a WARN, the start logs one, and `/rest/v1/status` shows `csrfOpenLineageCookieOnly.open = true` and `until`. Remove it once the Factory is upgraded. Absent, `never` or unreadable: closed |
| **`env:` and `file:` secret references** (audit D3-13) | With neither JVM property set, an `llm` connector key written `env:NAME` or `file:path` could read **any** environment variable or **any** file the EBX process can read (one WARN per JVM) | **Refused.** The pass fails with a message starting `[CAT-SECRET] env: secret references are refused: set -Debx.connectors.secrets.envAllowed ...` (or `file:` and `-Debx.connectors.secrets.dir`) | Only the catalog's **own** language-model client: `-Debx.catalog.llm.via=direct`, or an ebx-connectors that offers no compatible contract (then the catalog reads the key itself). On the default route (`auto` with the contract) the key stays in Connectors and the catalog never resolves it: not affected. Only a connector key written as `env:` / `file:` is affected; a key stored encrypted by the Connector form is not | Prefer the contract route or enter the key in the Connector form (stored encrypted). Otherwise set `-Debx.connectors.secrets.dir=<one directory>` (a `file:` reference must then name a file inside it) and `-Debx.connectors.secrets.envAllowed=NAME,PREFIX_*` (the names `env:` may read). **These two properties are ebx-connectors' own, shared by Connectors and the Factory: setting them widens what the other modules may read too**, so set them to the narrowest list. `vault:` references are never resolved by the catalog (unchanged) |

#### Other visible changes (no action)

- **Services in one submenu.** The module's services (home, marketplace, explorers, glossary, reviews, wizard, favorites, About...) now
  sit under one Actions submenu named "Data catalog" ("Catalogue de données"). The diff adds a group to each service declaration and
  changes no service key, so a perspective that names a service should keep working.
- **Faster explorers (audit `FieldAccess`, commit `b253a36`).** The change reads a record's dataset once per table and answers the catalog's
  own tables with one permission evaluation per record instead of one per field. After the upgrade open the explorers as a CONSUME user
  and as a user with hidden fields and compare what they see with 1.3.0 (audit D3-08).
- **Install and packaging scripts** (audit D3-02, D3-04, D3-05): `install.sh`, `package.sh`, `run_js.sh`. See OPERATIONS.md 2.1 and 2.4.

#### After the start: what to read

`GET /ebx-data-catalog/rest/v1/status` (ADMINISTER):

| Entry | Expect |
|---|---|
| `version.version`, `version.commit`, `version.buildTime` | `1.4.0` and the commit of the tag. **Not** a version ending in `-dirty` or `0.0.0-...` |
| `datasetState`, `datasetPresent`, `installerCompleted` | `VERIFIED`, `true`, `true` |
| `csrfOpenLineageCookieOnly` | `{"open": false, "until": null, ...}` unless you chose the tolerance; then `open: true` and your date |
| `secretReferences` | `env` and `file` read `refused` unless you set the properties (then `allowed (listed names)`, `allowed (one directory)`) |
| `connectors.installed`, `connectors.contract.state`, `...languageModel.route`, `...flows.route` | `true`, `compatible`, `contract`, `contract` (with ebx-connectors that offers the contract) |
| `backgroundWork.*`, `retentionEnabled` | none `stopped`; `retentionEnabled` as you decided (OPERATIONS.md section 6) |
| `pendingSuggestions.tags`, `.terms` | the counts you noted before the move |

Not in the status route: the masking mode (`GET /rest/v1/tagging/llm` answers `values`: `masked`, `none` or `raw`), and the ontology link
(a `catalog_search` answer carries `concepts` when the ontology is installed and the query names one). `kernel.log`: the
`[data-catalog]` lines of OPERATIONS.md 7.3, `secret references on the direct language-model path: ...` (INFO) and, only if you opened
the tolerance, `POST /openlineage accepts a session cookie alone ... until <date>` (WARN). Then `tools/smoke.sh <base-url>` with
`EXPECT_VERSION=1.4.0`, the form of one asset and one term (field "Ontology concept"), one scan and one lineage post from each emitter.

#### Rollback from 1.4.0 to 1.3.0

What the code says should happen:

- *Code.* Stop Tomcat; put back the war of 1.3.0 or the saved `<workspace>/ebx-data-catalog/` folder (classes, XSD and pages together);
  start. **Do not use `tools/install.sh` of the 1.4.0 checkout for this**: it delivers the 1.4.0 sources and XSD. The `install.sh` of
  the tag `v1.3.0` installs both modules, wants the classes of ebx-connectors and of the catalog compiled beforehand (`/tmp/conn-classes`,
  `/tmp/catalog-classes` by default, exit 2 if missing), refuses while any Tomcat of the machine runs, and does not restore the XSD.
- *Model.* The `concept` fields leave the model; EBX documents that the data comes back if the model returns to this state (section
  6), so a roll-forward is the expected way to get the concept values back. If the XSD of 1.4.0 stays
  in place the fields stay in the model and are unread by 1.3.0, which does no harm.
- *Defaults.* Rolling back reopens what 1.4.0 closed: the old partial masking (first and last characters of a value leave EBX), the
  CSRF tolerance until 2026-12-31, and unrestricted `env:` / `file:` references. Do not stay on 1.3.0 longer than needed.
- *Data.* Samples blanked while `enabled` was false stay blank; anything the start-up passes rewrote stays rewritten (section 2).

### 3.9 From 1.4.0 to 1.4.1 (audit X3-08): the embedded jars, no model change

**What this section is.** `git diff v1.4.0..v1.4.1`: dependencies, scripts, two new classes and a few bundle-free edits. The data model, the workflow models, the perspective and every stored setting are unchanged: no restart-time evolution,
nothing to republish, nothing emptied. The class files changed (restart as always, section 5).

**Jars.** `jackson-core`, `-databind`, `-annotations`, `-dataformat-yaml` 2.14.2 become **2.18.12** and `snakeyaml` 1.33 becomes **2.3** (SHA-256 and
Maven coordinates in `tools/embedded-jars.sha256`). In the war they are in `WEB-INF/lib`: replacing the war replaces them. **With `tools/install.sh`
(FastTrack workspace) they are now delivered too**, into `<workspace>/ebx-data-catalog/src/main/webapp/WEB-INF/lib`: a missing jar is added, another
version of the same artifact (2.14.2, 1.33, an unversioned `jackson-core.jar`) is replaced, and **any other jar there is left alone and named** in the
output (`WEB-INF/lib: left alone, not known to this script: ...`). The folder does not exist in a workspace installed by 1.4.0 or earlier: it is
created. The script needs `EBX_JAR_SOURCE_DIR` (the folder holding the five jars; the FastTrack `lib/` no longer serves, it has 2.14.2) and checks their
SHA-256 before it writes anything (`CAT-INSTALL-9`). Nothing is added to or removed from the server's shared `lib/`.

**Eclipse.** `tools/install.sh` also amends the workspace's `ebx-data-catalog/.classpath`: the five jars as `lib` entries before the `/ebx-ps-fasttrack-server` project (other versions of them removed, other entries untouched, a `.classpath.bak-<date>` kept, nothing created if the file is absent). After the install, refresh the project in Eclipse (F5). If Eclipse is opened on a workspace whose `.classpath` was not amended, it recompiles `target/classes` on the server's Jackson 2.14.2 and writes "Unresolved compilation problem" classes (on `JsonReadBounds`) that Tomcat then serves: the module does not start. Remedy: stop Tomcat, run `install.sh` again, F5.

**Behaviour that differs.** Reading is bounded by Jackson itself (nesting 1000, a string 20,000,000 characters, a number 1000, a name 50,000): an
input over a bound is a 400, as the module's own bounds already were. The module changes none of them (OPERATIONS.md 3.1); the effective values are in
`GET /rest/v1/status`, block `jsonReadLimits`. A sender of OpenLineage events or MCP messages that stays under the module's own bounds (16 MiB / 1 MiB,
nesting 64) cannot meet them. The YAML data contract is byte-identical.

**Check after the start.** `GET /rest/v1/status`: `version.version` reads `1.4.1`, `jsonReadLimits.jackson.version` reads `2.18.12`; then
`tools/smoke.sh` as usual. On a FastTrack instance also look at the class loading once: the log of the first request should not show
`NoSuchMethodError` or `NoClassDefFoundError` from `com.fasterxml.jackson`. **Rollback:** put the 1.4.0 war, or reinstall 1.4.0 with its
`install.sh` (that script does NOT remove the 2.18.12 jars it did not put there: delete `WEB-INF/lib` of the workspace module by hand, or 1.4.0's classes would run on 2.18.12).

### 3.10 From 1.4.1 to 1.4.2 (audit D3-09, D3-02, D3-10, D3-08, D3-16): no model change

**What this section is.** `git diff v1.4.1..v1.4.2`: Java classes, `web.xml`, `build.sh`, `smoke.sh`, two bundle entries and documents. The data model, the workflow models, the perspective, the jars and every stored setting are unchanged: no restart-time evolution, nothing to
republish. The class files changed (restart as always, section 5).

**Behaviour that differs.**
- The start-up purge of raw statistics (`RawValues.purgeOnce`, log line `raw-value purge of the profile snapshots`) now reaches the snapshots of every text column
  and counts the rows it EMPTIES against `ebx.catalog.rawValues.purgeMax`. On a repository created by 1.3.0 or later it finds nothing and says so; on one migrated from an
  earlier version the first start may empty up to 50,000 rows and say that it stopped at the cap (the next start continues). It reads the `Column` table once per start.
- `GET /rest/v1/status` has one more field, `version.fromModifiedTree` (`true` when the version ends in `-dirty`); the About page and `tools/smoke.sh` say it too. A monitoring
  probe that compares the whole `version` object must accept the new field.
- The glossary language-model pass sends at most 200 terms per call (`ebx.catalog.llm.glossaryMaxTerms`): only a glossary above 200 terms sees a difference, and only when the
  language-model pass is on.
- A copy of `build.sh` in a workspace compiles on the jars of `WEB-INF/lib` (`CAT-BUILD-2` when they are missing); run `tools/install.sh` of 1.4.2 once so the jars are there (1.4.1 already delivered them).
- `web.xml` declares no servlet any more: the module registers its REST API itself, through the documented call of the REST Toolkit (`registerRESTApplication`, audit
  D3-16; OPERATIONS.md section 9). The routes are the same, so a client, a proxy or a probe sees no difference. Do not keep the `web.xml` of 1.4.1 with the classes
  of 1.4.2.

**Unchanged on purpose.** A dry run of the OpenLineage route still writes one ERROR line with a stack per event (OPERATIONS.md section 9).

**Check after the start.** `GET /rest/v1/status`: `version.version` reads `1.4.2` and `version.fromModifiedTree` reads `false`; then `EXPECT_VERSION=1.4.2 tools/smoke.sh`. The log has
one `[data-catalog] raw-value purge of the profile snapshots` line, and no `WARN` after it. **Rollback:** put the 1.4.1 war back (or reinstall 1.4.1): nothing was written that
1.4.1 cannot read.

### 3.11 From 1.4.2 to 1.4.3: documents only

**What this section is.** `git diff v1.4.2..v1.4.3`: `docs/OPERATIONS.md`, `docs/UPGRADE.md`, `docs/RELEASE-NOTES.md`, one entry of `docs/REFERENCE.md` (and its HTML copy) and one line of `GUIDE.md`. No class, no
`web.xml`, no data model, no workflow model, no jar, no script. The only thing an instance sees is the version it reports.

**Why it exists.** The guides packaged with 1.4.2 said something the code contradicts: that the REST API was still mounted by an `internal` servlet of ON EBX (it
has been registered through the documented call since 1.4.2). RELEASE-NOTES.md, section 1.4.3.

**What to do.** An instance on 1.4.2 gains nothing from a reinstall but the version number: replace the guides you keep. If you install it anyway, it is an
ordinary install (stop, install, start: section 5). **Check after the start.** `GET /rest/v1/status`: `version.version` reads `1.4.3`; then
`EXPECT_VERSION=1.4.3 tools/smoke.sh`. **Rollback:** reinstall 1.4.2: nothing is stored differently.

### 3.12 From 1.4.3 to 1.4.4: the start-up lines reach the log, no model change

**What changes.** One class: the start-up of the module logs through the kernel category instead of the category ON EBX hands a module, which the
standard `ebx.properties` sets to `FATAL` (`ebx.log4j.category.log.wbp= FATAL, Console`). Until 1.4.3 the lines this guide tells you to read after a
start (section 3.10: `raw-value purge of the profile snapshots`; OPERATIONS.md 7.3: `dataspace DataCatalog created`, `seeded ...`,
`language-model tagging ...`) and the WARN of a failed start-up pass were written to no file on an instance with that configuration.
RELEASE-NOTES.md, section 1.4.4.

**What to do.** An ordinary install (stop, install, start: section 5). No data model, no workflow model, no jar changes. **Check after the start.**
`GET /rest/v1/status`: `version.version` reads `1.4.4`; `grep '\[data-catalog\]' kernel.log` shows the start-up lines, the purge line among them.
**Rollback:** reinstall 1.4.3: nothing is stored differently.

### 3.13 From 1.4.4 to 1.4.5: the marketplace search follows the glossary, no model change

**What changes.** One screen: the word search of the marketplace. On a catalog whose result exceeds one page (48 cards by default) the search
runs on the server, and until 1.4.4 that search did not read the glossary: a synonym of a term found nothing, although the user guide and the
screen's own empty message said it would. It now finds an asset through the term one of its columns carries (label and synonyms) and a product
through a member asset found that way. RELEASE-NOTES.md, section 1.4.5.

**What to do.** An ordinary install (stop, install, start: section 5). No data model, no workflow model, no jar, no setting changes. **Check after
the start.** `GET /rest/v1/status`: `version.version` reads `1.4.5`. In the marketplace, type a synonym of a term that is linked to at least one
column: the assets of those columns and the products they belong to are listed. **Rollback:** reinstall 1.4.4: nothing is stored differently.

### 3.14 From 1.4.5 to 1.5.0: data quality and active metadata, additive model, one scheduled task

This section covers everything since the tag `v1.4.5` (RELEASE-NOTES.md, section 1.5.0).

**What changes in the model.** It only grows from 1.4.5: **44 tables** (27 in 1.4.5). No field of 1.4.5 is removed or renamed, no key
changes; EBX applies the change at the restart that loads the build (section 2).

| Group | Tables added |
|---|---|
| Groundwork (part 1) | `DQRuleRun`, `AssetAuditLog`, `AssetView`, `TrustSettings` |
| Data quality (part 2) | `DQDimension`, `DQRuleTemplate`, `DQRuleOccurrence`, `DQScoreSnapshot`, `DQIssue`, `DQScorecard`, `AssetVolumeSnapshot` |
| Active metadata (part 2) | `PipelineGateCheck`, `MetadataPush`, `AutomationRule`, `AutomationRun`, `SavedSearch`, `DashboardWidget` |

The tab **Data quality** of the record
forms is served by an AJAX component declared in `module.xml` (`DataQuality`): like the workflow beans, it is read at startup.

- **Fields added** on `Column`, `Asset`, `GlossaryTerm`, `DataProduct`, `Domain`, `ProfileSnapshot`, `LineageEdge`, `TrustSettings`,
  `GovernanceSettings` and `Alert` (quality scores, pipeline gate, watch, certification, onboarding approval, most frequent values
  and patterns, the review of a suggested edge, the answer to an alert), and new enumeration values (alert kinds, lineage origin).
- **Added by the third pass** (RELEASE-NOTES.md, "Third pass on the data quality lot"): two fields, `AssetVolumeSnapshot.baseline`
  ("New level confirmed") and `AutomationRule.editedBy` ("Last edited by"), and one trigger, `AutomationRuleTrigger`.
- **Trigger bindings.** The `Asset` table's trigger becomes `AssetAuditTrigger`: it runs every hook of the previous trigger and adds
  one `AssetAuditLog` row per created or changed asset (main fields; scan-written fields excluded). The new tables carry their own
  triggers (rules, templates, suggestions, tickets, pushes, automation rules).
- **Table rules.** Every new table has its decision in `CatalogTableRights` (OPERATIONS.md 4.1); `SavedSearch`, `DashboardWidget` and
  `AssetView` are filtered per user. `LineageEdge` gains one steward field (`reviewStatus`), `Asset` two (`gateMode`,
  `gateMinScore`), `Alert` one (`feedback`): a steward could not write them before.

**What the first start does.** It seeds the seven quality dimensions when absent (`seeded 7 data quality dimension(s)` in
`kernel.log`). It does **not**:

- switch anything on in `TrustSettings`: it creates the record `DEFAULT` when the table has none, with automatic tickets, quality
  alerts and the volume and freshness watch **off** (a missing value is off too);
- create automation rules (only with `-Debx.catalog.seedAutomationExamples=true`, then two rules, inactive);
- close access alerts (a one-time migration, only with `-Debx.catalog.migrate.closeDecidedAccessAlerts=true`);
- record page views, write a failed-rows file, register a scheduled task, or purge the new history tables;
- change the perspective: its menu entries are added by `tools/perspective/perspective.py`, which only adds what is missing.

**Nothing acts on its own after the upgrade.** What an administrator does to switch each function on:

| Function | To switch it on |
|---|---|
| Search page, saved searches, dashboard | Nothing: holders of CONSUME find them in the Actions menu of the asset table. Add perspective actions if you want them in the menu (the shipped perspective file has none) |
| Quality rules, by hand | Give STEWARD (OPERATIONS.md 4.1). If the EBX sources that describe this instance are not named `ebx://localhost…`, set `-Debx.catalog.dq.localNamespaces`, or their rules are estimated instead of checked in place |
| Quality rules, on a schedule | Register `com.on.ebx.catalog.ebx.scheduler.DQRunTask` in the task scheduler, daily (OPERATIONS.md 5) |
| Automatic tickets, quality alerts | Open the `TrustSettings` record `DEFAULT` (Settings › Trust and data quality settings) and tick "Open a ticket when a rule turns bad", "Raise data quality alerts" |
| Volume and freshness watch | In the same record, tick "Watch volume and freshness"; it runs with `DQRunTask`. An asset whose pipeline had already stopped is shown as late and not alerted |
| Failed-rows file | `-Debx.catalog.dq.exceptionRoot` **and** the setting "Failed rows folder" under it |
| Pipeline gate | Nothing on the server: a steward sets the gate of an asset; the pipeline needs an account with CONSUME that reads the asset |
| Automation rules | A steward writes them; `-Debx.catalog.seedAutomationExamples=true` for one start creates two inactive examples |
| Pushes to platforms | At least two holders of STEWARD (the one who prepares does not approve); `-Debx.catalog.push.role` if pushes should restrict access. The catalog applies nothing |
| Onboarding approval | Governance settings, "New assets wait for a steward" |
| Usage page: page views | `-Debx.catalog.usage.recordViews=true` |
| Retention of the new history | `-Debx.catalog.retention.activityDays`, or a per-table age (OPERATIONS.md 6). `retention.days` does not cover these tables |

**What to do.**

1. An ordinary install (section 5): stop, replace the war (or `tools/install.sh`), start.
2. Run `tools/perspective/perspective.py` if you want the menu section Data quality and the settings entry.
3. Go through the table above and switch on what you decided, nothing more.
4. Check that the `DQRunTask` entry names no user, or a user who reads the tables the rules check (OPERATIONS.md 5).

**Check after the start.** `GET /rest/v1/status`: `version.version` reads the build you installed. `kernel.log`: the line `seeded 7
data quality dimension(s)` at the first start of this version, no `example automation rule(s)` line unless you asked for them, and the
`[data-catalog] retention…` line (off, or the ages in force). Open an asset: its Data quality tab says "No data quality rule yet" and the rest of the form
is as before; the glossary shows the View mode switch and the source explorer groups the sources by category. `tools/smoke.sh`.

**Rollback.** Unregister `DQRunTask` first (its class does not exist in 1.4.5), then reinstall 1.4.5. The older war neither reads nor
writes the new tables and fields: its model does not declare them, so its screens, routes and tools behave as before the upgrade.
What was written meanwhile in the new tables (rules, scores, tickets, pushes, saved searches) is out of the view under 1.4.5;
section 6 gives what EBX documents for a model that returns to a previous state and comes back. For a clean way back, restore the
backup taken before the upgrade (section 4).

### 3.15 From 1.5.0 to 1.5.1: no change in the module

1.5.1 carries the code, data model, workflow models and settings of 1.5.0; only the release notes and this guide differ. Replacing
the war of a 1.5.0 installation changes the version shown on the About page and in `/rest/v1/status`, nothing else. Rollback: put
the 1.5.0 war back. From 1.4.5 or earlier, section 3.14 applies as written.

### 3.16 From 1.5.1 to 1.6.0: no model change

Classes, page scripts, stylesheets, icons, message bundles and guides change (RELEASE-NOTES.md, section 1.6.0); the data model,
the workflow models, the jars and the settings do not. Replace the war and restart. The new perspective name and icons reach an
installed perspective only through one start with `-Debx.catalog.perspective=replace`, which deletes it and installs it again
(entries added by hand are lost; set the property back to `true` afterwards). Rollback: put the 1.5.1 war back; a source
created from an OpenLineage file stays a source without a connection, which 1.5.1 reads as such.

### 3.17 From 1.6.0 to 1.7.0: two fields added to Column

The data model gains two optional text fields on `/root/Column`: `referencedTable` and `referencedColumn` (the table and the
column a column points to, as its source declares it; RELEASE-NOTES.md, section 1.7.0). Nothing else of the model
changes: no key, no table, no field removed or retyped. Replace the war and restart; ON EBX adds the fields to the existing
dataset at the start, the rows are kept and the two fields are empty until the next scan.

The scan flows learn the two fields by themselves: at its first start the module adds the rules `referencedTable` and
`referencedColumn` (policy ALWAYS) to the column flow of every source whose connection has a scan. They are filled by a scan made
with an ebx-connectors that writes them (1.6.0 and later: databases through JDBC, EBX, Salesforce); with an older
ebx-connectors the fields stay empty and the model diagram of a source goes on reading EBX foreign keys from the native type and
deducing the rest from column names. Run the scan of a source once after the upgrade to fill them.

Rollback: put the 1.6.0 war back. ON EBX then ignores the two fields (their values stay in the repository and come back with the
newer war); the two rules added to the column flows name fields the older model does not have, so remove them from the mappings
"Catalog scan columns: …" before scanning with the older war, or the scan rejects its column rows.

### 3.18 From 1.7.0 to 1.8.0 (or 1.8.1): two tables added

The data model gains two tables, `/root/StructureChange` and `/root/StructureChangeItem` (planned structure changes;
RELEASE-NOTES.md, section 1.8.0). Nothing else of the model changes: no key, no field removed or retyped. Replace the war
and restart; ON EBX creates the two tables in the existing dataset at the start, empty, the other rows are kept. No flow, setting or workflow model is added; the perspective `DataMarketplace` gains the
menu entry **Planned structure changes** only on a new installation or with `-Debx.catalog.perspective=replace` (an existing
perspective is left as it is: add the entry by hand, table `/root/StructureChange`).

Rollback: put the 1.7.0 war back. ON EBX then ignores the two tables; their rows stay in the repository and come back with the
newer war.

The catalog registers a promotion provider at start (MBean `com.on.ebx.promotion:type=Provider,module=ebx-data-catalog`, one
kernel line; `-Debx.catalog.promotion=false` leaves it out), used by the export and import screens of ebx-connectors from 1.7.0.
With an earlier ebx-connectors nothing calls it.

## 4. What to back up first

There is no export of its own in the module. Use what EBX offers, in this order of strength:

1. **The repository database** (official: "a global backup of the repository must be delegated to the underlying RDBMS",
   Administration Guide, *Repository backup*). It covers the `DataCatalog` dataspace and dataset, the Connectors
   dataset the catalog writes flows into, published workflow models and their running instances, the scheduled tasks and
   the perspective. It is the only backup that restores everything consistently.
2. **A snapshot of the dataspace `DataCatalog`** (Dataspaces area > the dataspace > Actions > Create a Snapshot): a
   read-only copy inside the repository, quick, comparable with the live state afterwards (Actions > Compare). It dies
   with the repository: it is a convenience, not a backup.
3. **An archive export of the dataspace** (Actions > Export; datasets, values, permissions, information). The archive
   is written under `<ebx.repository.directory>/archives` on the server, readable by an administrator only, never
   cleaned by EBX. Importing an archive **replaces** the current state of the dataspace (no change set) — see section 6.
4. **The previous build**: the war or class folder you are replacing (`tools/install.sh` runs `rsync --delete` and keeps
   nothing), and the `ebx.properties` / JVM options of the instance.
5. **Also the Connectors dataset** (the flows the catalog created) when you upgrade both modules (OPERATIONS.md section 7.1
   says to upgrade the two together).

The link-signing secret is a row of `GovernanceSettings`: restoring an older backup or archive brings the older secret
back (links signed with the secret you rotated since become valid again).

## 5. Upgrade procedure

1. Read the release notes ([RELEASE-NOTES.md](RELEASE-NOTES.md), and the one generated into the zip) and sections 2 and 3 above, section 3.8 for 1.3.0 to 1.4.0 and 3.9 for 1.4.0 to 1.4.1; check `git diff` of the XSD generator
   for keys, removed fields, type changes (section 3).
2. Note the running version (`GET /rest/v1/status`) and the state of the background work and pending suggestions there.
   Stop the emitters first (OpenLineage senders, scheduled Connectors flows) if the data matters while you work.
3. Back up (section 4: at least the database, and a snapshot of the dataspace).
4. Stop Tomcat. Replace the web application (`ebx-data-catalog-<version>.war`), or run `tools/install.sh` from a clean checkout of the
   tag into the workspace: since 1.4.0 it compiles that checkout and delivers classes, resources, the XSD, `web.xml` and the pages
   together (the 1.3.0 script copied classes only and did not deliver a changed XSD). Keep the previous war, or the previous
   `<workspace>/ebx-data-catalog/` folder, aside: nothing keeps them for you.
5. Start Tomcat. Read `kernel.log` for the `[data-catalog]` lines (OPERATIONS.md section 7.3) and for any model
   compilation error.
6. Give the rights (section 3.2 when coming from a build without the role model), then run `tools/smoke.sh <base-url>`
   (credentials from `EBX_AUTH`, an account holding ADMINISTER; add `EBX_AUTH_NOROLE` and `EXPECT_VERSION=<version>`).
7. Import and publish the workflow models that changed; re-check the two scheduled tasks and the perspective.
8. Run one scan and, if you publish products, one publication, against a non-production source.

## 6. Rollback

What exists, as the code is today:

- **Code.** Stop Tomcat, put back the previous war or class folder, start. This works for the code alone.
- **Model after the natural-key change (D-07).** Restarting the previous build brings the previous keys back; EBX documents
  that a table returns to "the previous data existing at the time this primary key was used", i.e. the six tables as they were
  before the upgrade, while everything scanned under the new keys disappears again (and comes back on a later roll-forward).
  The emptied foreign keys of section 3.1 are not restored by a rollback of the code: restore the backup.
- **Model after an additive upgrade.** The previous build recompiles the previous model. The new fields and tables are
  no longer in the model; EBX documents that data is retrieved when a model returns to a previous state, so rolling back
  and rolling forward again is the expected path.
- **Data written by the one-off steps of section 2 is not undone** by restarting the old build: deleted placeholder columns,
  scrubbed alert texts, created `Person` rows, glossary tags, refreshed process rows. If any of it matters, restore.
- **Restore.** The database backup restores the whole repository. Importing the dataspace archive restores the
  what that dataspace holds and replaces its current state; nothing outside it (workflows, scheduled tasks, other
  dataspaces); it is the right tool for "undo this upgrade of the catalog data" and the wrong one for a corrupted
  repository. A snapshot can be compared with the live state to see what changed; restoring from it is not a documented
  one-click action.
- After a restore, run the smoke test and a scan.

Do the first rollback on a copy.

## 7. Known gaps (so nobody assumes otherwise)

No version of the model; no record of which one-off steps ran; no dry run of the installer; no way to see what the
sweep will delete before it does; no export or import of catalog data in the module. The offline suite runs in continuous
integration (`.github/workflows/offline-tests.yml`). The status route reports the
build, not the model state.

## 8. Design note: a migration ledger (proposal, not implemented)

Goal: the next person who must change a primary key, rename a field or change a type does not lose data, and an
interrupted migration is detectable and resumable. Minimal on purpose; nothing here exists yet.

**The ledger.** One additive table `SchemaMigration` in the catalog dataset (adding it is itself additive). Key `id`
(`0001-<slug>`, ordered). Fields: `description`, `status` (`PENDING`, `RUNNING`, `DONE`, `FAILED`), `startedAt`,
`finishedAt`, `startedBy` (the system user plus the build version from `version.properties`), per table `rowsRead` and
`rowsWritten`, `checksum` of what was exported, `message`. The module declares in code the list of migrations it
needs (`id` plus a class); at start the installer compares the list with the ledger, runs the `PENDING` ones in
order, stops at the first `FAILED` and reports it in `/status` (`migration` object) and in `kernel.log`. A `RUNNING`
row found at start means an earlier run was interrupted: it resumes (steps are idempotent by key) and never starts a
second one at the same time (the installer is already `synchronized`). A build that finds a ledger entry it does not
know (a newer model) refuses to write, instead of guessing.

**A key change as expand / migrate / contract**, never in place:

1. *Expand* (release N): add the new table `<Table>V2` with the new key, additive, and nothing else. The old table is
   untouched and keeps serving.
2. *Migrate* (release N, ledger entry): a batch job copies old rows into the new table in key order, in batches, recording
   counts in the ledger; it is idempotent by new key, and it re-points every foreign key that targets the old table.
   The inventory of those foreign keys and of the literal paths in the code (`CatalogPaths`, the `getNode(...) == null`
   guards) is part of writing the migration. Verification: row counts equal, a sample of rows compared field by field;
   only then `DONE`.
3. *Switch* (release N+1): the code reads and writes `<Table>V2`. The old table stays, read-only (an access rule on its records),
   for one whole release.
4. *Contract* (release N+2): the old table is dropped from the model — **after** an archive export of the dataspace
   and of the table (EBX XML export) has been taken and filed with the change record.

**If an in-place change cannot be avoided** (the model is already shipped): export the table (XML, with the dataspace
archive) *before* publishing; accept that after the start the table is empty and that EBX keeps the old data under the old
definition (section 3); transform and re-import; verify counts. Re-importing runs the table triggers — here the drift,
type-change and alert triggers, one of which launches a workflow per new alert — so the migration needs a switch that
makes the triggers do nothing for the import session (it does not exist; a prerequisite).

**Prerequisites before the first real migration**: that trigger switch; the foreign-key inventory above; a copy of the
production repository to rehearse on; a status field that says "migrating" so the MCP and REST routes can answer 503
instead of half-empty data. Volume tables (`ProfileSnapshot`, `ColumnSample`, `LineageEdge`) need batches and a measured
time (volume reads are dominated by per-row lookups, not writes).

## 9. Checks at every EBX version upgrade (audit D2-13)

- The role list of the Access rights table reads `com.orchestranetworks.service.directory.ProfileListContextBridge` by reflection
  (`CatalogRoleEnumeration`, accepted exception). After the first start on the new version, open Access rights and check that the profile
  list shows the directory's roles, and search `kernel.log` for `CAT-ROLES-LIST`. If it appears, the class changed: the list shows only
  Everyone and the default role names (values already stored and typed profiles still validate through `isSpecificRoleDefined`).
