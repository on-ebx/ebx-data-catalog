# ON EBX Data Catalog — User Guide

Updated 7 October 2026 for the production-audit build (wave 8): rights per role, data products (explorer, wizard, output
ports, contracts, usage guidance), favorites, windowed explorers, approval links, the MCP server, background language-model
passes, keyboard use of the lineage views, English and French screens. Extended on 1 December 2026 with the search page and its query language, the personal dashboard, data
quality rules, tickets, the volume and freshness watch, the pipeline gate, automation rules, pushes to platforms, certification
and the usage page (sections 17 to 27). Brought up to date on 2 December 2026 for 1.6.0: the source wizard and a source filled from
an OpenLineage file (section 11), the glossary's **Card** / **Table** switch (section 9), the perspective's name. Feature availability depends on the deployed build,
schema and your permissions. [Enhancement boundaries](ENHANCEMENT-PILOT.md) describes rollout limits.
Existing screenshots are illustrative and may show an earlier layout.

*Module `ebx-data-catalog` for ON EBX 6.3 — finding, understanding, governing and requesting data from the Data Catalog perspective.*

This guide is for the people who **use** the catalog in the EBX user interface: data consumers looking for data, data stewards
and owners who document and approve, and administrators who add sources. How the
module is built, deployed and extended is in the handover guide, [GUIDE.md](../GUIDE.md); the connectors that feed the catalog
are described in the [ebx-connectors user guide](../../../EBX-Connectors/ebx-connectors/docs/USER-GUIDE.md).

The same guide is available inside ON EBX: the **Help** link of the Home page and of the marketplace opens it (in English; a
French summary opens for a French session).

---

## Contents

