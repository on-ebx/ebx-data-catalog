package com.on.ebx.catalog.ebx.ui;

/** Audit D-30: the packaged scripts of the lineage screens are read once. */
public final class ClasspathTextTest
{
	public static void main(final String[] args)
	{
		final String journey = ClasspathText.of(LineageJourneyPane.class, "journey.js");
		check(journey.length() > 1000 && journey.indexOf('�') < 0, "journey.js is read as UTF-8 text");
		check(ClasspathText.of(LineageJourneyPane.class, "journey.js") == journey, "the second render gets the same text, not a new read");
		final String direct = ClasspathText.of(DirectLineageGraph.class, "direct-lineage.js");
		check(direct.length() > 100 && direct != journey, "direct-lineage.js is another entry");
		check(ClasspathText.of(DirectLineageGraph.class, "direct-lineage.js") == direct, "and cached too");
		for (int i = 0; i < 2; i++)
		{
			try
			{
				ClasspathText.of(LineageJourneyPane.class, "absent.js");
				throw new AssertionError("a missing resource must fail");
			}
			catch (final IllegalStateException expected)
			{
				check(expected.getMessage().contains("absent.js"), "the failure names the resource, every time (not cached)");
			}
		}
		System.out.println("PASS: ClasspathTextTest");
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
