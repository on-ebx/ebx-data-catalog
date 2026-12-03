package com.on.ebx.catalog.ebx.ui;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.ProfileDates;
import com.on.ebx.catalog.ebx.Lineage;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.Request;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.ui.form.UIFormContext;
import com.orchestranetworks.ui.form.UIFormPane;
import com.orchestranetworks.ui.form.UIFormPaneWriter;

/**
 * The two rich tabs of the asset record (lot 6b, moved out of the former AssetForm in lot 11):
 * the columns with their classification and latest profile, and the column-level lineage with
 * the transitive impact. Used by {@link CatalogForm} on /root/Asset.
 */
final class AssetPanes
{
	private AssetPanes()
	{
	}

	static String text(final Locale pLocale, final String pKey, final Object... pArgs)
	{
		return Messages.get(AssetPanes.class, pLocale, pKey, pArgs);
	}

	static String text(final Adaptation pRecord, final Path pPath)
	{
		return FormHtml.text(pRecord, pPath);
	}

	static String esc(final String pText)
	{
		return FormHtml.esc(pText);
	}

	static List<Adaptation> rows(final Request pRequest)
	{
		return FormHtml.rows(pRequest);
	}

	static String recordURI(final Adaptation pRecord)
	{
		return FormHtml.recordURI(pRecord);
	}

	static String pct(final double pRate)
	{
		return FormHtml.pct(pRate);
	}

	static String sparkline(final List<Adaptation> pHistory, final Locale pLocale)
	{
		return FormHtml.sparkline(pHistory, pLocale);
	}

