# EBX permissions in the explorers: live check after deployment

Status: to run once the branches `feat/respect-ebx-permissions` (first pass, in `main` as da675c5) and
`fix/permissions-remaining` (second pass: record forms, reviews, favorites, trigger launches, exact counts) are deployed. Rule of 2026-10-14
(`explorer-designer/PERMISSIONS.md`): no record, figure, search hit, sort or button of a catalog screen goes beyond
what EBX's standard table view shows the same user. Nothing below was run live yet; the unit part is
`ExplorerRightsTest` and `PermissionsSecondPassTest` (in `tools/test_local.sh`).

## 1. Test set (on a copy of the DataCatalog dataset, never the demo one)

- [ ] A non-administrator user `perm.reader` holding the catalog right CONSUME (role mapped in `AccessRight`).
- [ ] A record access rule on `Asset`: `perm.reader` cannot read the assets of one source (e.g. `SRC_HIDDEN`).
- [ ] A field hidden for the role of `perm.reader` on `Asset`: `./description`, `./sensitivity` and `./rowCount`
      (dataset permissions, "Hidden").
- [ ] A record-dependent rule on a field: `./owner` hidden on the assets of domain `HR` only (Java or script access rule).
- [ ] The role of `perm.reader` without the launch right ("Launch workflows") on the access-request and port-publication
      publications; no create right on `DataProduct`.
- [ ] Enough assets for server mode (more than one window, 300 by default) and a smaller set for client mode.

## 2. Compare with EBX's standard table view (same user, same dataset)

For each explorer (Assets, Sources, Products, Marketplace, Favorites, Home), write down the EBX number and the
explorer number side by side.

- [ ] Totals and facet counts: equal to the table view's record count with the same filter; `SRC_HIDDEN` is absent
      from the source facet and from every count.
- [ ] Cards: no description, no sensitivity chip, no row count; the "Undocumented" and "Unclassified" flags and the
      "Rows" sort are gone; the sensitivity pill row is gone.
- [ ] Record-dependent rule: an HR asset card shows no owner, no "Undocumented" flag; a search on the owner's name does
      not find HR assets (client mode, and server mode: the hit is re-checked on the record).
- [ ] Search on a word that only appears in a hidden description: zero hits, no error (before: EBX refused the
      request with a `QueryPermissionException`).
- [ ] Sort: the hidden sorts are not offered; forcing `sort=rows` in the AJAX call answers in name order.
- [ ] Lineage tab and journey: no edge to an asset of `SRC_HIDDEN`; an edge row hidden by its own rule is absent.
- [ ] Product explorer: no "New data product" button; no Publish / Simulate on ports; the late and waiting figures
      are gone if their fields are hidden.
- [ ] Marketplace: no "Request access" button; posting `ftmkAsset=<hidden asset key>` by hand answers "This item is
      not available to you" and writes nothing.
- [ ] Favorites: starring a hidden asset by its key (AJAX `key=`) answers like an unknown key; an existing favorite
      whose asset became hidden is neither listed nor counted.
- [ ] REST: `POST /v1/ports/{id}/publish` on a hidden port answers 404, on a visible port without launch right 403.
- [ ] MCP `catalog_search` / `describe_asset` as `perm.reader`: no hidden field in the answer, `SRC_HIDDEN` absent.

## 3. Record forms (second pass)

Open, as `perm.reader`, an asset of each kind (visible source, HR domain), a source, a column, a data product, a port and
an alert, and compare with EBX's default form of the same record (remove `recordForm` from a COPY of the model, or use
Data Services as the user).

- [ ] Hero: no value of a hidden field (title, chips, trust badge); every figure equals the count of the EBX table view
      with the same filter as the user (Columns, Upstream / Downstream, Drift, Open requests, Open alerts...); a figure
      whose filter reads a hidden field (`./driftFlag` hidden) shows a dash.
- [ ] Columns tab: no column EBX hides, no value of a hidden column field, no tag or term the user may not read; no
      "Classify" button without the TagReview service permission on the asset; no "Re-profile" without the
      ebx-connectors service permission on the flow's table.
