# ebx-data-catalog — release notes

One section per version, newest first. For each change that a user or an operator can see: what you see, and what to do. How to move an
installation is in [UPGRADE.md](UPGRADE.md) (section 3.13 for the latest version), how to run it in [OPERATIONS.md](OPERATIONS.md). The
package built by `tools/package.sh` also carries a `RELEASE-NOTES.md` generated from the git log; this file is the one written by hand.
Earlier versions (1.0.0 to 1.3.0) are described by `git log` and by sections 3.1 to 3.7 of UPGRADE.md; 1.4.0 by 3.8, 1.4.1 by 3.9, 1.4.2 by 3.10, 1.4.3 by 3.11, 1.4.4 by 3.12 and 1.4.5 by 3.13.

## 1.4.5

Base: `v1.4.4`. One class changed (`MarketplaceUserService`), one class added (`GlossaryWords`), one test class added (`GlossaryWordsTest`).
No data model, no workflow model, no jar, no `web.xml`, no setting. UPGRADE.md 3.13.

- **The marketplace search finds by glossary synonym on a large catalog too.** The user guide says that a synonym of a term finds the columns
  linked to that term, and the empty result says "the search also understands glossary synonyms". That was true only while every card was on
  the page. Once the result exceeds one page (48 cards by default) the search runs on the server, and that search read the name, code and
  description of a product, the names and description of an asset and the names of its columns: never the glossary. **Seen on 2026-11-20** on
  the owner's development instance (702 results): `chiffre d'affaires`, `turnover` and `chiffre` found nothing, while the term Net revenue
  carries those synonyms and two columns carry the term; `net revenue` found 5 results. The server search now also finds an asset through the
  term one of its columns carries (label and synonyms, accents and case ignored, every word typed required) and a product through a member
  asset found that way. It reads under the reader's session and field rights: a reader who may not see the link of a column to its term gets
  no glossary match. At most 500 terms and 500 linked columns are followed for one search, like the existing search by column name.
  **What to do:** nothing. **Seen after the change (2026-11-20):** a war built from it (`1.4.4-1-g54e0b1f`), started on an ON EBX 6.3.0-gp
  of the standard distribution loaded with a copy of that catalog (704 results, so server mode), no ERROR line: `chiffre d'affaires` and
  `turnover` each find 4 results (the products Revenue KPIs and Board revenue pack, the views Monthly net revenue and Net revenue per
  order), `panier moyen` 2, `net revenue` still 5, `revenue` still 30, `chiffre zzzq` nothing. **Not covered:** a reader without the
  administrator profile, a glossary of more than 500 matching terms, the asset explorer (its search is a different one and does not read
  the glossary), response time on a large glossary (every term is read once per new search; 62 terms here).

## 1.4.4

Base: `v1.4.3`. One class changed (`CatalogModuleRegistration`), one test class added (`LogCategoryTest`), these guides. No data model, no workflow
model, no jar, no `web.xml`. UPGRADE.md 3.12.

- **The start-up lines of the module are now written to `kernel.log`; until 1.4.3 most of them were written nowhere.** Eight calls of the start-up
  passed the logging category that ON EBX hands a module (`log.wbp.ebx-data-catalog.main`). The standard `ebx.properties` sets `log.wbp` to `FATAL`,
  so an INFO or a WARN sent there reached no file. What was missing, on a standard instance and on the owner's development instance alike: the
  installation lines (`dataspace DataCatalog created`, `seeded ...`), the ebx-connectors contract lines, the CSRF tolerance and secret-reference
  lines, the role line, the `raw-value purge of the profile snapshots` line that UPGRADE.md 3.10 tells you to look for, the language-model tagging
  line, and **the WARN of a start-up pass that fails**: a failed pass left no trace in any log (the status route still showed its effects). Every one
  of them now goes through the kernel category, like the rest of the module (42 call sites already did). **What to do:** nothing; after the start,
  `grep '\[data-catalog\]' kernel.log` shows them. On 1.4.3 or earlier, the same lines can be had without this version by adding
  `ebx.log4j.category.log.wbp.ebx-data-catalog= INFO, ebxFile:kernel` to `ebx.properties` (read in the configuration, not tried).
  **Seen (2026-11-19):** a war built from this change, started on an ON EBX 6.3.0-gp of the standard distribution with its log configuration
  untouched and a catalog of 21,434 rows: 1 `[data-catalog]` line at the start with 1.4.3, 42 with the change, no ERROR line. Among them 34 WARN
  lines of sources whose connector does not exist (that copy has no Connectors configuration), the WARN saying that nobody but the EBX
  administrator can use the catalog, and the purge line 5 s after the start. None of these could be read before.
