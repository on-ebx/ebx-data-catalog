package com.on.ebx.catalog.ebx;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.CodeSource;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Audit X3-08: the tests run on the jars the war embeds, not on the Jackson 2.14.2 of the server lib/. Argument: the pin file
 * (tools/embedded-jars.sha256). Each pinned jar must be the one the class loader read the class from, and Jackson's own version must be the pinned one.
 * Prints the line that is the offline proof that the code runs on 2.18.12.
 */
public final class PinnedJarsTest
{
	public static void main(final String[] pArgs) throws Exception
	{
		check(pArgs.length == 1, "the pin file is the argument (PinnedJarsTest=<tools/embedded-jars.sha256>)");
		final List<String> lines = Files.readAllLines(new File(pArgs[0]).toPath(), StandardCharsets.UTF_8);
		final Map<String, String> pinned = new HashMap<String, String>();
		for (final String line : lines)
		{
			if (line.trim().isEmpty() || line.startsWith("#")) continue;
			final String[] columns = line.trim().split("\\s+");
			check(columns.length == 3 && columns[2].split(":").length == 3, "each pin line: hash, jar name, group:artifact:version: " + line);
			final String[] coordinates = columns[2].split(":");
			check(columns[1].equals(coordinates[1] + "-" + coordinates[2] + ".jar"), "the jar name follows its coordinates: " + line);
			pinned.put(coordinates[1], columns[1]);
		}
		check(pinned.size() == 5, "five jars are pinned");
		final Class<?>[] probes = { com.fasterxml.jackson.core.JsonFactory.class, com.fasterxml.jackson.databind.ObjectMapper.class,
			com.fasterxml.jackson.annotation.JsonProperty.class, com.fasterxml.jackson.dataformat.yaml.YAMLMapper.class, org.yaml.snakeyaml.Yaml.class };
		final String[] artifacts = { "jackson-core", "jackson-databind", "jackson-annotations", "jackson-dataformat-yaml", "snakeyaml" };
		final StringBuilder report = new StringBuilder();
		for (int i = 0; i < probes.length; i++)
		{
			final CodeSource source = probes[i].getProtectionDomain().getCodeSource();
			check(source != null, artifacts[i] + " has no code source");
			final String loaded = new File(source.getLocation().toURI()).getName();
			check(loaded.equals(pinned.get(artifacts[i])), artifacts[i] + ": the tests loaded " + loaded + " but the pin file says " + pinned.get(artifacts[i])
				+ " (a Jackson of the server lib/ ahead of the pinned jars on the classpath?)");
			report.append(loaded).append(' ');
		}
		final String version = JsonReadBounds.jacksonVersion();
		check(pinned.get("jackson-core").equals("jackson-core-" + version + ".jar"), "PackageVersion " + version + " is the pinned jackson-core");
		check(!version.startsWith("2.14"), "never Jackson 2.14.x");
		System.out.println("PASS: tests run on the pinned jars: jackson-core PackageVersion " + version + "; loaded " + report.toString().trim());
	}

	static void check(final boolean pOk, final String pMessage)
	{
		if (!pOk) throw new AssertionError(pMessage);
	}
}
