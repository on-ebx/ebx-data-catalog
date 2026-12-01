package com.on.ebx.catalog.ebx;

import java.io.File;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * The perspective definition packaged with the module, which the start-up installer reads: it parses, every action is routed, no
 * action sits at the root of the menu (ON EBX does not draw it there), the entry opened first exists, the theme is there, and it is
 * the same file as tools/perspective/DataMarketplace.json (given as argument by tools/test_local.sh).
 */
public final class PerspectiveDefinitionTest
{
	private PerspectiveDefinitionTest()
	{
	}

	public static void main(final String[] pArgs) throws Exception
	{
		final PerspectiveInstaller.Definition definition = PerspectiveInstaller.packaged();
		check("DataMarketplace".equals(definition.key), "key " + definition.key);
		check(definition.items.size() >= 7, "only " + definition.items.size() + " sections");
		int actions = 0;
		final Set<String> labels = new HashSet<String>();
		for (final PerspectiveInstaller.Item item : definition.items)
		{
			check(item.section, "root entry " + item.labelEn + " is not a section");
			check(labels.add(item.labelEn), "two sections named " + item.labelEn);
		}
		for (final PerspectiveInstaller.Item item : definition.all())
		{
			if (item.section) continue;
			actions++;
			check(item.serviceKey != null || item.xpath != null, "action without route: " + item.labelEn);
			check(item.iconUrl != null || item.iconCss != null, "action without icon: " + (item.labelEn == null ? item.xpath : item.labelEn));
		}
		check(actions >= 40, "only " + actions + " actions");
		final PerspectiveInstaller.Item home = PerspectiveInstaller.find(definition, "Home");
		check(home != null && home.serviceKey.endsWith("@CatalogHome"), "no Home action");
		check(PerspectiveInstaller.find(definition, definition.defaultSelection) != null, "default selection not found");
		check(definition.theme.size() >= 30, "theme has " + definition.theme.size() + " settings");
		check(definition.theme.get("customCSS_atlasIconUrl").startsWith("/ebx-data-catalog/"), "Atlas icon outside the module");

		// refused definitions
		refused("{\"key\":\"X\",\"items\":[{\"type\":\"action\",\"labelEn\":\"Root\",\"serviceKey\":\"a@b\"}]}", "at the root");
		refused("{\"key\":\"X\",\"items\":[{\"type\":\"section\",\"labelEn\":\"S\",\"children\":[{\"type\":\"action\",\"labelEn\":\"A\"}]}]}",
			"neither a service key");
		refused("{\"key\":\"X\",\"defaultSelection\":\"Nope\",\"items\":[{\"type\":\"section\",\"labelEn\":\"S\",\"children\":[]}]}", "defaultSelection");

		if (pArgs.length > 0)
		{
			final byte[] tools = Files.readAllBytes(new File(pArgs[0]).toPath());
			final byte[] packaged = Files.readAllBytes(new File(pArgs[1]).toPath());
			check(java.util.Arrays.equals(tools, packaged), pArgs[0] + " and " + pArgs[1] + " differ: copy the tools file into the module");
		}
		System.out.println("PASS: PerspectiveDefinition (" + definition.items.size() + " sections, " + actions + " actions, " + definition.theme.size()
			+ " theme settings" + (pArgs.length > 0 ? ", packaged copy = tools file" : "") + ")");
	}

	private static void refused(final String pJson, final String pWhy) throws Exception
	{
		try
		{
			PerspectiveInstaller.parse(new ObjectMapper().readTree(pJson));
		}
		catch (final IllegalArgumentException expected)
		{
			check(expected.getMessage().contains(pWhy), "refused for another reason: " + expected.getMessage());
			return;
		}
		throw new AssertionError("accepted a definition that should be refused (" + pWhy + ")");
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition) throw new AssertionError(pMessage);
	}
}