- **The upgrade from 1.3.0 and the rollback have been played** (2026-11-19, a dedicated ON EBX 6.3.0-gp of the standard distribution loaded with the
  21,434 catalog rows of the owner's development instance, wars replaced with the server stopped): 1.3.0 → 1.4.3 (the war of the 1.4.3 package)
  → 1.3.0 → 1.4.3. Each stop 4 s, each start 18 to 19 s, no ERROR line, every table, row and common field identical at each step (one digest per
  row and field), the dataset validation unchanged, `tools/smoke.sh` and `tools/itest.sh` of each version green. The two `concept` fields added by
  1.4.0 leave the view under 1.3.0 and their values come back at the roll-forward. **Not covered by that run:** the `tools/install.sh` path of a
  FastTrack workspace and its rollback, the intermediate versions, a start from before 1.3.0 (sections 3.1 to 3.7, the key changes that lose
  data), the catalog workflows (not published there), ebx-connectors older than 1.4.2. The war of the 1.4.3 package has therefore been started
  on a server.

## 1.4.3

Base: `v1.4.2`. **Documents only**: no class, no `web.xml`, no data model, no workflow model, no jar. It corrects what the guides packaged with 1.4.2 said
wrongly. UPGRADE.md 3.11.

- **The REST API has been registered through the documented REST Toolkit call since 1.4.2 (audit D3-16); the 1.4.2 guides said the opposite.** `web.xml`
  declares no servlet, and `CatalogModuleRegistration` calls `ModuleInitializedContext.registerRESTApplication`. The routes did not move. The 1.4.2 release
  notes, section 9 of the operator guide, section 3.10 of the upgrade guide and section 3.1.2 of the technical reference still said that `web.xml` named
  `com.orchestranetworks.rest.internal.RESTRegistrationServlet` and that the change was "not made in 1.4.2": they were written before the commit (`6806d04`)
  that made it. The module now depends on one non-public class of ON EBX (`ProfileListContextBridge`, with a fallback), not two.
- **Where 1.4.2 has run.** The 1.4.2 notes said "not installed anywhere yet". On 2026-11-12 a war built from the 1.4.2 code was put on a clean ON EBX
  6.3.0-gp of the standard distribution (`tools/smoke.sh` 14 passed, `tools/itest.sh` 76 passed, 0 failed, 2 skipped), and the tag was installed on the owner's
  development instance, which has run it since: read on 2026-11-19, no ERROR or WARN line naming the module in four days of log.
- **Checked again on 2026-11-19 on the 1.4.2 code:** the offline suite (90 test classes, 7 JavaScript checks of 7) and the advisory check (OSV: 0 advisory on
  the five embedded jars).
- The operator guide also says which zones without a test at the audit have one since 1.4.2 (`FieldAccessTest`, `GlossaryLlmTest`), and its build steps name
  the 1.4.3 tag.

**Still not done at 1.4.3, and said where it matters** (the first two were done on 2026-11-19: section 1.4.4). The war exactly as `tools/package.sh` writes it for 1.4.2 or 1.4.3 has not been started on a server (the 1.4.1
one was). The upgrade from 1.3.x has not been played on a copy and no rollback was ever exercised (UPGRADE.md). Never run against the real system: Power BI,
Collibra, Databricks, the Snowflake usage and lineage flows, and the Gemini, Azure and Mistral providers (README). Open from the audit of 2026-11-12: the class
loader of background threads (D3-03: stop the server to replace the module, never reload it), the start-up marker (D2-06), the product wizard (D3-14), the
dry-run ERROR line.

## 1.4.2

Base: `v1.4.1`. The restes of the October scope that needed no decision of the owner: no change of the data model (XSD), of a workflow model, of a
stored setting or of a jar. When this was written it had been installed nowhere; where it has run since is in section 1.4.3 above. UPGRADE.md 3.10.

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
- **Documentation:** the operator guide is brought to 1.4.2 (status of the installation on 2026-11-12, tag in the build steps, the purge, the non-public classes
  inventory, the dry-run ERROR line); the READMEs and `GUIDE.md` are read against the code (table count 27, tool paths now under `tools/`, the build and install steps).

**Not in 1.4.2, and why.** (1) A dry run of `POST /v1/openlineage?dryRun=true` still logs one ERROR line with a stack per event (`DryRunRollback`): the import's reads
depend on its own writes and on the table triggers, so a plan without writes would be a second importer; a child dataspace for the dry run needs a decision and a try
on an instance. (2) The start-up marker (D2-06) touches the data model; the refusal of a `-dirty`
installation, the product wizard (D3-14) and the class loader of background threads (D3-03) are left to the owner.

## 1.4.1

**Rehearsed on 2026-11-12, after the text below was written.** The three 1.4.1 wars, as packaged, were installed on a clean ON EBX 6.3.0-gp built from the standard distribution: new repository, 28 s, 0 ERROR, `/rest/v1/status` 200 for the three modules, each reporting Jackson 2.18.12 and its own read bounds; a body nested 80 and 5,000 levels deep got the coded refusal on the Connectors and catalog MCP entries; the OpenAPI import in YAML and the catalog's YAML contract route answered. The same wars then started on the repository created by 1.4.0, with Match and Merge and DAMA (43 s, 0 ERROR). `tools/install.sh` of the three modules was run on a copy of the development workspace: jars added and replaced, unknown jars left, Eclipse `.classpath` amended, build green, second run a no-op. Not done at that moment (the 1.4.1 wars were installed on the development instance later the same day): a start from Eclipse, Kafka with snappy, a real Service Bus, a project of the MDM Factory from end to end, the way back to 1.4.0.

Base: `v1.4.0` (2026-11-12) and nothing else: no change of the data model, of a workflow model or of a stored setting. Dependencies only
(audit X3-08). When this was written no ON EBX instance had run it; the paragraph above says where it has run since. UPGRADE.md 3.9.

### The embedded jars are replaced (audit X3-08)

OSV (the public vulnerability database) lists 15 advisories on the jars 1.4.0 embeds, read on 2026-11-12: 3 on `jackson-core` 2.14.2, 11 on
`jackson-databind` 2.14.2, 1 on `snakeyaml` 1.33 (the 1.4.0 package was built without asking OSV). None is reachable through code the module
has (it never reads into classes, never enables polymorphic typing, uses no `@JsonView`, and only WRITES YAML: read in the sources, not
exploited); the denial-of-service advisories on parsing (deep nesting, huge tokens) are the ones that apply to what it reads.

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
  shared `lib/`: from the owner's check of the instance's context files; not run.)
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
with the same `CAT-JSON-TOO-DEEP` (limit 1000) instead of a plain parse error. Measured: 60,000 nested arrays were parsed by 2.14.2 and are refused by 2.18.12.

