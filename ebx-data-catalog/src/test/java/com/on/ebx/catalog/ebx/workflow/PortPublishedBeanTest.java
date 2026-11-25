package com.on.ebx.catalog.ebx.workflow;

import java.util.Date;
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Lot 25: the pure seams of {@code PortPublishedBean} — report JSON to {@code ProductField} rows,
 * the {@code tables} CSV, the cut-off parse and the source-column name guess — exercised without a
 * repository (no {@code Adaptation}/{@code ProcedureContext} fake needed for these).
 */
public final class PortPublishedBeanTest
{
	static final String REPORT = "{\"runId\":\"R1\",\"status\":\"OK\",\"product\":\"COMPANY_360\",\"contractVersion\":\"1\",\"cutoff\":\"2026-09-19T14:30:00\",\"rowCount\":632,"
		+ "\"tables\":[{\"mapping\":210,\"label\":\"Company 360 -> Snowflake\",\"ebxTable\":\"Companies/Companies/root/Companies\",\"table\":\"COMPANY_360\",\"rows\":632,"
		+ "\"columns\":["
		+ "{\"name\":\"ID\",\"kind\":\"INTEGER\",\"type\":\"NUMBER(38,0)\",\"source\":\"./Identification/Id\",\"key\":true},"
		+ "{\"name\":\"NAME\",\"kind\":\"STRING\",\"type\":\"VARCHAR(255)\",\"source\":\"./Identification/Name\",\"key\":false},"
		+ "{\"name\":\"ADDRESSES\",\"kind\":\"JSON\",\"type\":\"VARIANT\",\"source\":\"addresses[]\",\"key\":false},"
		+ "{\"name\":\"_EBX_KEY\",\"kind\":\"STRING\",\"type\":\"VARCHAR(255)\",\"source\":\"\",\"key\":false}"
		+ "]}]}";

