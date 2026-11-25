package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

/**
 * Audit D-07: the in-memory lookups of the OpenLineage import answer exactly what the predicates they replace answered
 * (three spellings tried in order, first row in table order, optional source filter), on random data full of collisions.
 */
public final class OpenLineageIndexTest
{
	private static final class Row
	{
		final String pk;
		final String name;
		final String group;

		Row(final String pPk, final String pName, final String pGroup)
		{
			this.pk = pPk;
			this.name = pName;
			this.group = pGroup;
		}
	}

	/** The old importer loop, written against the list of rows: one first-match request per spelling. */
	private static String reference(final List<Row> pTable, final String pName, final String pGroup)
	{
		for (final String candidate : new String[] { pName, pName.toUpperCase(Locale.ENGLISH), pName.toLowerCase(Locale.ENGLISH) })
		{
			for (final Row r : pTable)
			{
				if (r.name.equals(candidate) && (pGroup == null || pGroup.equals(r.group)))
				{
					return r.pk;
				}
			}
		}
		return null;
	}

	public static void main(final String[] args)
	{
		final String[] names = { "a", "A", "b", "B", "Ab", "aB", "AB", "ab", "orders", "ORDERS", "Orders", "sales.Orders", "SALES.ORDERS", "sales.orders", "İ", "x y" };
		final String[] groups = { "S1", "S2", "S3" };
		final Random random = new Random(20261006L);
		int lookups = 0;
		int hits = 0;
		for (int round = 0; round < 3000; round++)
		{
			final List<Row> table = new ArrayList<Row>();
			final int size = random.nextInt(25);
			for (int i = 0; i < size; i++)
			{
				table.add(new Row(String.valueOf(i + 1), names[random.nextInt(names.length)], groups[random.nextInt(groups.length)]));
			}
			final OpenLineageIndex.Rows rows = new OpenLineageIndex.Rows();
			for (final Row r : table)
			{
				rows.add(r.name, r.group, r.pk);
			}
			for (int k = 0; k < 40; k++)
			{
				final String name = random.nextInt(8) == 0 ? "zz" : names[random.nextInt(names.length)];
				final String group = random.nextBoolean() ? null : groups[random.nextInt(groups.length)];
				final String expected = reference(table, name, group);
				final String actual = OpenLineageIndex.find(rows, name, group, new java.util.function.Predicate<String>()
				{
					@Override
					public boolean test(final String pPk)
					{
						return true;
					}
				});
				lookups++;
				if (expected != null)
				{
					hits++;
				}
				check(expected == null ? actual == null : expected.equals(actual), "round " + round + ": " + name + "/" + group + " expected " + expected + " got " + actual);
			}
		}
		check(lookups > 100000 && hits > 20000, "the random data really exercises hits and misses (" + hits + "/" + lookups + ")");

		// a row deleted since the read is skipped, and the next candidate row wins, exactly as if it had never been listed
		for (int round = 0; round < 2000; round++)
		{
			final List<Row> table = new ArrayList<Row>();
			final int size = 1 + random.nextInt(20);
			for (int i = 0; i < size; i++)
			{
				table.add(new Row(String.valueOf(i + 1), names[random.nextInt(names.length)], groups[random.nextInt(groups.length)]));
			}
			final Set<String> gone = new HashSet<String>();
			final List<Row> alive = new ArrayList<Row>();
			for (final Row r : table)
			{
				if (random.nextInt(3) == 0)
				{
					gone.add(r.pk);
				}
				else
				{
					alive.add(r);
				}
			}
			final OpenLineageIndex.Rows rows = new OpenLineageIndex.Rows();
			for (final Row r : table)
			{
				rows.add(r.name, r.group, r.pk);
			}
			final String name = names[random.nextInt(names.length)];
			final String group = random.nextBoolean() ? null : groups[random.nextInt(groups.length)];
			final String expected = reference(alive, name, group);
			final String actual = OpenLineageIndex.find(rows, name, group, new java.util.function.Predicate<String>()
			{
				@Override
				public boolean test(final String pPk)
				{
					return !gone.contains(pPk);
				}
			});
			check(expected == null ? actual == null : expected.equals(actual), "deleted rows, round " + round + ": expected " + expected + " got " + actual);
			// and the dropped rows do not come back
			final String again = OpenLineageIndex.find(rows, name, group, new java.util.function.Predicate<String>()
			{
				@Override
				public boolean test(final String pPk)
				{
					return true;
				}
			});
			check(expected == null ? again == null || !gone.contains(again) : expected.equals(again), "dropped rows stay dropped, round " + round);
		}

		// creation order: a row added after the read comes after the rows read, and an exact spelling beats an earlier-created other spelling
		final OpenLineageIndex.Rows created = new OpenLineageIndex.Rows();
		created.add("SALES.ORDERS", "S1", "1");
		check("1".equals(OpenLineageIndex.find(created, "sales.orders", "S1", always())), "the upper-case spelling is found for a lower-case name");
		created.add("sales.orders", "S1", "2");
		check("2".equals(OpenLineageIndex.find(created, "sales.orders", "S1", always())), "the name as written is tried first");
		created.add("sales.orders", "S1", "3");
		check("2".equals(OpenLineageIndex.find(created, "sales.orders", "S1", always())), "among equal names the first one stays");
		created.add("sales.orders", "S1", "3");
		check(created.size() == 3, "adding the same row twice keeps one entry");
		check(OpenLineageIndex.find(created, "sales.orders", "S2", always()) == null, "another source does not see it");
		created.clear();
		check(created.size() == 0 && OpenLineageIndex.find(created, "sales.orders", null, always()) == null, "cleared");

		// edges: a missing column matches only an edge without one
		check(OpenLineageIndex.compose("1", null, "3").equals(OpenLineageIndex.compose("1", "", "3")), "no column and an empty column are the same key");
		check(!OpenLineageIndex.compose("1", "2", "3").equals(OpenLineageIndex.compose("1", null, "3")), "a column is not 'no column'");
		check(!OpenLineageIndex.compose("1", "23", "").equals(OpenLineageIndex.compose("12", "3", "")), "parts cannot run into each other");
		final Random r2 = new Random(7L);
		final String[] ids = { "1", "2", "3", null };
		final List<String[]> edges = new ArrayList<String[]>();
		final OpenLineageIndex.Rows edgeRows = new OpenLineageIndex.Rows();
		for (int i = 0; i < 60; i++)
		{
			final String[] e = { ids[r2.nextInt(3)], ids[r2.nextInt(4)], ids[r2.nextInt(4)] };
			edges.add(e);
			edgeRows.add(OpenLineageIndex.compose(e[0], e[1], e[2]), null, String.valueOf(i));
		}
		for (int i = 0; i < 2000; i++)
		{
			final String[] q = { ids[r2.nextInt(3)], ids[r2.nextInt(4)], ids[r2.nextInt(4)] };
			String expected = null;
			for (int j = 0; j < edges.size() && expected == null; j++)
			{
				final String[] e = edges.get(j);
				if (e[0].equals(q[0]) && (q[1] == null ? e[1] == null : q[1].equals(e[1])) && (q[2] == null ? e[2] == null : q[2].equals(e[2])))
				{
					expected = String.valueOf(j);
				}
			}
			final String actual = edgeRows.first(OpenLineageIndex.compose(q[0], q[1], q[2]), null);
			check(expected == null ? actual == null : expected.equals(actual), "edge " + i);
		}
		System.out.println("PASS: OpenLineageIndexTest (" + lookups + " random lookups against the old predicate semantics)");
	}

	private static java.util.function.Predicate<String> always()
	{
		return new java.util.function.Predicate<String>()
		{
			@Override
			public boolean test(final String pPk)
			{
				return true;
			}
		};
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
