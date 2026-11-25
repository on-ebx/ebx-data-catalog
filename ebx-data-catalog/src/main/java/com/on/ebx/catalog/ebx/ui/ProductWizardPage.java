package com.on.ebx.catalog.ebx.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import com.on.ebx.catalog.ebx.ProductWizard;

/**
 * The HTML of the data product wizard, from plain values only (no EBX object), so that it renders from fixtures in
 * {@code ProductWizardPageTest}. The five steps are all in the page; {@code product-wizard.js} shows one at a time,
 * checks as the user types and keeps the posted fields ({@code ftpw*}) up to date. What the server refused comes back
 * in {@link Model#problems} and reopens the page on the first step concerned, with everything typed still there.
 */
final class ProductWizardPage
{
	private ProductWizardPage()
	{
	}

	/** One choice of a list: a domain (detail = its owner), a person, a tag (detail = its family), a platform (detail = its platform). */
	static final class Option
	{
		final String key;
		final String label;
		final String detail;

		Option(final String pKey, final String pLabel, final String pDetail)
		{
			this.key = pKey;
			this.label = pLabel == null || pLabel.isEmpty() ? pKey : pLabel;
			this.detail = pDetail == null ? "" : pDetail;
		}
	}

	/** One asset the product can be made of. */
	static final class AssetRow
	{
		String id = "";
		String name = "";
		String qualifiedName = "";
		String kind = "";
		String domain = "";
		String source = "";
		String sourceLabel = "";
		String platform = "";
		int trust;
	}

	static final class Model
	{
		Locale locale = Locale.ENGLISH;
		/** The EBX user the page is rendered for: written on the container, the page script keys its browser storage by it. */
		String user = "";
		ProductWizard.Draft draft = new ProductWizard.Draft();
		List<ProductWizard.Problem> problems = new ArrayList<ProductWizard.Problem>();
		/** Why the creation itself failed (EBX's message), when the checks had passed. */
		String failure;
		List<Option> domains = new ArrayList<Option>();
		List<Option> people = new ArrayList<Option>();
		List<Option> tags = new ArrayList<Option>();
		List<Option> platforms = new ArrayList<Option>();
		List<AssetRow> assets = new ArrayList<AssetRow>();
		/** What the asset list holds of the table, for the notice (audit D-06); null when not known. */
		ListWindow.View assetView;
		/** The server search the list was read with. */
		String assetQuery = "";
		/** The step to open on (0: the first, or the first refused one). */
		int step;
		Set<String> productCodes = new TreeSet<String>();
		boolean portsAvailable = true;
		String standardURI = "#";
		String explorerURI = "";
	}

	static String esc(final String pText)
	{
		return MarketplaceUserService.escape(pText).replace("'", "&#39;");
	}

	static String m(final Model pModel, final String pKey, final Object... pArgs)
	{
		return Messages.get(ProductWizardPage.class, pModel.locale, pKey, pArgs);
	}

	static String e(final Model pModel, final String pKey, final Object... pArgs)
	{
		return ProductWizardPage.esc(ProductWizardPage.m(pModel, pKey, pArgs));
	}

	// ------------------------------------------------------------------ the wizard

