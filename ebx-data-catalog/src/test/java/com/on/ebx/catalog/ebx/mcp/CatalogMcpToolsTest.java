package com.on.ebx.catalog.ebx.mcp;

import java.util.List;

/** Offline: word matching of catalog_search and the tool catalogue. */
public final class CatalogMcpToolsTest
{
	public static void main(final String[] pArgs)
	{
		check(CatalogMcpTools.norm("Chiffre d'Affaires").equals("chiffre d affaires"), "lookup normalisation");
		// words: accents, camelCase, plurals
		check(SearchMatcher.words("firstName").toString().equals("[first, name]"), "camelCase: " + SearchMatcher.words("firstName"));
		check(SearchMatcher.words("CustomerID").toString().equals("[customer, id]"), "acronym: " + SearchMatcher.words("CustomerID"));
		check(SearchMatcher.words("Numéro de TVA").toString().equals("[numero, de, tva]"), "accents");
		check(SearchMatcher.words("Companies customers adresses").toString().equals("[company, customer, adresse]"), "plurals: " + SearchMatcher.words("Companies customers adresses"));
		check(SearchMatcher.words("status address").toString().equals("[status, address]"), "no false plural");
		// compound words, both ways
		check(s("email", "Customer e-mail address") >= 1, "email ~ e-mail");
		check(s("e-mail", "EMAIL") >= 1, "e-mail ~ EMAIL");
		// typos, prefixes, never inside a word
		check(s("adress", "Postal address") >= 0.8, "one typo");
		check(s("custmer", "CUSTOMER_ID") >= 0.8, "typo in a column name");
		check(s("rev", "Net revenue") >= 0.9, "start of a word");
		check(s("venue", "Net revenue") == 0, "never inside a word");
		check(s("tax", "VAT") == 0, "short words are not fuzzy");
		// phrase, all words, partial
		check(s("net revenue", "Net revenue after discounts") == 1.2, "phrase");
		check(s("customer email", "Email of the customer") == 1, "all words, any order");
		check(s("customer email", "EMAIL") == 0, "two words: both needed");
		final double partial = s("customer email address country", "Customer email");
		check(partial > 0.45 && partial < 1, "four words, two matched: partial " + partial);
		check(s("lei", "") == 0, "empty text");
		// naming a glossary label or synonym
		check(SearchMatcher.names(SearchMatcher.words("adress"), SearchMatcher.words("Adresse e-mail")) == 0, "a third of the synonym is not naming it");
		check(SearchMatcher.names(SearchMatcher.words("adress"), SearchMatcher.words("Adresse")) > 0, "typo on a one-word synonym");
		check(SearchMatcher.names(SearchMatcher.words("customer email"), SearchMatcher.words("Email")) == 0.9, "a synonym inside the query");
		check(SearchMatcher.names(SearchMatcher.words("customer e-mail"), SearchMatcher.words("Customer")) == 0.9, "a label inside the query");
		check(SearchMatcher.names(SearchMatcher.words("turnover"), SearchMatcher.words("turnover")) == 1.2, "exact synonym");
		check(SearchMatcher.names(SearchMatcher.words("e mail"), SearchMatcher.words("Email")) >= 0.9, "a label written as two words");
		// stop words, and what a table adds to a column
		check(SearchMatcher.query("first name of the employees").toString().equals("[first, name, employee]"), "stop words: " + SearchMatcher.query("first name of the employees"));
		check(SearchMatcher.query("of the").toString().equals("[of, the]"), "only stop words: kept");
		check(SearchMatcher.added(SearchMatcher.query("customer email"), SearchMatcher.words("EMAIL"), SearchMatcher.words("SALES.CUSTOMER")) == 0.5, "the table adds customer");
		check(SearchMatcher.added(SearchMatcher.query("first name of employees"), SearchMatcher.words("FIRST_NAME"), SearchMatcher.words("SALES.CUSTOMER Customers")) == 0, "a customer table adds nothing to employees");
		check(SearchMatcher.added(SearchMatcher.query("customer e-mail"), SearchMatcher.words("electronicMail E-mail"), SearchMatcher.words("Eudamed/Eudamed/root/actors/Actor")) == 0, "an actor table adds nothing");
		final java.util.List<String> fe = SearchMatcher.query("first name of employees");
		check(SearchMatcher.covered(fe, SearchMatcher.words("FirstName Employees")) > SearchMatcher.covered(fe, SearchMatcher.words("EMP_ID HR.EMPLOYEE")), "coverage ranks FirstName of an employee table first");
		check(SearchMatcher.words("customer e-mail").toString().equals("[customer, email]"), "e-mail is one word: " + SearchMatcher.words("customer e-mail"));
		check(SearchMatcher.words("E_MAIL_ADDRESS").toString().equals("[email, address]"), "E_MAIL: " + SearchMatcher.words("E_MAIL_ADDRESS"));
		check(SearchMatcher.words("a customer").toString().equals("[a, customer]"), "a word after a space stays apart");
		final java.util.List<String> ce = SearchMatcher.query("customer e-mail");
		check(SearchMatcher.covered(ce, SearchMatcher.words("EMAIL SALES.CUSTOMER")) > SearchMatcher.covered(ce, SearchMatcher.words("electronicMail E-mail Eudamed actors Actor")),
			"the EMAIL of a customer table covers more than an actor's e-mail");
		// the catalogue of tools
		check(CatalogMcpTools.CATALOG.size() == 7, "seven tools");
		// ODCS logical types from the publisher's kinds and native types
		check("integer".equals(CatalogMcpTools.logicalType("INTEGER", "NUMBER(38,0)")) && "number".equals(CatalogMcpTools.logicalType(null, "NUMBER(10,2)"))
			&& "string".equals(CatalogMcpTools.logicalType("STRING", "VARCHAR(80)")) && "date".equals(CatalogMcpTools.logicalType("DATETIME", null))
			&& "object".equals(CatalogMcpTools.logicalType("JSON", "VARIANT")) && "boolean".equals(CatalogMcpTools.logicalType("BOOLEAN", null)), "logical types");
		check("active".equals(CatalogMcpTools.contractStatus("ACTIVE")) && "proposed".equals(CatalogMcpTools.contractStatus(null)), "contract status");
		for (final CatalogMcpTools.Tool t : CatalogMcpTools.CATALOG)
		{
			check(t.name.matches("[a-z_]+") && t.description.length() > 50, "tool " + t.name);
			check(CatalogMcpTools.tool(t.name) == t, "lookup " + t.name);
		}
		check(CatalogMcpTools.tool("catalog_delete") == null, "no other tool");
		final java.util.Date now = new java.util.Date(1790000000000L);
		check("ON_TIME".equals(CatalogMcpTools.tableFreshness("DAILY", new java.util.Date(now.getTime() - 20 * 3600000L), now)), "daily, 20 h: on time");
		check(CatalogMcpTools.tableFreshness("DAILY", new java.util.Date(now.getTime() - 15 * 24 * 3600000L), now).startsWith("LATE (last refreshed 15 day(s)"), "daily, 15 days: late");
		check(CatalogMcpTools.tableFreshness("HOURLY", new java.util.Date(now.getTime() - 3 * 3600000L), now).startsWith("LATE (last refreshed 3 hour(s)"), "hourly, 3 h: late");
		check(CatalogMcpTools.tableFreshness("ON_DEMAND", null, now).startsWith("UNKNOWN"), "on demand: unknown");
		check(CatalogMcpTools.tableFreshness("DAILY", null, now).startsWith("UNKNOWN (never"), "never refreshed");
		boundedReads();
		System.out.println("PASS: catalog MCP search matching (camelCase, plurals, compounds, typos, partial) and tool catalogue");
	}

