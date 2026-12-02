package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationHome;
import com.onwbp.adaptation.AdaptationName;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.instance.HomeKey;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Turns OpenLineage {@code RunEvent}s into catalog rows.
 * <ul>
 * <li>{@code job} → {@code Job} (by namespace + name): last run time and status, orchestrator guessed
 * from the producer, source code and documentation facets.</li>
 * <li>{@code run} → {@code Run} (by job + runId): started at the first event, ended at a terminal one.</li>
 * <li>{@code inputs} / {@code outputs} → assets, resolved through the {@code Source.lineageNamespace}
 * of the dataset namespace, else by qualified name across sources; unknown datasets become assets of
 * a source created for the namespace, unknown fields become columns.</li>
 * <li>{@code outputs[].facets.columnLineage.fields.<field>.inputFields[]} → one column-level
 * {@code LineageEdge} per input field (transformation type and description kept), plus one
 * asset-level edge per input × output when no column lineage is given.</li>
 * </ul>
 * One event = one transaction; an event that fails is reported and the others go through.
 */
public final class OpenLineageImporter
{
	static final ObjectMapper MAPPER = new ObjectMapper();

	/** Counters and messages of one import. */
	public static final class Report
	{
		public int events, declarations, jobs, runs, edges, edgesRetired, assetsCreated, columnsCreated, columnsPruned, sourcesCreated, assetsRefreshed;
		/** 2026-12-02: assets whose empty description came from a {@code documentation} facet, whose empty owner from an {@code ownership} facet. */
		public int assetsDocumented, ownersSet;
		public boolean dryRun;
		public final List<String> errors = new ArrayList<String>();
		public final List<String> details = new ArrayList<String>();

		public ObjectNode toJson()
		{
			final ObjectNode out = OpenLineageImporter.MAPPER.createObjectNode();
			out.put("dryRun", this.dryRun);
			out.put("events", this.events);
			out.put("declarations", this.declarations);
			out.put("jobs", this.jobs);
			out.put("runs", this.runs);
			out.put("edges", this.edges);
			out.put("edgesRetired", this.edgesRetired);
			out.put("assetsCreated", this.assetsCreated);
			out.put("columnsCreated", this.columnsCreated);
			out.put("columnsPruned", this.columnsPruned);
			out.put("sourcesCreated", this.sourcesCreated);
			out.put("assetsRefreshed", this.assetsRefreshed);
			out.put("assetsDocumented", this.assetsDocumented);
			out.put("ownersSet", this.ownersSet);
			final ArrayNode errors = out.putArray("errors");
			for (final String e : this.errors) errors.add(e);
			final ArrayNode details = out.putArray("details");
			for (final String d : this.details) details.add(d);
			return out;
		}
	}

	private final Repository repository;
	private final Session session;
	private final Adaptation dataset;
	/** Business-key lookups of the current {@link #importEvents} call (audit D-07); null outside one. */
	private OpenLineageLookups lookups;

	public OpenLineageImporter(final Repository pRepository, final Session pSession)
	{
		this.repository = pRepository;
		this.session = pSession;
		this.dataset = CatalogInstaller.dataset(pRepository);
	}

	public Report importEvents(final JsonNode pBody, final boolean pDryRun)
	{
		final Report report = new Report();
		report.dryRun = pDryRun;
		if (this.dataset == null)
		{
			report.errors.add("Dataset DataCatalog not found");
			return report;
		}
		final List<JsonNode> events = new ArrayList<JsonNode>();
		if (pBody.isArray())
		{
			for (final JsonNode e : pBody) events.add(e);
		}
		else if (pBody.has("events") && pBody.get("events").isArray())
		{
			for (final JsonNode e : pBody.get("events")) events.add(e);
		}
		else
		{
			events.add(pBody);
		}
		if (events.size() > OpenLineageLimits.maxEvents())
		{
			// audit D2-05: the route refuses first (413); a caller that reaches the importer another way gets the same bound
			report.errors.add(OpenLineageLimits.CODE_EVENTS + ": " + events.size() + " events, at most " + OpenLineageLimits.maxEvents() + " per call (property "
				+ OpenLineageLimits.PROP_EVENTS + "): split the batch");
			return report;
		}
		this.lookups = new OpenLineageLookups(this.dataset);
		for (final JsonNode event : events)
		{
			if (!event.isObject() || !event.has("job"))
			{
				report.errors.add("Not a RunEvent (no job): " + OpenLineageImporter.cut(event.toString(), 120));
				continue;
			}
			report.events++;
			final ProcedureResult result = ProgrammaticService.createForSession(this.session, this.dataset.getHome()).execute(new Procedure()
			{
				@Override
				public void execute(final ProcedureContext pContext) throws Exception
				{
					pContext.setAllPrivileges(true);
					OpenLineageImporter.this.importOne(pContext, event, report);
					if (pDryRun)
					{
						throw new DryRunRollback();
					}
				}
			});
			if (result.hasFailed() && !OpenLineageImporter.isDryRunRollback(result))
			{
				report.errors.add(OpenLineageImporter.jobLabel(event) + ": " + result.getExceptionFullMessage(java.util.Locale.ENGLISH));
			}
			if (pDryRun || result.hasFailed())
			{
				// the event's transaction was rolled back: the rows it created, and the index entries made for them, are gone
				this.lookups.reset();
			}
		}
		this.lookups = null;
		return report;
	}

	/** Thrown at the end of a dry run to roll the transaction back. */
	static final class DryRunRollback extends RuntimeException
	{
		private static final long serialVersionUID = 1L;
	}

	/** True when the procedure failed only because of the dry-run rollback (EBX wraps it in an OperationException). */
	private static boolean isDryRunRollback(final ProcedureResult pResult)
	{
		for (Throwable t = pResult.getException(); t != null; t = t.getCause())
		{
			if (t instanceof DryRunRollback)
			{
				return true;
			}
		}
		return String.valueOf(pResult.getExceptionFullMessage(java.util.Locale.ENGLISH)).contains("DryRunRollback");
	}

	private static String jobLabel(final JsonNode pEvent)
	{
		final JsonNode job = pEvent.path("job");
		return job.path("namespace").asText("?") + "/" + job.path("name").asText("?");
	}

	// ------------------------------------------------------------------ one event