- [ ] Lineage tab and impact: no edge to an asset of `SRC_HIDDEN`; an impact reached only THROUGH a hidden asset is
      absent too (before: it was listed when its own asset was readable); owners named by code when the Person is hidden.
- [ ] Related tabs (requests, alerts, assets of a source...): a row whose link field is hidden on it is absent; a column
      of the related table hidden in the dataset is not drawn.
- [ ] Ports tab and port form: no Publish / Simulate without write access on the port or without launch right; the
      target source is not named when hidden.
- [ ] Flows tab: no Run without the ebx-connectors service permission. Alert evidence: column, asset, history and
      impacts only when readable. Policies: no tag the user may not read.
- [ ] An administrator subject to a record access rule (a Java rule that hides `SRC_HIDDEN` from everyone) does not see
      those assets in any pane either.

## 4. Reviews, favorites, launches (second pass)

- [ ] Tag review (from Classify and from the CatalogTagReview work item): suggestions of a column the reviewer may not
      read are neither listed, counted nor decided (post their ids by hand: nothing changes).
- [ ] Glossary review: same for term suggestions; the term filter lists only readable terms.
- [ ] Bulk governance preview: a hidden asset or tag answers "Record does not exist"; hidden edges do not propagate.
- [ ] Favorites: a favorite whose asset became hidden is absent from the explorer's favorite facet, the marketplace
      stars, the home and the Favorites page; it is back when the rule is removed.
- [ ] Trigger launches: as a steward WITHOUT "Launch workflows" on CatalogTagReview, create a PENDING tag suggestion:
      no work item, one warning in `kernel.log`; with the right, the work item opens. As a consumer without the right on
      CatalogAccessRequest, create an AccessRequest through Data Services: status NOT_ROUTED with the reason. As a writer
      without the right on CatalogAlertDispatch, an alert stays NEW (one warning).
- [ ] Note: the shipped models grant the launch right to administrators only; grant it before the demo.

## 5. Changes of rights while the screens are open

- [ ] Remove the record rule: the assets of `SRC_HIDDEN` appear within 60 s, in the cards AND in the counts, and the
      columns-per-asset / drift-per-source figures follow (visible-set token of every table in the index key).
- [ ] Hide a further field: within 60 s, its facet, sort and flags disappear (fingerprint of hidden fields in the
      index key).
- [ ] Record-dependent rule (`./owner` hidden on HR assets) in server mode (more than one window, at most 5,000 assets):
      the HR assets are not counted under "Undocumented" any more, the owner facet of products follows the same rule,
      sorting by rows puts an asset whose row count is hidden with the empty ones; change the rule: within 60 s.

## 6. Cost (Vol100k)

- [ ] Time of the first and of a cached explorer rendering for `admin` and for `perm.reader`; the keys-only request
      per table and minute (visible keys and visible tokens); the per-record mask pass of a table of 5,000 records (one
      permission evaluation per record and field visible in the dataset); above 5,000 the info line in `kernel.log`.
- [ ] Time of an asset form with 1,000 columns (exact counts read at most 5,000 rows per figure).

## 7. Known approximations (by design, see `FieldAccess`, `IndexCache`)

- Above 5,000 readable records of a table, facet counts and sort keys of a server-mode index answer record-dependent
  field rules at the dataset level (the engine's own limit, Javadoc of `QueryPermissionException`), logged once per
  table; above 100,000 readable records the visible-set token is the record count only; a record-form figure over more
  than 5,000 rows is the engine's count (logged once).
- Record-dependent field rules on a child table feeding a parent figure (a column's drift or tags in its asset's flags
  and trust score, a product's member list in the asset's product facet) are applied at the dataset level.
- Record labels (`Adaptation.getLabel`) are computed by EBX without field rules, as in its own screens; workflow labels
  of a launched review or request are seen by the work item's receivers; port coverage texts (`PortCoverage`) and
  external approval pages (token links, `ApprovalResource`) are outside the field layer.
- 60 s of delay on a change of rights that touches no table date.
