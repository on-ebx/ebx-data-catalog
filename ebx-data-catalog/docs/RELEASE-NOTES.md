# ebx-data-catalog — release notes

One section per version, newest first. For each change that a user or an operator can see: what you see, and what to do. How to move an
installation is in [UPGRADE.md](UPGRADE.md) (section 3.18 for the latest version), how to run it in [OPERATIONS.md](OPERATIONS.md). The
package built by `tools/package.sh` also carries a `RELEASE-NOTES.md` generated from the git log; this file is the one written by hand.
Earlier versions (1.0.0 to 1.3.0) are described by `git log` and by sections 3.1 to 3.7 of UPGRADE.md; 1.4.0 by 3.8, 1.4.1 by 3.9, 1.4.2 by 3.10, 1.4.3 by 3.11, 1.4.4 by 3.12, 1.4.5 by 3.13, 1.5.0 by 3.14, 1.5.1 by 3.15, 1.6.0 by 3.16, 1.7.0 by 3.17 and 1.8.0 and 1.8.1 by 3.18.

## 1.8.1 (2026-12-03)

Documentation only: the same code as 1.8.0. The notes of 1.8.0 and section 3.18 of UPGRADE.md no longer describe the checks run
before the release. Nothing to do on an installation that runs 1.8.0.

## 1.8.0 (2026-12-03)

**The data model changes: two tables added** (`/root/StructureChange`, `/root/StructureChangeItem`; UPGRADE.md section 3.18).
Nothing else of the model changes. Three new routes, one new tab on a source, one menu entry, a promotion provider
for the export and import screens of ebx-connectors 1.7.0.

### Planned structure changes (lots 1 and 2 of the framing note of 2026-12-03)

A steward designs tables and columns a source does not have yet; another steward approves; the catalog writes what the team
that owns the platform needs to build them. **The catalog never runs the DDL.**

- **Where.** Menu **Catalog › Planned structure changes**, the **Planned changes** tab of a source, and the link **Plan tables or
  columns on this source…** in its **Model** tab (stewards). A change has a title, a source and a reason; its rows are a
  **New table** row per table, then a **New column** row per column with the same schema and table. A New column on a table the
  source already has is an `ALTER TABLE`; **Change of type** and **New reference** (foreign key) work on existing columns.
  Each row carries the meaning the catalog will keep: business name, description, glossary term, sensitivity, owner.
- **Four eyes.** A change is created as a draft by its author, whatever the creation says. **Approve**, **Reject** and **Mark as
  delivered** (planned changes table, Actions) are the only ways to change its status. Another steward approves, and only a
  change without problems (a column without type, a new table without columns, a name with a line break, a column planned
  twice, a native type that is not a type name, a platform the catalog does not write). Changing the change or one of its rows
  by hand makes the editor its author and sends it back to draft; the rows of an approved or delivered change are locked.
  Deleting a change deletes its rows.
- **What is written.** The tab **DDL and files** of a change shows what blocks the approval, the names the scan of the source will
  report, and the DDL. Downloads (also from Actions › **DDL, dbt and contract**): the DDL for **Snowflake, PostgreSQL,
  Databricks or H2** (the source's platform), a dbt `schema.yml` (models, columns, `not_null`, `unique`, `relationships` when the
  column pointed to is known) and an ODCS v3 contract (status `draft`, then `proposed` once approved). A plain name is folded as
  the platform folds an unquoted name (upper case on Snowflake and H2, lower case on PostgreSQL and Databricks), so that the
  scan finds the table again; any other name is kept as typed, quoted, and the script says so. Keys, then references after all
  the tables, then comments from the description, the glossary term and the classification. Nothing is written for a change
  that has problems: the file lists them.
- **In the model.** The **Model** tab of a source draws the tables of its open changes (draft, approved, delivered) as dashed
  cards, the planned columns of existing tables in italics with a **+**, and planned references as dashed purple lines.
- **Routes.** `GET /v1/structures/{id}.sql`, `GET /v1/structures/{id}.dbt.yml`, `GET /v1/structures/{id}.odcs.yaml` (STEWARD;
  the change readable, 404 otherwise; `Cache-Control: no-store`).

The DDL of the four dialects is checked as text by the offline tests.

- **Planning from the source, prefilled.** The **Planned changes** tab of a source has **+ Plan a change on this source** (the
  creation form opens with the source set), and the tab of a change has **+ New table** and **+ New column** (change, operation
  and, when the change names one table, its schema and table set). Not offered on an approved or delivered change, nor to a
  reader who may not create. The links are filled theme buttons. After
  **Save and close**, EBX lands on the related table filtered on the prefilled values: come back by the change.

Not done (lot 3 of the note): comparing a delivered change with the next scan (found / different / missing), copying its
documentation onto the scanned rows, the drift alert. Two open changes may plan the same table: both are drawn.

### Promotion between environments: the catalog as a provider

The export and import screens of ebx-connectors (**Export for another environment**, **Import from another environment**) can move
the catalog's hand-made configuration from one environment to another, item by item: people, policies, custom attributes,
domains, tags, glossary terms, quality dimensions, rule templates, rules and scorecards, sources, data products with their
output ports and published fields, automation rules, the process workflows an administrator added, and the three settings rows.
Scanned, observed and personal data never moves. Keys are business codes everywhere (a rule is `column|name`, a port
`product|code`); references are written by key; a source depends on its Connectors connection and flows. A check writes nothing;
an import writes in one procedure with your rights. Catalog right **ADMINISTER**. Nothing of the model changes.

- **Operators:** the MBean `com.on.ebx.promotion:type=Provider,module=ebx-data-catalog` is registered at start (one kernel line);
  `-Debx.catalog.promotion=false` leaves it out. OPERATIONS.md section 3.3, user guide section 29.
- **Not moved, to set on the target:** an output port's Connectors mapping numbers, the approval page address and the link
  signing secret of the governance settings.
- **An item edited in the file after the export** is imported as edited, with a warning in the check (the same rule for every
  module).

### Lineage: the Direction list no longer cut

On the **Lineage** tab of an asset, the **Direction** list was cut in height (EBX forces a list to 28 px); it now takes its
text's height.

## 1.7.0 (2026-12-03)

**The data model changes: two optional fields added to `/root/Column`** (`referencedTable`, `referencedColumn`; UPGRADE.md section
3.17). No workflow model, no jar, no setting. Three new routes; the answer of `POST /v1/preview` changes shape.

- **Data preview, redone.** Before any row is read, the tab lists what a preview would show: the columns shown, the columns
  masked with the reason of each group (not classified yet, Confidential, Restricted, personal data, sensitive tag, tag
  waiting for review, protected table, not a simple value) and what to do about it, and how many columns EBX hides from the
  reader. **Show the first rows** then draws a table (masked columns folded away, numbers aligned, empty values said) or one
  record at a time; **Hide values (screen sharing)** changes the display only. The two paragraphs of rules became one sentence
  and a folded list. When no column can be shown, or the source has no connection, the button is off and the tab says why.
