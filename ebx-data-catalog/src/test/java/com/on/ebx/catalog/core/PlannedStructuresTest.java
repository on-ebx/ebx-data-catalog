package com.on.ebx.catalog.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.on.ebx.catalog.core.PlannedStructures.Change;
import com.on.ebx.catalog.core.PlannedStructures.Dialect;
import com.on.ebx.catalog.core.PlannedStructures.Item;

/** 2026-12-03: planned structures, lot 2 — names, types, DDL per dialect, dbt schema and ODCS contract of a planned change. */
public final class PlannedStructuresTest
{
	public static void main(final String[] pArgs)
	{
		// names: folded like the platform folds an unquoted name, so that the scan finds the table again
		eq("CUSTOMER_SCORE", PlannedStructures.folded(Dialect.SNOWFLAKE, "customer_score"), "Snowflake folds to upper case");
		eq("customer_score", PlannedStructures.folded(Dialect.POSTGRESQL, "Customer_Score"), "PostgreSQL folds to lower case");
		eq("customer_score", PlannedStructures.folded(Dialect.DATABRICKS, "CUSTOMER_SCORE"), "Databricks folds to lower case");
		eq("Net amount", PlannedStructures.folded(Dialect.SNOWFLAKE, "Net amount"), "a name with a space is kept as typed");
		eq("SALES.CUSTOMER_SCORE", PlannedStructures.expectedName(Dialect.SNOWFLAKE, "sales", "customer_score"), "the name the scan will write");
		eq("ANALYTICS.SALES.T", PlannedStructures.expectedName(Dialect.SNOWFLAKE, "analytics.sales", "t"), "DB.SCHEMA keeps three parts");
		eq("\"SALES\".\"T\"", PlannedStructures.qualified(Dialect.SNOWFLAKE, "sales", "t"), "quoted qualified name");
		eq("`main`.`sales`.`t`", PlannedStructures.qualified(Dialect.DATABRICKS, "main.sales", "t"), "Databricks quotes with backticks");
		eq("\"we\"\"ird\"", PlannedStructures.quote(Dialect.POSTGRESQL, "we\"ird"), "a quote inside a name is doubled");
		eq("`a``b`", PlannedStructures.quote(Dialect.DATABRICKS, "a`b"), "a backtick inside a name is doubled");
		ok(PlannedStructures.dialect("SNOWFLAKE") == Dialect.SNOWFLAKE && PlannedStructures.dialect("h2") == Dialect.H2 && PlannedStructures.dialect("ORACLE") == null
			&& PlannedStructures.dialect(null) == null, "dialects the catalog writes, and the others");

		// types
		eq("VARCHAR(80)", PlannedStructures.type(Dialect.SNOWFLAKE, col("A", "STRING", 80)), "text with a length");
		eq("TEXT", PlannedStructures.type(Dialect.POSTGRESQL, col("A", "STRING", null)), "PostgreSQL text without a length");
		eq("STRING", PlannedStructures.type(Dialect.DATABRICKS, col("A", "STRING", 80)), "Databricks text");
		eq("NUMBER(18,2)", PlannedStructures.type(Dialect.SNOWFLAKE, col("A", "DECIMAL", null)), "decimal without precision: 18,2");
		final Item dec = col("A", "DECIMAL", null);
		dec.precision = Integer.valueOf(12);
		dec.scale = Integer.valueOf(4);
		eq("NUMERIC(12,4)", PlannedStructures.type(Dialect.POSTGRESQL, dec), "decimal precision and scale");
		eq("TIMESTAMP_NTZ", PlannedStructures.type(Dialect.SNOWFLAKE, col("A", "TIMESTAMP", null)), "Snowflake timestamp");
		eq("JSONB", PlannedStructures.type(Dialect.POSTGRESQL, col("A", "JSON", null)), "PostgreSQL JSON");
		eq("BYTEA", PlannedStructures.type(Dialect.POSTGRESQL, col("A", "BINARY", null)), "PostgreSQL binary");
		final Item nat = col("A", "STRING", null);
		nat.nativeType = "geography";
		eq("GEOGRAPHY", PlannedStructures.type(Dialect.SNOWFLAKE, nat), "a native type wins");
		ok(PlannedStructures.validNativeType("NUMBER(38, 0)") && PlannedStructures.validNativeType("VARCHAR(10)") && PlannedStructures.validNativeType("TIMESTAMP WITH TIME ZONE")
			&& !PlannedStructures.validNativeType("INT); DROP TABLE x; --") && !PlannedStructures.validNativeType("INT\nDROP") && !PlannedStructures.validNativeType(""), "a native type is a type name, nothing more");
		final Item bad = col("A", "STRING", null);
		bad.nativeType = "INT; DROP TABLE x";
		eq("VARCHAR", PlannedStructures.type(Dialect.H2, bad), "an invalid native type is not written");

		// a change with a new table, a reference to it, a column on an existing table, a type change
		final Change change = change("SNOWFLAKE");
		final List<Item> items = new ArrayList<Item>();
		final Item score = table("sales", "customer_score");
		score.description = "One score per customer, recomputed\nevery night";
		score.owner = "finance-bi";
		items.add(score);
		final Item id = col("score_id", "INTEGER", null);
		at(id, "sales", "customer_score", 1);
		id.primaryKey = true;
		id.nullable = false;
		items.add(id);
		final Item cust = col("customer_id", "INTEGER", null);
		at(cust, "sales", "customer_score", 2);
		cust.referencedTable = "sales.customer";
		cust.referencedColumn = "id";
		items.add(cust);
		final Item value = col("score", "DECIMAL", null);
		at(value, "sales", "customer_score", 3);
		value.description = "Bob's score";
		value.glossaryTerm = "CUSTOMER_SCORE";
		value.sensitivity = "CONFIDENTIAL";
		items.add(value);
		final Item added = col("segment", "STRING", Integer.valueOf(20));
		at(added, "sales", "customer", null);
		added.nullable = false;
		items.add(added);
		final Item retype = col("amount", "DECIMAL", null);
		retype.operation = "CHANGE_TYPE";
		at(retype, "sales", "orders", null);
		items.add(retype);
		ok(PlannedStructures.problems(Dialect.SNOWFLAKE, items).isEmpty(), "a well-formed change has no problem: " + PlannedStructures.problems(Dialect.SNOWFLAKE, items));

		final String sf = String.join("\n", PlannedStructures.ddl(change, items));
		ok(sf.contains("CREATE TABLE \"SALES\".\"CUSTOMER_SCORE\" ("), "Snowflake CREATE TABLE with folded names:\n" + sf);
		ok(sf.contains("\"SCORE_ID\" INTEGER NOT NULL"), "key column NOT NULL");
		ok(sf.contains("CONSTRAINT \"CUSTOMER_SCORE_PK\" PRIMARY KEY (\"SCORE_ID\")"), "primary key constraint");
		ok(sf.contains("\"SCORE\" NUMBER(18,2) COMMENT 'Bob''s score · term: CUSTOMER_SCORE · classification: confidential'"), "inline comment, quote doubled, meaning written");
		ok(sf.contains(") COMMENT = 'One score per customer, recomputed every night';"), "table comment on one line");
		ok(sf.contains("ALTER TABLE \"SALES\".\"CUSTOMER\" ADD COLUMN \"SEGMENT\" VARCHAR(20) NOT NULL;"), "ALTER TABLE on an existing table");
		ok(sf.contains("-- SEGMENT is NOT NULL: on a table that already has rows"), "NOT NULL on an existing table is flagged");
		ok(sf.contains("ALTER TABLE \"SALES\".\"ORDERS\" ALTER COLUMN \"AMOUNT\" SET DATA TYPE NUMBER(18,2);"), "Snowflake type change");
		ok(sf.contains("ALTER TABLE \"SALES\".\"CUSTOMER_SCORE\" ADD CONSTRAINT \"CUSTOMER_SCORE_CUSTOMER_ID_FK\" FOREIGN KEY (\"CUSTOMER_ID\") REFERENCES \"SALES\".\"CUSTOMER\" (\"ID\");"),
			"references after the tables");
		ok(sf.indexOf("CREATE TABLE") < sf.indexOf("FOREIGN KEY"), "tables first, references after");
		ok(sf.contains("records primary and foreign keys without enforcing them"), "Snowflake keys are said not to be enforced");
		ok(sf.contains("does not run it"), "the script says the catalog does not run it");
		for (final String line : sf.split("\n"))
		{
			ok(!line.contains("recomputed\nevery"), "no line break inside a literal");
		}

		final String pg = String.join("\n", PlannedStructures.ddl(change("POSTGRESQL"), items));
		ok(pg.contains("CREATE TABLE \"sales\".\"customer_score\" (") && pg.contains("\"score\" NUMERIC(18,2)") && !pg.contains("COMMENT '"), "PostgreSQL: lower case, no inline comment:\n" + pg);
		ok(pg.contains("COMMENT ON TABLE \"sales\".\"customer_score\" IS 'One score per customer, recomputed every night';"), "PostgreSQL table comment");
		ok(pg.contains("COMMENT ON COLUMN \"sales\".\"customer_score\".\"score\" IS 'Bob''s score"), "PostgreSQL column comment");
		ok(pg.contains("ALTER TABLE \"sales\".\"orders\" ALTER COLUMN \"amount\" TYPE NUMERIC(18,2);"), "PostgreSQL type change");
		final String dbx = String.join("\n", PlannedStructures.ddl(change("DATABRICKS"), items));
		ok(dbx.contains("CREATE TABLE `sales`.`customer_score` (") && dbx.contains("`score_id` INT NOT NULL") && dbx.contains(") COMMENT 'One score"), "Databricks:\n" + dbx);
		ok(dbx.contains("type widening"), "Databricks type change caveat");
		final String h2 = String.join("\n", PlannedStructures.ddl(change("H2"), items));
		ok(h2.contains("CREATE TABLE \"SALES\".\"CUSTOMER_SCORE\" (") && h2.contains("COMMENT ON COLUMN"), "H2 like PostgreSQL comments, upper case names");

		// kept as typed
		final List<Item> odd = new ArrayList<Item>();
		odd.add(table("sales", "Customer Score"));
		final Item oddCol = col("Net amount", "DECIMAL", null);
		at(oddCol, "sales", "Customer Score", 1);
		odd.add(oddCol);
		final String oddSql = String.join("\n", PlannedStructures.ddl(change("SNOWFLAKE"), odd));
		ok(oddSql.contains("\"SALES\".\"Customer Score\"") && oddSql.contains("\"Net amount\" NUMBER") && oddSql.contains("-- Kept as typed (quoted, case kept; the scan will report them so): Customer Score, Net amount."),
			"names that are not plain are kept and said:\n" + oddSql);

		// problems: nothing written
		final List<Item> broken = new ArrayList<Item>();
		broken.add(table("sales", "empty"));
		final Item noType = col("x", null, null);
		at(noType, "sales", "t", null);
		broken.add(noType);
		final Item twice = col("x", "STRING", null);
		at(twice, "sales", "t", null);
		broken.add(twice);
		final Item noTarget = col("y", null, null);
		noTarget.operation = "ADD_REFERENCE";
		at(noTarget, "sales", "t", null);
		broken.add(noTarget);
		final Item ctl = col("a\nDROP TABLE x", "STRING", null);
		at(ctl, "sales", "t", null);
		broken.add(ctl);
		final List<String> problems = PlannedStructures.problems(Dialect.SNOWFLAKE, broken);
		ok(problems.contains("New table sales.empty: a new table needs at least one New column row."), "a new table without columns: " + problems);
		ok(problems.contains("New column sales.t.x: no type (choose one, or type a native type)."), "a column without type");
		ok(problems.contains("New column sales.t.x: the same column is planned twice."), "the same column twice");
		ok(problems.contains("New reference sales.t.y: a new reference needs the table it points to."), "a reference without target");
		ok(problems.contains("New column sales.t.a DROP TABLE x: a name holds a line break or a control character."), "a control character in a name");
		final String brokenSql = String.join("\n", PlannedStructures.ddl(change("SNOWFLAKE"), broken));
		ok(brokenSql.contains("-- NOT WRITTEN, to fix first:") && !brokenSql.contains("CREATE TABLE") && !brokenSql.contains("\nDROP"), "nothing written for a change with problems");
		ok(PlannedStructures.problems(null, items).get(0).startsWith("The source's platform is not one"), "a platform the catalog does not write");
		ok(PlannedStructures.problems(Dialect.H2, new ArrayList<Item>()).contains("The change has no table or column."), "an empty change");

		eq("customer_score_customer_id_fk", PlannedStructures.constraint("customer_score", "customer_id", "fk"), "constraint name");
		final char[] longName = new char[80];
		Arrays.fill(longName, 'a');
		ok(PlannedStructures.constraint(new String(longName), "b", "fk").length() == 63 && PlannedStructures.constraint(new String(longName), "b", "fk").endsWith("_fk"), "constraint name at most 63 characters");

		// dbt
		final String dbt = PlannedStructures.dbtSchema(change, items);
		ok(dbt.contains("version: 2") && dbt.contains("  - name: CUSTOMER_SCORE") && dbt.contains("      - name: SCORE_ID"), "dbt models and columns:\n" + dbt);
		ok(dbt.contains("          - not_null\n          - unique"), "a single key column is not null and unique");
		ok(dbt.contains("relationships:\n              to: \"ref('CUSTOMER')\"\n              field: ID"), "a reference with its column becomes a relationships test");
		ok(dbt.contains("classification: confidential") && dbt.contains("glossary_term: CUSTOMER_SCORE") && dbt.contains("owner: finance-bi"), "meaning in meta");
		ok(dbt.contains("description: \"Bob's score\"") || dbt.contains("description: Bob's score"), "a description with an apostrophe");
		ok(dbt.contains("#   New column sales.customer.segment") && dbt.contains("#   Change of type sales.orders.amount"), "changes to existing tables listed");
		eq("\"yes\"", PlannedStructures.yamlText("yes"), "a YAML boolean word is quoted");
		eq("\"a: b\"", PlannedStructures.yamlText("a: b"), "a colon is quoted");
		final List<Item> refToNew = new ArrayList<Item>();
		refToNew.add(table("s", "parent"));
		final Item pk = col("pid", "INTEGER", null);
		at(pk, "s", "parent", 1);
		pk.primaryKey = true;
		refToNew.add(pk);
		refToNew.add(table("s", "child"));
		final Item cid = col("cid", "INTEGER", null);
		at(cid, "s", "child", 1);
		refToNew.add(cid);
		final Item fk = col("parent_id", "INTEGER", null);
		at(fk, "s", "child", 2);
		fk.referencedTable = "s.parent";
		refToNew.add(fk);
		final Item unknown = col("other_id", "INTEGER", null);
		at(unknown, "s", "child", 3);
		unknown.referencedTable = "s.elsewhere";
		refToNew.add(unknown);
		final String dbt2 = PlannedStructures.dbtSchema(change("POSTGRESQL"), refToNew);
		ok(dbt2.contains("to: \"ref('parent')\"\n              field: pid"), "the key of a table planned in the same change:\n" + dbt2);
		ok(dbt2.contains("# relationships test left out: the column of s.elsewhere it points to is not known"), "an unknown target column is not guessed");

		// ODCS
		final ObjectNode odcs = PlannedStructures.contract(change, items);
		eq("v3.0.2", odcs.path("apiVersion").asText(), "ODCS version");
		eq("draft", odcs.path("status").asText(), "a draft change is a draft contract");
		eq("snowflake", odcs.path("servers").path(0).path("type").asText(), "server type");
		eq("SALES.CUSTOMER_SCORE", odcs.path("schema").path(0).path("physicalName").asText(), "physical name as the scan will write it");
		eq(1, odcs.path("schema").size(), "only new tables in the contract");
		eq("number", odcs.path("schema").path(0).path("properties").path(2).path("logicalType").asText(), "logical type");
		ok(odcs.path("schema").path(0).path("properties").path(0).path("primaryKey").asBoolean() && odcs.path("schema").path(0).path("properties").path(0).path("required").asBoolean(), "key required");
		eq("confidential", odcs.path("schema").path(0).path("properties").path(2).path("classification").asText(), "classification");
		change.status = "APPROVED";
		eq("proposed", PlannedStructures.contract(change, items).path("status").asText(), "an approved change is a proposed contract");
		// 2026-12-03: "+ New table" / "+ New column" on the change form start from these values
		eq("./change='7' and ./operation='ADD_TABLE'", PlannedStructures.rowPrefill("7", true, null), "a new table: the change and the operation");
		eq("./change='7' and ./operation='ADD_COLUMN'", PlannedStructures.rowPrefill("7", false, new java.util.ArrayList<Item>()), "a new column of an empty change");
		final java.util.List<Item> one = new java.util.ArrayList<Item>();
		one.add(PlannedStructuresTest.table("SALES", "CUSTOMER_SCORE"));
		final Item c1 = PlannedStructuresTest.col("SCORE", "DECIMAL", null);
		PlannedStructuresTest.at(c1, "SALES", "CUSTOMER_SCORE", Integer.valueOf(1));
		one.add(c1);
		eq("./change='7' and ./operation='ADD_COLUMN' and ./schemaName='SALES' and ./tableName='CUSTOMER_SCORE'", PlannedStructures.rowPrefill("7", false, one),
			"a new column of a change with one new table takes that table");
		final Item other = PlannedStructuresTest.col("REGION", "VARCHAR", Integer.valueOf(20));
		PlannedStructuresTest.at(other, "SALES", "ORDERS", Integer.valueOf(1));
		one.add(other);
		eq("./change='7' and ./operation='ADD_COLUMN' and ./schemaName='SALES' and ./tableName='CUSTOMER_SCORE'", PlannedStructures.rowPrefill("7", false, one),
			"the one NEW table wins over a column added to an existing table");
		one.add(PlannedStructuresTest.table("SALES", "STORE_SCORE"));
		eq("./change='7' and ./operation='ADD_COLUMN'", PlannedStructures.rowPrefill("7", false, one), "two new tables: the person chooses");
		final java.util.List<Item> alter = new java.util.ArrayList<Item>();
		final Item a = PlannedStructuresTest.col("REGION", "VARCHAR", Integer.valueOf(20));
		PlannedStructuresTest.at(a, null, "O'Brien", Integer.valueOf(1));
		alter.add(a);
		eq("./change='7' and ./operation='ADD_COLUMN' and ./tableName='O''Brien'", PlannedStructures.rowPrefill("7", false, alter),
			"no new table, every row on one table: that table, no schema, apostrophe doubled");
		System.out.println("PASS: planned structures (folded names, types per dialect, DDL for Snowflake / PostgreSQL / Databricks / H2, problems block the DDL, dbt schema, ODCS contract, prefill of a new row)");
	}

