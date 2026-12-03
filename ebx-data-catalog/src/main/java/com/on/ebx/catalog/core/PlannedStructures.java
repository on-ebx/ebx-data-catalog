package com.on.ebx.catalog.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * 2026-12-03, planned structures (lots 1 and 2 of catalog-planned-structures/CADRAGE.md): what the catalog hands to the team that
 * owns a platform for the tables and columns a steward planned: the DDL in the platform's dialect, a dbt schema file and an ODCS v3
 * contract. Pure: no EBX type, so every rule is tested without an instance. The catalog never runs what this class writes.
 * <p>
 * Names. A plain name (letters, digits, underscore, not starting with a digit) is folded the way the platform folds an unquoted
 * name (upper case on Snowflake and H2, lower case on PostgreSQL and Databricks) and written quoted, which means the same thing:
 * that is also how the scan of the source will spell it, so the planned table can be found again. Any other name is kept as typed
 * and quoted, and the script says so.
 */
public final class PlannedStructures
{
	private PlannedStructures()
	{
	}

	/** The dialects the catalog writes. */
	public enum Dialect
	{
		SNOWFLAKE, POSTGRESQL, DATABRICKS, H2
	}

	/** One planned table or column, as read from a {@code StructureChangeItem} row. */
	public static final class Item
	{
		public String operation = "ADD_COLUMN";
		public String schema;
		public String table;
		public String column;
		public Integer position;
		public String dataType;
		public Integer length;
		public Integer precision;
		public Integer scale;
		public String nativeType;
		public boolean nullable = true;
		public boolean primaryKey;
		public String referencedTable;
		public String referencedColumn;
		public String businessName;
		public String description;
		public String glossaryTerm;
		public String sensitivity;
		public String owner;

		public boolean isTable()
		{
			return "ADD_TABLE".equals(this.operation);
		}
	}

	/** The change the items belong to, for the headers of what is written. */
	public static final class Change
	{
		public String id;
		public String title;
		public String reason;
		public String status;
		public String sourceId;
		public String sourceLabel;
		public String platform;
		public String preparedBy;
		public String approvedBy;
	}

	/** A table of the change: its own row (null when the table exists at the source) and its column rows, in order. */
	public static final class Table
	{
		public final String schema;
		public final String name;
		public Item own;
		public final List<Item> columns = new ArrayList<Item>();

		Table(final String pSchema, final String pName)
		{
			this.schema = pSchema;
			this.name = pName;
		}

		public boolean isNew()
		{
			return this.own != null;
		}
	}

	private static final java.util.regex.Pattern PLAIN = java.util.regex.Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
	/** A native type typed by a person: a word and an optional (digits, commas) part, nothing that ends a statement. */
	private static final java.util.regex.Pattern NATIVE = java.util.regex.Pattern.compile("[A-Za-z][A-Za-z0-9_ ]{0,60}(\\(\\s*\\d+\\s*(,\\s*\\d+\\s*)?\\))?");
	private static final int CONSTRAINT_MAX = 63;

	/** The dialect of a source's platform (the Source table's enumeration), or null when the catalog does not write it. */
	public static Dialect dialect(final String pPlatform)
	{
		if (pPlatform == null)
		{
			return null;
		}
		for (final Dialect d : Dialect.values())
		{
			if (d.name().equals(pPlatform.trim().toUpperCase(Locale.ENGLISH)))
			{
				return d;
			}
		}
		return null;
	}

	/** True when the name is plain (see the class comment) and is therefore folded. */
	public static boolean plain(final String pName)
	{
		return pName != null && PlannedStructures.PLAIN.matcher(pName).matches();
	}

	/** The name as the platform stores it: a plain name folded, any other kept as typed. */
	public static String folded(final Dialect pDialect, final String pName)
	{
		if (pName == null || !PlannedStructures.plain(pName))
		{
			return pName;
		}
		return pDialect == Dialect.SNOWFLAKE || pDialect == Dialect.H2 ? pName.toUpperCase(Locale.ENGLISH) : pName.toLowerCase(Locale.ENGLISH);
	}

	/** The qualified name as the scan of the source will write it: {@code SCHEMA.TABLE}, each part folded. */
	public static String expectedName(final Dialect pDialect, final String pSchema, final String pTable)
	{
		final StringBuilder b = new StringBuilder();
		if (pSchema != null && !pSchema.trim().isEmpty())
		{
			for (final String part : pSchema.trim().split("\\."))
			{
				b.append(PlannedStructures.folded(pDialect, part.trim())).append('.');
			}
		}
		return b.append(PlannedStructures.folded(pDialect, pTable == null ? "" : pTable.trim())).toString();
	}

	/** One identifier, folded then quoted for the dialect. */
	public static String quote(final Dialect pDialect, final String pName)
	{
		final String n = PlannedStructures.folded(pDialect, pName);
		final char q = pDialect == Dialect.DATABRICKS ? '`' : '"';
		return q + n.replace(String.valueOf(q), String.valueOf(q) + q) + q;
	}