	/**
	 * How fresh the figures of the Columns tab are — last profile (the most recent {@code lastProfiledAt}
	 * of the columns, or of their snapshots when a column lacks it: UX-004) with how the figures were obtained,
	 * last scan, last refresh at the source — and a link to take the profile again:
	 * the Connectors run service on the profile flow of the source, with the run-time input
	 * {@code tables} set to this asset, the simulation box unticked. The run itself still needs a click.
	 */
	static void freshness(final UIFormPaneWriter pWriter, final Adaptation pAsset, final List<Adaptation> pColumns, final Map<String, List<Adaptation>> pHistory,
		final Locale pLocale)
	{
		java.util.Date profiled = null;
		for (final Adaptation c : pColumns)
		{
			final java.util.Date p = (java.util.Date) FormHtml.value(c, CatalogPaths.Column.LAST_PROFILED_AT);
			if (p != null && (profiled == null || p.after(profiled))) profiled = p;
		}
		// UX-004: the latest measurement of the snapshots too, and how the newest figures of each column were obtained
		final java.util.Set<ProfileDates.Provenance> provenances = java.util.EnumSet.noneOf(ProfileDates.Provenance.class);
		for (final List<Adaptation> h : pHistory.values())
		{
			if (h.isEmpty()) continue;
			final Adaptation last = h.get(h.size() - 1);
			final java.util.Date p = AssetPanes.measuredAt(last);
			if (p != null && (profiled == null || p.after(profiled))) profiled = p;
			provenances.add(AssetPanes.provenance(last));
		}
		final java.util.Date seen = (java.util.Date) FormHtml.value(pAsset, CatalogPaths.Asset.LAST_SEEN);
		final java.util.Date refreshed = (java.util.Date) FormHtml.value(pAsset, CatalogPaths.Asset.LAST_REFRESHED_AT);
		final String summary = AssetPanes.text(pLocale, "assetForm.fresh.summary",
			profiled == null ? AssetPanes.text(pLocale, "assetForm.fresh.never") : AssetPanes.measured(profiled, AssetPanes.weakest(provenances), pLocale),
			seen == null ? AssetPanes.text(pLocale, "assetForm.fresh.never") : FormHtml.date(seen, pLocale),
			refreshed == null ? AssetPanes.text(pLocale, "assetForm.fresh.unknown") : FormHtml.date(refreshed, pLocale));
		final String sourceId = FormHtml.str(pAsset, CatalogPaths.Asset.SOURCE);
		final String qualifiedName = FormHtml.str(pAsset, CatalogPaths.Asset.QUALIFIED_NAME);
		final Adaptation flow = sourceId == null || qualifiedName == null ? null : com.on.ebx.catalog.ebx.CatalogFlows.profileFlow(pAsset.getHome().getRepository(), sourceId);
		final java.util.Map<String, String> preset = new java.util.LinkedHashMap<String, String>();
		preset.put("inputs", "tables=" + qualifiedName);
		preset.put("dryRun", "false");
		// second pass of 2026-10-14: the profile flow is read under the reader's session, and the run link needs EBX's permission on the ebx-connectors service
		final com.on.ebx.catalog.ebx.FieldAccess access = com.on.ebx.catalog.ebx.FieldAccess.current();
		final boolean mayRun = flow != null && (access == null || access.readable(flow) && SourcePanes.mayRun(access, pAsset.getHome().getRepository(), flow));
		final String run = !mayRun ? "" : SourcePanes.runURI(flow, preset);
		pWriter.add("<div class=\"ftas-review ftas-review-quiet ftas-fresh\"><span>").add(AssetPanes.esc(summary));
		if (run.isEmpty())
		{
			pWriter.add(" ").add(AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.fresh.noFlow")));
		}
		pWriter.add("</span>");
		if (!run.isEmpty())
		{
			pWriter.add("<a class=\"ftas-review-btn\" target=\"_top\" href=\"").add(AssetPanes.esc(run)).add("\" title=\"")
				.add(AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.fresh.reprofile.title"))).add("\">")
				.add(AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.fresh.reprofile"))).add("</a>");
		}
		pWriter.add("</div>");
	}

	/** When a snapshot's figures were taken: its {@code profiledAt}, else its profile date (UX-004). */
	static java.util.Date measuredAt(final Adaptation pSnapshot)
	{
		return ProfileDates.measuredAt((java.util.Date) FormHtml.value(pSnapshot, CatalogPaths.ProfileSnapshot.PROFILED_AT),
			(java.util.Date) FormHtml.value(pSnapshot, CatalogPaths.ProfileSnapshot.PROFILE_DATE));
	}

	static ProfileDates.Provenance provenance(final Adaptation pSnapshot)
	{
		return ProfileDates.provenance(FormHtml.str(pSnapshot, CatalogPaths.ProfileSnapshot.METHOD), FormHtml.value(pSnapshot, CatalogPaths.ProfileSnapshot.SAMPLE_SIZE),
			FormHtml.value(pSnapshot, CatalogPaths.ProfileSnapshot.ROW_COUNT));
	}

	/** The least precise of the provenances (estimated, then sampled, then exact); unknown when none is known. Pure. */
	static ProfileDates.Provenance weakest(final java.util.Collection<ProfileDates.Provenance> pProvenances)
	{
		for (final ProfileDates.Provenance p : new ProfileDates.Provenance[] { ProfileDates.Provenance.ESTIMATED, ProfileDates.Provenance.SAMPLED, ProfileDates.Provenance.EXACT })
		{
			if (pProvenances.contains(p)) return p;
		}
		return ProfileDates.Provenance.UNKNOWN;
	}

	/** A measurement date, followed by how the figures were obtained when that is known. */
	static String measured(final java.util.Date pDate, final ProfileDates.Provenance pProvenance, final Locale pLocale)
	{
		final String date = FormHtml.date(pDate, pLocale);
		return pProvenance == null || pProvenance == ProfileDates.Provenance.UNKNOWN ? date
			: AssetPanes.text(pLocale, "assetForm.fresh.measured", date, AssetPanes.text(pLocale, "assetForm.fresh.provenance." + pProvenance.name()));
	}

	/**
	 * The banner of a profile computed by ON EBX itself ({@code method = SAMPLE}: an EBX instance, a Kafka
	 * topic, any source without a query engine the catalog can use): what the figures describe and what they
	 * do not, and for a topic that the fields themselves come from the messages read.
	 */
	static void sampledNotice(final UIFormPaneWriter pWriter, final Adaptation pAsset, final int pSampled, final int pColumns, final long pSampleSize,
		final long pRows, final Locale pLocale)
	{
		final String body = pSampleSize < pRows
			? AssetPanes.text(pLocale, "assetForm.sampled.partial", Integer.valueOf(pSampled), Integer.valueOf(pColumns), Long.valueOf(pSampleSize), Long.valueOf(pRows))
			: AssetPanes.text(pLocale, "assetForm.sampled.whole", Integer.valueOf(pSampled), Integer.valueOf(pColumns), Long.valueOf(pRows));
		pWriter.add("<div class=\"ftas-review ftas-sampled\" role=\"note\"><span><b>").add(AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.sampled.title"))).add("</b> ")
			.add(AssetPanes.esc(body));
		if ("TOPIC".equals(FormHtml.str(pAsset, CatalogPaths.Asset.KIND)))
		{
			pWriter.add(" ").add(AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.sampled.topic")));
		}
		pWriter.add("</span></div>");
	}

	// ------------------------------------------------------------------ columns

	static final class ColumnsPane implements UIFormPane
	{
		@Override
		public void writePane(final UIFormPaneWriter pWriter, final UIFormContext pContext)
		{
			FormHtml.head(pWriter, pContext);
			final Locale locale = pContext.getLocale();
			final Adaptation asset = pContext.getCurrentRecord();
			if (asset == null || pContext.isCreatingRecord())
			{
				pWriter.add("<div class=\"ftas-empty\">").add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.saveFirst"))).add("</div>");
				return;
			}
			final Adaptation dataset = asset.getContainer();
			// audit D-09: every read of the form's panes runs under the reader's session (records EBX hides stay hidden)
			final com.orchestranetworks.service.Session reader = pContext.getSession();
			final Request request = ExplorerReads.of(dataset.getTable(CatalogPaths.COLUMN), reader);
			request.setXPathFilter("./asset=" + com.on.ebx.catalog.core.CatalogKeys.literal(asset.getOccurrencePrimaryKey().format()));
			final List<Adaptation> columns = AssetPanes.rows(request);
			Collections.sort(columns, new Comparator<Adaptation>()
			{
				@Override
				public int compare(final Adaptation a, final Adaptation b)
				{
					return MarketplaceUserService.number(FormHtml.value(a, CatalogPaths.Column.POSITION)) - MarketplaceUserService.number(FormHtml.value(b, CatalogPaths.Column.POSITION));
				}
			});
			final Map<String, String> tagLabels = new HashMap<String, String>();
			final Map<String, String> tagFamilies = new HashMap<String, String>();
			for (final Adaptation t : AssetPanes.rows(ExplorerReads.of(dataset.getTable(CatalogPaths.TAG), reader)))
			{
				tagLabels.put(FormHtml.str(t, CatalogPaths.Tag.CODE), FormHtml.str(t, CatalogPaths.Tag.LABEL));
				tagFamilies.put(FormHtml.str(t, CatalogPaths.Tag.CODE), FormHtml.str(t, CatalogPaths.Tag.FAMILY));
			}
			final Map<String, String> glossary = new HashMap<String, String>();
			for (final Adaptation g : AssetPanes.rows(ExplorerReads.of(dataset.getTable(CatalogPaths.GLOSSARY_TERM), reader)))
			{
				glossary.put(FormHtml.str(g, CatalogPaths.GlossaryTerm.CODE), AssetPanes.text(g, CatalogPaths.GlossaryTerm.LABEL)
					+ ("APPROVED".equals(FormHtml.str(g, CatalogPaths.GlossaryTerm.STATUS)) ? "" : " [" + AssetPanes.text(g, CatalogPaths.GlossaryTerm.STATUS) + "]"));
			}
			int drifted = 0, classified = 0, pending = 0;
			final Map<String, Integer> pendingByColumn = new HashMap<String, Integer>();
			final Request suggestions = ExplorerReads.of(dataset.getTable(CatalogPaths.TAG_SUGGESTION), reader);
			suggestions.setXPathFilter("./status='PENDING'");
			for (final Adaptation s : AssetPanes.rows(suggestions))
			{
				final String c = FormHtml.str(s, CatalogPaths.TagSuggestion.COLUMN);
				pendingByColumn.put(c, Integer.valueOf(pendingByColumn.containsKey(c) ? pendingByColumn.get(c).intValue() + 1 : 1));
			}
			for (final Adaptation c : columns)
			{
				if (Boolean.TRUE.equals(FormHtml.value(c, CatalogPaths.Column.DRIFT_FLAG))) drifted++;
				if (FormHtml.value(c, CatalogPaths.Column.TAGS) instanceof List && !((List<?>) FormHtml.value(c, CatalogPaths.Column.TAGS)).isEmpty()) classified++;
				if (pendingByColumn.containsKey(c.getOccurrencePrimaryKey().format())) pending += pendingByColumn.get(c.getOccurrencePrimaryKey().format()).intValue();
			}
			// the last 14 daily snapshots per column, oldest first, for the null-rate sparkline
			final Map<String, List<Adaptation>> history = new HashMap<String, List<Adaptation>>();
			final Request snapshots = ExplorerReads.of(dataset.getTable(CatalogPaths.PROFILE_SNAPSHOT), reader);
			snapshots.setXPathFilter("./asset=" + com.on.ebx.catalog.core.CatalogKeys.literal(asset.getOccurrencePrimaryKey().format()));
			final com.onwbp.adaptation.RequestSortCriteria byDate = new com.onwbp.adaptation.RequestSortCriteria();
			byDate.add(CatalogPaths.ProfileSnapshot.PROFILE_DATE, true);
			snapshots.setSortCriteria(byDate);
			for (final Adaptation s : AssetPanes.rows(snapshots))
			{
				final String column = FormHtml.str(s, CatalogPaths.ProfileSnapshot.COLUMN);
				if (column == null) continue;
				if (!history.containsKey(column)) history.put(column, new ArrayList<Adaptation>());
				final List<Adaptation> h = history.get(column);
				h.add(s);
				if (h.size() > 14) h.remove(0);
			}
			// lot 20: figures ON EBX computed on part of the rows (no query engine at the source) are estimates
			final java.util.Set<String> estimated = new java.util.HashSet<String>();
			int sampled = 0;
			long sampleSize = 0L, sampledRows = 0L;
			for (final Map.Entry<String, List<Adaptation>> e : history.entrySet())
			{
				final Adaptation last = e.getValue().get(e.getValue().size() - 1);
				if (!"SAMPLE".equals(FormHtml.str(last, CatalogPaths.ProfileSnapshot.METHOD))) continue;
				sampled++;
				final Object size = FormHtml.value(last, CatalogPaths.ProfileSnapshot.SAMPLE_SIZE);
				final Object rows = FormHtml.value(last, CatalogPaths.ProfileSnapshot.ROW_COUNT);
				final long read = size instanceof Number ? ((Number) size).longValue() : 0L;
				final long total = rows instanceof Number ? ((Number) rows).longValue() : 0L;
				sampleSize = Math.max(sampleSize, read);
				sampledRows = Math.max(sampledRows, total);
				if (read < total) estimated.add(e.getKey());
			}
			pWriter.add("<div class=\"ftas-association\"><header><h2>").add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.columns.title", Integer.valueOf(columns.size())))).add("</h2><p>")
				.add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.columns.help"))).add("</p></header>");
			pWriter.add("<div class=\"ftas-stats\"><div><b>").add(String.valueOf(columns.size())).add("</b><span>").add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.stat.columns"))).add("</span></div><div><b>")
				.add(String.valueOf(classified)).add("</b><span>").add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.stat.classified"))).add("</span></div><div class=\"").add(pending > 0 ? "ftas-warn" : "").add("\"><b>")
				.add(String.valueOf(pending)).add("</b><span>").add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.stat.pending"))).add("</span></div><div class=\"").add(drifted > 0 ? "ftas-bad" : "").add("\"><b>")
				.add(String.valueOf(drifted)).add("</b><span>").add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.stat.drift"))).add("</span></div></div>");
			// lot 19: with a language model configured, the review is also where it is asked, tags or not
			// Classification must remain discoverable even before the first suggestion or AI setup.
			{
				pWriter.add("<div class=\"ftas-review").add(pending > 0 ? "" : " ftas-review-quiet").add("\"><span>")
					.add(AssetPanes.esc(pending > 0 ? AssetPanes.text(locale, "assetForm.review.pending", Integer.valueOf(pending)) : AssetPanes.text(locale, "assetForm.review.none")))
					.add("</span>");
				// second pass of 2026-10-14: the review link only with EBX's service permission on this asset, as in its own record menu
				if (com.on.ebx.catalog.ebx.FieldAccess.forSession(reader).mayRunOn(TagReviewServiceDeclaration.SERVICE_KEY, asset))
				{
					pWriter.add("<a class=\"ftas-review-btn\" href=\"").add(AssetPanes.esc(TagReviewUserService.uri(asset))).add("\" target=\"_top\">")
						.add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.classify.open"))).add("</a>");
				}
				pWriter.add("</div>");
			}
			AssetPanes.freshness(pWriter, asset, columns, history, locale);
			if (sampled > 0)
			{
				AssetPanes.sampledNotice(pWriter, asset, sampled, columns.size(), sampleSize, sampledRows, locale);
			}
			if (columns.isEmpty())
			{
				pWriter.add("<div class=\"ftas-empty\">").add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.columns.empty"))).add("</div></div>");
				return;
			}
			final boolean scanned = com.on.ebx.catalog.ebx.ColumnPlaceholders.anyScanned(columns);
			pWriter.add("<table class=\"ftas-table\"><thead><tr><th>#</th><th>").add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.col.name"))).add("</th><th>")
				.add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.col.type"))).add("</th><th>").add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.col.term"))).add("</th><th>")
				.add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.col.classification"))).add("</th><th class=\"num\">").add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.col.nulls"))).add("</th><th class=\"num\">")
				.add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.col.distinct"))).add("</th><th>").add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.col.health"))).add("</th></tr></thead><tbody>");
			for (final Adaptation c : columns)
			{
				final String name = AssetPanes.text(c, CatalogPaths.Column.NAME);
				final String business = AssetPanes.text(c, CatalogPaths.Column.BUSINESS_NAME);
				// a column named only by a lineage event: say so in words, not with the importer's technical sentence
				final boolean placeholder = com.on.ebx.catalog.ebx.ColumnPlaceholders.isPlaceholder(c);
				final String description = placeholder ? AssetPanes.text(locale, "assetForm.col.lineageOnly.short") : AssetPanes.text(c, CatalogPaths.Column.DESCRIPTION);
				final String type = AssetPanes.text(c, CatalogPaths.Column.DATA_TYPE);
				final String nativeType = AssetPanes.text(c, CatalogPaths.Column.NATIVE_TYPE);
				final String expression = AssetPanes.text(c, CatalogPaths.Column.EXPRESSION);
				final String previous = AssetPanes.text(c, CatalogPaths.Column.PREVIOUS_DATA_TYPE);
				final boolean pk = Boolean.TRUE.equals(FormHtml.value(c, CatalogPaths.Column.PRIMARY_KEY));
				// the table the column points to, as the source declares it and its scan found it
				final String pointsTo = AssetPanes.text(c, CatalogPaths.Column.REFERENCED_TABLE);
				final String pointsToColumn = AssetPanes.text(c, CatalogPaths.Column.REFERENCED_COLUMN);
				final boolean nullable = !Boolean.FALSE.equals(FormHtml.value(c, CatalogPaths.Column.NULLABLE));
				final String term = FormHtml.str(c, CatalogPaths.Column.GLOSSARY_TERM);
				final Object nullRate = FormHtml.value(c, CatalogPaths.Column.LAST_NULL_RATE);
				final Object distinct = FormHtml.value(c, CatalogPaths.Column.LAST_DISTINCT_COUNT);
				final boolean drift = Boolean.TRUE.equals(FormHtml.value(c, CatalogPaths.Column.DRIFT_FLAG));
				final String sensitivity = AssetPanes.text(c, CatalogPaths.Column.SENSITIVITY);
				final Integer pendingHere = pendingByColumn.get(c.getOccurrencePrimaryKey().format());
				final List<Adaptation> historyHere = history.get(c.getOccurrencePrimaryKey().format());
				final Adaptation lastSnapshot = historyHere == null || historyHere.isEmpty() ? null : historyHere.get(historyHere.size() - 1);
				java.util.Date measuredHere = (java.util.Date) FormHtml.value(c, CatalogPaths.Column.LAST_PROFILED_AT);
				final java.util.Date snapshotAt = lastSnapshot == null ? null : AssetPanes.measuredAt(lastSnapshot);
				if (snapshotAt != null && (measuredHere == null || snapshotAt.after(measuredHere))) measuredHere = snapshotAt;
				final ProfileDates.Provenance provenanceHere = lastSnapshot == null ? null : AssetPanes.provenance(lastSnapshot);
				final String approx = estimated.contains(c.getOccurrencePrimaryKey().format())
					? "<span class=\"ftas-approx\" title=\"" + AssetPanes.esc(AssetPanes.text(locale, "assetForm.sampled.approx")) + "\">\u2248</span> " : "";
				pWriter.add("<tr class=\"").add(drift ? "ftas-row-drift" : "").add("\"><td class=\"num muted\">").add(AssetPanes.text(c, CatalogPaths.Column.POSITION)).add("</td><td><a href=\"")
					.add(AssetPanes.esc(AssetPanes.recordURI(c))).add("\" target=\"_top\"><b>").add(AssetPanes.esc(name)).add("</b></a>");
				if (pk) pWriter.add(" <span class=\"ftas-pk\" title=\"").add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.col.pk"))).add("\">PK</span>");
				if (!business.isEmpty() || !description.isEmpty()) pWriter.add("<div class=\"muted small\">").add(AssetPanes.esc(MarketplaceUserService.fallback(business, description))).add("</div>");
				pWriter.add("</td><td><code>").add(AssetPanes.esc(type)).add("</code>");
				if (!nativeType.isEmpty() && !nativeType.equalsIgnoreCase(type)) pWriter.add("<div class=\"muted small\">").add(AssetPanes.esc(nativeType)).add("</div>");
				if (!expression.isEmpty()) pWriter.add("<div class=\"ftas-expr\" title=\"").add(AssetPanes.esc(expression)).add("\"><code>")
					.add(AssetPanes.esc(expression.length() > 120 ? expression.substring(0, 117) + "..." : expression)).add("</code></div>");
				if (!previous.isEmpty() && !previous.equals(type)) pWriter.add("<div class=\"ftas-changed\">").add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.col.was", previous))).add("</div>");
				if (!nullable) pWriter.add("<div class=\"muted small\">NOT NULL</div>");
				if (!pointsTo.isEmpty()) pWriter.add("<div class=\"muted small\">")
					.add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.col.pointsTo", pointsTo + (pointsToColumn.isEmpty() || pointsTo.indexOf(',') >= 0 ? "" : "." + pointsToColumn)))).add("</div>");
				pWriter.add("</td><td>").add(term == null ? "" : AssetPanes.esc(MarketplaceUserService.fallback(glossary.get(term), term))).add("</td><td class=\"ftas-chips\">");
				if (!sensitivity.isEmpty()) pWriter.add("<span class=\"ftas-chip ftas-sens-").add(sensitivity.toLowerCase(Locale.ENGLISH)).add("\">").add(AssetPanes.esc(AssetPanes.text(locale, "sensitivity." + sensitivity))).add("</span>");
				final Object tags = FormHtml.value(c, CatalogPaths.Column.TAGS);
				if (tags instanceof List)
				{
					for (final Object t : (List<?>) tags)
					{
						final String code = String.valueOf(t);
						pWriter.add("<span class=\"ftas-chip ftas-tag-").add(AssetPanes.esc(MarketplaceUserService.fallback(tagFamilies.get(code), "OTHER").toLowerCase(Locale.ENGLISH))).add("\">")
							.add(AssetPanes.esc(MarketplaceUserService.fallback(tagLabels.get(code), code))).add("</span>");
					}
				}
				if (pendingHere != null) pWriter.add("<span class=\"ftas-chip ftas-chip-pending\">").add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.col.pending", pendingHere))).add("</span>");
				pWriter.add("</td><td class=\"num\">").add(nullRate instanceof Number ? approx + AssetPanes.pct(((Number) nullRate).doubleValue()) : "—").add("</td><td class=\"num\">")
					.add(distinct instanceof Number ? approx + String.valueOf(((Number) distinct).longValue()) : "—").add("</td><td>");
				if (drift) pWriter.add("<span class=\"ftas-chip ftas-chip-drift\">").add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.col.drift"))).add("</span><div class=\"small\">").add(AssetPanes.esc(AssetPanes.text(c, CatalogPaths.Column.DRIFT_REASON))).add("</div>");
				else if (measuredHere != null || ProfileDates.hasFigures(null, nullRate, distinct))
				{
					// UX-004: a column with figures or history is profiled, whether its own date was recorded or not
					pWriter.add("<span class=\"ftas-chip ftas-chip-ok\"");
					if (measuredHere != null) pWriter.add(" title=\"").add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.col.measured", AssetPanes.measured(measuredHere, provenanceHere, locale)))).add("\"");
					pWriter.add(">").add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.col.ok"))).add("</span>");
				}
				else if (placeholder) pWriter.add("<span class=\"ftas-chip ftas-chip-lineage\" title=\"")
					.add(AssetPanes.esc(AssetPanes.text(locale, scanned ? "assetForm.col.lineageOnly.notFound" : "assetForm.col.lineageOnly.unscanned"))).add("\">")
					.add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.col.lineageOnly"))).add("</span>");
				else pWriter.add("<span class=\"muted small\">").add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.col.notProfiled"))).add("</span>");
				pWriter.add(AssetPanes.sparkline(history.get(c.getOccurrencePrimaryKey().format()), locale));
				pWriter.add("</td></tr>");
			}
			pWriter.add("</tbody></table></div>");
		}
	}

	// ------------------------------------------------------------------ lineage

	/** A side of the map lists its assets flat up to this count, grouped by source above it. */
	static final int MAP_FLAT_MAX = 8;
	/** Assets shown per source group before "Show more". */
	static final int GROUP_PAGE = 8;
	/** Edge rows shown before "Show more"; grouped pairs start collapsed above this count. */
	static final int EDGE_PAGE = 50;
	/** Asset pairs shown before "Show more" when the edges are grouped. */
	static final int PAIR_PAGE = 25;
	/** The edge tables group their rows by linked asset above this count. */
	static final int GROUP_EDGES_ABOVE = 20;
	/** Impact items listed before "Show more". */
	static final int IMPACT_PAGE = 50;
	/** The impact walk stops at this many columns or assets. */
	static final int IMPACT_LIMIT = Lineage.MAX_IMPACTS;
	/** Edge rows written per direction; the rest is counted and left to the LineageEdge table. */
	static final int EDGE_RENDER_LIMIT = 2000;

	/** lineage.js, read once from the classpath. */
	static volatile String lineageScriptCache;

	/** Most queried first, then by qualified name. */
	static final Comparator<Adaptation> BY_POPULARITY = new Comparator<Adaptation>()
	{
		@Override
		public int compare(final Adaptation a, final Adaptation b)
		{
			final int c = Integer.compare(FormHtml.number(FormHtml.value(b, CatalogPaths.Asset.QUERY_COUNT_30D)), FormHtml.number(FormHtml.value(a, CatalogPaths.Asset.QUERY_COUNT_30D)));
			return c != 0 ? c : AssetPanes.text(a, CatalogPaths.Asset.QUALIFIED_NAME).compareToIgnoreCase(AssetPanes.text(b, CatalogPaths.Asset.QUALIFIED_NAME));
		}
	};

	/**
	 * The lineage tab, built to stay readable with hundreds of links: map sides grouped by source past
	 * a few assets, a text/origin/job/depth filter applied by lineage.js, "show more" paging on every
	 * list, edge tables grouped by linked asset, and one bounded breadth-first impact walk.
	 */
	static final class LineagePane implements UIFormPane
	{
		@Override
		public void writePane(final UIFormPaneWriter pWriter, final UIFormContext pContext)
		{
			FormHtml.head(pWriter, pContext);
			final Locale locale = pContext.getLocale();
			final Adaptation asset = pContext.getCurrentRecord();
			if (asset == null || pContext.isCreatingRecord())
			{
				pWriter.add("<div class=\"ftas-empty\">").add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.saveFirst"))).add("</div>");
				return;
			}
			final Adaptation dataset = asset.getContainer();
			final String id = asset.getOccurrencePrimaryKey().format();
			// audit D-09: edges read under the reader's session, and an end of an edge it may not read shows as "?"
			final com.orchestranetworks.service.Session reader = pContext.getSession();
			final Lookups lookups = new Lookups(dataset, reader);
			final Request in = ExplorerReads.of(dataset.getTable(CatalogPaths.LINEAGE_EDGE), reader);
			in.setXPathFilter("./toAsset=" + FormHtml.quote(id) + " and ./active=true");
			final Request out = ExplorerReads.of(dataset.getTable(CatalogPaths.LINEAGE_EDGE), reader);
			out.setXPathFilter("./fromAsset=" + FormHtml.quote(id) + " and ./active=true");
			// second pass of 2026-10-14: an edge whose end or state is hidden from the reader on that edge is not this asset's
			final List<Adaptation> upstream = AssetPanes.visible(reader, AssetPanes.rows(in), "./toAsset and ./active");
			final List<Adaptation> downstream = AssetPanes.visible(reader, AssetPanes.rows(out), "./fromAsset and ./active");
			DirectLineageGraph.write(pWriter, pContext, lookups, upstream, downstream);
			pWriter.add("<details class='ftas-association'><summary>").add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.lineage.details"))).add("</summary>");
			// one walk from the asset and all its columns: breadth-first, batched requests, bounded
			final List<Lineage.Impact> impacts = AssetPanes.readable(reader, Lineage.downstream(dataset, AssetPanes.rows(AssetPanes.columnsOf(dataset, id, reader)),
				Collections.singletonList(asset), AssetPanes.IMPACT_LIMIT, reader));
			pWriter.add("<div class=\"ftas-association ftln\" data-label-more=\"").add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.lineage.more", "{0}", "{1}")))
				.add("\" data-label-links=\"").add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.lineage.links", "{0}"))).add("\" data-label-shown=\"")
				.add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.lineage.shown", "{0}", "{1}")))
				// audit D-23: the texts of the graph lineage.js draws, from the bundle in the user's locale
				.add("\" data-messages=\"").add(AssetPanes.esc(Messages.dictionary(AssetPanes.class, locale, "lineage.js."))).add("\"><header><h2>")
				.add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.lineage.title"))).add("</h2><p>").add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.lineage.help")))
				.add("</p></header>");
			if (!upstream.isEmpty() || !downstream.isEmpty())
			{
				AssetPanes.toolbar(pWriter, lookups, upstream, downstream, !impacts.isEmpty(), locale);
			}
			// the map: upstream assets | this asset | downstream assets
			final Map<String, Adaptation> upAssets = AssetPanes.endpoints(lookups, upstream, CatalogPaths.LineageEdge.FROM_ASSET);
			final Map<String, Adaptation> downAssets = AssetPanes.endpoints(lookups, downstream, CatalogPaths.LineageEdge.TO_ASSET);
			pWriter.add("<div class=\"ftas-map\"><div class=\"ftas-map-col\"><h4>").add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.lineage.upstream")))
				.add(AssetPanes.count(upAssets.size())).add("</h4>");
			AssetPanes.side(pWriter, lookups, upAssets, upstream, CatalogPaths.LineageEdge.FROM_ASSET, locale);
			pWriter.add("</div><div class=\"ftas-map-arrow\">").add(upAssets.isEmpty() ? "" : "&#10140;").add("</div><div class=\"ftas-map-col ftas-map-self\"><h4>&nbsp;</h4><div class=\"ftas-node ftas-node-self\"><span>")
				.add(AssetPanes.esc(AssetPanes.text(locale, "kind." + MarketplaceUserService.fallback(AssetPanes.text(asset, CatalogPaths.Asset.KIND), "OTHER")))).add("</span><b>")
				.add(AssetPanes.esc(AssetPanes.text(asset, CatalogPaths.Asset.QUALIFIED_NAME))).add("</b></div></div><div class=\"ftas-map-arrow\">").add(downAssets.isEmpty() ? "" : "&#10140;")
				.add("</div><div class=\"ftas-map-col\"><h4>").add(AssetPanes.esc(AssetPanes.text(locale, "assetForm.lineage.downstream"))).add(AssetPanes.count(downAssets.size())).add("</h4>");
			AssetPanes.side(pWriter, lookups, downAssets, downstream, CatalogPaths.LineageEdge.TO_ASSET, locale);
			pWriter.add("</div></div>");
			AssetPanes.impact(pWriter, impacts, locale);
			AssetPanes.edges(pWriter, lookups, upstream, locale, "assetForm.lineage.edgesIn", true);
			AssetPanes.edges(pWriter, lookups, downstream, locale, "assetForm.lineage.edgesOut", false);
			pWriter.add("</div>");
			pWriter.addJS_cr(AssetPanes.lineageScript());
			pWriter.add("</details>");
		}
	}

	/**
	 * Per-render cache of the records the lineage tab resolves again and again (the same asset, column
	 * or job appears on many edges). Package-private members: read from the pane code.
	 */
	static final class Lookups
	{
		final Adaptation dataset;
		/** Audit D-09: when set, a record this session may not read resolves to null (an edge's end then shows as "?"). */
		final com.orchestranetworks.service.Session reader;
		final Map<String, Adaptation> cache = new HashMap<String, Adaptation>();

		Lookups(final Adaptation pDataset)
		{
			this(pDataset, null);
		}

		Lookups(final Adaptation pDataset, final com.orchestranetworks.service.Session pReader)
		{
			this.dataset = pDataset;
			this.reader = pReader;
		}

		Adaptation get(final Path pTable, final String pId)
		{
			if (pId == null) return null;
			final String key = pTable.format() + "|" + pId;
			if (!this.cache.containsKey(key))
			{
				final Adaptation found = this.dataset.getTable(pTable).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pId));
				// rule of 2026-10-14 (second pass): EBX's answer for every reader, administrators included (record rules apply to them too)
				this.cache.put(key, found == null || this.reader == null || com.on.ebx.catalog.ebx.CatalogAccess.canRead(this.reader, found) ? found : null);
			}
			return this.cache.get(key);
		}

		Adaptation asset(final String pId)
		{
			return this.get(CatalogPaths.ASSET, pId);
		}

		String endpoint(final Adaptation pEdge, final Path pAssetPath, final Path pColumnPath)
		{
			final Adaptation asset = this.asset(pEdge.getString(pAssetPath));
			final Adaptation column = pColumnPath == null ? null : this.get(CatalogPaths.COLUMN, pEdge.getString(pColumnPath));
			return (asset == null ? "?" : AssetPanes.text(asset, CatalogPaths.Asset.QUALIFIED_NAME)) + (column == null ? "" : "." + AssetPanes.text(column, CatalogPaths.Column.NAME));
		}

		String jobName(final String pJobId)
		{
			final Adaptation job = this.get(CatalogPaths.JOB, pJobId);
			return job == null ? "" : AssetPanes.text(job, CatalogPaths.Job.NAME) + " (" + AssetPanes.text(job, CatalogPaths.Job.ORCHESTRATOR) + ")";
		}
	}

	/** One edge prepared for its table row. */
	static final class EdgeRow
	{
		final Adaptation edge;
		final String otherId;
		final String otherName;
		final String from;
		final String to;

		EdgeRow(final Adaptation pEdge, final String pOtherId, final String pOtherName, final String pFrom, final String pTo)
		{
			this.edge = pEdge;
			this.otherId = pOtherId;
			this.otherName = pOtherName;
			this.from = pFrom;
			this.to = pTo;
		}
	}

	/** The rows on which no field the filter {@code pFilter} reads is hidden from the reader (record-dependent rules). */
	static List<Adaptation> visible(final com.orchestranetworks.service.Session pReader, final List<Adaptation> pRows, final String pFilter)
	{
		final com.on.ebx.catalog.ebx.FieldAccess access = com.on.ebx.catalog.ebx.FieldAccess.forSession(pReader);
		final List<Path> fields = ExplorerReads.fieldsOf(pFilter);
		final List<Adaptation> out = new ArrayList<Adaptation>();
		for (final Adaptation r : pRows)
			if (ExplorerReads.conditionVisible(access, r, fields)) out.add(r);
		return out;
	}

	/** Audit D-09: the impacts whose asset (and column) the reader may read; the others are left out. */
	static List<Lineage.Impact> readable(final com.orchestranetworks.service.Session pReader, final List<Lineage.Impact> pImpacts)
	{
		if (pReader == null)
		{
			return pImpacts;
		}
		final List<Lineage.Impact> out = new java.util.ArrayList<Lineage.Impact>();
		for (final Lineage.Impact impact : pImpacts)
		{
			if (com.on.ebx.catalog.ebx.CatalogAccess.canRead(pReader, impact.asset) && (impact.column == null || com.on.ebx.catalog.ebx.CatalogAccess.canRead(pReader, impact.column)))
			{
				out.add(impact);
			}
		}
		return out;
	}

	static Request columnsOf(final Adaptation pDataset, final String pAssetId, final com.orchestranetworks.service.Session pReader)
	{
		final Request request = ExplorerReads.of(pDataset.getTable(CatalogPaths.COLUMN), pReader);
		request.setXPathFilter("./asset=" + FormHtml.quote(pAssetId));
		return request;
	}

	static String count(final int pCount)
	{
		return pCount == 0 ? "" : " <i>" + pCount + "</i>";
	}

	/** {@code ORIGIN|jobId}: what lineage.js matches against the origin chips and the job select. */
	static String linkKey(final Adaptation pEdge)
	{
		final String job = FormHtml.str(pEdge, CatalogPaths.LineageEdge.JOB);
		return AssetPanes.text(pEdge, CatalogPaths.LineageEdge.ORIGIN) + "|" + (job == null ? "" : job);
	}

	/** Text filter, one chip per origin, job and depth selects. Chips and selects only appear when they can narrow something. */
	static void toolbar(final UIFormPaneWriter pWriter, final Lookups pLookups, final List<Adaptation> pUpstream, final List<Adaptation> pDownstream, final boolean pImpact,
		final Locale pLocale)
	{
		final Map<String, String> originLabels = new TreeMap<String, String>();
		final Map<String, Integer> originCounts = new HashMap<String, Integer>();
		final Map<String, String> jobs = new HashMap<String, String>();
		final List<Adaptation> all = new ArrayList<Adaptation>(pUpstream);
		all.addAll(pDownstream);
		for (final Adaptation e : all)
		{
			final String origin = AssetPanes.text(e, CatalogPaths.LineageEdge.ORIGIN);
			if (!origin.isEmpty())
			{
				if (!originLabels.containsKey(origin)) originLabels.put(origin, FormHtml.stripTags(FormHtml.display(e, CatalogPaths.LineageEdge.ORIGIN, pLocale)));
				originCounts.put(origin, Integer.valueOf(originCounts.containsKey(origin) ? originCounts.get(origin).intValue() + 1 : 1));
			}
			final String job = FormHtml.str(e, CatalogPaths.LineageEdge.JOB);
			if (job != null && !jobs.containsKey(job)) jobs.put(job, pLookups.jobName(job));
		}
		final String placeholder = AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.lineage.filter"));
		pWriter.add("<div class=\"ftln-bar\"><input type=\"search\" data-ftln=\"q\" placeholder=\"").add(placeholder).add("\" aria-label=\"").add(placeholder).add("\"/>");
		if (originLabels.size() > 1)
		{
			for (final Map.Entry<String, String> origin : originLabels.entrySet())
			{
				pWriter.add("<button type=\"button\" class=\"ftln-chip is-on\" aria-pressed=\"true\" data-origin=\"").add(AssetPanes.esc(origin.getKey())).add("\">")
					.add(AssetPanes.esc(MarketplaceUserService.fallback(origin.getValue(), origin.getKey()))).add("<b>").add(String.valueOf(originCounts.get(origin.getKey()))).add("</b></button>");
			}
		}
		if (jobs.size() > 1)
		{
			final List<Map.Entry<String, String>> sorted = new ArrayList<Map.Entry<String, String>>(jobs.entrySet());
			Collections.sort(sorted, new Comparator<Map.Entry<String, String>>()
			{
				@Override
				public int compare(final Map.Entry<String, String> a, final Map.Entry<String, String> b)
				{
					return a.getValue().compareToIgnoreCase(b.getValue());
				}
			});
			final String label = AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.lineage.job"));
			pWriter.add("<select data-ftln=\"job\" aria-label=\"").add(label).add("\"><option value=\"\">").add(AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.lineage.allJobs"))).add("</option>");
			for (final Map.Entry<String, String> job : sorted)
			{
				pWriter.add("<option value=\"").add(AssetPanes.esc(job.getKey())).add("\">").add(AssetPanes.esc(MarketplaceUserService.fallback(job.getValue(), job.getKey()))).add("</option>");
			}
			pWriter.add("</select>");
		}
		if (pImpact)
		{
			pWriter.add("<select data-ftln=\"depth\" aria-label=\"").add(AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.lineage.depthOption", Integer.valueOf(Lineage.MAX_DEPTH)))).add("\">");
			for (int depth = 1; depth <= Lineage.MAX_DEPTH; depth++)
			{
				pWriter.add("<option value=\"").add(String.valueOf(depth)).add("\"").add(depth == Lineage.MAX_DEPTH ? " selected" : "").add(">")
					.add(AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.lineage.depthOption", Integer.valueOf(depth)))).add("</option>");
			}
			pWriter.add("</select>");
		}
		pWriter.add("<span class=\"ftln-count\" data-ftln=\"count\" aria-live=\"polite\"></span></div>");
	}

	static Map<String, Adaptation> endpoints(final Lookups pLookups, final List<Adaptation> pEdges, final Path pAssetPath)
	{
		final Map<String, Adaptation> out = new LinkedHashMap<String, Adaptation>();
		for (final Adaptation e : pEdges)
		{
			final String id = e.getString(pAssetPath);
			if (id != null && !out.containsKey(id))
			{
				final Adaptation a = pLookups.asset(id);
				if (a != null) out.put(id, a);
			}
		}
		return out;
	}

	/** One side of the map: flat when short, otherwise one collapsible group per source, largest first, most queried assets first. */
	static void side(final UIFormPaneWriter pWriter, final Lookups pLookups, final Map<String, Adaptation> pAssets, final List<Adaptation> pEdges, final Path pAssetPath,
		final Locale pLocale)
	{
		if (pAssets.isEmpty())
		{
			pWriter.add("<div class=\"ftas-node ftas-node-none\">").add(AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.lineage.none"))).add("</div>");
			return;
		}
		// the origin|job pairs linking each asset, for the filters
		final Map<String, Set<String>> links = new HashMap<String, Set<String>>();
		for (final Adaptation e : pEdges)
		{
			final String assetId = e.getString(pAssetPath);
			if (assetId == null) continue;
			if (!links.containsKey(assetId)) links.put(assetId, new LinkedHashSet<String>());
			links.get(assetId).add(AssetPanes.linkKey(e));
		}
		final List<Adaptation> sorted = new ArrayList<Adaptation>(pAssets.values());
		Collections.sort(sorted, AssetPanes.BY_POPULARITY);
		if (sorted.size() <= AssetPanes.MAP_FLAT_MAX)
		{
			pWriter.add("<div class=\"ftln-page\" data-page=\"").add(String.valueOf(AssetPanes.MAP_FLAT_MAX)).add("\">");
			for (final Adaptation a : sorted) AssetPanes.node(pWriter, a, links.get(a.getOccurrencePrimaryKey().format()), pLocale);
			pWriter.add("<button type=\"button\" class=\"ftln-more\" hidden></button></div>");
			return;
		}
		final Map<String, List<Adaptation>> groups = new LinkedHashMap<String, List<Adaptation>>();
		for (final Adaptation a : sorted)
		{
			final String source = MarketplaceUserService.fallback(FormHtml.str(a, CatalogPaths.Asset.SOURCE), "");
			if (!groups.containsKey(source)) groups.put(source, new ArrayList<Adaptation>());
			groups.get(source).add(a);
		}
		final List<Map.Entry<String, List<Adaptation>>> ordered = new ArrayList<Map.Entry<String, List<Adaptation>>>(groups.entrySet());
		Collections.sort(ordered, new Comparator<Map.Entry<String, List<Adaptation>>>()
		{
			@Override
			public int compare(final Map.Entry<String, List<Adaptation>> a, final Map.Entry<String, List<Adaptation>> b)
			{
				return Integer.compare(b.getValue().size(), a.getValue().size());
			}
		});
		for (final Map.Entry<String, List<Adaptation>> group : ordered)
		{
			final Adaptation source = group.getKey().isEmpty() ? null : pLookups.get(CatalogPaths.SOURCE, group.getKey());
			final String label = source == null ? (group.getKey().isEmpty() ? AssetPanes.text(pLocale, "assetForm.lineage.otherSource") : group.getKey())
				: MarketplaceUserService.fallback(AssetPanes.text(source, CatalogPaths.Source.LABEL), group.getKey());
			final String platform = source == null ? "" : FormHtml.stripTags(FormHtml.display(source, CatalogPaths.Source.PLATFORM, pLocale));
			final int size = group.getValue().size();
			pWriter.add("<details class=\"ftln-group ftln-page\" data-page=\"").add(String.valueOf(AssetPanes.GROUP_PAGE)).add("\"").add(ordered.size() == 1 ? " open" : "")
				.add("><summary><span>").add(AssetPanes.esc(platform)).add("</span><b title=\"").add(AssetPanes.esc(label)).add("\">").add(AssetPanes.esc(label))
				.add("</b><i data-n>").add(String.valueOf(size)).add("</i></summary><div class=\"ftln-group-body\">");
			for (final Adaptation a : group.getValue()) AssetPanes.node(pWriter, a, links.get(a.getOccurrencePrimaryKey().format()), pLocale);
			pWriter.add("<button type=\"button\" class=\"ftln-more\" hidden></button></div></details>");
		}
	}

	static void node(final UIFormPaneWriter pWriter, final Adaptation pAsset, final Set<String> pLinks, final Locale pLocale)
	{
		final String name = AssetPanes.text(pAsset, CatalogPaths.Asset.QUALIFIED_NAME);
		final String owner = com.on.ebx.catalog.ebx.People.name(pAsset.getContainer(), AssetPanes.text(pAsset, CatalogPaths.Asset.OWNER));
		final StringBuilder links = new StringBuilder();
		if (pLinks != null) for (final String link : pLinks) links.append(links.length() > 0 ? " " : "").append(link);
		pWriter.add("<a class=\"ftas-node\" data-item href=\"").add(AssetPanes.esc(AssetPanes.recordURI(pAsset))).add("\" target=\"_top\" data-q=\"")
			.add(AssetPanes.esc((name + " " + AssetPanes.text(pAsset, CatalogPaths.Asset.BUSINESS_NAME) + " " + owner).toLowerCase(Locale.ENGLISH))).add("\" data-links=\"")
			.add(AssetPanes.esc(links.toString())).add("\"><span>")
			.add(AssetPanes.esc(AssetPanes.text(pLocale, "kind." + MarketplaceUserService.fallback(AssetPanes.text(pAsset, CatalogPaths.Asset.KIND), "OTHER")))).add("</span><b>")
			.add(AssetPanes.esc(name)).add("</b><small>").add(AssetPanes.esc(owner)).add("</small></a>");
	}

	/** The transitive impact, nearest first, paged; the depth select narrows it. */
	static void impact(final UIFormPaneWriter pWriter, final List<Lineage.Impact> pImpacts, final Locale pLocale)
	{
		final boolean truncated = pImpacts.size() >= AssetPanes.IMPACT_LIMIT;
		final Object total = truncated ? (Object) (AssetPanes.IMPACT_LIMIT + "+") : (Object) Integer.valueOf(pImpacts.size());
		pWriter.add("<div class=\"ftas-impact\"><b>").add(AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.lineage.impact", total))).add("</b>");
		if (!pImpacts.isEmpty())
		{
			pWriter.add("<span>").add(AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.lineage.impactHelp"))).add("</span>");
			if (truncated)
			{
				pWriter.add("<div class=\"ftln-note\">").add(AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.lineage.impactTruncated", Integer.valueOf(AssetPanes.IMPACT_LIMIT)))).add("</div>");
			}
			pWriter.add("<div class=\"ftln-page\" data-page=\"").add(String.valueOf(AssetPanes.IMPACT_PAGE)).add("\"><ul>");
			for (final Lineage.Impact i : pImpacts)
			{
				final String owner = com.on.ebx.catalog.ebx.People.name(i.asset.getContainer(), AssetPanes.text(i.asset, CatalogPaths.Asset.OWNER));
				pWriter.add("<li data-item data-depth=\"").add(String.valueOf(i.depth)).add("\" data-q=\"").add(AssetPanes.esc((i.label() + " " + owner).toLowerCase(Locale.ENGLISH))).add("\">")
					.add(AssetPanes.esc(i.label())).add(owner.isEmpty() ? "" : " <em>(" + AssetPanes.esc(owner) + ")</em>")
					.add(i.depth > 1 ? " <small>" + AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.lineage.hops", Integer.valueOf(i.depth))) + "</small>" : "").add("</li>");
			}
			pWriter.add("</ul><button type=\"button\" class=\"ftln-more\" hidden></button><div class=\"ftln-nomatch\" data-nomatch hidden>")
				.add(AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.lineage.noMatch"))).add("</div></div>");
		}
		pWriter.add("</div>");
	}

	/**
	 * Column-level edges sorted by linked asset. Past {@link #GROUP_EDGES_ABOVE} rows they are grouped
	 * one tbody per linked asset (collapsed past {@link #EDGE_PAGE}); at most {@link #EDGE_RENDER_LIMIT}
	 * rows are written.
	 */
	static void edges(final UIFormPaneWriter pWriter, final Lookups pLookups, final List<Adaptation> pEdges, final Locale pLocale, final String pTitleKey, final boolean pIncoming)
	{
		pWriter.add("<h3 class=\"ftas-subtitle\">").add(AssetPanes.esc(AssetPanes.text(pLocale, pTitleKey, Integer.valueOf(pEdges.size())))).add("</h3>");
		if (pEdges.isEmpty())
		{
			pWriter.add("<div class=\"ftas-empty\">").add(AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.lineage.noEdge"))).add("</div>");
			return;
		}
		final Path otherPath = pIncoming ? CatalogPaths.LineageEdge.FROM_ASSET : CatalogPaths.LineageEdge.TO_ASSET;
		final List<EdgeRow> rows = new ArrayList<EdgeRow>();
		final Set<String> pairs = new HashSet<String>();
		for (final Adaptation e : pEdges)
		{
			final String otherId = String.valueOf(e.getString(otherPath));
			final Adaptation other = pLookups.asset(otherId);
			rows.add(new EdgeRow(e, otherId, other == null ? "?" : AssetPanes.text(other, CatalogPaths.Asset.QUALIFIED_NAME),
				pLookups.endpoint(e, CatalogPaths.LineageEdge.FROM_ASSET, CatalogPaths.LineageEdge.FROM_COLUMN),
				pLookups.endpoint(e, CatalogPaths.LineageEdge.TO_ASSET, CatalogPaths.LineageEdge.TO_COLUMN)));
			pairs.add(otherId);
		}
		Collections.sort(rows, new Comparator<EdgeRow>()
		{
			@Override
			public int compare(final EdgeRow a, final EdgeRow b)
			{
				int c = a.otherName.compareToIgnoreCase(b.otherName);
				if (c == 0) c = a.otherId.compareTo(b.otherId);
				return c != 0 ? c : (a.from + " " + a.to).compareToIgnoreCase(b.from + " " + b.to);
			}
		});
		final boolean grouped = rows.size() > AssetPanes.GROUP_EDGES_ABOVE && pairs.size() < rows.size();
		final boolean collapsed = grouped && rows.size() > AssetPanes.EDGE_PAGE;
		final int written = Math.min(rows.size(), AssetPanes.EDGE_RENDER_LIMIT);
		final String toggle = AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.lineage.toggle"));
		pWriter.add("<div class=\"ftln-page\" data-page=\"").add(String.valueOf(grouped ? AssetPanes.PAIR_PAGE : AssetPanes.EDGE_PAGE))
			.add("\"><table class=\"ftas-table ftln-edges\"><thead><tr><th>").add(AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.lineage.from"))).add("</th><th></th><th>")
			.add(AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.lineage.to"))).add("</th><th>").add(AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.lineage.transformation"))).add("</th><th>")
			.add(AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.lineage.job"))).add("</th><th>").add(AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.lineage.origin"))).add("</th></tr></thead>");
		for (int i = 0; i < written;)
		{
			int j = i + 1;
			if (grouped)
			{
				while (j < written && rows.get(j).otherId.equals(rows.get(i).otherId)) j++;
			}
			pWriter.add("<tbody data-item").add(grouped ? " class=\"ftln-pair" + (collapsed ? " ftln-collapsed" : "") + "\"" : "").add(">");
			if (grouped)
			{
				final Adaptation other = pLookups.asset(rows.get(i).otherId);
				final String name = other == null ? AssetPanes.esc(rows.get(i).otherName)
					: "<a href=\"" + AssetPanes.esc(AssetPanes.recordURI(other)) + "\" target=\"_top\">" + AssetPanes.esc(rows.get(i).otherName) + "</a>";
				pWriter.add("<tr class=\"ftln-pair-head\" title=\"").add(toggle).add("\"><th colspan=\"6\"><span class=\"ftln-twisty\"></span>")
					.add(pIncoming ? "<b>" + name + "</b> &#10140;" : "&#10140; <b>" + name + "</b>").add("<i data-n>")
					.add(AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.lineage.links", Integer.valueOf(j - i)))).add("</i></th></tr>");
			}
			for (int k = i; k < j; k++) AssetPanes.edgeRow(pWriter, pLookups, rows.get(k));
			pWriter.add("</tbody>");
			i = j;
		}
		pWriter.add("</table><button type=\"button\" class=\"ftln-more\" hidden></button><div class=\"ftln-nomatch\" data-nomatch hidden>")
			.add(AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.lineage.noMatch"))).add("</div></div>");
		if (rows.size() > written)
		{
			pWriter.add("<div class=\"ftln-note\">").add(AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.lineage.edgesTruncated", Integer.valueOf(rows.size() - written)))).add(" <a href=\"")
				.add(AssetPanes.esc(FormHtml.tableURI(pLookups.dataset, CatalogPaths.LINEAGE_EDGE))).add("\" target=\"_top\">").add(AssetPanes.esc(AssetPanes.text(pLocale, "assetForm.lineage.openEdges")))
				.add("</a></div>");
		}
	}

	static void edgeRow(final UIFormPaneWriter pWriter, final Lookups pLookups, final EdgeRow pRow)
	{
		final Adaptation e = pRow.edge;
		final String job = pLookups.jobName(FormHtml.str(e, CatalogPaths.LineageEdge.JOB));
		final String transformation = AssetPanes.text(e, CatalogPaths.LineageEdge.TRANSFORMATION);
		pWriter.add("<tr data-from-asset=\"").add(AssetPanes.esc(pLookups.endpoint(e, CatalogPaths.LineageEdge.FROM_ASSET, null)))
			.add("\" data-to-asset=\"").add(AssetPanes.esc(pLookups.endpoint(e, CatalogPaths.LineageEdge.TO_ASSET, null)))
			.add("\" data-q=\"").add(AssetPanes.esc((pRow.from + " " + pRow.to + " " + transformation + " " + job).toLowerCase(Locale.ENGLISH))).add("\" data-link=\"")
			.add(AssetPanes.esc(AssetPanes.linkKey(e))).add("\"><td>").add(AssetPanes.esc(pRow.from)).add("</td><td class=\"ftas-arrow\">&#10140;</td><td>").add(AssetPanes.esc(pRow.to))
			.add("</td><td><code>").add(AssetPanes.esc(AssetPanes.text(e, CatalogPaths.LineageEdge.TRANSFORMATION_TYPE))).add("</code>")
			.add(transformation.isEmpty() ? "" : "<div class=\"small\">" + AssetPanes.esc(transformation) + "</div>").add("</td><td>").add(AssetPanes.esc(job))
			.add("</td><td><span class=\"ftas-chip\">").add(AssetPanes.esc(AssetPanes.text(e, CatalogPaths.LineageEdge.ORIGIN))).add("</span><div class=\"small muted\">")
			.add(AssetPanes.esc(AssetPanes.text(e, CatalogPaths.LineageEdge.LAST_SEEN))).add("</div></td></tr>");
	}

	static String endpoint(final Adaptation pDataset, final Adaptation pEdge, final Path pAssetPath, final Path pColumnPath)
	{
		return new Lookups(pDataset).endpoint(pEdge, pAssetPath, pColumnPath);
	}

	static String job(final Adaptation pDataset, final String pJobId)
	{
		return new Lookups(pDataset).jobName(pJobId);
	}

	/** lineage.js from the classpath, cached; empty when missing (the tab then shows everything, unfiltered). */
	static String lineageScript()
	{
		String script = AssetPanes.lineageScriptCache;
		if (script == null)
		{
			final StringBuilder sb = new StringBuilder();
			final InputStream stream = AssetPanes.class.getResourceAsStream("lineage.js");
			if (stream != null)
			{
				try
				{
					final Reader reader = new InputStreamReader(stream, "UTF-8");
					final char[] buffer = new char[8192];
					for (int n = reader.read(buffer); n >= 0; n = reader.read(buffer)) sb.append(buffer, 0, n);
				}
				catch (final IOException ex)
				{
					sb.setLength(0);
				}
				finally
				{
					try
					{
						stream.close();
					}
					catch (final IOException ex)
					{
						// nothing to do
					}
				}
			}
			script = sb.toString();
			AssetPanes.lineageScriptCache = script;
		}
		return script;
	}

}
