package com.on.ebx.catalog.ebx.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.on.ebx.catalog.ebx.TrustScores;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestSortCriteria;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.SchemaNode;
import com.orchestranetworks.ui.form.UIFormContext;
import com.orchestranetworks.ui.form.UIFormPane;
import com.orchestranetworks.ui.form.UIFormPaneWriter;

/**
 * A read-only tab listing the records of another catalog table that point at the current record:
 * an XPath filter (with {@code {key}} replaced by the quoted primary key of the current record)
 * and/or a Java matcher, a sort, and the columns to show — values rendered through the schema
 * (labels, links to the linked records), the first column linking to the row. A quick filter box
 * appears above long lists.
 */
final class RelatedPane implements UIFormPane
{
	/** Keeps or drops a candidate row; used when an XPath filter cannot express the link (multi-valued keys). */
	interface Matcher
	{
		boolean accept(Adaptation pCurrent, Adaptation pCandidate);
	}

	final String titleKey;
	final String helpKey;
	final Path table;
	final String xpath;
	final Matcher matcher;
	final Path[] columns;
	Path sortBy;
	boolean descending;
	int limit = 500;
	/** Optional: written before the table (e.g. a sparkline). */
	UIFormPane header;

	/** The values a new related row starts with, as an XPath predicate on the related table; null = this "+" is not offered now. */
	interface Prefill
	{
		String predicate(Adaptation pCurrent, com.orchestranetworks.service.Session pReader);
	}

	/** 2026-12-03: a "+" link above the rows, opening the related table's creation form prefilled from the current record. */
	static final class Creation
	{
		final String labelKey;
		final com.on.ebx.catalog.ebx.CatalogRights.Right right;
		final Prefill prefill;

		Creation(final String pLabelKey, final com.on.ebx.catalog.ebx.CatalogRights.Right pRight, final Prefill pPrefill)
		{
			this.labelKey = pLabelKey;
			this.right = pRight;
			this.prefill = pPrefill;
		}
	}

	final List<Creation> creations = new ArrayList<Creation>();

	RelatedPane(final String pTitleKey, final String pHelpKey, final Path pTable, final String pXPath, final Matcher pMatcher, final Path... pColumns)
	{
		this.titleKey = pTitleKey;
		this.helpKey = pHelpKey;
		this.table = pTable;
		this.xpath = pXPath;
		this.matcher = pMatcher;
		this.columns = pColumns;
	}

	RelatedPane sort(final Path pPath, final boolean pDescending)
	{
		this.sortBy = pPath;
		this.descending = pDescending;
		return this;
	}

	RelatedPane create(final String pLabelKey, final com.on.ebx.catalog.ebx.CatalogRights.Right pRight, final Prefill pPrefill)
	{
		this.creations.add(new Creation(pLabelKey, pRight, pPrefill));
		return this;
	}

	/**
	 * The "+" links the reader may follow now: their catalog right, EBX's create permission on the related table, and a
	 * prefill that answers (a row that cannot be added now, the rows of an approved change for instance, answers null).
	 */
	List<String[]> creationLinks(final Adaptation pRecord, final com.orchestranetworks.service.Session pReader, final Locale pLocale)
	{
		final List<String[]> out = new ArrayList<String[]>();
		if (this.creations.isEmpty() || pReader == null) return out;
		final Adaptation dataset = pRecord.getContainer();
		final com.onwbp.adaptation.AdaptationTable related = dataset.getTable(this.table);
		if (!pReader.getPermissions().getTableActionPermissionToCreateRootOccurrence(related).isEnabled()) return out;
		for (final Creation c : this.creations)
		{
			if (c.right != null && !com.on.ebx.catalog.ebx.CatalogRights.has(pReader, c.right)) continue;
			final String predicate = c.prefill.predicate(pRecord, pReader);
			if (predicate == null) continue;
			out.add(new String[] { Messages.get(RelatedPane.class, pLocale, c.labelKey), FormHtml.creationURI(dataset, this.table, predicate) });
		}
		return out;
	}

	RelatedPane header(final UIFormPane pHeader)
	{
		this.header = pHeader;
		return this;
	}

