package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.ModelRelations;
import com.on.ebx.catalog.core.PlannedStructures;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.Session;

/**
 * The model of a source as the catalog knows it, for its diagram: the schemas, the tables of the schemas asked for with their
 * columns (name, type, key, what the catalog says of them), and the relations between those tables ({@link ModelRelations}).
 * Metadata only, read under the reader's session: an asset or a column EBX hides from the reader is not in the answer, a hidden
 * field of a visible one is left empty. No call to the source: what is drawn is what the last scan found.
 * <p>
 * Bounded: {@link #TABLES} tables and {@link #COLUMNS} columns per table in one answer. A large source is read schema by schema
 * ({@code pSchemas}); with none asked, a source of at most {@link #WHOLE} tables is drawn whole and a larger one starts with its
 * largest schema.
 */
public final class SourceModel
{
	private SourceModel()
	{
	}

	/** Tables one answer describes, at most. */
	public static final int TABLES = 80;
	/** A source of at most this many tables is drawn whole when no schema is asked for. */
	public static final int WHOLE = 40;
	/** Columns of one table, at most. */
	public static final int COLUMNS = 300;
	/** Assets of one source this class reads to list its schemas, at most. */
	static final int ASSETS = 20000;

	private static final ObjectMapper JSON = new ObjectMapper();

