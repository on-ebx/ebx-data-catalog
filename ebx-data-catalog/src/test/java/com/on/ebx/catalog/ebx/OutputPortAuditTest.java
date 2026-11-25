package com.on.ebx.catalog.ebx;

import java.util.Arrays;
import java.util.Collections;

import com.on.ebx.catalog.core.CatalogPaths;

/** Audit D-20: what counts as a change of an output port's definition, and who a stamp names. Pure. */
public final class OutputPortAuditTest
{
	public static void main(final String[] pArgs)
	{
		for (final String path : new String[] { "./kind", "./contractVersion", "./targetSchema", "./connectorsMappings", "./maxRecords", "./status", "./accessMode", "./targetSource",
			"./format", "./schemaUrl", "./authoritative", "./autoPublish", "./maxLagMinutes", "./dataProduct", "./code" })
		{
			check("a change of " + path + " is a change of the definition", OutputPortAudit.definitionChanged(Collections.singletonList(path)));
		}
		for (final String path : new String[] { "./lastRunId", "./lastPublishedAt", "./lastStatus", "./lastMessage", "./rowsPublished", "./tables", "./slaLaunchedAt", "./lastLaunchedBy",
			"./lastLaunchedAt", "./lastChangedBy", "./lastChangedAt", "./name", "./description" })
		{
			check("a write of " + path + " is not", !OutputPortAudit.definitionChanged(Collections.singletonList(path)));
		}
		check("one definition field among run results is enough", OutputPortAudit.definitionChanged(Arrays.asList("./lastRunId", "./rowsPublished", "./maxRecords")));
		check("nothing changed, nothing stamped", !OutputPortAudit.definitionChanged(Collections.<String>emptyList()));
		// the list must stay in step with the model: every definition path exists in CatalogPaths and is distinct
		check("the definition has 15 distinct fields", new java.util.HashSet<Object>(OutputPortAudit.definitionPaths()).size() == 15
			&& OutputPortAudit.definitionPaths().contains(CatalogPaths.OutputPort.MAX_RECORDS));

		check("an EBX user signs with the login", "marie.martin".equals(OutputPortAudit.actor(false, "marie.martin")));
		check("the system user signs system", "system".equals(OutputPortAudit.actor(true, "ebx-systemUser")));
		check("no user is the system", "system".equals(OutputPortAudit.actor(false, null)) && "system".equals(OutputPortAudit.actor(false, "  ")));
		check("a long login is cut to the field", OutputPortAudit.actor(false, repeat(200)).length() == 120);

		check("the launch stamp is not open by default", !OutputPortAudit.stamping());
		OutputPortAudit.stamping(true);
		check("it is open while the module stamps", OutputPortAudit.stamping());
		OutputPortAudit.stamping(false);
		check("and closes again", !OutputPortAudit.stamping());
		System.out.println("PASS: output port audit (what counts as a definition change, who a stamp names, the launch stamp only opens for the module)");
	}

	private static String repeat(final int pCount)
	{
		final StringBuilder sb = new StringBuilder();
		for (int i = 0; i < pCount; i++) sb.append('x');
		return sb.toString();
	}

	private static void check(final String pLabel, final boolean pOk)
	{
		if (!pOk) throw new AssertionError("FAILED: " + pLabel);
	}
}
