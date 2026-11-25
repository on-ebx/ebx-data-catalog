package com.on.ebx.catalog.ebx.ui;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import com.on.ebx.catalog.core.CatalogPaths.ProfileSnapshot;
import com.on.ebx.catalog.ebx.RawValues;
import com.orchestranetworks.ui.form.UIFormContext;
import com.orchestranetworks.ui.form.UIFormPane;
import com.orchestranetworks.ui.form.UIFormPaneWriter;

/** Audit D2-02: the column history a CONSUME reader gets has no statistics column; the form routes by the reader's right. */
public final class RawValuesFormTest
{
	public static void main(final String[] args) throws Exception
	{
		boolean full = false;
		for (final Object p : CatalogForm.SNAPSHOT_COLUMNS) full |= ProfileSnapshot.MIN_VALUE.equals(p);
		check(full, "the steward's history still lists minValue");
		for (final Object p : CatalogForm.SNAPSHOT_COLUMNS_NO_VALUES)
		{
			check(!RawValues.isRawValue((com.orchestranetworks.schema.Path) p), "the CONSUME history lists no raw value: " + p);
		}
		check(CatalogForm.SNAPSHOT_COLUMNS_NO_VALUES.length == CatalogForm.SNAPSHOT_COLUMNS.length - 3, "exactly min, max, mean removed");
		final UIFormPane steward = pane();
		final UIFormPane others = pane();
		check(CatalogForm.ByRight.choose(reader(false), steward, others) == others, "CONSUME gets the pane without values");
		check(CatalogForm.ByRight.choose(reader(true), steward, others) == steward, "STEWARD gets the full pane");
		// the overview panel filters on the same rule (reads the source: the record form cannot run without EBX)
		final String source = new String(Files.readAllBytes(new File(args.length > 0 ? args[0] : "src/main/java/com/on/ebx/catalog/ebx/ui/CatalogForm.java").toPath()), StandardCharsets.UTF_8);
		check(source.contains("RawValues.isRawValue(p) && !rawReader.mayReadValues()"), "the overview panel applies the rule");
		System.out.println("PASS: RawValuesFormTest");
	}

	private static UIFormPane pane()
	{
		return new UIFormPane()
		{
			@Override
			public void writePane(final UIFormPaneWriter pWriter, final UIFormContext pContext)
			{
				// never written here
			}
		};
	}

	private static RawValues.Reader reader(final boolean pMay)
	{
		return new RawValues.Reader()
		{
			@Override
			public boolean mayReadValues()
			{
				return pMay;
			}
		};
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
