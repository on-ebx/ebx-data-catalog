package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.PreviewRules;
import com.on.ebx.catalog.core.PreviewRules.Reason;
import com.on.ebx.catalog.core.PreviewRules.TagFacts;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.SchemaNode;
import com.orchestranetworks.service.LoggingCategory;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.SessionPermissions;

/**
 * The data preview of an asset: what it would show ({@link #plan}, no value) and, for a table of this repository, its first rows
 * ({@link #rows}). The rule that decides what is masked is {@link PreviewRules}; this class reads what the rule needs, under the
 * reader's session.
 * <p>
 * What the preview guarantees:
 * <ul>
 * <li>a table of this repository is read with the READER's own permissions: dataspace, dataset, table, record, and each field on each
 * record. A table, a record or a field EBX hides from the reader is not read, and a hidden field is not even named;</li>
 * <li>values of a masked column never leave the server (they are not read into the answer at all);</li>
 * <li>at most {@link PreviewRules#ROWS} rows, always the first ones: there is no offset, so the preview cannot be used to walk
 * through a table;</li>
 * <li>each value is cut to {@link PreviewRules#VALUE_CHARS} characters; a file, a picture or a group of fields is never serialised;</li>
 * <li>a foreign key is sent as its raw key, never as the label of the record it points to (a label can be built from masked fields);</li>
 * <li>nothing is stored, and every preview that returns rows writes one line to the kernel log: who, which asset, how many rows and
 * columns, never a value.</li>
 * </ul>
 * A table read at its source is served by ebx-connectors (its own checks, administrators only); for those the plan says what its
 * rule will mask, so that the screen explains it before anything is read.
 */
public final class DataPreview
{
	private DataPreview()
	{
	}

	private static final ObjectMapper JSON = new ObjectMapper();

	/** Why no row can be read; the screen has one sentence per problem ({@code preview.js.problem.<name>}). */
	public enum Problem
	{
		/** The source of the asset has no connection (it is known through lineage events only). */
		NO_CONNECTION,
		/** The source is switched off. */
		SOURCE_INACTIVE,
		/** The asset has no column in the catalog yet (never scanned). */
		NO_COLUMNS,
		/** The table of this repository is hidden from the reader by EBX permissions. */
		TABLE_HIDDEN,
		/** Not a table: a file, a topic, a dashboard, a report. */
		NOT_A_TABLE
	}

	/** One column of the plan. */
	static final class Planned
	{
		final Adaptation record;
		final String name;
		final Reason reason;
		/** The field of the local table; null for a table read at its source. */
		final SchemaNode node;
		final Path path;

		Planned(final Adaptation pRecord, final String pName, final Reason pReason, final SchemaNode pNode, final Path pPath)
		{
			this.record = pRecord;
			this.name = pName;
			this.reason = pReason;
			this.node = pNode;
			this.path = pPath;
		}
	}

	/** The plan of an asset, as this class keeps it between {@link #plan} and {@link #rows}. */
	static final class Plan
	{
		final List<Planned> columns = new ArrayList<Planned>();
		AdaptationTable local;
		boolean truncatedColumns;
		int hidden;
		Problem problem;
		String platform;
		String connector;
	}

	/**
	 * What a preview of {@code pAsset} would show: its columns in order, each with what the catalog knows of it and whether its values
	 * are shown or masked and why; where the rows come from; and what stands in the way, if anything. No value of the data.
	 */
	public static ObjectNode plan(final Session pSession, final Adaptation pDataset, final Adaptation pAsset)
	{
		final Plan plan = DataPreview.compute(pSession, pDataset, pAsset);
		final ObjectNode out = DataPreview.JSON.createObjectNode();
		out.put("asset", pAsset.getOccurrencePrimaryKey().format());
		out.put("local", plan.local != null);
		out.put("limit", PreviewRules.ROWS);
		if (plan.platform != null)
		{
			out.put("platform", plan.platform);
		}
		if (plan.problem != null)
		{
			out.put("problem", plan.problem.name());
		}
		DataPreview.describe(pSession, out, plan);
		return out;
	}