	static String render(final Model pModel)
	{
		final ProductWizard.Draft d = pModel.draft;
		int step = ProductWizard.STEP_IDENTITY;
		if (!pModel.problems.isEmpty()) step = pModel.problems.get(0).step;
		else if (pModel.failure != null) step = ProductWizard.STEP_REVIEW;
		else if (pModel.step > 0) step = pModel.step;
		final StringBuilder sb = new StringBuilder(16384);
		sb.append("<div class=\"ftmk ftpw\" id=\"ftpw\" data-step=\"").append(step).append("\" data-codes=\"").append(ProductWizardPage.esc(String.join(",", pModel.productCodes)))
			.append("\" data-origin=\"").append(ProductWizardPage.esc(com.on.ebx.catalog.core.CatalogPaths.DATA_PRODUCT.format() + FormHtml.NEW_ORIGIN))
			.append("\" data-origin-key=\"").append(FormHtml.ORIGIN_KEY).append("\"").append(BrowserStorage.attribute(pModel.user)).append(" data-explorer=\"").append(ProductWizardPage.esc(pModel.explorerURI))
			.append("\" data-standard=\"").append(ProductWizardPage.esc(pModel.standardURI)).append("\" data-messages=\"").append(ProductWizardPage.esc(ProductWizardPage.clientMessages(pModel))).append("\">");

		sb.append("<header class=\"ftpw-head\"><div><p class=\"ftpw-eyebrow\">").append(ProductWizardPage.e(pModel, "wizard.eyebrow")).append("</p><h1>").append(ProductWizardPage.e(pModel, "wizard.title"))
			.append("</h1><p>").append(ProductWizardPage.e(pModel, "wizard.intro")).append("</p></div>")
			.append("<button type=\"button\" class=\"ftmk-btn ftpw-standard\" id=\"ftpwStandard\" title=\"").append(ProductWizardPage.e(pModel, "wizard.standard.hint")).append("\">")
			.append(ProductWizardPage.e(pModel, "wizard.standard")).append("</button></header>");

		if (pModel.failure != null)
		{
			sb.append("<div class=\"ftmk-notice ftmk-notice-warn\" role=\"alert\">").append(ProductWizardPage.e(pModel, "wizard.failed", pModel.failure)).append("</div>");
		}
		else if (!pModel.problems.isEmpty())
		{
			sb.append("<div class=\"ftmk-notice ftmk-notice-warn\" role=\"alert\">").append(ProductWizardPage.e(pModel, "wizard.refused")).append("<ul>");
			for (final ProductWizard.Problem p : pModel.problems)
			{
				sb.append("<li>").append(ProductWizardPage.e(pModel, "wizard.step." + p.step)).append(" — ").append(ProductWizardPage.e(pModel, p.key)).append("</li>");
			}
			sb.append("</ul></div>");
		}

		sb.append("<div class=\"ftpw-body\"><ol class=\"ftpw-steps\">");
		for (int i = ProductWizard.STEP_IDENTITY; i <= ProductWizard.STEP_REVIEW; i++)
		{
			sb.append("<li data-step=\"").append(i).append("\"><button type=\"button\"><b>").append(i).append("</b><span>").append(ProductWizardPage.e(pModel, "wizard.step." + i))
				.append("</span><small>").append(ProductWizardPage.e(pModel, "wizard.step." + i + ".hint")).append("</small></button></li>");
		}
		sb.append("</ol><div class=\"ftpw-main\">");

		ProductWizardPage.identity(sb, pModel, d);
		ProductWizardPage.assets(sb, pModel, d);
		ProductWizardPage.ownership(sb, pModel, d);
		ProductWizardPage.channels(sb, pModel, d);
		ProductWizardPage.review(sb, pModel, d);

		sb.append("<footer class=\"ftpw-nav\"><button type=\"button\" class=\"ftmk-btn\" id=\"ftpwCancel\">").append(ProductWizardPage.e(pModel, "wizard.cancel")).append("</button><span class=\"ftpw-progress\" id=\"ftpwProgress\"></span>")
			.append("<button type=\"button\" class=\"ftmk-btn\" id=\"ftpwBack\">← ").append(ProductWizardPage.e(pModel, "wizard.back")).append("</button>")
			.append("<button type=\"button\" class=\"ftmk-btn ftmk-btn-primary\" id=\"ftpwNext\">").append(ProductWizardPage.e(pModel, "wizard.next")).append(" →</button>")
			.append("<button type=\"button\" class=\"ftmk-btn ftmk-btn-primary\" id=\"ftpwCreate\" hidden>").append(ProductWizardPage.e(pModel, "wizard.create")).append("</button></footer>");
		sb.append("</div></div>");

		// leaving for the standard form once something was typed: nothing is lost
		sb.append("<div class=\"ftmk-modal\" id=\"ftpwSwitch\" hidden><div class=\"ftmk-modal-box\" role=\"dialog\" aria-modal=\"true\" aria-labelledby=\"ftpwSwitchTitle\"><h3 id=\"ftpwSwitchTitle\">")
			.append(ProductWizardPage.e(pModel, "wizard.switch.title")).append("</h3><p class=\"ftmk-modal-hint\">").append(ProductWizardPage.e(pModel, "wizard.switch.text")).append("</p>")
			.append("<p class=\"ftmk-modal-hint ftpw-switch-missing\" id=\"ftpwSwitchMissing\" hidden>").append(ProductWizardPage.e(pModel, "wizard.switch.missing")).append("</p>")
			.append("<div class=\"ftmk-modal-actions ftpw-switch-actions\"><button type=\"button\" class=\"ftmk-btn\" id=\"ftpwSwitchStay\">").append(ProductWizardPage.e(pModel, "wizard.switch.stay")).append("</button>")
			.append("<button type=\"button\" class=\"ftmk-btn\" id=\"ftpwSwitchEmpty\">").append(ProductWizardPage.e(pModel, "wizard.switch.empty")).append("</button>")
			.append("<button type=\"button\" class=\"ftmk-btn ftmk-btn-primary\" id=\"ftpwSwitchKeep\">").append(ProductWizardPage.e(pModel, "wizard.switch.keep")).append("</button></div></div></div>");
		sb.append("<input type=\"hidden\" name=\"ftpwAfter\" id=\"ftpwAfter\" value=\"\"/>");
		sb.append("</div>");
		return sb.toString();
	}

