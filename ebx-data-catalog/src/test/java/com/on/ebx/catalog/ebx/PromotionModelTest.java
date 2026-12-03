package com.on.ebx.catalog.ebx;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.on.ebx.catalog.core.PromotionModel;
import com.on.ebx.catalog.core.PromotionModel.Child;
import com.on.ebx.catalog.core.PromotionModel.Kind;
import com.on.ebx.catalog.core.PromotionModel.Ref;
import com.on.ebx.catalog.core.PromotionModel.Target;

/**
 * The promotion between environments decided every table of DataCatalog.xsd: each one moves (a kind, or the child rows of a kind)
 * or never moves, with a reason, never both and never neither, so that a new table forces a decision. For each kind: its key, its
 * label, group and detail, its excluded fields, references and secrets are fields of its table; a numbered kind is a table whose key
 * is an automatic number and any other kind is keyed by its table's own key; every foreign key of a moved table is a declared
 * reference (or never moves), pointing where the model points; every encrypted field is a secret or never moves; and the import
 * order writes what an item points at before the item. Argument: the path of DataCatalog.xsd.
 */
public final class PromotionModelTest
{
	private PromotionModelTest()
	{
	}

	/** What the test reads of one table of the XSD. */
	static final class Table
	{
		final Set<String> fields = new LinkedHashSet<String>();
		final List<String> key = new ArrayList<String>();
		final Map<String, String> foreignKeys = new LinkedHashMap<String, String>();
		final Set<String> encrypted = new HashSet<String>();
		final Set<String> autoNumbers = new HashSet<String>();
	}