	/**
	 * The first rows of a table of this repository, read with the reader's permissions, with the plan they follow. Null when the asset
	 * is not such a table (the caller answers that ebx-connectors serves it).
	 */
	public static ObjectNode rows(final Session pSession, final Adaptation pDataset, final Adaptation pAsset)
	{
		final Plan plan = DataPreview.compute(pSession, pDataset, pAsset);
		if (plan.local == null)
		{
			return null;
		}
		final ObjectNode out = DataPreview.JSON.createObjectNode();
		out.put("asset", pAsset.getOccurrencePrimaryKey().format());
		out.put("local", true);
		out.put("limit", PreviewRules.ROWS);
		if (plan.problem != null)
		{
			out.put("problem", plan.problem.name());
		}
		final int[] counts = DataPreview.describe(pSession, out, plan);
		final ArrayNode rows = out.putArray("rows");
		boolean truncated = false;
		if (plan.problem == null && !plan.columns.isEmpty())
		{
			final SessionPermissions permissions = pSession.getPermissions();
			final Request request = plan.local.createRequest();
			request.setSession(pSession);
			final RequestResult result = request.execute();
			try
			{
				for (Adaptation record; (record = result.nextAdaptation()) != null;)
				{
					if (rows.size() >= PreviewRules.ROWS)
					{
						truncated = true;
						break;
					}
					final ArrayNode row = rows.addArray();
					for (final Planned column : plan.columns)
					{
						if (column.reason != Reason.SHOWN)
						{
							// a masked value is not read
							row.addNull();
						}
						else if (permissions.getNodeAccessPermission(column.node, record).isHidden())
						{
							// hidden on this record by a rule that depends on the record
							row.addObject().put("hidden", true);
						}
						else
						{
							final String text = DataPreview.text(column.node, record.get(column.path));
							if (text == null)
							{
								row.addNull();
							}
							else
							{
								row.add(text);
							}
						}
					}
				}
			}
			finally
			{
				result.close();
			}
		}
		out.put("truncated", truncated);
		DataPreview.audit(pSession, pAsset, rows.size(), counts[0], counts[1]);
		return out;
	}

	/** The columns of the plan into {@code pOut}; answers {shown, masked}. */
	private static int[] describe(final Session pSession, final ObjectNode pOut, final Plan pPlan)
	{
		final FieldAccess access = FieldAccess.of(pSession);
		final ArrayNode columns = pOut.putArray("columns");
		int shown = 0;
		int masked = 0;
		for (final Planned column : pPlan.columns)
		{
			final ObjectNode c = columns.addObject();
			c.put("name", column.name);
			DataPreview.put(c, "label", DataPreview.read(access, column.record, CatalogPaths.Column.BUSINESS_NAME));
			DataPreview.put(c, "type", DataPreview.read(access, column.record, CatalogPaths.Column.DATA_TYPE));
			DataPreview.put(c, "nativeType", DataPreview.read(access, column.record, CatalogPaths.Column.NATIVE_TYPE));
			DataPreview.put(c, "sensitivity", DataPreview.read(access, column.record, CatalogPaths.Column.SENSITIVITY));
			if (!access.hidden(column.record, CatalogPaths.Column.PRIMARY_KEY) && Boolean.TRUE.equals(column.record.get(CatalogPaths.Column.PRIMARY_KEY)))
			{
				c.put("key", true);
			}
			c.put("shown", column.reason == Reason.SHOWN);
			c.put("reason", column.reason.name());
			if (column.reason == Reason.SHOWN)
			{
				shown++;
			}
			else
			{
				masked++;
			}
		}
		final ObjectNode counts = pOut.putObject("counts");
		counts.put("columns", pPlan.columns.size());
		counts.put("shown", shown);
		counts.put("masked", masked);
		counts.put("hidden", pPlan.hidden);
		pOut.put("truncatedColumns", pPlan.truncatedColumns);
		return new int[] { shown, masked };
	}