- **Data preview, protection.** The rule is now one tested class (`PreviewRules`) used for the plan and for the rows. New for a
  table of this repository: a tag of the personal-data family, a tag of sensitivity Confidential or Restricted, a tag the
  reader cannot read, and a protected tag **waiting for review** mask the column (only the column's own sensitivity counted
  before); the dataspace, the dataset and the table node are checked before the read (only records and fields were); a file,
  a picture or a group of fields is never printed; a value is its XML Schema text (a foreign key as its raw key, never the
  label of the record it points to), control characters removed; a column deleted at the source is left out. The answer is
  marked `no-store` and `nosniff`, the page's calls carry `X-Requested-With`, and each read writes one kernel log line (who,
  which asset, how many rows and columns; never a value). **What changes for readers:** the tab is open to every reader of the
  catalog (right CONSUME, as the route already was) for a table of this repository, read with their own EBX permissions; rows
  read at a source through its connection stay reserved to holders of ADMINISTER who are EBX administrators (the rule of
  ebx-connectors). **What to do:** nothing; a program that called `POST /v1/preview` reads `columns` and array rows now.
- **Governance policies tab** (was "Policies (catalog only)") on the asset, column and tag forms: it says in one sentence what
  it is (the written rules a record falls under through its tags), lists each policy with its state in words (in force, not
  active, expired, not in force yet, version not in the register...), who answers for it, since when and its reference (a
  link when it is a web address), names overlapping policies instead of printing JSON, and when nothing is listed says why
  (empty register, no tag, tags without link) and where policies are recorded. Same data, same right (STEWARD).
- **Model of a source.** New tab **Model** on the source form: a read-only diagram of the tables of the source as the last
  scan found them, one card per table (columns, types, primary key, linked columns), grouped by schema, with the relations
  between them. Declared relations (foreign keys of an EBX repository, Salesforce reference fields) and relations deduced from
  column names are drawn differently, and the deduced ones can be switched off. Pan, zoom, fit, tidy up, full screen, a small
  map, search, a panel with what the catalog knows of the selected table or column; a large source is drawn schema by schema
  (80 tables at most at a time). Route `GET /v1/sources/{id}/model` (CONSUME), catalog metadata only, limited to what the
  caller reads.
- **Relations read at the source.** A scan now keeps the relation each source declares on a column, in two new fields of
  `Column`: **Points to (table)** and **Points to (column)**. With ebx-connectors 1.6.0: the foreign keys of a
  database read through JDBC (H2, PostgreSQL, Oracle, SQL Server, MySQL...; another schema, a table that points to itself, a
  key of several columns), the foreign keys of an EBX model, the reference fields of Salesforce. A relation removed at the source
  is removed at the next scan. The diagram draws them as declared; the asset's **Columns** tab writes `FK → table.column` under
  the type; the column form shows both fields. Relations are still **deduced from column names** where the source declares
  nothing or its scan does not read it yet: a database without constraints, Snowflake, Databricks, BigQuery, Hive, files, topics.
  **What to do:** run the scan of each source once after the upgrade.
- Classes added: `core/PreviewRules`, `core/ModelRelations`, `ebx/DataPreview`, `ebx/SourceModel`, `ebx/ui/SourceModelPane`;
  rewritten: `DataPreviewPane`, `PolicyAssociationsPane`; changed: `CatalogResource`, `CatalogRights`, `CatalogForm`,
  `CatalogFlows`, `CatalogPaths`, `AssetPanes`; the model (`tools/build_xsd.py`, `DataCatalog.xsd`); scripts
  `preview.js`, `source-model.js`; stylesheets `preview.css`, `source-model.css`, `policies.css`; both bundles, both guides.
  Tests `PreviewRulesTest`, `ModelRelationsTest`, `PolicyAssociationsPaneTest`, `tools/test_preview_modes.cjs`,
  `tools/test_source_model.cjs` (eight JavaScript checks).
- **Not done.** A table read at its source still goes through ebx-connectors, whose rule differs on one point (a protected tag
  waiting for review does not mask there) and which answers the same "unavailable" whatever the cause; the positions of a
  diagram are not kept; the constraints a warehouse declares (Snowflake, Databricks, BigQuery) are not read yet; a relation
  towards a table of another source is not drawn.

## 1.6.0 (2026-12-02)

Module classes, static files and guides only: no data model, no workflow model, no jar, no setting. Replace the war and
restart ON EBX (UPGRADE.md section 3.16).

- **New source › Filled from an OpenLineage file.** A third choice in the source wizard, besides a connection and "without
  connection": the page reads a file of OpenLineage events in the browser (JSON array, `{"events": [...]}` or NDJSON, 200 MB at
  most), shows what it holds and proposes the namespace, name, identifier and platform; the namespace becomes required. The file
  waits in the browser (`ftdcStore(user).file`, IndexedDB, keyed by the EBX user, kept a day at most) and the page after the
  creation posts it to `POST /rest/v1/openlineage` in batches of 500 events, with the user's rights, then sums up the answer.
  Nothing new on the server for the file itself: same route, same limits, same rights as a pipeline's events.
- **OpenLineage import: a table's description and owner.** The `documentation` facet of a dataset now gives the asset its
  description, and the first `ownership` owner that names a person of the catalog (by code, then by e-mail, a `user:` prefix
  dropped) its owner, only when the asset has none (the lineage placeholder text counts as none). Report counters
  `assetsDocumented` and `ownersSet`. Column descriptions of the `schema` facet are still not read.
- Classes changed: `OpenLineageImporter`, `SourceWizard`, `SourceWizardPage`, `SourceWizardUserService`; `source-wizard.js`,
  `source-wizard.css`, `user-storage.js`, both message bundles, both user guides; tests `SourceWizardTest`, `SourceWizardPageTest`,
  `tools/test_user_storage.cjs`. No data model, no workflow, no jar, no setting. **What to do:** nothing.
- **Source wizard, review texts.** For a source filled from a file, the review says that no flow is created and that the next page
  imports the file, and counts the tables of the chosen namespace only; the schemas to inventory are no longer asked for a file.
  For a source known from lineage only, it says that its tables come from lineage events. Going back to the file card after a
  connection card brings back the name, identifier and platform read from the file. **What to do:** nothing.
- **The perspective is named Data Catalog** ("Data Catalogue" in French), each language written by the installer; the marketplace
  page keeps its menu label "Data marketplace", and the perspective key stays `DataMarketplace`. A perspective that exists is left
  as it is. **What to do:** nothing, or start once with `-Debx.catalog.perspective=replace` to take the new name and icons (that
  start deletes the perspective and installs it again: menu entries added by hand are lost; set the property back afterwards).
- **A colour icon for every menu entry** of the packaged perspective: 21 new 16 x 16 icons in the module's palette, so entries that
  shared one icon now have their own. **What to do:** as above.
- **Glossary page, Card / Table switch.** A click on Table kept the cards on screen and opened the table below them, out of sight;
  one view is now shown at a time. **What to do:** nothing (the stylesheet version changes, browsers fetch it again).
- **Record forms no longer run past the page.** In the two-column grid of the catalog's record forms, a panel of native EBX fields
  needs about 640 px and a half column inside a perspective has 500-550 px: the editors ran over the next panel with a sideways
  scroll bar (data quality rule form). Below 1,340 px such a panel now takes the whole width; text panels keep their half column.
  **What to do:** nothing.
