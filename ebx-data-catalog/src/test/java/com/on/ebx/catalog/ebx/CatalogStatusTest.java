package com.on.ebx.catalog.ebx;

import java.util.Date;

/** Audit D-32: the pure parts of the status answer (the repository reads are not exercised here). */
public final class CatalogStatusTest
{
	public static void main(final String[] pArgs)
	{
		final Date early = new Date(1000000000000L);
		final Date late = new Date(1000000000000L + 86400000L);
		check(CatalogStatus.newest(early, late) == late && CatalogStatus.newest(late, early) == late, "the later of two dates");
		check(CatalogStatus.newest(null, early) == early && CatalogStatus.newest(early, null) == early && CatalogStatus.newest(null, null) == null, "a missing date never wins");
		final String iso = CatalogStatus.iso(new Date(0L));
		check(iso.matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}"), "seconds are always written (never LocalDateTime.toString)");
		check(CatalogStatus.COUNT_CAP == 1000, "the pending counts are bounded");
		final com.fasterxml.jackson.databind.node.ObjectNode version = CatalogStatus.version();
		check(version.has("version") && version.has("commit") && version.has("buildTime")
			&& version.path("version").asText().equals(com.on.ebx.catalog.core.CatalogVersion.current().version()), "the status carries the version of the build");
		// audit D3-02 (1.4.2): the status says in clear when the installed version comes from a modified tree
		check(CatalogStatus.version(com.on.ebx.catalog.core.CatalogVersion.of("1.4.1-dirty", "ffbf98b", "2026-11-12T08:00:00Z")).path("fromModifiedTree").asBoolean(false),
			"a -dirty version is flagged in the status");
		final com.fasterxml.jackson.databind.node.ObjectNode clean = CatalogStatus.version(com.on.ebx.catalog.core.CatalogVersion.of("1.4.1", "ffbf98b", "2026-11-12T08:00:00Z"));
		check(clean.has("fromModifiedTree") && !clean.path("fromModifiedTree").asBoolean(true), "a clean version is flagged false, the field is always there");
		System.out.println("PASS: status answer (newest date, ISO seconds, bounded counts, version)");
	}

	private static void check(final boolean pOk, final String pLabel)
	{
		if (!pOk) throw new AssertionError("FAILED: " + pLabel);
	}
}