	public static void main(final String[] pArgs) throws Exception
	{
		check(pArgs.length == 1, "DataCatalog.xsd is the argument");
		final String xsd = new String(Files.readAllBytes(Paths.get(pArgs[0])), StandardCharsets.UTF_8);
		final Map<String, String> blocks = CatalogTableRightsTest.tables(xsd);
		check(blocks.size() >= 40, "the model has its tables: " + blocks.keySet());
		final Map<String, Table> tables = new LinkedHashMap<String, Table>();
		for (final Map.Entry<String, String> e : blocks.entrySet())
		{
			tables.put(e.getKey(), PromotionModelTest.read(e.getValue()));
		}

		// every table decided, once
		final Set<String> moved = new LinkedHashSet<String>();
		final Set<String> codes = new HashSet<String>();
		for (final Kind kind : PromotionModel.kinds())
		{
			check(codes.add(kind.code), "kind code used once: " + kind.code);
			check(moved.add(kind.table), "one kind per table: " + kind.table);
			if (kind.child != null)
			{
				check(moved.add(kind.child.table), "a child table belongs to one kind: " + kind.child.table);
			}
		}
		for (final String table : PromotionModel.never().keySet())
		{
			check(!moved.contains(table), table + " is either moved or never moved, not both");
			check(PromotionModel.never().get(table) != null && PromotionModel.never().get(table).length() > 10, table + " says why it never moves");
		}
		final Set<String> decided = PromotionModel.decidedTables();
		check(decided.equals(tables.keySet()), "every table of DataCatalog.xsd is moved or never moved, and nothing else is listed. Undecided: "
			+ PromotionModelTest.minus(tables.keySet(), decided) + "; not in the model: " + PromotionModelTest.minus(decided, tables.keySet())
			+ ". A new table must be added to PromotionModel (a kind, or never() with its reason).");

		for (final Kind kind : PromotionModel.kinds())
		{
			final Table table = tables.get(kind.table);
			final String where = kind.code + " (" + kind.table + ")";
			PromotionModelTest.fields(table, where, kind.keyFields);
			PromotionModelTest.fields(table, where, Arrays.asList(kind.labelField));
			PromotionModelTest.fields(table, where, kind.groupField == null ? new ArrayList<String>() : Arrays.asList(kind.groupField));
			PromotionModelTest.fields(table, where, kind.detailField == null ? new ArrayList<String>() : Arrays.asList(kind.detailField));
			PromotionModelTest.fields(table, where, new ArrayList<String>(kind.excluded));
			PromotionModelTest.fields(table, where, new ArrayList<String>(kind.secrets));
			if (kind.connectionField != null)
			{
				PromotionModelTest.fields(table, where, Arrays.asList(kind.connectionField));
				check(!table.foreignKeys.containsKey(kind.connectionField), where + ": the connection is a free-text id of ebx-connectors, not a foreign key");
			}
			// the key: a numbered kind is a table keyed by an automatic number, any other is keyed by the table's own key
			if (kind.numbered)
			{
				check(table.key.size() == 1 && table.autoNumbers.contains(table.key.get(0)), where + " is numbered: its key must be an automatic number, it is " + table.key);
				check(!kind.keyFields.contains(table.key.get(0)), where + ": a business key never holds the automatic number");
				for (final String field : kind.keyFields)
				{
					check(!kind.excludes(field), where + ": a key field moves (" + field + ")");
				}
			}
			else
			{
				check(kind.keyFields.equals(table.key), where + ": its business key is the table's key " + table.key + ", not " + kind.keyFields);
				check(table.autoNumbers.isEmpty() || !table.key.containsAll(table.autoNumbers), where + ": a table keyed by a number must be numbered");
			}
			PromotionModelTest.references(table, where, kind.refs, kind.excluded, null, tables);
			for (final String field : table.encrypted)
			{
				check(kind.secrets.contains(field) || kind.excludes(field), where + ": the encrypted field " + field + " must be a secret or never move");
			}
			for (final String secret : kind.secrets)
			{
				check(table.encrypted.contains(secret), where + ": the secret " + secret + " is an encrypted field");
			}
			// what an item points at is written before it
			for (final Ref ref : kind.refs)
			{
				if (ref.target == Target.ITEM)
				{
					check(PromotionModel.order(ref.kind) >= 0 && PromotionModel.order(ref.kind) <= PromotionModel.order(kind.code),
						where + ": " + ref.field + " points at " + ref.kind + ", which the import writes after it");
				}
			}
			if (kind.child != null)
			{
				final Child child = kind.child;
				final Table childTable = tables.get(child.table);
				final String childWhere = where + " / " + child.table;
				PromotionModelTest.fields(childTable, childWhere, child.keyFields);
				PromotionModelTest.fields(childTable, childWhere, new ArrayList<String>(child.excluded));
				check(("/root/" + kind.table).equals(childTable.foreignKeys.get(child.parentField)), childWhere + ": " + child.parentField + " points at its parent");
				check(childTable.key.size() == 1 && childTable.autoNumbers.contains(childTable.key.get(0)), childWhere + ": child rows are keyed by their parent and "
					+ child.keyFields + ", their own key is a number");
				PromotionModelTest.references(childTable, childWhere, child.refs, child.excluded, child.parentField, tables);
				for (final Ref ref : child.refs)
				{
					check(ref.target != Target.ITEM || PromotionModel.order(ref.kind) <= PromotionModel.order(kind.code), childWhere + ": " + ref.field + " written after it");
				}
			}
		}
		// a reference to a numbered kind is rewritten by key: the only way the number of one environment never reaches another
		int numberedRefs = 0;
		for (final Kind kind : PromotionModel.kinds())
		{
			for (final Ref ref : kind.refs)
			{
				if (ref.target == Target.ITEM && PromotionModel.kind(ref.kind).numbered)
				{
					numberedRefs++;
				}
			}
		}
		check(numberedRefs >= 1, "the scorecards' rules are numbers rewritten by key");
		check(PromotionModel.kind(PromotionModel.OUTPUT_PORT).excludes("connectorsMappings"), "Connectors mapping numbers never move");
		check(PromotionModel.kind(PromotionModel.GOVERNANCE_SETTINGS).excludes("publicBaseUrl"), "each environment keeps its own approval page address");
		check(PromotionModel.never().containsKey("Asset") && PromotionModel.never().containsKey("Column") && PromotionModel.never().containsKey("LineageEdge")
			&& PromotionModel.never().containsKey("Favorite") && PromotionModel.never().containsKey("AccessRequest"), "scanned, observed and personal data never move");
		System.out.println("PASS: promotion model (" + PromotionModel.kinds().size() + " kinds moved, " + PromotionModel.never().size()
			+ " tables never moved, every table of the model decided, keys, references, secrets and import order)");
	}

