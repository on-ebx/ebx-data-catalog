# ON EBX Data Catalog — User Guide

Updated 7 October 2026 for the production-audit build (wave 8): rights per role, data products (explorer, wizard, output
ports, contracts, usage guidance), favorites, windowed explorers, approval links, the MCP server, background language-model
passes, keyboard use of the lineage views, English and French screens. Feature availability depends on the deployed build,
schema and your permissions. [Enhancement boundaries](ENHANCEMENT-PILOT.md) describes rollout limits; this guide is not a claim that every
procedure has passed live acceptance testing. Existing screenshots are illustrative and may show an earlier layout.

*Module `ebx-data-catalog` for ON EBX 6.3 — finding, understanding, governing and requesting data from the Data marketplace perspective.*

This guide is for the people who **use** the catalog in the EBX user interface: data consumers looking for data, data stewards
and owners who document and approve, and administrators who add sources. How the
module is built, deployed and extended is in the handover guide, [GUIDE.md](../GUIDE.md); the connectors that feed the catalog
are described in the [ebx-connectors user guide](../../../EBX-Connectors/ebx-connectors/docs/USER-GUIDE.md).

The same guide is available inside ON EBX: the **Help** link of the Home page and of the marketplace opens it (in English; a
French summary opens for a French session).

---

## Contents

