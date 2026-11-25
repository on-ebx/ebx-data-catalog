package com.on.ebx.catalog.ebx.ui;

import java.util.Date;
import java.util.List;
import java.util.Locale;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.OutputPorts;
import com.on.ebx.catalog.ebx.PortCoverage;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.Request;
import com.orchestranetworks.ui.form.UIFormContext;
import com.orchestranetworks.ui.form.UIFormPane;
import com.orchestranetworks.ui.form.UIFormPaneWriter;
import com.on.ebx.catalog.core.ContextPaths;

/**
 * Lot 25: the output-port list of a data product (tab), and the Publish / Simulate actions of one
 * port (evidence band of the port's own form). Both post to
 * {@code POST /ebx-data-catalog/rest/v1/ports/{id}/publish?dryRun=...} and render the answer inline —
 * same fetch pattern as {@link DataPreviewPane}, no full page reload.
 */
final class OutputPortsPane
{
	private OutputPortsPane()
	{
	}

	static String text(final Locale pLocale, final String pKey, final Object... pArgs)
	{
		return Messages.get(OutputPortsPane.class, pLocale, pKey, pArgs);
	}

	static String esc(final String pText)
	{
		return FormHtml.esc(pText);
	}

	/** DataProduct tab "Output ports": every port of this product, one row each, with its actions. */
	static final class ProductPorts implements UIFormPane
	{
		@Override
		public void writePane(final UIFormPaneWriter pWriter, final UIFormContext pContext)
		{
			pWriter.add(ThemeTokens.style(pContext)); // audit D-26: the colours of the perspective that displays the screen
			final Locale locale = pContext.getLocale();
			final Adaptation product = pContext.getCurrentRecord();
			if (product == null || pContext.isCreatingRecord())
			{
				pWriter.add("<div class=\"ftdc-empty\">").add(OutputPortsPane.esc(Messages.get(RelatedPane.class, locale, "form.saveFirst"))).add("</div>");
				return;
			}
			final Adaptation dataset = product.getContainer();
			final Request request = ExplorerReads.of(dataset.getTable(CatalogPaths.OUTPUT_PORT), pContext.getSession());
			request.setXPathFilter("./dataProduct=" + OutputPortsPane.quote(product.getOccurrencePrimaryKey().format()));
			final List<Adaptation> ports = new java.util.ArrayList<Adaptation>();
			try
			{
				for (final Adaptation port : FormHtml.rows(request))
				{
					// a port whose link to the product is hidden from the reader on that port is not listed as the product's (record-dependent rule)
					final com.on.ebx.catalog.ebx.FieldAccess access = com.on.ebx.catalog.ebx.FieldAccess.current();
					if (access == null || !access.hidden(port, CatalogPaths.OutputPort.DATA_PRODUCT)) ports.add(port);
				}
			}
			catch (final com.orchestranetworks.permissions.QueryPermissionException denied)
			{
				ports.clear(); // the link field is hidden from the reader in the whole dataset
			}
			pWriter.add("<div class=\"ftdc-related ftdc-ports\"><header><h2>")
				.add(OutputPortsPane.esc(OutputPortsPane.text(locale, "outputPorts.title", Integer.valueOf(ports.size())))).add("</h2></header>");
			if (ports.isEmpty())
			{
				pWriter.add("<div class=\"ftdc-empty\">").add(OutputPortsPane.esc(OutputPortsPane.text(locale, "outputPorts.empty"))).add("</div></div>");
				return;
			}
			pWriter.add("<table class=\"ftdc-table\"><thead><tr>");
			for (final String key : new String[] { "code", "kind", "target", "status", "freshness", "lastPublished", "rows", "actions" })
			{
				pWriter.add("<th>").add(OutputPortsPane.esc(OutputPortsPane.text(locale, "outputPorts.col." + key))).add("</th>");
			}
			pWriter.add("</tr></thead><tbody>");
			for (final Adaptation port : ports)
			{
				OutputPortsPane.row(pWriter, port, locale, OutputPortsPane.mayPublish(pContext, port));
			}
			pWriter.add("</tbody></table></div>");
			OutputPortsPane.script(pWriter, locale);
		}
	}

	/** OutputPort record form: its own Publish / Simulate actions and last outcome, as an evidence band. */
	static final class PortActions implements UIFormPane
	{
		@Override
		public void writePane(final UIFormPaneWriter pWriter, final UIFormContext pContext)
		{
			pWriter.add(ThemeTokens.style(pContext)); // audit D-26: the colours of the perspective that displays the screen
			final Locale locale = pContext.getLocale();
			final Adaptation port = pContext.getCurrentRecord();
			if (port == null || pContext.isCreatingRecord())
			{
				return;
			}
			pWriter.add("<div class=\"ftdc-related ftdc-ports ftdc-ports-single\"><table class=\"ftdc-table\"><tbody>");
			OutputPortsPane.row(pWriter, port, locale, OutputPortsPane.mayPublish(pContext, port));
			pWriter.add("</tbody></table></div>");
			OutputPortsPane.script(pWriter, locale);
		}
	}

