package com.on.ebx.catalog.ebx;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * L7b (audit D2-12): the title and message of an alert are stored as a code + arguments, so every READER must go through
 * {@link CatalogAlerts#render}, or a new alert shows as its JSON. Read from the sources (argument: {@code src/main/java}):
 * a line naming {@code Alert.TITLE} / {@code Alert.MESSAGE} must render within the same statement (three lines), or be in the
 * short list of files that write the field or that declare a layout the renderer ({@code FormHtml.displayOne}) serves.
 * The pure rendering is checked too.
 */
public final class AlertRenderReadersTest
{
	private static final Map<String, String> ALLOWED = new HashMap<String, String>();
	static
	{
		ALLOWED.put("CatalogAlerts.java", "writes the fields (create)");
		ALLOWED.put("ExternalApprovals.java", "rewrites the stored message with its links redacted; the coded form stays coded");
		ALLOWED.put("CatalogForm.java", "declares which paths a layout shows; FormHtml.display renders them");
		ALLOWED.put("AlertTrigger.java", "L7c: renders the stored texts into titleText/messageText (and labels the workflow instance through workflowLabel)");
		ALLOWED.put("AlertTextRepair.java", "L7c: start-up pass that renders the stored texts of old alerts into titleText/messageText");
		ALLOWED.put("FormHtml.java", "is the renderer: isAlertText routes the two fields to CatalogAlerts.render");
	}

	private AlertRenderReadersTest()
	{
	}

	public static void main(final String[] pArgs) throws Exception
	{
		final String coded = CatalogAlerts.code("alert.sla.title.late", "Orders");
		final String en = CatalogAlerts.render(coded, Locale.ENGLISH);
		final String fr = CatalogAlerts.render(coded, Locale.FRENCH);
		check(en.equals("Output port Orders is late"), "English rendering: " + en);
		check(!fr.equals(en) && fr.contains("Orders") && !fr.contains("{"), "French rendering differs: " + fr);
		check("an old plain text".equals(CatalogAlerts.render("an old plain text", Locale.FRENCH)), "plain text as stored");
		check(CatalogAlerts.render(null, Locale.FRENCH) == null, "null stays null");

		final File root = new File(pArgs.length > 0 ? pArgs[0] : "ebx-data-catalog/src/main/java");
		final List<File> files = new java.util.ArrayList<File>();
		collect(root, files);
		check(files.size() > 100, "sources found in " + root);
		int readers = 0;
		for (final File file : files)
		{
			if (ALLOWED.containsKey(file.getName())) continue;
			final List<String> lines = Arrays.asList(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).split("\n", -1));
			for (int i = 0; i < lines.size(); i++)
			{
				if (!lines.get(i).matches(".*Alert\\.(TITLE|MESSAGE)\\b.*")) continue;
				readers++;
				final String window = lines.get(i) + (i > 0 ? lines.get(i - 1) : "") + (i + 1 < lines.size() ? lines.get(i + 1) : "") + (i + 2 < lines.size() ? lines.get(i + 2) : "");
				check(window.contains("render(") || window.contains("workflowLabel("), file.getName() + ":" + (i + 1) + " reads an alert text without CatalogAlerts.render: " + lines.get(i).trim());
			}
		}
		check(readers >= 3, "the readers were found (" + readers + ")");
		final String formHtml = new String(Files.readAllBytes(new File(root, "com/on/ebx/catalog/ebx/ui/FormHtml.java").toPath()), StandardCharsets.UTF_8);
		check(formHtml.contains("isAlertText(pNode)) return FormHtml.esc(com.on.ebx.catalog.ebx.CatalogAlerts.render("), "FormHtml.displayOne renders the alert fields");
		System.out.println("AlertRenderReadersTest: ok (" + readers + " reader line(s))");
	}

	private static void collect(final File pDir, final List<File> pOut)
	{
		final File[] children = pDir.listFiles();
		if (children == null) return;
		for (final File c : children)
		{
			if (c.isDirectory()) collect(c, pOut);
			else if (c.getName().endsWith(".java")) pOut.add(c);
		}
	}

	private static void check(final boolean pOk, final String pMessage)
	{
		if (!pOk) throw new AssertionError(pMessage);
	}
}
