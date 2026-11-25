package com.on.ebx.catalog.ebx.ui;

import com.on.ebx.catalog.core.ContextPaths;

/** Audit D-29: the context paths written by the Java screens default to today's values and can be overridden by JVM property. */
public final class ContextPathsTest
{
	public static void main(final String[] args)
	{
		for (final String property : new String[] { ContextPaths.CATALOG_PROPERTY, ContextPaths.UI_PROPERTY, ContextPaths.CONNECTORS_PROPERTY })
		{
			System.clearProperty(property);
		}
		check("/ebx-data-catalog/".equals(ContextPaths.catalog()), "default catalog path");
		check("/ebx-ui/".equals(ContextPaths.ui()), "default ui path");
		check("/ebx-connectors/".equals(ContextPaths.connectors()), "default connectors path");
		check("/ebx-connectors/www/common/images/connect/logos/EBX.svg".equals(MarketplaceTileIcons.logo("EBX", "ASSET")), "default logo URL is today's");
		check(MarketplaceTileIcons.fallback("ASSET").startsWith("/ebx-data-catalog/www/common/images/catalog/navigation/"), "default fallback URL is today's");
		check("/ebx-ui/".equals(MarketplaceUserService.EBX_UI_BASE_URI), "default base of the ebx-ui links");

		// overrides: slashes are added, a plain path is kept
		System.setProperty(ContextPaths.CATALOG_PROPERTY, "ebx/data-catalog");
		System.setProperty(ContextPaths.UI_PROPERTY, "/ebx/ui/");
		System.setProperty(ContextPaths.CONNECTORS_PROPERTY, " /prefix/ebx-connectors ");
		check("/ebx/data-catalog/".equals(ContextPaths.catalog()), "leading and trailing slash added: " + ContextPaths.catalog());
		check("/ebx/ui/".equals(ContextPaths.ui()), "a normal value is kept");
		check("/prefix/ebx-connectors/".equals(ContextPaths.connectors()), "blanks around the value are dropped");
		check("/prefix/ebx-connectors/www/common/images/connect/logos/EBX.svg".equals(MarketplaceTileIcons.logo("EBX", "ASSET")), "the logo URL follows the property");

		// anything that could leave an HTML attribute or a JavaScript string, or climb out of the prefix, is ignored
		final String[] refused = { "", "   ", "/", "//", "/a b/", "/a'b/", "/a\"b/", "/a<b>/", "/a\\b/", "/a;b/", "/a?x=1/", "/../x/", "/a/../b/", "../x", "/a//b/", "..", "/a/..", "http://evil/", "/a%2fb/" };
		for (final String value : refused)
		{
			System.setProperty(ContextPaths.CATALOG_PROPERTY, value);
			check("/ebx-data-catalog/".equals(ContextPaths.catalog()), "refused, default kept, for '" + value + "' but got " + ContextPaths.catalog());
		}
		for (final String property : new String[] { ContextPaths.CATALOG_PROPERTY, ContextPaths.UI_PROPERTY, ContextPaths.CONNECTORS_PROPERTY })
		{
			System.clearProperty(property);
		}
		System.out.println("PASS: ContextPathsTest");
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
