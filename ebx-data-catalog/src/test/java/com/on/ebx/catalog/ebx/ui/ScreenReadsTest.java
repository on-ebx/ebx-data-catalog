package com.on.ebx.catalog.ebx.ui;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Audit D-09, "one reader that respects rights everywhere": every table request a screen of the catalog builds runs under
 * the session of the person it is shown to, so that EBX leaves out the records their permissions hide. Read from the
 * sources (argument: the folder of the screens): a {@code createRequest()} must set the session within the same statement
 * or the next two lines, and a call of the bounded readers ({@link ExplorerReads}) must not pass a null session. The two
 * documented exceptions are named below with their reason.
 */
public final class ScreenReadsTest
{
	/** File -> why it may build a request without the session. */
	private static final Map<String, String> EXCEPTIONS = new HashMap<String, String>();
	static
	{
		ScreenReadsTest.EXCEPTIONS.put("ExplorerReads.java", "the helper itself: it sets the session it is given");
		ScreenReadsTest.EXCEPTIONS.put("LineageNeighbors.java", "filters each edge and each end with the caller's SessionPermissions (audit D-10), record by record");
	}

	private ScreenReadsTest()
	{
	}

	public static void main(final String[] pArgs) throws Exception
	{
		final File folder = new File(pArgs.length > 0 ? pArgs[0] : "ebx-data-catalog/src/main/java/com/on/ebx/catalog/ebx/ui");
		final File[] sources = folder.listFiles();
		ScreenReadsTest.check(sources != null && sources.length > 30, "the screens were found in " + folder);
		final Pattern reader = Pattern.compile("ExplorerReads\\.(page|size|whereIn|assetSearch|of)\\(");
		int requests = 0, reads = 0;
		for (final File source : sources)
		{
			if (!source.getName().endsWith(".java"))
			{
				continue;
			}
			final String text = new String(Files.readAllBytes(source.toPath()), StandardCharsets.UTF_8);
			final List<String> lines = Arrays.asList(text.split("\n", -1));
			for (int i = 0; i < lines.size(); i++)
			{
				if (!lines.get(i).contains(".createRequest()") || ScreenReadsTest.EXCEPTIONS.containsKey(source.getName()))
				{
					continue;
				}
				requests++;
				final String window = lines.get(i) + (i + 1 < lines.size() ? lines.get(i + 1) : "") + (i + 2 < lines.size() ? lines.get(i + 2) : "");
				ScreenReadsTest.check(window.contains("setSession("), source.getName() + ":" + (i + 1) + " builds a request without the reader's session: " + lines.get(i).trim());
			}
			if (source.getName().equals("ExplorerReads.java"))
			{
				continue;
			}
			final Matcher call = reader.matcher(text);
			while (call.find())
			{
				reads++;
				final String last = ScreenReadsTest.lastArgument(text, call.end());
				ScreenReadsTest.check(!"null".equals(last), source.getName() + " reads with ExplorerReads." + call.group(1) + " and a null session");
			}
		}
		ScreenReadsTest.check(reads > 20, "the bounded reads were found: " + reads);
		System.out.println("PASS: screen reads run under the reader's session (" + requests + " requests, " + reads + " bounded reads; exceptions: " + ScreenReadsTest.EXCEPTIONS.keySet() + ")");
	}

	/** The last argument of the call whose opening parenthesis ends at {@code pFrom}, trimmed. */
	static String lastArgument(final String pText, final int pFrom)
	{
		int depth = 1;
		int start = pFrom;
		for (int i = pFrom; i < pText.length(); i++)
		{
			final char c = pText.charAt(i);
			if (c == '(')
			{
				depth++;
			}
			else if (c == ')')
			{
				depth--;
				if (depth == 0)
				{
					return pText.substring(start, i).trim();
				}
			}
			else if (c == ',' && depth == 1)
			{
				start = i + 1;
			}
		}
		return "";
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition) throw new AssertionError(pMessage);
	}
}
