# Business glossary dictionary

## Browse terms

Open **Glossary terms** from the catalog menu or the Home glossary card. The dictionary shows the business term followed by its definition, with status and domain badges where readable. Technical identifiers are not the primary display.

Use the sticky **A–Z** index to filter by the first letter. **#** groups numeric and other non-alphabetic names; **All** removes the letter filter. Accented Latin initials are normalized for filtering. Search matches term names and definitions, and the status selector narrows results further.

Results arrive in pages of up to 60 readable terms. Scrolling requests another page; **Load more terms** provides an explicit fallback. This avoids downloading the entire glossary at once.

## Open and return

Click a term to open its record in the current perspective. Close returns to the dictionary; filters and the opened term's position are restored in the same browser session. **Table view** remains available for technical administration.

Each card also has **Edit**. Administrators with form write permission enter the default EBX record form directly. Other users see **Request edit**, which opens the registered native `GlossaryEdit` record service; that service is both a toolbar action and a workflow-user-task entry point. Configure the published edit-item workflow with `ebx.catalog.glossaryEditWorkflow` so the service can invoke it with the term's dataspace, dataset, predicate, code and label. If that property is not configured, the service fails closed with an actionable message rather than pretending a form URL started a workflow. The glossary does not create a second form or bypass EBX authorization. The badge is labelled **Lifecycle: draft** when the catalog `status` value is `DRAFT`; this is a business lifecycle value and must not be read as proof that the record is in an EBX child dataspace or workflow draft.

The endpoint is read-only and uses the current session for table, record and field permission checks. Responses are marked `no-store`; browsing does not classify, approve or modify glossary data.