	// package-private on purpose: called from the anonymous Procedure without a compiler-specific synthetic accessor
	void importOne(final ProcedureContext pContext, final JsonNode pEvent, final Report pReport) throws Exception
	{
		final String eventType = pEvent.path("eventType").asText("OTHER").toUpperCase(java.util.Locale.ENGLISH);
		final Date eventTime = OpenLineageImporter.date(pEvent.path("eventTime").asText(null));
		final String producer = pEvent.path("producer").asText(null);
		final JsonNode job = pEvent.path("job");
		// a JobEvent (no run, no eventType) is design-time lineage — the job's whole current lineage, not something that ran
		final boolean declared = !pEvent.has("run") && !pEvent.has("eventType");
		final Date seenAt = declared ? null : eventTime;
		final String namespace = job.path("namespace").asText("");
		final String name = job.path("name").asText("");
		if (name.isEmpty())
		{
			throw new IllegalArgumentException("job.name is required");
		}

		// Job
		final AdaptationTable jobs = this.dataset.getTable(CatalogPaths.JOB);
		Adaptation jobRow = this.lookups.job(namespace, name);
		final boolean jobIsNew = jobRow == null;
		if (declared)
		{
			pReport.declarations++;
			if (jobRow == null && pEvent.path("inputs").size() == 0 && pEvent.path("outputs").size() == 0)
			{
				pReport.details.add("nothing to retire: job " + namespace + "/" + name + " is unknown");
				return;
			}
		}
		final ValueContextForUpdate jobValues = jobRow == null ? pContext.getContextForNewOccurrence(jobs) : pContext.getContext(jobRow.getAdaptationName());
		jobValues.setValue(namespace, CatalogPaths.Job.NAMESPACE);
		jobValues.setValue(name, CatalogPaths.Job.NAME);
		jobValues.setValue(OpenLineageImporter.orchestrator(producer, namespace, job), CatalogPaths.Job.ORCHESTRATOR);
		// Lot 25: the ebx_connectors run facet ties the job back to the Connectors mapping or product publication that ran it.
		final String externalId = OpenLineageImporter.externalId(pEvent);
		if (externalId != null && jobValues.getNode(CatalogPaths.Job.EXTERNAL_ID) != null)
		{
			jobValues.setValue(OpenLineageImporter.cut(externalId, 200), CatalogPaths.Job.EXTERNAL_ID);
		}
		if (!declared && OperationalMetadata.replace(jobRow==null?null:(Date)jobRow.get(CatalogPaths.Job.LAST_RUN_AT),
            jobRow==null?null:jobRow.getString(CatalogPaths.Job.LAST_RUN_STATUS),eventTime,OpenLineageImporter.runStatus(eventType)))
		{
			// a declaration is not a run: the last run of the job stays what it was
			if (eventTime != null) jobValues.setValue(eventTime, CatalogPaths.Job.LAST_RUN_AT);
			jobValues.setValue(OpenLineageImporter.runStatus(eventType), CatalogPaths.Job.LAST_RUN_STATUS);
		}
		final String doc = job.path("facets").path("documentation").path("description").asText(null);
		if (doc != null && !doc.isEmpty()) jobValues.setValue(OpenLineageImporter.cut(doc, 2000), Path.parse("./description"));
		final String url = job.path("facets").path("sourceCodeLocation").path("url").asText(null);
		if (url != null && !url.isEmpty()) jobValues.setValue(OpenLineageImporter.cut(url, 1000), Path.parse("./sourceCodeLocation"));
		jobRow = jobRow == null ? pContext.doCreateOccurrence(jobValues, jobs) : pContext.doModifyContent(jobRow, jobValues);
		if (jobIsNew)
		{
			this.lookups.jobCreated(jobRow, namespace, name);
		}
		pReport.jobs++;

		// Run
		Adaptation runRow = null;
		final String runId = pEvent.path("run").path("runId").asText(null);
		if (runId != null && !runId.isEmpty())
		{
			final AdaptationTable runs = this.dataset.getTable(CatalogPaths.RUN);
			runRow = this.lookups.run(jobRow, runId);
			final boolean runIsNew = runRow == null;
			final ValueContextForUpdate runValues = runRow == null ? pContext.getContextForNewOccurrence(runs) : pContext.getContext(runRow.getAdaptationName());
			runValues.setValue(jobRow.getOccurrencePrimaryKey().format(), CatalogPaths.Run.JOB);
			runValues.setValue(runId, CatalogPaths.Run.EXTERNAL_RUN_ID);
            final Date oldStart=runRow==null?null:(Date)runRow.get(CatalogPaths.Run.STARTED_AT);
            final Date oldEnd=runRow==null?null:(Date)runRow.get(CatalogPaths.Run.ENDED_AT);
            final Date oldEvent=runRow==null?null:(Date)runRow.get(Path.parse("./lastEventAt"));
			if (eventTime != null && "START".equals(eventType) && (oldStart==null || eventTime.before(oldStart)))
			{
				runValues.setValue(eventTime, CatalogPaths.Run.STARTED_AT);
			}
            final boolean latest=OperationalMetadata.replace(oldEvent,runRow==null?null:runRow.getString(CatalogPaths.Run.STATUS),eventTime,OpenLineageImporter.runStatus(eventType));
			if (latest && OperationalMetadata.terminal(eventType))
			{
				runValues.setValue(eventTime, CatalogPaths.Run.ENDED_AT);
			}
            if(latest) {
                runValues.setValue(OpenLineageImporter.runStatus(eventType), CatalogPaths.Run.STATUS);
                runValues.setValue(eventTime,Path.parse("./lastEventAt"));
            }
            final Date actualStart=eventTime!=null&&"START".equals(eventType)&&(oldStart==null||eventTime.before(oldStart))?eventTime:oldStart;
            final Date actualEnd=latest&&OperationalMetadata.terminal(eventType)?eventTime:oldEnd;
            runValues.setValue(actualStart!=null&&actualEnd!=null&&!actualEnd.before(actualStart)?java.math.BigDecimal.valueOf(actualEnd.getTime()-actualStart.getTime()):null,Path.parse("./durationMs"));
			if (producer != null) runValues.setValue(OpenLineageImporter.cut(producer, 500), CatalogPaths.Run.PRODUCER);
			final String message = pEvent.path("run").path("facets").path("errorMessage").path("message").asText(null);
			if (message != null) runValues.setValue(OpenLineageImporter.cut(message, 2000), CatalogPaths.Run.MESSAGE);
			runRow = runRow == null ? pContext.doCreateOccurrence(runValues, runs) : pContext.doModifyContent(runRow, runValues);
			if (runIsNew)
			{
				this.lookups.runCreated(runRow, jobRow, runId);
			}
			pReport.runs++;
		}

		// Datasets → assets (and their schema facet → columns); a declaration does not mark them as seen
		final java.util.Set<String> touched = new java.util.HashSet<String>();
		final List<ObjectNode> observations = new ArrayList<ObjectNode>();
		final List<Adaptation> inputs = new ArrayList<Adaptation>();
		final List<Adaptation> outputs = new ArrayList<Adaptation>();
		for (final JsonNode in : pEvent.path("inputs"))
		{
			final Adaptation asset = this.asset(pContext, in, seenAt, pReport);
			if (asset != null) inputs.add(asset);
		}
		for (final JsonNode out : pEvent.path("outputs"))
		{
			final Adaptation asset = this.asset(pContext, out, seenAt, pReport);
			if (asset == null) continue;
			outputs.add(asset);
            if(!declared && eventTime!=null && runRow!=null) {
                final Adaptation current=this.dataset.getTable(CatalogPaths.ASSET).lookupAdaptationByPrimaryKey(asset.getOccurrencePrimaryKey());
                final Date previous=(Date)current.get(Path.parse("./lastLoadEventAt"));
                final String status=OpenLineageImporter.runStatus(eventType);
                final boolean latest=OperationalMetadata.replace(previous,current.getString(Path.parse("./lastLoadStatus")),eventTime,status);
                final Date lastSuccess=(Date)current.get(Path.parse("./lastLoadAt"));
                final boolean success="COMPLETE".equals(eventType)&&(lastSuccess==null||!eventTime.before(lastSuccess));
                if(latest||success) {
                    final ValueContextForUpdate values=pContext.getContext(current.getAdaptationName());
                    if(latest) {
                    values.setValue(eventTime,Path.parse("./lastLoadEventAt"));
                    values.setValue(status,Path.parse("./lastLoadStatus"));
                    values.setValue(pEvent.path("run").path("runId").asText(""),Path.parse("./lastLoadRun"));
                    }
                    if(success) {
                        values.setValue(eventTime,Path.parse("./lastLoadAt"));
                        final java.math.BigDecimal writtenRows=OpenLineageImporter.outputStatisticsRowCount(out);
                        values.setValue(writtenRows,Path.parse("./lastLoadRowsWritten"));
                        final java.math.BigDecimal assetRowCount=OpenLineageImporter.assetRowCount(pEvent,out,writtenRows);
                        // unlike lastLoadRowsWritten (always this run's own value, cleared when unknown), an
                        // unresolved total must never overwrite a previously known one: only set when found.
                        if(assetRowCount!=null)values.setValue(assetRowCount,CatalogPaths.Asset.ROW_COUNT);
                    }
                    pContext.doModifyContent(current,values);
                }
            }
			final JsonNode fields = out.path("facets").path("columnLineage").path("fields");
			boolean columnLevel = false;
			if (fields.isObject())
			{
				final Iterator<Map.Entry<String, JsonNode>> it = fields.fields();
				while (it.hasNext())
				{
					final Map.Entry<String, JsonNode> field = it.next();
					final Adaptation toColumn = this.column(pContext, asset, field.getKey(), null, seenAt, pReport);
					final JsonNode spec = field.getValue();
					final String legacyType = spec.path("transformationType").asText(null);
					final String legacyDescription = spec.path("transformationDescription").asText(null);
					for (final JsonNode inField : spec.path("inputFields"))
					{
						final Adaptation fromAsset = this.assetByName(pContext, inField.path("namespace").asText(""), inField.path("name").asText(""), seenAt, pReport);
						if (fromAsset == null) continue;
						final Adaptation fromColumn = this.column(pContext, fromAsset, inField.path("field").asText(""), null, seenAt, pReport);
						String type = legacyType;
						String description = legacyDescription;
						for (final JsonNode t : inField.path("transformations"))
						{
							type = t.path("subtype").asText(t.path("type").asText(type));
							final String d = t.path("description").asText(null);
							if (d != null && !d.isEmpty()) description = d;
						}
						touched.add(this.edge(pContext, fromAsset, fromColumn, asset, toColumn, jobRow, runRow, OpenLineageImporter.transformationType(type), description,
							eventTime, declared, pReport, observations).getOccurrencePrimaryKey().format());
						columnLevel = true;
					}
				}
			}
			if (!columnLevel)
			{
				for (final Adaptation in : inputs)
				{
					touched.add(this.edge(pContext, in, null, asset, null, jobRow, runRow, "UNKNOWN", null, eventTime, declared, pReport, observations).getOccurrencePrimaryKey().format());
				}
			}
		}
		if (runRow!=null) RunLineageSnapshots.capture(pContext,this.dataset,runRow,observations,inputs,outputs);
		if (declared)
		{
			this.retireEdges(pContext, jobRow, touched, pReport);
			// columns an earlier declaration invented on a scanned table, now unused: gone with their retired edges
			final java.util.Set<String> assetIds = new java.util.LinkedHashSet<String>();
			for (final Adaptation a : inputs) assetIds.add(a.getOccurrencePrimaryKey().format());
			for (final Adaptation a : outputs) assetIds.add(a.getOccurrencePrimaryKey().format());
			pReport.columnsPruned += ColumnPlaceholders.prune(pContext, this.dataset, assetIds, pReport.details);
		}
		// a successful run reloaded its outputs: their data is as fresh as the event (and so are the
		// products that contain them); START, FAIL, ABORT and declarations refresh nothing
		if (!declared && "COMPLETE".equals(eventType) && eventTime != null)
		{
			for (final Adaptation output : outputs)
			{
				// JobTrigger may already have moved the date while the job row was written: count the
				// outputs that carry this refresh, not only those this call moved
				Freshness.refreshed(pContext, output, eventTime);
				if (Freshness.refreshedSince(output, eventTime)) pReport.assetsRefreshed++;
			}
		}
	}

