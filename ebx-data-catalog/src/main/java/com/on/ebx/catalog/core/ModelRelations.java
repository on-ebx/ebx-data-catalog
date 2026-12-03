package com.on.ebx.catalog.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The relations between the tables of one source, for its model diagram. Pure: no EBX type.
 * <p>
 * Two kinds, never mixed up on the screen:
 * <ul>
 * <li>{@link Kind#DECLARED}: the source itself says so, and the scan kept it in the column's {@code referencedTable} (the
 * qualified name of the table pointed to; several: commas) and {@code referencedColumn}: a foreign key of a database, a foreign key
 * of an EBX model, a reference field of Salesforce. A column scanned before those two fields existed is still read the old way: an
 * EBX foreign key from its native type {@code foreignKey -> [dataspace/][dataset]/root/Table}, a Salesforce reference from its
 * native type {@code reference} and a scanned description that ends with {@code → Target[, Target]}.</li>
 * <li>{@link Kind#NAMED}: nothing declares it; a column carries the name of the single-column primary key of exactly one other
 * table ({@code ORDERS.CUSTOMER_ID} and {@code CUSTOMER.CUSTOMER_ID}), or is named after one other table followed by {@code id}
 * ({@code customer_id} and a table {@code customer} whose key is one column). A reading aid, shown as deduced and switchable off,
 * for the sources that declare nothing: a database without constraints, a warehouse, files, topics.</li>
 * </ul>
 */
public final class ModelRelations
{
	private ModelRelations()
	{
	}

	public enum Kind
	{
		DECLARED, NAMED
	}

	/** One column, as the rule needs it. */
	public static final class Col
	{
		public final String name;
		public final String type;
		public final String nativeType;
		public final String description;
		public final boolean key;
		/** What the scan wrote of the relation the source declares: the table(s) pointed to, and the column there; null: nothing. */
		public final String referencedTable;
		public final String referencedColumn;

		public Col(final String pName, final String pType, final String pNativeType, final String pDescription, final boolean pKey)
		{
			this(pName, pType, pNativeType, pDescription, pKey, null, null);
		}

		public Col(final String pName, final String pType, final String pNativeType, final String pDescription, final boolean pKey, final String pReferencedTable,
			final String pReferencedColumn)
		{
			this.name = pName;
			this.type = pType;
			this.nativeType = pNativeType;
			this.description = pDescription;
			this.key = pKey;
			this.referencedTable = pReferencedTable == null || pReferencedTable.trim().isEmpty() ? null : pReferencedTable.trim();
			this.referencedColumn = pReferencedColumn == null || pReferencedColumn.trim().isEmpty() ? null : pReferencedColumn.trim();
		}
	}

	/** One table. {@code columns} null: a table of the source whose columns were not read (only a target by its name). */
	public static final class Table
	{
		public final String key;
		public final String schema;
		public final String physicalName;
		public final String qualifiedName;
		public final List<Col> columns;

		public Table(final String pKey, final String pSchema, final String pPhysicalName, final String pQualifiedName, final List<Col> pColumns)
		{
			this.key = pKey;
			this.schema = pSchema == null ? "" : pSchema;
			this.physicalName = pPhysicalName == null ? "" : pPhysicalName;
			this.qualifiedName = pQualifiedName == null ? "" : pQualifiedName;
			this.columns = pColumns;
		}

		/** The only key column; null when the key has several columns, none, or the columns were not read. */
		Col singleKey()
		{
			Col found = null;
			if (this.columns != null)
			{
				for (final Col c : this.columns)
				{
					if (c.key)
					{
						if (found != null)
						{
							return null;
						}
						found = c;
					}
				}
			}
			return found;
		}
	}

	/** One relation: the column {@code fromColumn} of {@code from} points to the table {@code to} ({@code toColumn}: its key column, when known). */
	public static final class Relation
	{
		public final String from;
		public final String fromColumn;
		public final String to;
		public final String toColumn;
		public final Kind kind;

		Relation(final String pFrom, final String pFromColumn, final String pTo, final String pToColumn, final Kind pKind)
		{
			this.from = pFrom;
			this.fromColumn = pFromColumn;
			this.to = pTo;
			this.toColumn = pToColumn;
			this.kind = pKind;
		}
	}

	/** Names that say nothing of what they point to. */
	private static final Set<String> GENERIC = new HashSet<String>(java.util.Arrays.asList("id", "code", "key", "name", "uuid", "guid", "pk", "ref", "type", "status"));

	/**
	 * The qualified name ({@code dataspace/dataset/root/Table}) an EBX foreign key points to, from the native type the scan wrote and
	 * the qualified name of the table that holds the field; null when the native type is not a foreign key.
	 */
	public static String ebxTarget(final String pNativeType, final String pOwnQualifiedName)
	{
		final String marker = "foreignKey -> ";
		final int at = pNativeType == null ? -1 : pNativeType.indexOf(marker);
		if (at < 0)
		{
			return null;
		}
		String target = pNativeType.substring(at + marker.length());
		// "list<foreignKey -> /root/T>", "foreignKey -> /root/T, computed"
		for (final char end : new char[] { '>', ',' })
		{
			final int cut = target.indexOf(end);
			if (cut >= 0)
			{
				target = target.substring(0, cut);
			}
		}
		target = target.trim();
		final int root = target.indexOf("/root/");
		final int ownRoot = pOwnQualifiedName == null ? -1 : pOwnQualifiedName.indexOf("/root/");
		if (root < 0 || target.length() <= root + 6)
		{
			return null;
		}
		final String path = target.substring(root + 1);
		final String prefix = target.substring(0, root);
		final String own = ownRoot < 0 ? "" : pOwnQualifiedName.substring(0, ownRoot);
		final int ownSlash = own.indexOf('/');
		if (prefix.isEmpty())
		{
			// same dataset
			return own.isEmpty() ? null : own + "/" + path;
		}
		if (prefix.indexOf('/') >= 0)
		{
			// dataspace/dataset
			return prefix + "/" + path;
		}
		// another dataset of the same dataspace
		return ownSlash < 0 ? null : own.substring(0, ownSlash) + "/" + prefix + "/" + path;
	}

	/** The objects a Salesforce reference field points to: the names after the last {@code →} of its scanned description. */
	public static List<String> salesforceTargets(final String pNativeType, final String pDescription)
	{
		final List<String> out = new ArrayList<String>();
		if (pNativeType == null || !pNativeType.toLowerCase(Locale.ENGLISH).startsWith("reference") || pDescription == null)
		{
			return out;
		}
		final int arrow = pDescription.lastIndexOf(" → ");
		if (arrow < 0)
		{
			return out;
		}
		for (final String name : pDescription.substring(arrow + 3).split(","))
		{
			if (name.trim().matches("[A-Za-z][A-Za-z0-9_]{0,79}") && out.size() < 4)
			{
				out.add(name.trim());
			}
		}
		return out;
	}

	/**
	 * The relations that start from the tables whose columns were read. A declared relation may point to any table of
	 * {@code pTables}; a deduced one ({@code pDeduce}) only to a table whose columns were read (its key must be known), and never from
	 * a column that already has a declared relation.
	 */
	public static List<Relation> of(final List<Table> pTables, final boolean pDeduce)
	{
		final List<Relation> out = new ArrayList<Relation>();
		final Map<String, Table> byQualified = new HashMap<String, Table>();
		final Map<String, List<Table>> byPhysical = new HashMap<String, List<Table>>();
		final Map<String, List<Table>> byKeyName = new HashMap<String, List<Table>>();
		final Map<String, List<Table>> byTableName = new HashMap<String, List<Table>>();
		for (final Table t : pTables)
		{
			byQualified.put(t.qualifiedName, t);
			ModelRelations.add(byPhysical, t.physicalName, t);
			final Col key = t.singleKey();
			if (key != null)
			{
				ModelRelations.add(byKeyName, ModelRelations.norm(key.name), t);
				final String name = ModelRelations.norm(ModelRelations.last(t.physicalName));
				ModelRelations.add(byTableName, name, t);
				if (name.length() > 3 && name.endsWith("s"))
				{
					ModelRelations.add(byTableName, name.substring(0, name.length() - 1), t);
				}
			}
		}
		for (final Table t : pTables)
		{
			if (t.columns == null)
			{
				continue;
			}
			final Col ownKey = t.singleKey();
			for (final Col c : t.columns)
			{
				boolean declared = false;
				if (c.referencedTable != null)
				{
					// what the scan wrote: the source's own declaration. A target the catalog does not hold draws nothing.
					final String[] targets = c.referencedTable.split(",");
					for (final String name : targets)
					{
						final Table target = byQualified.get(name.trim());
						if (target != null)
						{
							final Col key = target.singleKey();
							final String column = targets.length == 1 && c.referencedColumn != null ? c.referencedColumn : key == null ? null : key.name;
							out.add(new Relation(t.key, c.name, target.key, column, Kind.DECLARED));
						}
					}
					// declared, even when its target is not in the catalog: no relation is deduced on top of a declaration
					continue;
				}
				final String ebx = ModelRelations.ebxTarget(c.nativeType, t.qualifiedName);
				if (ebx != null)
				{
					final Table target = byQualified.get(ebx);
					if (target != null)
					{
						out.add(ModelRelations.relation(t, c, target, Kind.DECLARED));
						declared = true;
					}
				}
				for (final String name : ModelRelations.salesforceTargets(c.nativeType, c.description))
				{
					final List<Table> targets = byPhysical.get(name);
					if (targets != null && targets.size() == 1)
					{
						out.add(ModelRelations.relation(t, c, targets.get(0), Kind.DECLARED));
						declared = true;
					}
				}
				if (declared || !pDeduce || c == ownKey)
				{
					continue;
				}
				final String name = ModelRelations.norm(c.name);
				Table target = GENERIC.contains(name) ? null : ModelRelations.only(byKeyName.get(name), t, c);
				if (target == null && name.length() > 5 && name.endsWith("id"))
				{
					target = ModelRelations.only(byTableName.get(name.substring(0, name.length() - 2)), t, c);
				}
				if (target != null)
				{
					out.add(ModelRelations.relation(t, c, target, Kind.NAMED));
				}
			}
		}
		return out;
	}

	private static Relation relation(final Table pFrom, final Col pColumn, final Table pTo, final Kind pKind)
	{
		final Col key = pTo.singleKey();
		return new Relation(pFrom.key, pColumn.name, pTo.key, key == null ? null : key.name, pKind);
	}

	/** The one table of {@code pCandidates} the column can point to: not its own, a key of a compatible type; the same schema wins; two left: none. */
	private static Table only(final List<Table> pCandidates, final Table pFrom, final Col pColumn)
	{
		if (pCandidates == null)
		{
			return null;
		}
		Table sameSchema = null;
		Table any = null;
		int same = 0;
		int all = 0;
		for (final Table t : pCandidates)
		{
			final Col key = t.singleKey();
			if (t == pFrom || key == null || key.type != null && pColumn.type != null && !key.type.equals(pColumn.type))
			{
				continue;
			}
			all++;
			any = t;
			if (t.schema.equals(pFrom.schema))
			{
				same++;
				sameSchema = t;
			}
		}
		return same == 1 ? sameSchema : same == 0 && all == 1 ? any : null;
	}

	private static void add(final Map<String, List<Table>> pMap, final String pKey, final Table pTable)
	{
		if (pKey == null || pKey.isEmpty())
		{
			return;
		}
		List<Table> list = pMap.get(pKey);
		if (list == null)
		{
			list = new ArrayList<Table>();
			pMap.put(pKey, list);
		}
		if (!list.contains(pTable))
		{
			list.add(pTable);
		}
	}

	/** Letters and digits of a name, lower case: {@code Customer_ID} and {@code customerId} are one name. */
	static String norm(final String pName)
	{
		final StringBuilder out = new StringBuilder();
		if (pName != null)
		{
			for (int i = 0; i < pName.length(); i++)
			{
				final char c = pName.charAt(i);
				if (Character.isLetterOrDigit(c))
				{
					out.append(Character.toLowerCase(c));
				}
			}
		}
		return out.toString();
	}

	/** {@code /root/Customer} gives {@code Customer}. */
	static String last(final String pName)
	{
		final int slash = pName.lastIndexOf('/');
		return slash < 0 ? pName : pName.substring(slash + 1);
	}

	/**
	 * The group a table belongs to on the diagram: its schema as the scan wrote it; for a table of an EBX repository whose schema is
	 * empty, {@code dataspace/dataset} taken from its qualified name; else the empty text.
	 */
	public static String group(final String pSchema, final String pQualifiedName)
	{
		if (pSchema != null && !pSchema.trim().isEmpty())
		{
			return pSchema.trim();
		}
		final int root = pQualifiedName == null ? -1 : pQualifiedName.indexOf("/root/");
		return root > 0 ? pQualifiedName.substring(0, root) : "";
	}
}
