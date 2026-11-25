package com.on.ebx.catalog.ebx.ui;

import com.orchestranetworks.service.Session;

/**
 * Server side of the rule "browser storage in a custom EBX screen is keyed by the EBX user". The browser side is
 * {@code user-storage.js} ({@code ftdcStore(user)}): every key a screen writes is {@code <prefix>:<user>[:<extra>]}, and
 * opening a screen deletes the module's keys that belong to another user. This class gives the screens what they need
 * to use it: the id of the user the page is rendered for, the helper text, and the JavaScript literal that carries the
 * id into a script.
 * <p>
 * Why: {@code sessionStorage} belongs to the browser tab and survives an EBX logout, {@code localStorage} survives the
 * browser; a key without the user hands one user's search, filters or return address to the next one who logs in there.
 */
final class BrowserStorage
{
	private BrowserStorage()
	{
	}

	/** The login of the session's user; empty when there is no user (then every key carries an empty user segment). */
	static String userId(final Session pSession)
	{
		if (pSession == null || pSession.getUserReference() == null)
		{
			return "";
		}
		final String id = pSession.getUserReference().getUserId();
		return id == null ? "" : id;
	}

	/** The helper {@code ftdcStore} (idempotent: a page may include it more than once). */
	static String script()
	{
		return ClasspathText.of(BrowserStorage.class, "user-storage.js");
	}

	/**
	 * The text to add first to a screen's scripts: the helper, then the opening of the user's store, which deletes the
	 * keys of the other users.
	 */
	static String open(final Session pSession)
	{
		return BrowserStorage.script() + "\n" + BrowserStorage.store(BrowserStorage.userId(pSession)) + ";";
	}

	/** The JavaScript expression {@code ftdcStore('<user>')}, the user written as a string literal that cannot leave a script block. */
	static String store(final String pUser)
	{
		return "ftdcStore(" + BrowserStorage.literal(pUser) + ")";
	}

	/** {@code pText} as a single-quoted JavaScript string literal, safe inside a {@code <script>} block and an HTML attribute. */
	static String literal(final String pText)
	{
		final String text = pText == null ? "" : pText;
		final StringBuilder out = new StringBuilder(text.length() + 2).append('\'');
		for (int i = 0; i < text.length(); i++)
		{
			final char c = text.charAt(i);
			switch (c)
			{
				case '\\':
					out.append("\\\\");
					break;
				case '\'':
					out.append("\\'");
					break;
				case '"':
					out.append("\\u0022");
					break;
				case '<':
					out.append("\\u003c");
					break;
				case '>':
					out.append("\\u003e");
					break;
				case '&':
					out.append("\\u0026");
					break;
				case '\n':
					out.append("\\n");
					break;
				case '\r':
					out.append("\\r");
					break;
				case ' ':
					out.append("\\u2028");
					break;
				case ' ':
					out.append("\\u2029");
					break;
				default:
					out.append(c);
			}
		}
		return out.append('\'').toString();
	}

	/** The attribute that carries the user id on a pane container: {@code  data-user="..."} (leading space). */
	static String attribute(final Session pSession)
	{
		return BrowserStorage.attribute(BrowserStorage.userId(pSession));
	}

	static String attribute(final String pUser)
	{
		return " data-user=\"" + FormHtml.esc(pUser) + "\"";
	}
}