### YAML contract unchanged

`GET /v1/ports/{id}/contract` writes YAML with Jackson's `YAMLMapper`. A representative contract (quotes, accents, a folded multi-line text, booleans,
integers, a double, null, nested arrays, `{}` and `[]`) gives **the same bytes** with Jackson 2.14.2 / SnakeYAML 1.33 and with 2.18.12 / 2.3: it still
starts `---`, `apiVersion: "v3.0.2"`, `kind: "DataContract"`, `id: ...`. `ContractYamlTest` keeps that text. Measured on a built object, not on a live port.

### Not measured

The war with these jars on a clean standard ON EBX (the 2026-11-12 rehearsal of OPERATIONS.md 2.6 used the 2.14.2 jars); `install.sh` on a real
workspace; the Eclipse builder of a FastTrack workspace (its project classpath is the server's Jackson 2.14.2 and the code now needs 2.15 or later
at compile time: build with `install.sh`, which compiles on the pinned jars); the upgrade from 1.4.0 and the way back.

## 1.4.0

Base: `v1.3.0` (2026-10-24) plus the work of November 2026. The tag is put on the commit that is released; a build whose version does
not read exactly `1.4.0` in `GET /rest/v1/status` is not this release. **Installed so far: once as packaged, as a new install, on a clean instance built from the standard
distribution (2026-11-12, OPERATIONS.md 2.6), and over 1.3.0 on the owner's development workspace. Neither the upgrade from 1.3.0 on a
copy of a customer repository nor the way back has been rehearsed** (UPGRADE.md 3.8).

