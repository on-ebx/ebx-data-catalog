package com.on.ebx.catalog.ebx;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;

/**
 * L7c: the dispatch mapping posts {@code titleText} / {@code messageText}, never the coded {@code title} / {@code message}.
 * Pure rendering of the plain texts, then source checks (argument: {@code src/main/java}) of the mapping, the trigger and the repair pass.
 */
public final class AlertDispatchTextTest
{
	private AlertDispatchTextTest()
	{
	}

	public static void main(final String[] pArgs) throws Exception
	{
		final String coded = CatalogAlerts.code("alert.sla.title.late", "Orders");
		check("Output port Orders is late".equals(CatalogAlerts.plainText(coded, Locale.ENGLISH, 255)), "coded title rendered in English");
		final String fr = CatalogAlerts.plainText(coded, Locale.FRENCH, 255);
		check(fr != null && fr.contains("Orders") && !fr.contains("{") && !fr.equals(CatalogAlerts.plainText(coded, Locale.ENGLISH, 255)), "coded title rendered in French: " + fr);
		check("old plain text".equals(CatalogAlerts.plainText("old plain text", Locale.FRENCH, 255)), "an old alert is copied");
		check(CatalogAlerts.plainText(null, Locale.FRENCH, 255) == null, "null stays null");
		check(CatalogAlerts.plainText("abcdefghij", Locale.ENGLISH, 5).length() == 5, "cut to the column length");

		final File root = new File(pArgs.length > 0 ? pArgs[0] : "ebx-data-catalog/src/main/java");
		final String flows = read(root, "com/on/ebx/catalog/ebx/CatalogFlows.java");
		final int at = flows.indexOf("static java.util.Map<String, FlowSpec> alertSpecs");
		check(at > 0, "alertSpecs found");
		final String specs = flows.substring(at, flows.indexOf("ensureAll", at));
		check(!specs.contains("${./title}") && !specs.contains("${./message}") && !specs.contains("\"./title\"") && !specs.contains("\"./message\""), "the alert mapping no longer reads the coded fields");
		check(specs.contains("${./titleText}") && specs.contains("${./messageText}"), "the alert mapping reads the plain texts");
		final String trigger = read(root, "com/on/ebx/catalog/ebx/trigger/AlertTrigger.java");
		check(trigger.contains("handleBeforeModify") && trigger.contains("fillTexts(pContext.getOccurrenceContextForUpdate()") && trigger.contains("TITLE_TEXT") && trigger.contains("MESSAGE_TEXT"),
			"the trigger fills the plain texts on create and on a changed title or message");
		check(read(root, "com/on/ebx/catalog/ebx/CatalogInstaller.java").contains("AlertTextRepair.fillOnce"), "the start-up pass is scheduled");
		System.out.println("AlertDispatchTextTest: ok");
	}

	private static String read(final File pRoot, final String pPath) throws Exception
	{
		return new String(Files.readAllBytes(new File(pRoot, pPath).toPath()), StandardCharsets.UTF_8);
	}

	private static void check(final boolean pOk, final String pMessage)
	{
		if (!pOk) throw new AssertionError(pMessage);
	}
}