	/** {@code "SCHEMA"."TABLE"} (a schema written DB.SCHEMA gives three parts). */
	public static String qualified(final Dialect pDialect, final String pSchema, final String pTable)
	{
		final StringBuilder b = new StringBuilder();
		if (pSchema != null && !pSchema.trim().isEmpty())
		{
			for (final String part : pSchema.trim().split("\\."))
			{
				b.append(PlannedStructures.quote(pDialect, part.trim())).append('.');
			}
		}
		return b.append(PlannedStructures.quote(pDialect, pTable.trim())).toString();
	}

	/** True when a native type typed by a person may be written as is. */
	public static boolean validNativeType(final String pType)
	{
		return pType != null && PlannedStructures.NATIVE.matcher(pType.trim()).matches();
	}

	/** The type written in the DDL: the native type when one is given and valid, else the dialect's type for the normalised one. */
	public static String type(final Dialect pDialect, final Item pItem)
	{
		if (pItem.nativeType != null && !pItem.nativeType.trim().isEmpty() && PlannedStructures.validNativeType(pItem.nativeType))
		{
			return pItem.nativeType.trim().toUpperCase(Locale.ENGLISH);
		}
		final String t = pItem.dataType == null ? "" : pItem.dataType;
		final Integer len = pItem.length != null && pItem.length.intValue() > 0 ? pItem.length : null;
		if ("STRING".equals(t))
		{
			if (pDialect == Dialect.DATABRICKS)
			{
				return "STRING";
			}
			return len != null ? "VARCHAR(" + len + ")" : pDialect == Dialect.POSTGRESQL ? "TEXT" : "VARCHAR";
		}
		if ("INTEGER".equals(t))
		{
			return pDialect == Dialect.DATABRICKS ? "INT" : "INTEGER";
		}
		if ("DECIMAL".equals(t))
		{
			final int p = pItem.precision != null && pItem.precision.intValue() > 0 ? pItem.precision.intValue() : 18;
			final int s = pItem.scale != null && pItem.scale.intValue() >= 0 ? Math.min(pItem.scale.intValue(), p) : pItem.precision == null ? 2 : 0;
			return (pDialect == Dialect.SNOWFLAKE ? "NUMBER" : pDialect == Dialect.POSTGRESQL ? "NUMERIC" : "DECIMAL") + "(" + p + "," + s + ")";
		}
		if ("BOOLEAN".equals(t))
		{
			return "BOOLEAN";
		}
		if ("DATE".equals(t))
		{
			return "DATE";
		}
		if ("TIMESTAMP".equals(t))
		{
			return pDialect == Dialect.SNOWFLAKE ? "TIMESTAMP_NTZ" : "TIMESTAMP";
		}
		if ("BINARY".equals(t))
		{
			return pDialect == Dialect.POSTGRESQL ? "BYTEA" : pDialect == Dialect.H2 ? "VARBINARY" : "BINARY";
		}
		if ("JSON".equals(t))
		{
			return pDialect == Dialect.SNOWFLAKE ? "VARIANT" : pDialect == Dialect.POSTGRESQL ? "JSONB" : pDialect == Dialect.H2 ? "JSON" : "STRING";
		}
		return null;
	}

	/** A SQL text literal on one line, quotes doubled. */
	public static String literal(final String pText)
	{
		return "'" + PlannedStructures.oneLine(pText).replace("'", "''") + "'";
	}

	/** Line breaks and tabs become spaces, runs of spaces one. */
	public static String oneLine(final String pText)
	{
		return pText == null ? "" : pText.replaceAll("[\\r\\n\\t\\u0000-\\u001f]+", " ").replaceAll(" {2,}", " ").trim();
	}

	/** What the catalog says of a table or column, for its comment at the platform: description, glossary term, classification. */
	static String comment(final Item pItem)
	{
		final List<String> parts = new ArrayList<String>();
		final String d = PlannedStructures.oneLine(pItem.description);
		if (!d.isEmpty())
		{
			parts.add(d);
		}
		else if (pItem.businessName != null && !pItem.businessName.trim().isEmpty())
		{
			parts.add(PlannedStructures.oneLine(pItem.businessName));
		}
		if (pItem.glossaryTerm != null && !pItem.glossaryTerm.trim().isEmpty())
		{
			parts.add("term: " + PlannedStructures.oneLine(pItem.glossaryTerm));
		}
		if (pItem.sensitivity != null && !pItem.sensitivity.trim().isEmpty())
		{
			parts.add("classification: " + pItem.sensitivity.trim().toLowerCase(Locale.ENGLISH));
		}
		return String.join(" · ", parts);
	}

	/** The key of a table in a change: schema and name as the platform stores them. */
	static String tableKey(final Dialect pDialect, final String pSchema, final String pTable)
	{
		return PlannedStructures.expectedName(pDialect, pSchema, pTable);
	}

