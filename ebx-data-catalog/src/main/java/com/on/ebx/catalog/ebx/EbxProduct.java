package com.on.ebx.catalog.ebx;

import java.io.File;
import java.net.URISyntaxException;
import java.security.CodeSource;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

import com.orchestranetworks.instance.Repository;

/**
 * The ON EBX version this module runs on, for the About page: the implementation version of the package of
 * {@link Repository} (the manifest of {@code ebx-lib.jar}), with the build number when the manifest has one.
 * Null when neither can be read, so that the page leaves the line out.
 */
public final class EbxProduct
{
	private static volatile String version;
	private static volatile boolean read;

	private EbxProduct()
	{
	}

	/** E.g. {@code 6.3.0 (build 1234)}, or null. Read once. */
	public static String version()
	{
		if (!EbxProduct.read)
		{
			EbxProduct.version = EbxProduct.readVersion();
			EbxProduct.read = true;
		}
		return EbxProduct.version;
	}

	private static String readVersion()
	{
		try
		{
			final Package pack = Repository.class.getPackage();
			final String implementation = pack == null ? null : pack.getImplementationVersion();
			if (implementation == null || implementation.trim().isEmpty())
			{
				return null;
			}
			final String build = EbxProduct.buildNumber();
			return build == null ? implementation.trim() : implementation.trim() + " (build " + build + ")";
		}
		catch (final RuntimeException | LinkageError e)
		{
			return null;
		}
	}

	private static String buildNumber()
	{
		try
		{
			final CodeSource source = Repository.class.getProtectionDomain().getCodeSource();
			if (source == null || source.getLocation() == null)
			{
				return null;
			}
			final File file = new File(source.getLocation().toURI());
			if (!file.isFile())
			{
				return null;
			}
			try (JarFile jar = new JarFile(file))
			{
				final Manifest manifest = jar.getManifest();
				final String value = manifest == null ? null : manifest.getMainAttributes().getValue(new Attributes.Name("product-build-number"));
				return value == null || value.trim().isEmpty() ? null : value.trim();
			}
		}
		catch (final URISyntaxException | java.io.IOException | RuntimeException e)
		{
			return null;
		}
	}
}