### Read before you upgrade: three defaults changed

| Change | What you see | What to do |
|---|---|---|
| **Values sent to the language model are masked to their shape only** (audit D3-11). In `MASKED` mode (the default) a sampled value leaves EBX as its length and the class of each character (`a` lower-case letter, `A` upper-case, `9` digit, separators as they are): `user42@example.fr` becomes `aaaa99@aaaaaaa.aa`. Before, the first and last characters stayed, and a short or grouped value (`06 12 34 56 78`) gave away most of itself. | Tag suggestions by the model may be fewer or less confident for columns whose class only the letters would tell. Expected, not measured. `NONE` and `RAW` behave as before. | Nothing for the safer behaviour. `RAW` stays available to an ADMINISTER holder in `TaggingSettings`, with the data protection officer's agreement. |
| **`POST /v1/openlineage` no longer accepts a session cookie alone** (audit D3-12). The temporary tolerance, open by default until 2026-12-31 in 1.3.0, is closed unless an operator names an end date. | A caller that sends neither `Authorization` nor `X-Requested-With` (nor a browser header) gets 403 `CAT-CSRF`. That is an **ebx-mdm-factory older than 1.3.0**; ebx-connectors and the Factory 1.3.0 are not affected. | Upgrade the Factory. Until then, and only then: `-Debx.catalog.csrf.openlineageCookieOnlyUntil=yyyy-MM-dd`, a date a few weeks ahead, then remove it. `/rest/v1/status` shows `csrfOpenLineageCookieOnly`. |
| **`env:` and `file:` secret references are refused by default** (audit D3-13) on the catalog's own language-model client. | A pass that uses a connector key written `env:NAME` or `file:path` fails with `[CAT-SECRET] ...` and says which property to set. Not affected: the default route through ebx-connectors' contract, and any key stored encrypted by the Connector form. | Use the contract route or the encrypted key. Otherwise set `-Debx.connectors.secrets.dir` / `-Debx.connectors.secrets.envAllowed` (ebx-connectors' own properties, shared: narrowest list). `/rest/v1/status` shows `secretReferences`. |

### The war starts on a standard ON EBX installation (audit X3-07)

- The war now carries `jackson-core`, `-databind`, `-annotations`, `-dataformat-yaml` 2.14.2 and `snakeyaml` 1.33 in `WEB-INF/lib` (pinned by
  SHA-256, Apache License 2.0, notices in the war and in the zip). Before, on an instance whose `lib/` was the standard one, ON EBX started and
  the module was dead (`NoClassDefFoundError: com/fasterxml/jackson/databind/JsonNode`; measured 2026-11-12). The YAML form of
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
- **Faster explorers and marketplace** (performance of the field permissions). The earlier figures were 8.3 s (asset explorer) and
  2.1 s (marketplace) of server time on the owner's instance; the figure after the change has not been measured. Compare what a
  CONSUME user sees with 1.3.0 after the upgrade (the invariant the speed-up relies on has no test yet).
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

- Never deployed from the war on another server; the list of jars it expects in the server's `lib/` was established from the imports of
  the module and has not been tried (OPERATIONS.md 2.6).
- The retention of history is **off** until `-Debx.catalog.retention.days` is set; set it before the tables grow (OPERATIONS.md 2.6, 6).
- A reload of the module's context on a running server is forbidden (OPERATIONS.md 2.6): the effect on the module's threads and workflow
  launches has not been measured (audit D3-03, open).
- Open findings of the 2026-11-12 audit that this version does not change: D3-01 (install rehearsal), D3-03 (class loader of the module's
  threads), D3-06 to D3-10, D3-14 to D3-16 (ontology loading cost, search with the ontology, the permission shortcut's test, the purge of
  old statistics, the glossary pass, the product wizard, `web.xml`).
