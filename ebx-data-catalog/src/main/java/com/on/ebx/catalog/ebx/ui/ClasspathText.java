package com.on.ebx.catalog.ebx.ui;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Text resources packaged in the module's jar, read once. They cannot change while the module runs (a new
 * deployment brings a new class loader, and with it a new, empty cache), so a screen that inlines a script
 * at every render does not read and decode it again each time. A resource that cannot be read is not
 * cached: the next render tries again and fails the same way.
 */
final class ClasspathText
{
	private static final ConcurrentMap<String, String> CACHE = new ConcurrentHashMap<String, String>();

	private ClasspathText()
	{
	}

	/** The UTF-8 text of {@code pName}, resolved against the package of {@code pOwner}; {@link IllegalStateException} when absent or unreadable. */
	static String of(final Class<?> pOwner, final String pName)
	{
		final String key = pOwner.getName() + "/" + pName;
		final String cached = ClasspathText.CACHE.get(key);
		if (cached != null)
		{
			return cached;
		}
		try (InputStream in = pOwner.getResourceAsStream(pName))
		{
			if (in == null)
			{
				throw new IllegalStateException("Missing " + pName);
			}
			final ByteArrayOutputStream out = new ByteArrayOutputStream();
			final byte[] buffer = new byte[4096];
			for (int n = in.read(buffer); n != -1; n = in.read(buffer))
			{
				out.write(buffer, 0, n);
			}
			final String text = new String(out.toByteArray(), StandardCharsets.UTF_8);
			ClasspathText.CACHE.put(key, text);
			return text;
		}
		catch (final IOException ex)
		{
			throw new IllegalStateException("Cannot load " + pName, ex);
		}
	}
}