- **Glossary review, filter bar.** Three filters and a button shared a bar made for three cells, and the third filter ran past
  the page at 1,440 px; each filter now has its own column. **What to do:** nothing.

## 1.5.1 (2026-12-02)

The code, the data model, the workflow models and the settings of 1.5.0, unchanged: only these notes and UPGRADE.md section 3.15
differ. 1.5.1 is the number under which the 1.5.0 content is published in the public repository `on-ebx/ebx-data-catalog`, where
the tag `v1.5.0` points at an earlier commit (the 1.4.5 content) and cannot be moved. **What to do:** on an installation that runs
1.5.0, nothing (replacing the war changes only the version shown). From 1.4.5 or earlier, follow UPGRADE.md section 3.14, as for 1.5.0.

## 1.5.0 (2026-12-01)

Base: `v1.4.5` (`main` 760c1f4). Classes added: `SourceWizard`, `SourceWizardServiceDeclaration`, `SourceWizardUserService`, `SourceWizardPage`;
script `source-wizard.js`, stylesheet `source-wizard.css`, icon `navigation/source-new.svg`; test classes `SourceWizardTest`,
`SourceWizardPageTest`. Changed: `CatalogExplorerUserService`, `ProductWizardUserService`, `CatalogSchemaExtensions`, `CatalogRights`, `explorer.css`, both message
bundles, `tools/perspective/DataMarketplace.json`, these guides. No data model, no workflow model, no jar, no `web.xml`, no setting.

- **The DataMarketplace perspective is created by the module when it is missing.** Before, deleting the perspective
  did not bring it back at the next start, since only `tools/perspective/perspective.py` could build it. `PerspectiveInstaller` now
  creates it at start-up, when no perspective of key `DataMarketplace` exists, from the definition packaged with the module
  (`com/on/ebx/catalog/ebx/perspective/DataMarketplace.json`, the same file as `tools/perspective/DataMarketplace.json`, checked by
  `PerspectiveDefinitionTest`): menu, ON EBX theme colours, Atlas icon (now served by the module, `catalog/atlas/data-marketplace.svg`),
  type `Simplified`, **Data marketplace** opened first. A perspective that exists is never read nor written. **Home** and **My
  favorites** now open the Marketplace section: at the root of a menu, next to sections, ON EBX 6.3.0-gp does not draw an action.
  Kernel log: `perspective DataMarketplace installed (N menu items, M theme settings)` or `already there, left as it is`. Not set:
  the profiles allowed to see the perspective (Administration > the perspective). **What to do:** nothing; to get the packaged
  perspective back, delete it and restart; `-Debx.catalog.perspective=false` installs none, `=replace` replaces it at that start
  (set it back afterwards).
- **A source is created by a guided page.** Before, adding a source meant leaving the perspective for the native table and
  typing the identifier of a Connectors connection in a free-text field. **Catalog › New source** and **+ New source** in the source
  explorer now open a four-step page (user guide section 11): the connection is chosen among cards of the Connectors module's connections
  (type, name, host, already used or inactive; the ones the catalog can scan first), name, identifier and platform are proposed from it,
  the scope field says schemas, workspaces or dataspaces depending on the platform, the review lists the flows the catalog will most likely
  create, and the page after the creation lists the flows really created with **Run the first scan**. The source is written with the user's
  rights and its flows are created by the source trigger, as for a source typed in the table. The page needs the catalog right ADMINISTER
  and the EBX permission to create a source. **What to do:** add the menu entry to an installed perspective
  (`tools/perspective/perspective.py` adds missing items; the button of the explorer needs nothing).
- **The data product wizard shows its steps again.** Since 1.3.0 (commit `73966ad`, 2026-10-13) the page script that rewrites its links
  into the perspective called the browser-storage helper before the page had loaded it: the browser stopped on `ftdcStore is not defined`
  and **New data product** opened on an empty page with EBX's raw buttons at the bottom. The helper is now loaded first, in the new source wizard too. **What to do:** nothing.
- **Table view stays in the perspective.** The **Table view** link of the three explorers opened the native table in the Advanced perspective
  since 2026-09-13. It is now rewritten into the perspective like the record links.

### Search: text and trust answered by the engine (2026-12-01)

Before, a free word read and tested in Java every asset the reader may see, whatever it found. Changed: `CatalogSearch`; tests `SearchEngineTextTest` (new),
`SearchEngineFilterTest`; these guides. No data model, no jar, no screen change. One new JVM option.

- **Free words, phrases, `name:` and `description:` are looked for by the EBX full-text index.** Each run of letters and digits of
  what you typed is given to `osd:search(field,'*run*')` on the names, the description and the tags of the asset, and for a free
  word also on its kind and on the domain, owner and source it points at. On ON EBX 6.3.0, with a star on both sides the
  index finds the run inside a word ("voice" finds INVOICE, "revenue" finds MONTHLY_REVENUE) and ignores case and accents on both
  sides ("qualite" finds "Qualité", "qualité" finds it too). Without the stars it only finds whole words, and it does not cut a
  name at an underscore or a dot: that form is not used. The module's own check still decides on each asset the index returns, so
  the index can only narrow. **What you see:** the same results, faster; the assets found only through a column name or a glossary
  term now come after the others. **What to do:** nothing. `-Debx.catalog.search.engineText=false` puts the text back in the Java
  check (OPERATIONS.md section 3).
- **`trust` is compared on its stored field** (the score the reader sees is that field), and **`certified:no`** is given to the
  engine as "the flag is off, or an end date exists".
- **Not changed, and why.** A query whose answer is most of the catalog costs the reading of that answer: counting without reading would need the engine's filter to be exact, and here it is only a superset that the module
  checks. Left to the Java check of every asset: a word of one character, a value with no letter or digit, a script other than
  Latin, Greek or Cyrillic, a free word when more than 2,000 assets have a matching column, `attr.*`, negated words. A dashboard
  still runs one search per widget at each opening (each is faster; nothing is cached).

### Model cleanup and quality on demand (2026-12-01)

Classes added: `DataQualityAjax`,
test `DataQualityOnDemandTest`. Removed: `DQRuleSuggestionTrigger` and its test. Changed: `tools/build_xsd.py` and the generated
`DataCatalog.xsd`, `CatalogPaths`, `CatalogTableRights`, `DQAutomation`, `CatalogForm`, `DataQualityPane`, `UsageAnalyticsUserService`,
`module.xml`, both message bundles, these guides. No jar, no `web.xml`, no setting.

- **Nine tables leave the model: 44 tables instead of 53** (27 in 1.4.5). `TrustScore`, `DQRuleSuggestion`, `ReverseTagSyncAudit`,
  `AssetQuestion`, `AssetComment`, `AssetRating`, `AIModel`, `AIModelVersion` and `BusinessProcess` came with the groundwork of part 1
  for functions that were then taken out of the lot: no screen wrote them, no engine read them, and they showed in the dataset. With
  them go `DQRuleRun.ruleSuggestion`, `DQRuleTemplate.fromSuggestion`, `GlossaryTerm.processes`, the trigger that turned an accepted
  suggestion into a rule, and the tile "Questions, comments and ratings" of the usage dashboard (it could only read zero). The trust
  score of an asset and of a product is unchanged: it is the stored field of `Asset` and `DataProduct`, not the table `TrustScore`.
  **What to do:** nothing from 1.4.5 (the tables never existed there).