	/** See the class comment. {@code pSchemas} null or empty: the choice is this class's. */
	public static ObjectNode model(final Session pSession, final Adaptation pDataset, final Adaptation pSource, final Collection<String> pSchemas, final boolean pDeduce)
	{
		final FieldAccess access = FieldAccess.of(pSession);
		final String sourceId = pSource.getOccurrencePrimaryKey().format();
		final ObjectNode out = SourceModel.JSON.createObjectNode();
		final ObjectNode source = out.putObject("source");
		source.put("id", sourceId);
		SourceModel.put(source, "label", SourceModel.read(access, pSource, CatalogPaths.Source.LABEL));
		SourceModel.put(source, "platform", SourceModel.read(access, pSource, CatalogPaths.Source.PLATFORM));

		// every asset of the source the reader sees: its schemas, and the targets a declared relation may name
		final List<Adaptation> assets = new ArrayList<Adaptation>();
		boolean truncatedAssets = false;
		final Request request = pDataset.getTable(CatalogPaths.ASSET).createRequest();
		request.setSession(pSession);
		request.setXPathFilter("./source='" + sourceId.replace("'", "''") + "'");
		final RequestResult result = request.execute();
		try
		{
			for (Adaptation asset; (asset = result.nextAdaptation()) != null;)
			{
				if (assets.size() >= SourceModel.ASSETS)
				{
					truncatedAssets = true;
					break;
				}
				if (access.readable(asset) && !"DELETED".equals(asset.getString(CatalogPaths.Asset.STATUS)))
				{
					assets.add(asset);
				}
			}
		}
		finally
		{
			result.close();
		}
		final Map<String, List<Adaptation>> bySchema = new HashMap<String, List<Adaptation>>();
		for (final Adaptation asset : assets)
		{
			final String group = SourceModel.group(access, asset);
			List<Adaptation> list = bySchema.get(group);
			if (list == null)
			{
				list = new ArrayList<Adaptation>();
				bySchema.put(group, list);
			}
			list.add(asset);
		}
		final List<String> names = new ArrayList<String>(bySchema.keySet());
		Collections.sort(names, String.CASE_INSENSITIVE_ORDER);

		// the schemas drawn: those asked for that exist; else the largest ones that fit
		final Set<String> selected = new HashSet<String>();
		if (pSchemas != null)
		{
			for (final String schema : pSchemas)
			{
				if (schema != null && bySchema.containsKey(schema))
				{
					selected.add(schema);
				}
			}
		}
		if (selected.isEmpty() && !names.isEmpty())
		{
			final List<String> bySize = new ArrayList<String>(names);
			Collections.sort(bySize, new Comparator<String>()
			{
				@Override
				public int compare(final String pA, final String pB)
				{
					final int d = bySchema.get(pB).size() - bySchema.get(pA).size();
					return d != 0 ? d : pA.compareToIgnoreCase(pB);
				}
			});
			// a source that fits is drawn whole; a larger one starts with its largest schema, and the reader adds the others
			if (assets.size() <= SourceModel.WHOLE)
			{
				selected.addAll(names);
			}
			else
			{
				selected.add(bySize.get(0));
			}
		}
		final ArrayNode schemas = out.putArray("schemas");
		for (final String name : names)
		{
			final ObjectNode s = schemas.addObject();
			s.put("name", name);
			s.put("tables", bySchema.get(name).size());
			s.put("shown", selected.contains(name));
		}

		// the tables drawn, with their columns
		final List<Adaptation> drawn = new ArrayList<Adaptation>();
		for (final String name : names)
		{
			if (selected.contains(name))
			{
				final List<Adaptation> list = bySchema.get(name);
				Collections.sort(list, new Comparator<Adaptation>()
				{
					@Override
					public int compare(final Adaptation pA, final Adaptation pB)
					{
						return String.valueOf(pA.getString(CatalogPaths.Asset.QUALIFIED_NAME)).compareToIgnoreCase(String.valueOf(pB.getString(CatalogPaths.Asset.QUALIFIED_NAME)));
					}
				});
				drawn.addAll(list);
			}
		}
		boolean truncated = false;
		if (drawn.size() > SourceModel.TABLES)
		{
			truncated = true;
			drawn.subList(SourceModel.TABLES, drawn.size()).clear();
		}
		final Map<String, List<ModelRelations.Col>> columnsOf = new LinkedHashMap<String, List<ModelRelations.Col>>();
		final ArrayNode tables = out.putArray("tables");
		for (final Adaptation asset : drawn)
		{
			final String key = asset.getOccurrencePrimaryKey().format();
			final ObjectNode t = tables.addObject();
			t.put("key", key);
			t.put("schema", SourceModel.group(access, asset));
			t.put("name", SourceModel.name(access, asset));
			SourceModel.put(t, "label", SourceModel.read(access, asset, CatalogPaths.Asset.BUSINESS_NAME));
			SourceModel.put(t, "kind", SourceModel.read(access, asset, CatalogPaths.Asset.KIND));
			SourceModel.put(t, "description", SourceModel.cut(SourceModel.read(access, asset, CatalogPaths.Asset.DESCRIPTION), 600));
			SourceModel.put(t, "sensitivity", SourceModel.read(access, asset, CatalogPaths.Asset.SENSITIVITY));
			if (!access.hidden(asset, CatalogPaths.Asset.ROW_COUNT) && asset.get(CatalogPaths.Asset.ROW_COUNT) instanceof Number)
			{
				t.put("rows", ((Number) asset.get(CatalogPaths.Asset.ROW_COUNT)).longValue());
			}
			final List<ModelRelations.Col> cols = new ArrayList<ModelRelations.Col>();
			final ArrayNode columns = t.putArray("columns");
			final List<Adaptation> records = SourceModel.columns(pSession, access, pDataset, key);
			if (records.size() > SourceModel.COLUMNS)
			{
				t.put("moreColumns", records.size() - SourceModel.COLUMNS);
				records.subList(SourceModel.COLUMNS, records.size()).clear();
			}
			for (final Adaptation column : records)
			{
				final String name = SourceModel.read(access, column, CatalogPaths.Column.NAME);
				if (name == null || name.isEmpty())
				{
					continue;
				}
				final String type = SourceModel.read(access, column, CatalogPaths.Column.DATA_TYPE);
				final String nativeType = SourceModel.read(access, column, CatalogPaths.Column.NATIVE_TYPE);
				final String description = SourceModel.read(access, column, CatalogPaths.Column.DESCRIPTION);
				final boolean pk = !access.hidden(column, CatalogPaths.Column.PRIMARY_KEY) && Boolean.TRUE.equals(column.get(CatalogPaths.Column.PRIMARY_KEY));
				final ObjectNode c = columns.addObject();
				c.put("name", name);
				SourceModel.put(c, "label", SourceModel.read(access, column, CatalogPaths.Column.BUSINESS_NAME));
				SourceModel.put(c, "type", type);
				SourceModel.put(c, "nativeType", nativeType);
				SourceModel.put(c, "description", SourceModel.cut(description, 400));
				SourceModel.put(c, "sensitivity", SourceModel.read(access, column, CatalogPaths.Column.SENSITIVITY));
				SourceModel.put(c, "term", SourceModel.read(access, column, CatalogPaths.Column.GLOSSARY_TERM));
				if (pk)
				{
					c.put("pk", true);
				}
				if (!access.hidden(column, CatalogPaths.Column.NULLABLE) && Boolean.FALSE.equals(column.get(CatalogPaths.Column.NULLABLE)))
				{
					c.put("required", true);
				}
				cols.add(new ModelRelations.Col(name, type, nativeType, description, pk, SourceModel.read(access, column, CatalogPaths.Column.REFERENCED_TABLE),
					SourceModel.read(access, column, CatalogPaths.Column.REFERENCED_COLUMN)));
			}
			columnsOf.put(key, cols);
		}

		// relations: from the tables drawn, to any table of the source the reader sees
		final List<ModelRelations.Table> all = new ArrayList<ModelRelations.Table>();
		final Map<String, Adaptation> assetOf = new HashMap<String, Adaptation>();
		for (final Adaptation asset : assets)
		{
			final String key = asset.getOccurrencePrimaryKey().format();
			assetOf.put(key, asset);
			all.add(new ModelRelations.Table(key, SourceModel.group(access, asset), SourceModel.read(access, asset, CatalogPaths.Asset.PHYSICAL_NAME),
				SourceModel.read(access, asset, CatalogPaths.Asset.QUALIFIED_NAME), columnsOf.get(key)));
		}
		final ArrayNode relations = out.putArray("relations");
		final ArrayNode outside = out.putArray("outside");
		for (final ModelRelations.Relation r : ModelRelations.of(all, pDeduce))
		{
			final boolean inside = columnsOf.containsKey(r.to);
			final ObjectNode node = inside ? relations.addObject() : outside.addObject();
			node.put("from", r.from);
			node.put("fromColumn", r.fromColumn);
			node.put("to", r.to);
			if (r.toColumn != null)
			{
				node.put("toColumn", r.toColumn);
			}
			node.put("kind", r.kind.name());
			if (!inside)
			{
				// a table of a schema that is not drawn: its name and schema, so that the reader can add that schema
				final Adaptation target = assetOf.get(r.to);
				node.put("toName", SourceModel.name(access, target));
				node.put("toSchema", SourceModel.group(access, target));
			}
		}
		// 2026-12-03, planned structures: the tables and columns of the source's open changes, drawn dashed
		final Map<String, ObjectNode> tableNodes = new HashMap<String, ObjectNode>();
		final Map<String, String> keyByName = new HashMap<String, String>();
		for (int i = 0; i < tables.size(); i++)
		{
			final ObjectNode t = (ObjectNode) tables.get(i);
			tableNodes.put(t.path("key").asText(), t);
		}
		for (final Adaptation asset : drawn)
		{
			final String qn = SourceModel.read(access, asset, CatalogPaths.Asset.QUALIFIED_NAME);
			if (qn != null)
			{
				keyByName.put(qn.toLowerCase(java.util.Locale.ENGLISH), asset.getOccurrencePrimaryKey().format());
			}
		}
		SourceModel.planned(pSession, pDataset, sourceId, SourceModel.read(access, pSource, CatalogPaths.Source.PLATFORM), out, tables, relations, schemas, tableNodes, keyByName);
		out.put("truncated", truncated);
		out.put("truncatedAssets", truncatedAssets);
		out.put("limit", SourceModel.TABLES);
		out.put("deduced", pDeduce);
		return out;
	}