	/** The tables of a change, in the order of their first row, each with its own row and its columns ordered by position. */
	public static List<Table> tables(final Dialect pDialect, final List<Item> pItems)
	{
		final Map<String, Table> byKey = new LinkedHashMap<String, Table>();
		for (final Item i : pItems)
		{
			if (i.table == null || i.table.trim().isEmpty())
			{
				continue;
			}
			final String key = PlannedStructures.tableKey(pDialect, i.schema, i.table);
			Table t = byKey.get(key);
			if (t == null)
			{
				t = new Table(i.schema == null ? null : i.schema.trim(), i.table.trim());
				byKey.put(key, t);
			}
			if (i.isTable())
			{
				if (t.own == null)
				{
					t.own = i;
				}
			}
			else
			{
				t.columns.add(i);
			}
		}
		for (final Table t : byKey.values())
		{
			final List<Item> sorted = new ArrayList<Item>(t.columns);
			Collections.sort(sorted, new Comparator<Item>()
			{
				@Override
				public int compare(final Item pA, final Item pB)
				{
					final int a = pA.position == null ? Integer.MAX_VALUE : pA.position.intValue(), b = pB.position == null ? Integer.MAX_VALUE : pB.position.intValue();
					return a < b ? -1 : a > b ? 1 : 0;
				}
			});
			t.columns.clear();
			t.columns.addAll(sorted);
		}
		return new ArrayList<Table>(byKey.values());
	}

	/**
	 * What a person must fix before the change can be approved: an empty answer means it can. Each problem is one sentence in
	 * English with the row it is about; the screens show them as they are.
	 */
	public static List<String> problems(final Dialect pDialect, final List<Item> pItems)
	{
		final List<String> out = new ArrayList<String>();
		if (pDialect == null)
		{
			out.add("The source's platform is not one the catalog writes DDL for (Snowflake, PostgreSQL, Databricks, H2).");
		}
		if (pItems.isEmpty())
		{
			out.add("The change has no table or column.");
		}
		final Dialect d = pDialect == null ? Dialect.POSTGRESQL : pDialect;
		final java.util.Set<String> seen = new java.util.HashSet<String>();
		for (final Item i : pItems)
		{
			final String where = PlannedStructures.label(i);
			if (i.table == null || i.table.trim().isEmpty())
			{
				out.add(where + ": no table name.");
				continue;
			}
			if (PlannedStructures.control(i.schema) || PlannedStructures.control(i.table) || PlannedStructures.control(i.column))
			{
				out.add(where + ": a name holds a line break or a control character.");
			}
			if (i.isTable())
			{
				if (i.column != null && !i.column.trim().isEmpty())
				{
					out.add(where + ": a New table row names no column (add one New column row per column).");
				}
				continue;
			}
			if (i.column == null || i.column.trim().isEmpty())
			{
				out.add(where + ": no column name.");
				continue;
			}
			final String key = PlannedStructures.tableKey(d, i.schema, i.table) + "." + PlannedStructures.folded(d, i.column.trim()) + "|" + i.operation;
			if (!seen.add(key))
			{
				out.add(where + ": the same column is planned twice.");
			}
			final boolean needsType = "ADD_COLUMN".equals(i.operation) || "CHANGE_TYPE".equals(i.operation);
			if (needsType && PlannedStructures.type(d, i) == null)
			{
				out.add(where + ": no type (choose one, or type a native type).");
			}
			if (i.nativeType != null && !i.nativeType.trim().isEmpty() && !PlannedStructures.validNativeType(i.nativeType))
			{
				out.add(where + ": the native type \"" + PlannedStructures.oneLine(i.nativeType) + "\" is not a type name (a word and an optional (n) or (p,s)).");
			}
			if ("ADD_REFERENCE".equals(i.operation) && (i.referencedTable == null || i.referencedTable.trim().isEmpty()))
			{
				out.add(where + ": a new reference needs the table it points to.");
			}
		}
		for (final Table t : PlannedStructures.tables(d, pItems))
		{
			if (t.isNew() && t.columns.isEmpty())
			{
				out.add(PlannedStructures.label(t.own) + ": a new table needs at least one New column row.");
			}
		}
		return out;
	}

	private static boolean control(final String pName)
	{
		return pName != null && pName.matches("(?s).*[\\u0000-\\u001f].*");
	}

	/** "New column SALES.ORDERS.AMOUNT" style, for messages. */
	public static String label(final Item pItem)
	{
		final String op = "ADD_TABLE".equals(pItem.operation) ? "New table" : "CHANGE_TYPE".equals(pItem.operation) ? "Change of type"
			: "ADD_REFERENCE".equals(pItem.operation) ? "New reference" : "New column";
		final StringBuilder b = new StringBuilder(op).append(' ');
		if (pItem.schema != null && !pItem.schema.trim().isEmpty())
		{
			b.append(PlannedStructures.oneLine(pItem.schema)).append('.');
		}
		b.append(pItem.table == null ? "?" : PlannedStructures.oneLine(pItem.table));
		if (!"ADD_TABLE".equals(pItem.operation) && pItem.column != null && !pItem.column.trim().isEmpty())
		{
			b.append('.').append(PlannedStructures.oneLine(pItem.column));
		}
		return b.toString();
	}

