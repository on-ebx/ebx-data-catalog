package com.on.ebx.catalog.ebx.ui;

import java.util.ArrayList;
import java.util.List;

/**
 * Lot 25: the marketplace's output-port JSON for the request-access modal's port {@code <select>} —
 * the pure seam {@link MarketplaceUserService#portsJsonFromPairs}, no Adaptation fake needed.
 */
public final class MarketplacePortsTest
{
	public static void main(final String[] args) throws Exception
	{
		check("[]".equals(MarketplaceUserService.portsJsonFromPairs(new ArrayList<String[]>())), "no ports: an empty JSON array");
		final List<String[]> one = new ArrayList<String[]>();
		one.add(new String[] { "COMPANY_360.EBX", "NATIVE" });
		check("[{\"code\":\"COMPANY_360.EBX\",\"kind\":\"NATIVE\"}]".equals(MarketplaceUserService.portsJsonFromPairs(one)), "one port renders as one object");
		final List<String[]> two = new ArrayList<String[]>();
		two.add(new String[] { "COMPANY_360.EBX", "NATIVE" });
		two.add(new String[] { "COMPANY_360.SNOWFLAKE", "TABLE" });
		check("[{\"code\":\"COMPANY_360.EBX\",\"kind\":\"NATIVE\"},{\"code\":\"COMPANY_360.SNOWFLAKE\",\"kind\":\"TABLE\"}]".equals(MarketplaceUserService.portsJsonFromPairs(two)),
			"several ports are comma-separated, in list order");

		// jsonEscape: a code or kind holding a quote or backslash must not break out of the JSON string
		check("a\\\"b".equals(MarketplaceUserService.jsonEscape("a\"b")), "a double quote is escaped");
		check("a\\\\b".equals(MarketplaceUserService.jsonEscape("a\\b")), "a backslash is escaped");
		check("".equals(MarketplaceUserService.jsonEscape(null)), "null escapes to an empty string, not \"null\"");
		final List<String[]> hostile = new ArrayList<String[]>();
		hostile.add(new String[] { "\"><script>", "TABLE" });
		final String json = MarketplaceUserService.portsJsonFromPairs(hostile);
		check(json.equals("[{\"code\":\"\\\"><script>\",\"kind\":\"TABLE\"}]"), "a hostile code is escaped inside the JSON string, not left to break the attribute");

		System.out.println("PASS: output-port JSON for the request-access modal, quoting included");
	}

	static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
