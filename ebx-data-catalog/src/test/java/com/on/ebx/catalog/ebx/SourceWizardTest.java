package com.on.ebx.catalog.ebx;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * The rules of the source wizard (2026-12-01) without EBX: what a draft must hold, the platform proposed for a connection
 * type, the identifier proposed from a connection, the flows announced, the host shown on a card.
 */
public final class SourceWizardTest
{
	public static void main(final String[] args)
	{
		final SourceWizard.Reference ref = new SourceWizard.Reference();
		ref.sourceIds.addAll(Arrays.asList("DEMO_H2", "EBX_TEST"));
		ref.connectors.addAll(Arrays.asList("CatalogDemoH2", "SnowDemo"));
		ref.people.add("alice");

		final SourceWizard.Draft ok = new SourceWizard.Draft();
		ok.connector = "SnowDemo";
		ok.id = "SNOW_DEMO";
		ok.label = "Snowflake demo";
		ok.platform = "SNOWFLAKE";
		ok.owner = "alice";
		check(SourceWizard.problems(ok, ref).isEmpty(), "a complete draft passes: " + SourceWizard.problems(ok, ref));

		final SourceWizard.Draft empty = new SourceWizard.Draft();
		final List<SourceWizard.Problem> missing = SourceWizard.problems(empty, ref);
		check(missing.get(0).step == SourceWizard.STEP_CONNECTION && "connector".equals(missing.get(0).field), "no connection: refused on step 1 first");
		check(has(missing, "id", "source.wizard.problem.idRequired") && has(missing, "label", "source.wizard.problem.labelRequired") && has(missing, "platform", "source.wizard.problem.platform"),
			"identifier, name and platform required: " + missing);

		final SourceWizard.Draft lineageOnly = copy(ok);
		lineageOnly.connector = "";
		lineageOnly.noConnection = true;
		check(SourceWizard.problems(lineageOnly, ref).isEmpty(), "a source without connection is allowed when chosen as such");

		final SourceWizard.Draft unknown = copy(ok);
		unknown.connector = "Hidden";
		check(has(SourceWizard.problems(unknown, ref), "connector", "source.wizard.problem.connectorUnknown"), "a connection the user cannot see is refused");

		final SourceWizard.Draft taken = copy(ok);
		taken.id = "DEMO_H2";
		check(has(SourceWizard.problems(taken, ref), "id", "source.wizard.problem.idTaken"), "an existing identifier is refused");
		for (final String bad : new String[] { "snow_demo", "1SNOW", "SNOW DEMO", "SNOW-DEMO", "A2345678901234567890123456789012345678901" })
		{
			final SourceWizard.Draft d = copy(ok);
			d.id = bad;
			check(has(SourceWizard.problems(d, ref), "id", "source.wizard.problem.idInvalid"), "identifier refused: " + bad);
		}

		final SourceWizard.Draft owner = copy(ok);
		owner.owner = "mallory";
		check(has(SourceWizard.problems(owner, ref), "owner", "source.wizard.problem.owner"), "an unknown owner is refused");
		final SourceWizard.Draft env = copy(ok);
		env.environment = "QA";
		check(has(SourceWizard.problems(env, ref), "environment", "source.wizard.problem.environment"), "an unknown environment is refused");
		final SourceWizard.Draft ns = copy(ok);
		ns.lineageNamespace = "acme";
		check(has(SourceWizard.problems(ns, ref), "lineageNamespace", "source.wizard.problem.namespace"), "a namespace without scheme is refused");
		ns.lineageNamespace = "snowflake://acme.eu-west-1/DWH";
		check(SourceWizard.problems(ns, ref).isEmpty(), "a namespace with a scheme passes");
		final SourceWizard.Draft grant = copy(ok);
		grant.grantSql = "GRANT SELECT ON ${asset} TO ${user}";
		final List<SourceWizard.Problem> noRevoke = SourceWizard.problems(grant, ref);
		check(has(noRevoke, "revokeSql", "source.wizard.problem.revokeMissing") && noRevoke.get(0).step == SourceWizard.STEP_SCOPE, "a grant without revoke is refused on step 3");
		grant.revokeSql = "REVOKE SELECT ON ${asset} FROM ${user}";
		check(SourceWizard.problems(grant, ref).isEmpty(), "grant and revoke together pass");
		final SourceWizard.Draft longFilter = copy(ok);
		longFilter.schemaFilter = repeat('S', SourceWizard.SCHEMA_FILTER_MAX + 1);
		check(has(SourceWizard.problems(longFilter, ref), "schemaFilter", "source.wizard.problem.tooLong"), "the model's bounds are checked");

		// platform proposed from the connection type
		check("SNOWFLAKE".equals(SourceWizard.platformFor("snowflake")), "snowflake");
		check("SQLSERVER".equals(SourceWizard.platformFor("azure-sql")) && "SQLSERVER".equals(SourceWizard.platformFor("sql-server")), "SQL Server family");
		check("ORACLE".equals(SourceWizard.platformFor("oracle-database")), "oracle");
		check("BI".equals(SourceWizard.platformFor("powerbi")), "Power BI is BI");
		check("FILES".equals(SourceWizard.platformFor("s3")) && "FILES".equals(SourceWizard.platformFor("sample-file")), "file stores");
		check("SAP".equals(SourceWizard.platformFor("sap-odata")), "SAP family");
		check("OTHER".equals(SourceWizard.platformFor("jdbc")) && "OTHER".equals(SourceWizard.platformFor("")) && "OTHER".equals(SourceWizard.platformFor(null)), "generic or unknown types");
		for (final String type : SourceWizard.PLATFORM_BY_TYPE.keySet()) check(SourceWizard.PLATFORMS.contains(SourceWizard.platformFor(type)), "a platform of the model: " + type);
		check("bi".equals(SourceWizard.scopeFamily("BI")) && "ebx".equals(SourceWizard.scopeFamily("EBX")) && "sql".equals(SourceWizard.scopeFamily("SNOWFLAKE"))
			&& "none".equals(SourceWizard.scopeFamily("FILES")), "scope families");

		// identifier proposed
		check("CATALOG_DEMO_H2".equals(SourceWizard.suggestId("CatalogDemoH2")) && "SNOW_DEMO".equals(SourceWizard.suggestId("SnowDemo")), "camel case split, upper-cased");
		check("DONNEES_CLIENT_ETE".equals(SourceWizard.suggestId("Données client (été)")), "accents and punctuation");
		check("S_2026_DWH".equals(SourceWizard.suggestId("2026 DWH")), "starts with a letter");
		check(SourceWizard.suggestId(repeat('A', 60)).length() == SourceWizard.ID_MAX, "cut at 40");
		final Set<String> takenIds = new TreeSet<String>(Arrays.asList("DEMO_H2", "DEMO_H2_2"));
		check("DEMO_H2_3".equals(SourceWizard.suggestId("demo h2", takenIds)), "made unique");
		for (final String text : new String[] { "CatalogDemoH2", "Données client (été)", "2026 DWH", repeat('A', 60) })
		{
			check(SourceWizard.ID.matcher(SourceWizard.suggestId(text)).matches(), "a proposed id passes the rule: " + text);
		}

		// flows announced
		check(SourceWizard.expectedFlows("snowflake", false).equals(new java.util.LinkedHashSet<String>(Arrays.asList("scan", "profile", "sample", "usage", "lineage"))), "snowflake flows");
		check(SourceWizard.expectedFlows("snowflake", true).containsAll(Arrays.asList("grant", "revoke")), "grant and revoke when statements are given");
		check(SourceWizard.expectedFlows("powerbi", true).equals(new java.util.LinkedHashSet<String>(Arrays.asList("scan", "usage", "lineage", "jobs"))), "Power BI: no access flows");
		check(SourceWizard.expectedFlows("rest", false).isEmpty() && !SourceWizard.scannable("rest") && SourceWizard.scannable("h2"), "a REST connection has no scan");
		check(SourceWizard.canGrant("postgresql") && !SourceWizard.canGrant("kafka"), "access statements only where a statement can run");

		// host on a card: never the user, the path or the query
		check("acme.snowflakecomputing.com".equals(SourceWizard.host("https://acme.snowflakecomputing.com/api?x=1")), "host of a URL");
		check("db.local:5432".equals(SourceWizard.host("postgres://user:secret@db.local:5432/dwh")), "user and password left out");
		check("".equals(SourceWizard.host("jdbc:h2:mem:test")) && "".equals(SourceWizard.host(null)), "nothing for a JDBC URL");

		// 2026-12-02: a source filled from an OpenLineage file needs the namespace of its tables in the file
		final SourceWizard.Draft file = copy(ok);
		file.connector = "";
		file.noConnection = true;
		file.olFile = true;
		check(has(SourceWizard.problems(file, ref), "lineageNamespace", "source.wizard.problem.namespaceFile"), "a file source without namespace is refused on step 3");
		file.lineageNamespace = "snowflake://acme/ANALYTICS";
		check(SourceWizard.problems(file, ref).isEmpty(), "a file source with its namespace passes: " + SourceWizard.problems(file, ref));
		check("SNOWFLAKE".equals(SourceWizard.platformForNamespace("snowflake://acme/ANALYTICS")) && "POSTGRESQL".equals(SourceWizard.platformForNamespace("postgres://db:5432"))
			&& "FILES".equals(SourceWizard.platformForNamespace("s3://bucket")) && "SQLSERVER".equals(SourceWizard.platformForNamespace("mssql://h"))
			&& "OTHER".equals(SourceWizard.platformForNamespace("airflow")) && "OTHER".equals(SourceWizard.platformForNamespace(null)), "platform from a namespace scheme");
		// what the importer reads of an ownership facet: each name, then without its "user:" prefix
		final com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper();
		try
		{
			check(OpenLineageImporter.ownerCandidates(json.readTree("[{\"name\":\"user:alice\",\"type\":\"MAINTAINER\"},{\"name\":\"bob@acme.com\"},\"team:data\",{\"name\":\"\"},{}]"))
				.equals(Arrays.asList("user:alice", "alice", "bob@acme.com", "team:data", "data")), "owner candidates in order");
			check(OpenLineageImporter.ownerCandidates(json.readTree("{}")).isEmpty() && OpenLineageImporter.ownerCandidates(null).isEmpty(), "no owners: nothing");
		}
		catch (final java.io.IOException ex)
		{
			throw new AssertionError(ex);
		}

		System.out.println("SourceWizardTest: OK");
	}

