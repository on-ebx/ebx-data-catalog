package com.on.ebx.catalog.core;

/**
 * The web context paths the module's Java code puts in the links, scripts and iframes it writes: its own
 * ({@code /ebx-data-catalog/}), the EBX user interface ({@code /ebx-ui/}) and ebx-connectors
 * ({@code /ebx-connectors/}). Behind a reverse proxy that publishes the applications under another prefix, or
 * for a web application deployed under another name, each is overridden by a JVM property
 * ({@code ebx.catalog.path.catalog}, {@code ebx.catalog.path.ui}, {@code ebx.catalog.path.connectors}); unset,
 * the default is the path of a standard installation. The value is a path only (letters, digits and
 * {@code . _ ~ - /}): anything else is ignored and the default kept, because it is written into HTML and
 * JavaScript. A missing leading or trailing slash is added. The JavaScript files and the two static pages of
 * the module keep their own paths.
 */
public final class ContextPaths
{
	public static final String CATALOG_PROPERTY = "ebx.catalog.path.catalog";
	public static final String UI_PROPERTY = "ebx.catalog.path.ui";
	public static final String CONNECTORS_PROPERTY = "ebx.catalog.path.connectors";

	private ContextPaths()
	{
	}

	/** This module's context, with a leading and a trailing slash. */
	public static String catalog()
	{
		return ContextPaths.read(ContextPaths.CATALOG_PROPERTY, "/ebx-data-catalog/");
	}

	/** The EBX user interface's context, with a leading and a trailing slash. */
	public static String ui()
	{
		return ContextPaths.read(ContextPaths.UI_PROPERTY, "/ebx-ui/");
	}

	/** ebx-connectors' context, with a leading and a trailing slash. */
	public static String connectors()
	{
		return ContextPaths.read(ContextPaths.CONNECTORS_PROPERTY, "/ebx-connectors/");
	}

	static String read(final String pProperty, final String pDefault)
	{
		return ContextPaths.normalize(System.getProperty(pProperty), pDefault);
	}

	/** The path with one leading and one trailing slash; the default when the value is unset, blank or not a plain path. */
	static String normalize(final String pValue, final String pDefault)
	{
		if (pValue == null)
		{
			return pDefault;
		}
		final String value = pValue.trim();
		if (value.isEmpty() || !value.matches("[A-Za-z0-9._~/-]+") || value.matches("/+") || value.contains("//") || value.contains("/../") || value.contains("/./")
			|| value.startsWith("../") || value.endsWith("/..") || "..".equals(value))
		{
			return pDefault;
		}
		return (value.startsWith("/") ? "" : "/") + value + (value.endsWith("/") ? "" : "/");
	}
}
