package com.on.ebx.catalog;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import com.on.ebx.catalog.TestRunner;

/** Audit D2-16: the runner counts a failing test, stops at the first one, passes arguments, and flags a class with no main. */
public final class TestRunnerTest
{
	/** A test that passes. */
	public static final class PassingFixtureTest
	{
		public static void main(final String[] pArgs)
		{
			// nothing to check
		}
	}

	/** A test that fails the way every test of the module does: it throws. */
	public static final class FailingFixtureTest
	{
		public static void main(final String[] pArgs)
		{
			throw new AssertionError("fixture failure");
		}
	}

	/** A test that fails unless its argument arrives. */
	public static final class ArgumentFixtureTest
	{
		public static void main(final String[] pArgs)
		{
			if (pArgs.length != 2 || !"a".equals(pArgs[0]) || !"b".equals(pArgs[1]))
			{
				throw new AssertionError("arguments not passed: " + Arrays.toString(pArgs));
			}
		}
	}

	/** A test class that has no main: it would never run, so it fails. */
	public static final class NoMainFixtureTest
	{
	}

	private static final String P = "com.on.ebx.catalog.TestRunnerTest$";

	private static int run(final boolean pKeepGoing, final Map<String, List<String>> pArgs, final StringBuilder pOutput, final String... pNames)
	{
		final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		final int failures = TestRunner.run(Arrays.asList(pNames), pArgs, pKeepGoing, new PrintStream(bytes));
		pOutput.append(bytes.toString());
		return failures;
	}

	public static void main(final String[] pArgs)
	{
		final Map<String, List<String>> none = Collections.<String, List<String>> emptyMap();
		StringBuilder out = new StringBuilder();
		TestRunnerTest.check(TestRunnerTest.run(false, none, out, P + "PassingFixtureTest") == 0, "a passing test counts no failure");
		out = new StringBuilder();
		TestRunnerTest.check(TestRunnerTest.run(false, none, out, P + "PassingFixtureTest", P + "FailingFixtureTest") == 1, "a failing test is detected");
		TestRunnerTest.check(out.toString().contains("FAIL: " + P + "FailingFixtureTest"), "the failing class is named: " + out);
		out = new StringBuilder();
		TestRunnerTest.check(TestRunnerTest.run(false, none, out, P + "FailingFixtureTest", P + "NoMainFixtureTest") == 1, "stops at the first failure");
		out = new StringBuilder();
		TestRunnerTest.check(TestRunnerTest.run(true, none, out, P + "FailingFixtureTest", P + "NoMainFixtureTest") == 2, "keep-going runs them all");
		out = new StringBuilder();
		TestRunnerTest.check(TestRunnerTest.run(false, none, out, P + "NoMainFixtureTest") == 1, "a class with no main is a failure");
		out = new StringBuilder();
		final Map<String, List<String>> given = Collections.singletonMap("ArgumentFixtureTest", Arrays.asList("a", "b"));
		TestRunnerTest.check(TestRunnerTest.run(false, given, out, P + "ArgumentFixtureTest") == 0, "SimpleName=argument reaches main in order: " + out);
		System.out.println("PASS: test runner (failure detected, first-failure stop, arguments, missing main)");
	}

	private static void check(final boolean pOk, final String pMessage)
	{
		if (!pOk)
		{
			throw new AssertionError(pMessage);
		}
	}
}