- **The Data quality tab is computed when you open it.** EBX writes every tab of a record form when the record opens, so each
  opening of an asset, a column, a domain, a glossary term, a product or a scorecard paid for the rules, their last runs, the
  failing records, the tickets, the watch and the gate, whether the tab was looked at or not. The tab now holds an empty box; the
  page asks for its content the first time the tab is displayed, through an AJAX component of the module (`DataQuality`, declared in
  `module.xml`), with the reader's session and permissions, and rewrites its links into the perspective. A failed request shows a
  line and **Try again**. **What to do:** nothing; `module.xml`
  is read at startup, like the workflow beans.

### Third pass on the data quality lot (2026-12-01)

Model: two fields added (`AssetVolumeSnapshot.baseline`, `AutomationRule.editedBy`), one trigger
(`AutomationRuleTrigger`); nothing removed. No jar, no `web.xml`.

**Pushes, volume watch and scores**

- **Nobody could approve or reject a push.** The push trigger (written in the second review) asked the trigger context's
  `isAllPrivileges()` to recognise the module's own write. In a "before" trigger that method says whether the TRIGGER asked to write
  regardless of permissions: always false, so the module's own Approve and Reject were refused with "The status, approval and outcome
  of a push change only through its Approve and Reject actions". The module's writes are now marked on their thread
  (`ModuleWrites.active()`), and a test reads the trigger sources so that the mistake does not come back.
- **A lasting change of volume alerted every day, for ever, also after the answer "Expected".** A reading kept as an anomaly is left out
  of the history the expected range is learned from, so after a lasting change the range never moved. The reading a steward confirms
  is now marked as a new level and the history starts again from it: one alert, four days of learning (no alert), then the new range.
  **What to do:** nothing; an asset that was alerting daily stops at the next "Expected" answer.
- **A stored score depended on who ran the rule.** On a table where an access rule hides some records from the runner, the run stored
  the score of the records that runner saw. Such a run is now refused and the stored score stays; an administrator or the scheduled
  run measures the rule. The list of failing records a reader asks for themselves still lists what that reader may read.
- `GET /v1/dq/rules/{id}/failing.csv`: one pass instead of two over the failing records; 403 with the reason,
  instead of an empty file, for a reader who may not read the table; no record label next to a masked value (the label can be built
  from the masked field).

**Push contents and pipeline gate**

- **One steward could prepare and approve a push alone**, through an automation rule: its author was "automation: CODE". A push a rule
  prepares is now prepared by the person whose action fired the rule (the rule itself when the scheduled run fired it), and is not
  approved by who created the rule or last edited it by hand (`AutomationRule.editedBy`; EBX's "last user" of the rule is whoever
  last fired it).
- **What a push contains.** A push for one table carried the policy script of the whole source; a push of tags alone carried masking
  policies; without a role those named a placeholder role and masked every classified text column for everybody. Now: the tables of
  the push, tags for TAGS, masking for ACCESS and only with a role; a classified column that is not a text column is listed as NOT
  masked instead of being silently left in clear; a view or a file gets no statement (the statements are written for tables); a role
  is a name (`[A-Za-z0-9_.@-]`), so a line break in it cannot become a statement; a script longer than the push stores is cut between
  statements and says how many were left out; changing the title, source, asset, kinds or role by hand sends an approved push back to
  approval, as changing its SQL did; a rule does not prepare again what a steward rejected. `MetadataPushes.apply` (no caller) is gone.
- **Pipeline gate.** The 15-minute window is per asset, not per job name (the name is free text of the caller: a new name at each
  call wrote a row, rewrote the asset and fired the automation rules). A blocked gate fires the automation rules once a day per asset,
  like its alert (it was at every recorded check: owners notified every few minutes by a polling pipeline). A table name carried by
  several sources answers 409 and asks for the asset id, instead of the verdict of whichever source came first. The reasons told
  follow the reader's rights: a rule or a ticket the caller may not read still counts in the verdict and is counted
  (`reasonsNotVisible`), not named.

**Screens**

- Certify, Remove certification, Approve and Reject onboarding failed for the steward the service is opened to (the fields are
  administrator-only): the right is checked, then the module writes. A decision is
  taken on an asset that waits for one only.
- Failing keys, old failure samples and the top values of a profile are raw values: STEWARD and above on the forms, like the minimum,
  maximum and mean.
- The Data quality tab reads with the reader's session and through the field layer, and is bounded: 50 rules drawn (worst first),
  12 runs per rule, keys by chunks for a domain, a term, a product or a scorecard (it ran one request per asset of a domain), the
  failing-records list only where something failed and only for a reader who may read the table.
- Usage page: 84 days read with a date filter (eight whole tables before), an asset the reader may not open is counted, not named,
  viewers counted from the login of the row, alert kinds labelled, the median of an even count.
- "Check the pipeline gate" only reads the verdict (it raised the alert and fired the automation rules of a real pipeline call).
- No download link for a rule the route refuses; identifiers encoded; the context path from the configuration.
- At most 250 selected records in the two bulk services.
- Texts from both bundles: the rule parser's help and readings, dimension names in the rules table and the chips, chart labels.
- Glossary table view: the status is escaped, the view and the place are kept when coming back from a term, an edit entry per row.
  Style sheets: three invalid `font` declarations, narrow columns, blocks that needed more than the width of a form.

**Search, dashboard, rule templates, retention**

- **The search page failed for a reader who may not read part of the catalog.** On 6.3.0 a request bound to a session throws when
  its filter names a field that session may not read (a hidden `Column` field gave HTTP 500 for the whole page). Such a request now
  counts as "nothing visible there" and the answer says "Part of the catalog is not visible to you".
- **Operators.** `!=` was ignored on every field that is not a number: `kind!=table` returned the tables. It now negates everywhere
  `>` and `<` on a field that has no order are read as `:` with a warning; `OR`
  is not part of the language and says so; `cde:no` means "no critical data element"; `dq:not_run` also finds the assets never scored.
- A result opens the record inside the perspective the page is shown in (the link was built with a predicate EBX refuses, and left the
  perspective). Kinds and classifications are shown by their name, not their code.
- **Saved searches, dashboard widgets and the record of who viewed an asset are their owner's**: a shared search is read by everyone,
  the views by STEWARD and above; a widget cannot be attached to someone else's private search.
- "What waits for me" is for stewards and counts with the reader's session; count and breakdown widgets keep no asset in memory; a
  widget whose search was deleted says so instead of showing the total number of assets.
- **Rule templates.** A template "by tag" is applied when a column gets the tag (it listened to the glossary term only). A rule the
  column no longer qualifies for is switched off with a message, not deleted, and comes back when the column qualifies again; a rule
  a steward switched off stays off. Saving a template reads its rules once and rolls the scores up once. No UNIQUE or
  NOT NULL rule is imported on a key field, and no range rule from a bound that is not a number. A rule moved to another column
  takes its count and its score out of the old one.