	// ------------------------------------------------------------------------------------------------------------------ DDL

	/** The DDL of a change, one statement or comment line per entry. Nothing is written for a change that has problems: the lines say why. */
	public static List<String> ddl(final Change pChange, final List<Item> pItems)
	{
		final Dialect d = PlannedStructures.dialect(pChange.platform);
		final List<String> out = new ArrayList<String>();
		out.add("-- " + PlannedStructures.oneLine(pChange.title) + " (planned structure change " + PlannedStructures.oneLine(pChange.id) + ")");
		out.add("-- Source: " + PlannedStructures.oneLine(pChange.sourceLabel) + " (" + PlannedStructures.oneLine(pChange.platform) + "). Status: "
			+ PlannedStructures.oneLine(pChange.status) + (pChange.approvedBy == null || pChange.approvedBy.isEmpty() ? "" : ", approved by " + PlannedStructures.oneLine(pChange.approvedBy)) + ".");
		out.add("-- Written by the ON EBX data catalog. The catalog does not run it: the team that owns the platform runs it, with its own tools.");
		final List<String> problems = PlannedStructures.problems(d, pItems);
		if (!problems.isEmpty())
		{
			out.add("-- NOT WRITTEN, to fix first:");
			for (final String p : problems)
			{
				out.add("--   " + PlannedStructures.oneLine(p));
			}
			return out;
		}
		if (d == Dialect.SNOWFLAKE || d == Dialect.DATABRICKS)
		{
			out.add("-- " + (d == Dialect.SNOWFLAKE ? "Snowflake" : "Databricks") + " records primary and foreign keys without enforcing them.");
		}
		final List<String> kept = new ArrayList<String>();
		final List<String> references = new ArrayList<String>();
		final List<String> comments = new ArrayList<String>();
		for (final Table t : PlannedStructures.tables(d, pItems))
		{
			PlannedStructures.keptAsTyped(t.schema, kept);
			PlannedStructures.keptAsTyped(t.name, kept);
			final String table = PlannedStructures.qualified(d, t.schema, t.name);
			out.add("");
			if (t.isNew())
			{
				out.add("CREATE TABLE " + table + " (");
				final List<String> defs = new ArrayList<String>();
				final List<String> keys = new ArrayList<String>();
				for (final Item c : t.columns)
				{
					if (!"ADD_COLUMN".equals(c.operation))
					{
						continue;
					}
					PlannedStructures.keptAsTyped(c.column, kept);
					defs.add("  " + PlannedStructures.columnDefinition(d, c));
					if (c.primaryKey)
					{
						keys.add(PlannedStructures.quote(d, c.column.trim()));
					}
					PlannedStructures.reference(d, t, c, references);
					PlannedStructures.columnComment(d, table, c, comments);
				}
				if (!keys.isEmpty())
				{
					defs.add("  CONSTRAINT " + PlannedStructures.quote(d, PlannedStructures.constraint(t.name, null, "pk")) + " PRIMARY KEY (" + String.join(", ", keys) + ")");
				}
				out.add(String.join(",\n", defs));
				final String tableComment = PlannedStructures.comment(t.own);
				out.add(")" + (!tableComment.isEmpty() && (d == Dialect.SNOWFLAKE) ? " COMMENT = " + PlannedStructures.literal(tableComment)
					: !tableComment.isEmpty() && d == Dialect.DATABRICKS ? " COMMENT " + PlannedStructures.literal(tableComment) : "") + ";");
				if (!tableComment.isEmpty() && (d == Dialect.POSTGRESQL || d == Dialect.H2))
				{
					comments.add("COMMENT ON TABLE " + table + " IS " + PlannedStructures.literal(tableComment) + ";");
				}
				continue;
			}
			for (final Item c : t.columns)
			{
				PlannedStructures.keptAsTyped(c.column, kept);
				final String col = PlannedStructures.quote(d, c.column.trim());
				if ("ADD_COLUMN".equals(c.operation))
				{
					final String inline = PlannedStructures.inlineComment(d, c);
					out.add("ALTER TABLE " + table + " ADD COLUMN " + PlannedStructures.columnDefinitionNoComment(d, c) + inline + ";");
					if (!c.nullable)
					{
						out.add("-- " + PlannedStructures.oneLine(PlannedStructures.folded(d, c.column.trim())) + " is NOT NULL: on a table that already has rows, the platform refuses it without a default value.");
					}
					if (c.primaryKey)
					{
						out.add("-- " + PlannedStructures.oneLine(PlannedStructures.folded(d, c.column.trim())) + " is marked as a key: change the table's primary key by hand if that is meant.");
					}
					PlannedStructures.reference(d, t, c, references);
					if (inline.isEmpty())
					{
						PlannedStructures.columnComment(d, table, c, comments);
					}
				}
				else if ("CHANGE_TYPE".equals(c.operation))
				{
					final String type = PlannedStructures.type(d, c);
					out.add(d == Dialect.POSTGRESQL || d == Dialect.DATABRICKS ? "ALTER TABLE " + table + " ALTER COLUMN " + col + " TYPE " + type + ";"
						: "ALTER TABLE " + table + " ALTER COLUMN " + col + " SET DATA TYPE " + type + ";");
					if (d == Dialect.DATABRICKS)
					{
						out.add("-- Databricks changes a column's type only to a wider one, with type widening on for the table.");
					}
				}
				else if ("ADD_REFERENCE".equals(c.operation))
				{
					PlannedStructures.reference(d, t, c, references);
				}
			}
		}
		if (!references.isEmpty())
		{
			out.add("");
			out.add("-- References, after the tables they join");
			out.addAll(references);
		}
		if (!comments.isEmpty())
		{
			out.add("");
			out.addAll(comments);
		}
		if (!kept.isEmpty())
		{
			out.add(3, "-- Kept as typed (quoted, case kept; the scan will report them so): " + String.join(", ", kept) + ".");
		}
		return out;
	}