	/**
	 * A declaration is the job's whole current lineage: its active edges it no longer lists (a rule
	 * removed, a mapping deactivated or deleted) are deactivated — kept for history, hidden from the
	 * lineage views.
	 */
	private void retireEdges(final ProcedureContext pContext, final Adaptation pJob, final java.util.Set<String> pKept, final Report pReport) throws Exception
	{
		final Request request = this.dataset.getTable(CatalogPaths.LINEAGE_EDGE).createRequest();
		request.setXPathFilter("./job=" + OpenLineageImporter.q(pJob.getOccurrencePrimaryKey().format()) + " and ./active=true");
		final List<Adaptation> stale = new ArrayList<Adaptation>();
		final RequestResult rows = request.execute();
		try
		{
			for (Adaptation e = rows.nextAdaptation(); e != null; e = rows.nextAdaptation())
			{
				if (!pKept.contains(e.getOccurrencePrimaryKey().format())) stale.add(e);
			}
		}
		finally
		{
			rows.close();
		}
		for (final Adaptation e : stale)
		{
			final ValueContextForUpdate row = pContext.getContext(e.getAdaptationName());
			row.setValue(Boolean.FALSE, CatalogPaths.LineageEdge.ACTIVE);
			pContext.doModifyContent(e, row);
			pReport.edgesRetired++;
		}
		if (!stale.isEmpty())
		{
			pReport.details.add(stale.size() + " edge(s) of job " + pJob.getString(CatalogPaths.Job.NAME) + " retired");
		}
	}

