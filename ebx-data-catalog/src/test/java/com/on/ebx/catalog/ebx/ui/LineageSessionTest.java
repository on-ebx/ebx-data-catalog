package com.on.ebx.catalog.ebx.ui;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;

/**
 * Audit D2-01: the attribute view lists only the columns the reader may read, read under the reader's session.
 * Audit D2-18: the neighbors of one (reader, asset, direction) are folded once for the pages of a graph.
 * Argument 1 (optional): the folder of the screens' sources, to check no read passes a null reader.
 */
public final class LineageSessionTest
{
	private LineageSessionTest()
	{
	}

	public static void main(final String[] args) throws IOException
	{
		final List<String> items = Arrays.asList("SRC:HR.EMPLOYEE.ID", "SRC:HR.EMPLOYEE.SALARY", "SRC:HR.EMPLOYEE.NAME");
		final int[] counted = new int[1];
		final boolean[] cut = new boolean[1];
		final List<String> kept = LineageNeighbors.readable(items.iterator(), new LineageNeighbors.Readable<String>()
		{
			@Override
			public boolean ok(final String pItem)
			{
				return !pItem.endsWith("SALARY");
			}
		}, 10, counted, cut);
		LineageSessionTest.check(kept.size() == 2 && !kept.contains("SRC:HR.EMPLOYEE.SALARY"), "a refused column is not listed: " + kept);
		LineageSessionTest.check(counted[0] == 2 && !cut[0], "and not counted: " + counted[0]);

		final int[] counted2 = new int[1];
		final boolean[] cut2 = new boolean[1];
		final Iterator<String> all = items.iterator();
		final List<String> capped = LineageNeighbors.readable(all, new LineageNeighbors.Readable<String>()
		{
			@Override
			public boolean ok(final String pItem)
			{
				return true;
			}
		}, 2, counted2, cut2);
		LineageSessionTest.check(capped.size() == 2 && counted2[0] == 3 && cut2[0], "the cap keeps the first items, counts all and flags the cut");

		final LineageNeighbors.Memo<String> memo = new LineageNeighbors.Memo<String>(2, 1000L);
		final int[] loads = new int[1];
		final LineageNeighbors.Loader<String> loader = new LineageNeighbors.Loader<String>()
		{
			@Override
			public String load()
			{
				loads[0]++;
				return "folded" + loads[0];
			}
		};
		LineageSessionTest.check("folded1".equals(memo.get("u|a|up", 5L, 100L, loader)), "first page loads");
		LineageSessionTest.check("folded1".equals(memo.get("u|a|up", 5L, 200L, loader)) && loads[0] == 1, "the second page of the same graph reads no edge");
		LineageSessionTest.check("folded2".equals(memo.get("v|a|up", 5L, 200L, loader)) && loads[0] == 2, "another reader has its own entry");
		LineageSessionTest.check("folded3".equals(memo.get("u|a|up", 6L, 300L, loader)), "a changed edge table reloads");
		LineageSessionTest.check("folded4".equals(memo.get("u|a|up", 6L, 2000L, loader)), "an old entry reloads");
		memo.get("x", 1L, 2001L, loader);
		memo.get("y", 1L, 2001L, loader);
		final int before = loads[0];
		memo.get("u|a|up", 6L, 2002L, loader);
		LineageSessionTest.check(loads[0] == before + 1, "the memo is bounded (oldest entry evicted)");

		if (args.length > 0)
		{
			final String text = new String(Files.readAllBytes(Paths.get(args[0], "LineageNeighbors.java")), StandardCharsets.UTF_8);
			LineageSessionTest.check(!text.contains("columnsOf(pDataset, pAssetId, null)"), "LineageNeighbors reads the columns under the reader's session");
			LineageSessionTest.check(!text.contains("new AssetPanes.Lookups(pDataset);"), "LineageNeighbors resolves records under the reader's session");
		}
		System.out.println("PASS: LineageSessionTest");
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
