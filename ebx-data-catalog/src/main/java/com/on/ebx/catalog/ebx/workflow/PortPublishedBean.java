package com.on.ebx.catalog.ebx.workflow;

import java.math.BigDecimal;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.CatalogInstaller;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.ValueContextForUpdate;
import com.orchestranetworks.workflow.ScriptTaskBean;
import com.orchestranetworks.workflow.ScriptTaskBeanContext;

/**
 * Lot 25, node 2 of {@code CatalogPortPublish}: records the outcome of a product publication
 * ({@code com.on.ebx.connect.ebx.workflow.ProductPublishTaskBean} of ebx-connectors, node 1) on the
 * {@code OutputPort}: {@code lastRunId}, {@code lastStatus}, {@code lastMessage} always; when
 * {@code status} is {@code OK} ({@link #countsCommit}), also {@code rowsPublished},
 * {@code lastPublishedAt} (the publication's cut-off), {@code tables}, and — read as data from the
 * Connectors dataset row {@code /root/Publication[runId]}, field {@code report} — the
 * {@code ProductField} rows of (port, contractVersion), created once, never rewritten by a later run.
 * Lot 26 (2026-09-21) fix: {@code rowsPublished} (like {@code tables} and
 * {@code lastPublishedAt}) used to be written unconditionally, so a {@code DRY_RUN} simulation
 * overwrote it with the simulated row count while {@code tables}/{@code lastPublishedAt} still
 * described the previous real publication — seen live, a simulation left the port showing 2009
 * simulated rows against the previous run's tables. A {@code DRY_RUN} or {@code ERROR} run now only
 * updates {@code lastRunId}/{@code lastStatus}/{@code lastMessage}; on {@code ERROR} the port also
 * keeps its previous {@code lastPublishedAt}. The port's own {@code status} (PROPOSED/ACTIVE/...) is
 * never touched here: activation is a human decision. Audit D-19: a run the publisher reports {@code OK} but cut
 * at the cap of rows per table is recorded as {@code TRUNCATED} (its counters still commit: the target does hold
 * those rows), with a message that says the copy is partial. Declared in module.xml.
 */
public final class PortPublishedBean extends ScriptTaskBean
{
	private String portId;
	private String runId;
	private String status;
	private String message;
	private String rowCount;

