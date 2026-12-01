package com.on.ebx.catalog.ebx;

import java.util.Arrays;

/** 2026-11-27: active metadata — PostgreSQL names of a push, statement counting, value lists of automation rules. */
public final class ActiveMetadataTest
{
	public static void main(final String[] pArgs)
	{
		eq("\"public\".\"account\"", MetadataPushes.pgName("public.account"), "PostgreSQL schema and table quoted");
		eq("\"we\"\"ird\".\"t\"", MetadataPushes.pgName("we\"ird.t"), "quote in a name doubled");
		ok(MetadataPushes.statements(Arrays.asList("-- comment", "COMMENT ON TABLE x IS 'y';", "", "REVOKE SELECT ON x FROM \"analysts\";")) == 2,
			"comments and blank lines are not statements");
		eq("a b c", MetadataPushes.text("a\n  b\tc "), "descriptions on one line");
		// review of #18: four eyes on a push
		ok(MetadataPushes.refusal("ann", "bob", true) == null, "another steward approves");
		ok(MetadataPushes.refusal("bob", "bob", true) != null && MetadataPushes.refusal("BOB", " bob ", true) != null, "the preparer does not approve their own push");
		ok(MetadataPushes.refusal("ann", "bob", false) != null, "a non-steward does not approve");
		ok(MetadataPushes.refusal(null, "bob", true) != null, "an anonymous decision is refused");
		ok(MetadataPushes.refusal("ann", null, true) == null, "a push without a recorded author can be approved by a steward");
		System.clearProperty(MetadataPushes.PROP_ROLE);
		ok(MetadataPushes.defaultRole() == null, "no role unless one is configured");
		System.setProperty(MetadataPushes.PROP_ROLE, " reporting ");
		ok("reporting".equals(MetadataPushes.defaultRole()), "the configured role");
		System.clearProperty(MetadataPushes.PROP_ROLE);
		ok(Automation.strings(Arrays.asList("CONFIDENTIAL", null, "", "RESTRICTED")).equals(Arrays.asList("CONFIDENTIAL", "RESTRICTED")), "value lists skip empty values");
		ok(Automation.strings("HIGH").equals(Arrays.asList("HIGH")) && Automation.strings(null).isEmpty(), "single value and no value");
		final PipelineGate.Verdict v = new PipelineGate.Verdict();
		ok("PASS".equals(v.verdict) && "OFF".equals(v.mode) && v.reasons.isEmpty(), "a gate passes by default");
		// 2026-12-01: found by a second reading and by the first run of an approval
		ok("push.refusal.ruleAuthor".equals(MetadataPushes.refusal("ann", "automation: R1", true, Arrays.asList("bob", "ANN"))), "the author of the rule does not approve what it prepared");
		ok(MetadataPushes.refusal("carl", "automation: R1", true, Arrays.asList("bob", "ann")) == null, "a third steward approves it");
		ok("push.refusal.own".equals(MetadataPushes.refusal("ann", "ann", true, Arrays.asList("bob"))), "the person whose action fired the rule is its author");
		ok(PolicyAsCode.validRole("ANALYST_RO") && PolicyAsCode.validRole("grp.finance@corp") && !PolicyAsCode.validRole("a\nDROP TABLE x;") && !PolicyAsCode.validRole("a b")
			&& !PolicyAsCode.validRole("") && !PolicyAsCode.validRole(null), "a role is a name");
		eq("a DROP TABLE x; b", PolicyAsCode.oneLine("a\nDROP TABLE x;\r\nb"), "a comment stays on one line");
		final java.util.Map<String, java.util.List<String[]>> cols = new java.util.LinkedHashMap<String, java.util.List<String[]>>();
		cols.put("HR.EMP", Arrays.asList(new String[] { "NAME", "CONFIDENTIAL", "VARCHAR" }, new String[] { "SALARY", "RESTRICTED", "DECIMAL" }, new String[] { "DEPT", "PUBLIC", "VARCHAR" }));
		final java.util.List<String> none = new java.util.ArrayList<String>();
		final String tagsOnly = PolicyAsCode.render("SNOWFLAKE", "SNOW", null, true, false, cols, none, "now");
		ok(tagsOnly.contains("SET TAG ebx_sensitivity") && !tagsOnly.contains("MASKING POLICY") && !tagsOnly.contains(PolicyAsCode.ROLE_PLACEHOLDER),
			"tags alone: no masking policy and no placeholder role (it masked every classified text column for everybody)");
		final String masking = PolicyAsCode.render("SNOWFLAKE", "SNOW", "ANALYST_RO", false, true, cols, none, "now");
		ok(masking.contains("IS_ROLE_IN_SESSION('ANALYST_RO')") && masking.contains("\"NAME\" SET MASKING POLICY") && !masking.contains("SET TAG"), "masking alone, for the role given");
		ok(masking.contains("-- NOT MASKED (not a text column): HR.EMP.SALARY (DECIMAL, RESTRICTED)") && !masking.contains("\"SALARY\" SET MASKING"), "a classified number is said not to be masked");
		ok(!masking.contains("\"DEPT\" SET MASKING"), "a public column is not masked");
		final String injected = PolicyAsCode.render("SNOWFLAKE", "SNOW", "x\nDROP TABLE HR.EMP;", false, true, cols, none, "now");
		ok(!injected.contains("\nDROP TABLE") && injected.contains(PolicyAsCode.ROLE_PLACEHOLDER), "a role holding a line break is no role");
		final String views = PolicyAsCode.render("DATABRICKS", "DBX", "grp", true, true, new java.util.LinkedHashMap<String, java.util.List<String[]>>(), Arrays.asList("main.hr.v_emp"), "now");
		ok(views.contains("-- main.hr.v_emp is not a table") && !views.contains("ALTER TABLE"), "a view gets no statement");
		ok(PolicyAsCode.isTable("TABLE") && PolicyAsCode.isTable(null) && !PolicyAsCode.isTable("VIEW") && !PolicyAsCode.isTable("MATERIALIZED_VIEW"), "tables only");
		final java.util.List<String> big = new java.util.ArrayList<String>();
		big.add("-- header");
		for (int i = 0; i < 100; i++)
		{
			big.add("COMMENT ON TABLE t" + i + " IS 'x';");
		}
		final java.util.List<String> cut = MetadataPushes.whole(big, 1000);
		ok(cut.size() < big.size() && cut.get(cut.size() - 1).startsWith("-- CUT: ") && cut.get(cut.size() - 2).endsWith(";"), "a long script is cut between statements and says so");
		ok(MetadataPushes.statements(cut) + Integer.parseInt(cut.get(cut.size() - 1).replaceAll("\\D+(\\d+).*", "$1")) == 100, "kept plus left out is the whole");
		ok(MetadataPushes.whole(big, 100000) == big, "a script that fits is kept as it is");
		ok(com.on.ebx.catalog.ebx.trigger.MetadataPushTrigger.class != null, "trigger class loads");
		System.out.println("PASS: ActiveMetadataTest (push SQL names, statements, automation value lists, gate default)");
	}

	private static void eq(final String a, final String b, final String what)
	{
		if (!a.equals(b))
		{
			throw new AssertionError(what + ": expected " + a + ", got " + b);
		}
	}

	private static void ok(final boolean b, final String what)
	{
		if (!b)
		{
			throw new AssertionError(what);
		}
	}
}