1. [What the catalog does](#1-what-the-catalog-does)
2. [Getting there: the Data marketplace perspective](#2-getting-there-the-data-marketplace-perspective)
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

## 2. Getting there: the Data marketplace perspective

Select the catalog perspective (labelled **Data Catalog** or **Data marketplace**, according to deployment) using the
*Select perspective* icon at the top right. Menu names and visibility depend on configuration and permissions. Core sections are:

| Section | Items | For |
|---|---|---|
| **Marketplace** | Home, Data marketplace, Data products (the product explorer), Business glossary, My favorites | everyone looking for data |
| **Catalog** | Assets, Columns, Lineage edges, Sources, Domains | understanding the estate; *Assets* and *Sources* open the explorers |
| **Governance** | Access requests, Tag suggestions, Alerts, Tags, Profile snapshots | stewards, owners, administrators |
| **Pipelines** | Jobs, Runs | what moves the data |

![The Data marketplace perspective, marketplace open](img/marketplace.png)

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

![Home dashboard captured during the 18 September 2026 sanity pass](img/sanity-home-20260918.png)

*Live evidence: open Marketplace › Home and inspect the counts, scan-health chart and navigation controls.*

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

![Expanded end-to-end lineage pane with field connections and transformations](img/sanity-lineage-expanded-20260918.png)

*Live evidence: enable field lineage and transformations, expand tables, then Expand pane. A busy graph can still require
zooming, selection or collapsing tables; enlargement does not simplify the relationships.*

![Direct Lineage view retained as an optional separate tab](img/sanity-direct-lineage-20260918.png)

*Live evidence: enable Show separate Lineage tab, then open Lineage to inspect the direct mapping view.*

**Large inventories:** the current journey is bounded to six hops, 60 assets and 300 edges, with an active-edge scan ceiling of
5,000. Exceeding a bound shows a message rather than pretending a partial graph is complete. Use the direct Lineage tab or
open another asset to inspect a smaller neighborhood. These bounds are not a large-volume performance certification.

When opening a related asset, check the return context: after **Close**, the originating record/view should be restored.
If it returns to the generic table, record the starting asset, tab and route as a navigation defect.

### 4.2 Data preview

Preview is offered to the catalog right ADMINISTER, and the preview service of ebx-connectors still answers EBX administrators only. It is a bounded source read, not an export or a grant of access.

1. Open **Data preview** on the asset. **Standard — sensitive fields masked** is the default.
2. Click **Load preview**. The catalog resolves this asset's source and its saved connector; it does not choose a different
   connector because the platform name looks similar.
3. Review the returned sample. **Mask all values** adds a display mask to every cell; switching back cannot reveal values
   that the server already protected. **Clear preview** removes the displayed sample.

Supported reads are JDBC, Salesforce and EBX. EBX uses the selected connector's **Data Services** endpoint and saved
authentication, even when that endpoint points to this instance. Being signed in to this EBX does not replace those connector
credentials. Source configuration must be active and readable, and scanned columns must exist.

In Standard mode, eligible **Public and Internal** asset/column values can be visible. Non-sensitive business tags alone do
not force masking. Confidential, Restricted, personal-data, unknown-classification and nested values remain protected.
Asset-level protection can mask all its columns. Unauthorized or unrecognized field names are omitted. Do not change a
classification merely to get an unmasked preview.

The server rechecks source/configuration and disclosure eligibility after the read. Limits are 20 rows, 200 fields,
256 characters per displayed scalar and 64 KiB of serialized rows; the sample can be truncated. Nested EBX fields may not
appear as flattened catalog paths. Preview does not persist samples, send them to AI, or change source data. A connector
service account's access does not establish an end user's source entitlement.

![Country data preview showing eligible Internal values in Standard mode](img/sanity-preview-internal-20260918.png)

*Live evidence: on Countries (asset 35), open Data preview, keep Standard selected, and Load preview. The captured result
contains 20 rows and five visible fields; this does not mean all 14 catalog fields were flattened or returned.*

![The same preview with all values masked for display](img/sanity-preview-masked-20260918.png)

*Live evidence: select Mask all values after loading. All 100 displayed cells were masked. This display toggle does not
alter the source or the saved classification.*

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
- **Table view** opens the native EBX table in the Advanced perspective, for bulk editing or exports.
- The **star** on a card pins it to your favorites (section 5.1); the **Favorites** filter keeps only them.
- **Facets.** Every filter is a facet: its chips show how many items each value keeps *given the other filters chosen*, and
  combining two facets narrows the page. A data product facet ("Data product") keeps the member assets of one product —
  what **Browse N assets** on a product card selects for you.
- **Large inventories.** An explorer draws a window of its table (300 cards by default, `ebx.catalog.ui.windowRows`) and says
  how many are shown out of how many; **Show more** adds the next window, up to a maximum (1,500 by default) beyond which the
  page asks you to refine the search. The search box searches the whole table on the server, not only what is drawn.

**Catalog › Sources** opens the **source explorer**: one card per source with its platform and environment, whether it is
active, its counters (assets, columns, schemas, columns in drift), connector, owner, last scan and its status, the domains it
covers, and how many Connectors flows it has.

![The source explorer](img/source-explorer.png)

![Current source explorer captured during the 18 September 2026 sanity pass](img/sanity-sources-20260918.png)

*Live evidence: navigate to Catalog › Sources and inspect the source cards; scan status is recorded status, not a new connectivity test.*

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

![Reloaded Countries Columns tab with five classified columns and a Numeric code DRAFT glossary link](img/sanity-country-reloaded-20260918.png)

*Persistence evidence: reopen Countries (asset 35), then Columns. Five classified columns and the existing Numeric code
DRAFT association survived reload. This pass verified previously saved state; it did not perform a new acceptance or prove
that all 14 columns had classifications or glossary terms.*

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
or definition search; results are loaded in bounded pages, and **Table view** remains available for technical administration.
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

*For administrators.* A **source** is a system the catalog inventories. **Catalog › Sources**, **Table view**, then **+**:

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

**First scan.** From the source explorer, **Scan now**; or from the **Flows** tab, **Run** on each flow.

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
| add a system to the catalog | Catalog › Sources › Table view › **+** (administrators) |
| create a data product | Marketplace › Data products › **New data product** (section 9.1) |
| publish a product to a platform | the product's *Output ports* tab › **Simulate**, then **Publish** |
| read a product's data contract | the product form, "ODCS data contract" link; MCP tool `get_contract` |
| keep items at hand | the star on explorer cards; Marketplace › My favorites |
| know why a screen is refused | the message names the missing right; section 14 |
| ask the catalog from an AI assistant | section 15 |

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

**Policies (catalog only)** registers policy definitions and associations; it does not enforce source retention, delete data
or grant access. **Custom attribute definitions** specifies typed keys for supported catalog entities; a sensitivity label on
an attribute is not per-key masking. Administrators should follow the boundaries in [Enhancement boundaries](ENHANCEMENT-PILOT.md)
before using bulk governance or schema-dependent controls.

## 14. Who can do what: the catalog rights

Four catalog rights open the screens; each includes the previous one. An EBX administrator gives them to existing roles
in the table **Access rights** of the `DataCatalog` dataset (one row per role; *Everyone* is a role), or puts users in the
default roles `CatalogConsumer`, `CatalogSteward`, `CatalogOwner`, `CatalogAdmin`.

| Right | Default role | Opens |
|---|---|---|
| **CONSUME** | CatalogConsumer | Home, marketplace and **Request access**, the explorers, the business glossary, My favorites, the lineage views, the data contracts, the MCP tools |
| **STEWARD** | CatalogSteward | also the tag and glossary reviews, **Request glossary edit**, asking the language model about one asset you review, the Policies tab, deciding an access request for an owner without EBX access |
| **OWN** | CatalogOwner | also the product wizard, the usage-guidance draft, **Simulate** / **Publish** on an output port |
| **ADMINISTER** | CatalogAdmin | also bulk governance, the data preview, the settings tables (tagging, governance, policies, custom attributes), OpenLineage ingestion, the module status |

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