	private static void keptAsTyped(final String pName, final List<String> pKept)
	{
		if (pName == null || pName.trim().isEmpty())
		{
			return;
		}
		for (final String part : pName.trim().split("\\."))
		{
			if (!PlannedStructures.plain(part.trim()) && !pKept.contains(part.trim()))
			{
				pKept.add(PlannedStructures.oneLine(part.trim()));
			}
		}
	}

	private static String columnDefinition(final Dialect pDialect, final Item pItem)
	{
		final String inline = pDialect == Dialect.SNOWFLAKE || pDialect == Dialect.DATABRICKS ? PlannedStructures.inlineComment(pDialect, pItem) : "";
		return PlannedStructures.columnDefinitionNoComment(pDialect, pItem) + inline;
	}

	private static String columnDefinitionNoComment(final Dialect pDialect, final Item pItem)
	{
		// a key column is NOT NULL whatever the row says: every platform requires it for a primary key
		return PlannedStructures.quote(pDialect, pItem.column.trim()) + " " + PlannedStructures.type(pDialect, pItem) + (pItem.nullable && !pItem.primaryKey ? "" : " NOT NULL");
	}

	private static String inlineComment(final Dialect pDialect, final Item pItem)
	{
		if (pDialect != Dialect.SNOWFLAKE && pDialect != Dialect.DATABRICKS)
		{
			return "";
		}
		final String c = PlannedStructures.comment(pItem);
		return c.isEmpty() ? "" : " COMMENT " + PlannedStructures.literal(c);
	}

	private static void columnComment(final Dialect pDialect, final String pTable, final Item pItem, final List<String> pOut)
	{
		if (pDialect != Dialect.POSTGRESQL && pDialect != Dialect.H2)
		{
			return;
		}
		final String c = PlannedStructures.comment(pItem);
		if (!c.isEmpty())
		{
			pOut.add("COMMENT ON COLUMN " + pTable + "." + PlannedStructures.quote(pDialect, pItem.column.trim()) + " IS " + PlannedStructures.literal(c) + ";");
		}
	}

	private static void reference(final Dialect pDialect, final Table pTable, final Item pItem, final List<String> pOut)
	{
		if (pItem.referencedTable == null || pItem.referencedTable.trim().isEmpty())
		{
			return;
		}
		final String target = pItem.referencedTable.trim();
		final int dot = target.lastIndexOf('.');
		final String targetSchema = dot < 0 ? pTable.schema : target.substring(0, dot);
		final String targetTable = dot < 0 ? target : target.substring(dot + 1);
		final String targetColumn = pItem.referencedColumn == null || pItem.referencedColumn.trim().isEmpty() ? null : pItem.referencedColumn.trim();
		pOut.add("ALTER TABLE " + PlannedStructures.qualified(pDialect, pTable.schema, pTable.name) + " ADD CONSTRAINT "
			+ PlannedStructures.quote(pDialect, PlannedStructures.constraint(pTable.name, pItem.column, "fk")) + " FOREIGN KEY (" + PlannedStructures.quote(pDialect, pItem.column.trim())
			+ ") REFERENCES " + PlannedStructures.qualified(pDialect, targetSchema, targetTable) + (targetColumn == null ? "" : " (" + PlannedStructures.quote(pDialect, targetColumn) + ")") + ";");
	}

