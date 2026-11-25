# Catalog Home rollout checklist

This change adds a Home service and category-colored menu definition. It does not deploy itself or change the currently running perspective.

## Before deployment

- Run `bash tools/test_local.sh` against the actual server libraries; check schema parity and new homepage tests.
- Review the full current working tree: earlier reliability/governance changes remain separate release gates.
- Back up catalog data, current deployed artifacts and the existing perspective definition/permissions. Confirm restoration is possible.
- Validate permissions with two EBX users with different record/field access. Counts, rows, health groups and labels must not expose hidden records or fields.
- Inspect the actual EBX page at wide and narrow sizes, with keyboard navigation and high-contrast selected menu items.

## Installation

- Register `CatalogHome` through CatalogSchemaExtensions and deploy compiled classes plus stylesheet/icon resources together. Follow the module's restart requirements after class changes.
- Install the new Home entry using the supported perspective tooling, preserving Marketplace and existing custom menu entries and permissions.
- The existing additive perspective installer does not change icons on already-present entries. Review its icon-difference report or the supported explicit update process before assuming colors have changed on a live perspective.
- Do not change the user's default landing action without confirming the perspective setting and preserving its previous value for rollback.
- Do not overwrite global EBX CSS or other perspectives to achieve category colors.

## Acceptance

- Home and Marketplace both open via generated navigation, not captured session action numbers.
- Denied/unavailable/partial counts are distinguishable from actual zero. Scope-limited lists are not labeled as global top rankings.
- Search scope is described accurately; it is not full-text document search until indexing exists.
- Workflow shortcut does not imply live task-list querying unless that capability has been verified.
- Category colors are consistent on sidebar and dashboard, while health states retain separate labeled indicators.
- Failed or inaccessible queries display no raw exceptions or source secrets.
- Roll back artifacts and perspective changes together if acceptance fails; use the backed-up data/migration procedure when schemas changed, not binary rollback alone.
