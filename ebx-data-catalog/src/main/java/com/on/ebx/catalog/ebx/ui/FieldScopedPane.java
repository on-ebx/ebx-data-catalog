package com.on.ebx.catalog.ebx.ui;

import com.on.ebx.catalog.ebx.FieldAccess;
import com.orchestranetworks.ui.form.UIFormContext;
import com.orchestranetworks.ui.form.UIFormPane;
import com.orchestranetworks.ui.form.UIFormPaneWriter;

/**
 * Rule of 2026-10-14 (second pass): a pane of the catalog's record form written with the field layer of the reader installed
 * ({@link FieldAccess#open}), so that every value it reads through {@code FormHtml.value / str / text / display}, every
 * linked record ({@code FormHtml.linked}) and every person name ({@code People.name}) honours the fields and records EBX hides
 * from that reader, on the dataset and on each record. {@link CatalogForm} wraps every pane it adds (overview, tabs).
 */
final class FieldScopedPane implements UIFormPane
{
	final UIFormPane pane;

	private FieldScopedPane(final UIFormPane pPane)
	{
		this.pane = pPane;
	}

	/** {@code pPane} written under the reader's field layer (a pane already wrapped is returned as is). */
	static UIFormPane of(final UIFormPane pPane)
	{
		return pPane == null || pPane instanceof FieldScopedPane ? pPane : new FieldScopedPane(pPane);
	}

	@Override
	public void writePane(final UIFormPaneWriter pWriter, final UIFormContext pContext)
	{
		try (FieldAccess.Scope scope = FieldAccess.open(pContext.getSession()))
		{
			this.pane.writePane(pWriter, pContext);
		}
	}

	@Override
	public boolean isPaddingEnabled()
	{
		return this.pane.isPaddingEnabled();
	}
}
