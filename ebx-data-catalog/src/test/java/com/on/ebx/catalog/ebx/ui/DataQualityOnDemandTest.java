package com.on.ebx.catalog.ebx.ui;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 2026-12-01: the "Data quality" tab is computed when it is shown, not when the record opens. EBX writes every tab of a form at the
 * opening of the record, so {@code writePane} must read nothing of the rules: it writes an empty box and a script, and the content
 * comes from {@link DataQualityAjax}, which EBX only knows when the module descriptor declares it.
 */
public final class DataQualityOnDemandTest
{
	public static void main(final String[] pArgs) throws Exception
	{
		final File main = new File(pArgs.length > 0 ? pArgs[0] : "ebx-data-catalog/src/main");
		final String pane = text(new File(main, "java/com/on/ebx/catalog/ebx/ui/DataQualityPane.java"));
		final String entry = pane.substring(pane.indexOf("public void writePane("), pane.indexOf("static String lazyScript("));
		for (final String read : new String[] { "DataQualityPane.rules(", "DataQualityPane.content(", "DataQualityPane.tickets(", "DataQualityPane.gate(", "DataQualityPane.observability(",
			"ExplorerReads.", "DataQualityPane.history(", "DataQualityPane.latestRuns(" })
		{
			ok(!entry.contains(read), "the pane reads nothing when the record opens: " + read);
		}
		ok(entry.contains("w.getURLForAjaxComponent(DataQualityAjax.ADDRESS, parameters)") && entry.contains("DataQualityPane.lazyScript("), "it writes the box and its script");
		ok(pane.contains("static void content(final UIComponentWriter w, final Adaptation record, final Session session)"), "the content is a function of the record and the session");
		final String descriptor = text(new File(main, "webapp/WEB-INF/ebx/module.xml"));
		final String name = DataQualityAjax.ADDRESS.substring(DataQualityAjax.ADDRESS.indexOf('@') + 1);
		ok(DataQualityAjax.ADDRESS.startsWith("ebx-data-catalog@") && descriptor.contains("<name>ebx-data-catalog</name>")
			&& descriptor.contains("<ajaxComponent name=\"" + name + "\" className=\"" + DataQualityAjax.class.getName() + "\"/>"),
			"the component is declared in module.xml under the name the pane asks for (EBX answers 'Ajax component does not exist' otherwise)");
		ok(DataQualityAjax.carriesTheTab("/root/Asset") && DataQualityAjax.carriesTheTab("/root/DQScorecard") && !DataQualityAjax.carriesTheTab("/root/AccessRight")
			&& !DataQualityAjax.carriesTheTab("/root/Alert") && !DataQualityAjax.carriesTheTab(null), "only the six tables that carry the tab are answered");
		ok(DataQualityAjax.record(null, "/root/Asset", "X") == null, "no session, no record");
		final String script = DataQualityPane.lazyScript("It failed </script>", "Try 'again'", "rewrite();");
		ok(!script.contains("</script>") && script.contains("\\u003c/script\\u003e") && script.contains("Try \\'again\\'"), "the texts are script literals: " + script);
		ok(script.contains("getComputedStyle(box).visibility!=='hidden'") && script.contains("new EBX_AJAXResponseHandler()") && script.contains("rewrite();")
			&& script.contains("box.dataset.ftdqState"), "it waits for the box to be shown, asks once through EBX's handler, then rewrites the links");
		ok("'a\\\\b'".equals(DataQualityPane.js("a\\b")) && "''".equals(DataQualityPane.js(null)), "a backslash is escaped");
		System.out.println("PASS: DataQualityOnDemandTest (nothing read at the opening of a record; component declared in module.xml; six tables; script literals)");
	}

	private static String text(final File pFile) throws Exception
	{
		return new String(Files.readAllBytes(pFile.toPath()), StandardCharsets.UTF_8);
	}

	private static void ok(final boolean pCondition, final String pWhat)
	{
		if (!pCondition)
		{
			throw new AssertionError(pWhat);
		}
	}
}