	// ------------------------------------------------------------------ resolution

	private Adaptation source(final ProcedureContext pContext, final String pNamespace, final Report pReport) throws Exception
	{
		final AdaptationTable sources = this.dataset.getTable(CatalogPaths.SOURCE);
		Adaptation source = pNamespace.isEmpty() ? null : this.lookups.source(pNamespace);
		if (source != null)
		{
			return source;
		}
		// a source for the namespace, so that the asset has somewhere to live. Audit D2-09: the readable identifier of earlier versions
		// is kept while it belongs to this namespace; when another namespace already holds it (or none fits), a SHA-256 digest of the
		// namespace makes the identifier, so two namespaces can never share a source.
		final String readable = OpenLineageImporter.readableSourceId(pNamespace);
		final String legacyLong = OpenLineageImporter.legacyLongSourceId(pNamespace);
		String id = readable;
		if (legacyLong != null)
		{
			final Adaptation old = sources.lookupAdaptationByPrimaryKey(com.onwbp.adaptation.PrimaryKey.parseString(legacyLong));
			if (old != null && OpenLineageImporter.sameNamespace(old, pNamespace))
			{
				return old;
			}
		}
		if (readable != null)
		{
			final Adaptation held = sources.lookupAdaptationByPrimaryKey(com.onwbp.adaptation.PrimaryKey.parseString(readable));
			if (held != null)
			{
				if (OpenLineageImporter.sameNamespace(held, pNamespace))
				{
					return held;
				}
				pReport.details.add("source id " + readable + " already belongs to namespace " + held.getString(CatalogPaths.Source.LINEAGE_NAMESPACE)
					+ ": a digest-based id is used for namespace " + pNamespace);
				id = null;
			}
		}
		if (id == null)
		{
			id = OpenLineageImporter.hashedSourceId(pNamespace);
			final Adaptation held = sources.lookupAdaptationByPrimaryKey(com.onwbp.adaptation.PrimaryKey.parseString(id));
			if (held != null)
			{
				if (OpenLineageImporter.sameNamespace(held, pNamespace))
				{
					return held;
				}
				throw new IllegalStateException("OpenLineage source id " + id + " is held by another namespace (" + held.getString(CatalogPaths.Source.LINEAGE_NAMESPACE)
					+ "): refused instead of attaching the asset to the wrong source");
			}
		}
		final ValueContextForUpdate row = pContext.getContextForNewOccurrence(sources);
		row.setValue(id, CatalogPaths.Source.ID);
		row.setValue(OpenLineageImporter.cut(pNamespace.isEmpty() ? "OpenLineage (no namespace)" : pNamespace, 120), CatalogPaths.Source.LABEL);
		row.setValue(OpenLineageImporter.platformFor(pNamespace), CatalogPaths.Source.PLATFORM);
		row.setValue("PROD", CatalogPaths.Source.ENVIRONMENT);
		row.setValue(pNamespace.isEmpty() ? null : OpenLineageImporter.cut(pNamespace, 500), CatalogPaths.Source.LINEAGE_NAMESPACE);
		row.setValue("Created from OpenLineage events for namespace " + pNamespace + "; set the connector and scan it to complete the inventory.", CatalogPaths.Source.DESCRIPTION);
		row.setValue("NEVER", CatalogPaths.Source.LAST_SCAN_STATUS);
		row.setValue(Boolean.TRUE, CatalogPaths.Source.ACTIVE);
		pReport.sourcesCreated++;
		pReport.details.add("source created: " + id + " for namespace " + pNamespace);
		final Adaptation created = pContext.doCreateOccurrence(row, sources);
		this.lookups.sourceCreated(created, pNamespace);
		return created;
	}

	/** The readable source id of a namespace ({@code OL_} + its letters and digits, upper case); null when it does not fit the 40 characters. Pure. */
	static String readableSourceId(final String pNamespace)
	{
		final String id = "OL_" + OpenLineageImporter.sanitized(pNamespace);
		if (id.equals("OL_"))
		{
			return "OL_UNKNOWN";
		}
		return id.length() > 40 ? null : id;
	}

	/** The id earlier versions gave a namespace whose readable form is over 40 characters (32 first characters + hashCode); null for the others. Only used to find those rows again. */
	static String legacyLongSourceId(final String pNamespace)
	{
		final String id = "OL_" + OpenLineageImporter.sanitized(pNamespace);
		return id.length() > 40 ? id.substring(0, 32) + Integer.toHexString(pNamespace.hashCode()) : null;
	}

	/** Readable start (at most 20 characters) + 16 hexadecimal digits of the SHA-256 of the whole namespace: at most 37 characters, distinct for distinct namespaces. Pure. */
	static String hashedSourceId(final String pNamespace)
	{
		String head = ("OL_" + OpenLineageImporter.sanitized(pNamespace));
		head = head.length() > 20 ? head.substring(0, 20) : head;
		while (head.endsWith("_"))
		{
			head = head.substring(0, head.length() - 1);
		}
		try
		{
			final byte[] hash = java.security.MessageDigest.getInstance("SHA-256").digest(pNamespace.getBytes(java.nio.charset.StandardCharsets.UTF_8));
			final StringBuilder hex = new StringBuilder();
			for (int i = 0; i < 8; i++)
			{
				hex.append(Character.forDigit((hash[i] >> 4) & 0xF, 16)).append(Character.forDigit(hash[i] & 0xF, 16));
			}
			return head + "_" + hex;
		}
		catch (final java.security.NoSuchAlgorithmException ex)
		{
			throw new IllegalStateException("SHA-256 is required by the Java platform", ex);
		}
	}

