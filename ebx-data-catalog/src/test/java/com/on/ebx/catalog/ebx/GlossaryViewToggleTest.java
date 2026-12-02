package com.on.ebx.catalog.ebx;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * The glossary page switches between its Card and Table views with the hidden attribute. A display rule of the page
 * (.ftg-layout is a grid, #ftg-more a block) wins over the browser's own [hidden] rule, so the page's stylesheet must
 * hide [hidden] itself, or the cards never go away and the table opens below them (seen on 2026-12-02). The path of
 * glossary.css is given as argument by tools/test_local.sh.
 */
public final class GlossaryViewToggleTest
{
	private GlossaryViewToggleTest()
	{
	}

	public static void main(final String[] pArgs) throws Exception
	{
		if (pArgs.length != 1) throw new IllegalStateException("usage: GlossaryViewToggleTest <glossary.css>");
		final String css = new String(Files.readAllBytes(new File(pArgs[0]).toPath()), StandardCharsets.UTF_8).replaceAll("\\s+", "");
		if (!css.contains(".ft-glossary[hidden]{display:none!important;}"))
		{
			throw new IllegalStateException("glossary.css does not hide [hidden] inside .ft-glossary: the Card / Table switch would show both views");
		}
	}
}
