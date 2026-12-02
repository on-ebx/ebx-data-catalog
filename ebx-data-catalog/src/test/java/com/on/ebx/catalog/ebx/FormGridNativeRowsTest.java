package com.on.ebx.catalog.ebx;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * The record form of the catalog (CatalogForm) puts its panels in a two-column grid. A panel of native EBX rows
 * (label, editor, the trailing cell EBX adds) needs about 640 px: in a half column inside a perspective its editors ran
 * past the panel and over the next one (data quality rule form, seen on 2026-12-02). Such a panel carries the class
 * ftdc-native, and record-form.css gives it the whole width while the grid is too narrow for two of them. Given its
 * files by tools/test_local.sh: record-form.css, CatalogForm.java, and tag-review.css (the glossary review's filter bar,
 * whose third select ran past the page the same way).
 */
public final class FormGridNativeRowsTest
{
	private FormGridNativeRowsTest()
	{
	}

	public static void main(final String[] pArgs) throws Exception
	{
		if (pArgs.length != 3) throw new IllegalStateException("usage: FormGridNativeRowsTest <record-form.css> <CatalogForm.java> <tag-review.css>");
		for (final String file : pArgs) check(file);
	}

	private static void check(final String pFile) throws Exception
	{
		final String text = new String(Files.readAllBytes(new File(pFile).toPath()), StandardCharsets.UTF_8);
		if (pFile.endsWith("tag-review.css"))
		{
			final String css = text.replaceAll("\\s+", "");
			if (!css.contains(".ftrv-toolbar.ftgr-filters{grid-template-columns:repeat(3,minmax(0,1fr))auto;"))
			{
				throw new IllegalStateException("tag-review.css: the glossary review filters are back in the three-cell toolbar grid: the third select runs past the page");
			}
			return;
		}
		if (pFile.endsWith(".css"))
		{
			final String css = text.replaceAll("\\s+", "");
			if (!css.contains(".ftdc-grid{container-type:inline-size}"))
			{
				throw new IllegalStateException("record-form.css: .ftdc-grid is not a size container, the native panels cannot follow its width");
			}
			if (!css.matches("(?s).*@container\\(max-width:(1[3-9]\\d\\d)px\\)\\{\\.ftdc-native\\{grid-column:1/-1\\}\\}.*"))
			{
				throw new IllegalStateException("record-form.css: no container rule giving .ftdc-native the whole width below about 1,300 px");
			}
			return;
		}
		if (!text.contains("<section class=\\\"ftdc-panel ftdc-native"))
		{
			throw new IllegalStateException("CatalogForm.java: the panel of native rows is not marked ftdc-native");
		}
		if (text.contains("ftdc-ro ftdc-native") || text.contains("ftdc-native ftdc-ro"))
		{
			throw new IllegalStateException("CatalogForm.java: a text panel (ftdc-ro) is marked ftdc-native: it fits a half column and must keep it");
		}
	}
}