	private static String sanitized(final String pNamespace)
	{
		return pNamespace.replaceAll("[^A-Za-z0-9]+", "_").replaceAll("^_+|_+$", "").toUpperCase(java.util.Locale.ENGLISH);
	}

	/** True when the source row was created for this namespace (an empty namespace: the shared row without one). */
	private static boolean sameNamespace(final Adaptation pSource, final String pNamespace)
	{
		final String stored = pSource.getString(CatalogPaths.Source.LINEAGE_NAMESPACE);
		return pNamespace.isEmpty() ? stored == null || stored.isEmpty() : OpenLineageImporter.cut(pNamespace, 500).equals(stored);
	}

	private Adaptation asset(final ProcedureContext pContext, final JsonNode pDataset, final Date pWhen, final Report pReport) throws Exception
	{
		final Adaptation asset = this.assetByName(pContext, pDataset.path("namespace").asText(""), pDataset.path("name").asText(""), pWhen, pReport);
		if (asset == null)
		{
			return null;
		}
		this.document(pContext, asset, pDataset.path("facets"), pReport);
		// schema facet: columns with their types
		for (final JsonNode f : pDataset.path("facets").path("schema").path("fields"))
		{
			this.column(pContext, asset, f.path("name").asText(""), f.path("type").asText(null), pWhen, pReport);
		}
		return asset;
	}

	/**
	 * 2026-12-02: what a dataset's facets say of the table, written only where the catalog holds nothing yet: the
	 * {@code documentation} facet's description when the asset has no description or only the lineage placeholder, and the
	 * first {@code ownership} owner that names a person of the catalog (by code, then by e-mail; a "user:" or "team:" prefix
	 * dropped) when the asset has no owner. A description or an owner set by a person or a scan is never replaced. The
	 * column descriptions of the {@code schema} facet are NOT read: a column's description is also how the catalog tells a
	 * column only named by lineage from a scanned one ({@link ColumnPlaceholders#isPlaceholder}).
	 */
	private void document(final ProcedureContext pContext, final Adaptation pAsset, final JsonNode pFacets, final Report pReport) throws Exception
	{
		final String description = OpenLineageImporter.cut(pFacets.path("documentation").path("description").asText("").trim(), 4000);
		final List<String> owners = OpenLineageImporter.ownerCandidates(pFacets.path("ownership").path("owners"));
		if (description.isEmpty() && owners.isEmpty())
		{
			return;
		}
		// the row as it is now: an earlier event of the same call may have filled it
		final Adaptation current = this.dataset.getTable(CatalogPaths.ASSET).lookupAdaptationByPrimaryKey(pAsset.getOccurrencePrimaryKey());
		if (current == null)
		{
			return;
		}
		final String had = current.getString(CatalogPaths.Asset.DESCRIPTION);
		final boolean describe = !description.isEmpty() && (had == null || had.trim().isEmpty() || ColumnPlaceholders.DESCRIPTION.equals(had));
		final String hadOwner = current.getString(CatalogPaths.Asset.OWNER);
		String owner = null;
		if (!owners.isEmpty() && (hadOwner == null || hadOwner.trim().isEmpty()))
		{
			owner = this.person(owners);
		}
		if (!describe && owner == null)
		{
			return;
		}
		final ValueContextForUpdate row = pContext.getContext(current.getAdaptationName());
		if (describe)
		{
			row.setValue(description, CatalogPaths.Asset.DESCRIPTION);
			pReport.assetsDocumented++;
		}
		if (owner != null)
		{
			row.setValue(owner, CatalogPaths.Asset.OWNER);
			pReport.ownersSet++;
			pReport.details.add("owner of " + current.getString(CatalogPaths.Asset.ASSET_KEY) + " set to " + owner + " from the ownership facet");
		}
		pContext.doModifyContent(current, row);
	}

	/** The person keys an {@code ownership.owners} list may name, in order: each name as written, then without its "user:"/"team:"-like prefix. Pure. */
	static List<String> ownerCandidates(final JsonNode pOwners)
	{
		final List<String> out = new ArrayList<String>();
		if (pOwners == null || !pOwners.isArray())
		{
			return out;
		}
		for (final JsonNode o : pOwners)
		{
			final String name = (o.isTextual() ? o.asText("") : o.path("name").asText("")).trim();
			if (name.isEmpty()) continue;
			if (!out.contains(name)) out.add(name);
			final int colon = name.indexOf(':');
			if (colon > 0 && colon < name.length() - 1)
			{
				final String bare = name.substring(colon + 1).trim();
				if (!bare.isEmpty() && !out.contains(bare)) out.add(bare);
			}
		}
		return out;
	}

	/** The key of the first active person named by one of these (code, then e-mail, case ignored for the e-mail); null when none. */
	private String person(final List<String> pNames)
	{
		final AdaptationTable people = this.dataset.getTable(CatalogPaths.PERSON);
		for (final String name : pNames)
		{
			final Adaptation byCode = people.lookupAdaptationByPrimaryKey(com.onwbp.adaptation.PrimaryKey.parseString(name));
			if (byCode != null && !Boolean.FALSE.equals(byCode.get(CatalogPaths.Person.ACTIVE))) return byCode.getOccurrencePrimaryKey().format();
		}
		for (final String name : pNames)
		{
			if (name.indexOf('@') < 0) continue;
			final Request request = people.createRequest();
			request.setXPathFilter("osd:contains-case-insensitive(./email," + ColumnPlaceholders.q(name) + ")");
			try (RequestResult result = request.execute())
			{
				for (Adaptation p; (p = result.nextAdaptation()) != null;)
				{
					if (name.equalsIgnoreCase(String.valueOf(p.getString(CatalogPaths.Person.EMAIL)).trim()) && !Boolean.FALSE.equals(p.get(CatalogPaths.Person.ACTIVE)))
					{
						return p.getOccurrencePrimaryKey().format();
					}
				}
			}
		}
		return null;
	}