	/**
	 * 2026-12-03, planned structures: adds to the answer the tables and columns of the source's open changes the reader sees. A new
	 * table becomes a card ({@code planned} = the change id, key {@code planned:<change>:<name>}); a column planned on a drawn table is
	 * added to its card ({@code planned} on the column); a planned reference becomes a relation of kind {@code PLANNED}. Names are
	 * folded as the platform folds them ({@link PlannedStructures#folded}), so a planned column on {@code sales.customer} lands on the
	 * card of {@code SALES.CUSTOMER} of a Snowflake source.
	 */
	static void planned(final Session pSession, final Adaptation pDataset, final String pSourceId, final String pPlatform, final ObjectNode pOut, final ArrayNode pTables,
		final ArrayNode pRelations, final ArrayNode pSchemas, final Map<String, ObjectNode> pTableNodes, final Map<String, String> pKeyByName)
	{
		if (pDataset.getTable(CatalogPaths.STRUCTURE_CHANGE) == null)
		{
			return;
		}
		final PlannedStructures.Dialect dialect = PlannedStructures.dialect(pPlatform);
		final Request q = pDataset.getTable(CatalogPaths.STRUCTURE_CHANGE).createRequest();
		q.setSession(pSession);
		q.setXPathFilter("./source='" + pSourceId.replace("'", "''") + "' and (./status='DRAFT' or ./status='APPROVED' or ./status='DELIVERED')");
		final List<Adaptation> changes = new ArrayList<Adaptation>();
		final RequestResult r = q.execute();
		try
		{
			for (Adaptation c; (c = r.nextAdaptation()) != null && changes.size() < 50;)
			{
				changes.add(c);
			}
		}
		finally
		{
			r.close();
		}
		final Map<String, String> schemaNames = new HashMap<String, String>();
		for (int i = 0; i < pSchemas.size(); i++)
		{
			final String n = pSchemas.get(i).path("name").asText();
			schemaNames.put(n.toLowerCase(java.util.Locale.ENGLISH), n);
		}
		int plannedTables = 0;
		final ArrayNode summary = pOut.putArray("planned");
		for (final Adaptation change : changes)
		{
			final String changeId = change.getOccurrencePrimaryKey().format();
			final ObjectNode s = summary.addObject();
			s.put("id", changeId);
			SourceModel.put(s, "title", change.getString(CatalogPaths.StructureChange.TITLE));
			SourceModel.put(s, "status", change.getString(CatalogPaths.StructureChange.STATUS));
			final List<PlannedStructures.Item> items = StructureChanges.items(StructureChanges.rows(pDataset, changeId, pSession));
			final Map<String, String> plannedKeys = new HashMap<String, String>();
			final List<PlannedStructures.Table> list = PlannedStructures.tables(dialect, items);
			for (final PlannedStructures.Table t : list)
			{
				final String expected = PlannedStructures.expectedName(dialect, t.schema, t.name);
				if (t.isNew())
				{
					plannedKeys.put(expected.toLowerCase(java.util.Locale.ENGLISH), "planned:" + changeId + ":" + expected);
				}
			}
			for (final PlannedStructures.Table t : list)
			{
				final String expected = PlannedStructures.expectedName(dialect, t.schema, t.name);
				final String lower = expected.toLowerCase(java.util.Locale.ENGLISH);
				ObjectNode card;
				String key;
				if (t.isNew())
				{
					if (plannedTables >= SourceModel.TABLES)
					{
						continue;
					}
					plannedTables++;
					key = plannedKeys.get(lower);
					final String schema = t.schema == null ? "" : SourceModel.fold(dialect, t.schema);
					String group = schemaNames.get(schema.toLowerCase(java.util.Locale.ENGLISH));
					if (group == null)
					{
						group = schema;
						schemaNames.put(schema.toLowerCase(java.util.Locale.ENGLISH), group);
						final ObjectNode sn = pSchemas.addObject();
						sn.put("name", group);
						sn.put("tables", 0);
						sn.put("shown", true);
						sn.put("planned", true);
					}
					card = pTables.addObject();
					card.put("key", key);
					card.put("schema", group);
					card.put("name", SourceModel.fold(dialect, t.name));
					card.put("planned", changeId);
					SourceModel.put(card, "label", t.own.businessName);
					SourceModel.put(card, "description", SourceModel.cut(t.own.description, 600));
					SourceModel.put(card, "sensitivity", t.own.sensitivity);
					card.putArray("columns");
				}
				else
				{
					key = pKeyByName.get(lower);
					card = key == null ? null : pTableNodes.get(key);
					if (card == null)
					{
						continue;
					}
				}
				final ArrayNode columns = (ArrayNode) card.get("columns");
				for (final PlannedStructures.Item c : t.columns)
				{
					if (c.column == null || !"ADD_COLUMN".equals(c.operation) && !"CHANGE_TYPE".equals(c.operation))
					{
						continue;
					}
					final ObjectNode col = columns.addObject();
					col.put("name", SourceModel.fold(dialect, c.column));
					SourceModel.put(col, "label", c.businessName);
					SourceModel.put(col, "type", c.dataType);
					SourceModel.put(col, "nativeType", dialect == null ? c.nativeType : PlannedStructures.type(dialect, c));
					SourceModel.put(col, "description", SourceModel.cut(c.description, 400));
					SourceModel.put(col, "sensitivity", c.sensitivity);
					SourceModel.put(col, "term", c.glossaryTerm);
					col.put("planned", changeId);
					if ("CHANGE_TYPE".equals(c.operation))
					{
						col.put("plannedChange", "TYPE");
					}
					if (c.primaryKey)
					{
						col.put("pk", true);
					}
					if (!c.nullable)
					{
						col.put("required", true);
					}
				}
				for (final PlannedStructures.Item c : t.columns)
				{
					if (c.column == null || c.referencedTable == null || c.referencedTable.trim().isEmpty())
					{
						continue;
					}
					final String target = c.referencedTable.trim();
					final String targetName = (target.indexOf('.') < 0 && t.schema != null ? PlannedStructures.expectedName(dialect, t.schema, target)
						: PlannedStructures.expectedName(dialect, target.substring(0, Math.max(0, target.lastIndexOf('.'))), target.substring(target.lastIndexOf('.') + 1)))
						.toLowerCase(java.util.Locale.ENGLISH);
					final String to = plannedKeys.containsKey(targetName) ? plannedKeys.get(targetName) : pKeyByName.get(targetName);
					if (to == null)
					{
						continue;
					}
					final ObjectNode rel = pRelations.addObject();
					rel.put("from", key);
					rel.put("fromColumn", SourceModel.fold(dialect, c.column));
					rel.put("to", to);
					if (c.referencedColumn != null && !c.referencedColumn.trim().isEmpty())
					{
						rel.put("toColumn", SourceModel.fold(dialect, c.referencedColumn.trim()));
					}
					rel.put("kind", "PLANNED");
				}
			}
		}
	}