	public static void main(final String[] args) throws Exception
	{
		// 2026-09-30: the meaning a publisher reports travels to the contract fields
		final com.fasterxml.jackson.databind.JsonNode withMeaning = new com.fasterxml.jackson.databind.ObjectMapper().readTree(
			"{\"tables\":[{\"table\":\"T\",\"ebxTable\":\"D/D/root/T\",\"columns\":[{\"name\":\"NAME\",\"source\":\"./name\","
			+ "\"meaning\":{\"businessName\":\"Customer name\",\"description\":\"Shown on invoices.\",\"glossaryTerm\":\"CUSTOMER_NAME\"}},"
			+ "{\"name\":\"_RUN_ID\",\"source\":\"\"}]}]}");
		final java.util.List<PortPublishedBean.FieldRow> meaningRows = PortPublishedBean.fieldRows(withMeaning, "1");
		if (!"Customer name".equals(meaningRows.get(0).businessName) || !"Shown on invoices.".equals(meaningRows.get(0).description)
			|| !"CUSTOMER_NAME".equals(meaningRows.get(0).glossaryTerm) || meaningRows.get(1).businessName != null)
		{
			throw new AssertionError("meaning of the report columns not carried to the field rows");
		}

		final JsonNode report = new ObjectMapper().readTree(PortPublishedBeanTest.REPORT);

		// report -> ProductField rows
		final List<PortPublishedBean.FieldRow> fields = PortPublishedBean.fieldRows(report, "1");
		check(fields.size() == 4, "one FieldRow per column of every table, got " + fields.size());
		final PortPublishedBean.FieldRow id = fields.get(0);
		check("COMPANY_360".equals(id.tableName), "table name copied from the report");
		check("ID".equals(id.name) && "INTEGER".equals(id.kind) && "NUMBER(38,0)".equals(id.type), "scalar column fields copied");
		check(id.key, "the primary-key column keeps key=true");
		check("./Identification/Id".equals(id.sourcePath), "source path copied");
		check("Companies/Companies/root/Companies".equals(id.sourceTable), "source table is the mapping's EBX qualified table");
		check("1".equals(id.contractVersion), "contract version stamped on every row");
		check(id.position == 0, "positions start at 0");
		check(fields.get(1).position == 1 && fields.get(2).position == 2 && fields.get(3).position == 3, "positions increase across the whole table, not reset per column");
		check(!fields.get(2).key, "a non-key column stays non-key");
		check(fields.get(3).sourcePath == null, "an empty source path is recorded as null, not an empty string");
		final JsonNode emptyReport = new ObjectMapper().readTree("{\"tables\":[]}");
		check(PortPublishedBean.fieldRows(emptyReport, "1").isEmpty(), "a report with no tables yields no fields");

		// tables CSV
		check("COMPANY_360=632".equals(PortPublishedBean.tablesCsv(report)), "one TABLE=rows pair, from the report's own rows count");
		final JsonNode twoTables = new ObjectMapper()
			.readTree("{\"tables\":[{\"table\":\"A\",\"rows\":10},{\"table\":\"B\",\"rows\":20}]}");
		check("A=10,B=20".equals(PortPublishedBean.tablesCsv(twoTables)), "several tables are comma-separated, in report order");

		// cut-off parsing: never LocalDateTime.toString() (CLAUDE.md §14 — that format drops trailing zero seconds)
		final Date cutoff = PortPublishedBean.parseCutoff("2026-09-19T14:30:00");
		check(cutoff != null, "a well-formed cut-off parses");
		check(PortPublishedBean.parseCutoff("2026-09-19T14:30") == null, "a cut-off missing its seconds (the LocalDateTime.toString bug) is rejected, not silently misread");
		check(PortPublishedBean.parseCutoff(null) == null, "no cut-off parses to null, not an exception");
		check(PortPublishedBean.parseCutoff("not a date") == null, "a malformed cut-off parses to null, not an exception");

		// last path segment (fallback source-column resolution)
		check("Id".equals(PortPublishedBean.lastSegment("./Identification/Id")), "last segment of a nested EBX path");
		check("addresses".equals(PortPublishedBean.lastSegment("addresses[]")), "the trailing [] of a collection is dropped first");
		check(PortPublishedBean.lastSegment("") == null, "an empty source path has no segment");
		check(PortPublishedBean.lastSegment(null) == null, "no source path has no segment");
		check("Id".equals(PortPublishedBean.lastSegment("Id")), "a bare name is its own last segment");

		// full relative path (how the catalog actually names an EBX table's columns, confirmed live 2026-09-19: asset 31)
		check("Identification/Id".equals(PortPublishedBean.fullPath("./Identification/Id")), "leading ./ dropped, rest kept as is");
		check("Identification/Id".equals(PortPublishedBean.fullPath("/Identification/Id")), "leading / (no dot) dropped too");
		check("Id".equals(PortPublishedBean.fullPath("Id")), "a bare name has no prefix to drop");
		check(PortPublishedBean.fullPath("") == null, "an empty source path has no full path");
		check(PortPublishedBean.fullPath(null) == null, "no source path has no full path");
		check(PortPublishedBean.fullPath("./") == null, "a path that is only the ./ prefix has nothing left");

		// column-name candidates: the full path first, the last segment only as a distinct fallback
		check(java.util.Arrays.asList("Identification/Id", "Id").equals(PortPublishedBean.columnNameCandidates("./Identification/Id")),
			"a nested path tries the full relative path, then its last segment");
		check(java.util.Arrays.asList("Id").equals(PortPublishedBean.columnNameCandidates("Id")), "a bare name gives a single candidate, not a duplicate");
		check(java.util.Arrays.asList("addresses").equals(PortPublishedBean.columnNameCandidates("addresses[]")),
			"a collection path: the trailing [] dropped, full path and last segment coincide -> one candidate");
		check(PortPublishedBean.columnNameCandidates("").isEmpty(), "no candidates for an empty source path");
		check(PortPublishedBean.columnNameCandidates(null).isEmpty(), "no candidates for a null source path");

		// cut()
		check("ab…".equals(PortPublishedBean.cut("abcd", 3)), "cut shortens and marks a truncated string");
		check("abcd".equals(PortPublishedBean.cut("abcd", 4)), "cut leaves a string within the limit alone");
		check(PortPublishedBean.cut(null, 3) == null, "cut of null is null");

		// countsCommit (lot 26 §5): only an OK run may overwrite rowsPublished/tables/lastPublishedAt,
		// so a DRY_RUN simulation or an ERROR run cannot clobber the counters of the last real publication.
		check(PortPublishedBean.countsCommit("OK"), "an OK run commits its counters");
		check(!PortPublishedBean.countsCommit("DRY_RUN"), "a DRY_RUN never commits its simulated counters");
		check(!PortPublishedBean.countsCommit("ERROR"), "an ERROR run keeps the previous counters");
		check(!PortPublishedBean.countsCommit(""), "an empty status commits nothing");
		check(!PortPublishedBean.countsCommit(null), "no status commits nothing");

		// audit D-19: an OK run cut at the cap is not a plain success
		final JsonNode cutReport = new ObjectMapper().readTree("{\"status\":\"OK\",\"truncated\":true}");
		final JsonNode fullReport = new ObjectMapper().readTree("{\"status\":\"OK\",\"truncated\":false}");
		check(PortPublishedBean.truncated(cutReport, "published"), "the report says the run was cut");
		check(!PortPublishedBean.truncated(fullReport, "published, cut at 5 row(s) per table"), "the report wins over the wording of the message");
		check(PortPublishedBean.truncated(null, "published, cut at 10000 row(s) per table"), "no report: the publisher's message tells");
		check(!PortPublishedBean.truncated(null, "published") && !PortPublishedBean.truncated(null, null), "a plain success stays one");
		check(!PortPublishedBean.truncated(new ObjectMapper().readTree("{\"status\":\"OK\"}"), "published"), "a report without the flag is not cut");
		final String note = PortPublishedBean.truncationMessage("published, cut at 10000 row(s) per table");
		check(note.startsWith("TRUNCATED: published, cut at 10000 row(s) per table") && note.contains("partial copy") && note.contains("portMaxRecords"), "the message says what to do");
		check(PortPublishedBean.truncationMessage("").contains("cut at the cap"), "an empty message still says it was cut");
		check("TRUNCATED".equals(PortPublishedBean.TRUNCATED) && !PortPublishedBean.countsCommit(PortPublishedBean.TRUNCATED),
			"TRUNCATED is decided from the raw OK status, it is never an input of countsCommit");

		System.out.println("PASS: publication report -> ProductField rows, tables CSV, cut-off parsing, source-column name guess, DRY_RUN counters fix");
	}

	static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