	private Adaptation assetByName(final ProcedureContext pContext, final String pNamespace, final String pName, final Date pWhen, final Report pReport) throws Exception
	{
		if (pName.isEmpty())
		{
			return null;
		}
		final AdaptationTable assets = this.dataset.getTable(CatalogPaths.ASSET);
		final Adaptation known = pNamespace.isEmpty() ? null : this.lookups.source(pNamespace);
		// the spellings tried (as written, upper, lower) and the source filter are those of the predicates this replaced
		final Adaptation hit = this.lookups.asset(pName, known == null ? null : known.getString(CatalogPaths.Source.ID));
		if (hit != null)
		{
			// (2026-10-17) a run event is not a scan: it no longer moves lastSeen of an existing asset (only a scan does), see
			// the column case below; the row is created with the event time when the event is its first sighting
			return hit;
		}
		final Adaptation source = known != null ? known : this.source(pContext, pNamespace, pReport);
		final String sourceId = source.getString(CatalogPaths.Source.ID);
		final int dot = pName.lastIndexOf('.');
		final ValueContextForUpdate row = pContext.getContextForNewOccurrence(assets);
		row.setValue(sourceId, CatalogPaths.Asset.SOURCE);
		row.setValue(OpenLineageImporter.kindFor(pNamespace), CatalogPaths.Asset.KIND);
		row.setValue(dot < 0 ? null : pName.substring(0, dot), CatalogPaths.Asset.SCHEMA_NAME);
		row.setValue(dot < 0 ? pName : pName.substring(dot + 1), CatalogPaths.Asset.PHYSICAL_NAME);
		row.setValue(pName, CatalogPaths.Asset.QUALIFIED_NAME);
		// the primary key (audit D-07): the key the scan of this source gives the same table
		row.setValue(com.on.ebx.catalog.core.CatalogKeys.assetKey(sourceId, pName), CatalogPaths.Asset.ASSET_KEY);
		row.setValue(ColumnPlaceholders.DESCRIPTION, CatalogPaths.Asset.DESCRIPTION);
		row.setValue("ACTIVE", CatalogPaths.Asset.STATUS);
		row.setValue(pWhen, CatalogPaths.Asset.FIRST_SEEN);
		row.setValue(pWhen, CatalogPaths.Asset.LAST_SEEN);
		pReport.assetsCreated++;
		pReport.details.add("asset created: " + com.on.ebx.catalog.core.CatalogKeys.assetKey(sourceId, pName));
		final Adaptation created = pContext.doCreateOccurrence(row, assets);
		this.lookups.assetCreated(created, sourceId, pName);
		return created;
	}

	private Adaptation column(final ProcedureContext pContext, final Adaptation pAsset, final String pName, final String pType, final Date pWhen, final Report pReport) throws Exception
	{
		if (pName.isEmpty())
		{
			return null;
		}
		final AdaptationTable columns = this.dataset.getTable(CatalogPaths.COLUMN);
		final String assetId = pAsset.getOccurrencePrimaryKey().format();
		final Adaptation hit = this.lookups.column(assetId, pName);
		if (hit != null)
		{
			// (2026-10-17) Column.lastSeen belongs to the scan of the source. A run event names the columns of a dataset
			// (schema facet, column lineage) whether or not the source still returns them: moving lastSeen here made a column
			// that had vanished at the source look as fresh as the others (the landing load of a file source stamped all
			// 14 columns of FIDELITEMEMBRES, the stale one included). Existing rows are left alone; a new row gets the event time.
			return hit;
		}
		final ValueContextForUpdate row = pContext.getContextForNewOccurrence(columns);
		row.setValue(assetId, CatalogPaths.Column.ASSET);
		row.setValue(pName, CatalogPaths.Column.NAME);
		// the primary key (audit D-07): the key the scan of the source gives the same column
		row.setValue(com.on.ebx.catalog.core.CatalogKeys.columnKey(assetId, pName), CatalogPaths.Column.COLUMN_KEY);
		if (pType != null && !pType.isEmpty())
		{
			row.setValue(OpenLineageImporter.normalisedType(pType), CatalogPaths.Column.DATA_TYPE);
			row.setValue(OpenLineageImporter.cut(pType, 255), CatalogPaths.Column.NATIVE_TYPE);
		}
		row.setValue(ColumnPlaceholders.DESCRIPTION, CatalogPaths.Column.DESCRIPTION);
		row.setValue("ACTIVE", CatalogPaths.Column.STATUS);
		row.setValue(pWhen, CatalogPaths.Column.FIRST_SEEN);
		row.setValue(pWhen, CatalogPaths.Column.LAST_SEEN);
		pReport.columnsCreated++;
		final Adaptation created = pContext.doCreateOccurrence(row, columns);
		this.lookups.columnCreated(created, assetId, pName);
		return created;
	}

