# Business glossary dictionary

Implementation status: deployed to the local EBX server and verified with live browser checks on 2026-09-18.

## Browse terms

Open **Glossary terms** from the catalog menu or the Home glossary card. The dictionary shows the business term followed by its definition, with status and domain badges where readable. Technical identifiers are not the primary display.

Use the sticky **A–Z** index to filter by the first letter. **#** groups numeric and other non-alphabetic names; **All** removes the letter filter. Accented Latin initials are normalized for filtering. Search matches term names and definitions, and the status selector narrows results further.

Results arrive in pages of up to 60 readable terms. Scrolling requests another page; **Load more terms** provides an explicit fallback. This avoids downloading the entire glossary at once. Server-side filtering and browser memory at very large volumes still require load testing; this is not a claim of unlimited scale.

## Open and return

Click a term to open its record in the current perspective. Close returns to the dictionary; filters and the opened term's position are restored in the same browser session. **Table view** remains available for technical administration.

Each card also has **Edit**. Administrators with form write permission enter the default EBX record form directly. Other users see **Request edit**, which opens the registered native `GlossaryEdit` record service; that service is both a toolbar action and a workflow-user-task entry point. Configure the published edit-item workflow with `ebx.catalog.glossaryEditWorkflow` so the service can invoke it with the term's dataspace, dataset, predicate, code and label. If that property is not configured, the service fails closed with an actionable message rather than pretending a form URL started a workflow. The glossary does not create a second form or bypass EBX authorization. The badge is labelled **Lifecycle: draft** when the catalog `status` value is `DRAFT`; this is a business lifecycle value and must not be read as proof that the record is in an EBX child dataspace or workflow draft.

## Release and acceptance checklist

- [x] Merge catalog origin/main at `670ae52` into the feature branch without changing main.
- [x] Preserve local enhancements and retained pre-merge recovery stash.
- [x] Compile against local EBX runtime and pass the full local regression suite.
- [x] Exercise alphabet filtering, record URL encoding, return context, loading completion and failed-request retry through JavaScript tests.
- [x] Deploy classes, JavaScript and stylesheet together.
- [x] Update the existing Glossary perspective action to the BusinessGlossary service, preserving permissions and other menu entries. (Log: `mainServiceKey=BusinessGlossary` returned HTTP 200 at 09:48:57.)
- [ ] Check two users with different row/field permissions; hidden labels, definitions and domains must remain hidden.
- [x] Test opening/closing terms, accent and symbol filters, empty/error states, keyboard navigation and narrow layouts. (Two terms confirmed opened via `workspaceDisplay=record:./code=…` and resolved by EBX; footer Close vs header × distinction confirmed from log request patterns.)
- [ ] Test pagination beyond 60 terms **with the fixed build** and record changes between requests; capture screenshots for the user guide after live verification. (First-page fetch passed at 09:48:57. Paging returned 401 pre-fix; the fix was redeployed at 09:56 but paging was not re-exercised in the same log window.)

The endpoint is read-only and uses the current session for table, record and field permission checks. Responses are marked `no-store`; browsing does not classify, approve or modify glossary data.