	/** The texts the script shows, as one JSON object. */
	static String clientMessages(final Model pModel)
	{
		final Map<String, String> texts = new LinkedHashMap<String, String>();
		for (final String key : new String[] { "codeFree", "codeTaken", "codeInvalid", "required", "url", "selected", "noneSelected", "avgTrust", "noMatch", "progress", "nativeYes", "nativeNo", "none",
			"check.description", "check.owner", "check.assets", "check.domain", "check.trust", "check.channel", "check.sla", "publishBlocked", "portMissing", "lag", "portTo" })
		{
			texts.put(key, ProductWizardPage.m(pModel, "wizard.js." + key));
		}
		final StringBuilder json = new StringBuilder("{");
		for (final Map.Entry<String, String> t : texts.entrySet())
		{
			if (json.length() > 1) json.append(',');
			json.append('"').append(t.getKey()).append("\":\"").append(t.getValue().replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
		}
		return json.append('}').toString();
	}

	static boolean refused(final Model pModel, final String pField)
	{
		for (final ProductWizard.Problem p : pModel.problems) if (p.field.equals(pField)) return true;
		return false;
	}

	static void open(final StringBuilder pOut, final Model pModel, final int pStep)
	{
		pOut.append("<section class=\"ftpw-panel\" data-step=\"").append(pStep).append("\" hidden><h2>").append(ProductWizardPage.e(pModel, "wizard.step." + pStep + ".title")).append("</h2><p class=\"ftpw-lead\">")
			.append(ProductWizardPage.e(pModel, "wizard.step." + pStep + ".lead")).append("</p>");
	}

	/** A labelled field: label, optional "required" mark, the control, a hint, and the place of the live message. */
	static void field(final StringBuilder pOut, final Model pModel, final String pField, final boolean pRequired, final String pControl)
	{
		pOut.append("<div class=\"ftpw-field").append(ProductWizardPage.refused(pModel, pField) ? " ftpw-bad" : "").append("\" data-field=\"").append(pField).append("\"><label for=\"ftpw-").append(pField).append("\">")
			.append(ProductWizardPage.e(pModel, "wizard.field." + pField)).append(pRequired ? " <i>*</i>" : "").append("</label>").append(pControl)
			.append("<p class=\"ftpw-hint\">").append(ProductWizardPage.e(pModel, "wizard.field." + pField + ".hint")).append("</p><p class=\"ftpw-msg\" aria-live=\"polite\"></p></div>");
	}

	static String input(final String pField, final String pName, final String pValue, final int pMax, final String pExtra)
	{
		return "<input type=\"text\" id=\"ftpw-" + pField + "\" name=\"" + pName + "\" value=\"" + ProductWizardPage.esc(pValue) + "\" maxlength=\"" + pMax + "\" autocomplete=\"off\"" + pExtra + "/>";
	}

	static String select(final Model pModel, final String pField, final String pName, final List<Option> pOptions, final String pValue, final String pDetailAttribute)
	{
		final StringBuilder sb = new StringBuilder("<select id=\"ftpw-").append(pField).append("\" name=\"").append(pName).append("\"><option value=\"\">").append(ProductWizardPage.e(pModel, "wizard.choose")).append("</option>");
		for (final Option o : pOptions)
		{
			sb.append("<option value=\"").append(ProductWizardPage.esc(o.key)).append('"').append(o.key.equals(pValue) ? " selected" : "");
			if (pDetailAttribute != null) sb.append(' ').append(pDetailAttribute).append("=\"").append(ProductWizardPage.esc(o.detail)).append('"');
			sb.append('>').append(ProductWizardPage.esc(o.label)).append("</option>");
		}
		return sb.append("</select>").toString();
	}

	// ------------------------------------------------------------------ 1. identity

	static void identity(final StringBuilder pOut, final Model pModel, final ProductWizard.Draft pDraft)
	{
		ProductWizardPage.open(pOut, pModel, ProductWizard.STEP_IDENTITY);
		pOut.append("<div class=\"ftpw-grid\">");
		ProductWizardPage.field(pOut, pModel, "name", true, ProductWizardPage.input("name", "ftpwName", pDraft.name, 255, " autofocus"));
		ProductWizardPage.field(pOut, pModel, "code", true, ProductWizardPage.input("code", "ftpwCode", pDraft.code, ProductWizard.CODE_MAX, " spellcheck=\"false\""));
		pOut.append("</div>");
		ProductWizardPage.field(pOut, pModel, "domain", false, ProductWizardPage.select(pModel, "domain", "ftpwDomain", pModel.domains, pDraft.domain, "data-owner"));
		ProductWizardPage.field(pOut, pModel, "description", false, "<textarea id=\"ftpw-description\" name=\"ftpwDescription\" rows=\"5\" maxlength=\"4000\">" + ProductWizardPage.esc(pDraft.description)
			+ "</textarea><span class=\"ftpw-count\" id=\"ftpwDescriptionCount\"></span>");
		ProductWizardPage.field(pOut, pModel, "url", false, ProductWizardPage.input("url", "ftpwUrl", pDraft.url, 1000, " placeholder=\"https://\""));
		pOut.append("</section>");
	}

	// ------------------------------------------------------------------ 2. member assets

	static void assets(final StringBuilder pOut, final Model pModel, final ProductWizard.Draft pDraft)
	{
		ProductWizardPage.open(pOut, pModel, ProductWizard.STEP_ASSETS);
		final Map<String, String> sources = new LinkedHashMap<String, String>();
		for (final AssetRow a : pModel.assets) if (!a.source.isEmpty()) sources.put(a.source, a.sourceLabel.isEmpty() ? a.source : a.sourceLabel);
		pOut.append("<div class=\"ftpw-asset-tools\"><input type=\"search\" id=\"ftpwAssetSearch\" value=\"").append(ProductWizardPage.esc(pModel.assetQuery)).append("\" placeholder=\"").append(ProductWizardPage.e(pModel, "wizard.assets.search")).append("\" autocomplete=\"off\"/>")
			.append("<select id=\"ftpwAssetSource\"><option value=\"\">").append(ProductWizardPage.e(pModel, "wizard.assets.allSources")).append("</option>");
		for (final Map.Entry<String, String> s : sources.entrySet())
		{
			pOut.append("<option value=\"").append(ProductWizardPage.esc(s.getKey())).append("\">").append(ProductWizardPage.esc(s.getValue())).append("</option>");
		}
		pOut.append("</select><label class=\"ftpw-toggle\"><input type=\"checkbox\" id=\"ftpwAssetDomain\"/> ").append(ProductWizardPage.e(pModel, "wizard.assets.sameDomain")).append("</label>")
			.append("<label class=\"ftpw-toggle\"><input type=\"checkbox\" id=\"ftpwAssetChosen\"/> ").append(ProductWizardPage.e(pModel, "wizard.assets.onlySelected")).append("</label></div>");
		if (pModel.assetView != null)
		{
			// a list that holds part of the table says so, and offers the server search and a wider window (the page script posts them)
			pOut.append("<span hidden><input type=\"hidden\" name=\"ftwQuery\" id=\"ftwQuery\" value=\"").append(ProductWizardPage.esc(pModel.assetView.query)).append("\"/><input type=\"hidden\" name=\"ftwScope\" id=\"ftwScope\" value=\"\"/>")
				.append("<input type=\"hidden\" name=\"ftwLimit\" id=\"ftwLimit\" value=\"").append(pModel.assetView.limit).append("\"/></span>")
				.append(new FacetedPage(pModel.locale, pModel.user).windowNoticeHtml(pModel.assetView, ProductWizardPage.m(pModel, "explorer.assetsWord")));
		}
		pOut.append("<p class=\"ftpw-basket\" id=\"ftpwBasket\" aria-live=\"polite\"></p><div class=\"ftpw-assets").append(ProductWizardPage.refused(pModel, "assets") ? " ftpw-bad" : "").append("\" id=\"ftpwAssetList\">");
		for (final AssetRow a : pModel.assets)
		{
			final String level = a.trust >= 75 ? "high" : a.trust >= 50 ? "mid" : "low";
			pOut.append("<label class=\"ftpw-asset\" data-id=\"").append(ProductWizardPage.esc(a.id)).append("\" data-source=\"").append(ProductWizardPage.esc(a.source)).append("\" data-domain=\"").append(ProductWizardPage.esc(a.domain))
				.append("\" data-platform=\"").append(ProductWizardPage.esc(a.platform)).append("\" data-trust=\"").append(a.trust).append("\" data-text=\"")
				.append(ProductWizardPage.esc((a.name + " " + a.qualifiedName + " " + a.sourceLabel + " " + a.kind).toLowerCase(Locale.ENGLISH))).append("\"><input type=\"checkbox\" value=\"").append(ProductWizardPage.esc(a.id)).append('"')
				.append(pDraft.assets.contains(a.id) ? " checked" : "").append("/><span class=\"ftpw-asset-name\"><b>").append(ProductWizardPage.esc(a.name.isEmpty() ? a.qualifiedName : a.name)).append("</b><small>")
				.append(ProductWizardPage.esc(a.qualifiedName)).append("</small></span><span class=\"ftpw-asset-source\">").append(ProductWizardPage.esc(a.sourceLabel)).append("</span><span class=\"ftmk-kind\">")
				.append(ProductWizardPage.esc(a.kind)).append("</span><span class=\"ftmk-trust ftmk-trust-").append(level).append("\"><i></i>").append(a.trust).append("</span></label>");
		}
		pOut.append("<p class=\"ftmk-empty\" id=\"ftpwAssetEmpty\">").append(ProductWizardPage.e(pModel, pModel.assets.isEmpty() ? "wizard.assets.none" : "wizard.js.noMatch")).append("</p></div>")
			.append("<input type=\"hidden\" name=\"ftpwAssets\" id=\"ftpwAssets\" value=\"").append(ProductWizardPage.esc(com.on.ebx.catalog.ebx.ProductWizard.keyCsv(pDraft.assets))).append("\"/></section>");
	}

	// ------------------------------------------------------------------ 3. ownership and service level

	static void ownership(final StringBuilder pOut, final Model pModel, final ProductWizard.Draft pDraft)
	{
		ProductWizardPage.open(pOut, pModel, ProductWizard.STEP_OWNERSHIP);
		pOut.append("<div class=\"ftpw-grid\">");
		ProductWizardPage.field(pOut, pModel, "owner", false, ProductWizardPage.select(pModel, "owner", "ftpwOwner", pModel.people, pDraft.owner, null));
		ProductWizardPage.field(pOut, pModel, "technicalExpert", false, ProductWizardPage.select(pModel, "technicalExpert", "ftpwExpert", pModel.people, pDraft.technicalExpert, null));
		pOut.append("</div>");
		final StringBuilder refresh = new StringBuilder("<div class=\"ftpw-pills\" role=\"radiogroup\" id=\"ftpw-refreshFrequency\">");
		for (final String value : ProductWizard.REFRESH)
		{
			refresh.append("<label><input type=\"radio\" name=\"ftpwRefresh\" value=\"").append(value).append('"').append(value.equals(pDraft.refreshFrequency) ? " checked" : "").append("/><span>")
				.append(ProductWizardPage.e(pModel, "wizard.refresh." + value)).append("</span></label>");
		}
		ProductWizardPage.field(pOut, pModel, "refreshFrequency", false, refresh.append("</div>").toString());
		ProductWizardPage.field(pOut, pModel, "sla", false, ProductWizardPage.input("sla", "ftpwSla", pDraft.sla, 500, ""));
		// tags: one row of chips per family
		final Map<String, List<Option>> families = new LinkedHashMap<String, List<Option>>();
		for (final Option t : pModel.tags)
		{
			if (!families.containsKey(t.detail)) families.put(t.detail, new ArrayList<Option>());
			families.get(t.detail).add(t);
		}
		final StringBuilder tags = new StringBuilder("<div class=\"ftpw-tags\" id=\"ftpw-tags\">");
		for (final Map.Entry<String, List<Option>> family : families.entrySet())
		{
			tags.append("<div class=\"ftpw-tag-family\"><span>").append(ProductWizardPage.esc(family.getKey().isEmpty() ? ProductWizardPage.m(pModel, "wizard.tags.other") : family.getKey())).append("</span>");
			for (final Option t : family.getValue())
			{
				tags.append("<button type=\"button\" class=\"ftpw-tag").append(pDraft.tags.contains(t.key) ? " on" : "").append("\" data-tag=\"").append(ProductWizardPage.esc(t.key)).append("\" aria-pressed=\"")
					.append(pDraft.tags.contains(t.key)).append("\">").append(ProductWizardPage.esc(t.label)).append("</button>");
			}
			tags.append("</div>");
		}
		tags.append("</div><input type=\"hidden\" name=\"ftpwTags\" id=\"ftpwTags\" value=\"").append(ProductWizardPage.esc(String.join(",", pDraft.tags))).append("\"/>");
		ProductWizardPage.field(pOut, pModel, "tags", false, tags.toString());
		pOut.append("</section>");
	}

	// ------------------------------------------------------------------ 4. channels

	static void channels(final StringBuilder pOut, final Model pModel, final ProductWizard.Draft pDraft)
	{
		ProductWizardPage.open(pOut, pModel, ProductWizard.STEP_CHANNELS);
		if (!pModel.portsAvailable)
		{
			pOut.append("<p class=\"ftpw-hint\">").append(ProductWizardPage.e(pModel, "wizard.ports.unavailable")).append("</p></section>");
			return;
		}
		pOut.append("<div class=\"ftpw-channel\" id=\"ftpwNative\"><h3>").append(ProductWizardPage.e(pModel, "wizard.ports.native")).append("</h3><p id=\"ftpwNativeText\"></p></div>");
		pOut.append("<div class=\"ftpw-channel\"><label class=\"ftpw-toggle ftpw-channel-toggle\"><input type=\"checkbox\" name=\"ftpwPort\" id=\"ftpwPort\" value=\"1\"").append(pDraft.port ? " checked" : "").append("/> <b>")
			.append(ProductWizardPage.e(pModel, "wizard.ports.propose")).append("</b></label><p>").append(ProductWizardPage.e(pModel, "wizard.ports.propose.text")).append("</p><div class=\"ftpw-grid\" id=\"ftpwPortFields\">");
		ProductWizardPage.field(pOut, pModel, "portSource", true, ProductWizardPage.select(pModel, "portSource", "ftpwPortSource", pModel.platforms, pDraft.portSource, "data-platform"));
		ProductWizardPage.field(pOut, pModel, "portSchema", false, ProductWizardPage.input("portSchema", "ftpwPortSchema", pDraft.portSchema, 255, " spellcheck=\"false\""));
		ProductWizardPage.field(pOut, pModel, "portLag", false, "<input type=\"number\" min=\"1\" step=\"1\" id=\"ftpw-portLag\" name=\"ftpwPortLag\" value=\"" + ProductWizardPage.esc(pDraft.portLag) + "\"/>");
		pOut.append("</div></div></section>");
	}

	// ------------------------------------------------------------------ 5. review

	static void review(final StringBuilder pOut, final Model pModel, final ProductWizard.Draft pDraft)
	{
		ProductWizardPage.open(pOut, pModel, ProductWizard.STEP_REVIEW);
		pOut.append("<div class=\"ftpw-review\"><dl id=\"ftpwSummary\">");
		for (final String row : new String[] { "name", "code", "domain", "description", "assets", "owner", "technicalExpert", "refreshFrequency", "sla", "tags", "channels" })
		{
			pOut.append("<div data-row=\"").append(row).append("\"><dt>").append(ProductWizardPage.e(pModel, "wizard.field." + row)).append("</dt><dd></dd></div>");
		}
		pOut.append("</dl><aside><h3>").append(ProductWizardPage.e(pModel, "wizard.review.readiness")).append("</h3><ul class=\"ftpw-checks\" id=\"ftpwChecks\"></ul></aside></div>");
		pOut.append("<div class=\"ftpw-field").append(ProductWizardPage.refused(pModel, "status") ? " ftpw-bad" : "").append("\" data-field=\"status\"><label>").append(ProductWizardPage.e(pModel, "wizard.field.status"))
			.append("</label><div class=\"ftpw-status\">");
		for (final String status : new String[] { "DRAFT", "PUBLISHED" })
		{
			pOut.append("<label><input type=\"radio\" name=\"ftpwStatus\" value=\"").append(status).append('"').append(status.equals(pDraft.status) ? " checked" : "").append("/><span><b>")
				.append(ProductWizardPage.e(pModel, "wizard.status." + status)).append("</b><small>").append(ProductWizardPage.e(pModel, "wizard.status." + status + ".hint")).append("</small></span></label>");
		}
		pOut.append("</div><p class=\"ftpw-msg\" aria-live=\"polite\"></p></div></section>");
	}

	// ------------------------------------------------------------------ after the creation

	/** The page shown once the product exists: what was created, and where to go next. */
	static String created(final Locale pLocale, final String pName, final String pCode, final int pPorts, final String pRecordURI, final String pExplorerURI, final String pAgainURI, final boolean pOpenNow, final String pUser)
	{
		final Model model = new Model();
		model.locale = pLocale;
		model.user = pUser;
		final StringBuilder sb = new StringBuilder("<div class=\"ftmk ftpw ftpw-done\" id=\"ftpwDone\" data-origin-key=\"").append(FormHtml.ORIGIN_KEY).append("\"").append(BrowserStorage.attribute(pUser)).append(" data-origin=\"")
			.append(ProductWizardPage.esc(com.on.ebx.catalog.core.CatalogPaths.DATA_PRODUCT.format() + FormHtml.NEW_ORIGIN)).append("\" data-record-origin=\"")
			.append(ProductWizardPage.esc(com.on.ebx.catalog.core.CatalogPaths.DATA_PRODUCT.format() + "|" + pCode)).append("\" data-explorer=\"").append(ProductWizardPage.esc(pExplorerURI))
			.append("\" data-open-now=\"").append(pOpenNow).append("\"><div class=\"ftpw-done-box\"><p class=\"ftpw-done-mark\" aria-hidden=\"true\">✓</p><h1>")
			.append(ProductWizardPage.e(model, "wizard.done.title", pName)).append("</h1><p>").append(ProductWizardPage.e(model, pPorts == 0 ? "wizard.done.text" : "wizard.done.textPorts", pCode, Integer.valueOf(pPorts)))
			.append("</p><div class=\"ftpw-done-actions\"><a class=\"ftmk-btn ftmk-btn-primary\" id=\"ftpwOpen\" target=\"_top\" href=\"").append(ProductWizardPage.esc(pRecordURI)).append("\">")
			.append(ProductWizardPage.e(model, "wizard.done.open")).append("</a><a class=\"ftmk-btn\" id=\"ftpwToExplorer\" target=\"_top\" href=\"").append(ProductWizardPage.esc(pExplorerURI)).append("\">")
			.append(ProductWizardPage.e(model, "wizard.done.explorer")).append("</a><a class=\"ftmk-btn\" id=\"ftpwAgain\" target=\"_top\" href=\"").append(ProductWizardPage.esc(pAgainURI)).append("\">")
			.append(ProductWizardPage.e(model, "wizard.done.again")).append("</a></div><h2>").append(ProductWizardPage.e(model, "wizard.done.next")).append("</h2><ul><li>")
			.append(ProductWizardPage.e(model, "wizard.done.next.ports")).append("</li><li>").append(ProductWizardPage.e(model, "wizard.done.next.publish")).append("</li><li>")
			.append(ProductWizardPage.e(model, "wizard.done.next.access")).append("</li></ul></div></div>");
		return sb.toString();
	}
}
