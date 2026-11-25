package com.on.ebx.catalog.ebx.ui;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.Locale;

import com.on.ebx.catalog.core.CatalogVersion;
import com.on.ebx.catalog.ebx.EbxProduct;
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
 * "About": the product name, the version this build was stamped with (CatalogVersion), the ON EBX version it runs on and
 * the user guides served by the module (tools/build_help.py), in the session's language first. A "Copy" button puts one
 * line on the clipboard for a support request. Everything the page shows is pure data handed to {@link #render}.
 */
public final class AboutUserService implements UserService<TableViewEntitySelection>
{
	/** What the page shows; null fields are left out (the ON EBX line) or read "unknown". */
	static final class Info
	{
		final String version;
		final String commit;
		final String buildTime;
		final String ebx;

		Info(final String pVersion, final String pCommit, final String pBuildTime, final String pEbx)
		{
			this.version = pVersion;
			this.commit = pCommit;
			this.buildTime = pBuildTime;
			this.ebx = pEbx;
		}

		static Info current()
		{
			final CatalogVersion v = CatalogVersion.current();
			return new Info(v.version(), v.commit(), v.buildTime(), EbxProduct.version());
		}

		/** Audit D3-02 (1.4.2): the version says the build came from a tree with uncommitted changes. */
		boolean modified()
		{
			return CatalogVersion.modifiedTree(this.version);
		}

		boolean stamped()
		{
			return !CatalogVersion.UNKNOWN.equals(this.version);
		}
	}

	private static final DateTimeFormatter COPY_DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);

	@Override
	public void setupObjectContext(final UserServiceSetupObjectContext<TableViewEntitySelection> pContext, final UserServiceObjectContextBuilder pBuilder)
	{
		// nothing to keep: the page reads no record
	}

	@Override
	public void setupDisplay(final UserServiceSetupDisplayContext<TableViewEntitySelection> pContext, final UserServiceDisplayConfigurator pConfigurator)
	{
		final Locale locale = pContext.getSession().getLocale();
		pConfigurator.setTitle(Messages.get(AboutUserService.class, locale, "about.label"));
		pConfigurator.setContent(new UserServicePane()
		{
			@Override
			public void writePane(final UserServicePaneContext pPaneContext, final UserServicePaneWriter pWriter)
			{
				pWriter.add(ThemeTokens.style(pPaneContext));
				pWriter.add("<link rel=\"stylesheet\" href=\"" + CatalogHomeUserService.escape(pWriter.getURLForResource(ResourceType.STYLESHEET, "catalog/about.css")) + "?v=1\"/>");
				final Info info = Info.current();
				pWriter.add(AboutUserService.render(info, locale, ThemeTokens.queryValue(pPaneContext.getCurrentPerspective())));
				pWriter.addJS_cr(COPY_JS);
			}
		});
	}

	@Override
	public void validate(final UserServiceValidateContext<TableViewEntitySelection> pContext)
	{
		// read-only page
	}

	@Override
	public UserServiceEventOutcome processEventOutcome(final UserServiceProcessEventOutcomeContext<TableViewEntitySelection> pContext, final UserServiceEventOutcome pOutcome)
	{
		return pOutcome;
	}

	private static final String COPY_JS = "(function(){var b=document.getElementById('ftAboutCopy');if(!b)return;var s=document.getElementById('ftAboutCopyStatus');"
		+ "b.addEventListener('click',function(e){e.preventDefault();var t=b.getAttribute('data-copy')||'';"
		+ "function done(ok){if(s)s.textContent=ok?b.getAttribute('data-done'):b.getAttribute('data-failed');}"
		+ "function legacy(){try{var a=document.createElement('textarea');a.value=t;a.setAttribute('readonly','');a.style.position='fixed';a.style.opacity='0';"
		+ "document.body.appendChild(a);a.select();var ok=document.execCommand('copy');document.body.removeChild(a);done(ok);}catch(x){done(false);}}"
		+ "if(navigator.clipboard&&navigator.clipboard.writeText){navigator.clipboard.writeText(t).then(function(){done(true);},legacy);}else{legacy();}});})();";

	/** The page. Pure: the version info, the locale and the perspective's theme query value are its only inputs. */
	static String render(final Info pInfo, final Locale pLocale, final String pThemeQuery)
	{
		final java.util.function.Function<String, String> t = key -> CatalogHomeUserService.escape(Messages.get(AboutUserService.class, pLocale, "about." + key));
		final String unknown = t.apply("unknown");
		final String version = CatalogVersion.UNKNOWN.equals(pInfo.version) ? unknown : CatalogHomeUserService.escape(pInfo.version);
		final String commit = CatalogVersion.UNKNOWN.equals(pInfo.commit) ? unknown : CatalogHomeUserService.escape(pInfo.commit);
		final StringBuilder h = new StringBuilder("<main class=\"ft-about\" aria-label=\"" + t.apply("aria") + "\">");
		h.append("<header class=\"ft-about-hero\"><h1>").append(t.apply("product")).append("</h1><p>").append(t.apply("intro")).append("</p></header>");
		h.append("<section class=\"ft-about-card\" aria-labelledby=\"ftAboutVersion\"><h2 id=\"ftAboutVersion\">").append(t.apply("version.title")).append("</h2><dl class=\"ft-about-dl\">");
		h.append("<dt>").append(t.apply("version")).append("</dt><dd>").append(version).append("</dd>");
		h.append("<dt>").append(t.apply("commit")).append("</dt><dd>").append(commit).append("</dd>");
		h.append("<dt>").append(t.apply("built")).append("</dt><dd>").append(CatalogHomeUserService.escape(builtOn(pInfo.buildTime, pLocale))).append("</dd>");
		if (pInfo.ebx != null && !pInfo.ebx.trim().isEmpty())
		{
			h.append("<dt>").append(t.apply("ebx")).append("</dt><dd>").append(CatalogHomeUserService.escape(pInfo.ebx)).append("</dd>");
		}
		h.append("</dl>");
		if (!pInfo.stamped())
		{
			h.append("<p class=\"ft-about-note\" role=\"status\">").append(t.apply("unstamped")).append("</p>");
		}
		if (pInfo.modified())
		{
			h.append("<p class=\"ft-about-note\" role=\"status\">").append(t.apply("dirty")).append("</p>");
		}
		h.append("<p class=\"ft-about-copy\"><button type=\"button\" id=\"ftAboutCopy\" data-copy=\"").append(CatalogHomeUserService.escape(copyLine(pInfo)))
			.append("\" data-done=\"").append(t.apply("copy.done")).append("\" data-failed=\"").append(t.apply("copy.failed")).append("\">").append(t.apply("copy"))
			.append("</button> <span id=\"ftAboutCopyStatus\" role=\"status\" aria-live=\"polite\"></span></p></section>");
		h.append("<section class=\"ft-about-card\" aria-labelledby=\"ftAboutDocs\"><h2 id=\"ftAboutDocs\">").append(t.apply("docs.title")).append("</h2><p>").append(t.apply("docs.intro")).append("</p><ul>");
		for (final Locale language : guideOrder(pLocale))
		{
			final boolean fr = isFrench(language);
			h.append("<li><a href=\"").append(CatalogHomeUserService.escape(CatalogHomeUserService.helpUrl(language, pThemeQuery, pInfo.stamped() ? pInfo.version : "")))
				.append("\" target=\"_blank\" rel=\"noopener\" hreflang=\"").append(fr ? "fr" : "en").append("\">")
				.append(CatalogHomeUserService.escape(Messages.get(AboutUserService.class, pLocale, fr ? "about.guide.fr" : "about.guide.en"))).append("</a></li>");
		}
		h.append("</ul>");
		return h.append("</section></main>").toString();
	}

	/** The guides in the order they are listed: the session's language first, the other next to it. */
	static Locale[] guideOrder(final Locale pLocale)
	{
		return isFrench(pLocale) ? new Locale[] { Locale.FRENCH, Locale.ENGLISH } : new Locale[] { Locale.ENGLISH, Locale.FRENCH };
	}

	private static boolean isFrench(final Locale pLocale)
	{
		return pLocale != null && "fr".equals(pLocale.getLanguage());
	}

	/** The line for a support request: {@code ON EBX Data Catalog 1.1.0 (995cc10, built 2026-10-06 08:00 UTC)}; unknown parts are left out. */
	static String copyLine(final Info pInfo)
	{
		final StringBuilder out = new StringBuilder("ON EBX Data Catalog ").append(pInfo.version);
		final String built = copyDate(pInfo.buildTime);
		final boolean commit = !CatalogVersion.UNKNOWN.equals(pInfo.commit), date = !CatalogVersion.UNKNOWN.equals(pInfo.buildTime);
		if (commit || date)
		{
			out.append(" (");
			if (commit)
			{
				out.append(pInfo.commit);
			}
			if (date)
			{
				out.append(commit ? ", " : "").append("built ").append(built);
			}
			out.append(')');
		}
		return out.toString();
	}

	private static String copyDate(final String pBuildTime)
	{
		try
		{
			return AboutUserService.COPY_DATE.format(Instant.parse(pBuildTime));
		}
		catch (final RuntimeException e)
		{
			return pBuildTime;
		}
	}

	/** The build date-time in the reader's locale (UTC); the raw value when it is not an instant; "unknown" in the locale when there is none. */
	static String builtOn(final String pBuildTime, final Locale pLocale)
	{
		if (pBuildTime == null || CatalogVersion.UNKNOWN.equals(pBuildTime))
		{
			return Messages.get(AboutUserService.class, pLocale, "about.unknown");
		}
		try
		{
			return DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(pLocale == null ? Locale.ENGLISH : pLocale).withZone(ZoneOffset.UTC)
				.format(Instant.parse(pBuildTime)) + " UTC";
		}
		catch (final RuntimeException e)
		{
			return pBuildTime;
		}
	}
}