	static boolean has(final List<SourceWizard.Problem> pProblems, final String pField, final String pKey)
	{
		for (final SourceWizard.Problem p : pProblems) if (p.field.equals(pField) && p.key.equals(pKey)) return true;
		return false;
	}

	static SourceWizard.Draft copy(final SourceWizard.Draft pDraft)
	{
		final SourceWizard.Draft d = new SourceWizard.Draft();
		d.connector = pDraft.connector;
		d.noConnection = pDraft.noConnection;
		d.olFile = pDraft.olFile;
		d.id = pDraft.id;
		d.label = pDraft.label;
		d.description = pDraft.description;
		d.platform = pDraft.platform;
		d.environment = pDraft.environment;
		d.owner = pDraft.owner;
		d.schemaFilter = pDraft.schemaFilter;
		d.lineageNamespace = pDraft.lineageNamespace;
		d.grantSql = pDraft.grantSql;
		d.revokeSql = pDraft.revokeSql;
		return d;
	}

	static String repeat(final char pChar, final int pCount)
	{
		final StringBuilder sb = new StringBuilder();
		for (int i = 0; i < pCount; i++) sb.append(pChar);
		return sb.toString();
	}

	static void check(final boolean pCondition, final String pWhat)
	{
		if (!pCondition) throw new AssertionError("SourceWizardTest: " + pWhat);
	}
}