	/**
	 * Upserts one edge. An observed edge (a run event) is origin OPENLINEAGE, confidence 100; a declared
	 * one is DECLARED, confidence 90, unless the edge was already observed or read from the platform,
	 * which a declaration never downgrades — and a declaration does not move {@code lastSeen}.
	 */
	private Adaptation edge(final ProcedureContext pContext, final Adaptation pFromAsset, final Adaptation pFromColumn, final Adaptation pToAsset,
		final Adaptation pToColumn, final Adaptation pJob, final Adaptation pRun, final String pType, final String pDescription, final Date pWhen,
		final boolean pDeclared, final Report pReport, final List<ObjectNode> pObservations) throws Exception
	{
		final AdaptationTable edges = this.dataset.getTable(CatalogPaths.LINEAGE_EDGE);
		final String fromAssetId = pFromAsset.getOccurrencePrimaryKey().format();
		final String toAssetId = pToAsset.getOccurrencePrimaryKey().format();
		final String fromColumnId = pFromColumn == null ? null : pFromColumn.getOccurrencePrimaryKey().format();
		final String toColumnId = pToColumn == null ? null : pToColumn.getOccurrencePrimaryKey().format();
		// the primary key (audit D-07), the one the platform lineage flows write: both origins converge on one row, found by key
		final String edgeKey = com.on.ebx.catalog.core.CatalogKeys.edgeKey(fromAssetId, fromColumnId, toAssetId, toColumnId);
		final Adaptation existing = this.lookups.edge(edgeKey);
		final ValueContextForUpdate row = existing == null ? pContext.getContextForNewOccurrence(edges) : pContext.getContext(existing.getAdaptationName());
		if (existing == null)
		{
			row.setValue(edgeKey, CatalogPaths.LineageEdge.EDGE_KEY);
		}
		row.setValue(pFromAsset.getOccurrencePrimaryKey().format(), CatalogPaths.LineageEdge.FROM_ASSET);
		row.setValue(pFromColumn == null ? null : pFromColumn.getOccurrencePrimaryKey().format(), CatalogPaths.LineageEdge.FROM_COLUMN);
		row.setValue(pToAsset.getOccurrencePrimaryKey().format(), CatalogPaths.LineageEdge.TO_ASSET);
		row.setValue(pToColumn == null ? null : pToColumn.getOccurrencePrimaryKey().format(), CatalogPaths.LineageEdge.TO_COLUMN);
		final Date lastSeen = existing == null ? null : (Date)existing.get(CatalogPaths.LineageEdge.LAST_SEEN);
		// A late/unknown-time run retains its own snapshot, but cannot replace current topology metadata.
		final boolean current = existing == null || (!pDeclared && newerObservation(lastSeen,pWhen));
		final String existingOrigin = existing == null ? null : existing.getString(CatalogPaths.LineageEdge.ORIGIN);
		final boolean declarationCanUpdate = pDeclared && !"OPENLINEAGE".equals(existingOrigin) && !"PLATFORM".equals(existingOrigin);
		if (current || declarationCanUpdate) {
		row.setValue(pJob.getOccurrencePrimaryKey().format(), CatalogPaths.LineageEdge.JOB);
		if (pRun != null) row.setValue(pRun.getOccurrencePrimaryKey().format(), CatalogPaths.LineageEdge.RUN);
		row.setValue(pType, CatalogPaths.LineageEdge.TRANSFORMATION_TYPE);
		row.setValue(OpenLineageImporter.cut(pDescription, 4000), CatalogPaths.LineageEdge.TRANSFORMATION);
		if (!pDeclared)
		{
			row.setValue("OPENLINEAGE", CatalogPaths.LineageEdge.ORIGIN);
			row.setValue(Integer.valueOf(100), CatalogPaths.LineageEdge.CONFIDENCE);
		}
		else if (!"OPENLINEAGE".equals(existingOrigin) && !"PLATFORM".equals(existingOrigin))
		{
			row.setValue("DECLARED", CatalogPaths.LineageEdge.ORIGIN);
			row.setValue(Integer.valueOf(90), CatalogPaths.LineageEdge.CONFIDENCE);
		}
		row.setValue(Boolean.TRUE, CatalogPaths.LineageEdge.ACTIVE);
		}
		// Unknown event time remains unknown, rather than claiming ingestion time as observation time.
		if (existing == null || existing.get(CatalogPaths.LineageEdge.FIRST_SEEN) == null) row.setValue(pWhen, CatalogPaths.LineageEdge.FIRST_SEEN);
		if (current) row.setValue(pWhen, CatalogPaths.LineageEdge.LAST_SEEN);
		final Adaptation saved = existing == null ? pContext.doCreateOccurrence(row, edges) : pContext.doModifyContent(existing, row);
		if (!pDeclared) pObservations.add(RunLineageSnapshots.observation(saved.getOccurrencePrimaryKey().format(),
			pFromAsset.getOccurrencePrimaryKey().format(),pFromColumn==null?null:pFromColumn.getOccurrencePrimaryKey().format(),
			pToAsset.getOccurrencePrimaryKey().format(),pToColumn==null?null:pToColumn.getOccurrencePrimaryKey().format(),
			pFromAsset.getString(CatalogPaths.Asset.QUALIFIED_NAME),pFromColumn==null?null:pFromColumn.getString(CatalogPaths.Column.NAME),
			pToAsset.getString(CatalogPaths.Asset.QUALIFIED_NAME),pToColumn==null?null:pToColumn.getString(CatalogPaths.Column.NAME),pType,OpenLineageImporter.cut(pDescription,4000),pWhen));
		pReport.edges++;
		return saved;
	}

	// ------------------------------------------------------------------ helpers
	/** Strict ordering: equal or unknown timestamps cannot establish a newer observation. */
	static boolean newerObservation(final Date prior, final Date incoming) {
		return incoming != null && (prior == null || incoming.after(prior));
	}

	/**
	 * Rows written to one output dataset in this run: {@code outputs[].outputFacets.outputStatistics.rowCount},
	 * per the OpenLineage spec (a sibling of {@code outputs[].facets}, not nested under it —
	 * {@code OpenLineageEmitter.event()} and {@code .publicationEvent()} both emit it there). Null when
	 * absent or not a non-negative integer. Pure function, exercised directly by {@code RunLineageSnapshotsTest}.
	 */
	static java.math.BigDecimal outputStatisticsRowCount(final JsonNode pOut) {
		final JsonNode written = pOut.path("outputFacets").path("outputStatistics").path("rowCount");
		return written.isIntegralNumber() && written.canConvertToLong() && written.asLong() >= 0 ? java.math.BigDecimal.valueOf(written.asLong()) : null;
	}

	/**
	 * What to record as the target asset's {@code Asset.rowCount} (its total, as opposed to
	 * {@code pWrittenRows}, this run's own write count): the output's {@code facets.dataQualityMetrics.rowCount}
	 * when a producer emits it (a total distinct from what this run wrote); otherwise — only for a
	 * {@code ebx_connectors} run facet carrying {@code publication:true} (a product publication, §2.3,
	 * always a full reload) — {@code pWrittenRows} itself, since a full reload's rows written *is* the
	 * table's whole new content. Null otherwise: an ordinary (possibly partial) run's own write count
	 * must never overwrite a previously known total. Pure function, exercised directly by
	 * {@code RunLineageSnapshotsTest}.
	 */
	static java.math.BigDecimal assetRowCount(final JsonNode pEvent, final JsonNode pOut, final java.math.BigDecimal pWrittenRows) {
		final JsonNode total = pOut.path("facets").path("dataQualityMetrics").path("rowCount");
		if (total.isIntegralNumber() && total.canConvertToLong() && total.asLong() >= 0) {
			return java.math.BigDecimal.valueOf(total.asLong());
		}
		final boolean fullReload = pEvent.path("run").path("facets").path("ebx_connectors").path("publication").asBoolean(false);
		return fullReload ? pWrittenRows : null;
	}