	@Override
	public void executeScript(final ScriptTaskBeanContext pContext) throws OperationException
	{
		if (this.portId == null || this.portId.trim().isEmpty())
		{
			throw OperationException.createError("portId is required");
		}
		final Repository repository = pContext.getRepository();
		final Adaptation dataset = CatalogInstaller.dataset(repository);
		if (dataset == null)
		{
			throw OperationException.createError("Dataset DataCatalog not found");
		}
		final Adaptation port = dataset.getTable(CatalogPaths.OUTPUT_PORT).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(this.portId.trim()));
		if (port == null)
		{
			throw OperationException.createError("Output port " + this.portId + " not found");
		}
		final String status = this.status == null ? "" : this.status.trim().toUpperCase(Locale.ENGLISH);
		final String runId = this.runId == null ? "" : this.runId.trim();
		final String message = this.message == null ? "" : this.message.trim();
		BigDecimal rows = null;
		try
		{
			rows = this.rowCount == null || this.rowCount.trim().isEmpty() ? null : new BigDecimal(this.rowCount.trim());
		}
		catch (final NumberFormatException ex)
		{
			rows = null;
		}
		// Read as data (never a live Java call across modules): the full report the publisher wrote, when the run
		// went OK. Best effort: a missing or unreadable report only skips the contract snapshot, never the outcome.
		final JsonNode report = PortPublishedBean.countsCommit(status) && !runId.isEmpty() ? PortPublishedBean.publicationReport(repository, runId) : null;
		final boolean cut = "OK".equals(status) && PortPublishedBean.truncated(report, message);
		final String recordedStatus = cut ? PortPublishedBean.TRUNCATED : status;
		final String recordedMessage = cut ? PortPublishedBean.truncationMessage(message) : message;
		final BigDecimal finalRows = rows;
		final ProcedureResult result = ProgrammaticService.createForSession(pContext.getSession(), dataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pProcedure) throws Exception
			{
				pProcedure.setAllPrivileges(true);
				final ValueContextForUpdate row = pProcedure.getContext(port.getAdaptationName());
				row.setValue(runId.isEmpty() ? null : runId, CatalogPaths.OutputPort.LAST_RUN_ID);
				row.setValue(recordedStatus.isEmpty() ? null : recordedStatus, CatalogPaths.OutputPort.LAST_STATUS);
				row.setValue(recordedMessage.isEmpty() ? null : PortPublishedBean.cut(recordedMessage, 2000), CatalogPaths.OutputPort.LAST_MESSAGE);
				if (PortPublishedBean.countsCommit(status))
				{
					// only a real (OK) run may touch the counters: a DRY_RUN or ERROR run must not clobber
					// rowsPublished/tables/lastPublishedAt, which still describe the last real publication.
					row.setValue(finalRows, CatalogPaths.OutputPort.ROWS_PUBLISHED);
					if (report != null)
					{
						final Date cutoff = PortPublishedBean.parseCutoff(report.path("cutoff").asText(null));
						if (cutoff != null)
						{
							row.setValue(cutoff, CatalogPaths.OutputPort.LAST_PUBLISHED_AT);
						}
						row.setValue(PortPublishedBean.tablesCsv(report), CatalogPaths.OutputPort.TABLES);
					}
				}
				pProcedure.doModifyContent(port, row);
				if (PortPublishedBean.countsCommit(status) && report != null)
				{
					PortPublishedBean.ensureFields(pProcedure, dataset, port, report);
				}
			}
		});
		if (result.hasFailed())
		{
			throw OperationException.createError("Output port " + this.portId + ": " + result.getExceptionFullMessage(Locale.ENGLISH));
		}
	}

	// ------------------------------------------------------------------ the report, read as data

	// audit D-18: the publication run of ebx-connectors, named and checked in ConnectorsContract
	static final Path PUBLICATION_TABLE = com.on.ebx.catalog.ebx.ConnectorsContract.Publication.TABLE;
	static final Path PUBLICATION_REPORT = com.on.ebx.catalog.ebx.ConnectorsContract.Publication.REPORT;

	/** The report JSON of a Connectors publication run, or null when the module, the table, the row or the JSON is missing. */
	static JsonNode publicationReport(final Repository pRepository, final String pRunId)
	{
		final Adaptation connectors = com.on.ebx.catalog.ebx.ConnectorsContract.dataset(pRepository, com.on.ebx.catalog.ebx.ConnectorsContract.Feature.PUBLICATION_REPORT);
		if (connectors == null)
		{
			return null;
		}
		final Adaptation row = connectors.getTable(PortPublishedBean.PUBLICATION_TABLE).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pRunId));
		final String text = row == null ? null : row.getString(PortPublishedBean.PUBLICATION_REPORT);
		if (text == null || text.trim().isEmpty())
		{
			return null;
		}
		try
		{
			return new ObjectMapper().readTree(text);
		}
		catch (final Exception ex)
		{
			return null;
		}
	}

	/** {@code cutoff} is {@code yyyy-MM-dd'T'HH:mm:ss} (never {@code LocalDateTime.toString()} — it drops trailing zero seconds). */
	static Date parseCutoff(final String pIso)
	{
		if (pIso == null || pIso.trim().isEmpty())
		{
			return null;
		}
		try
		{
			return new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ENGLISH).parse(pIso.trim());
		}
		catch (final ParseException ex)
		{
			return null;
		}
	}

	/** {@code TABLE=rows} pairs, comma-separated, capped at the field's 2000 characters. */
	static String tablesCsv(final JsonNode pReport)
	{
		final StringBuilder out = new StringBuilder();
		for (final JsonNode table : pReport.path("tables"))
		{
			if (out.length() > 0) out.append(',');
			out.append(table.path("table").asText("")).append('=').append(table.path("rows").asLong(0));
		}
		return PortPublishedBean.cut(out.toString(), 2000);
	}

	/**
	 * Creates the {@code ProductField} rows of (port, contractVersion) from the report's tables and columns,
	 * once: a request that already finds a row for this port and contract version does nothing (a later
	 * run does not rewrite the contract snapshot; a new contract version gets its own rows).
	 */
	static void ensureFields(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pPort, final JsonNode pReport) throws Exception
	{
		final String contractVersion = pPort.getString(CatalogPaths.OutputPort.CONTRACT_VERSION);
		final AdaptationTable fields = pDataset.getTable(CatalogPaths.PRODUCT_FIELD);
		final Request existing = fields.createRequest();
		existing.setXPathFilter("./outputPort=" + PortPublishedBean.q(pPort.getOccurrencePrimaryKey().format())
			+ (contractVersion == null || contractVersion.isEmpty() ? "" : " and ./contractVersion=" + PortPublishedBean.q(contractVersion)));
		if (PortPublishedBean.first(existing) != null)
		{
			// the contract (columns) is frozen per version, but what they mean follows each publication (2026-10-01)
			PortPublishedBean.refreshMeaning(pContext, pDataset, existing, PortPublishedBean.fieldRows(pReport, contractVersion));
			return;
		}
		final Map<String, Adaptation> assetsByTable = new HashMap<String, Adaptation>();
		for (final FieldRow field : PortPublishedBean.fieldRows(pReport, contractVersion))
		{
			final ValueContextForUpdate row = pContext.getContextForNewOccurrence(fields);
			row.setValue(pPort.getOccurrencePrimaryKey().format(), CatalogPaths.ProductField.OUTPUT_PORT);
			row.setValue(field.contractVersion, CatalogPaths.ProductField.CONTRACT_VERSION);
			row.setValue(field.tableName, CatalogPaths.ProductField.TABLE_NAME);
			row.setValue(field.name, CatalogPaths.ProductField.NAME);
			row.setValue(field.type, CatalogPaths.ProductField.TYPE);
			row.setValue(field.kind, CatalogPaths.ProductField.KIND);
			row.setValue(Boolean.valueOf(field.key), CatalogPaths.ProductField.KEY);
			row.setValue(field.sourcePath, CatalogPaths.ProductField.SOURCE_PATH);
			row.setValue(field.sourceTable, CatalogPaths.ProductField.SOURCE_TABLE);
			row.setValue(Integer.valueOf(field.position), CatalogPaths.ProductField.POSITION);
			// 2026-09-30: the meaning the target received (model label and description, catalog, glossary)
			row.setValue(field.businessName, CatalogPaths.ProductField.BUSINESS_NAME);
			row.setValue(field.description, CatalogPaths.ProductField.DESCRIPTION);
			if (field.glossaryTerm != null && row.getNode(CatalogPaths.ProductField.GLOSSARY_TERM) != null
				&& pDataset.getTable(CatalogPaths.GLOSSARY_TERM).lookupAdaptationByPrimaryKey(com.onwbp.adaptation.PrimaryKey.parseString(field.glossaryTerm)) != null)
			{
				row.setValue(field.glossaryTerm, CatalogPaths.ProductField.GLOSSARY_TERM);
			}
			if (field.sourceTable != null)
			{
				if (!assetsByTable.containsKey(field.sourceTable))
				{
					assetsByTable.put(field.sourceTable, PortPublishedBean.assetByQualifiedName(pDataset, field.sourceTable));
				}
				final Adaptation asset = assetsByTable.get(field.sourceTable);
				final Adaptation sourceColumn = asset == null ? null : PortPublishedBean.columnByName(pDataset, asset, field.sourcePath);
				if (sourceColumn != null)
				{
					row.setValue(sourceColumn.getOccurrencePrimaryKey().format(), CatalogPaths.ProductField.SOURCE_COLUMN);
					// 2026-09-30: the meaning of the exposed column is its source column's term (kept in step by GlossaryLinks)
					if (row.getNode(CatalogPaths.ProductField.GLOSSARY_TERM) != null && sourceColumn.getString(CatalogPaths.Column.GLOSSARY_TERM) != null)
					{
						row.setValue(sourceColumn.getString(CatalogPaths.Column.GLOSSARY_TERM), CatalogPaths.ProductField.GLOSSARY_TERM);
					}
				}
			}
			pContext.doCreateOccurrence(row, fields);
		}
	}

	/** One exposed column of a port's contract, as the report describes it. */
	static final class FieldRow
	{
		final String tableName, name, type, kind, sourcePath, sourceTable, contractVersion;
		final boolean key;
		final int position;
		/** 2026-09-30: what the publisher said the column means ({@code meaning} of the report column); null when absent. */
		String businessName, description, glossaryTerm;

		FieldRow(final String pTableName, final String pName, final String pType, final String pKind, final String pSourcePath, final String pSourceTable,
			final String pContractVersion, final boolean pKey, final int pPosition)
		{
			this.tableName = pTableName;
			this.name = pName;
			this.type = pType;
			this.kind = pKind;
			this.sourcePath = pSourcePath;
			this.sourceTable = pSourceTable;
			this.contractVersion = pContractVersion;
			this.key = pKey;
			this.position = pPosition;
		}
	}

	/**
	 * The report's tables and columns as {@link FieldRow}s, in order (the position kept across every
	 * table, matching the contract's own column order). Pure function, no EBX API: the seam
	 * {@code PortPublishedBeanTest} exercises directly.
	 */
	static List<FieldRow> fieldRows(final JsonNode pReport, final String pContractVersion)
	{
		final List<FieldRow> out = new ArrayList<FieldRow>();
		int position = 0;
		for (final JsonNode table : pReport.path("tables"))
		{
			final String tableName = table.path("table").asText(null);
			final String ebxTable = table.path("ebxTable").asText(null);
			for (final JsonNode column : table.path("columns"))
			{
				final String sourcePath = column.path("source").asText(null);
				final FieldRow row = new FieldRow(tableName, column.path("name").asText(null), column.path("type").asText(null), column.path("kind").asText(null),
					sourcePath == null || sourcePath.isEmpty() ? null : sourcePath, ebxTable, pContractVersion, column.path("key").asBoolean(false), position++);
				final JsonNode meaning = column.path("meaning");
				row.businessName = PortPublishedBean.text(meaning.path("businessName"), 120);
				row.description = PortPublishedBean.text(meaning.path("description"), 2000);
				row.glossaryTerm = PortPublishedBean.text(meaning.path("glossaryTerm"), 60);
				out.add(row);
			}
		}
		return out;
	}

	/**
	 * The meaning the last publication reported, on the contract rows that already exist: business name and
	 * description follow the publisher (they are what the target received); a glossary term is only filled when
	 * the row has none (a term a person chose stays). Rows are matched on table and exposed name.
	 */
	static int refreshMeaning(final ProcedureContext pContext, final Adaptation pDataset, final Request pExisting, final List<FieldRow> pReported)
		throws Exception
	{
		final Map<String, FieldRow> byName = new HashMap<String, FieldRow>();
		for (final FieldRow f : pReported)
		{
			byName.put(f.tableName + "|" + f.name, f);
		}
		int changed = 0;
		final RequestResult rows = pExisting.execute();
		try
		{
			for (Adaptation row; (row = rows.nextAdaptation()) != null;)
			{
				final FieldRow f = byName.get(row.getString(CatalogPaths.ProductField.TABLE_NAME) + "|" + row.getString(CatalogPaths.ProductField.NAME));
				if (f == null || f.businessName == null && f.description == null && f.glossaryTerm == null)
				{
					continue;
				}
				final ValueContextForUpdate update = pContext.getContext(row.getAdaptationName());
				boolean dirty = false;
				if (f.businessName != null && !f.businessName.equals(row.getString(CatalogPaths.ProductField.BUSINESS_NAME)))
				{
					update.setValue(f.businessName, CatalogPaths.ProductField.BUSINESS_NAME);
					dirty = true;
				}
				if (f.description != null && !f.description.equals(row.getString(CatalogPaths.ProductField.DESCRIPTION)))
				{
					update.setValue(f.description, CatalogPaths.ProductField.DESCRIPTION);
					dirty = true;
				}
				if (f.glossaryTerm != null && row.getString(CatalogPaths.ProductField.GLOSSARY_TERM) == null
					&& pDataset.getTable(CatalogPaths.GLOSSARY_TERM).lookupAdaptationByPrimaryKey(com.onwbp.adaptation.PrimaryKey.parseString(f.glossaryTerm)) != null)
				{
					update.setValue(f.glossaryTerm, CatalogPaths.ProductField.GLOSSARY_TERM);
					dirty = true;
				}
				if (dirty)
				{
					pContext.doModifyContent(row, update);
					changed++;
				}
			}
		}
		finally
		{
			rows.close();
		}
		return changed;
	}

	/** A report text, cut to the field's length; null when absent or blank. */
	static String text(final JsonNode pNode, final int pMax)
	{
		final String t = pNode == null || pNode.isMissingNode() || pNode.isNull() ? null : pNode.asText("").trim();
		return t == null || t.isEmpty() ? null : t.length() > pMax ? t.substring(0, pMax) : t;
	}

	/** The Asset whose qualified name is the mapping's EBX table (dataspace/dataset/tablePath), or null. */
	static Adaptation assetByQualifiedName(final Adaptation pDataset, final String pQualifiedName)
	{
		final Request request = pDataset.getTable(CatalogPaths.ASSET).createRequest();
		request.setXPathFilter("./qualifiedName=" + PortPublishedBean.q(pQualifiedName));
		return PortPublishedBean.first(request);
	}

	/**
	 * The last non-empty {@code .} or {@code /} segment of an EBX field path such as
	 * {@code ./Identification/Id} or {@code addresses[]} (the trailing {@code []} of a collection is
	 * dropped first); null when nothing is left. Pure function, for {@code PortPublishedBeanTest}.
	 */
	static String lastSegment(final String pSourcePath)
	{
		if (pSourcePath == null || pSourcePath.trim().isEmpty())
		{
			return null;
		}
		final String cleaned = pSourcePath.trim().replaceAll("\\[\\]$", "");
		final String[] segments = cleaned.split("[./]");
		for (int i = segments.length - 1; i >= 0; i--)
		{
			if (segments[i] != null && !segments[i].isEmpty())
			{
				return segments[i];
			}
		}
		return null;
	}

	/**
	 * {@code ./Identification/Id} → {@code Identification/Id} (a leading {@code ./} or {@code /}
	 * dropped, and a collection's trailing {@code []} dropped like {@link #lastSegment} does); null
	 * when nothing is left. This is how the catalog itself names the {@code Column} of an EBX table
	 * asset (confirmed live 2026-09-19: asset 31's columns are {@code Identification/Id},
	 * {@code Identification/Name}, ... — never just their last segment). Pure function, for
	 * {@code PortPublishedBeanTest}.
	 */
	static String fullPath(final String pSourcePath)
	{
		if (pSourcePath == null)
		{
			return null;
		}
		String p = pSourcePath.trim();
		if (p.startsWith("./"))
		{
			p = p.substring(2);
		}
		else if (p.startsWith("/"))
		{
			p = p.substring(1);
		}
		p = p.replaceAll("\\[\\]$", "");
		return p.isEmpty() ? null : p;
	}

	/**
	 * The {@code Column.name} values to try, in order, for a report's {@code source} path: the full
	 * relative path first (how the catalog actually names an EBX table's columns, e.g.
	 * {@code Identification/Id}), then — tolerated only as a fallback, and only accepted by
	 * {@link #columnByName} when it matches a single row — its last segment (e.g. {@code Id}), for a
	 * source whose column happens to be named that way (a non-EBX asset, or an older catalog). No
	 * duplicate entries when the two coincide (a source path with no {@code /}). Pure function, for
	 * {@code PortPublishedBeanTest}.
	 */
	static List<String> columnNameCandidates(final String pSourcePath)
	{
		final List<String> out = new ArrayList<String>();
		final String full = PortPublishedBean.fullPath(pSourcePath);
		if (full == null)
		{
			return out;
		}
		out.add(full);
		final String last = PortPublishedBean.lastSegment(pSourcePath);
		if (last != null && !last.equals(full))
		{
			out.add(last);
		}
		return out;
	}

	/**
	 * The Column of {@code pAsset} matching a report's source path: an exact match on the full relative
	 * path ({@link #fullPath}) first; only when that finds nothing, a fallback match on the path's last
	 * segment ({@link #lastSegment}) — accepted only when it resolves to exactly one column, since a
	 * bare last-segment name is not guaranteed unique across an asset's columns.
	 */
	static Adaptation columnByName(final Adaptation pDataset, final Adaptation pAsset, final String pSourcePath)
	{
		final List<String> candidates = PortPublishedBean.columnNameCandidates(pSourcePath);
		if (!candidates.isEmpty())
		{
			// audit D-07: the exact path is first looked up by primary key (assetKey.name, what a scan gives the column)
			final String assetKey = pAsset.getOccurrencePrimaryKey().format();
			final Adaptation byKey = com.on.ebx.catalog.ebx.CatalogRecords.column(pDataset, com.on.ebx.catalog.core.CatalogKeys.columnKey(assetKey, candidates.get(0)));
			if (byKey != null && assetKey.equals(byKey.getString(CatalogPaths.Column.ASSET)))
			{
				return byKey;
			}
		}
		for (int i = 0; i < candidates.size(); i++)
		{
			final Request request = pDataset.getTable(CatalogPaths.COLUMN).createRequest();
			request.setXPathFilter("./asset=" + PortPublishedBean.q(pAsset.getOccurrencePrimaryKey().format()) + " and ./name="
				+ PortPublishedBean.q(candidates.get(i)));
			final Adaptation match = i == 0 ? PortPublishedBean.first(request) : PortPublishedBean.unique(request);
			if (match != null)
			{
				return match;
			}
		}
		return null;
	}

	/** The sole row {@code pRequest} matches, or null when it matches none or more than one. */
	static Adaptation unique(final Request pRequest)
	{
		final RequestResult rows = pRequest.execute();
		try
		{
			final Adaptation first = rows.nextAdaptation();
			if (first == null)
			{
				return null;
			}
			return rows.nextAdaptation() == null ? first : null;
		}
		finally
		{
			rows.close();
		}
	}

	// ------------------------------------------------------------------ helpers

	/**
	 * Whether a run's outcome may overwrite the port's publication counters ({@code rowsPublished},
	 * {@code tables}, {@code lastPublishedAt}): only a real, successful ({@code OK}) run — a
	 * {@code DRY_RUN} or an {@code ERROR} run must leave them describing the last real publication.
	 * Pure function (lot 26), exercised directly by {@code PortPublishedBeanTest}.
	 */
	static boolean countsCommit(final String pStatus)
	{
		return "OK".equals(pStatus);
	}

	/** Status recorded for a publication that committed but was cut at the cap of rows per table. */
	static final String TRUNCATED = "TRUNCATED";

	/**
	 * True when the publisher cut a table at the cap: the report says so ({@code truncated}), or, when the report
	 * could not be read, the run's message does ("published, cut at N row(s) per table"). Pure, audit D-19.
	 */
	static boolean truncated(final JsonNode pReport, final String pMessage)
	{
		if (pReport != null && !pReport.path("truncated").isMissingNode())
		{
			return pReport.path("truncated").asBoolean(false);
		}
		return pMessage != null && pMessage.toLowerCase(Locale.ENGLISH).contains("cut at");
	}

	/** What the port shows for a cut publication: the publisher's text, and what to do about it. */
	static String truncationMessage(final String pMessage)
	{
		return "TRUNCATED: " + (pMessage == null || pMessage.isEmpty() ? "published, cut at the cap of rows per table" : pMessage)
			+ ". The target holds a partial copy of the data: raise 'Rows per table (cap)' on the port (or -Debx.catalog.portMaxRecords) and publish again.";
	}

	static String q(final String pValue)
	{
		return "'" + (pValue == null ? "" : pValue.replace("'", "''")) + "'";
	}

	static String cut(final String pValue, final int pMax)
	{
		return pValue == null || pValue.length() <= pMax ? pValue : pValue.substring(0, pMax - 1) + "…";
	}

	static Adaptation first(final Request pRequest)
	{
		final RequestResult rows = pRequest.execute();
		try
		{
			return rows.nextAdaptation();
		}
		finally
		{
			rows.close();
		}
	}

	public String getPortId()
	{
		return this.portId;
	}

	public void setPortId(final String pPortId)
	{
		this.portId = pPortId;
	}

	public String getRunId()
	{
		return this.runId;
	}

	public void setRunId(final String pRunId)
	{
		this.runId = pRunId;
	}

	public String getStatus()
	{
		return this.status;
	}

	public void setStatus(final String pStatus)
	{
		this.status = pStatus;
	}

	public String getMessage()
	{
		return this.message;
	}

	public void setMessage(final String pMessage)
	{
		this.message = pMessage;
	}

	public String getRowCount()
	{
		return this.rowCount;
	}

	public void setRowCount(final String pRowCount)
	{
		this.rowCount = pRowCount;
	}
}