	private static String fold(final PlannedStructures.Dialect pDialect, final String pName)
	{
		if (pName == null)
		{
			return null;
		}
		if (pDialect == null)
		{
			return pName.trim();
		}
		final StringBuilder b = new StringBuilder();
		for (final String part : pName.trim().split("\\."))
		{
			b.append(b.length() == 0 ? "" : ".").append(PlannedStructures.folded(pDialect, part.trim()));
		}
		return b.toString();
	}

	/** The columns of an asset the reader sees, in their order. */
	private static List<Adaptation> columns(final Session pSession, final FieldAccess pAccess, final Adaptation pDataset, final String pAssetKey)
	{
		final List<Adaptation> out = new ArrayList<Adaptation>();
		final Request request = pDataset.getTable(CatalogPaths.COLUMN).createRequest();
		request.setSession(pSession);
		request.setXPathFilter("./asset='" + pAssetKey.replace("'", "''") + "'");
		final RequestResult result = request.execute();
		try
		{
			for (Adaptation column; (column = result.nextAdaptation()) != null && out.size() < SourceModel.COLUMNS * 4;)
			{
				if (pAccess.readable(column) && !"DELETED".equals(column.getString(CatalogPaths.Column.STATUS)))
				{
					out.add(column);
				}
			}
		}
		finally
		{
			result.close();
		}
		Collections.sort(out, new Comparator<Adaptation>()
		{
			@Override
			public int compare(final Adaptation pA, final Adaptation pB)
			{
				final int a = DataPreview.position(pA);
				final int b = DataPreview.position(pB);
				return a != b ? (a < b ? -1 : 1) : String.valueOf(pA.getString(CatalogPaths.Column.NAME)).compareTo(String.valueOf(pB.getString(CatalogPaths.Column.NAME)));
			}
		});
		return out;
	}

