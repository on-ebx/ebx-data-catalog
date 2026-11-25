package com.on.ebx.catalog.ebx;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

/** Audit D-27: env: and file: references read only what the JVM properties allow, and warn once when they are unset. */
public final class SecretReferencesTest
{
	public static void main(final String[] args) throws Exception
	{
		System.clearProperty(SecretReferences.ENV_ALLOWED_PROPERTY);
		System.clearProperty(SecretReferences.SECRETS_DIR_PROPERTY);
		final Path base = Files.createTempDirectory("catalog-secrets").toRealPath();
		final Path dir = Files.createDirectory(base.resolve("secrets"));
		Files.write(dir.resolve("key.txt"), " s3cret \n".getBytes("UTF-8"));
		final Path outside = Files.write(base.resolve("outside.txt"), "other".getBytes("UTF-8"));
		final String home = System.getenv("HOME");
		check(home != null, "HOME is set for the test");

		// plain values and unknown schemes are left alone
		check("abc".equals(SecretReferences.resolve("abc")), "a clear value is returned as it is");
		check(SecretReferences.resolve(null) == null, "null stays null");
		refused(new Call() { public void run() { SecretReferences.resolve("vault:secret/x#y"); } }, "vault", "vault: is refused");

		// audit D3-13: nothing set = refused, with a coded message that names the property; the warning is raised once per kind
		refused(new Call() { public void run() { SecretReferences.resolve("env:HOME"); } }, SecretReferences.REFUSED_CODE, "env: is refused while the allow-list is unset");
		refused(new Call() { public void run() { SecretReferences.resolve("env:HOME"); } }, SecretReferences.ENV_ALLOWED_PROPERTY, "... and the refusal names the property to set");
		refused(new Call() { public void run() { SecretReferences.resolve("file:" + outside); } }, SecretReferences.SECRETS_DIR_PROPERTY, "file: is refused while the directory is unset");
		refused(new Call() { public void run() { SecretReferences.resolve("file:" + outside); } }, SecretReferences.REFUSED_CODE, "... with the code");
		check(SecretReferences.WARNINGS.get() == 2, "one warning per JVM for each of the two properties, got " + SecretReferences.WARNINGS.get());
		final com.fasterxml.jackson.databind.node.ObjectNode status = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();
		SecretReferences.status(status);
		check("refused".equals(status.get("env").asText()) && "refused".equals(status.get("file").asText()), "status says both are refused: " + status);
		check(status.toString().indexOf(base.toString()) < 0, "status shows no path");

		// allow-list
		System.setProperty(SecretReferences.ENV_ALLOWED_PROPERTY, "HOM*, NOPE_VAR");
		check(home.equals(SecretReferences.resolve("env:HOME")), "a name under a PREFIX* entry is read");
		refused(new Call() { public void run() { SecretReferences.resolve("env:PATH"); } }, "not in", "a name outside the list is refused");
		refused(new Call() { public void run() { SecretReferences.resolve("env:NOPE_VAR"); } }, "not set", "a listed but unset variable is refused");
		System.setProperty("catalog.test.secret", "from-property");
		System.setProperty(SecretReferences.ENV_ALLOWED_PROPERTY, "catalog.test.secret");
		check("from-property".equals(SecretReferences.resolve("env:catalog.test.secret")), "a listed system property is read");
		System.setProperty(SecretReferences.ENV_ALLOWED_PROPERTY, "*");
		refused(new Call() { public void run() { SecretReferences.resolve("env:java.home"); } }, "not in", "a lone * lists nothing, so the JVM properties stay out of reach");
		System.setProperty("catalog.test.hidden", "no");
		System.setProperty(SecretReferences.ENV_ALLOWED_PROPERTY, "HOME");
		refused(new Call() { public void run() { SecretReferences.resolve("env:catalog.test.hidden"); } }, "not in", "a property that is not listed is not read");
		check(SecretReferences.WARNINGS.get() == 2, "no further warning once the list is set");
		SecretReferences.status(status);
		check(status.get("env").asText().startsWith("allowed") && "refused".equals(status.get("file").asText()), "status follows the properties: " + status);

		// directory
		System.setProperty(SecretReferences.SECRETS_DIR_PROPERTY, dir.toString());
		check("s3cret".equals(SecretReferences.resolve("file:key.txt")), "a relative reference names a file of the directory, trimmed");
		check("s3cret".equals(SecretReferences.resolve("file:" + dir.resolve("key.txt"))), "an absolute path inside the directory is read");
		final String refused = "file reference refused";
		refused(new Call() { public void run() { SecretReferences.resolve("file:" + outside); } }, refused, "a file outside the directory is refused");
		refused(new Call() { public void run() { SecretReferences.resolve("file:../outside.txt"); } }, refused, "a .. escape is refused");
		refused(new Call() { public void run() { SecretReferences.resolve("file:missing.txt"); } }, refused, "an absent file gives the same refusal");
		refused(new Call() { public void run() { SecretReferences.resolve("file:."); } }, refused, "the directory itself is refused");
		try
		{
			final Path link = dir.resolve("link.txt");
			Files.createSymbolicLink(link, outside);
			refused(new Call() { public void run() { SecretReferences.resolve("file:link.txt"); } }, refused, "a symbolic link out of the directory is refused");
		}
		catch (final UnsupportedOperationException ex)
		{
			// no symbolic links on this file system
		}
		System.setProperty(SecretReferences.SECRETS_DIR_PROPERTY, base.resolve("absent").toString());
		refused(new Call() { public void run() { SecretReferences.resolve("file:key.txt"); } }, "does not exist", "an unreadable secrets directory is reported");
		System.setProperty(SecretReferences.SECRETS_DIR_PROPERTY, dir.toString());
		final File big = dir.resolve("big.bin").toFile();
		final java.io.FileOutputStream out = new java.io.FileOutputStream(big);
		out.write(new byte[1024 * 1024 + 1]);
		out.close();
		refused(new Call() { public void run() { SecretReferences.resolve("file:big.bin"); } }, "1 MiB", "a file over 1 MiB is not a secret");
		System.out.println("SecretReferencesTest: OK");
	}

	private interface Call
	{
		void run();
	}

	private static void refused(final Call pCall, final String pPart, final String pMessage)
	{
		try
		{
			pCall.run();
		}
		catch (final IllegalStateException ex)
		{
			check(ex.getMessage() != null && ex.getMessage().contains(pPart), pMessage + " (message: " + ex.getMessage() + ")");
			return;
		}
		throw new AssertionError(pMessage + ": nothing was refused");
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
