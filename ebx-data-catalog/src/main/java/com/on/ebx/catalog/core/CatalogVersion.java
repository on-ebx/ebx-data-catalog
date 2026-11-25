package com.on.ebx.catalog.core;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/**
 * The version of this build (audit D-16). {@code build.sh} writes {@code com/on/ebx/catalog/version.properties}
 * (version, commit, buildTime, from git) next to the classes; this reads it once. A build made some other way (an IDE
 * compiling into the workspace) has no such file and answers {@value #UNKNOWN} for every field, never an error.
 */
public final class CatalogVersion
{
	public static final String UNKNOWN = "unknown";
	static final String RESOURCE = "/com/on/ebx/catalog/version.properties";

	private static volatile CatalogVersion current;

	private final String version;
	private final String commit;
	private final String buildTime;

	CatalogVersion(final String pVersion, final String pCommit, final String pBuildTime)
	{
		this.version = pVersion;
		this.commit = pCommit;
		this.buildTime = pBuildTime;
	}

	/** The version stamped in this build, read from the class path on first use. */
	public static CatalogVersion current()
	{
		CatalogVersion value = CatalogVersion.current;
		if (value == null)
		{
			try (InputStream in = CatalogVersion.class.getResourceAsStream(CatalogVersion.RESOURCE))
			{
				value = CatalogVersion.parse(in);
			}
			catch (final IOException e)
			{
				value = CatalogVersion.parse(null);
			}
			CatalogVersion.current = value;
		}
		return value;
	}

	/** Parses a {@code version.properties} stream; null, unreadable or blank values give {@value #UNKNOWN}. Pure. */
	static CatalogVersion parse(final InputStream pIn)
	{
		final Properties properties = new Properties();
		if (pIn != null)
		{
			try
			{
				properties.load(pIn);
			}
			catch (final IOException | IllegalArgumentException e)
			{
				properties.clear();
			}
		}
		return new CatalogVersion(CatalogVersion.value(properties, "version"), CatalogVersion.value(properties, "commit"),
			CatalogVersion.value(properties, "buildTime"));
	}

	private static String value(final Properties pProperties, final String pKey)
	{
		final String raw = pProperties.getProperty(pKey);
		return raw == null || raw.trim().isEmpty() ? CatalogVersion.UNKNOWN : raw.trim();
	}

	/** A stamp made by hand, for a caller outside this package (a test of the screens that show it). */
	public static CatalogVersion of(final String pVersion, final String pCommit, final String pBuildTime)
	{
		return new CatalogVersion(CatalogVersion.orUnknown(pVersion), CatalogVersion.orUnknown(pCommit), CatalogVersion.orUnknown(pBuildTime));
	}

	private static String orUnknown(final String pValue)
	{
		return pValue == null || pValue.trim().isEmpty() ? CatalogVersion.UNKNOWN : pValue.trim();
	}

	/**
	 * Audit D3-02 (1.4.2): true when the version names a build made from a tree with uncommitted changes ({@code git describe --dirty} ends it
	 * with {@code -dirty}): the commit alone does not say what is installed. Pure.
	 */
	public static boolean modifiedTree(final String pVersion)
	{
		return pVersion != null && pVersion.endsWith("-dirty");
	}

	public boolean fromModifiedTree()
	{
		return CatalogVersion.modifiedTree(this.version);
	}

	public String version()
	{
		return this.version;
	}

	public String commit()
	{
		return this.commit;
	}

	public String buildTime()
	{
		return this.buildTime;
	}
}