- A ticket raised by hand keeps the priority its author chose.
- **Retention.** New targets: the automation log and the alerts automation raises. A closed ticket an alert still names is kept. The
  tables of this lot follow `ebx.catalog.retention.activityDays` or their own age, never `ebx.catalog.retention.days`: an instance that
  set the general age before the upgrade does not start deleting tickets and run history. The start-up line lists what is kept.
- Lineage suggestions read the column table once for a selection of assets, not once per asset.

**Perspective.** `tools/perspective/DataMarketplace.json`: **Home** and **My favorites** are now the first entries of *Marketplace*
(at the root, next to the sections, a 6.3.0 perspective does not draw them), and the search page and the
dashboard, which had no entry at all, follow them (**Search**, **My dashboard**). **What to do:** on an installed perspective,
`tools/perspective/perspective.py` adds the two new entries; move Home and My favorites into a section by hand (the script never
moves an item).

**Search page layout.** Under 1,250 px of page the saved searches sit above the results, and the results table keeps a width its
nine headers fit in (at 1,440 px with the menu open the last one was cut).

**Found while the guides were written from the code**

- **The settings row of data quality did not exist**, on a new catalog as on an upgraded one, and nothing said it must be called
  `DEFAULT`. The module creates it at the start when it is missing, with tickets, alerts and the watch off.
- "Apply to glossary terms" switched back on the rules a steward had switched off: the button no longer counts as a change of the
  template's status.
- A rejected push stores who rejected it in the fields labelled "Approved by / at": they are labelled "Decided by / at".
- Texts that said something else than the code: the count of a search answer ("of N you can read" was the number examined after
  narrowing), the role allowed in the policies route (`@`, not `:`), "keys" in the import of model rules (no rule is imported for a
  key), the value profile (Public and Internal columns only), a help example that was not a query, the two medians of the usage page.
- The guides now exist: user guide chapters 17 to 27 (search, dashboard, rules, the Data quality tab, tickets, the watch, the gate,
  automation, pushes, curation, usage) and their French sections; operations guide (properties, settings, rights table by table,
  the scheduled task, retention, known limits); upgrade section 3.14.
- Corrections to earlier entries of these notes: a run is "Partial" above the record cap also when a profile exists but cannot settle
  the rule's type; without a role a push asked by the button writes comments only, while a rule that asks for tags still writes tags;
  the query language has no NOT keyword (`-word` and `!=`); the status of a rule that could not run reads "Could not run".
- Left as it is, and written in the guides: "Run quality rules" also runs a selected rule that is switched off (its score is kept
  on the rule and does not count in the column's or the asset's); an asset already late when the watch is switched on raises no alert
  but reads Anomaly, which is a reason for its pipeline gate.

**Not done, and why**

- The nine tables no screen or engine used: removed since, see "Model cleanup and quality on demand" above.
- With `-Debx.catalog.usage.recordViews=true` (off by default) opening an asset still writes a row while its form is drawn.
- A free-text search, `name:`, `description:` and a `trust` comparison reading every asset: done since, see "Search: text and trust
  answered by the engine" above.
- The Data quality tab computed at every opening of a record: done since, same entry.
- Pushes are not applied to a platform: nothing here executes SQL.

### Data quality and active metadata

Data model: additive only (new tables and fields, new enumeration values).
New scheduled task to register: `DQRunTask`. UPGRADE.md 3.14. **Nothing acts on its own after the upgrade:** every automatic behaviour below
is off until an administrator switches it on.

- **Data quality rules.** Rule templates (business rules, linked to glossary terms and classifications) and rules on columns (a rule
  occurrence), scored against a target and an acceptable threshold, rolled up to the asset, term, product, domain and scorecard with weights by
  criticality. A rule on an EBX table of this instance is checked exactly on every record **with the permissions of the user or scheduler
  entry that runs it**; any other column is estimated from its profile. The rules of one table share one read of it. A table above
  `ebx.catalog.dq.maxRecords` (2,000,000) is estimated from its profile rather than read; without a profile its rules read the first records
  and say Partial. A rule written in plain words is turned into a type and parameters; the EBX model's own constraints can be imported as
  enforced rules.
- **Where you see it.** A Data quality tab on columns, assets, terms, products and domains (score, by dimension, trend, rules worst first, open
  tickets, volume and freshness, pipeline gate) and a score tab on each rule. Failing records are listed and exported (CSV) only as far as the
  reader may open them, and a value is shown only when the field is readable and its column is classified Public or Internal; otherwise it reads
  `[MASKED]`. Measured shows what the last run really did (Exact, Partial, Estimated). Texts in English and French.
- **Off by default, switch on in Trust settings:** automatic tickets when a rule turns bad (`dqAutoTickets`), quality alerts (`dqAlerts`),
  the daily volume and freshness watch (`obsEnabled`). Off by JVM property: the failed-rows CSV folder needs `ebx.catalog.dq.exceptionRoot`;
  the page-view log needs `ebx.catalog.usage.recordViews=true`; the two example automation rules are created, inactive, only with
  `ebx.catalog.seedAutomationExamples=true`.
- **Pipeline gate.** `GET /rest/v1/gate?asset=&job=&strict=` answers pass, warn or block from the quality of an asset; with `strict=true` a
  block answers 409. A call is logged (`PipelineGateCheck`) when its answer is new for that job or older than
  `ebx.catalog.gate.recordMinutes` (15 minutes); the same answer inside that delay writes nothing.
- **Pushes to platforms (prepared and approved, not applied).** The catalog prepares, as SQL, the comments, tags and column access that its
  classification implies. A push is always created as a draft by the user who prepares it, and only **another** steward approves or rejects it.
  **The catalog does not connect to platforms:** applying an approved push will come through the Connectors module; until then a database administrator runs its SQL. An access restriction names the role in `ebx.catalog.push.role`; without it a
  push writes comments only.
- **Search.** A query language over the assets (words, phrases, field filters, comparisons, NOT, lineage and glossary filters); `GET
  /rest/v1/search` takes `offset` and `limit`. The engine narrows the candidates (session, stored codes, matching columns) before the check.
- **Usage analytics** (30 days against the 30 before, 12 weeks), **suggested lineage** to review, **values and patterns** profiling,
  **certification** and **asset onboarding approval**. Profiling reads the table with the permissions of the steward who asks, and keeps
  the most frequent values only for columns classified Public or Internal (counts and patterns for the others).
