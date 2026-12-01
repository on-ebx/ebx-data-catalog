package com.on.ebx.catalog.ebx.ui;

import com.orchestranetworks.ui.ResourceType;
import com.orchestranetworks.ui.selection.TableViewEntitySelection;
import com.orchestranetworks.userservice.UserService;
import com.orchestranetworks.userservice.UserServiceDisplayConfigurator;
import com.orchestranetworks.userservice.UserServiceEventOutcome;
import com.orchestranetworks.userservice.UserServiceObjectContextBuilder;
import com.orchestranetworks.userservice.UserServicePane;
import com.orchestranetworks.userservice.UserServicePaneContext;
import com.orchestranetworks.userservice.UserServicePaneWriter;
import com.orchestranetworks.userservice.UserServiceProcessEventOutcomeContext;
import com.orchestranetworks.userservice.UserServiceSetupDisplayContext;
import com.orchestranetworks.userservice.UserServiceSetupObjectContext;
import com.orchestranetworks.userservice.UserServiceValidateContext;

/**
 * dq9: the catalog search page and the personal dashboard. The page holds no data of its own: it calls the catalog REST
 * routes {@code /v1/search}, {@code /v1/searches} and {@code /v1/dashboard} with the session of the user, so every
 * result respects the user's permissions.
 * <p>
 * Second review of #18 (2026-12-01): no text is written here or in {@code find.js} any more. The page's own texts are the keys
 * {@code find.*} of the bundles, read in the session's language; the script receives the keys {@code find.js.*} as one JSON object.
 */
public final class CatalogFindUserService implements UserService<TableViewEntitySelection>
{
	private final boolean dashboard;

	public CatalogFindUserService(final boolean pDashboard)
	{
		this.dashboard = pDashboard;
	}

	@Override
	public void setupObjectContext(final UserServiceSetupObjectContext<TableViewEntitySelection> pContext, final UserServiceObjectContextBuilder pBuilder)
	{
		// no object context: the page reads through the REST routes
	}

	/** The reader's language (second review of #18): every text of the two pages comes from the bundles, {@code find.*}. */
	private java.util.Locale locale = java.util.Locale.ENGLISH;

	/** A text of the bundles in the reader's language, as is. */
	private String m(final String pKey)
	{
		return Messages.get(CatalogFindUserService.class, this.locale, pKey);
	}

	/** The same, escaped for HTML: element content or a double-quoted attribute. */
	private String t(final String pKey)
	{
		return FormHtml.esc(this.m(pKey));
	}

	private String option(final String pValue, final String pKey)
	{
		return "<option value=\"" + pValue + "\">" + this.t(pKey) + "</option>";
	}

	@Override
	public void setupDisplay(final UserServiceSetupDisplayContext<TableViewEntitySelection> pContext, final UserServiceDisplayConfigurator pDisplay)
	{
		if (pContext.getSession() != null && pContext.getSession().getLocale() != null)
		{
			this.locale = pContext.getSession().getLocale();
		}
		pDisplay.setTitle(this.dashboard ? this.m("find.dashboard.title") : this.m("find.title"));
		pDisplay.setContent(new UserServicePane()
		{
			@Override
			public void writePane(final UserServicePaneContext pPaneContext, final UserServicePaneWriter pWriter)
			{
				CatalogFindUserService.this.write(pWriter);
			}
		});
	}

