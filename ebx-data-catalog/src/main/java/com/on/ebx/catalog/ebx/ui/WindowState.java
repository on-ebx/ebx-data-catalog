package com.on.ebx.catalog.ebx.ui;

import java.util.List;

import com.orchestranetworks.userservice.UserServiceEventContext;

/**
 * Audit D-05 / D-06: what a user asked of a screen that shows a window of a large table: the words searched on the server, the
 * limit, and a scope handed over by another screen ("the assets of this source"). Kept by the service between two renderings and
 * changed only by the posted values of the hidden submit button ({@link FacetedPage#WINDOW_SUBMIT_ID}).
 */
final class WindowState
{
	/** Posted scope: {@code kind:value}, e.g. {@code source:SNOW_DEMO}. */
	static final String SCOPE_SEPARATOR = ":";

	final int window = ListWindow.window();
	final int max = ListWindow.max();
	String query = "";
	String scope = "";
	int limit = ListWindow.window();

	/** Reads the posted values; the limit goes back to the first window when a new search or scope is posted. */
	void read(final UserServiceEventContext pContext)
	{
		final String q = ListWindow.normalise(pContext.getParameter("ftwQuery"));
		final String sc = WindowState.cleanScope(pContext.getParameter("ftwScope"));
		final String requested = pContext.getParameter("ftwLimit");
		this.limit = q.equals(this.query) && sc.equals(this.scope) ? ListWindow.limit(requested, this.window, this.max) : this.window;
		this.query = q;
		this.scope = sc;
	}

	/** The scope as posted, kept when it has the shape {@code kind:value} (the value is quoted wherever it is used). Pure. */
	static String cleanScope(final String pScope)
	{
		if (pScope == null) return "";
		final String s = pScope.trim();
		return s.matches("[a-z]{1,12}:[^\\r\\n]{1,200}") ? s : "";
	}

	/** The kind of a scope ({@code source}), or empty. */
	String scopeKind()
	{
		final int i = this.scope.indexOf(WindowState.SCOPE_SEPARATOR);
		return i < 0 ? "" : this.scope.substring(0, i);
	}

	String scopeValue()
	{
		final int i = this.scope.indexOf(WindowState.SCOPE_SEPARATOR);
		return i < 0 ? "" : this.scope.substring(i + 1);
	}

	List<String> words()
	{
		return ListWindow.words(this.query);
	}

	ListWindow.View view(final int pShown, final long pTotal)
	{
		return new ListWindow.View(this.limit, this.max, this.window, pShown, pTotal, this.query, this.scope.isEmpty() ? "" : this.scopeValue());
	}
}
