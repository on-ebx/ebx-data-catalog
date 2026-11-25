package com.on.ebx.catalog.ebx.ui;

import java.util.List;
import java.util.Locale;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.Request;
import com.orchestranetworks.ui.form.UIFormContext;
import com.orchestranetworks.ui.form.UIFormPane;
import com.orchestranetworks.ui.form.UIFormPaneWriter;
import com.on.ebx.catalog.core.ContextPaths;

/**
 * Top band of a data product's form (2026-10-01): whether its usage guidance exists and was checked by the
 * owner, a button asking the language model for a first draft (written as DRAFT only when the product has
 * none: {@code POST /rest/v1/products/{code}/usage/draft}), and the ODCS data contract of each output port
 * ({@code GET /rest/v1/ports/{id}/contract}).
 */
final class UsagePane implements UIFormPane
{
	@Override
	public void writePane(final UIFormPaneWriter pWriter, final UIFormContext pContext)
	{
		pWriter.add(ThemeTokens.style(pContext)); // audit D-26: the colours of the perspective that displays the screen
		final Adaptation product = pContext.getCurrentRecord();
		if (product == null || pContext.isCreatingRecord() || product.getSchemaNode().getNode(CatalogPaths.DataProduct.USAGE_QUESTIONS) == null)
		{
			return;
		}
		final Locale locale = pContext.getLocale();
		final Object questions = FormHtml.value(product, CatalogPaths.DataProduct.USAGE_QUESTIONS);
		final String limits = FormHtml.str(product, CatalogPaths.DataProduct.USAGE_LIMITATIONS);
		final boolean empty = !(questions instanceof List && !((List<?>) questions).isEmpty()) && (limits == null || limits.trim().isEmpty());
		final String status = empty ? "NONE" : "APPROVED".equals(FormHtml.str(product, CatalogPaths.DataProduct.USAGE_STATUS)) ? "APPROVED" : "DRAFT";
		final String code = product.getOccurrencePrimaryKey().format();
		pWriter.add("<div class=\"ftdc-related ftdc-usage\" data-usage=\"").add(UsagePane.esc(code)).add("\"><p><b>")
			.add(UsagePane.esc(UsagePane.text(locale, "usage.title"))).add("</b> ")
			.add(FormHtml.chip("ftdc-v-usage-" + status.toLowerCase(Locale.ENGLISH), UsagePane.text(locale, "usage.status." + status))).add("</p>");
		// The draft is a language-model call: offered to those the REST route will answer (TagReviews.canAskModelForProduct).
		if (empty && com.on.ebx.catalog.ebx.CatalogRights.has(pContext.getSession(), com.on.ebx.catalog.ebx.CatalogRights.pane(com.on.ebx.catalog.ebx.CatalogRights.PANE_USAGE_DRAFT))
			&& com.on.ebx.catalog.ebx.TagReviews.canAskModelForProduct(product, pContext.getSession()))
		{
			pWriter.add("<button type=\"button\" class=\"ftdc-btn\" data-usage-draft=\"").add(UsagePane.esc(code)).add("\">")
				.add(UsagePane.esc(UsagePane.text(locale, "usage.draft"))).add("</button> <button type=\"button\" class=\"ftdc-btn\" data-usage-cancel hidden>")
				.add(UsagePane.esc(UsagePane.text(locale, "usage.js.cancel"))).add("</button> <span class=\"ftdc-hint\" data-usage-notice role=\"status\" aria-live=\"polite\">")
				.add(UsagePane.esc(UsagePane.text(locale, "usage.draft.help"))).add("</span>");
		}
		else if ("DRAFT".equals(status))
		{
			pWriter.add("<span class=\"ftdc-hint\">").add(UsagePane.esc(UsagePane.text(locale, "usage.check"))).add("</span>");
		}
		final Request ports = product.getContainer().getTable(CatalogPaths.OUTPUT_PORT).createRequest();
		ports.setSession(pContext.getSession());
		ports.setXPathFilter("./dataProduct='" + code.replace("'", "''") + "'");
		final StringBuilder links = new StringBuilder();
		for (final Adaptation port : FormHtml.rows(ports))
		{
			final String id = port.getOccurrencePrimaryKey().format();
			final String portCode = FormHtml.str(port, CatalogPaths.OutputPort.CODE);
			links.append(links.length() == 0 ? "" : " · ").append("<a target=\"_blank\" rel=\"noopener\" href=\"" + ContextPaths.catalog() + "rest/v1/ports/")
				.append(UsagePane.esc(id)).append("/contract\">").append(UsagePane.esc(portCode == null ? id : portCode)).append("</a>");
		}
		if (links.length() > 0)
		{
			pWriter.add("<p class=\"ftdc-hint\">").add(UsagePane.esc(UsagePane.text(locale, "usage.contracts"))).add(" ").add(links.toString()).add("</p>");
		}
		pWriter.add("</div>");
		// audit D-24: the draft is a background job (POST ...?async=true answers 202 at once); the page polls it and can cancel it.
		// audit D-23: its texts come from the bundle.
		pWriter.addJS("(function(){var L=" + Messages.dictionary(UsagePane.class, locale, "usage.js.") + ",BASE='" + ContextPaths.catalog() + "rest/v1/';"
			+ "function tr(k,a){var s=L[k];if(s==null)return k;return a===undefined?s:s.replace('{0}',a);}"
			+ "function json(r){return r.json().catch(function(){return {};});}"
			+ "function send(url,post){return fetch(url,{method:post?'POST':'GET',credentials:'same-origin',cache:'no-store',headers:post?{'Accept':'application/json','X-Requested-With':'XMLHttpRequest'}:{'Accept':'application/json'}})"
			+ ".then(function(r){return json(r).then(function(d){if(!r.ok)throw new Error(d.error||('HTTP '+r.status));return d;});});}"
			+ "document.querySelectorAll('[data-usage-draft]').forEach(function(b){if(b.dataset.ftdcBound)return;b.dataset.ftdcBound='1';"
			+ "var n=b.parentNode.querySelector('[data-usage-notice]'),c=b.parentNode.querySelector('[data-usage-cancel]'),timer=null;"
			+ "function say(t){if(n)n.textContent=t;}"
			+ "function end(t){if(timer)clearTimeout(timer);timer=null;b.dataset.job='';b.disabled=false;if(c)c.hidden=true;say(t);}"
			+ "function show(d){if(d.state==='INTERRUPTED'){end(tr('interrupted'));return;}if(d.restored&&d.state==='DONE'){end(tr('restored'));return;}"
			+ "if(d.state==='DONE'){var r=d.result||{};if(r.written){location.reload();return;}"
			+ "end(r.error?tr('failed')+' '+r.error:(r.errors&&r.errors.length)?tr('failed')+' '+r.errors.join('; '):tr('kept'));return;}"
			+ "if(d.state==='FAILED'){end(tr('failed')+' '+(d.error||''));return;}if(d.state==='CANCELLED'){end(tr('cancelled'));return;}"
			+ "say(d.cancelRequested?tr('cancelling'):d.state==='QUEUED'?tr('queued'):tr('running',d.seconds));timer=setTimeout(poll,2000);}"
			+ "function poll(){var job=b.dataset.job;if(!job)return;send(BASE+'jobs/'+encodeURIComponent(job),false).then(show).catch(function(e){end(tr('failed')+' '+e.message);});}"
			+ "if(c)c.addEventListener('click',function(){var job=b.dataset.job;if(!job)return;c.disabled=true;say(tr('cancelling'));"
			+ "send(BASE+'jobs/'+encodeURIComponent(job)+'/cancel',true).catch(function(e){say(tr('failed')+' '+e.message);});});"
			+ "b.addEventListener('click',function(){var code=b.getAttribute('data-usage-draft');b.disabled=true;say(tr('working'));"
			+ "send(BASE+'products/'+encodeURIComponent(code)+'/usage/draft?async=true',true).then(function(d){b.dataset.job=d.id;if(c){c.hidden=false;c.disabled=false;}show(d);})"
			+ ".catch(function(e){end(tr('failed')+' '+e.message);});});});})();");
	}

	static String text(final Locale pLocale, final String pKey)
	{
		return Messages.get(UsagePane.class, pLocale, pKey);
	}

	static String esc(final String pText)
	{
		return FormHtml.esc(pText);
	}
}
