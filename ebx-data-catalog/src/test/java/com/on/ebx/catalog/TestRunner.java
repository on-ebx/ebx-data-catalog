package com.on.ebx.catalog;

import java.io.File;
import java.io.PrintStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Audit D2-16: the one entry point of the account-free tests. Every test of the module is a class named {@code *Test}
 * with a {@code public static void main(String[])} that throws when it fails; this runner finds them in the compiled
 * test directory, runs each in this JVM (instead of one JVM per class), counts passes and failures, and exits with a
 * non-zero status at the FIRST failure (all of them with {@code --keep-going}).
 * <p>
 * Usage: {@code TestRunner [--keep-going] <test-classes-dir> [SimpleName=argument ...]}. An argument given as
 * {@code SimpleName=value} is passed to that test's {@code main} (the tests that read the sources or the model take
 * their paths this way; repeat the name for several arguments, in order).
 */
public final class TestRunner
{
	private TestRunner()
	{
	}

	public static void main(final String[] pArgs)
	{
		boolean keepGoing = false;
		File directory = null;
		final Map<String, List<String>> arguments = new LinkedHashMap<String, List<String>>();
		for (final String arg : pArgs)
		{
			if ("--keep-going".equals(arg))
			{
				keepGoing = true;
			}
			else if (directory == null)
			{
				directory = new File(arg);
			}
			else
			{
				final int equals = arg.indexOf('=');
				if (equals <= 0)
				{
					System.err.println("TestRunner: expected SimpleName=argument, got: " + arg);
					System.exit(2);
				}
				final String name = arg.substring(0, equals);
				if (!arguments.containsKey(name))
				{
					arguments.put(name, new ArrayList<String>());
				}
				arguments.get(name).add(arg.substring(equals + 1));
			}
		}
		if (directory == null || !directory.isDirectory())
		{
			System.err.println("usage: TestRunner [--keep-going] <test-classes-dir> [SimpleName=argument ...]");
			System.exit(2);
		}
		final List<String> names = TestRunner.discover(directory);
		if (names.isEmpty())
		{
			System.err.println("TestRunner: no *Test class found under " + directory);
			System.exit(2);
		}
		final int failures = TestRunner.run(names, arguments, keepGoing, System.out);
		System.exit(failures == 0 ? 0 : 1);
	}

	/** The fully qualified names of the {@code *Test} top-level classes under a compiled directory, sorted. */
	public static List<String> discover(final File pDirectory)
	{
		final List<String> names = new ArrayList<String>();
		TestRunner.walk(pDirectory, "", names);
		Collections.sort(names);
		return names;
	}

	private static void walk(final File pFolder, final String pPackage, final List<String> pNames)
	{
		final File[] children = pFolder.listFiles();
		if (children == null)
		{
			return;
		}
		for (final File child : children)
		{
			if (child.isDirectory())
			{
				TestRunner.walk(child, pPackage + child.getName() + ".", pNames);
			}
			else if (child.getName().endsWith("Test.class") && child.getName().indexOf('$') < 0)
			{
				pNames.add(pPackage + child.getName().substring(0, child.getName().length() - ".class".length()));
			}
		}
	}

	/**
	 * Runs the {@code main} of each class; returns the number of failures. Stops at the first failure unless
	 * {@code pKeepGoing}. A test class without a public static {@code main} counts as a failure (it would never run).
	 */
	public static int run(final List<String> pClassNames, final Map<String, List<String>> pArguments, final boolean pKeepGoing, final PrintStream pOut)
	{
		int passed = 0;
		int failed = 0;
		for (final String className : pClassNames)
		{
			final String simple = className.substring(Math.max(className.lastIndexOf('.'), className.lastIndexOf('$')) + 1);
			final List<String> given = pArguments.get(simple);
			final String[] args = given == null ? new String[0] : given.toArray(new String[0]);
			Throwable problem = null;
			try
			{
				final Method main = Class.forName(className).getMethod("main", String[].class);
				if (!Modifier.isStatic(main.getModifiers()))
				{
					throw new NoSuchMethodException("main is not static");
				}
				main.invoke(null, (Object) args);
			}
			catch (final InvocationTargetException ex)
			{
				problem = ex.getCause() == null ? ex : ex.getCause();
			}
			catch (final Throwable ex)
			{
				problem = ex;
			}
			if (problem == null)
			{
				passed++;
			}
			else
			{
				failed++;
				pOut.println("FAIL: " + className + ": " + problem);
				problem.printStackTrace(pOut);
				if (!pKeepGoing)
				{
					break;
				}
			}
		}
		pOut.println("TestRunner: " + passed + " passed, " + failed + " failed" + (failed > 0 && !pKeepGoing ? " (stopped at the first failure)" : "")
			+ ", " + pClassNames.size() + " test class(es) selected");
		return failed;
	}
}
