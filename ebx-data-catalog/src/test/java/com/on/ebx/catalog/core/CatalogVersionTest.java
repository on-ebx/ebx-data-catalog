package com.on.ebx.catalog.core;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

/** Audit D-16: the version reader (stamp present, absent, blank, unreadable). */
public final class CatalogVersionTest
{
	public static void main(final String[] pArgs) throws Exception
	{
		final CatalogVersion stamped = CatalogVersion.parse(stream("version=1.2.3-4-gabc1234\ncommit=abc1234def\nbuildTime=2026-10-06T08:00:00Z\n"));
		check("1.2.3-4-gabc1234".equals(stamped.version()), "version read from the stamp");
		check("abc1234def".equals(stamped.commit()), "commit read from the stamp");
		check("2026-10-06T08:00:00Z".equals(stamped.buildTime()), "build time read from the stamp");
		final CatalogVersion absent = CatalogVersion.parse(null);
		check(CatalogVersion.UNKNOWN.equals(absent.version()) && CatalogVersion.UNKNOWN.equals(absent.commit())
			&& CatalogVersion.UNKNOWN.equals(absent.buildTime()), "no stamp: every field is unknown, no error");
		final CatalogVersion partial = CatalogVersion.parse(stream("version=  \ncommit=abc\n"));
		check(CatalogVersion.UNKNOWN.equals(partial.version()) && "abc".equals(partial.commit()) && CatalogVersion.UNKNOWN.equals(partial.buildTime()),
			"a blank or missing value is unknown, the others are kept");
		final CatalogVersion broken = CatalogVersion.parse(stream("version=\\uZZ\n"));
		check(CatalogVersion.UNKNOWN.equals(broken.version()), "a malformed file is unknown, no exception");
		final CatalogVersion current = CatalogVersion.current();
		check(current.version() != null && !current.version().isEmpty() && current == CatalogVersion.current(), "current() never null, read once");
		check(CatalogVersion.modifiedTree("1.4.1-dirty") && CatalogVersion.modifiedTree("1.4.1-3-gabc1234-dirty") && !CatalogVersion.modifiedTree("1.4.1")
			&& !CatalogVersion.modifiedTree(null) && !CatalogVersion.modifiedTree("unknown"), "-dirty marks a modified tree");
		check(CatalogVersion.parse(stream("version=1.4.1-dirty\n")).fromModifiedTree() && !stamped.fromModifiedTree(), "the stamp read from a file keeps the mark");
		System.out.println("PASS: catalog version reader (stamp, absent, blank, malformed; this build: " + current.version() + ")");
	}

	private static ByteArrayInputStream stream(final String pText)
	{
		return new ByteArrayInputStream(pText.getBytes(StandardCharsets.ISO_8859_1));
	}

	private static void check(final boolean pOk, final String pLabel)
	{
		if (!pOk) throw new AssertionError("FAILED: " + pLabel);
	}
}
