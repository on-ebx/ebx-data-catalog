package com.on.ebx.catalog.ebx;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Every line the module logs goes to the kernel log. The category a startup context hands a module ({@code getLoggingCategory()},
 * {@code log.wbp.<module>.main}) is at FATAL in the standard {@code ebx.properties}: an INFO or WARN written there appears in no
 * file. Read from the sources: no main class asks a context for that category.
 */
public final class LogCategoryTest
{
	private LogCategoryTest()
	{
	}

	public static void main(final String[] pArgs) throws Exception
	{
		if (pArgs.length == 0)
		{
			System.out.println("PASS: LogCategory (no source directory given: nothing read)");
			return;
		}
		final List<File> files = new ArrayList<File>();
		collect(new File(pArgs[0]), files);
		check(files.size() > 50, "only " + files.size() + " java source(s) under " + pArgs[0] + " (a vacuous pass is a failure)");
		int kernel = 0;
		for (final File file : files)
		{
			final String text = new String(Files.readAllBytes(file.toPath()), "UTF-8");
			check(!text.contains("getLoggingCategory("), file.getName() + " logs through the module category of its context, which the standard"
				+ " configuration sets to FATAL: use LoggingCategory.getKernel()");
			if (text.contains("LoggingCategory.getKernel()")) kernel++;
		}
		check(kernel >= 10, "only " + kernel + " source(s) use the kernel category: the scan is not reading the module");
		final String registration = new String(Files.readAllBytes(new File(pArgs[0], "com/on/ebx/catalog/ebx/CatalogModuleRegistration.java").toPath()), "UTF-8");
		check(registration.contains("LoggingCategory.getKernel();"), "CatalogModuleRegistration no longer takes the kernel category for the start-up lines");
		System.out.println("PASS: LogCategory (" + files.size() + " sources read, none uses the module category)");
	}

	private static void collect(final File pDirectory, final List<File> pOut)
	{
		final File[] children = pDirectory.listFiles();
		if (children == null) return;
		for (final File child : children)
		{
			if (child.isDirectory()) collect(child, pOut);
			else if (child.getName().endsWith(".java")) pOut.add(child);
		}
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition) throw new AssertionError(pMessage);
	}
}
