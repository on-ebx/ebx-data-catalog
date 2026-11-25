package com.on.ebx.catalog.ebx;

import java.util.Date;

/**
 * Lot 25: the pure functions behind {@code OutputPort.freshness}, the NATIVE port code, and whether
 * a port can be published — no repository, no Adaptation fake needed (the seams take plain values).
 */
public final class OutputPortsTest
{
	public static void main(final String[] args) throws Exception
	{
		final Date now = new Date(1_000_000_000_000L);
		final Date recent = new Date(now.getTime() - 5L * 60_000L); // 5 minutes ago
		final Date old = new Date(now.getTime() - 2L * 24 * 60 * 60_000L); // 2 days ago

		// product text passed to the publication workflow: 180 characters at most
		check("".equals(OutputPorts.limit(null)), "null becomes empty");
		check("a b".equals(OutputPorts.limit("  a \n b ")), "whitespace collapsed and trimmed");
		check(OutputPorts.limit("x").equals("x"), "short text kept");
		final StringBuilder longText = new StringBuilder();
		for (int i = 0; i < 300; i++)
		{
			longText.append('x');
		}
		check(OutputPorts.limit(longText.toString()).length() == 180 && OutputPorts.limit(longText.toString()).endsWith("..."), "long text cut to 180 with an ellipsis");

		// freshness
		check("NOT_APPLICABLE".equals(OutputPorts.freshness("NATIVE", null, null, now)), "NATIVE is never applicable, even without a publication");
		check("NOT_APPLICABLE".equals(OutputPorts.freshness("NATIVE", recent, Integer.valueOf(10), now)), "NATIVE stays not applicable even with a lag configured");
		check("NEVER_RUN".equals(OutputPorts.freshness("TABLE", null, Integer.valueOf(60), now)), "no lastPublishedAt at all is never run");
		check("ON_TIME".equals(OutputPorts.freshness("TABLE", recent, null, now)), "no maxLagMinutes configured: freshness is not checked, so on time");
		check("ON_TIME".equals(OutputPorts.freshness("TABLE", recent, Integer.valueOf(60), now)), "within the configured lag");
		check("LATE".equals(OutputPorts.freshness("TABLE", old, Integer.valueOf(60), now)), "older than the configured lag (minutes), by far");
		check("ON_TIME".equals(OutputPorts.freshness("TABLE", old, Integer.valueOf(0), now)), "maxLagMinutes 0 means unchecked, not always late");
		check("ON_TIME".equals(OutputPorts.freshness("API", now, Integer.valueOf(1), now)), "published exactly now is never late");

		// the Adaptation-based overload delegates to the pure one for a null port
		check("NOT_APPLICABLE".equals(OutputPorts.freshness((com.onwbp.adaptation.Adaptation) null, now)), "a missing port reads as not applicable");

		// native port code
		check("COMPANY_360.EBX".equals(OutputPorts.nativeCode("COMPANY_360")), "native port code is <product code>.EBX");

		// publishability
		check("A NATIVE port is EBX itself: there is nothing to publish.".equals(OutputPorts.problem("NATIVE", "210", "SCHEMA")), "a NATIVE port cannot be published");
		check(OutputPorts.problem("TABLE", null, "SCHEMA") != null, "no Connectors mapping configured: not publishable");
		check(OutputPorts.problem("TABLE", "", "SCHEMA") != null, "a blank mapping list is the same as none");
		check(OutputPorts.problem("TABLE", "210", null) != null, "no target schema configured: not publishable");
		check(OutputPorts.problem("TABLE", "210", "SCHEMA") == null, "mapping and schema set: publishable");
		check(OutputPorts.problem((com.onwbp.adaptation.Adaptation) null) != null, "an unknown port is never publishable");

		// audit D-19: the cap of rows per table
		check(OutputPorts.maxRecords(null, null) == 10000, "no setting at all: the historical 10,000");
		check(OutputPorts.maxRecords(null, "") == 10000 && OutputPorts.maxRecords(Integer.valueOf(0), "  ") == 10000, "blank or zero is no setting");
		check(OutputPorts.maxRecords(Integer.valueOf(50000), null) == 50000, "the port's own cap");
		check(OutputPorts.maxRecords(null, "25000") == 25000, "the JVM property when the port has none");
		check(OutputPorts.maxRecords(Integer.valueOf(7), "25000") == 7, "the port wins over the property");
		check(OutputPorts.maxRecords(null, "abc") == 10000 && OutputPorts.maxRecords(null, "-5") == 10000, "a property that is not a positive number is ignored");
		check(OutputPorts.maxRecords(Integer.valueOf(5000000), null) == 200000 && OutputPorts.maxRecords(null, "999999999") == 200000, "never more than the publisher takes");
		check(OutputPorts.maxRecordsProblem(null) == null && OutputPorts.maxRecordsProblem(Integer.valueOf(1)) == null && OutputPorts.maxRecordsProblem(Integer.valueOf(200000)) == null,
			"empty, 1 and 200,000 are accepted");
		check(OutputPorts.maxRecordsProblem(Integer.valueOf(0)) != null && OutputPorts.maxRecordsProblem(Integer.valueOf(-3)) != null
			&& OutputPorts.maxRecordsProblem(Integer.valueOf(200001)) != null, "0, negative and above 200,000 are refused");

		System.out.println("PASS: output port freshness rules, native port code, publishability, cap of rows per table");
	}

	static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