	/** Audit D2-10: the lookups that read a table or every row of a foreign key now select by id, in chunks, and say when they cut. */
	static void boundedReads()
	{
		final java.util.List<String> ids = new java.util.ArrayList<String>();
		for (int i = 0; i < 120; i++) ids.add("src:T" + i);
		final java.util.List<String> filters = CatalogMcpTools.freshnessAlertFilters(ids, java.util.Arrays.asList("port'1"));
		check(filters.size() == 4, "120 assets = 3 chunks of 50 + 1 port predicate: " + filters.size());
		check(filters.get(0).contains("./asset='src:T0'") && !filters.get(0).contains("src:T50") && filters.get(0).endsWith("not(./kind='ACCESS')"), "first chunk is bounded: " + filters.get(0));
		check(filters.get(3).contains("./outputPort='port''1'"), "ids are quoted: " + filters.get(3));
		check(CatalogMcpTools.freshnessAlertFilters(java.util.Collections.<String>emptyList(), java.util.Collections.<String>emptyList()).isEmpty(), "no id, no read");
		final com.fasterxml.jackson.databind.node.ObjectNode out = CatalogMcpTools.MAPPER.createObjectNode();
		CatalogMcpTools.truncated(out, "columns cut.");
		CatalogMcpTools.truncated(out, "alerts cut.");
		check(out.path("truncated").asBoolean() && out.path("truncatedNote").asText().equals("columns cut. alerts cut."), "truncated carries every note: " + out);
		check(CatalogMcpTools.TERM_COLUMN_SCAN <= 2000 && CatalogMcpTools.MAX_LOOKUP <= 200 && CatalogMcpTools.MAX_ALERTS <= 200, "bounds stay small");
	}

	static double s(final String pQuery, final String pText)
	{
		final List<String> q = SearchMatcher.words(pQuery);
		return SearchMatcher.score(q, SearchMatcher.words(pText));
	}

	static void check(final boolean pOk, final String pMessage)
	{
		if (!pOk) throw new AssertionError(pMessage);
	}
}