	private static String q(final String pValue)
	{
		return "'" + (pValue == null ? "" : pValue.replace("'", "''")) + "'";
	}

	private static String cut(final String pValue, final int pMax)
	{
		return pValue == null || pValue.length() <= pMax ? pValue : pValue.substring(0, pMax - 1) + "…";
	}

	static Date date(final String pIso)
	{
		if (pIso == null || pIso.isEmpty())
		{
			return null;
		}
		try
		{
			return Date.from(java.time.OffsetDateTime.parse(pIso).toInstant());
		}
		catch (final RuntimeException ex)
		{
			try
			{
				return Date.from(java.time.LocalDateTime.parse(pIso).atZone(java.time.ZoneId.systemDefault()).toInstant());
			}
			catch (final RuntimeException ex2)
			{
				return null;
			}
		}
	}

	static String runStatus(final String pEventType)
	{
		if ("START".equals(pEventType) || "RUNNING".equals(pEventType)) return "RUNNING";
		if ("COMPLETE".equals(pEventType)) return "COMPLETE";
		if ("FAIL".equals(pEventType)) return "FAIL";
		if ("ABORT".equals(pEventType)) return "ABORT";
		return "OTHER";
	}

	/** Source platform guessed from the scheme of an OpenLineage namespace (snowflake://, powerbi://, s3://...). */
	static String platformFor(final String pNamespace)
	{
		final String s = pNamespace == null ? "" : pNamespace.toLowerCase(java.util.Locale.ENGLISH);
		if (s.startsWith("snowflake")) return "SNOWFLAKE";
		if (s.startsWith("databricks") || s.startsWith("dbfs")) return "DATABRICKS";
		if (s.startsWith("bigquery")) return "BIGQUERY";
		if (s.startsWith("postgres")) return "POSTGRESQL";
		if (s.startsWith("oracle")) return "ORACLE";
		if (s.startsWith("sqlserver") || s.startsWith("mssql")) return "SQLSERVER";
		if (s.startsWith("mysql")) return "MYSQL";
		if (s.startsWith("h2")) return "H2";
		if (s.startsWith("sap")) return "SAP";
		if (s.startsWith("salesforce")) return "SALESFORCE";
		if (s.startsWith("ebx")) return "EBX";
		if (s.startsWith("kafka")) return "KAFKA";
		if (s.startsWith("s3") || s.startsWith("gs") || s.startsWith("abfs") || s.startsWith("wasb") || s.startsWith("sftp") || s.startsWith("file") || s.startsWith("hdfs")) return "FILES";
		if (s.startsWith("powerbi") || s.startsWith("tableau") || s.startsWith("looker") || s.startsWith("qlik")) return "BI";
		return "OTHER";
	}

	/** Asset kind guessed from the namespace: BI tools produce dashboards, brokers topics, object stores files. */
	static String kindFor(final String pNamespace)
	{
		final String platform = OpenLineageImporter.platformFor(pNamespace);
		if ("BI".equals(platform)) return "DASHBOARD";
		if ("KAFKA".equals(platform)) return "TOPIC";
		if ("FILES".equals(platform)) return "FILE";
		return "TABLE";
	}

	/**
	 * Lot 25: {@code "mapping:" + mapping} when the run facet {@code ebx_connectors} names a mapping,
	 * {@code "publication:" + product} when it carries {@code publication:true} (a whole-product
	 * publication); null when the facet is absent (a job declaration has no run at all).
	 */
	static String externalId(final JsonNode pEvent)
	{
		final JsonNode facet = pEvent.path("run").path("facets").path("ebx_connectors");
		if (!facet.isObject())
		{
			return null;
		}
		if (facet.path("publication").asBoolean(false))
		{
			final String product = facet.path("product").asText(null);
			return product == null || product.isEmpty() ? null : "publication:" + product;
		}
		final String mapping = facet.path("mapping").asText(null);
		return mapping == null || mapping.isEmpty() ? null : "mapping:" + mapping;
	}

	static String orchestrator(final String pProducer, final String pNamespace, final JsonNode pJob)
	{
		final String hint = ((pProducer == null ? "" : pProducer) + " " + pNamespace + " " + pJob.path("facets").path("jobType").path("integration").asText(""))
			.toLowerCase(java.util.Locale.ENGLISH);
		if (hint.contains("dbt")) return "DBT";
		if (hint.contains("airflow")) return "AIRFLOW";
		if (hint.contains("talend")) return "TALEND";
		if (hint.contains("spark")) return "SPARK";
		if (hint.contains("ebx")) return "EBX";
		if (hint.contains("sql")) return "SQL";
		return "OTHER";
	}

	/** OpenLineage transformation subtype (or legacy type) → the catalog vocabulary. */
	static String transformationType(final String pType)
	{
		final String t = pType == null ? "" : pType.toUpperCase(java.util.Locale.ENGLISH);
		if (t.contains("IDENTITY")) return "IDENTITY";
		if (t.contains("AGGREG")) return "AGGREGATION";
		if (t.contains("JOIN")) return "JOIN";
		if (t.contains("FILTER") || t.contains("CONDITION")) return "FILTER";
		if (t.contains("TRANSFORM") || t.contains("INDIRECT") || t.contains("GROUP") || t.contains("WINDOW") || t.contains("SORT")) return "TRANSFORMATION";
		return "UNKNOWN";
	}

	static String normalisedType(final String pType)
	{
		final String t = pType.toUpperCase(java.util.Locale.ENGLISH);
		if (t.contains("CHAR") || t.contains("TEXT") || t.contains("STRING")) return "STRING";
		if (t.contains("INT") || t.contains("LONG")) return "INTEGER";
		if (t.contains("DEC") || t.contains("NUM") || t.contains("FLOAT") || t.contains("DOUBLE") || t.contains("REAL")) return "DECIMAL";
		if (t.contains("BOOL")) return "BOOLEAN";
		if (t.contains("TIMESTAMP") || t.contains("DATETIME")) return "TIMESTAMP";
		if (t.contains("DATE")) return "DATE";
		if (t.contains("TIME")) return "TIME";
		if (t.contains("JSON") || t.contains("VARIANT")) return "JSON";
		if (t.contains("BIN") || t.contains("BLOB")) return "BINARY";
		return "OTHER";
	}
}