	private static void put(final ObjectNode pNode, final String pName, final String pValue)
	{
		if (pValue != null && !pValue.isEmpty())
		{
			pNode.put(pName, pValue);
		}
	}

	/** A text field of a catalog record, null when EBX hides it from the reader. */
	private static String read(final FieldAccess pAccess, final Adaptation pRecord, final Path pField)
	{
		return pAccess.hidden(pRecord, pField) ? null : pRecord.getString(pField);
	}

	private static Plan compute(final Session pSession, final Adaptation pDataset, final Adaptation pAsset)
	{
		final Plan plan = new Plan();
		final FieldAccess access = FieldAccess.of(pSession);
		final String assetKey = pAsset.getOccurrencePrimaryKey().format();
		final Adaptation source = CatalogRecords.byKey(pDataset, CatalogPaths.SOURCE, pAsset.getString(CatalogPaths.Asset.SOURCE));
		plan.platform = source == null ? null : source.getString(CatalogPaths.Source.PLATFORM);
		plan.connector = source == null ? null : source.getString(CatalogPaths.Source.CONNECTOR);
		plan.local = DQEngine.localTable(pDataset, pAsset);
		final String kind = pAsset.getString(CatalogPaths.Asset.KIND);
		if (plan.local != null)
		{
			if (!DQEngine.readableTable(pSession, plan.local))
			{
				plan.problem = Problem.TABLE_HIDDEN;
				return plan;
			}
		}
		else if (kind != null && !"TABLE".equals(kind) && !"VIEW".equals(kind) && !"MATERIALIZED_VIEW".equals(kind))
		{
			plan.problem = Problem.NOT_A_TABLE;
		}
		else if (plan.connector == null || plan.connector.trim().isEmpty())
		{
			plan.problem = Problem.NO_CONNECTION;
		}
		else if (source != null && !Boolean.TRUE.equals(source.get(CatalogPaths.Source.ACTIVE)))
		{
			plan.problem = Problem.SOURCE_INACTIVE;
		}
		// a table read at its source is masked as a whole when the table itself is protected (the rule ebx-connectors applies)
		final boolean tableProtected = plan.local == null && PreviewRules.tableProtected(
			access.hidden(pAsset, CatalogPaths.Asset.SENSITIVITY) ? null : pAsset.getString(CatalogPaths.Asset.SENSITIVITY),
			DataPreview.tags(access, pDataset, pAsset, CatalogPaths.Asset.TAGS, new HashMap<String, TagFacts>()));
		final Map<String, TagFacts> tagCache = new HashMap<String, TagFacts>();
		final List<Adaptation> records = new ArrayList<Adaptation>();
		final Request request = pDataset.getTable(CatalogPaths.COLUMN).createRequest();
		request.setSession(pSession);
		request.setXPathFilter("./asset='" + assetKey.replace("'", "''") + "'");
		final RequestResult result = request.execute();
		try
		{
			for (Adaptation column; (column = result.nextAdaptation()) != null;)
			{
				if (access.readable(column) && !"DELETED".equals(column.getString(CatalogPaths.Column.STATUS)))
				{
					records.add(column);
				}
			}
		}
		finally
		{
			result.close();
		}
		Collections.sort(records, new Comparator<Adaptation>()
		{
			@Override
			public int compare(final Adaptation pA, final Adaptation pB)
			{
				final int a = DataPreview.position(pA);
				final int b = DataPreview.position(pB);
				return a != b ? (a < b ? -1 : 1) : String.valueOf(pA.getString(CatalogPaths.Column.NAME)).compareTo(String.valueOf(pB.getString(CatalogPaths.Column.NAME)));
			}
		});
		final SessionPermissions permissions = pSession.getPermissions();
		for (final Adaptation column : records)
		{
			final String name = column.getString(CatalogPaths.Column.NAME);
			if (name == null || name.isEmpty() || access.hidden(column, CatalogPaths.Column.NAME))
			{
				continue;
			}
			SchemaNode node = null;
			Path path = null;
			if (plan.local != null)
			{
				try
				{
					path = Path.parse("./" + name);
					node = plan.local.getTableOccurrenceRootNode().getNode(path);
				}
				catch (final RuntimeException notAPath)
				{
					node = null;
				}
				if (node == null)
				{
					// the catalog still lists a field the table no longer has
					continue;
				}
				if (permissions.getNodeAccessPermission(node, plan.local.getContainerAdaptation()).isHidden())
				{
					// a field EBX hides from the reader is not even named
					plan.hidden++;
					continue;
				}
			}
			if (plan.columns.size() >= PreviewRules.COLUMNS)
			{
				plan.truncatedColumns = true;
				break;
			}
			Reason reason;
			if (tableProtected)
			{
				reason = Reason.TABLE_PROTECTED;
			}
			else if (node != null && DataPreview.notAValue(node))
			{
				reason = Reason.NOT_A_VALUE;
			}
			else
			{
				final String sensitivity = access.hidden(column, CatalogPaths.Column.SENSITIVITY) ? null : column.getString(CatalogPaths.Column.SENSITIVITY);
				reason = PreviewRules.column(sensitivity, DataPreview.tags(access, pDataset, column, CatalogPaths.Column.TAGS, tagCache), false);
				if (reason == Reason.SHOWN && DataPreview.protectedTagPending(pSession, access, pDataset, column, tagCache))
				{
					reason = Reason.PENDING_REVIEW;
				}
			}
			plan.columns.add(new Planned(column, name, reason, node, path));
		}
		if (plan.problem == null && plan.columns.isEmpty() && plan.hidden == 0)
		{
			plan.problem = Problem.NO_COLUMNS;
		}
		return plan;
	}