	/** The related rows, read under the reader's session (audit D-09: rows EBX hides from them are left out). */
	List<Adaptation> load(final Adaptation pRecord, final com.orchestranetworks.service.Session pReader)
	{
		final Adaptation dataset = pRecord.getContainer();
		final Request request = ExplorerReads.of(dataset.getTable(this.table), pReader);
		if (this.xpath != null)
		{
			request.setXPathFilter(this.xpath.replace("{key}", FormHtml.quote(pRecord.getOccurrencePrimaryKey().format())));
		}
		if (this.sortBy != null)
		{
			final RequestSortCriteria sort = new RequestSortCriteria();
			sort.add(this.sortBy, !this.descending);
			request.setSortCriteria(sort);
		}
		final List<Adaptation> out = new ArrayList<Adaptation>();
		// second pass of 2026-10-14: a row is related only when the fields of the link are visible on it (record-dependent rules)
		final com.on.ebx.catalog.ebx.FieldAccess access = com.on.ebx.catalog.ebx.FieldAccess.forSession(pReader);
		final List<Path> link = ExplorerReads.fieldsOf(this.xpath);
		final List<Adaptation> rows;
		try
		{
			rows = FormHtml.rows(request);
		}
		catch (final com.orchestranetworks.permissions.QueryPermissionException denied)
		{
			return out; // the link (or the sort) reads a field hidden from the reader in the whole dataset
		}
		for (final Adaptation row : rows)
		{
			if (!ExplorerReads.conditionVisible(access, row, link)) continue;
			if (this.matcher != null && !this.matcher.accept(pRecord, row)) continue;
			out.add(row);
			if (out.size() >= this.limit) break;
		}
		return out;
	}

