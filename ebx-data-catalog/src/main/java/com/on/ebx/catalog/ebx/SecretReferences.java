package com.on.ebx.catalog.ebx;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The {@code env:} and {@code file:} secret references a connector record may hold. Whoever may edit a
 * connector row chooses the reference and the host the resolved value is sent to, so what a reference
 * may reach is set at JVM level. The two properties are the ones of ebx-connectors, which resolves the
 * same stored references: {@code ebx.connectors.secrets.dir} confines {@code file:} to one directory,
 * {@code ebx.connectors.secrets.envAllowed} lists the names (or {@code PREFIX_*}) {@code env:} may read.
 * With neither set the reference is REFUSED (audit D3-13, as ebx-connectors and ebx-mdm-factory do): the refusal
 * is coded {@value #REFUSED_CODE} and names the property to set; {@code /rest/v1/status} reports both states.
 */
final class SecretReferences
{
	/** The environment variables, and the only system properties, that {@code env:} may read: names, or {@code PREFIX_*}. */
	static final String ENV_ALLOWED_PROPERTY = "ebx.connectors.secrets.envAllowed";
	/** The directory that holds every file a {@code file:} reference may read. */
	static final String SECRETS_DIR_PROPERTY = "ebx.connectors.secrets.dir";
	private static final long MAX_SECRET_FILE_BYTES = 1024L * 1024L;
	private static final AtomicBoolean WARNED_ENV = new AtomicBoolean(false);
	private static final AtomicBoolean WARNED_FILE = new AtomicBoolean(false);
	/** How many warnings were raised (tests read it; the log is the operator's view). */
	static final AtomicInteger WARNINGS = new AtomicInteger();

	/** Code that starts the message of a refusal because the reach of the reference is not declared. */
	static final String REFUSED_CODE = "CAT-SECRET";

	private SecretReferences()
	{
	}

	/** The secret an {@code env:} or {@code file:} reference names; any other value is returned as it is. */
	static String resolve(final String pValue)
	{
		final String t = pValue == null ? "" : pValue.trim();
		if (t.startsWith("env:"))
		{
			return SecretReferences.env(t.substring(4).trim());
		}
		if (t.startsWith("file:"))
		{
			return SecretReferences.file(t.substring(5).trim());
		}
		if (t.startsWith("vault:"))
		{
			throw new IllegalStateException("vault: references are resolved by ebx-connectors only; use the encrypted key, env: or file: for the catalog");
		}
		return pValue;
	}

	static String env(final String pName)
	{
		final String allowed = System.getProperty(SecretReferences.ENV_ALLOWED_PROPERTY);
		String value;
		if (allowed == null || allowed.trim().isEmpty())
		{
			SecretReferences.warnOnce(SecretReferences.WARNED_ENV, "env: secret references are refused: " + SecretReferences.ENV_ALLOWED_PROPERTY + " is not set.");
			throw new IllegalStateException("[" + SecretReferences.REFUSED_CODE + "] env: secret references are refused: set -D" + SecretReferences.ENV_ALLOWED_PROPERTY
				+ " to the variable names (or PREFIX_*) they may read, or use the connector's encrypted key");
		}
		else
		{
			if (!SecretReferences.listed(pName, allowed))
			{
				throw new IllegalStateException("'" + pName + "' is not in " + SecretReferences.ENV_ALLOWED_PROPERTY);
			}
			// a listed name may also be a system property, as for ebx-connectors
			value = System.getProperty(pName);
			if (value == null || value.trim().isEmpty())
			{
				value = System.getenv(pName);
			}
		}
		if (value == null || value.trim().isEmpty())
		{
			throw new IllegalStateException("environment variable " + pName + " is not set");
		}
		return value.trim();
	}

	/** A name in the comma-separated list, or under a {@code PREFIX_*} entry; a lone {@code *} matches nothing. */
	static boolean listed(final String pName, final String pAllowed)
	{
		for (final String part : pAllowed.split(","))
		{
			final String pattern = part.trim();
			if (pattern.isEmpty())
			{
				continue;
			}
			if (pattern.endsWith("*") ? pattern.length() > 1 && pName.startsWith(pattern.substring(0, pattern.length() - 1)) : pattern.equals(pName))
			{
				return true;
			}
		}
		return false;
	}

	static String file(final String pReference)
	{
		final String directory = System.getProperty(SecretReferences.SECRETS_DIR_PROPERTY);
		Path file;
		if (directory == null || directory.trim().isEmpty())
		{
			SecretReferences.warnOnce(SecretReferences.WARNED_FILE, "file: secret references are refused: " + SecretReferences.SECRETS_DIR_PROPERTY + " is not set.");
			throw new IllegalStateException("[" + SecretReferences.REFUSED_CODE + "] file: secret references are refused: set -D" + SecretReferences.SECRETS_DIR_PROPERTY
				+ " to the directory that holds the secret files, or use the connector's encrypted key");
		}
		else
		{
			final Path root;
			try
			{
				root = Paths.get(directory.trim()).toRealPath();
			}
			catch (final IOException ex)
			{
				throw new IllegalStateException("the secrets directory set by " + SecretReferences.SECRETS_DIR_PROPERTY + " does not exist or cannot be read");
			}
			// a relative reference names a file of the secrets directory
			final Path given = Paths.get(pReference);
			final Path candidate = given.isAbsolute() ? given : root.resolve(pReference);
			final Path real;
			try
			{
				real = candidate.toRealPath();
			}
			catch (final IOException ex)
			{
				// same answer whether the file is absent or elsewhere: the message must not tell which files exist outside the directory
				throw new IllegalStateException("file reference refused: no such file in the secrets directory (" + SecretReferences.SECRETS_DIR_PROPERTY + ")");
			}
			if (!real.startsWith(root) || real.equals(root))
			{
				throw new IllegalStateException("file reference refused: no such file in the secrets directory (" + SecretReferences.SECRETS_DIR_PROPERTY + ")");
			}
			file = real;
		}
		try
		{
			if (!Files.isRegularFile(file))
			{
				throw new IllegalStateException("secret file " + file + " does not exist");
			}
			if (Files.size(file) > SecretReferences.MAX_SECRET_FILE_BYTES)
			{
				throw new IllegalStateException("secret file " + file + " exceeds 1 MiB: not a secret");
			}
			return new String(Files.readAllBytes(file), StandardCharsets.UTF_8).trim();
		}
		catch (final IOException ex)
		{
			throw new IllegalStateException("secret file " + file + " cannot be read: " + ex.getMessage());
		}
	}

	/** Audit D3-13, for {@code /status}: whether each kind of reference is allowed (never the names, the directory or any value). */
	static void status(final com.fasterxml.jackson.databind.node.ObjectNode pOut)
	{
		final String env = System.getProperty(SecretReferences.ENV_ALLOWED_PROPERTY);
		final String dir = System.getProperty(SecretReferences.SECRETS_DIR_PROPERTY);
		pOut.put("env", env == null || env.trim().isEmpty() ? "refused" : "allowed (listed names)");
		pOut.put("envProperty", SecretReferences.ENV_ALLOWED_PROPERTY);
		pOut.put("file", dir == null || dir.trim().isEmpty() ? "refused" : "allowed (one directory)");
		pOut.put("fileProperty", SecretReferences.SECRETS_DIR_PROPERTY);
	}

	/** Audit D3-13: one INFO-level line at startup, so the operator knows why a reference will be refused. */
	static void logStartup(final com.orchestranetworks.service.LoggingCategory pLog)
	{
		final com.fasterxml.jackson.databind.node.ObjectNode node = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();
		SecretReferences.status(node);
		pLog.info("[data-catalog] secret references on the direct language-model path: env: " + node.get("env").asText() + ", file: " + node.get("file").asText()
			+ " (-D" + SecretReferences.ENV_ALLOWED_PROPERTY + ", -D" + SecretReferences.SECRETS_DIR_PROPERTY + ")");
	}

	private static void warnOnce(final AtomicBoolean pFlag, final String pMessage)
	{
		if (pFlag.compareAndSet(false, true))
		{
			SecretReferences.WARNINGS.incrementAndGet();
			try
			{
				com.orchestranetworks.service.LoggingCategory.getKernel().warn("[data-catalog] " + pMessage);
			}
			catch (final RuntimeException | LinkageError ex)
			{
				// no kernel log outside EBX
			}
		}
	}
}