	static int position(final Adaptation pColumn)
	{
		final Object value = pColumn.get(CatalogPaths.Column.POSITION);
		return value instanceof Number ? ((Number) value).intValue() : Integer.MAX_VALUE;
	}

	/** The facts of the tags of a record; null when the reader may not read the tags field (nothing says the record is harmless). */
	private static List<TagFacts> tags(final FieldAccess pAccess, final Adaptation pDataset, final Adaptation pRecord, final Path pField, final Map<String, TagFacts> pCache)
	{
		if (pAccess.hidden(pRecord, pField))
		{
			return null;
		}
		final Object value = pRecord.get(pField);
		final List<TagFacts> out = new ArrayList<TagFacts>();
		if (value instanceof List)
		{
			for (final Object code : (List<?>) value)
			{
				out.add(code instanceof String ? DataPreview.tag(pAccess, pDataset, (String) code, pCache) : TagFacts.unknown());
			}
		}
		return out;
	}

	private static TagFacts tag(final FieldAccess pAccess, final Adaptation pDataset, final String pCode, final Map<String, TagFacts> pCache)
	{
		TagFacts facts = pCache.get(pCode);
		if (facts == null)
		{
			final Adaptation tag = CatalogRecords.byKey(pDataset, CatalogPaths.TAG, pCode);
			facts = tag == null || !pAccess.readable(tag) || pAccess.hidden(tag, CatalogPaths.Tag.SENSITIVITY) || pAccess.hidden(tag, CatalogPaths.Tag.FAMILY)
				? TagFacts.unknown() : new TagFacts(tag.getString(CatalogPaths.Tag.SENSITIVITY), tag.getString(CatalogPaths.Tag.FAMILY));
			pCache.put(pCode, facts);
		}
		return facts;
	}