	private static String group(final FieldAccess pAccess, final Adaptation pAsset)
	{
		return ModelRelations.group(SourceModel.read(pAccess, pAsset, CatalogPaths.Asset.SCHEMA_NAME), SourceModel.read(pAccess, pAsset, CatalogPaths.Asset.QUALIFIED_NAME));
	}

	/** The short name of a table: its physical name without the path of an EBX table ({@code /root/Customer} gives {@code Customer}). */
	private static String name(final FieldAccess pAccess, final Adaptation pAsset)
	{
		String name = SourceModel.read(pAccess, pAsset, CatalogPaths.Asset.PHYSICAL_NAME);
		if (name == null || name.isEmpty())
		{
			name = SourceModel.read(pAccess, pAsset, CatalogPaths.Asset.QUALIFIED_NAME);
		}
		if (name == null || name.isEmpty())
		{
			return pAsset.getOccurrencePrimaryKey().format();
		}
		final int root = name.indexOf("/root/");
		return root >= 0 && name.length() > root + 6 ? name.substring(root + 6) : name;
	}

	private static String read(final FieldAccess pAccess, final Adaptation pRecord, final Path pField)
	{
		return pAccess.hidden(pRecord, pField) ? null : pRecord.getString(pField);
	}

	private static String cut(final String pText, final int pMax)
	{
		return pText == null || pText.length() <= pMax ? pText : pText.substring(0, pMax - 1) + "…";
	}

	private static void put(final ObjectNode pNode, final String pName, final String pValue)
	{
		if (pValue != null && !pValue.isEmpty())
		{
			pNode.put(pName, pValue);
		}
	}
}