	private static void references(final Table pTable, final String pWhere, final List<Ref> pRefs, final Set<String> pExcluded, final String pParent,
		final Map<String, Table> pTables)
	{
		final Set<String> declared = new HashSet<String>();
		for (final Ref ref : pRefs)
		{
			check(declared.add(ref.field), pWhere + ": " + ref.field + " declared once");
			check(!pExcluded.contains(ref.field), pWhere + ": " + ref.field + " is a reference that moves, not excluded");
			final String target = pTable.foreignKeys.get(ref.field);
			check(target != null, pWhere + ": " + ref.field + " is declared a reference but is not a foreign key of the model");
			final String expected = ref.target == Target.ASSET ? "/root/Asset" : ref.target == Target.COLUMN ? "/root/Column"
				: PromotionModel.kind(ref.kind) == null ? null : "/root/" + PromotionModel.kind(ref.kind).table;
			check(target.equals(expected), pWhere + ": " + ref.field + " points at " + target + ", declared " + expected);
			check(ref.target != Target.ITEM || pTables.containsKey(PromotionModel.kind(ref.kind).table), pWhere + ": " + ref.field + " points at a table of the model");
		}
		for (final Map.Entry<String, String> fk : pTable.foreignKeys.entrySet())
		{
			check(declared.contains(fk.getKey()) || pExcluded.contains(fk.getKey()) || fk.getKey().equals(pParent),
				pWhere + ": the foreign key " + fk.getKey() + " (to " + fk.getValue() + ") must be a declared reference or never move");
		}
	}

	private static void fields(final Table pTable, final String pWhere, final List<String> pFields)
	{
		for (final String field : pFields)
		{
			check(field != null && pTable.fields.contains(field), pWhere + ": " + field + " is a field of the table");
		}
	}

	/** The fields, key, foreign keys, encrypted fields and automatic numbers of one table block of the XSD. */
	static Table read(final String pBlock)
	{
		final Table table = new Table();
		final Matcher key = Pattern.compile("<primaryKeys>([^<]*)</primaryKeys>").matcher(pBlock);
		if (key.find())
		{
			for (final String part : key.group(1).trim().split("\\s+"))
			{
				table.key.add(part.startsWith("/") ? part.substring(1) : part);
			}
		}
		final Matcher element = Pattern.compile("<xs:element name=\"(\\w+)\"([^>]*)>").matcher(pBlock);
		final List<int[]> starts = new ArrayList<int[]>();
		final List<String> names = new ArrayList<String>();
		final List<String> heads = new ArrayList<String>();
		while (element.find())
		{
			starts.add(new int[] { element.start() });
			names.add(element.group(1));
			heads.add(element.group(2));
		}
		// the first element is the table itself
		for (int i = 1; i < names.size(); i++)
		{
			final String body = pBlock.substring(starts.get(i)[0], i + 1 < names.size() ? starts.get(i + 1)[0] : pBlock.length());
			final String name = names.get(i);
			table.fields.add(name);
			final Matcher ref = Pattern.compile("<osd:tableRef>\\s*<tablePath>([^<]+)</tablePath>").matcher(body);
			if (ref.find())
			{
				table.foreignKeys.put(name, ref.group(1).trim());
			}
			if (body.contains("<encryptionClass>"))
			{
				table.encrypted.add(name);
			}
			if (heads.get(i).contains("type=\"id\""))
			{
				table.autoNumbers.add(name);
			}
		}
		return table;
	}

	private static Set<String> minus(final Set<String> pA, final Set<String> pB)
	{
		final Set<String> out = new LinkedHashSet<String>(pA);
		out.removeAll(pB);
		return out;
	}

	private static void check(final boolean pOk, final String pMessage)
	{
		if (!pOk)
		{
			throw new AssertionError(pMessage);
		}
	}
}