	/** {@code <table>_<column>_<suffix>}, plain characters only, at most 63 characters (the PostgreSQL limit). */
	static String constraint(final String pTable, final String pColumn, final String pSuffix)
	{
		final String base = (pTable + (pColumn == null ? "" : "_" + pColumn.trim())).replaceAll("[^A-Za-z0-9_]+", "_");
		final String tail = "_" + pSuffix;
		return (base.length() + tail.length() > PlannedStructures.CONSTRAINT_MAX ? base.substring(0, PlannedStructures.CONSTRAINT_MAX - tail.length()) : base) + tail;
	}

	// ------------------------------------------------------------------------------------------------------------------ dbt

	/** A dbt {@code schema.yml} for the new tables of a change (models, columns, descriptions, tests from keys and references). */
	public static String dbtSchema(final Change pChange, final List<Item> pItems)
	{
		final Dialect d = PlannedStructures.dialect(pChange.platform) == null ? Dialect.POSTGRESQL : PlannedStructures.dialect(pChange.platform);
		final StringBuilder b = new StringBuilder();
		b.append("# ").append(PlannedStructures.oneLine(pChange.title)).append(" (planned structure change ").append(PlannedStructures.oneLine(pChange.id)).append(")\n");
		b.append("# Written by the ON EBX data catalog for the new tables of the change; columns added to existing tables are listed at the end.\n");
		b.append("version: 2\n\nmodels:\n");
		final List<String> altered = new ArrayList<String>();
		int models = 0;
		final List<Table> newTables = new ArrayList<Table>();
		for (final Table t : PlannedStructures.tables(d, pItems))
		{
			if (t.isNew())
			{
				newTables.add(t);
			}
		}
		for (final Table t : PlannedStructures.tables(d, pItems))
		{
			if (!t.isNew())
			{
				for (final Item c : t.columns)
				{
					altered.add(PlannedStructures.label(c));
				}
				continue;
			}
			models++;
			b.append("  - name: ").append(PlannedStructures.yamlText(PlannedStructures.folded(d, t.name))).append('\n');
			PlannedStructures.yamlDescription(b, "    ", t.own);
			PlannedStructures.yamlMeta(b, "    ", t.own);
			b.append("    columns:\n");
			int keys = 0;
			for (final Item c : t.columns)
			{
				keys += c.primaryKey ? 1 : 0;
			}
			for (final Item c : t.columns)
			{
				if (!"ADD_COLUMN".equals(c.operation))
				{
					continue;
				}
				b.append("      - name: ").append(PlannedStructures.yamlText(PlannedStructures.folded(d, c.column.trim()))).append('\n');
				b.append("        data_type: ").append(PlannedStructures.yamlText(PlannedStructures.type(d, c).toLowerCase(Locale.ENGLISH))).append('\n');
				PlannedStructures.yamlDescription(b, "        ", c);
				PlannedStructures.yamlMeta(b, "        ", c);
				final List<String> tests = new ArrayList<String>();
				if (!c.nullable || c.primaryKey)
				{
					tests.add("          - not_null");
				}
				if (c.primaryKey && keys == 1)
				{
					tests.add("          - unique");
				}
				final String[] to = PlannedStructures.referenceTarget(d, t, c, newTables);
				if (to != null)
				{
					tests.add("          - relationships:\n              to: " + PlannedStructures.yamlText("ref('" + to[0].replace("'", "") + "')") + "\n              field: " + PlannedStructures.yamlText(to[1]));
				}
				else if (c.referencedTable != null && !c.referencedTable.trim().isEmpty())
				{
					b.append("        # relationships test left out: the column of ").append(PlannedStructures.oneLine(c.referencedTable)).append(" it points to is not known\n");
				}
				if (!tests.isEmpty())
				{
					b.append("        data_tests:\n");
					for (final String test : tests)
					{
						b.append(test).append('\n');
					}
				}
			}
		}
		if (models == 0)
		{
			b.setLength(b.length() - "models:\n".length());
			b.append("models: []\n");
		}
		if (!altered.isEmpty())
		{
			b.append("\n# Changes to existing tables (add them to their models by hand):\n");
			for (final String a : altered)
			{
				b.append("#   ").append(a).append('\n');
			}
		}
		return b.toString();
	}

	/**
	 * The model and the column a reference points to, for a dbt relationships test: the column named on the row, else the single
	 * key column of a table planned in the same change; null when neither is known (the test is then left out, not guessed).
	 */
	static String[] referenceTarget(final Dialect pDialect, final Table pFrom, final Item pColumn, final List<Table> pNewTables)
	{
		if (pColumn.referencedTable == null || pColumn.referencedTable.trim().isEmpty())
		{
			return null;
		}
		final String target = pColumn.referencedTable.trim();
		final int dot = target.lastIndexOf('.');
		final String targetSchema = dot < 0 ? pFrom.schema : target.substring(0, dot);
		final String targetTable = dot < 0 ? target : target.substring(dot + 1);
		if (pColumn.referencedColumn != null && !pColumn.referencedColumn.trim().isEmpty())
		{
			return new String[] { PlannedStructures.folded(pDialect, targetTable), PlannedStructures.folded(pDialect, pColumn.referencedColumn.trim()) };
		}
		final String wanted = PlannedStructures.tableKey(pDialect, targetSchema, targetTable);
		for (final Table t : pNewTables)
		{
			if (!PlannedStructures.tableKey(pDialect, t.schema, t.name).equals(wanted))
			{
				continue;
			}
			String key = null;
			for (final Item c : t.columns)
			{
				if (c.primaryKey)
				{
					if (key != null)
					{
						return null;
					}
					key = c.column.trim();
				}
			}
			return key == null ? null : new String[] { PlannedStructures.folded(pDialect, t.name), PlannedStructures.folded(pDialect, key) };
		}
		return null;
	}