	void write(final UserServicePaneWriter pWriter)
	{
		pWriter.add("<link rel=\"stylesheet\" href=\"" + FormHtml.esc(pWriter.getURLForResource(ResourceType.STYLESHEET, "catalog/find.css")) + "?v=3\"/>");
		pWriter.add("<div class=\"ftf\">");
		if (this.dashboard)
		{
			pWriter.add("<h2>" + this.t("find.dashboard.title") + "</h2><div class=\"ftf-sub\">" + this.t("find.dashboard.lead") + "</div>");
			pWriter.add("<div id=\"ftfMsg\" class=\"ftf-msg\"></div><div id=\"ftfDash\" class=\"ftf-dash\"></div>");
			pWriter.add("<div class=\"ftf-add\"><b>" + this.t("find.dashboard.add") + "</b><input id=\"ftfWTitle\" type=\"text\" placeholder=\"" + this.t("find.dashboard.add.title")
				+ "\" style=\"padding:8px;border:1px solid #d1d5db;border-radius:8px\"/>"
				+ "<select id=\"ftfWKind\">" + this.option("COUNT", "find.dashboard.kind.COUNT") + this.option("LIST", "find.dashboard.kind.LIST")
				+ this.option("BREAKDOWN", "find.dashboard.kind.BREAKDOWN") + this.option("DQ", "find.dashboard.kind.DQ") + this.option("PENDING", "find.dashboard.kind.PENDING") + "</select>"
				+ "<select id=\"ftfWSearch\"></select><select id=\"ftfWBy\">" + this.option("kind", "find.dashboard.by.kind") + this.option("domain", "find.dashboard.by.domain")
				+ this.option("source", "find.dashboard.by.source") + this.option("sensitivity", "find.dashboard.by.sensitivity") + this.option("dqStatus", "find.dashboard.by.dqStatus")
				+ this.option("certified", "find.dashboard.by.certified") + "</select><select id=\"ftfWWidth\">" + this.option("1", "find.dashboard.width.1")
				+ this.option("2", "find.dashboard.width.2") + this.option("3", "find.dashboard.width.3") + "</select><button id=\"ftfWAdd\">" + this.t("find.dashboard.add.button")
				+ "</button></div>");
		}
		else
		{
			pWriter.add("<h2>" + this.t("find.title") + "</h2><div class=\"ftf-sub\">" + this.t("find.lead") + "</div>");
			// the placeholder and the examples in <code> are query syntax, the same in every language
			pWriter.add("<div class=\"ftf-row\"><input id=\"ftfQ\" type=\"search\" placeholder=\"customer kind:table sensitivity:confidential -tag:PII\"/>"
				+ "<button id=\"ftfGo\">" + this.t("find.search") + "</button></div>");
			pWriter.add("<div class=\"ftf-help\"><b>" + this.t("find.help.words") + "</b> <code>customer</code> <code>\"legal entity\"</code> (" + this.t("find.help.words.hint") + ") &middot; "
				+ "<b>" + this.t("find.help.fields") + "</b> <code>kind:table</code> <code>domain:Finance</code> <code>source:Snowflake</code> <code>owner:Martin</code> <code>steward:Martin</code> "
				+ "<code>sensitivity:confidential</code> <code>tag:PII</code> <code>status:active</code> &middot; <b>" + this.t("find.help.glossary") + "</b> <code>term:Company</code> "
				+ "<code>cde:yes</code> <code>column:email</code> &middot; <b>" + this.t("find.help.lineage") + "</b> <code>upstream:Companies</code> <code>downstream:Companies</code> "
				+ "<code>lineage:Companies</code> &middot; <b>" + this.t("find.help.trust") + "</b> <code>certified:yes</code> <code>trust&gt;=70</code> <code>dq:bad</code> "
				+ "<code>dq&lt;85</code> <code>gate:block</code> <code>approval:pending</code> &middot; <b>" + this.t("find.help.dates") + "</b> <code>updated&gt;2026-11-01</code> "
				+ "<code>seen&lt;2026-10-01</code> &middot; <b>" + this.t("find.help.attributes") + "</b> <code>attr.region=EU</code> &middot; <b>" + this.t("find.help.not")
				+ "</b> <code>-tag:PII</code></div>");
			pWriter.add("<div class=\"ftf-cols\"><div><div id=\"ftfMsg\" class=\"ftf-msg\"></div><div id=\"ftfOut\"></div></div>");
			pWriter.add("<aside><h3>" + this.t("find.saved.title") + "</h3><ul id=\"ftfSaved\" class=\"ftf-saved\"></ul>"
				+ "<div class=\"ftf-row\"><input id=\"ftfName\" type=\"text\" placeholder=\"" + this.t("find.saved.name") + "\"/></div>"
				+ "<label><input id=\"ftfShared\" type=\"checkbox\"/> " + this.t("find.saved.share") + "</label> <button id=\"ftfSave\" class=\"ftf-btn ghost\">" + this.t("find.saved.save")
				+ "</button></aside></div>");
		}
		pWriter.add("</div>");
		pWriter.add("<script src=\"" + FormHtml.esc(pWriter.getURLForResource(ResourceType.JSCRIPT, "catalog/find.js")) + "?v=3\"></script>");
		// the texts the script shows (find.js.*) as one JSON object, safe inside a script element, and the language its numbers are written in
		final String texts = Messages.dictionary(CatalogFindUserService.class, this.locale, "find.js.");
		final String language = this.locale.toLanguageTag().replaceAll("[^A-Za-z0-9-]", "");
		pWriter.addJS_cr("(function w(n){if(window.ftFindInit){window.ftFindInit('" + (this.dashboard ? "dashboard" : "search") + "',''," + texts + ",'" + language
			+ "');}else if(n<100){setTimeout(function(){w(n+1);},50);}})(0);");
	}

	@Override
	public void validate(final UserServiceValidateContext<TableViewEntitySelection> pContext)
	{
	}

	@Override
	public UserServiceEventOutcome processEventOutcome(final UserServiceProcessEventOutcomeContext<TableViewEntitySelection> pContext,
		final UserServiceEventOutcome pOutcome)
	{
		return pOutcome;
	}
}