	@Override
	public void writePane(final UIFormPaneWriter pWriter, final UIFormContext pContext)
	{
		FormHtml.head(pWriter, pContext);
		final Locale locale = pContext.getLocale();
		final Adaptation record = pContext.getCurrentRecord();
		if (record == null || pContext.isCreatingRecord())
		{
			pWriter.add("<div class=\"ftdc-empty\">").add(FormHtml.esc(Messages.get(RelatedPane.class, locale, "form.saveFirst"))).add("</div>");
			return;
		}
		final List<Adaptation> rows = this.load(record, pContext.getSession());
		pWriter.add("<div class=\"ftdc-related\"><header><h2>").add(FormHtml.esc(Messages.get(RelatedPane.class, locale, this.titleKey, Integer.valueOf(rows.size())))).add("</h2>");
		if (this.helpKey != null) pWriter.add("<p>").add(FormHtml.esc(Messages.get(RelatedPane.class, locale, this.helpKey))).add("</p>");
		final List<String[]> links = this.creationLinks(record, pContext.getSession(), locale);
		if (!links.isEmpty())
		{
			pWriter.add("<p class=\"ftdc-create\">");
			for (final String[] link : links)
			{
				pWriter.add("<a class=\"ftdc-btn ftdc-btn-primary\" href=\"").add(FormHtml.esc(link[1])).add("\" target=\"_top\">+ ").add(FormHtml.esc(link[0])).add("</a>");
			}
			pWriter.add("</p>");
		}
		pWriter.add("</header>");
		if (this.header != null) this.header.writePane(pWriter, pContext);
		if (rows.isEmpty())
		{
			pWriter.add("<div class=\"ftdc-empty\">").add(FormHtml.esc(Messages.get(RelatedPane.class, locale, "form.related.empty"))).add("</div></div>");
			return;
		}
		final String id = "ftdc" + Integer.toHexString(System.identityHashCode(this));
		if (rows.size() > 8)
		{
			pWriter.add("<div class=\"ftdc-quick\"><input type=\"search\" data-filter=\"").add(id).add("\" placeholder=\"")
				.add(FormHtml.esc(Messages.get(RelatedPane.class, locale, "form.related.filter"))).add("\"/><span class=\"ftdc-count\" data-count=\"").add(id).add("\"></span></div>");
		}
		final SchemaNode tableNode = record.getContainer().getSchemaNode().getNode(this.table).getTableOccurrenceRootNode();
		// second pass of 2026-10-14: a column EBX hides from the reader in the whole dataset is not drawn (cells hidden per row read empty)
		final List<Path> shownColumns = com.on.ebx.catalog.ebx.FieldAccess.forSession(pContext.getSession()).visible(record.getContainer(), this.table, java.util.Arrays.asList(this.columns));
		pWriter.add("<table class=\"ftdc-table\" id=\"").add(id).add("\"><thead><tr>");
		for (final Path column : shownColumns)
		{
			final SchemaNode node = tableNode.getNode(column);
			pWriter.add("<th>").add(FormHtml.esc(node == null ? column.format() : node.getLabel(locale))).add("</th>");
		}
		pWriter.add("</tr></thead><tbody>");
		// trust scores computed once for all the rows: reading the osd:function runs a column request per read
		final Path scorePath = TrustScores.scorePath(this.table);
		boolean showsScore = false;
		for (final Path column : shownColumns) if (column.equals(scorePath)) showsScore = true;
		final Map<String, Integer> scores = showsScore ? TrustScores.forRows(record.getContainer(), this.table, rows) : null;
		for (final Adaptation row : rows)
		{
			final StringBuilder plain = new StringBuilder();
			final StringBuilder cells = new StringBuilder();
			boolean first = true;
			for (final Path column : shownColumns)
			{
				final Integer score = scores != null && column.equals(scorePath) && !RelatedPane.hidden(row, scorePath) ? scores.get(row.getOccurrencePrimaryKey().format()) : null;
				final String html = score != null ? FormHtml.displayOne(row, tableNode.getNode(column), score, locale) : FormHtml.display(row, column, locale);
				final String cell = first ? (html.isEmpty() ? FormHtml.link(row, FormHtml.label(row, locale)) : (html.startsWith("<a ") ? html : FormHtml.link(row, FormHtml.stripTags(html))))
					: html;
				cells.append("<td class=\"").append(first ? "ftdc-first" : score != null || RelatedPane.numeric(row, column) ? "num" : "").append("\">").append(cell).append("</td>");
				plain.append(' ').append(FormHtml.stripTags(html));
				first = false;
			}
			pWriter.add("<tr data-search=\"").add(FormHtml.esc(plain.toString().toLowerCase(Locale.ENGLISH))).add("\"").add(RelatedPane.rowClass(row)).add(">").add(cells.toString()).add("</tr>");
		}
		pWriter.add("</tbody></table></div>");
		pWriter.addJS_cr("(function(){var t=document.getElementById('" + id + "'),q=document.querySelector('input[data-filter=\"" + id + "\"]'),c=document.querySelector('[data-count=\"" + id + "\"]');if(!t||!q)return;"
			+ MarketplaceUserService.SEARCH_JS
			+ "function apply(){var terms=ftTerms(q.value),n=0;t.querySelectorAll('tbody tr').forEach(function(r){var ok=ftMatch(r,terms);r.hidden=!ok;if(ok)n++;});if(c)c.textContent=terms.length?n+' / '+t.querySelectorAll('tbody tr').length:'';}"
			+ "q.addEventListener('input',apply);})();");
	}

	/** Inside the form (FieldAccess installed), whether the field is hidden on that row; never reads the value (a function costs a request). */
	static boolean hidden(final Adaptation pRow, final Path pPath)
	{
		final com.on.ebx.catalog.ebx.FieldAccess access = com.on.ebx.catalog.ebx.FieldAccess.current();
		return access != null && access.hidden(pRow, pPath);
	}

	static boolean numeric(final Adaptation pRow, final Path pPath)
	{
		return FormHtml.value(pRow, pPath) instanceof Number;
	}

	/** Highlights rows in drift, in error or pending. */
	static String rowClass(final Adaptation pRow)
	{
		final String status = FormHtml.text(pRow, Path.parse("./status")).toUpperCase(Locale.ENGLISH);
		if (Boolean.TRUE.equals(FormHtml.value(pRow, Path.parse("./driftFlag")))) return " class=\"ftdc-row-warn\"";
		if ("FAIL".equals(status) || "FAILED".equals(status) || "ERROR".equals(status) || "REJECTED".equals(status)) return " class=\"ftdc-row-bad\"";
		if ("PENDING".equals(status) || "PARTIAL".equals(status)) return " class=\"ftdc-row-warn\"";
		return "";
	}
}