	/** Audit D-09: the Publish / Simulate buttons are offered to the right OWN, the one the publication route asks. */
	static boolean mayPublish(final UIFormContext pContext, final Adaptation pPort)
	{
		return com.on.ebx.catalog.ebx.CatalogRights.has(pContext.getSession(), com.on.ebx.catalog.ebx.CatalogRights.pane(com.on.ebx.catalog.ebx.CatalogRights.PANE_PORT_ACTIONS))
			&& OutputPortsPane.mayPublish(pContext.getSession(), pPort);
	}

	/**
	 * Second pass of 2026-10-14: what the publication route asks (CatalogResource.publishPort), so that a button is never
	 * offered to someone the route refuses: the port readable AND writable for the caller, and EBX's launch right on the
	 * publication workflow the port resolves to ({@link com.on.ebx.catalog.ebx.ProcessWorkflows#forPort}).
	 */
	static boolean mayPublish(final com.orchestranetworks.service.Session pSession, final Adaptation pPort)
	{
		if (pSession == null || pPort == null) return false;
		try
		{
			final com.orchestranetworks.service.AccessPermission write = pSession.getPermissions().getNodeAccessPermission(pPort.getSchemaNode(), pPort);
			if (write == null || !write.isReadWrite()) return false;
			return com.on.ebx.catalog.ebx.FieldAccess.forSession(pSession).mayLaunch(pPort.getHome().getRepository(),
				com.on.ebx.catalog.ebx.ProcessWorkflows.forPort(com.on.ebx.catalog.ebx.ProcessWorkflows.PORT_PUBLISH, pPort).publication);
		}
		catch (final RuntimeException unknown)
		{
			return false;
		}
	}

	static void row(final UIFormPaneWriter pWriter, final Adaptation pPort, final Locale pLocale, final boolean pMayPublish)
	{
		final String id = pPort.getOccurrencePrimaryKey().format();
		final String code = FormHtml.str(pPort, CatalogPaths.OutputPort.CODE);
		final String kind = FormHtml.text(pPort, CatalogPaths.OutputPort.KIND);
		final String targetSourceId = FormHtml.str(pPort, CatalogPaths.OutputPort.TARGET_SOURCE);
		// second pass of 2026-10-14: a target source the reader may not read is not named
		final Adaptation targetSource = targetSourceId == null ? null : FormHtml.lookup(pPort.getContainer(), CatalogPaths.SOURCE, targetSourceId);
		final String target = "NATIVE".equals(kind) ? "EBX" : targetSource == null ? "" : FormHtml.text(targetSource, CatalogPaths.Source.LABEL);
		final String status = FormHtml.text(pPort, CatalogPaths.OutputPort.STATUS);
		final String freshness = OutputPorts.freshness(pPort, new Date());
		final Object lastPublished = FormHtml.value(pPort, CatalogPaths.OutputPort.LAST_PUBLISHED_AT);
		final Object rows = FormHtml.value(pPort, CatalogPaths.OutputPort.ROWS_PUBLISHED);
		final String problem = OutputPorts.problem(pPort);
		pWriter.add("<tr data-port-row=\"").add(id).add("\">");
		pWriter.add("<td class=\"ftdc-first\">").add(FormHtml.link(pPort, code == null ? id : code)).add("</td>");
		pWriter.add("<td>").add(OutputPortsPane.esc(kind)).add("</td>");
		pWriter.add("<td>").add(OutputPortsPane.esc(target)).add("</td>");
		pWriter.add("<td>").add(FormHtml.chip("ftdc-v-status-" + status.toLowerCase(Locale.ENGLISH), status)).add("</td>");
		pWriter.add("<td>").add(FormHtml.chip("ftdc-v-freshness-" + freshness.toLowerCase(Locale.ENGLISH), OutputPortsPane.text(pLocale, "outputPorts.freshness." + freshness))).add("</td>");
		pWriter.add("<td>").add(lastPublished instanceof Date ? OutputPortsPane.esc(FormHtml.date((Date) lastPublished, pLocale)) : "").add("</td>");
		pWriter.add("<td class=\"num\">").add(rows instanceof Number ? CatalogForm.big(rows) : "").add("</td>");
		pWriter.add("<td class=\"ftdc-port-actions\">");
		if (problem == null && pMayPublish)
		{
			pWriter.add("<button type=\"button\" class=\"ftdc-btn\" data-port-publish=\"").add(id).add("\" data-dry=\"true\">")
				.add(OutputPortsPane.esc(OutputPortsPane.text(pLocale, "outputPorts.simulate"))).add("</button> ");
			pWriter.add("<button type=\"button\" class=\"ftdc-btn ftdc-btn-primary\" data-port-publish=\"").add(id).add("\" data-dry=\"false\">")
				.add(OutputPortsPane.esc(OutputPortsPane.text(pLocale, "outputPorts.publish"))).add("</button>");
		}
		// coverage of the product by the port's mappings (PortCoverage): one line per error and per warning
		final PortCoverage.Result coverage = PortCoverage.of(pPort);
		if (problem != null && !problem.equals(coverage.problem()))
		{
			pWriter.add("<span class=\"ftdc-hint\">").add(OutputPortsPane.esc(problem)).add("</span>");
		}
		for (final String error : coverage.errors)
		{
			pWriter.add("<div class=\"ftdc-hint ftdc-port-error\">").add(OutputPortsPane.esc(error)).add("</div>");
		}
		for (final String warning : coverage.warnings)
		{
			pWriter.add("<div class=\"ftdc-hint ftdc-port-warning\">").add(OutputPortsPane.esc(warning)).add("</div>");
		}
		pWriter.add("<div class=\"ftdc-port-notice\" data-port-notice=\"").add(id).add("\"></div>");
		pWriter.add("</td></tr>");
	}