- **Second review (2026-12-01).** A condition (XPath) rule is created or changed by a catalog administrator only. A run refused to its
  runner (no right on the table or the field) is not recorded. Labels stored for later and search labels are asked in locales of the
  instance (`ebx.catalog.locale` defaults to the instance's default locale, `ebx.catalog.searchLocales` to all of them). A policy script
  asked without a role names the placeholder `ROLE_TO_SET` instead of assuming a role.
- **Before the merge (2026-12-01).** A rule whose run fails keeps its last measured score and row counts and shows Error: the scores of
  its column, asset, term, product, domain and scorecards go on counting it with that last score, instead of rising because a failing
  rule stopped being measurable. A field that an access rule hides on some records only is treated like a field hidden for the whole
  dataset: the rule is not measured for that runner and nothing is recorded, and the value profile leaves that column out (scheduled
  runs, made by the system user, are not concerned). The rules of one table that share a read now roll their scores up once, after the
  last of them is recorded, instead of once per rule. The search page and the personal dashboard are written in the reader's language
  (English and French); the report of the scheduled task `DQRunTask` is written in the deployment's language (`ebx.catalog.locale`).
- **Corrected before the merge (2026-12-01).** **No rule could be run at all** (a rule is looked up by its key given as a text, and
  the new tables have an integer key: "not of the expected Java type: java.lang.Integer"; saved searches of dashboard widgets were
  read the same way), and **a length or range rule whose parameter is not a number passed on every record** (it is now a
  configuration error, in English and French like the other ones). On the search page a long qualified name pushed the saved searches
  off the page (the results column can now shrink). The names of the four services added here (search, dashboard, data quality,
  catalog tools, usage analytics) come from the bundles.
- **After the merge (2026-12-01).** **Switching the volume and freshness watch on raised one alert per asset whose pipeline had stopped
  long before** (each sent to its recipients): a pause that was already there when the watch first looked at the asset is now shown on the
  asset ("Already late when the watch first looked at it") and not alerted; a pause that starts under the watch is alerted as before.
  **The alert of a rule that opens a ticket also goes to the person the ticket is assigned to** (it went to the followers only, so an
  assigned ticket could be told to nobody). The dashboard names the rule statuses instead of their codes, the seven shipped
  quality dimensions are named in the reader's language while their label is the shipped one, the selects of the dashboard are no
  longer cut, and the search results keep every column in view.
- **Retention** covers the new history tables (rule runs, score history, volume readings, closed tickets, gate checks, page views), off
  until an age is set, always keeping the newest rows each chart reads.

**What to do:** register `DQRunTask` (daily), decide which of the switches above you want, set `ebx.catalog.push.role` if pushes should
restrict access, and a retention age for the new tables.

### Glossary views, source grouping, data model groundwork

UPGRADE.md 3.14.

- **Glossary: card and table views**, read with the reader's permissions, in English and French.
- **Source explorer: sources grouped by category.**
- **Data model groundwork:** twelve new tables (`DQRuleSuggestion`, `DQRuleRun`, `AIModel`, `AIModelVersion`, `AssetAuditLog`,
  `AssetQuestion`, `AssetComment`, `AssetRating`, `AssetView`, `TrustScore`, `TrustSettings`, `ReverseTagSyncAudit`) and five fields, nothing
  removed, no key changed. No screen uses them yet: they come in later pull requests. The `Asset` trigger is now `AssetAuditTrigger`, which keeps every hook of
  the previous trigger and logs changes of the main asset fields in `AssetAuditLog`.
- **Key migration preflight** (`tools/deployment/`), read-only.

**What to do:** nothing beyond an ordinary install; the new tables start empty.

## 1.4.5

Base: `v1.4.4`. One class changed (`MarketplaceUserService`), one class added (`GlossaryWords`), one test class added (`GlossaryWordsTest`).
No data model, no workflow model, no jar, no `web.xml`, no setting. UPGRADE.md 3.13.

- **The marketplace search finds by glossary synonym on a large catalog too.** The user guide says that a synonym of a term finds the columns
  linked to that term, and the empty result says "the search also understands glossary synonyms". That was true only while every card was on
  the page. Once the result exceeds one page (48 cards by default) the search runs on the server, and that search read the name, code and
  description of a product, the names and description of an asset and the names of its columns: never the glossary. The server search now also finds an asset through the
  term one of its columns carries (label and synonyms, accents and case ignored, every word typed required) and a product through a member
  asset found that way. It reads under the reader's session and field rights: a reader who may not see the link of a column to its term gets
  no glossary match. At most 500 terms and 500 linked columns are followed for one search, like the existing search by column name.
  **What to do:** nothing. The search of the asset explorer is a different one and does not read the glossary. Every term is read once
  per new search.

## 1.4.4

Base: `v1.4.3`. One class changed (`CatalogModuleRegistration`), one test class added (`LogCategoryTest`), these guides. No data model, no workflow
model, no jar, no `web.xml`. UPGRADE.md 3.12.

- **The start-up lines of the module are now written to `kernel.log`; until 1.4.3 most of them were written nowhere.** Eight calls of the start-up
  passed the logging category that ON EBX hands a module (`log.wbp.ebx-data-catalog.main`). The standard `ebx.properties` sets `log.wbp` to `FATAL`,
  so an INFO or a WARN sent there reached no file. What was missing, on a standard instance and on a development instance alike: the
  installation lines (`dataspace DataCatalog created`, `seeded ...`), the ebx-connectors contract lines, the CSRF tolerance and secret-reference
  lines, the role line, the `raw-value purge of the profile snapshots` line that UPGRADE.md 3.10 tells you to look for, the language-model tagging
  line, and **the WARN of a start-up pass that fails**: a failed pass left no trace in any log (the status route still showed its effects). Every one
  of them now goes through the kernel category, like the rest of the module (42 call sites already did). **What to do:** nothing; after the start,
  `grep '\[data-catalog\]' kernel.log` shows them. On 1.4.3 or earlier, the same lines can be had without this version by adding
  `ebx.log4j.category.log.wbp.ebx-data-catalog= INFO, ebxFile:kernel` to `ebx.properties`.

## 1.4.3

Base: `v1.4.2`. **Documents only**: no class, no `web.xml`, no data model, no workflow model, no jar. It corrects what the guides packaged with 1.4.2 said
wrongly. UPGRADE.md 3.11.

- **The REST API has been registered through the documented REST Toolkit call since 1.4.2 (audit D3-16); the 1.4.2 guides said the opposite.** `web.xml`
  declares no servlet, and `CatalogModuleRegistration` calls `ModuleInitializedContext.registerRESTApplication`. The routes did not move. The 1.4.2 release
  notes, section 9 of the operator guide, section 3.10 of the upgrade guide and section 3.1.2 of the technical reference still said that `web.xml` named
  `com.orchestranetworks.rest.internal.RESTRegistrationServlet` and that the change was "not made in 1.4.2": they were written before the commit (`6806d04`)
  that made it. The module now depends on one non-public class of ON EBX (`ProfileListContextBridge`, with a fallback), not two.
- The operator guide also says which zones without a test at the audit have one since 1.4.2 (`FieldAccessTest`, `GlossaryLlmTest`), and its build steps name
  the 1.4.3 tag.

**Open from the audit of 2026-11-12:** the class loader of background threads (D3-03: stop the server to replace the module, never reload it), the
start-up marker (D2-06), the product wizard (D3-14), the dry-run ERROR line.

## 1.4.2

Base: `v1.4.1`. The restes of the October scope that needed no decision: no change of the data model (XSD), of a workflow model, of a
stored setting or of a jar. UPGRADE.md 3.10.

- **The start-up purge of old raw statistics now reaches every text column (audit D3-09, D2-02 b).** Before, it read the first 50,000 snapshots that held a
  minimum, maximum or mean; the snapshots of numeric and date columns stay filled on purpose, so they filled that cap at every start and the snapshots of text
  columns behind them (the smallest and largest e-mail address, for instance) were never emptied, whatever the guide promised. It now walks the columns and
  empties only the snapshots of the columns that cannot keep statistics; `ebx.catalog.rawValues.purgeMax` counts the rows EMPTIED (default 50000), and a backlog
  above it ends at the following starts. One log line says what it did. Concerns only an instance migrated from before 1.3.0.
- **The `build.sh` left in a workspace compiles by itself (gap 8 of the 1.4.1 review).** It no longer needs the `tools/` folder, which `install.sh` does not deliver: it
  compiles on the five pinned jars that `install.sh` put in `WEB-INF/lib`, or refuses with `CAT-BUILD-2`. From a checkout nothing changes.
- **A version from a modified tree is said in clear (audit D3-02).** `GET /rest/v1/status` carries `version.fromModifiedTree`, the About page shows a note (EN and FR),
  and `tools/smoke.sh` prints a `WARN` line (a `FAIL` when `EXPECT_VERSION` is given and differs). `build.sh` and `install.sh` still allow such a build on a development machine.
- **The glossary language-model pass sends at most `ebx.catalog.llm.glossaryMaxTerms` terms per call (audit D3-10, default 200).** Under the cap nothing changes;
  above it each call keeps the terms closest to its columns, and the report gives `termsInGlossary`, `termsPerCall`, `termsNotSent`. The pass is off unless the
  language-model pass is turned on in the tagging settings.
- **`FieldAccess` keys its answers by a table number, not `System.identityHashCode` (audit D3-08)**, and a test reads the sources and fails if a field rule other than
  `AdministeredFieldRule` is registered or a record rule reads its `SchemaNode`.
- **The REST API is registered through the documented REST Toolkit call (audit D3-16).** `web.xml` declares no servlet any more; `CatalogModuleRegistration`
  calls `ModuleInitializedContext.registerRESTApplication`, as ebx-connectors does. The routes are unchanged. (This entry was missing from the 1.4.2 edition of
  these notes, which said the change was not made: corrected in 1.4.3.)
- **Documentation:** the operator guide is brought to 1.4.2 (tag in the build steps, the purge, the non-public classes
  inventory, the dry-run ERROR line); the READMEs and `GUIDE.md` are read against the code (table count 27, tool paths now under `tools/`, the build and install steps).

**Not in 1.4.2, and why.** (1) A dry run of `POST /v1/openlineage?dryRun=true` still logs one ERROR line with a stack per event (`DryRunRollback`): the import's reads
depend on its own writes and on the table triggers, so a plan without writes would be a second importer; a child dataspace for the dry run needs a decision.
(2) The start-up marker (D2-06) touches the data model; the refusal of a `-dirty`
installation, the product wizard (D3-14) and the class loader of background threads (D3-03) wait for a decision.

## 1.4.1

Base: `v1.4.0` (2026-11-12) and nothing else: no change of the data model, of a workflow model or of a stored setting. Dependencies only
(audit X3-08). UPGRADE.md 3.9.

### The embedded jars are replaced (audit X3-08)

OSV (the public vulnerability database) lists 15 advisories on the jars 1.4.0 embeds, read on 2026-11-12: 3 on `jackson-core` 2.14.2, 11 on
`jackson-databind` 2.14.2, 1 on `snakeyaml` 1.33. None is reachable through code the module
has (it never reads into classes, never enables polymorphic typing, uses no `@JsonView`, and only WRITES YAML: read in the sources);
the denial-of-service advisories on parsing (deep nesting, huge tokens) are the ones that apply to what it reads.

| Jar | 1.4.0 | 1.4.1 | OSV advisories on 2026-11-12 |
|---|---|---|---|
| `jackson-core`, `-databind`, `-annotations`, `-dataformat-yaml` | 2.14.2 | **2.18.12** | 14 -> 0 (annotations and yaml had none) |
| `snakeyaml` | 1.33 | **2.3** (the version `jackson-dataformat-yaml` 2.18.12 declares) | 1 -> 0 |

Pinned by SHA-256 and Maven coordinates in `tools/embedded-jars.sha256`, Apache License 2.0, Java 8 bytecode; notices in `THIRD-PARTY-NOTICES.md`.
No jar is committed.

- **The module is compiled, tested and run on the jars it embeds.** `build.sh`, `tools/test_local.sh`, `tools/package.sh` and `tools/install.sh`
  now need `EBX_JAR_SOURCE_DIR`, the folder that holds the five jars (the FastTrack server `lib/` has Jackson 2.14.2 and is no longer a source);
  without it they stop with a coded message that gives the Maven Central coordinates (`CAT-BUILD-1`, `CAT-TEST-1`, `CAT-PACKAGE-3`, `CAT-PACKAGE-7`,
  `CAT-INSTALL-9`). The Java tests run with the pinned jars AHEAD of the server `lib/`, and `PinnedJarsTest` prints which Jackson they loaded:
  `jackson-core PackageVersion 2.18.12; loaded jackson-core-2.18.12.jar ...`.
- **`tools/install.sh` puts the five jars in `<workspace>/ebx-data-catalog/src/main/webapp/WEB-INF/lib`**: a missing one is added, another version of
  the same artifact is replaced, a jar it does not know is never touched and is named in the output. Before, a FastTrack instance ran the module on
  the server's Jackson 2.14.2, so the code tested on 2.18.12 would have run on 2.14.2 there. (Tomcat reads the module's `WEB-INF/lib` before the
  shared `lib/`.) In a FastTrack workspace the Eclipse project classpath is the server's
  Jackson 2.14.2 and the code now needs 2.15 or later at compile time: build with `install.sh`, which compiles on the pinned jars.