	private static void yamlDescription(final StringBuilder pOut, final String pIndent, final Item pItem)
	{
		final String d = PlannedStructures.oneLine(pItem.description);
		final String text = !d.isEmpty() ? d : PlannedStructures.oneLine(pItem.businessName);
		if (!text.isEmpty())
		{
			pOut.append(pIndent).append("description: ").append(PlannedStructures.yamlText(text)).append('\n');
		}
	}

	private static void yamlMeta(final StringBuilder pOut, final String pIndent, final Item pItem)
	{
		final List<String> meta = new ArrayList<String>();
		if (pItem.businessName != null && !pItem.businessName.trim().isEmpty())
		{
			meta.add("business_name: " + PlannedStructures.yamlText(PlannedStructures.oneLine(pItem.businessName)));
		}
		if (pItem.glossaryTerm != null && !pItem.glossaryTerm.trim().isEmpty())
		{
			meta.add("glossary_term: " + PlannedStructures.yamlText(PlannedStructures.oneLine(pItem.glossaryTerm)));
		}
		if (pItem.sensitivity != null && !pItem.sensitivity.trim().isEmpty())
		{
			meta.add("classification: " + PlannedStructures.yamlText(pItem.sensitivity.trim().toLowerCase(Locale.ENGLISH)));
		}
		if (pItem.owner != null && !pItem.owner.trim().isEmpty())
		{
			meta.add("owner: " + PlannedStructures.yamlText(PlannedStructures.oneLine(pItem.owner)));
		}
		if (meta.isEmpty())
		{
			return;
		}
		pOut.append(pIndent).append("meta:\n");
		for (final String m : meta)
		{
			pOut.append(pIndent).append("  ").append(m).append('\n');
		}
	}

	/** A YAML scalar: plain when safe, else double-quoted with escapes. */
	static String yamlText(final String pText)
	{
		final String t = pText == null ? "" : pText;
		if (t.matches("[A-Za-z_][A-Za-z0-9_ .,()/-]*") && !t.endsWith(" ") && !t.matches("(?i)(true|false|yes|no|on|off|null|~)"))
		{
			return t;
		}
		return "\"" + t.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
	}

	// ------------------------------------------------------------------------------------------------------------------ ODCS

	private static final ObjectMapper JSON = new ObjectMapper();

	/** An ODCS v3 contract of the new tables of a change, status {@code draft} until approved, {@code proposed} after. */
	public static ObjectNode contract(final Change pChange, final List<Item> pItems)
	{
		final Dialect d = PlannedStructures.dialect(pChange.platform) == null ? Dialect.POSTGRESQL : PlannedStructures.dialect(pChange.platform);
		final ObjectNode c = PlannedStructures.JSON.createObjectNode();
		c.put("apiVersion", "v3.0.2");
		c.put("kind", "DataContract");
		c.put("id", "structure-change-" + PlannedStructures.oneLine(pChange.id));
		c.put("name", PlannedStructures.oneLine(pChange.title));
		c.put("version", "0.1.0");
		c.put("status", "DRAFT".equals(pChange.status) ? "draft" : "proposed");
		final String reason = PlannedStructures.oneLine(pChange.reason);
		if (!reason.isEmpty())
		{
			c.putObject("description").put("purpose", reason);
		}
		final ArrayNode servers = c.putArray("servers");
		final ObjectNode server = servers.addObject();
		server.put("server", pChange.sourceId == null ? "source" : pChange.sourceId);
		server.put("type", d == Dialect.POSTGRESQL ? "postgres" : d.name().toLowerCase(Locale.ENGLISH));
		final ArrayNode schema = c.putArray("schema");
		for (final Table t : PlannedStructures.tables(d, pItems))
		{
			if (!t.isNew())
			{
				continue;
			}
			final ObjectNode o = schema.addObject();
			o.put("name", PlannedStructures.folded(d, t.name));
			o.put("physicalName", PlannedStructures.expectedName(d, t.schema, t.name));
			o.put("logicalType", "object");
			o.put("physicalType", "table");
			PlannedStructures.meaning(o, t.own);
			final ArrayNode props = o.putArray("properties");
			int keyPosition = 0;
			for (final Item col : t.columns)
			{
				if (!"ADD_COLUMN".equals(col.operation))
				{
					continue;
				}
				final ObjectNode p = props.addObject();
				p.put("name", PlannedStructures.folded(d, col.column.trim()));
				p.put("logicalType", PlannedStructures.logicalType(col.dataType));
				p.put("physicalType", PlannedStructures.type(d, col));
				p.put("required", !col.nullable || col.primaryKey);
				if (col.primaryKey)
				{
					p.put("primaryKey", true);
					p.put("primaryKeyPosition", ++keyPosition);
				}
				PlannedStructures.meaning(p, col);
				if (col.referencedTable != null && !col.referencedTable.trim().isEmpty())
				{
					PlannedStructures.custom(p, "references", col.referencedTable.trim() + (col.referencedColumn == null || col.referencedColumn.trim().isEmpty() ? "" : "." + col.referencedColumn.trim()));
				}
			}
		}
		PlannedStructures.custom(c, "preparedBy", pChange.preparedBy);
		PlannedStructures.custom(c, "approvedBy", pChange.approvedBy);
		return c;
	}