1. [What the catalog does](#1-what-the-catalog-does)
2. [Getting there: the Data Catalog perspective](#2-getting-there-the-data-catalog-perspective)
3. [Finding data: the marketplace](#3-finding-data-the-marketplace)
4. [Understanding an asset: the record form](#4-understanding-an-asset-the-record-form)
5. [Browsing the estate: the asset, source and product explorers](#5-browsing-the-estate-the-asset-source-and-product-explorers)
6. [Requesting access](#6-requesting-access)
7. [Classifying data: tags and suggestions](#7-classifying-data-tags-and-suggestions)
8. [Alerts: type changes and drift](#8-alerts-type-changes-and-drift)
9. [Glossary, domains and data products](#9-glossary-domains-and-data-products)
10. [Pipelines: jobs, runs and lineage](#10-pipelines-jobs-runs-and-lineage)
11. [Adding a source](#11-adding-a-source)
12. [Quick reference](#12-quick-reference)
13. [Troubleshooting and verifying saved results](#13-troubleshooting-and-verifying-saved-results)
14. [Who can do what: the catalog rights](#14-who-can-do-what-the-catalog-rights)
15. [Asking the catalog from an AI assistant (MCP)](#15-asking-the-catalog-from-an-ai-assistant-mcp)
16. [Language, keyboard and accessibility](#16-language-keyboard-and-accessibility)
17. [Searching the catalog with the query language](#17-searching-the-catalog-with-the-query-language)
18. [My catalog dashboard](#18-my-catalog-dashboard)
19. [Data quality rules](#19-data-quality-rules)
20. [Reading quality: the Data quality tab and the failing records](#20-reading-quality-the-data-quality-tab-and-the-failing-records)
21. [Tickets and quality alerts](#21-tickets-and-quality-alerts)
22. [Volume and freshness watch](#22-volume-and-freshness-watch)
23. [The pipeline gate](#23-the-pipeline-gate)
24. [Automation rules](#24-automation-rules)
25. [Pushes to platforms](#25-pushes-to-platforms)
26. [Certification, onboarding approval, value profile and lineage suggestions](#26-certification-onboarding-approval-value-profile-and-lineage-suggestions)
27. [Usage analytics](#27-usage-analytics)
28. [Planned structure changes](#28-planned-structure-changes)
29. [Moving the catalog's configuration to another environment](#29-moving-the-catalogs-configuration-to-another-environment)

---

## 1. What the catalog does

The catalog answers three questions without a ticket: **where is the data** I need, **can I trust it** and what depends on
it, and **how do I get access**. It lives inside ON EBX, so everything it shows is EBX data with EBX permissions, history
and workflows.

It is *active*: it does not wait for someone to document it.

| It… | How | You see it in |
|---|---|---|
| inventories tables, views, dashboards and their columns | scans each source through the ebx-connectors module | the explorers, the record forms |
| profiles supported columns on demand or on a configured schedule | row counts, null rates, distinct values, compared with previous profiles | the *Health* column, drift alerts |
| draws lineage, column by column | events from dbt, Airflow, Spark, Power BI and from the Connectors flows themselves, plus the platforms' own lineage | the *Lineage* tab, impact in alerts |
| finds personal and payment data | patterns on sampled values and column names, values erased afterwards | tag suggestions, sensitivity |
| warns the right people | an alert lists what breaks downstream and who owns it, and goes to Slack or Teams | the *Alerts* table and your chat channel |
| opens access | a request, an approval in the EBX inbox, the `GRANT` run on the source, the `REVOKE` at expiry | the marketplace, the inbox, *Access requests* |

## 2. Getting there: the Data Catalog perspective

Select the catalog perspective, **Data Catalog** (**Data Catalogue** in French; a perspective installed before 1.6.0 keeps its
name, **Data marketplace**), using the
*Select perspective* icon at the top right. Menu names and visibility depend on configuration and permissions. Core sections are:

| Section | Items | For |
|---|---|---|
| **Marketplace** | Home, Data marketplace, Data products (the product explorer), Business glossary, My favorites | everyone looking for data |
| **Catalog** | Assets, Columns, Lineage edges, Sources, Domains | understanding the estate; *Assets* and *Sources* open the explorers |
| **Governance** | Access requests, Tag suggestions, Alerts, Tags, Profile snapshots | stewards, owners, administrators |
| **Pipelines** | Jobs, Runs | what moves the data |
| **Data quality** | Data quality rules, tickets, scorecards, rule templates, dimensions, rule runs, Volume and freshness readings, Usage analytics, Automation rules, Automation log, Pushes to platforms, Pipeline gate checks | stewards who measure and follow quality (sections 19 to 25, 27) |
| **Settings** | Governance settings, Tagging settings, Trust and data quality settings… | administrators |

![The Data Catalog perspective, marketplace open](img/marketplace.png)

> **No perspective in the selector?** An administrator grants it per profile: Administration › DataMarketplace › Actions ›
> Permissions.
>
> **A screen says "Access denied … requires the data catalog right …"?** Your roles hold no catalog right, or a narrower one:
> see [section 14](#14-who-can-do-what-the-catalog-rights). The message names the right and the role that has it by default.

### 2.1 Home dashboard

Open **Marketplace › Home**. The dashboard contains a source/scan-health donut, asset/product/glossary/source counts,
trusted and recently discovered assets, recent scan activity, and **Open my inbox**.

- **Find an asset in this dashboard** filters only the displayed recent/trusted assets. Use **Browse marketplace** for broader discovery.
- Counts are session-visible metadata. A table of up to 500 records is read whole; a larger one is counted by the catalog
  engine (record-level access rules are not applied to that figure) and a note above the figures says so. A `500+` value
  is a lower bound, not a catalog total. On a large catalog the trusted assets are ranked among the most-read ones, as a
  note explains.
- **My favorites** lists the sources, assets and data products you pinned (section 5.1), newest first, with a link to the
  full list.
- Scan health means the latest observed scan outcome, not a live connector-health probe. Inactive sources are separate from scan outcomes.
- Trust is the existing catalog score, not a user star rating. Recent discovery means first observed by the catalog, not last edited by a person.
- The inbox opens the inbox action of the current perspective when available; an unavailable task count is not zero tasks.

Use dashboard links rather than copying numeric `/action/…` IDs between deployments. Those IDs are deployment-specific.

### 2.2 Essential asset columns

**Catalog › Asset table** uses the **CatalogAssetEssentials** view: business name, source, kind, domain, data owner, status,
trust score, sensitivity, row count and last seen. Additional harvested metadata has not been deleted; use the record form
or another permitted table view to inspect it. A blank owner/domain is missing documentation, not a failed scan by itself.

## 3. Finding data: the marketplace

**Marketplace › Data marketplace** shows the **data products** first, then every asset grouped by **domain**.

**Search with your own words.** The search box looks at names, descriptions, owners, sources, domains, tags, column names
**and the glossary**: typing *chiffre d'affaires* finds the *Revenue KPIs* product and the revenue views, because the glossary
term *Net revenue* lists it as a synonym and is linked to their columns. The result count updates as you type.

![Searching with a business word](img/marketplace-search.png)

**Narrow and sort.** The *Kind* chips keep data products, tables, views, dashboards or other assets; the *Domain* chips keep one
domain. Each row of chips stays on one line and scrolls sideways when there are many. Sort by **trust**, **popularity** (queries
over 30 days, when the platform reports them), **name** or **recent** activity.

**Read a card.** Kind, **trust score** (green from 75, amber from 50, red below), name and qualified name, description, domain,
owner, refresh frequency and service level, number of member assets or columns, sensitivity, drift and tag chips.
Supported source logos identify platforms such as Salesforce, PostgreSQL and SharePoint; data products use neutral product icons.

- **Open** shows the record form (section 4).
- **Request access** opens the request dialog (section 6). On a data product, the dialog also asks which **output port**
  (channel) you want: the EBX one by default, or a published copy such as a Snowflake schema (section 9.2).

**A large catalog.** The marketplace draws the first window of each list (300 cards by default) and says so with the
counts ("300 of 12,480 shown"); **Show more** adds the next window, and the search reaches the whole catalog on the
server, not only the cards on screen. Vocabulary tables read only in part (more than 2,000 rows) are named on the page:
nothing is cut silently.

**The trust score** is computed, never typed. It adds four blocks and tells a steward what to improve:

| Block | Points |
|---|---|
| Documentation | description 10 · owner 10 · at least half of the columns described 10 |
| Freshness | seen by a scan within 2 days 15 · refreshed on time 10 (5 when no refresh frequency is declared, if the table was seen or refreshed within 2 days) |
| Quality | profiled within 7 days 10 · no column in drift 15 · status active 5 |
| Governance | domain 5 · steward 5 · a sensitivity or a tag on a column 5 |

A data product's score is the average of its assets, minus 10 without a description and minus 10 without an owner.

## 4. Understanding an asset: the record form

Opening an asset shows one form organised in tabs. Every table of the catalog has its own version of this form (sources,
columns, jobs, alerts, products…); the fields are EBX's own, so validation, permissions, history and Save / Revert work as
everywhere else.

**Main.** A band with the kind, the business name, the qualified name, the status and the trust score, then a strip of
counters computed from the catalog:

| Counter | Meaning |
|---|---|
| columns · rows | from the last scan |
| reads / 30 d | queries reported by the platform |
| upstream edges · downstream edges | lineage links arriving and leaving |
| columns in drift | columns whose last daily profile moved abnormally |
| pending requests · open alerts | governance waiting on this asset |

Below, the fields grouped in panels: *Identity*, *Documentation* (business name, description, domain), *People* (data owner,
data steward, technical expert), *Service level* (refresh frequency, SLA), *Health and classification*, *Technical*.

![An asset record: band, counters and panels](img/asset-main.png)

**Columns.** One line per column: type (and the previous type when it changed), glossary term, classification tags, null rate,
distinct values, and a **health sparkline** of the null rate over the last 14 daily profiles — an amber bar is a drift day.
Hover a bar for the date and the rate. The counters above the table say how many columns are classified, have suggestions to
review, or are in drift.

**How fresh are these figures?** A bar above the columns gives three dates, which do not mean the same thing:

| Date | Means | Changes when |
|---|---|---|
| last profiled | the null rates, distinct counts and sparklines were measured, followed by how: *exact* (counted by the source on every row), *sampled* (ON EBX read every record) or *estimated* (ON EBX read part of the records; the figures carry ≈) | the profile of the source runs (usually once a day, when an administrator scheduled it) |
| last seen by a scan | the table and its columns were found in the source | the scan runs |
| last refreshed at the source | the **data** itself was reloaded | a pipeline that loads it reports a successful run: dbt, Airflow, Spark, a Power BI refresh, a Connectors publication. *Unknown* when no tool reports it |

The minimum, maximum and mean of a column are stored only for numeric and date columns, and only people with the steward right or more see them (and the sampled values of a column, when sample erasure is switched off): a text column never shows its smallest or largest value, because that would be a real piece of data.

Nothing here is measured continuously: the catalog knows what the last run told it. **Re-profile this table** measures the
table again now: it opens the run screen of the Connectors module with the profile of this source selected and limited to
this table, *Simulate only* unticked — check, then click **Run**; the report lists one line per column and the tab shows the
new figures when you reopen the asset. Profiling the same table twice the same day replaces that day's figures, it does not add
a day. The button is absent for a source that cannot be profiled (a Power BI tenant, a source without connector). The trust
score needs no action: it is recomputed every time it is shown.

![The Columns tab with the health sparklines](img/asset-columns.png)

**Lineage.** Upstream on the left, the asset in the middle, downstream on the right, then an **impact summary** (what would be
touched, directly or through several hops, and who owns it) and the list of links with their transformation, the job that
reported them and their origin (*OpenLineage*, *Platform*, *dbt*, *Manual*).

![The Lineage tab](img/asset-lineage.png)

**Access requests** and **Alerts** list the requests made on this asset and the alerts raised on it, most recent first.

> Opened from an explorer, the form's **Close** button brings you back to the explorer page you came from.

### 4.1 End-to-end lineage and field mappings

Open **End-to-end lineage** on the asset. It holds three sub-views of the same recorded relationships — **Journey view**,
**Radial view** and **Attribute view** — none of which is a complete enterprise graph or proof that a pipeline executed
successfully. All three load the nearest assets first and fetch the rest on request, so they stay usable on an asset with
hundreds of neighbours.
They are open to every user who can read the asset, not only to administrators: each view shows the assets, columns and
links your own EBX permissions let you read, and counts only those.

**Journey view.** The asset with its nearest upstream and downstream assets (25 each, most linked first), one link per pair
of tables. A card that has more neighbours says so (**◂ N more upstream**, **N more downstream ▸**): select it to load the next
ones, from that card outward, as far as you need. The fields of a table are loaded when you open it.

1. Choose **Both directions**, **Upstream**, or **Downstream**.
2. Enable **Show field lineage** and expand an individual table, or use **Expand tables**. The first 20 mapped fields are shown;
   use the table's additional-fields control when more are available. Unmapped fields are not included.
3. Select a field to trace connected fields. Enable **Show transformations** to show transformation cards between revealed
   field pairs. Select a connection to read its job, full transformation and annotation in the details area.
4. Use **Fit graph**, **Zoom**, and scrolling to navigate; **Clear selection** removes highlighting. **Graph / details** switches presentation.
5. Use **Expand pane** to enlarge just the lineage pane; **Restore pane** or Escape returns it to the form.
6. Use **Collapse tables** when the field-level display becomes crowded.

Solid connections are observed/reported, dashed are declared, dotted are inferred, and dash-dot (grey) indicates unknown
origin; each link's label also names its origin, so nothing depends on colour alone. Layers show dependency distance, not
assumed pipeline stages. Missing links mean no relationship was recorded. The graph works with the keyboard
(section 16).

**Attribute view.** The asset attribute by attribute: who feeds each one, and who consumes it. The asset and its attributes
sit in the middle, each with the number of columns feeding it (green) and consuming it (blue); the systems that feed the asset
are on the left, those that consume it on the right, linked to the attributes they touch.

- Select an **attribute**: the systems concerned show the exact column and the recorded transformation, to be read left to
  right (source column → attribute → target column).
- Select a **system**: the attributes it touches show its column and transformation; for a source, lighter links on the other
  side show where those attributes go next.
- **Show** narrows the list: *Fed and consumed*, *Fed, never consumed*, *Consumed, no source*, *Without lineage*, *Every attribute*.
- The 12 most linked systems of each side are drawn; **+ N more** adds the next ones. A system hidden this way comes back by
  itself when it concerns the selection. Beyond 150 attributes, **Show the next 150** continues the list.

**Radial view.** The asset as a hub, the systems that feed it (sources) and consume it (targets) in orbit around it.
The hub lists the **attributes of the asset by group** (Identification, Address, Legal information… — or one by one when the
columns are not grouped), each with the number of columns feeding it (green) and consuming it (blue). Each system card names
the attributes it touches.

- Select a **group** in the hub: the systems that feed or consume its attributes stay lit, the others fade, and the side
  panel lists its attributes; select one **attribute** there to keep only the systems of that attribute.
- Select a **system**: the side panel lists its field mappings with the asset, with their transformations.
- **Drag the empty canvas sideways to rotate** the orbit; cards never overlap, whatever the rotation or their number (they are
  spread over as many rings as needed and the picture is fitted to the pane). **+ / −** zooms, **Reset view** fits and
  straightens it again.
- The first systems of each direction are shown; the **+ N more** panels list the others and let you show them or drag them
  onto the canvas. **2 hops** adds a few neighbours of the systems shown. A link drawn dash-dot carries several origins.

**Show separate Lineage tab** reveals the retained direct-lineage view; hiding it does not delete lineage. That view is useful
for a smaller branch and mapping-style inspection of direct inputs, transformations and outputs.

A busy graph can still require zooming, selection or collapsing tables; enlargement does not simplify the relationships.

**Large inventories:** the current journey is bounded to six hops, 60 assets and 300 edges, with an active-edge scan ceiling of
5,000. Exceeding a bound shows a message rather than pretending a partial graph is complete. Use the direct Lineage tab or
open another asset to inspect a smaller neighborhood.

When opening a related asset, check the return context: after **Close**, the originating record/view should be restored.
If it returns to the generic table, record the starting asset, tab and route as a navigation defect.

### 4.2 Data preview

The **Data preview** tab shows the first 20 rows of a table, when you ask for them. It is a look at the data, not an export
and not a grant of access.

1. Open **Data preview** on the asset. Before any row is read, the tab lists what a preview would show: the columns that are
   **shown**, the columns that are **masked** with the reason of each group, and the columns EBX hides from you (counted, not
   named).
2. Click **Show the first rows**. Masked columns are folded away; **Show the masked columns** lists them, each cell reading
   *masked*.
3. **Table** shows the rows side by side; **One record at a time** shows one row with every column, which suits wide tables.
4. **Hide values (screen sharing)** replaces every value on the screen by dots. It only changes the display. **Clear** removes
   the rows from the page.

**Where the rows come from.**

- A table of this EBX repository is read by the catalog with **your own EBX permissions**: a table, a record or a field that
  EBX hides from you is not read. Every reader of the catalog (right CONSUME) can preview such a table.
- A table of another system is read at its source through the source's connection, by the Connectors module, with the
  connection's account. This is reserved to catalog administrators (right ADMINISTER) who are EBX administrators; other
  readers see what would be shown or masked, and the button stays off. It works for database (JDBC), Salesforce and EBX
  connections whose password is saved and whose columns were scanned.

**What is masked.** A column is shown only when it is classified **Public or Internal**, carries no tag of the personal-data
family, no tag whose sensitivity is Confidential or Restricted, no tag you cannot read, and has no such tag waiting for a
review. Anything else is masked on the server: the value never reaches your browser. A table read at its source is masked as a
whole when the table itself is not classified Public or Internal. When no column can be shown, nothing is read at all.

| The tab says | What to do |
|---|---|
| Not classified yet | A steward classifies the column Public or Internal on the **Columns** tab, or with **Classify columns…**. |
| Classified Confidential / Restricted, Personal data, Sensitive tag | Nothing: the preview never shows it. Request access to the table to read it at its source. |
| Sensitive tag waiting for review | Decide the suggestion in **Tag review**. |
| Protected table | Classify the table and its columns; a table read at its source is masked as a whole until then. |
| File, picture or group | Not a simple value: open the record in its own application. |

**What the preview guarantees.** At most 20 rows, always the first ones (there is no next page, so the preview cannot be used
to walk through a table); a value is cut at 256 characters; a foreign key shows its raw key, not the label of the record it
points to; nothing is stored, cached or sent to a language model; each preview that reads rows writes one line to the server
log (who, which table, how many rows and columns, never a value). Do not change a classification merely to get an unmasked
preview.

**A table read at its source.** The Connectors module applies its own limits to what it reads: 20 rows, 200 fields,
256 characters per value and 64 KiB of rows in all, so the sample can be shorter. It checks the source and what may be shown
again after the read. A field of an EBX group read that way may not match a catalog column and is then left out. That the
connection's account can read a table does not mean that you are entitled to its data at the source.

### 4.3 What each enrichment action populates

| Action | Expected result | Does not imply |
|---|---|---|
| Scan | Discovered assets/columns, types and source metadata | A profile, business definition or classification for every field |
| Re-profile | Supported null/distinct and other profile statistics; profile time and history | Glossary assignment or AI classification |
| Metadata/sample rules | Matching tag suggestions; configured sample regex rules may auto-apply | Every field must match or become Public |
| Accept tag suggestions | Column tags and associated sensitivity changes | Glossary terms |
| Accept glossary proposals | Linked approved term or newly created linked DRAFT term; a business name if previously empty | Sensitivity tagging or approval of a draft term |

After a write, reopen the asset and verify the relevant column. A completion message alone is not evidence that every
possible field was populated. Estimated EBX profile values and persisted profile-history dates may be different displays;
read the explanatory banner and the actual run report.

## 5. Browsing the estate: the asset, source and product explorers

**Catalog › Assets** opens the **asset explorer**: the whole inventory, every status, grouped by source.

![The asset explorer](img/asset-explorer.png)

- **Search** names, descriptions, owners, schemas, tags and column names.
- **Filters**: *Source* and *Kind* are always visible; **More filters** unfolds *Domain*, *Sensitivity*, *Status* and *Health*
  (in drift, unclassified, missing description or owner, not profiled, without domain). Its badge counts the active folded
  filters. Every chip shows how many assets it keeps.
- **Sort** by name, trust, columns, rows, last seen or popularity; switch between **cards** and a compact **list** (remembered).
- On a card: **Open** the record, or **Source** to jump to its source.
- **Table view** opens the native EBX table, for bulk editing or exports. It stays in the perspective the explorer runs in.
- The **star** on a card pins it to your favorites (section 5.1); the **Favorites** filter keeps only them.
- **Facets.** Every filter is a facet: its chips show how many items each value keeps *given the other filters chosen*, and
  combining two facets narrows the page. A data product facet ("Data product") keeps the member assets of one product —
  what **Browse N assets** on a product card selects for you.
- **Large inventories.** An explorer draws a window of its table (300 cards by default, `ebx.catalog.ui.windowRows`) and says
  how many are shown out of how many; **Show more** adds the next window, up to a maximum (1,500 by default) beyond which the
  page asks you to refine the search. The search box searches the whole table on the server, not only what is drawn.

**Catalog › Sources** opens the **source explorer**: one card per source with its platform and environment, whether it is
active, its counters (assets, columns, schemas, columns in drift), connector, owner, last scan and its status, the domains it
covers, and how many Connectors flows it has. **+ New source** (administrators) opens the guided creation of a source
(section 11).

![The source explorer](img/source-explorer.png)

Scan status is the recorded status, not a new connectivity test.

- **Browse N assets** opens the asset explorer filtered on that source.
- **Scan now** runs the source's scan flow immediately (section 11).
- **Open** shows the source record; its **Assets** tab lists what was found and its **Flows** tab lists the Connectors flows
  created for it, with *Edit* and *Run* links.

![A source record, Flows tab](img/source-flows.png)

**Marketplace › Data products** opens the **product explorer**, the page to manage data products, every status: key
figures on top (products, published, drafts, need attention, late publications, waiting requests) that filter the page when
clicked, cards grouped by domain with their status, trust, member assets, channels (output ports) and their freshness,
waiting access requests, owner and SLA, and **Simulate** / **Publish** on each port. **Browse N assets** opens the asset
explorer on the product's members; **N request(s) waiting** opens the access requests of the product. **New data product**
opens the guided creation (section 9.1).

### 5.1 Favorites

The star on a source, asset or product card of the explorers pins it; **Marketplace › My favorites** lists them (sources,
assets, products, newest first) and the Home page shows the latest eight. The cross on a favorite removes it. A favorite
gives no access: an item you may no longer read disappears from your list, and an item that no longer exists is removed
the next time you open it. You can pin up to 200 items. Favorites are personal: nobody else sees yours.

### 5.2 The model of a source

The **Model** tab of a source draws its tables as a diagram, as the last scan found them: one card per table with its
columns, their types, the primary key (**PK**) and the columns that point to another table (**FK**); the tables of a schema
are grouped in a box; a line runs from a column to the table it points to.

- **Relations.** A dashed line is a relation the source itself declares and the scan kept: the foreign keys of a database
  (whatever the columns are called, also to another schema), the foreign keys of an EBX repository, the reference fields of
  Salesforce. A dotted line is **deduced**: a column carries the name of the single-column key of exactly one other table
  (`ORDERS.CUSTOMER_ID` and `CUSTOMER.CUSTOMER_ID`), or is named after one other table followed by `id`. Deduced relations are
  a reading aid, not a fact of the source: untick **Deduced relations** to hide them. They are what the diagram has for a
  source that declares nothing, or whose scan does not read its declarations yet: a database without constraints, a warehouse
  (Snowflake, Databricks, BigQuery), files, topics. A declared relation is also written on the column: **Points to** on its
  form, `FK → table.column` on the asset's **Columns** tab.
- **Moving around.** Drag the background to move, a table's title to place it; **+** and **−** zoom (Ctrl + wheel too);
  **Fit** shows the whole model, **Tidy up** lays the tables out again, **Full screen** gives the diagram the whole window
  (Esc to leave). The small map at the bottom right shows where you are; click it to jump.
- **Finding.** The list on the left holds the tables of the schemas drawn; type in the search box to find a table or a column,
  click it to centre the diagram on it. A table shows its first twelve columns (keys and linked columns first); **+ n more
  columns** opens it, **Keys only** reduces every table to its keys.
- **A large source.** A source of at most 40 tables is drawn whole. A larger one starts with its largest schema: tick the
  schemas to draw in the list (80 tables at most at a time). A relation to a table of a schema that is not drawn is listed on
  the right, with **Show schema**.
- **Details.** Click a table or a column: the panel on the right shows what the catalog knows of it (business name,
  description, type, sensitivity, glossary term, rows), its relations, and **Open the asset**.

The diagram is read-only and shows what you may read in the catalog: an asset or a column hidden from you is not drawn.
Positions are not kept: the diagram is laid out again each time it is opened.

Tables and columns planned on the source and not built yet (section 28) are drawn too: a planned table as a dashed card marked
**planned · #n** (the change), a planned column of an existing table in italics with a **+**, a planned reference as a dashed
purple line. A steward plans new ones with **Plan tables or columns on this source…** above the diagram.

## 6. Requesting access

1. In the marketplace, on the card of the asset or product, click **Request access**.
2. Fill in the dialog: **Requester** (your identifier, pre-filled), **Purpose** (analysis, reporting, machine learning, operations, audit, other), **Reason** and **Duration (days)**, then
   **Send the access request**. The page confirms "Access request #N sent to the data owner".

   ![The access request dialog](img/marketplace-request.png)

3. The reviewer finds the task **Review the access request** in the EBX inbox (*Workflow › Inbox*). It shows the requester, the
   database account derived from it (`marie.martin@corp.example` gives `MARIE_MARTIN`), the asset, the purpose and the reason.
   **Approve**, or **Refuse** with a comment.
4. On approval the catalog runs the source's grant statement through Connectors (for instance `GRANT SELECT ON FINANCE.REVENUE
   TO MARIE_MARTIN`). The request becomes **Granted**, with the date access was opened and the date it will be revoked.
5. At the end of the duration, the scheduled revocation runs the source's revoke statement and the request becomes **Revoked**.

**Who receives the decision.** The data owner of the asset (else of its data product, else of its domain) decides. An
owner with an EBX account or role gets the inbox task; an owner without EBX access is represented by the **governance
profile**, whose task reads "on behalf of …". When the administrator has switched **approval links** on (Governance
settings) and the owner has an e-mail, the request waits instead for the owner's answer through a **signed approval
link**: a member of the governance team reads the link from the request (it is never posted in a chat channel or stored)
and sends it to the owner privately. The link opens a page showing the request, in English or French, with **Approve**
and **Refuse** (a refusal needs a comment). It works once, expires after the configured number of days, and stops working
if approval links are switched off; meanwhile the governance team can still record the owner's answer for them.

**Governance › Access requests** keeps the history of every request:

| Status | Meaning |
|---|---|
| Pending approval | waiting for the reviewer |
| Approved | approved, the grant is being executed |
| Granted (access open) | access open on the source until the revoke date |
| Grant failed | the grant could not run: the decision comment holds the connector's report |
| Rejected | refused, with the reviewer's comment |
| Revoked | access closed by the scheduled revocation |
| Expired | the request lapsed without an open access |

![An access request record](img/access-request.png)

## 7. Classifying data: tags and suggestions

Classification runs when requested or when a configured sampling flow runs; merely opening a record does not start it.
The sample-based path compares bounded samples with tag **detection patterns** (email, phone, IBAN, payment card, French
social security number, IP address…) and configured dictionaries/name hints. Sampling and AI sample handling are separate
from the Data preview tab; review Tagging settings before sending any values to a language model.

- When a pattern matches most values and the tag is marked **auto apply** (email, IP address), the tag is applied at once.
- Otherwise the catalog writes a **tag suggestion** for a steward, with its origin (*Pattern on sampled values*, *Column name*, *Language model* or *Manual*), a confidence and masked
  evidence ("100 % of 67 sampled values match the pattern; e.g. u\*\*\*@e\*\*\*.\*\*m").

**Reviewing suggestions.** Open **Governance › Tag suggestions**, filter on *Pending review*, open one and set its status to
**Accepted** (or **Rejected**), then save. Tags applied without review show as *Applied automatically*.

![Tag suggestions waiting for review](img/tag-suggestions.png)

Accepting applies the tag to the column, adds the *Personal data (GDPR)* umbrella tag for personal data, raises the column's
sensitivity to the tag's, and raises the asset's sensitivity to the highest of its columns. The marketplace card and the
**Columns** tab show it immediately.

![Classification on the Columns tab of MARKETING.LEAD](img/asset-lead-columns.png)

**Tags are configuration.** **Governance › Tags** holds each tag's family, sensitivity (*Public*, *Internal*, *Confidential*,
*Restricted*), detection pattern, threshold and auto-apply flag. Adding a tag such as *SAP personnel number* with its pattern
is one record, no code.

### 7.1 Run rules from an asset

1. Open the asset's **Columns** tab, then **Review tag suggestions** to open its review page.
2. Under **Rule-based classification**, choose **Run metadata rules**. This uses configured name hints and conservative
   reference-data rules without calling the source or AI. It examines up to 200 readable columns and 1,000 active tags.
3. Read the per-column outcomes. A proposed match is pending review; unmatched, already-pending or previously rejected
   columns need not generate new suggestions. Reference-data rules cover selected country/currency/language/code names,
   not every possible business field or generic nested `Name`.
4. To inspect values against regex/dictionaries instead, use **Run sample-based rules (regex and dictionaries)** and review
   the source flow's result. That action is different from metadata-only rules and may read source values.
5. Select pending tag rows individually, or **All pending** / **Pending 80% or more**, then **Accept selected** or **Reject selected**.
   Add a review comment when useful. Verify the saved outcome and reopen the asset's Columns tab.

**Accept selected** is disabled when no tag rows are selected. It does not accept glossary proposals displayed above it.
Configured dictionary matches remain review-only. A confidence or match percentage is evidence for review, not a guarantee
of correct classification. Zero matches is a legitimate outcome and must not silently classify unknown fields as safe.

### 7.2 AI sensitivity-tag suggestions

Use the configured LLM connector and the review page's **Ask the model** action for tag suggestions. Choose untagged/pending-free
columns or all active columns as appropriate. The UI reports the model, eligible columns and result; inspect it rather than
assuming every column received a tag. Apply proposals through the tag selection controls described above.

**The model works in the background.** A pass makes one call per batch of 20 columns and a call can take up to two
minutes: the page no longer freezes. It shows "Asking the language model: call 2 of 5 (34 s)" and a **Cancel** button, and
refreshes itself until the proposals arrive. Keep the page open: leaving it does not stop the job, but its proposals are
then lost (a preview writes nothing). **Cancel** stops the job at once while it waits, otherwise after the call in
progress, whose answer is dropped. Only one pass runs at a time for the whole catalog, so a job may first wait for
another one; you can have up to three jobs waiting or running.

An administrator configures the LLM connector used by tagging. When none is chosen in Tagging settings, the catalog uses
the default language-model connection set in the Connectors module (the evidence of its proposals names it); otherwise it uses
the one chosen. Credentials belong on that connector's Connection & configuration tab.

**Answer size.** Every pass needs answers of up to 4,096 tokens. When the chosen connection allows fewer (its `maxTokens`
property in Connectors, often 1,024), the page says so before calling the model, for instance "raise maxTokens of
connection OpenAI to at least 4096": ask a Connectors administrator to raise it on the connection, or choose another
connection. The same message appears in the background task's message, and when an answer was cut at that limit.

**Your Connectors rights.** The catalog asks the model under your own account: to run any language-model pass (tag
suggestions, field meanings, glossary suggestions, usage draft) you need the Connectors right **RUN** (role
`ConnectorsOperator`) in addition to the catalog right. Without it the page answers "your account needs the Connectors right
RUN (role ConnectorsOperator)". Save configuration before testing it. The tagging
sample mode can be none, masked or raw according to settings: do not assume the tag model receives metadata only. In the default
**masked** mode no real letter or digit of a value leaves EBX, only its shape: its length, a for a lower-case letter, A for an upper-case
letter, 9 for a digit, and the separators (space, `@`, `.`, `-`, `+`, `_`, `/`...) as they are, so `06 12 34 56 78` is sent as
`99 99 99 99 99` and `user42@example.fr` as `aaaa99@aaaaaaa.aa`. Use approved
data and organizational policy before enabling sample transmission. Never paste API keys into asset descriptions or screenshots.

### 7.3 AI field meanings and glossary terms

This is a **separate operation from sensitivity tagging**:

1. On the asset review page, find **Semantic classification & glossary** and click **Suggest field meanings & glossary terms**.
   Like the tag pass, it runs in the background with a progress line and a **Cancel** button.
2. Review proposed meaning, definition, glossary match or proposed draft, score and reason. This action sends metadata only,
   not sample values. It handles up to 50 columns and up to 30 lexical candidates from the first 500 readable approved terms;
   a missing match does not prove the glossary lacks that concept.
3. Use the colored **Accept & link term** for an approved match, or **Accept & link draft** to create and associate a new draft.
   **Accept all glossary proposals (N)** applies all remaining applicable proposals together. Any conflict cancels that batch.
4. Wait for the **Saved** confirmation, return to the asset, and refresh/reopen **Columns**. Verify the glossary association.
   Newly created terms show **DRAFT** and still require governance approval; acceptance here is not term approval.

Existing business names are preserved (a blank one can be filled). Existing glossary associations are not silently replaced.
Changed metadata, insufficient write permissions, or a term no longer approved can prevent saving; regenerate proposals after
resolving the issue. Generating suggestions alone does not persist associations. Glossary acceptance does not change tags,
sensitivity, or preview masking. Review uncertain or rejected responses rather than forcing acceptance.

## 8. Alerts: type changes and drift

The catalog raises an **alert** in two situations:

- **Type change** — a scan finds that a column changed type (`DECIMAL` became `VARCHAR`). The alert walks the lineage
  downstream, up to four hops, and lists what may break with its owner; it is **Critical** when something is downstream.
- **Drift** — a daily profile moves abnormally compared with the previous day and the average of the last seven: a null rate
  that jumps by at least 5 points *and* triples, a row count that halves or triples, a distinct count that changes threefold, a
  mean that shifts by half.

Each alert is sent to the team's chat channel (Slack or Microsoft Teams) with its title, its message and its recipients: the
owners, stewards and experts of the impacted assets, not a mailing list.

**Governance › Alerts** lists them with their kind, severity, asset, column and status.

![The Alerts table](img/alerts.png)

| Status | Meaning |
|---|---|
| New | just created |
| Dispatched (workflow launched) | handed to the sending workflow |
| Sent | delivered to the chat channel |
| Sending failed | the chat webhook refused or did not answer |
| Acknowledged | someone took it in charge: set it by hand once handled |

![A type-change alert with its impact](img/alert-record.png)

> **An alert stays *Dispatched* or turns *Sending failed*?** The chat webhook did not answer. An administrator checks the `ChatWebhook` connector's URL,
> then replays the step of the *CatalogAlertDispatch* workflow.

## 9. Glossary, domains and data products

**Glossary terms** (Marketplace › Glossary terms) hold one approved definition per business term, with its **synonyms**, its
domain and its owner. Linking a column to a term is what makes the marketplace search understand business words: the steward
links once, everybody finds. A term's **Columns** tab lists the columns that use it.
The default **Business glossary** view presents terms as a searchable A–Z dictionary. Use the alphabet rail, status filter,
or definition search; results are loaded in bounded pages. **Card** / **Table** at the top switches the same terms to a table
(term, definition, owner, domain, synonyms); the page remembers your choice for your EBX user. **Table view** (the native EBX
table) remains available for technical administration.
Each card has **Edit**. Administrators with form write permission open the standard EBX form directly; other users see
**Request edit**, which opens the registered native `GlossaryEdit` workflow-invocation service. Configure the published
edit-item workflow with `ebx.catalog.glossaryEditWorkflow`; the service passes the term's dataspace, dataset, predicate,
code and label to the workflow and fails closed with a clear message when no publication is configured.
The glossary also contains lifecycle-draft terms: a linked AI-assisted draft is visibly marked **Lifecycle: draft**. This
catalog status is not itself proof that the record is in an EBX child dataspace or workflow draft.
See [AI field meanings and glossary terms](#73-ai-field-meanings-and-glossary-terms) for creation and acceptance.

![A glossary term and its linked columns](img/term-record.png)

**Domains** (Catalog › Domains) group assets, products and terms by business area; each domain record lists its **Assets**,
**Products** and **Terms**.

**Data products** (Marketplace › Data products) are what the marketplace offers first: a name, a description, a domain, an
owner and a technical expert, the **member assets**, a refresh frequency and a service level, a status (*Draft*, *Published*,
*Deprecated*) and a trust score computed from the members. Consumers request access to a product like to an asset.

![A data product record](img/product-record.png)

### 9.1 Creating a data product: the wizard

**New data product** (product explorer, or the toolbar of the Data products table) opens a five-step wizard; nothing is
saved before the last step:

1. **Identity** — name, code (proposed from the name and checked as you type), domain, description, documentation link.
   Only the name and the code are required.
2. **Member assets** — the active assets with their source, kind and trust score; search, source filter, "domain of the
   product only", "selected only". The basket shows the average trust of the selection.
3. **Ownership and service** — data owner (the domain's owner is proposed), technical expert, refresh frequency, SLA, tags.
4. **Channels** — the EBX channel is announced as soon as a selected asset lives in EBX; you may propose one more channel
   towards a platform (target source, schema, maximum lag).
5. **Review and create** — a summary and a checklist whose points lead back to their step; the product is created as
   **Draft**, or **Published** when it has a description, a data owner and at least one asset.

The server checks everything again on **Create**; a refusal reopens the step concerned with what you typed. **Use the
standard form** (top right) switches to EBX's own form, keeping what you typed as a draft if you wish. The wizard needs the
catalog right OWN.

### 9.2 Output ports, publication and data contracts

A product is offered through **output ports**, one per channel: the EBX data itself (the *native* port, created
automatically) or a published copy, for instance a Snowflake schema. The product form's **Output ports** tab lists them
with their status, freshness (*on time*, *late*, *never run*) and last publication; **Simulate** shows what a publication
would do, **Publish** runs it (catalog right OWN and write access to the port). A copy cut at the port's row cap is marked
**TRUNCATED**: the target then holds a partial copy. Each port carries an **ODCS data contract**, built from the catalog when
you open it (link "ODCS data contract" on the product form, or the MCP tool `get_contract`): fields with their types, keys,
business names, definitions, glossary terms, classification and tags, SLA, team and usage guidance.

### 9.3 Usage guidance

**How to use it** on the product form holds the business questions the product answers and its limits, with a status
(*none yet*, *draft, to be checked*, *checked by the owner*). When both are empty, the owner (or the governance profile)
can click **Draft it with the language model**: the model reads the product's tables, columns and glossary terms (metadata
only) and writes a draft for the owner to check. It runs in the background: the page shows the seconds elapsed and a
**Cancel** button, and reloads when the draft is written. A person's text is never replaced.

## 10. Pipelines: jobs, runs and lineage

**Pipelines › Jobs** lists what moves data between systems, as reported by the tools that run it: dbt models, Airflow tasks,
Spark jobs, Power BI refreshes, and the **Connectors flows** of ON EBX itself. Each job shows its orchestrator, its last run and
its status; a failed run keeps its error message. **Pipelines › Runs** lists every execution.

![The Jobs table](img/jobs.png)

A job record's **Runs** tab lists its executions and its **Lineage edges** tab the column links it produces.

![A job record: the publication of the Companies master data](img/job-record.png)

**Flows declared in Connectors document themselves.** When an administrator has declared an OpenLineage sink in the Connectors
module (a connector of type `openlineage` pointing at the catalog), every run of an **outbound mapping** — a publication of EBX
master data to a warehouse, a CRM or a topic — is described here automatically: the job, the run with its counts, the target
table (created in the catalog when it is new), and one lineage link per mapping rule. Nobody has to document the flow: the
EBX table's **Lineage** tab shows its new downstream consumer after the first run.

![Lineage of the Companies master data after a publication](img/companies-lineage.png)

## 11. Adding a source

*For administrators.* A **source** is a system the catalog inventories. **Catalog › New source**, or **+ New source** in the
source explorer, opens the guided creation in four steps:

1. **Connection.** One card per connection of the Connectors module: its type, name, identifier and host (never its
   credentials, which stay on the connection). The connections the catalog knows how to scan come first; the others (a REST
   API, for instance) are shown on request. A card says when the connection is inactive and when it is already the connection
   of another source. The connection is not there? **Create a connection** opens the Connectors connection catalog in another
   tab; come back and **Refresh the list**: what you typed is kept. A source can also be created **without connection**: it is
   then known only from the lineage events that name it. Or **from an OpenLineage file** (no connection either): choose a file of
   OpenLineage events (a JSON array, `{"events": [...]}` or one event per line, as Airflow, Spark, dbt or a Marquez export write
   them, 200 MB at most); the page reads it in your browser and says what it holds (events, jobs, tables per namespace, columns
   given by a schema). The file is not sent with the form: it waits in your browser (a day at most) until the source exists.
2. **Description.** Name, identifier, platform, environment, owner, description. The name, the identifier and the platform are
   proposed from the connection. The identifier (capital letters, digits and underscores, starting with a letter) names the
   source in its flows and in the keys of its assets: it cannot be changed afterwards.
3. **Scope.** What to inventory: schemas (or Power BI workspaces, or EBX dataspaces, the label follows the platform), the
   lineage namespace if pipelines report lineage for this system, and, for a connection that can run statements, the grant and
   revoke statements of the access requests. Everything is optional.
4. **Review.** What will be created, and the flows the catalog will most likely create for this type of connection.

For a source filled from a file, step 3 lists the namespaces of the file: the namespace in the field is the one whose tables
the source takes (required; the most frequent one is proposed, with a name, an identifier and a platform drawn from it). The
tables of the file's other namespaces go to a source of their own (`OL_<namespace>`), as any lineage event does. The page that
follows imports the file (`POST /rest/v1/openlineage`, 500 events per call, with your rights: you need the right to write
lineage) and sums up what was added: tables, columns, lineage links, runs, other sources created, refused events. What the file
gives: the tables and views its jobs read or write, their columns and types, table- and column-level lineage, the jobs and their
last run, a table's description (`documentation` facet) and owner (`ownership` facet: a person of the catalog by code or e-mail)
when the catalog holds none. What it does not give: tables no job touches, values (so no profile, no sample, no tag suggestion,
no preview), access statements, and column descriptions (a column's description is how the catalog tells a column named only by
lineage from a scanned one). A file is a picture: to keep the lineage current, have the pipelines send their events to that
same route. When the file is no longer in the browser (another browser, more than a day), the page asks for it again.

The page that follows lists the flows really created and offers **Run the first scan**. **Use the standard form** opens EBX's own
creation form at any step; **Catalog › Sources**, **Table view**, then **+** still works. The fields:

| Field | Content |
|---|---|
| Identifier, label, description | how the source is named everywhere |
| Platform, environment | Snowflake, Databricks, PostgreSQL, EBX, BI…; production, test, development |
| Connector | the identifier of the Connectors connector that reaches the source (its credentials live there) |
| Schema filter | the schemas (or Power BI workspaces, or EBX dataspaces) to inventory; empty for all |
| Lineage namespace | how lineage events name this source (`snowflake://account/DB`), so their links land on its assets |
| Grant / revoke statements | the SQL run to open and close access, with `${asset}` and `${user}` placeholders |

**Saving creates the flows.** Creating or editing flows needs the Connectors right **MANAGE** (role `ConnectorsDesigner`,
which includes RUN): without it the source is saved, its Flows tab names the missing right, and the module creates the
flows at its next start. The catalog writes the Connectors flows the source needs and never recreates them afterwards, so
they can be customised: *Catalog scan* (tables and columns), *Catalog profile*, *Catalog sample*, and depending on the platform
*Catalog usage* (popularity), *Catalog lineage* (the platform's own lineage), *Catalog jobs* (Power BI refreshes), *Catalog
access grant* and *Catalog access revoke* when the statements are set. The source record's **Flows** tab lists them.

**First scan.** On the page that follows the guided creation, **Run the first scan**; from the source explorer, **Scan now**; or from the **Flows** tab, **Run** on each flow.

**Keeping it fresh.** The catalog does not poll the sources by itself: a flow runs when someone clicks **Run**, when a script
calls it, or when the **task scheduler** starts it. What *is* automatic is everything that follows a run — drift detection after a
profile, classification after a sample, impact alerts after a scan, the last refresh of a table as soon as a pipeline reports a
successful run, and the trust score, recomputed every time it is shown. So an administrator creates, in Administration › Task
scheduler, one task of class `com.on.ebx.connect.ebx.scheduler.ConnectorScheduledTask` per flow:

| Task | connector | operation | dataspace / dataset | table path | maxRecords | When |
|---|---|---|---|---|---|---|
| Scan | the source's connector | `catalog` | `DataCatalog` / `DataCatalog` | `/root/Asset` | 10000 | every night |
| Profile | same | `profile` | same | `/root/ProfileSnapshot` | 10000 | every night, after the scan |
| Sample | same | `sample` | same | `/root/ColumnSample` | 10000 | every week |

`maxRecords` counts columns for the profile and the sample: leave it at 100 and a source stops after 100 columns. Profiling more
than once a day brings nothing — the day's figures are replaced, not added. An optional `inputs` parameter
(`tables=SALES.ORDERS,SALES.CUSTOMER`) limits a task to some tables.

**Which credentials?** They are entered on the connector, not on the source. The connector's **Connection & configuration** tab
says which fields the chosen authentication needs and where to find the values.

## 12. Quick reference

| I want to… | Go to |
|---|---|
| find data by a business word | Marketplace › Data marketplace, search box |
| know if I can trust a table | its card's trust score; *Main* tab counters; *Columns* health sparklines |
| know how fresh a table's figures are | the asset's *Columns* tab, bar above the columns (profiled · seen · refreshed) |
| measure a table again now | the asset's *Columns* tab › **Re-profile this table**, then **Run** |
| keep every source measured every day | Administration › Task scheduler, one task per flow (section 11, *Keeping it fresh*) |
| know what breaks if a column changes | the asset's *Lineage* tab, impact summary |
| get access | the card's **Request access**, then wait for *Granted* in Governance › Access requests |
| approve a request | Workflow › Inbox, task *Review the access request* |
| review classification | Governance › Tag suggestions, filter *Pending* |
| follow incidents | Governance › Alerts, and the team's chat channel |
| see what feeds or reads a table | Pipelines › Jobs; the asset's *Lineage* tab |
| see everything a source holds | Catalog › Sources › **Browse N assets** |
| add a system to the catalog | Catalog › **New source** (administrators, section 11) |
| create a data product | Marketplace › Data products › **New data product** (section 9.1) |
| publish a product to a platform | the product's *Output ports* tab › **Simulate**, then **Publish** |
| read a product's data contract | the product form, "ODCS data contract" link; MCP tool `get_contract` |
| keep items at hand | the star on explorer cards; Marketplace › My favorites |
| know why a screen is refused | the message names the missing right; section 14 |
| ask the catalog from an AI assistant | section 15 |
| search with filters (kind, domain, owner, lineage, quality…) | Marketplace › **Search** (section 17) |
| keep a search and follow its count | the search page, **Saved searches**; Marketplace › **My dashboard** (section 18) |
| know the quality of a table, a term, a product | its record form, tab **Data quality** (section 20) |
| add a quality rule to a column | Data quality › Data quality rules › **+**, or a rule template linked to a glossary term (section 19) |
| run quality rules now | select assets, columns, rules, templates or scorecards › Actions › Data quality › **Run quality rules** |
| see which records fail a rule | the rule's **Score** tab, or Actions › Data quality › **Download failing records** (section 20.3) |
| follow what must be fixed | Data quality › Data quality tickets (section 21) |
| answer a volume or freshness alert | select the alert › Actions › Data quality › **Expected (widen the range)** or **Real issue** (section 22) |
| stop a pipeline when the data is bad | the asset's field **Pipeline gate**; the pipeline calls `GET /rest/v1/gate` (section 23) |
| make the catalog react to an event | Data quality › Automation rules (section 24) |
| carry the classification to a platform | Actions › Catalog tools › **Prepare a push to the platform**; another steward approves (section 25) |
| certify an asset | select it › Actions › Catalog tools › **Certify** (section 26.1) |
| see how the catalog is used | Data quality › Usage analytics (section 27) |

**Where to look when something is wrong**: a source with a failed last scan shows it on its card in the source explorer, and
the *Synchronisation log* of the Connectors module has the connector's message; an alert stuck in *Dispatched* points at the
chat webhook; an access request in *Failed* carries the connector's report in its decision comment.

## 13. Troubleshooting and verifying saved results

### 13.1 Evidence checklist

For a repeatable test, record the perspective, asset ID/name, starting tab, action, expected fields, visible result and
timestamp. Capture before/after screenshots and then reopen the record for a persistence screenshot. Do not include API
keys, session tokens or sensitive sample values. A blank value should be recorded as expected, unsupported, not yet enriched,
or a defect—never filled merely to make a test look complete.

### 13.2 Common symptoms

| Symptom | Check / next step |
|---|---|
| Dashboard link opens a blank page or another perspective | Record the clicked tile and resulting URL; compare the corresponding sidebar destination. Do not reuse another deployment's numeric action ID. |
| Lineage tab seems missing | In End-to-end lineage, enable **Show separate Lineage tab**; it is hidden rather than deleted. |
| Journey is empty or over a limit | Check recorded edges and the displayed bound message; use direct lineage for a smaller branch. |
| Preview access denied | Check administrator session and catalog read permissions. An expired login requires signing in again. |
| Preview unavailable | Verify the asset's source, saved connector endpoint/authentication, supported connector and scanned columns. This message is not necessarily an authentication failure. |
| Every preview value is masked | Check Standard versus Mask all, asset and column sensitivities, protected/personal-data tags and source labels. Unknown classification remains masked; Internal alone should not force masking. |
| Re-profile ran but glossary/classification is blank | Profiling measures statistics; run and accept classification/glossary suggestions separately. Inspect run errors and refresh the asset. |
| AI returned zero tags | Inspect eligible columns, active tag vocabulary, model result and rejected entries. A country reference field need not match a personal-data tag. |
| Accept selected is disabled | Select pending **tag** rows. Glossary proposals have their own individual and Accept all controls. |
| Accepted glossary result does not appear | Look for Saved versus Not saved, reopen Columns, check DRAFT links, write permissions and changed/existing associations. |
| "Access denied … requires the data catalog right …" | Your roles lack that right: an EBX administrator adds a row in the table *Access rights* (section 14). |
| The model's progress line stays on "Waiting" | Another language-model pass is running for the catalog: yours starts after it. **Cancel** removes yours from the queue. |
| "The language-model job is no longer known" | EBX restarted, or the job ended more than 30 minutes ago: ask again. |
| "Raise maxTokens of connection X to at least 4096" | The language-model connection allows shorter answers than the catalog needs: a Connectors administrator raises the connection's `maxTokens` property, or an administrator chooses another connection in Tagging settings. No model was called. |
| "Your account needs the Connectors right RUN (role ConnectorsOperator)" / "MANAGE (role ConnectorsDesigner)" | Ask a Connectors administrator for the role (or a row of the Connectors table Access rights): RUN to ask the model, MANAGE to create or edit flows. |
| An explorer shows "300 of N" | It draws a window of a large table: **Show more**, or search (the search covers the whole table). |

### 13.3 Governance extensions

**Policies (catalog only)**, in the Governance menu, is a register of the written rules of the organisation: a retention rule,
a privacy policy, a usage restriction. Each row is one version of one policy, with who answers for it, since when it is in
force and the document that states it. A tag can be linked to the policy versions it falls under (action **Bulk governance**).
The **Governance policies** tab of an asset, a column or a tag then lists the policies that reach it through its tags, and
whether each is in force today; when nothing is listed, the tab says why (empty register, no tag, tags without link). It is a
register for people: it does not enforce source retention, delete data or grant access. **Custom attribute definitions** specifies typed keys for supported catalog entities; a sensitivity label on
an attribute is not per-key masking. Administrators should follow the boundaries in [Enhancement boundaries](ENHANCEMENT-PILOT.md)
before using bulk governance or schema-dependent controls.

## 14. Who can do what: the catalog rights

Four catalog rights open the screens; each includes the previous one. An EBX administrator gives them to existing roles
in the table **Access rights** of the `DataCatalog` dataset (one row per role; *Everyone* is a role), or puts users in the
default roles `CatalogConsumer`, `CatalogSteward`, `CatalogOwner`, `CatalogAdmin`.

| Right | Default role | Opens |
|---|---|---|
| **CONSUME** | CatalogConsumer | Home, marketplace and **Request access**, the explorers, the business glossary, My favorites, the lineage views, the data contracts, the MCP tools; **Search the catalog**, your saved searches and **My catalog dashboard**; the Data quality tab of the records you may read; the failing records of a rule, as far as you may read the table (section 20.3); asking the pipeline gate (section 23); the **Data preview** of a table of this EBX repository, as far as EBX lets you read it (section 4.2); the **Model** tab of a source (section 5.2) |
| **STEWARD** | CatalogSteward | also the tag and glossary reviews, **Request glossary edit**, asking the language model about one asset you review, the Governance policies tab, deciding an access request for an owner without EBX access; the services **Data quality** and **Catalog tools** and the page **Usage analytics**; writing quality rules, rule templates, scorecards, tickets, automation rules and pushes; the pipeline gate fields of an asset; the answer to a volume or freshness alert; confirming a suggested lineage edge; the raw values the catalog keeps (most frequent values of a profile, keys of failing records) |
| **OWN** | CatalogOwner | also the product wizard, the usage-guidance draft, **Simulate** / **Publish** on an output port |
| **ADMINISTER** | CatalogAdmin | also bulk governance, the data preview of a table read at its source (EBX administrators only), the settings tables (tagging, governance, trust and data quality, policies, custom attributes), OpenLineage ingestion, the module status; quality dimensions; creating, changing and running a condition (XPath) quality rule |

A right opens a screen; what you then see and may change is still decided by EBX's permissions on the catalog data, and
the record rules still apply (the reviewer of an asset, the owner of a product, the governance profile). The person
responsible for a tag review or an access request receives it even without a catalog role. Administrators find the
details in the handover guide (GUIDE.md §3.18) and the operator guide (OPERATIONS.md §4).

**Connectors roles.** What reaches the Connectors module (the language model, the flows) runs under your own account, so
Connectors' own rights apply as well:

| You want to | Catalog right | Connectors role to ask for |
|---|---|---|
| ask the language model (tag suggestions, field meanings, glossary suggestions, usage draft) | STEWARD (usage draft: OWN) | `ConnectorsOperator` (right RUN) |
| create or edit the flows of a source (saving a source, editing its flows) | ADMINISTER | `ConnectorsDesigner` (right MANAGE, includes RUN) |
| run a scan or another flow of a source | ADMINISTER | `ConnectorsOperator` (right RUN) |

A steward who both edits flows and runs language-model passes is given `ConnectorsDesigner`.

**What the sections 17 to 27 add to these rules.**

- **Your own rows.** Saved searches (yours and the shared ones) and dashboard widgets (yours) are the only rows of their
  tables you see; nobody edits them by hand. A catalog administrator sees them all.
- **A quality rule is measured with the permissions of whoever runs it.** A steward who may not read a table, a field, or
  some records of a table does not measure the rules on it (section 19.6): an administrator or the scheduled run does.
- **Two people for a push.** The steward who prepared a push, or who wrote or last changed the automation rule that
  prepared it, does not approve it (section 25).
- **Selections.** The services Data quality and Catalog tools work on at most 250 selected records.

## 15. Asking the catalog from an AI assistant (MCP)

The catalog answers AI assistants through an MCP server at `/ebx-data-catalog/rest/mcp` (Streamable HTTP, EBX
authentication). Its tools are read-only and return metadata only, never data values, limited to what your EBX permissions
let you read; they need the right CONSUME:

| Tool | Answers |
|---|---|
| `catalog_search` | the data products, tables and columns that answer a business question (glossary synonyms included) |
| `describe_product` | a data product: members, ports, owner, SLA, usage guidance |
| `describe_asset` | a table: columns with business names, glossary terms, sensitivity, classification |
| `explain_term` | a glossary term: definition, synonyms, linked columns, and its ontology concept |
| `get_lineage` | what feeds and what consumes a table |
| `check_freshness` | when a table or product was last refreshed, and open alerts |
| `get_contract` | the ODCS data contract of an output port |

**Ontology concepts.** A glossary term's *Ontology concept* field holds the IRI of the concept it means in a reference
ontology (`https://example.org/onebx/demo#Car`, skos:exactMatch); an asset's *Ontology concept* holds the class whose
instances the table holds. Both are plain text: the catalog works without the ontology. When the reference ontology is
installed (dataspace `AccelOntologies`, dataset `ReferenceOntologies` by default), `explain_term` and `describe_asset`
return the concept with its ancestors (and, for a term, its narrower concepts, synonyms in every language and relations),
and `catalog_search` reads a concept the question names together with everything below it: asking for "vehicle" finds the
terms and tables tied to Car or Truck, and the labels of those concepts search the catalog too.

On a large catalog an answer may say `complete:false` with a note: it was read through the words of the question rather
than whole. Configure the server in your assistant with your EBX login; the tool list only shows the tools you may call.

## 16. Language, keyboard and accessibility

**Language.** Every screen of the catalog follows the language of your EBX session, English or French: the Home page,
the explorers, the marketplace, the glossary, the reviews, the lineage views (including the radial and attribute views),
bulk governance, the messages of the catalog's REST answers and the labels of your inbox tasks. Data you or the scans
entered (names, descriptions, tags, definitions) stays as written. Proposals produced by the language model come in the
language configured on its connector.

**Keyboard in the lineage views.** *Journey view*: Tab reaches the graph; the arrows move from asset to asset (up and down
in a layer, left and right between layers), **Enter** opens the asset, **Space** selects it and highlights its paths,
**F** shows its fields, **Home** comes back to the asset of the form. *Radial view*: every card, the hub, the facets, the
"+ N more" buttons and the rows of the side panel are buttons; the arrows move from card to card, **Home** goes to the
hub, **Enter** or **Space** opens the detail, **Escape** closes it, **[** and **]** turn the rings. Each card and link
names its origin in words, and each origin has its own line pattern: colour is never the only clue.

## 17. Searching the catalog with the query language

The marketplace search (section 3) takes words. The search page takes words **and conditions**: a kind, a domain, an owner, a
classification, a glossary term, a position in the lineage, a quality status. Use it when a word alone returns too much.

**Where.** **Marketplace › Search** (on a perspective installed before this version, until its menu is completed: **Catalog › Asset table**, then **Actions › Search the catalog**). The page is a service of the asset table:
an administrator can also put it in the perspective menu. It needs the catalog right CONSUME.

**What it searches.** The assets you may read, and only them. The page says so under the title: "Every condition must hold.
Only the assets you may read are searched."

### 17.1 Writing a query

Type the query and press Enter. The box shows an example: `customer kind:table sensitivity:confidential -tag:PII`.

- **Every condition must hold.** Conditions are separated by spaces; there is no OR. The word `AND` in capitals is ignored;
  the word `OR` in capitals is ignored with a warning.
- **A word** finds the assets that contain it, anywhere in a name: `cust` finds `customer`. Capitals and accents do not
  matter: `qualite` finds "Qualité". The assets found only through the name of one of their columns or through a glossary
  term come after the others in the list.
- **A phrase** goes in quotes: `"legal entity"`.
- **A condition on a field** is written `field:value`, with no space around the colon: `kind:table`. A value with spaces
  goes in quotes: `domain:"Human Resources"`.
- **To exclude**, put a minus sign in front of a word, a phrase or a condition: `-tag:PII`, `-draft`. `field!=value` does the
  same for one condition. There is no `NOT` keyword: `NOT` is searched as a word.
- **Comparisons** `>`, `>=`, `<`, `<=` work on numbers and dates: `trust>=70`, `rows>1000000`, `updated>2026-11-01`.
- **Case and accents do not count**, in the query and in the data. Field names can be typed in any case.
- **No wildcard, no parentheses.** A `*` is searched as a character.
- **An empty query** lists every asset you may read.

A free word or phrase is looked for in the asset's name, qualified name, business name, description, kind and tags, in the
name of its domain, owner and source, in the names and business names of its columns, and in the label and synonyms of the
glossary terms its columns carry.

### 17.2 Fields and operators

`:` and `=` mean the same on every field except custom attributes. Codes (kind, classification, status…) are the stored
codes, in English, whatever the language of your session: `kind:view`, not `kind:vue`.

| Field | Finds the assets… | Example |
|---|---|---|
| `kind` (or `type`) | of that kind: `table`, `view`, `materialized_view`, `topic`, `file`, `dashboard`, `report`, `model`, `semantic_model`, `dataflow`, `api`, `other` | `kind:table` |
| `domain` | whose domain's name contains the value | `domain:Finance` |
| `source` (or `platform`) | whose source's name or platform contains the value | `source:Snowflake` |
| `owner` | whose data owner's name contains the value | `owner:Martin` |
| `steward` | whose data steward's name contains the value | `steward:'Anne Martin'` |
| `sensitivity` (or `classification`) | with that classification: `public`, `internal`, `confidential`, `restricted` | `sensitivity:confidential` |
| `tag` | that carry that tag on the asset itself (tags of columns are not read) | `tag:PII` |
| `status` | with that status: `active`, `deprecated`, `deleted` | `status:active` |
| `approval` | with that onboarding approval: `pending`, `approved`, `rejected` (section 26.2) | `approval:pending` |
| `certified` | certified today (`yes`) or not (`no`) (section 26.1) | `certified:yes` |
| `name` | whose name, business name or qualified name contains the value | `name:customer` |
| `description` | whose description contains the value | `description:"monthly revenue"` |
| `column` | that have a column whose name or business name **is** the value (a free word finds columns that contain it) | `column:email` |
| `term` | that have a column linked to a glossary term whose label or synonyms contain the value | `term:Company` |
| `cde` | that have (`yes`) or do not have a column linked to a term flagged as a critical data element | `cde:yes` |
| `upstream` | that feed the named asset, up to six links away | `upstream:Companies` |
| `downstream` | that the named asset feeds, up to six links away | `downstream:Companies` |
| `lineage` | on either side of the named asset | `lineage:Companies` |
| `dq` (or `quality`) | with that quality status (`good`, `acceptable`, `bad`, `error`, `not_run`), or whose quality score compares with a number | `dq:bad`, `dq<85` |
| `gate` | whose pipeline gate mode or last verdict is the value: `off`, `warn`, `block`, `pass` (section 23) | `gate:block` |
| `trust` | whose trust score compares with the number | `trust>=70` |
| `rows` | whose row count compares with the number | `rows>1000000` |
| `updated` | last refreshed at the source before, on or after a day (`yyyy-MM-dd`) | `updated>2026-11-01` |
| `seen` | last seen by a scan before, on or after a day | `seen<2026-10-01` |
| `attr.<key>` (or `custom.<key>`) | whose custom attribute `<key>` contains (`:`), equals (`=`) or compares with the value | `attr.region=EU` |

For the three lineage fields, the named asset is the one whose name, business name, qualified name or identifier **is** the
value, among the assets you may read. Only active links are followed; a suggested link that nobody confirmed is not
(section 26.4).

### 17.3 What the page answers

The line above the results reads "N asset(s) match, of M you can read."; M is the number of assets the search examined for
this query. The page shows the first 500 matches and says so ("first 500 shown") when there are more: add a condition.

Each result shows the asset (business name, qualified name under it), its kind, domain, source, owner, classification, the
chips **Certified** and **Waiting approval** when they apply, its trust score and its quality score. Selecting the name opens
the asset.

A warning is added to the line when the query was not read as you may have meant it:

| Warning | When | What to do |
|---|---|---|
| Unknown field “x”: searched as words | `x:value` names a field that does not exist | Use a field of section 17.2; the page lists them under the search box |
| `owner>M`: > only compares numbers and dates; read as `owner:M` | `>`, `>=`, `<` or `<=` on a field that has no order, or `dq` compared with a status | Use `:` on that field |
| OR is not part of the query language: every condition must hold; the word was ignored | the query contains `OR` | Run one search per alternative |
| Part of the catalog is not visible to you: the result only covers what you may read | a table or a field the query needs is hidden from you | Nothing: the result is right for what you may read |

A value that cannot be read (`trust:abc`, `updated:2026-11`) raises no warning: the search finds nothing.

### 17.4 Saved searches

The side panel **Saved searches** keeps the queries you reuse.

1. Run the query.
2. Type a name in **Name this search**. Tick **Share with everyone** if others should see it.
3. Select **Save**.

Selecting a saved search runs it again. Yours carry a **remove** link; a search shared by someone else is marked **shared**
and only its author removes it. A saved search cannot be renamed or changed: remove it and save it again. A saved search
keeps the query, not the result: it always answers with your permissions, at the time you run it.

## 18. My catalog dashboard

**Where.** **Marketplace › My dashboard** (or **Catalog › Asset table**, then **Actions › My catalog dashboard**). It needs the catalog right CONSUME.

The dashboard is yours: nobody else sees your widgets. Each widget is computed with your permissions every time the page
opens; nothing is stored.

Until you add a widget, the page shows three starter widgets: **What waits for me**, **Data quality** and **Certified
assets**. They disappear when you add your first one.

**To add a widget**, under **Add a widget**: type a **Title**, choose the kind, the saved search (for the three kinds that
need one), the width (one column, two columns, full width), then **Add**. A widget carries a **remove** link.

| Kind | Shows | Needs a saved search |
|---|---|---|
| **A count** | the number of assets the saved search finds | yes |
| **A list** | that number and the first ten assets | yes |
| **A breakdown** | the assets of the saved search counted by kind, domain, source, classification, quality status or certification | yes |
| **Data quality rules by status** | the number of quality rules you may read, per status (Good, Acceptable, Bad, Could not run, Not run) | no |
| **What waits for me** | for a steward: glossary term suggestions and tag suggestions to review, assets waiting for onboarding approval, pushes to approve, open quality tickets | no |

- **What waits for me** is empty for a reader without the right STEWARD.
- A widget whose saved search was removed, or is no longer shared with you, says "The saved search of this widget no longer
  exists, or is no longer shared with you." Remove the widget, or save the search again and add the widget again.
- The warnings of section 17.3 are not shown on a widget: check a query on the search page before saving it.

## 19. Data quality rules

A **data quality rule** states what the values of a column must respect, and the catalog measures how many records respect
it. The measure is a score, compared with a target; the scores of the rules roll up to the column, the asset, the glossary
term, the data product, the domain and the scorecards.

The menu section **Data quality** holds the tables:

| Table | Holds |
|---|---|
| **Data quality rules** | one rule on one column: its type, its parameters, its targets, its last score |
| **Data quality rule templates** | a business rule written once, applied to every column that carries a glossary term or a tag (section 19.7) |
| **Data quality dimensions** | the families a rule belongs to. Seven are shipped: Completeness, Validity, Uniqueness, Conformity, Consistency, Accuracy, Timeliness. An administrator renames or adds dimensions |
| **Data quality scorecards** | a score for a set you choose: rules, assets and glossary terms |
| **Data quality tickets** | what must be fixed (section 21) |
| **DQ Rule Runs** | one row per run of a rule |

Writing rules, templates, scorecards and tickets needs the right STEWARD.

### 19.1 Rule types

A rule has a **Rule type** and, depending on the type, an **Expression**, a **Minimum**, a **Maximum** or a second column.

| Rule type | Parameters | A record passes when |
|---|---|---|
| **Mandatory (not null)** | none | the value is not empty |
| **Unique key candidate** | none | no other record has the same value. Every record of a duplicated value fails, the first one too |
| **Numeric range** | Minimum, Maximum, or both (inclusive) | the value is a number inside the bounds |
| **Format / regex** | Expression: a regular expression | the whole value matches it |
| **Enumeration whitelist** | Expression: the allowed values, separated by a vertical bar | the value is one of them (case counts) |
| **Maximum string length** | Maximum | the value has at most that many characters |
| **Minimum string length** | Minimum | the value has at least that many characters |
| **Value exists in a reference column** | a second column, in any EBX table of this instance | the value is one of the values of that column |
| **Comparison with another column** | a second column of the same table; Expression: `<`, `<=`, `>`, `>=`, `!=`, or nothing for "equal" | the comparison holds. Dates are compared as dates, numbers as numbers |
| **Date not older than** | Minimum: the maximum age in days | the value is a date not older than that |
| **EBX XPath condition** | Expression: the condition every valid record meets | the record meets the condition. Administrators only (section 19.6) |
| **Measured by an external tool** | none | the catalog does not check it: its score is reported (section 19.10) |

- **An empty value passes** every type except Mandatory: a format rule does not fail a record that has no value. Add a
  Mandatory rule if the value is required.
- An allowed-values Expression looks like `FR|DE|IT`.
- A regular expression is limited to 500 characters; a value longer than 4,096 characters fails a format rule.
- A rule whose parameters cannot be used does not run and says why, for instance "A format rule needs a regular
  expression.", "A range rule needs a minimum, a maximum or both.", "The minimum and the maximum of a range rule must be
  numbers.", "A freshness rule needs the maximum age in days (Minimum)." Its status reads **Could not run**.

### 19.2 Score, target and status

The **score** of a rule is the share of the records evaluated that pass, in percent.

Each rule has a **Target (%)** (95 by default) and an **Acceptable from (%)** (80 by default):

| Status | When |
|---|---|
| **Good (meets target)** | the score reaches the target |
| **Acceptable (below target)** | the score is under the target and reaches the acceptable threshold |
| **Bad (below acceptable)** | the score is under the acceptable threshold |
| **Not run yet** | the rule has no score |
| **Could not run** | the last run failed: the rule keeps its last score and says why |

**Criticality** says how much a rule weighs in the scores above it: Low 1, Medium 2 (the default), High 3, Critical 5.

- The score of a column, an asset, a glossary term, a data product, a domain or a scorecard is the average of the scores of
  its rules, weighted by criticality.
- Its status is the worst status among its rules. A Bad rule of Low or Medium criticality counts as Acceptable there: only a
  High or Critical rule turns an asset Bad.
- A rule that is not **Enabled**, and a rule without a score, are left out.
- A rule that could not run keeps counting with its last score: an asset does not look better because one of its rules
  stopped being measurable.

A scorecard counts the rules you list in it, the rules of the assets you list, and the rules on the columns that carry the
glossary terms you list.

### 19.3 Exact, partial or estimated

The field **Last measured** of a rule says what the last run really did.

| Measured | Means | When |
|---|---|---|
| **Exact, every record in EBX** | every record of the table was checked in place | the column belongs to an EBX table of this EBX instance |
| **Partial: the first records in EBX only** | the table is larger than the record cap and only its first records were checked | an EBX table of this instance above the cap, when the profile cannot answer |
| **Estimated from the profile and samples** | the score is computed from the figures of the column's last profile | every other column: a table on another platform, or a rule whose **Measured** field asks for an estimate |
| **Measured by an external tool**, **Entered by hand** | the catalog did not measure | section 19.10 |

- **An exact measure** reads the table once for all the rules that run together on it.
- **The record cap** is 2,000,000 records unless your administrator changed it. Above it the table is not read whole: a rule
  the profile can answer is estimated, the others are checked on the first records and marked Partial. The rule's message
  says which.
- **An estimate** only exists for four types. Mandatory and Unique are computed from the null and distinct counts of the
  profile. A Numeric range or a length rule is estimated at 100 % when the profile's minimum and maximum respect the rule;
  otherwise the rule reads Could not run with the reason. The other types cannot be estimated: the rule says "A … rule
  cannot be estimated from a profile: use the exact method (EBX tables) or an external tool.", reads Not run yet and has
  no score.
- **No profile yet**: "No profile of this column yet: profile the asset, or measure the rule with an external tool."
  Profile the asset (section 4), then run the rule again.
- A condition (XPath) rule is always evaluated on the whole table.

### 19.4 Running rules

**By hand.** Select assets, columns, rules, rule templates or scorecards in their table, then **Actions › Data quality ›
Run quality rules**. The rules of the selection run now: the rule itself, every rule of the asset, column or template, or
the rules a scorecard counts. The page answers, for instance, "12 rule(s) run: 9 good, 2 acceptable, 1 bad.", then how many
could not run and how many are not measurable here, and the first failure. At most 250 records can be selected, and one
click runs at most 500 rules ("Stopped after 500 rules; run again for the rest.").

**On a schedule.** When your administrator has registered the scheduled run, each rule runs by its field **Run**:

| Run | The scheduled run measures the rule |
|---|---|
| **Daily** (the default) | once a day |
| **Weekly** | once a week |
| **Monthly** | once a month |
| **After every scan** | once, the first time; afterwards only if the administrator asked the scheduled run to include these rules |
| **On demand** | never: only **Run quality rules** runs it |

- The scheduled run skips a rule that is not Enabled. **Run quality rules** runs the rules you selected, disabled ones
  included.
- Nothing runs a rule when a scan or a profile ends: "After every scan" rules wait for the scheduled run.

### 19.5 The Score tab of a rule

Open a rule: its first tab, **Score**, shows the last score in a ring, "N of M records pass", the target and the acceptable
threshold, the chart **Score over its runs** (the last 60 runs), the rule's tickets, the **Failing records of the latest
run** (section 20.3) and **How it was measured**: the message of the last run.

### 19.6 When a run says no

A rule on an EBX table is measured **with the permissions of the person who runs it**. A score must not depend on who
measured it, so a run that could not see everything is refused: nothing is recorded, and the rule keeps its last score.

| The run answers | Why | What to do |
|---|---|---|
| Not measured: your permissions do not let you read the field … of this table. | You may not read the table, or the column the rule checks | Ask an administrator to run it, or wait for the scheduled run |
| Not measured: your permissions do not let you read the field … of the second column. | Same, for the second column of a comparison or a reference check | Same |
| Not measured: your permissions hide the field … on some records of this table. | An access rule hides the field on some records | Same |
| Not measured: your permissions hide some records of this table, so the score would be the score of what you see. An administrator or the scheduled run measures it. | An access rule hides some records from you | Same |
| A condition (XPath) rule runs only for a catalog administrator, because its condition can read any field. | The rule is an EBX XPath condition | A catalog administrator runs it; the scheduled run does too |

**Condition rules are reserved to administrators.** Creating an EBX XPath condition rule, or changing its type or its
condition, answers to anyone else: "Only a catalog administrator (right ADMINISTER) creates or changes a condition (XPath)
rule: its condition can read any field of the table."

In the answer of **Run quality rules**, a refused run is counted among the rules that "could not run"; the first one is
quoted after "First failure".

### 19.7 Rule templates: one business rule for every column that carries a term or a tag

A **rule template** is a rule written once: its name (the business rule in plain words), its type and parameters, its
criticality and targets. Its section **Where it applies** names **Glossary terms** and **Classifications** (tags).

When a template is **Approved** and **Apply automatically** is ticked, the catalog puts one rule on every column linked to
one of its glossary terms or carrying one of its tags:

- at once, when the template is saved, when a column is created, and when a column's glossary term or tags change;
- on request: select templates, then **Actions › Data quality › Apply to glossary terms**.

What to know:

- **The rules are live.** They are created Enabled, named "template name (column)", and run like any other rule.
- **One rule per column.** A column that already has a rule of the template gets no second one.
- **The template stays the reference.** Saving the template copies its type, parameters, criticality, targets, **Run** and
  **Measured** to the rules it placed. Change the template, not its rules.
- **A column that loses the term or the tag** keeps its rule, switched off, with the message "Switched off by the catalog:
  the column no longer carries the glossary term or the tag of the rule's template." When the term or the tag comes back,
  the catalog switches it on again. A rule a steward switched off by hand stays off.
- **A template that is no longer Approved** (Draft, Deprecated) switches its rules off; approving it again switches them on.
- **A comparison template** names a **Second glossary term**: the rule compares the column with the column of the same asset
  that carries that term.
- **Apply to glossary terms** switches on every rule of an approved template, including one a steward had switched off.

### 19.8 Writing a rule in plain words

On a rule template you can write the rule as a sentence and let the catalog find the type and the parameters.

1. Write the sentence as the template's **Name** (or its Description), for instance "at most 35 characters".
2. Select the template, then **Actions › Data quality › Build the rule from its description**.
3. Read the answer: "…: read as … (type, expression, minimum, maximum)." Open the template and check the fields.

The reading uses fixed patterns, in English and in French; no language model is called. Sentences it understands:

| Sentence | Becomes |
|---|---|
| must not be empty · est obligatoire | Mandatory |
| must be unique · sans doublon | Unique key candidate |
| between 0 and 100 · entre 0 et 100 | Numeric range, minimum and maximum |
| at least 18 · at most 120 · positive | Numeric range, one bound |
| at most 35 characters · au plus 35 caractères | Maximum string length |
| at least 3 characters · exactly 5 characters | Minimum string length · Format |
| one of FR, DE, IT · parmi FR, DE, IT | Enumeration whitelist |
| is a two-letter code · has 18 letters or digits and 2 digits | Format, with the expression written for you |
| is an e-mail address · est une adresse e-mail | Format |
| must match [A-Z][A-Z][0-9] · respecte le motif [A-Z][A-Z][0-9] | Format, with your expression |
| updated in the last 30 days · mis à jour depuis moins de 30 jours | Date not older than |
| is after the start date · est après la date de commande | Comparison with another column: then set the **Second glossary term** to the field it is compared with |
| exists in … · must reference … | Value exists in a reference column |

A sentence that is not understood answers "…: not understood." followed by examples; nothing is changed.

### 19.9 Rules the EBX data model already enforces

For a table of this EBX instance, the data model already states rules. Select assets or columns, then **Actions › Data quality ›
Import rules from the EBX data model**. The catalog creates one rule per constraint of each field:

| In the data model | Rule created |
|---|---|
| a mandatory field | Mandatory |
| a maximum or minimum length | Maximum or Minimum string length |
| a pattern | Format / regex |
| numeric bounds | Numeric range |
| a fixed list of at most 200 values | Enumeration whitelist |

- The rules are marked **Enforced by the EBX data model**, exact, daily, with a target of 100 % (acceptable from 95 %). A
  mandatory field gives a rule of High criticality, the others Low.
- Nothing is created for the primary key itself, for a foreign key's list of values, or for bounds on dates.
- Importing again updates the rules; a rule whose constraint left the model is switched off, and switched on again if the
  constraint comes back.
- An asset outside this EBX instance has no model to import.

### 19.10 Scores entered by hand or reported by another tool

A rule whose **Measured** field is **Entered by hand** or **Measured by an external tool** is never run by the catalog.
Type its **Score** on the rule (or let the other tool write it): the catalog records a run ("Score entered by …", "Score
reported by …") and rolls the score up like any other.

## 20. Reading quality: the Data quality tab and the failing records

### 20.1 The Data quality tab

The record form of an **asset**, a **column**, a **domain**, a **glossary term**, a **data product** and a **scorecard** has
a tab **Data quality**. It is read with your permissions: a rule, a ticket or a field you may not read is not shown.
Its content is computed when you open the tab, not when the record opens: it shows "Loading the data quality of this record…" for a
moment, and **Try again** when the request failed.

From top to bottom:

| Block | Shows |
|---|---|
| Header | the quality score in a ring and one sentence: "Meets its data quality targets", "Usable, below some targets", "Below the acceptable threshold on a rule that matters", "Rules defined, not run yet" or "No data quality rule yet"; the number of rules and four counters: meet target, below target, below acceptable, not run |
| **Score over time** | the daily score of the last 90 days |
| **Latest score by dimension** | one tile per dimension with its score and its number of rules |
| **Volume and freshness** (asset only) | section 22 |
| **Pipeline gate** (asset only) | section 23 |
| **Open tickets** | the tickets that are open, in progress or recovered on these rules, with priority, assignee, score when opened and now, due date |
| **Rules** | the rules, worst first: rule, column, dimension, criticality, how it was measured, score with the trend of its last 12 runs, target, failed records out of records checked, status, last run. Under a rule: its failing records, or the reason it could not run |

- **No rule yet.** The tab says "No data quality rule yet. Link a rule template to a glossary term, add a rule, or use Actions
  → Data quality → Import rules from the EBX data model." (sections 19.7 and 19.9).
- **Large scopes.** The tab draws the 50 worst rules of at most 1,000, and says so when it cut. Open the table **Data quality
  rules** for the full list.
- A record that is not saved yet shows "Save the record first."

### 20.2 What a score tells you

- A score says how many of the records **checked** pass. Read the column **Measured** before comparing two scores: an exact
  score counts every record, an estimate comes from the last profile, a partial one covers the first records of a very large
  table (section 19.3).
- A score is as old as the rule's last run: the column **Last run** gives the date.
- The trust score of the marketplace (section 3) is another figure, computed from documentation, freshness and governance.

### 20.3 The failing records

For a rule measured exactly on a table of this EBX instance, the catalog keeps the keys of the first 50 records that failed
the last run.

**On screen.** The Data quality tab and the rule's Score tab list the first ten under the rule ("and N more kept with the
run"). What you see follows your permissions on the data itself:

- a record you may not open is not named: it is counted ("N record(s) you may not open");
- the failing value is shown only when you may read the field **and** the column is classified Public or Internal; for any
  other classification, or a column without classification, it reads `[MASKED]`;
- the record is named by its label only when the value is shown; otherwise by its key;
- when you may not read the table at all: "Failing records: your permissions do not let you read the table they are in."

**As a file.** The rule's Score tab offers **Download the N failing records (CSV)**; from the table of rules, select rules
then **Actions › Data quality › Download failing records**. The file is not the stored list: the rule is measured again when
you ask, with your permissions, and nothing is recorded.

| Column of the file | Content |
|---|---|
| `rule` | the rule |
| `table` | the table checked |
| `record_key` | the key of the failing record |
| `record` | its label, only when the value is shown |
| `value` | the failing value, `[MASKED]` when the column is not classified Public or Internal, empty when you may not read the field |

- Records you may not open are left out of the file.
- No link is offered for a rule on a table outside this EBX instance, or when the measure would be refused to you
  (section 19.6): the service then says why ("no file").
- The keys of failing records are data of the source: on the run records, only stewards and above see them.

## 21. Tickets and quality alerts

A **ticket** says that a rule is failing, who fixes it and by when. **Data quality › Data quality tickets** lists them; the
rule form has a tab **Tickets**, and the Data quality tab shows the open ones.

### 21.1 How a ticket is opened

- **By hand.** Select rules, then **Actions › Data quality › Raise a ticket**. A rule that already has an open ticket gets
  no second one ("N rule(s) already have an open ticket.").
- **By the catalog**, when your administrator switched on **Open a ticket when a rule turns bad** (Trust and data quality
  settings): a run that turns a rule Bad opens a ticket, unless the rule already has one. A rule that could not run opens
  nothing.
- **By an automation rule** (section 24).

A ticket opened by the catalog is filled for you:

| Field | Value |
|---|---|
| Title | "rule name: N of M records fail" |
| Priority | from the rule's criticality: Critical gives P1 - urgent, High P2, Medium P3, Low P4 |
| Assigned to | the owner of the rule's template; else the steward of the asset; else its owner; else the steward, then the owner, of its domain; else nobody |
| Due date | today plus the number of days of the setting **Ticket due in (days)** (5 by default) |
| Scores | the score when opened, and the latest score, refreshed at every run of the rule |

### 21.2 The life of a ticket

| Status | Means | Who sets it |
|---|---|---|
| **Open** | to be fixed | the catalog or the steward who opened it |
| **In progress** | someone is on it | a steward |
| **Score recovered, to verify** | a later run met the rule's target: the catalog wrote "score back to …% (target met). Verify the data and resolve the ticket." in the resolution | the catalog |
| **Resolved** | fixed and verified | a steward |
| **Won't fix (accepted)** | the gap is accepted | a steward |

- **Nothing closes a ticket by itself.** When the score comes back, the ticket waits for you in **Score recovered, to
  verify**: check the data, then set **Resolved**.
- **A relapse reopens it.** If the rule turns Bad again while its ticket waits in Score recovered, the ticket goes back to
  **Open** and the resolution says "score fell to … again (below acceptable). Ticket reopened."
- A score that is back above the acceptable threshold but under the target leaves the ticket as it is.
- A ticket with priority P1 that is open or in progress is a reason for the pipeline gate (section 23).

### 21.3 Quality alerts

When your administrator switched on **Raise data quality alerts**, the catalog raises an alert (section 8) in these cases:

| Alert | When | Severity |
|---|---|---|
| **Data quality below threshold** | a rule turns Bad; once per rule and per day | Critical for a rule of High or Critical criticality, Warning otherwise |
| **Data quality score changed** | a rule recovers (Good after Bad or Acceptable), or its score moves by at least the number of points of the setting **Notify followers of a change of (points)** (1 by default) | Information |

- **Who is told.** The followers of the rule, the followers of its template, the watchers of the asset, and the person the
  ticket opened or reopened by that run is assigned to. A score change with nobody to tell raises no alert.
- The alert names the ticket, and follows the path of every alert: the Alerts table and your chat channel.
- The alerts of the volume and freshness watch and of the pipeline gate do not depend on this switch.

## 22. Volume and freshness watch

Rules check values. The watch checks two things no rule sees: **how many rows** a table holds, and **when it was last
updated**. It learns what is usual for each asset and warns when a day is not.

The watch is off until your administrator switches on **Watch volume and freshness** (Trust and data quality settings) and
schedules the daily run. A steward can also look at assets now: select them, then **Actions › Data quality › Check volume
and freshness**.

### 22.1 What one observation reads

| Asset | Row count | Last update |
|---|---|---|
| a table of this EBX instance | counted in the table, with the permissions of whoever observes | the latest change of a record |
| any other asset | the row count of its last scan | its last refresh date; the runs of the jobs that write it, when the lineage names them |

One reading is kept per asset and per day (**Data quality › Volume and freshness readings**).

### 22.2 Learning, then the expected range

- **Learning.** The catalog needs a few readings before it says what is usual: five by default (setting **History before
  alerting (points)**). Meanwhile the asset reads **Learning** and nothing is alerted. For a table of this EBX instance, the
  past readings are rebuilt at the first observation from the creation dates of its records, so the range can exist on the
  first day; another asset gets one reading a day.
- **The expected range** of the row count is centred on the median of the readings and as wide as they usually vary, never
  narrower than 5 % of the median on each side. The asset's **Band width** (3 by default, setting **Default band width**)
  makes it wider or narrower.
- **A volume anomaly** is a row count outside the range. The catalog raises the alert **Volume anomaly**, "Unusual row
  count: …", once a day per asset.
- **The usual interval** between two updates is learned the same way. An asset is **late** when its last update is older
  than twice that interval, and more than six hours over it. The catalog raises the alert **Freshness anomaly**, "Data not
  updated as usual: …", once per pause.
- Both alerts are warnings sent to the asset's steward, owner, technical expert and watchers.

The block **Volume and freshness** of the asset's Data quality tab shows the state (**Learning**, **Normal**, **Anomaly**,
**Not monitored**), **Expected rows**, **Usually updated every**, **Last observed**, a sentence about the last observation,
and the chart of the last 60 readings.

**Already late when the watch started.** A pause that was already there when the watch first looked at an asset is not
alerted: the asset says "Already late when the watch first looked at it: shown here, no alert raised." Its state still reads
Anomaly, and counts for the pipeline gate.

### 22.3 Answering an alert: Expected or Real issue

The catalog cannot know whether a jump is a problem or the new normal: you tell it. In the **Alerts** table, select the
volume or freshness alerts, then **Actions › Data quality** and one of the two answers (right STEWARD). The answer is written
on the alert (**Your answer**) and the alert is acknowledged in your name.

| Answer | On a volume alert | On a freshness alert |
|---|---|---|
| **Expected (widen the range)** | The reading of that day becomes the **new level confirmed**: the readings before it no longer count, the asset is Normal again, and its band becomes one and a half times wider. The following days the catalog learns the range again from that day ("New level confirmed on …: the expected range is being learned again from that day.") and raises no volume alert until it has enough readings: four more days with the default setting. Then the new range applies | The pause is accepted: no anomaly until the data moves again. The asset's band becomes one and a half times wider, which also makes the catalog more patient before calling the asset late |
| **Real issue** | Nothing changes on the asset. The reading stays an anomaly and is left out of what the range is learned from; a new alert is raised each following day the row count is still outside the range | Nothing changes: the asset stays in Anomaly until the data is updated; no second alert is raised for the same pause |

- Answer **Expected** to a lasting change (a migration, a new scope) as soon as you know it is one: without an answer, the
  same anomaly is alerted every day.
- Other kinds of alerts are skipped by these two buttons.

## 23. The pipeline gate

The gate lets a pipeline ask the catalog, before it runs: **is this table fit to be used right now?** The catalog answers
pass, pass with warnings, or blocked, with the reasons.

### 23.1 Setting the gate of an asset

On the asset form, section **Pipeline gate**, a steward sets:

| Field | Values |
|---|---|
| **Pipeline gate** | **Off (always pass)**, the default · **Warn (pass, with the reasons)** · **Block (stop the pipeline)** |
| **Gate: minimum quality score (%)** | optional: under this quality score, the asset has a reason |

An automation rule can also set the mode (section 24).

### 23.2 What counts as a reason

| Reason | When |
|---|---|
| Quality rule below acceptable | a rule of the asset is Bad **and** its criticality is High or Critical |
| Quality score under the gate's minimum | the asset's score is under **Gate: minimum quality score (%)** |
| Volume or freshness anomaly | the watch says Anomaly (section 22) |
| Urgent ticket open | a ticket of the asset with priority P1 is Open or In progress |

- **No reason**: the answer is **Pass**, whatever the mode.
- **At least one reason**: **Blocked** in mode Block, **Pass with warnings** in mode Warn, **Pass** in mode Off. The reasons
  are given in the three cases.

The block **Pipeline gate** of the asset's Data quality tab shows what a pipeline would be told now (**Blocks pipelines
now**, **Passes with warnings**, **Passes**), the mode, the score, **Why**, and the last five questions asked with who asked.
The asset's tab **Gate checks** lists every recorded question. To read the verdict of several assets without recording
anything: select them, then **Actions › Catalog tools › Check the pipeline gate**.

### 23.3 What a pipeline asks, and what it hears

The pipeline calls one route with an EBX account that holds the right CONSUME and may read the asset. The tab shows the
call, ready to copy, after the line "A pipeline asks before it runs; with strict=true a block answers HTTP 409, so the step
fails:"

    curl -fsS -u $EBX_USER "$EBX/ebx-data-catalog/rest/v1/gate?asset=<asset id>&job=<your-job>&strict=true"

| Parameter | Meaning |
|---|---|
| `asset` | the asset's identifier (`<source>:<qualified name>`), or its qualified name alone when only one asset carries it |
| `job` | a free name for the pipeline or the step: it is recorded with the question |
| `strict` | `true`: a blocked gate answers HTTP 409 instead of 200, so that a step that fails on an HTTP error stops |

| Answer | Means |
|---|---|
| 200, `"verdict": "PASS"` | run |
| 200, `"verdict": "WARN"` | run; `reasons` says what is wrong |
| 200 or, with `strict=true`, 409, `"verdict": "BLOCK"` | do not run; `reasons` says why |
| 409, "Several sources have an asset named …: name it by its asset id (`<source>:<qualified name>`)" | the qualified name is carried by several sources: pass the asset id |
| 404, "Asset … not found or not readable" | unknown asset, or an asset the account may not read |
| 403 | the account lacks the right CONSUME |

The answer also carries the asset, its qualified name, the mode, the quality score and the number of the recorded check.

- **Reasons follow the caller's rights.** A rule or a ticket the account may not read still counts in the verdict; it is
  not named, and the answer says how many reasons are not shown (`reasonsNotVisible`).
- **What is recorded.** The question is written in **Pipeline gate checks** (asset, pipeline, time, verdict, mode, score,
  reasons, who asked) when the verdict or the mode changed since the last question, or when the last recorded one is older
  than 15 minutes (unless your administrator changed that delay). A pipeline that asks every minute and hears the same
  answer does not fill the table.
- **When a pipeline is blocked**, the catalog raises the alert **Pipeline blocked by the catalog** for the asset's owner and
  steward, once a day per asset, and automation rules waiting for that event run once a day per asset too.

## 24. Automation rules

An automation rule makes the catalog act when something happens: **when** an event occurs, **if** conditions hold, **do**
one or several actions. **Data quality › Automation rules** holds the rules, **Automation log** what each firing did.
Writing a rule needs the right STEWARD.

### 24.1 When, if, do

**When** (one event per rule):

| When | Fires |
|---|---|
| **A column is classified** | the classification of an existing column is set or changed |
| **A column gets a glossary term** | the glossary term of an existing column is set or changed |
| **A quality rule falls below acceptable** | a run turns a rule Bad |
| **A quality rule recovers** | a run turns a rule Good after Bad or Acceptable |
| **A volume or freshness anomaly is raised** | the watch raises an alert (section 22) |
| **A pipeline gate blocks** | a pipeline is told Blocked (section 23), once a day per asset |

**If** (every condition you fill must hold; an empty one is ignored):

| Condition | Holds when |
|---|---|
| **If the classification is** | the column of the event has one of the classifications listed |
| **If the glossary term is** | the column of the event is linked to one of the terms listed |
| **If the domain is** | the asset belongs to that domain |
| **If the rule is at least** | the quality rule of the event has at least that criticality. An event that is not about a quality rule never matches |

**Do** (in this order):

| Action | Effect |
|---|---|
| **Set the pipeline gate to** | changes the gate mode of the asset (Off, Warn, Block) |
| **Open a quality ticket** | opens a ticket on the quality rule of the event, unless it has one; does nothing for an event that is not about a rule |
| **Prepare a push to the platform**, **Role for the push** | prepares a push for the asset (section 25); it then waits for approval |
| **Notify**, **Notify the owner and steward of the asset** | raises an alert of kind **Automation rule** for the people listed, and for the asset's owner and steward |

- A rule runs only while **Active** is ticked.
- A rule never fires because of what another rule just did.
- Each firing writes one row in **Automation log**: the rule, the event, the asset, **What it did** line by line, and the
  **Outcome** (Done, Partly done, Failed). The rule counts its firings (**Fired**, **Last fired**).
- The rule records who last edited it by hand (**Last edited by**): that person does not approve a push the rule prepares.

### 24.2 A worked example

"When a quality rule that matters turns bad, stop the pipelines that read the table and tell its owner."

| Field | Value |
|---|---|
| Code | `CRITICAL_RULE_BLOCKS` |
| Name | Critical rule fails: block the pipelines |
| Active | yes |
| When | A quality rule falls below acceptable |
| If the rule is at least | High |
| Set the pipeline gate to | Block (stop the pipeline) |
| Notify the owner and steward of the asset | yes |

What happens: a run turns a High or Critical rule Bad; the catalog sets the asset's gate to Block, the owner and the steward
receive an alert, and the Automation log gains a row. The next pipeline that asks the gate with `strict=true` stops, because
a Bad rule of High criticality is a reason (section 23.2). The rule does not put the gate back when the quality recovers:
set the mode by hand, or write a second rule on **A quality rule recovers**.

## 25. Pushes to platforms

The catalog knows what a column means and how it is classified. A **push** carries that knowledge to the platform that holds
the table, as SQL: comments, tags, and column access for a role.

**The catalog never runs that SQL.** It prepares the script, a second person approves it, and a database administrator runs
it on the platform. Every script starts by saying so. Applying an approved push from the catalog is not part of this
version.

### 25.1 What a push contains

A push covers one asset, or every active asset of a source. PostgreSQL, Snowflake and Databricks are covered; for another
platform the script says that nothing was prepared.

| What is written | PostgreSQL | Snowflake | Databricks |
|---|---|---|---|
| **Descriptions, terms and classification as comments** | a comment on the table (its description) and on each column: business name, description, glossary term, classification | same | same |
| **Classification as platform tags** | nothing: the classification travels in the comments | a tag `ebx_sensitivity` on each classified column | a tag `ebx_sensitivity` on each classified column |
| **Masking or column access for a role** | the role loses the right to select the table and gets it back on every column that is not Confidential or Restricted | a masking policy on the Confidential and Restricted text columns: only the role reads them in clear | a mask function on the same columns: only the group reads them in clear |

- **Access needs a role.** Without a role, a push writes nothing about access. The role is the push's **Role**, else the one
  your administrator set for the server. A role is a name: letters, digits, `_`, `.`, `@`, `-`.
- **Only text columns are masked.** A classified column of another type is listed in the script as "NOT MASKED (not a text
  column)": decide on the platform what to do with it.
- **Only tables get statements.** A view or a file is named with "is not a table: nothing is written for it."
- **A long script is cut** between two statements and ends with "CUT: N more statement(s) do not fit in one push. Prepare
  the push table by table."

### 25.2 Preparing a push

- **By hand.** Select assets or sources, then **Actions › Catalog tools › Prepare a push to the platform**. The push asks for
  comments and, when a role is set, access. Platform tags are written by a push that an automation rule prepares with that
  choice. The page answers "Prepared push #N (… statement(s)): open it in Pushes to
  platforms to read the SQL; another steward approves it."
- **By an automation rule** (section 24): the push is prepared in the name of the person whose action fired the rule.

**Data quality › Pushes to platforms** lists the pushes. Open one to read its SQL, what it writes, who prepared it and its
status:

| Status | Means |
|---|---|
| **To approve** | prepared, waiting for a second steward |
| **Approved, to apply** | approved: a database administrator can run its SQL |
| **Rejected** | refused; the push keeps who decided and when |

### 25.3 Approval by a second person

Select the pushes in **Pushes to platforms**, then **Actions › Catalog tools › Approve** or **Reject**.

| The page answers | Why |
|---|---|
| Push #N approved. / Push #N rejected. | done |
| …: you prepared it (or last changed its SQL): another steward approves it | the person who prepared a push does not decide it |
| …: you wrote or last changed the automation rule that prepared it: another steward approves it | nor does the author of the rule that prepared it |
| …: only a catalog steward approves or rejects a push | the decision needs the right STEWARD |
| Push #N is not waiting for approval. | it was already decided |

- **The status changes only through Approve and Reject.** Changing it in the form answers "The status, approval and outcome
  of a push change only through its Approve and Reject actions."
- **Changing an approved push sends it back to approval.** Editing its SQL, title, source, asset, role or what it writes
  puts it back to **To approve**, in your name: someone else approves the new content.
- **A rule does not insist.** An automation rule does not prepare a push again while one waits for the same asset, nor
  after a steward rejected the one it prepared.

### 25.4 The classification of a source as a script

For a Snowflake or Databricks source, select the source, then **Actions › Catalog tools › Policies as SQL**: the page gives a
download link to a script with the tags and the masking policies of every active table of the source. Like a push, it is
a text to review and run on the platform; without a role, it names the placeholder `ROLE_TO_SET`.

## 26. Certification, onboarding approval, value profile and lineage suggestions

These four actions are in **Actions › Catalog tools**, on the assets selected in the asset table (at most 250). They need the
right STEWARD.

### 26.1 Certifying an asset

**Certify** marks the selected assets as certified by you, today, for 12 months ("certified by … until …"). **Remove
certification** takes the mark away.

- A certified asset carries the chip **Certified** in the search results; `certified:yes` finds the certified assets
  (section 17), and a dashboard widget can count them.
- The certification lapses by itself after **Certified until**: from the next day the asset is no longer found by
  `certified:yes`. Certify again to renew it.
- The fields **Certified by**, **Certified on**, **Certified until** and **Certification note** are on the asset form.

### 26.2 Approving a new asset

When your administrator ticked **New assets wait for a steward** (Governance settings), every asset created in the catalog
starts with the onboarding approval **Waiting for a steward**. It is visible, with the chip **Waiting approval** in the
search results; `approval:pending` lists the assets that wait, and the dashboard widget **What waits for me** counts them.

- **Approve onboarding**: the asset becomes **Approved** ("onboarding approved.").
- **Reject onboarding**: the asset becomes **Rejected** and its status is set to deprecated ("onboarding rejected: the asset
  is deprecated.").
- An asset that does not wait for a decision is left as it is ("not waiting for an onboarding decision: nothing changed.").

### 26.3 Profiling values and patterns

**Profile values and patterns** reads a table of this EBX instance and writes, in today's profile of each column: the 20 most
frequent **patterns** (the shape of the values: `A` for an upper-case letter, `a` for another letter, `9` for a digit), the
20 **most frequent values**, and the counts (rows, empty values, distinct values) when the column had no profile today.

- The table is read **with your permissions**. A table you may not read answers "not profiled: your permissions do not let
  you read this table."; a column hidden from you, even on some records only, is left out.
- **Most frequent values are kept only for columns classified Public or Internal**, and only stewards and above see them. For
  any other column the profile keeps the counts and the patterns.
- An asset that is not a table of this EBX instance is not read: "not an EBX table of this instance; its source's profile is
  used."

### 26.4 Lineage suggestions

**Suggest missing lineage** looks, for each selected asset, for columns of other assets that probably hold the same data:

| Evidence | Confidence |
|---|---|
| the two columns are linked to the same glossary term | 80 |
| the two columns have the same name and a compatible type | 60 |
| both | 90 |
| the two assets already exchange data | 10 more |

- A suggestion is a lineage edge of origin **Inferred by the catalog (to review)**, with the status **Suggested, to review**,
  its confidence and **Why it was suggested**. It is **not active**: the lineage views do not draw it, and the search does not
  follow it.
- **To review**: open **Catalog › Lineage edges**, select the suggested edges, then **Actions › Catalog tools › Confirm** or
  **Reject**. A confirmed edge (**Confirmed by a steward**) becomes active and appears in the lineage views, where its origin
  reads "inferred". A rejected one stays inactive and is not suggested again.
- One pass suggests at most 50 edges per asset ("limit reached: run again for more") and replaces the asset's suggestions
  that nobody reviewed.
- A column name that many assets share (an identifier, a code) is only used between assets that already exchange data.

## 27. Usage analytics

**Data quality › Usage analytics** (right STEWARD) shows how the catalog is used: the last 30 days against the 30 before, and
12 weeks of history. The page is read with your permissions and stores nothing.

| Block | Shows |
|---|---|
| Seven tiles | for the last 30 days, with the change against the previous 30 and a 12-week trend: **Page views**, **Access requests**, **Quality tickets opened**, **Quality tickets resolved**, **Alerts raised**, **Tag suggestions decided**; and **Active viewers**, the distinct people who opened an asset |
| Delays | **Access requests decided in (median)**, **Quality tickets closed in (median)** with the number open now, **Alerts by kind (30 days)** |
| **12 weeks of activity** | views, access requests, tickets opened and alerts, per week |
| **Most viewed assets (30 days)** | the ten assets opened most |

- **Page views may be off.** Recording who opened which asset is a choice of your administrator, off by default. The page
  then says "Page views are not recorded on this server (ebx.catalog.usage.recordViews is off): views and viewers read
  zero." Everything else is counted.
- When it is on, the catalog keeps one view per person, asset and day, written when an asset form is opened.
- An asset you may not read is counted, not named: "N of the most viewed assets are not listed: you may not read them, or
  they are no longer in the catalog."
- On a very busy catalog the page reads the 20,000 most recent events of each table and says so.

## 28. Planned structure changes

Design tables and columns a source does not have yet, have another steward approve them, and hand the team that owns the platform
what it needs to build them. **The catalog never runs the DDL**: the platform team runs it, with its own tools and migrations.

- **Open one.** **Catalog › Planned structure changes**, **+**; or **Plan tables or columns on this source…** in the **Model** tab
  of a source (stewards). Give a title, the source and why. The source's platform gives the dialect: Snowflake, PostgreSQL,
  Databricks or H2.
- **Add its rows** (tab **Tables and columns**, or the table **Planned tables and columns**). A **New table** row names the schema
  and the table, with its description, sensitivity and owner; then one **New column** row per column with the same schema and
  table: type (text, integer, decimal, yes / no, date, date and time, binary, JSON) with its length or precision and scale, or a
  native type written as is (`VARIANT`, `GEOGRAPHY`); nullable, primary key; **Points to** the table (and column) it refers to;
  business name, description, glossary term, sensitivity. A New column on a table the source already has becomes an
  `ALTER TABLE`; **Change of type** and **New reference** work on existing columns.
- **Check it.** The tab **DDL and files** says what still blocks the approval (a column without type, a new table without
  columns, the same column twice…), the names the scan of the source will report, and shows the DDL. A plain name is folded
  as the platform folds an unquoted name (upper case on Snowflake and H2, lower case on PostgreSQL and Databricks); any other name
  (a space, an accent) is kept as typed and quoted.
- **Approve.** In the list of planned changes, select it, **Actions › Catalog tools › Approve** (or **Reject**). Another steward
  than its author approves, and only a change without problems. Changing a change or one of its rows sends it back to draft and
  makes you its author; the rows of an approved change are locked (reject it to change it).
- **Deliver.** **DDL, dbt and contract** gives the DDL (`.sql`), a dbt schema (`.dbt.yml`) and an ODCS v3 contract (`.odcs.yaml`).
  Hand them to the platform team, then **Mark as delivered**. The next scan of the source shows the tables as soon as they exist.

## 29. Moving the catalog's configuration to another environment

What a team builds by hand in the catalog of one environment (development, test) can be moved to another (production), one item
at a time, through the screens **Export for another environment** and **Import from another environment** of ebx-connectors. The
catalog is one of the modules those screens ask; it answers with the caller's rights and asks the catalog right **ADMINISTER**.

- **What moves** (one kind per table): people, policies, custom attribute definitions, domains, tags, glossary terms, data
  quality dimensions, rule templates and rules, scorecards, catalog sources, data products with their output ports (and the
  published fields of each port), automation rules, process workflows (the rows an administrator added, never the shipped ones)
  and the three settings rows (tagging, governance, trust score).
- **What never moves**: what the scans and the runs find or measure (assets, columns, lineage, jobs and runs, profiles, samples,
  scores, alerts, tickets, rule runs, volume readings, gate answers, pushes, the automation log), suggestions, access requests,
  usage and audit history, everyone's favourites, saved searches and dashboards, planned structure changes (an approval by four
  eyes belongs to the environment where it was given: move the DDL, dbt and contract files instead) and the access rights table.
- **Keys.** An item is named by a business key that is the same everywhere: a code, a source id, `id|version` for a policy,
  `product|port code` for an output port, `column|rule name` for a quality rule, `process|domain|source` for a process workflow.
  An item that points at another (a scorecard at its rules, a term at its domain) names it by that key, never by a number.
- **Assets and columns** a rule, a product or a scorecard points at are kept as they are: when the target has not scanned the
  source yet, the check says so and the reference works once the scan has run. For an EBX source the dataspace is part of the
  asset key: the import's **dataspaces** option moves the keys to the dataspace of the target.
- **A source** depends on its Connectors connection and flows (`Catalog scan: <id>`…): import the Connectors section first.
  Creating a source on the target creates its missing flows, as a source created by hand does.
- **Not moved, set on the target:** the Connectors mapping numbers of an output port (each environment has its own), the address
  of the approval page (`publicBaseUrl`), and the link signing secret (the check lists it under secrets to enter when the target
  has none).
- **Check before importing.** The check writes nothing and says, per item, **created**, **updated**, **unchanged**, **kept**
  (the target has it, different, and *keep existing* is on: the default) or **refused** with the reason (a port whose product is
  missing, a tag bound to a policy that is nowhere, an active process workflow whose workflow is not published there, a value the
  target's model does not accept). An item whose data was edited in the file after the export is imported as edited, with a
  warning in the check. The import writes the created and updated items in one go: if one write fails, nothing is written.