	/**
	 * Whether a protected tag is proposed on the column and nobody decided yet. Asked only for a column everything else would show.
	 * A suggestion the reader cannot read counts: the column stays masked until somebody who can has decided.
	 */
	private static boolean protectedTagPending(final Session pSession, final FieldAccess pAccess, final Adaptation pDataset, final Adaptation pColumn,
		final Map<String, TagFacts> pCache)
	{
		final AdaptationTable suggestions = pDataset.getTable(CatalogPaths.TAG_SUGGESTION);
		// read without the reader's session on purpose: a suggestion hidden from the reader must still mask
		final RequestResult result = suggestions
			.createRequestResult("./column='" + pColumn.getOccurrencePrimaryKey().format().replace("'", "''") + "' and ./status='PENDING'");
		try
		{
			for (Adaptation suggestion; (suggestion = result.nextAdaptation()) != null;)
			{
				final String code = suggestion.getString(CatalogPaths.TagSuggestion.TAG);
				final Adaptation tag = code == null ? null : CatalogRecords.byKey(pDataset, CatalogPaths.TAG, code);
				if (tag == null || !PreviewRules.open(tag.getString(CatalogPaths.Tag.SENSITIVITY)) || "PERSONAL_DATA".equals(tag.getString(CatalogPaths.Tag.FAMILY)))
				{
					return true;
				}
			}
		}
		finally
		{
			result.close();
		}
		return false;
	}

	/** A field whose value is not one simple value or a list of simple values: a file, a picture, a group. */
	private static boolean notAValue(final SchemaNode pNode)
	{
		try
		{
			return pNode.isComplex() || pNode.isAssociationNode() || pNode.isTableNode();
		}
		catch (final RuntimeException ex)
		{
			return true;
		}
	}

	/** One value as text: its XML Schema form (a date as {@code yyyy-MM-dd}, a foreign key as its raw key), a list joined, cut. */
	static String text(final SchemaNode pNode, final Object pValue)
	{
		if (pValue == null)
		{
			return null;
		}
		if (pValue instanceof List)
		{
			final List<?> values = (List<?>) pValue;
			if (values.isEmpty())
			{
				return null;
			}
			final StringBuilder out = new StringBuilder();
			for (int i = 0; i < values.size() && i < PreviewRules.LIST_VALUES; i++)
			{
				out.append(i == 0 ? "" : ", ").append(DataPreview.one(pNode, values.get(i)));
			}
			if (values.size() > PreviewRules.LIST_VALUES)
			{
				out.append(", … (").append(values.size()).append(')');
			}
			return PreviewRules.cut(out.toString());
		}
		return PreviewRules.cut(DataPreview.one(pNode, pValue));
	}

	private static String one(final SchemaNode pNode, final Object pValue)
	{
		if (pValue == null)
		{
			return "";
		}
		if (pValue instanceof String || pValue instanceof Number || pValue instanceof Boolean)
		{
			return String.valueOf(pValue);
		}
		try
		{
			return pNode.formatToXsString(pValue);
		}
		catch (final RuntimeException notFormattable)
		{
			// an object the field cannot write as text is never printed as is (its toString could be anything)
			return pValue instanceof Date ? new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ENGLISH).format((Date) pValue) : "…";
		}
	}

	/** One line per preview that read rows: who, what, how much. Never a value. */
	private static void audit(final Session pSession, final Adaptation pAsset, final int pRows, final int pShown, final int pMasked)
	{
		try
		{
			final String user = pSession.getUserReference() == null ? "?" : pSession.getUserReference().getUserId();
			LoggingCategory.getKernel().info("[data-catalog] data preview: user=" + user + " asset=" + pAsset.getOccurrencePrimaryKey().format() + " rows=" + pRows
				+ " columnsShown=" + pShown + " columnsMasked=" + pMasked);
		}
		catch (final RuntimeException ignored)
		{
			// the log never fails a preview
		}
	}
}