	private static Change change(final String pPlatform)
	{
		final Change c = new Change();
		c.id = "7";
		c.title = "Customer scores";
		c.reason = "Scores for the CRM";
		c.status = "DRAFT";
		c.sourceId = "SNOW";
		c.sourceLabel = "Warehouse";
		c.platform = pPlatform;
		c.preparedBy = "ann";
		return c;
	}

	private static Item table(final String pSchema, final String pTable)
	{
		final Item i = new Item();
		i.operation = "ADD_TABLE";
		i.schema = pSchema;
		i.table = pTable;
		return i;
	}

	private static Item col(final String pName, final String pType, final Integer pLength)
	{
		final Item i = new Item();
		i.column = pName;
		i.dataType = pType;
		i.length = pLength;
		return i;
	}

	private static void at(final Item pItem, final String pSchema, final String pTable, final Integer pPosition)
	{
		pItem.schema = pSchema;
		pItem.table = pTable;
		pItem.position = pPosition;
	}

	private static void eq(final Object pExpected, final Object pActual, final String pWhy)
	{
		if (pExpected == null ? pActual != null : !pExpected.equals(pActual))
		{
			throw new AssertionError(pWhy + ": expected <" + pExpected + "> got <" + pActual + ">");
		}
	}

	private static void ok(final boolean pCondition, final String pWhy)
	{
		if (!pCondition)
		{
			throw new AssertionError(pWhy);
		}
	}
}