	private static void meaning(final ObjectNode pOut, final Item pItem)
	{
		if (pItem.businessName != null && !pItem.businessName.trim().isEmpty())
		{
			pOut.put("businessName", PlannedStructures.oneLine(pItem.businessName));
		}
		final String description = PlannedStructures.oneLine(pItem.description);
		if (!description.isEmpty())
		{
			pOut.put("description", description);
		}
		if (pItem.sensitivity != null && !pItem.sensitivity.trim().isEmpty())
		{
			pOut.put("classification", pItem.sensitivity.trim().toLowerCase(Locale.ENGLISH));
		}
		PlannedStructures.custom(pOut, "glossaryTerm", pItem.glossaryTerm);
		PlannedStructures.custom(pOut, "owner", pItem.owner);
	}

	private static void custom(final ObjectNode pOut, final String pProperty, final String pValue)
	{
		if (pValue == null || pValue.trim().isEmpty())
		{
			return;
		}
		final ArrayNode a = pOut.has("customProperties") ? (ArrayNode) pOut.get("customProperties") : pOut.putArray("customProperties");
		final ObjectNode o = a.addObject();
		o.put("property", pProperty);
		o.put("value", PlannedStructures.oneLine(pValue));
	}

	/** The ODCS logical type of a normalised type. */
	static String logicalType(final String pType)
	{
		if ("INTEGER".equals(pType))
		{
			return "integer";
		}
		if ("DECIMAL".equals(pType))
		{
			return "number";
		}
		if ("BOOLEAN".equals(pType))
		{
			return "boolean";
		}
		if ("DATE".equals(pType) || "TIMESTAMP".equals(pType))
		{
			return "date";
		}
		if ("JSON".equals(pType))
		{
			return "object";
		}
		return "string";
	}

	/**
	 * 2026-12-03: the XPath predicate that prefills a new row of change {@code pChangeId} ("+ New table", "+ New column" on the
	 * change form). A new column also takes the schema and table when the change names exactly one table: its single
	 * New table row, else the one table all its rows share. Otherwise the person types them.
	 */
	public static String rowPrefill(final String pChangeId, final boolean pNewTable, final List<Item> pItems)
	{
		final StringBuilder sb = new StringBuilder("./change=").append(PlannedStructures.xpathLiteral(pChangeId))
			.append(" and ./operation=").append(PlannedStructures.xpathLiteral(pNewTable ? "ADD_TABLE" : "ADD_COLUMN"));
		if (pNewTable || pItems == null) return sb.toString();
		java.util.Set<String> tables = PlannedStructures.tablesOf(pItems, true);
		if (tables.isEmpty()) tables = PlannedStructures.tablesOf(pItems, false);
		if (tables.size() != 1) return sb.toString();
		final String[] st = tables.iterator().next().split("\n", -1);
		if (!st[0].isEmpty()) sb.append(" and ./schemaName=").append(PlannedStructures.xpathLiteral(st[0]));
		sb.append(" and ./tableName=").append(PlannedStructures.xpathLiteral(st[1]));
		return sb.toString();
	}

	private static java.util.Set<String> tablesOf(final List<Item> pItems, final boolean pNewTablesOnly)
	{
		final java.util.Set<String> out = new java.util.LinkedHashSet<String>();
		for (final Item item : pItems)
		{
			if (item == null || item.table == null || item.table.trim().isEmpty() || pNewTablesOnly && !item.isTable()) continue;
			out.add((item.schema == null ? "" : item.schema.trim()) + "\n" + item.table.trim());
		}
		return out;
	}

	/** An XPath string literal: apostrophes doubled. */
	static String xpathLiteral(final String pValue)
	{
		return "'" + (pValue == null ? "" : pValue).replace("'", "''") + "'";
	}
}