- **`tools/package.sh` asks OSV about the five jars** (`tools/deps_check.sh`, `curl` to `api.osv.dev`, coordinates and versions only) and refuses
  an advisory that `tools/DEPS-KNOWN.txt` does not accept with a reason and a date (the file is empty). With no network it refuses (`CAT-DEPS-2`)
  unless `EBX_DEPS_OFFLINE_WAIVER="<reason>"` is set; the result, or the waiver, is written into the package (`DEPS-CHECK.txt` and the generated
  `RELEASE-NOTES.md`). `tools/test_local.sh` stays offline: it tests the script on recorded OSV answers.

### Reading limits: what changes at 2.18.12

Since Jackson 2.15 every reader is bounded by default: nesting 1000, string 20,000,000 characters, number 1000 characters, name 50,000 characters.
**The module keeps those defaults and sets none** (reasoning in OPERATIONS.md 3.1: no legitimate input can carry such a string: the MCP body stops at
1 MiB, the OpenLineage body at 16 MiB). A document over a bound is a 400 with a code, as before for the module's own bounds (nesting 64, size, batch):
never a 500 and never a `StackOverflowError`. New: `GET /rest/v1/status` has a `jsonReadLimits` block with the Jackson version and every bound
(its own and Jackson's). If an operator raises `ebx.catalog.openlineage.maxJsonDepth` above 1000, a body nested past Jackson's bound is answered
with the same `CAT-JSON-TOO-DEEP` (limit 1000) instead of a plain parse error.

### YAML contract unchanged

`GET /v1/ports/{id}/contract` writes YAML with Jackson's `YAMLMapper`. A representative contract (quotes, accents, a folded multi-line text, booleans,
integers, a double, null, nested arrays, `{}` and `[]`) gives **the same bytes** with Jackson 2.14.2 / SnakeYAML 1.33 and with 2.18.12 / 2.3: it still
starts `---`, `apiVersion: "v3.0.2"`, `kind: "DataContract"`, `id: ...`. `ContractYamlTest` keeps that text.