	static void script(final UIFormPaneWriter pWriter, final Locale pLocale)
	{
		pWriter.addJS(OutputPortsPane.publishJS(pLocale));
	}

	/**
	 * The client side of the Publish / Simulate buttons: a {@code [data-port-publish]} button inside a
	 * {@code [data-port-row]} element, answered in its {@code [data-port-notice]}. Also used by the product explorer.
	 */
	static String publishJS(final Locale pLocale)
	{
		final String publishing = OutputPortsPane.js(OutputPortsPane.text(pLocale, "outputPorts.notice.publishing"));
		final String simulating = OutputPortsPane.js(OutputPortsPane.text(pLocale, "outputPorts.notice.simulating"));
		final String started = OutputPortsPane.js(OutputPortsPane.text(pLocale, "outputPorts.notice.started"));
		final String simulationStarted = OutputPortsPane.js(OutputPortsPane.text(pLocale, "outputPorts.notice.simulationStarted"));
		final String failed = OutputPortsPane.js(OutputPortsPane.text(pLocale, "outputPorts.notice.failed"));
		return "(function(){document.querySelectorAll('[data-port-publish]').forEach(function(b){"
			+ "if(b.dataset.ftdcBound)return;b.dataset.ftdcBound='1';"
			+ "b.addEventListener('click',function(){"
			+ "var id=b.getAttribute('data-port-publish'),dry=b.getAttribute('data-dry')==='true';"
			+ "var notice=document.querySelector('[data-port-notice=\"'+id+'\"]');"
			+ "var row=document.querySelector('[data-port-row=\"'+id+'\"]');"
			+ "row.querySelectorAll('button[data-port-publish]').forEach(function(x){x.disabled=true;});"
			+ "if(notice)notice.textContent=dry?" + simulating + ":" + publishing + ";"
			+ "fetch('" + ContextPaths.catalog() + "rest/v1/ports/'+encodeURIComponent(id)+'/publish?dryRun='+dry,{method:'POST',credentials:'same-origin',cache:'no-store',headers:{'Accept':'application/json','X-Requested-With':'XMLHttpRequest'}})"
			+ ".then(function(r){return r.json().then(function(data){return {ok:r.ok,data:data};});})"
			+ ".then(function(res){if(notice)notice.textContent=res.ok?(dry?" + simulationStarted + ":" + started + "):(" + failed + "+' '+(res.data.error||'?'));})"
			+ ".catch(function(e){if(notice)notice.textContent=" + failed + "+' '+e.message;})"
			+ ".then(function(){row.querySelectorAll('button[data-port-publish]').forEach(function(x){x.disabled=false;});});"
			+ "});});})();";
	}

	/** A JavaScript string literal (double-quoted) for a message. */
	static String js(final String pText)
	{
		return "\"" + pText.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("<", "\\u003c") + "\"";
	}

	static String quote(final String pValue)
	{
		return "'" + (pValue == null ? "" : pValue.replace("'", "''")) + "'";
	}
}