## 1.4.0

Base: `v1.3.0` (2026-10-24) plus the work of November 2026. The tag is put on the commit that is released; a build whose version does
not read exactly `1.4.0` in `GET /rest/v1/status` is not this release. UPGRADE.md 3.8.

### Read before you upgrade: three defaults changed

| Change | What you see | What to do |
|---|---|---|
| **Values sent to the language model are masked to their shape only** (audit D3-11). In `MASKED` mode (the default) a sampled value leaves EBX as its length and the class of each character (`a` lower-case letter, `A` upper-case, `9` digit, separators as they are): `user42@example.fr` becomes `aaaa99@aaaaaaa.aa`. Before, the first and last characters stayed, and a short or grouped value (`06 12 34 56 78`) gave away most of itself. | Tag suggestions by the model may be fewer or less confident for columns whose class only the letters would tell. `NONE` and `RAW` behave as before. | Nothing for the safer behaviour. `RAW` stays available to an ADMINISTER holder in `TaggingSettings`, with the data protection officer's agreement. |
| **`POST /v1/openlineage` no longer accepts a session cookie alone** (audit D3-12). The temporary tolerance, open by default until 2026-12-31 in 1.3.0, is closed unless an operator names an end date. | A caller that sends neither `Authorization` nor `X-Requested-With` (nor a browser header) gets 403 `CAT-CSRF`. That is an **ebx-mdm-factory older than 1.3.0**; ebx-connectors and the Factory 1.3.0 are not affected. | Upgrade the Factory. Until then, and only then: `-Debx.catalog.csrf.openlineageCookieOnlyUntil=yyyy-MM-dd`, a date a few weeks ahead, then remove it. `/rest/v1/status` shows `csrfOpenLineageCookieOnly`. |
| **`env:` and `file:` secret references are refused by default** (audit D3-13) on the catalog's own language-model client. | A pass that uses a connector key written `env:NAME` or `file:path` fails with `[CAT-SECRET] ...` and says which property to set. Not affected: the default route through ebx-connectors' contract, and any key stored encrypted by the Connector form. | Use the contract route or the encrypted key. Otherwise set `-Debx.connectors.secrets.dir` / `-Debx.connectors.secrets.envAllowed` (ebx-connectors' own properties, shared: narrowest list). `/rest/v1/status` shows `secretReferences`. |

### The war starts on a standard ON EBX installation (audit X3-07)

- The war now carries `jackson-core`, `-databind`, `-annotations`, `-dataformat-yaml` 2.14.2 and `snakeyaml` 1.33 in `WEB-INF/lib` (pinned by
  SHA-256, Apache License 2.0, notices in the war and in the zip). Before, on an instance whose `lib/` was the standard one, ON EBX started and
  the module was dead (`NoClassDefFoundError: com/fasterxml/jackson/databind/JsonNode`). The YAML form of
  `GET /v1/ports/{id}/contract` needed the two YAML jars and would have failed the same way. Nothing to do for an upgrade; see UPGRADE.md 3.8
  and OPERATIONS.md 2.6. `tools/package.sh` checks the war it writes (`CAT-WAR-1`) and the zip now carries these release notes.
- `build.sh` and `install.sh` accept `ebx.jar` (standard distribution) as well as `ebx-lib.jar` (FastTrack): same jar.

### Raw samples are blanked even when classification is switched off (audit D2-02 a)

If the trigger parameter `enabled` of `ColumnSampleTrigger` is false, the sampled values of a `ColumnSample` row used to stay in the
row; they are now emptied and the summary says "values discarded: sample classification is disabled". Rows written by earlier versions
while the trigger was disabled keep their raw values: delete them by hand if you ever ran that way.

### Terms and assets can point to a reference ontology

- Two new optional fields, **Ontology concept** (an IRI, 500 characters at most), on `GlossaryTerm` and on `Asset`. A restart applies
  the model change; nothing is emptied and nothing needs a rescan. A steward can fill the term's concept; the asset's concept needs
  ADMINISTER (nothing on the screen says so yet).
- When the ontology of `accelerators/ontologies` is installed (`-Debx.catalog.ontology.dataspace` / `.dataset`, default
  `AccelOntologies` / `ReferenceOntologies`; `none` switches it off), `explain_term` and `describe_asset` return the concept with its
  ancestors (and for a term its narrower concepts, synonyms and relations), and `catalog_search` follows a concept the query names
  and everything below it. The ontology is read under the caller's session. Without the ontology the tools answer as in 1.3.0.
- **Install the XSD with the classes** (the 1.4.0 `install.sh` and the war do): with the old XSD nothing fails, but the link silently
  does nothing.

### Other changes

- **One Actions submenu.** The module's services are grouped in a submenu named "Data catalog" ("Catalogue de données"). Service keys
  are unchanged.
- **Faster explorers and marketplace** (performance of the field permissions). Compare what a
  CONSUME user sees with 1.3.0 after the upgrade.
- **`GET /rest/v1/status`** gains `csrfOpenLineageCookieOnly` and `secretReferences`.
- **Delivery tooling** (for whoever builds and installs): the JavaScript checks of the gate run on a Mac without `node`
  (`tools/run_js.sh`, seven checks required, the gate fails on any other count); `tools/package.sh` builds only from a clean commit
  (`CAT-VERSION-1`) and refuses a partial gate (`CAT-PACKAGE-2`); `tools/install.sh` targets the Tomcat of its own workspace, compiles the
  checkout it runs from so that the version names the installed commit, delivers the XSD, the pages and the classes, and installs
  ebx-connectors' classes only when asked. See OPERATIONS.md 2.1 and 2.4.
- **Documentation.** OPERATIONS.md corrected where it had fallen behind the code (a third scheduled task, the startup passes, the
  stored trust score, the context-path properties), with ebx-connectors stated as a prerequisite and a section on installing on a server
  that is not a FastTrack workspace; UPGRADE.md 3.8.

### Known limits of this version

- The retention of history is **off** until `-Debx.catalog.retention.days` is set; set it before the tables grow (OPERATIONS.md 2.6, 6).
- A reload of the module's context on a running server is forbidden (OPERATIONS.md 2.6; audit D3-03, open).
- Open findings of the 2026-11-12 audit that this version does not change: D3-01, D3-03 (class loader of the module's
  threads), D3-06 to D3-10, D3-14 to D3-16 (ontology loading cost, search with the ontology, the permission shortcut, the purge of
  old statistics, the glossary pass, the product wizard, `web.xml`).
