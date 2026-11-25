package com.on.ebx.catalog.ebx;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationHome;
import com.onwbp.adaptation.AdaptationName;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.Request;
import com.orchestranetworks.instance.HomeKey;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.LoggingCategory;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;

/**
 * Language-model pass of the classification: the columns that neither a detection pattern nor the
 * column name settled ({@link Tagging}) are sent to a large language model, which picks among the
 * catalog's active tags. Its answers become {@code TagSuggestion} rows of origin {@code LLM}, always
 * {@code PENDING} (never applied automatically), so they go through the tag review like any other.
 * <p>
 * The model is an {@code llm} connector of ebx-connectors (Claude, OpenAI, Azure OpenAI or any
 * OpenAI-compatible endpoint). Whether the pass runs, the connector, the sample values sent, the batch
 * size and the minimum confidence come from the record {@code DEFAULT} of the {@code TaggingSettings}
 * table (edited in the UI, read at every pass); without that record, from the system properties
 * {@code ebx.catalog.llm.connector} (empty = off), {@code .values}, {@code .maxValues},
 * {@code .batchSize}, {@code .minConfidence}. The technical knobs stay system properties. Since audit D-18 (wave 11) the
 * model is asked through ebx-connectors' contract ({@link LlmBridge}, operation {@code llm.ask}) whenever it is offered:
 * Connectors then calls the provider with its own client and key. Only with an older ebx-connectors (or
 * {@code -Debx.catalog.llm.via=direct}) does this class read the connector record as data (URL, authentication, key
 * decrypted with EBX's reversible encryption, properties {@code provider}, {@code model}, {@code temperature}...) and
 * speak the provider's chat API itself.
 * <p>
 * Calls happen outside the sampling transaction: a sampled column is queued, and the columns of one
 * asset are sent together {@code ebx.catalog.llm.debounceMs} (5000) after the last one arrived, by
 * batches of {@code ebx.catalog.llm.batchSize} (20). What leaves EBX: the tag list, the table's names, kind,
 * source, domain, row count, description and the names of all its columns, and for each column its name, type, business name, description and up to
 * {@code ebx.catalog.llm.maxValues} (5) sampled values, masked by default
 * ({@code ebx.catalog.llm.values} = {@code masked} | {@code none} | {@code raw}). Answers under
 * {@code ebx.catalog.llm.minConfidence} (50) are dropped. Nothing here ever fails a transaction:
 * errors are logged.
 */
public final class LlmTagging
{
	private LlmTagging()
	{
	}

	static final String SYSTEM = "You classify the columns of a data catalog against a fixed list of tags. You never invent a tag code. "
			+ "Answer with a single JSON object and nothing else." + PromptData.RULE;

	static final ObjectMapper MAPPER = new ObjectMapper();

	static final BackgroundWork WORK = new BackgroundWork("ebx-data-catalog-llm-tagging");

	/** Asset id → column id → sampled values already reduced by {@link #examples}; guarded by itself. */
	static final Map<String, Map<String, List<String>>> PENDING = new HashMap<String, Map<String, List<String>>>();
	static final Map<String, ScheduledFuture<?>> FUTURES = new HashMap<String, ScheduledFuture<?>>();

	/** Lot 19: column id → the reduced values of its last sample, kept a while for the on-demand pass (the sample row is blanked); guarded by itself. */
	static final Map<String, Recent> RECENT = new LinkedHashMap<String, Recent>(256, 0.75f, true)
	{
		private static final long serialVersionUID = 1L;

		@Override
		protected boolean removeEldestEntry(final Map.Entry<String, Recent> pEldest)
		{
			return this.size() > LlmTagging.RECENT_MAX;
		}
	};
	static final int RECENT_MAX = 50000;
	/** The umbrella tag {@link Tagging#apply} adds with every tag of its family. */
	static final String UMBRELLA = "PERSONAL_DATA";
	/** Asset id → time until which the automatic pass leaves it alone (an on-demand pass waits for its sample); guarded by itself. */
	static final Map<String, Long> HELD = new HashMap<String, Long>();

	static final class Recent
	{
		final List<String> values;
		final long at;

		Recent(final List<String> pValues, final long pAt)
		{
			this.values = pValues;
			this.at = pAt;
		}
	}

	static volatile Repository repository;
	static volatile Session session;

	// ------------------------------------------------------------------ settings

	static String setting(final String pName, final String pDefault)
	{
		final String value = System.getProperty("ebx.catalog.llm." + pName, pDefault);
		return value == null ? "" : value.trim();
	}

	static int intSetting(final String pName, final int pDefault)
	{
		try
		{
			return Integer.parseInt(LlmTagging.setting(pName, String.valueOf(pDefault)));
		}
		catch (final NumberFormatException ex)
		{
			return pDefault;
		}
	}

	/** The settings in force for one pass. */
	public static final class Settings
	{
		public boolean enabled;
		public String connector = "";
		public String values = "masked";
		public int maxValues = 5;
		public int batchSize = 20;
		public int minConfidence = 50;
		/** "TaggingSettings DEFAULT" or "system properties". */
		public String source;
	}

	/**
	 * The record {@code DEFAULT} of {@code TaggingSettings} when it exists (edited in the UI, read at every
	 * pass), else the system properties {@code ebx.catalog.llm.*}.
	 */
	public static Settings settings(final Repository pRepository)
	{
		final Adaptation catalog = LlmTagging.catalogDataset(pRepository == null ? LlmTagging.repository : pRepository);
		final Adaptation row = catalog == null || catalog.getSchemaNode().getNode(CatalogPaths.TAGGING_SETTINGS) == null ? null
			: catalog.getTable(CatalogPaths.TAGGING_SETTINGS).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(CatalogPaths.TaggingSettings.DEFAULT_CODE));
		if (row == null)
		{
			return LlmTagging.propertySettings();
		}
		final Settings s = new Settings();
		s.source = "TaggingSettings " + CatalogPaths.TaggingSettings.DEFAULT_CODE;
		final String connector = row.getString(CatalogPaths.TaggingSettings.LLM_CONNECTOR);
		s.connector = connector == null ? "" : connector.trim();
		// wave 12: no connector chosen = the default connection of ebx-connectors, which only its contract can name
		s.enabled = Boolean.TRUE.equals(row.get(CatalogPaths.TaggingSettings.LLM_ENABLED)) && (!s.connector.isEmpty() || LlmBridge.enabled());
		s.values = LlmTagging.valuesMode(row.getString(CatalogPaths.TaggingSettings.SAMPLE_VALUES));
		s.maxValues = Math.max(0, Math.min(20, LlmTagging.number(row.get(CatalogPaths.TaggingSettings.MAX_VALUES), 5)));
		s.batchSize = Math.max(1, LlmTagging.number(row.get(CatalogPaths.TaggingSettings.BATCH_SIZE), 20));
		s.minConfidence = Math.max(0, Math.min(100, LlmTagging.number(row.get(CatalogPaths.TaggingSettings.MIN_CONFIDENCE), 50)));
		return s;
	}

	/** The system properties alone: the fallback, and the values carried into the DEFAULT record when it is first created. */
	static Settings propertySettings()
	{
		final Settings s = new Settings();
		s.source = "system properties";
		s.connector = LlmTagging.setting("connector", "");
		s.enabled = !s.connector.isEmpty();
		s.values = LlmTagging.valuesMode(LlmTagging.setting("values", "masked"));
		s.maxValues = Math.max(0, LlmTagging.intSetting("maxValues", 5));
		s.batchSize = Math.max(1, LlmTagging.intSetting("batchSize", 20));
		s.minConfidence = LlmTagging.intSetting("minConfidence", 50);
		return s;
	}

	static int number(final Object pValue, final int pDefault)
	{
		return pValue instanceof Number ? ((Number) pValue).intValue() : pDefault;
	}

	/** The configured connector (used by the on-demand pass even when the automatic one is off); empty when none. */
	public static String connectorId()
	{
		return LlmTagging.settings(null).connector;
	}

	/**
	 * True when a pass has a model to ask: a connector chosen in the settings, or (wave 12) none chosen and ebx-connectors
	 * offering its contract, whose default connection is then used.
	 */
	public static boolean modelConfigured()
	{
		return !LlmTagging.connectorId().isEmpty() || LlmBridge.enabled();
	}

	/** True when the automatic pass runs after sampling. */
	public static boolean enabled()
	{
		return LlmTagging.settings(null).enabled;
	}

	/** {@code masked} (default), {@code none} or {@code raw}, whatever the case. */
	static String valuesMode(final String pMode)
	{
		final String mode = pMode == null ? "" : pMode.trim().toLowerCase(Locale.ENGLISH);
		return "none".equals(mode) || "raw".equals(mode) ? mode : "masked";
	}

	// ------------------------------------------------------------------ queue

	/** Repository startup: keeps the system session the background calls write with. */
	public static void install(final Repository pRepository, final Session pSession, final LoggingCategory pLog)
	{
		LlmTagging.repository = pRepository;
		LlmTagging.session = pSession;
		LlmTagging.WORK.start();
		final Settings settings = LlmTagging.settings(pRepository);
		if (!settings.enabled)
		{
			pLog.info("[data-catalog] language-model tagging off (" + settings.source + "; turn it on in Tagging settings)");
			return;
		}
		pLog.info("[data-catalog] language-model tagging with " + (settings.connector.isEmpty() ? "the default connector of ebx-connectors" : "connector " + settings.connector)
			+ ", sampled values sent " + settings.values + " (" + settings.source + ")");
	}

	/**
	 * Queues a column the patterns and the name did not settle. Returns false when the pass is off.
	 * The values are reduced here (masked, capped) because the sample row is blanked right after.
	 */
	public static boolean enqueue(final Repository pRepository, final Session pSession, final Adaptation pColumn, final List<String> pValues)
	{
		if (pColumn == null)
		{
			return false;
		}
		final Settings settings = LlmTagging.settings(pRepository);
		if (!settings.enabled)
		{
			return false;
		}
		final String assetId = pColumn.getString(CatalogPaths.Column.ASSET);
		if (assetId == null || assetId.trim().isEmpty() || LlmTagging.held(assetId))
		{
			return false;
		}
		final String columnId = pColumn.getOccurrencePrimaryKey().format();
		final List<String> values = LlmTagging.examples(pValues, settings);
		synchronized (LlmTagging.PENDING)
		{
			if (LlmTagging.repository == null)
			{
				LlmTagging.repository = pRepository;
			}
			if (LlmTagging.session == null)
			{
				LlmTagging.session = pSession;
			}
			Map<String, List<String>> columns = LlmTagging.PENDING.get(assetId);
			if (columns == null)
			{
				columns = new LinkedHashMap<String, List<String>>();
				LlmTagging.PENDING.put(assetId, columns);
			}
			columns.put(columnId, values);
			final ScheduledFuture<?> previous = LlmTagging.FUTURES.get(assetId);
			if (previous != null)
			{
				previous.cancel(false);
			}
			final ScheduledFuture<?> next = LlmTagging.WORK.schedule(new Flush(assetId), Math.max(0, LlmTagging.intSetting("debounceMs", 5000)), TimeUnit.MILLISECONDS);
			if (next == null)
			{
				// the repository is stopping: nothing will run, so nothing is kept
				LlmTagging.PENDING.remove(assetId);
				LlmTagging.FUTURES.remove(assetId);
				return false;
			}
			LlmTagging.FUTURES.put(assetId, next);
		}
		return true;
	}

	/**
	 * Repository shutdown or module unregistration: stops the thread of the automatic pass (the batches still
	 * waiting are dropped: the next sampling queues their columns again) and lets go of the repository and the
	 * session. True when the thread ended within the wait.
	 */
	public static boolean shutdown(final long pWaitMs)
	{
		final boolean ended = LlmTagging.WORK.stop(pWaitMs);
		synchronized (LlmTagging.PENDING)
		{
			LlmTagging.PENDING.clear();
			LlmTagging.FUTURES.clear();
		}
		LlmTagging.repository = null;
		LlmTagging.session = null;
		return ended;
	}

	// ------------------------------------------------------------------ on demand (lot 19)

	/** Keeps the reduced values of a sampled column (masked, capped or dropped as the settings say) for {@code ebx.catalog.llm.recentValuesMinutes} (60). */
	public static void remember(final Repository pRepository, final Adaptation pColumn, final List<String> pValues)
	{
		if (pColumn == null || pValues == null || pValues.isEmpty())
		{
			return;
		}
		final List<String> values = LlmTagging.examples(pValues, LlmTagging.settings(pRepository));
		synchronized (LlmTagging.RECENT)
		{
			LlmTagging.RECENT.put(pColumn.getOccurrencePrimaryKey().format(), new Recent(values, System.currentTimeMillis()));
		}
	}

	/** The kept values of a column's last sample; null when none or too old. */
	public static List<String> recentValues(final String pColumnId)
	{
		final long ttl = Math.max(1, LlmTagging.intSetting("recentValuesMinutes", 60)) * 60000L;
		synchronized (LlmTagging.RECENT)
		{
			final Recent recent = LlmTagging.RECENT.get(pColumnId);
			if (recent == null)
			{
				return null;
			}
			if (System.currentTimeMillis() - recent.at > ttl)
			{
				LlmTagging.RECENT.remove(pColumnId);
				return null;
			}
			return recent.values;
		}
	}

	/** Keeps the automatic pass off an asset for a while (an on-demand sample is running for it). */
	public static void holdAutomatic(final String pAssetId, final long pMillis)
	{
		synchronized (LlmTagging.HELD)
		{
			LlmTagging.HELD.put(pAssetId, Long.valueOf(System.currentTimeMillis() + pMillis));
		}
	}

	public static void releaseAutomatic(final String pAssetId)
	{
		synchronized (LlmTagging.HELD)
		{
			LlmTagging.HELD.remove(pAssetId);
		}
	}

	static boolean held(final String pAssetId)
	{
		synchronized (LlmTagging.HELD)
		{
			final Long until = LlmTagging.HELD.get(pAssetId);
			if (until == null)
			{
				return false;
			}
			if (until.longValue() < System.currentTimeMillis())
			{
				LlmTagging.HELD.remove(pAssetId);
				return false;
			}
			return true;
		}
	}

	/** Why the on-demand pass cannot run (no connector chosen, connector unusable); null when it can. */
	public static String unavailable(final Repository pRepository)
	{
		return LlmTagging.unavailable(pRepository, null);
	}

	/**
	 * Why the on-demand pass cannot run, said in the language of that session (null: the module's): no connector chosen and
	 * no contract to name ebx-connectors' default one, connector unusable, or (wave 12) a connection that answers fewer
	 * tokens than a pass needs. Null when it can.
	 */
	public static String unavailable(final Repository pRepository, final Session pSession)
	{
		final String connector = LlmTagging.settings(pRepository).connector;
		if (connector.isEmpty() && !LlmBridge.enabled())
		{
			return "no language-model connector chosen in Tagging settings";
		}
		try
		{
			Provider.load(pRepository, connector, pSession);
			return null;
		}
		catch (final RuntimeException ex)
		{
			return String.valueOf(ex.getMessage());
		}
	}

	/** {active columns, untagged ones without an open suggestion, ones whose last sample values are still kept} of an asset. */
	public static int[] columnCounts(final Adaptation pAsset)
	{
		final int[] out = new int[3];
		final Adaptation catalog = pAsset.getContainer();
		final Request request = catalog.getTable(CatalogPaths.COLUMN).createRequest();
		request.setXPathFilter("./asset='" + pAsset.getOccurrencePrimaryKey().format().replace("'", "''") + "'");
		for (final Adaptation column : Tagging.rows(request))
		{
			final String status = column.getString(CatalogPaths.Column.STATUS);
			if (status != null && !"ACTIVE".equals(status))
			{
				continue;
			}
			out[0]++;
			final String id = column.getOccurrencePrimaryKey().format();
			if (!Tagging.hasAnyTag(column) && !LlmTagging.hasOpenSuggestion(catalog, id))
			{
				out[1]++;
			}
			final List<String> values = LlmTagging.recentValues(id);
			if (values != null && !values.isEmpty())
			{
				out[2]++;
			}
		}
		return out;
	}

	/**
	 * The on-demand pass of the tag review: the untagged columns of an asset without an open suggestion, or
	 * all its active columns, with the values of their last sample when still kept. Nothing is written;
	 * every answer comes back in {@link Report#items} (the minimum confidence only marks the weak ones).
	 */
	public static Report preview(final Repository pRepository, final Session pSession, final String pAssetId, final boolean pAllColumns)
	{
		return LlmTagging.run(pRepository, pSession, pAssetId, LlmTagging.assetColumns(pRepository, pAssetId), LlmTagging.connectorId(), true, pAllColumns, 1);
	}

	static Map<String, List<String>> assetColumns(final Repository pRepository, final String pAssetId)
	{
		final Map<String, List<String>> columns = new LinkedHashMap<String, List<String>>();
		final Adaptation catalog = LlmTagging.catalogDataset(pRepository);
		if (catalog != null && pAssetId != null)
		{
			final Request request = catalog.getTable(CatalogPaths.COLUMN).createRequest();
			request.setXPathFilter("./asset='" + pAssetId.replace("'", "''") + "'");
			for (final Adaptation column : Tagging.rows(request))
			{
				final String id = column.getOccurrencePrimaryKey().format();
				final List<String> recent = LlmTagging.recentValues(id);
				columns.put(id, recent == null ? new ArrayList<String>() : recent);
			}
		}
		return columns;
	}

	/** Distinct non-empty values, capped, masked unless {@code values=raw}; none with {@code values=none}. */
	static List<String> examples(final List<String> pValues)
	{
		return LlmTagging.examples(pValues, LlmTagging.settings(null));
	}

	static List<String> examples(final List<String> pValues, final Settings pSettings)
	{
		final List<String> out = new ArrayList<String>();
		final String mode = pSettings.values;
		if (pValues == null || "none".equals(mode))
		{
			return out;
		}
		final Set<String> seen = new LinkedHashSet<String>();
		final int max = pSettings.maxValues;
		for (final String v : pValues)
		{
			if (seen.size() >= max)
			{
				break;
			}
			if (v == null || v.trim().isEmpty())
			{
				continue;
			}
			String value = v.trim();
			if (value.length() > 80)
			{
				value = value.substring(0, 80);
			}
			seen.add("raw".equals(mode) ? value : Tagging.mask(value));
		}
		out.addAll(seen);
		return out;
	}

	/** One debounced asset. */
	static final class Flush implements Runnable
	{
		final String assetId;

		Flush(final String pAssetId)
		{
			this.assetId = pAssetId;
		}

		@Override
		public void run()
		{
			final Map<String, List<String>> columns;
			synchronized (LlmTagging.PENDING)
			{
				columns = LlmTagging.PENDING.remove(this.assetId);
				LlmTagging.FUTURES.remove(this.assetId);
			}
			if (columns == null || columns.isEmpty())
			{
				return;
			}
			try
			{
				final Report report = LlmTagging.run(LlmTagging.repository, LlmTagging.session, this.assetId, columns, LlmTagging.connectorId(), false);
				if (report.errors.isEmpty())
				{
					LoggingCategory.getKernel().info("[data-catalog] language-model tagging of asset " + this.assetId + ": " + report.summary());
				}
				else
				{
					LoggingCategory.getKernel().warn("[data-catalog] language-model tagging of asset " + this.assetId + ": " + report.summary() + "; errors: " + report.errors);
				}
			}
			catch (final Throwable ex)
			{
				LoggingCategory.getKernel().error("[data-catalog] language-model tagging of asset " + this.assetId + " failed: " + ex, ex);
			}
		}
	}

	// ------------------------------------------------------------------ run

	/** What one pass did. */
	public static final class Report
	{
		public String connector;
		public String provider;
		public String model;
		public String values;
		public int columnsSent;
		public int calls;
		public int suggested;
		public int keptRejected;
		public int columnsWithValues;
		public int minConfidence;
		public boolean dryRun;
		/** Lot 19: the best answer per column and tag, with the column id and the evidence a suggestion would carry. */
		public final List<Proposal> items = new ArrayList<Proposal>();
		/** column, tag, confidence, reason: every answer kept, before the duplicate and rejection checks. */
		public final List<String[]> proposals = new ArrayList<String[]>();
		public final List<String> errors = new ArrayList<String>();
		public final List<String> outcomes = new ArrayList<String>();
		public int rejectedEntries;

		public String summary()
		{
			return this.columnsSent + " column(s) sent in " + this.calls + " call(s), " + this.proposals.size() + " tag(s) proposed, "
					+ (this.dryRun ? "dry run, nothing written" : this.suggested + " suggestion(s) written")
					+ (this.keptRejected == 0 ? "" : ", " + this.keptRejected + " rejected before and not proposed again");
		}

		public ObjectNode toJson()
		{
			final ObjectNode out = LlmTagging.MAPPER.createObjectNode();
			out.put("connector", this.connector);
			out.put("provider", this.provider);
			out.put("model", this.model);
			out.put("values", this.values);
			out.put("dryRun", this.dryRun);
			out.put("columnsSent", this.columnsSent);
			out.put("columnsWithValues", this.columnsWithValues);
			out.put("calls", this.calls);
			out.put("suggested", this.suggested);
			out.put("keptRejected", this.keptRejected);
			final ArrayNode proposals = out.putArray("proposals");
			for (final String[] p : this.proposals)
			{
				final ObjectNode o = proposals.addObject();
				o.put("column", p[0]);
				o.put("tag", p[1]);
				o.put("confidence", Integer.parseInt(p[2]));
				o.put("reason", p[3]);
			}
			final ArrayNode errors = out.putArray("errors");
			for (final String e : this.errors)
			{
				errors.add(e);
			}
			out.put("summary", this.summary());
			return out;
		}
	}

	/** One tag the model proposed for a column. */
	public static final class Proposal
	{
		public final String columnId;
		public final String columnName;
		public final String tag;
		public final int confidence;
		public final String reason;
		public final String evidence;

		Proposal(final String pColumnId, final String pColumnName, final String pTag, final int pConfidence, final String pReason, final String pEvidence)
		{
			this.columnId = pColumnId;
			this.columnName = pColumnName;
			this.tag = pTag;
			this.confidence = pConfidence;
			this.reason = pReason;
			this.evidence = pEvidence;
		}
	}

	/**
	 * Every active, untagged column of an asset, on request (REST), with the values of its last sample when
	 * they are still kept (lot 19; the sample row itself is blanked).
	 */
	public static Report runAsset(final Repository pRepository, final Session pSession, final String pAssetId, final String pConnector, final boolean pDryRun)
	{
		return LlmTagging.run(pRepository, pSession, pAssetId, LlmTagging.assetColumns(pRepository, pAssetId), pConnector, pDryRun);
	}

	/**
	 * True when a pattern or name suggestion already waits (or was accepted) on the column: the steward
	 * decides that one first, and a model call on it would only be skipped at write time.
	 */
	static boolean hasOpenSuggestion(final Adaptation pCatalog, final String pColumnId)
	{
		final Request request = pCatalog.getTable(CatalogPaths.TAG_SUGGESTION).createRequest();
		request.setXPathFilter("./column='" + pColumnId.replace("'", "''") + "'");
		for (final Adaptation suggestion : Tagging.rows(request))
		{
			if (!"REJECTED".equals(suggestion.getString(CatalogPaths.TagSuggestion.STATUS)))
			{
				return true;
			}
		}
		return false;
	}

	static Adaptation catalogDataset(final Repository pRepository)
	{
		return CatalogInstaller.dataset(pRepository);
	}

	static Report run(final Repository pRepository, final Session pSession, final String pAssetId, final Map<String, List<String>> pColumns,
		final String pConnector, final boolean pDryRun)
	{
		return LlmTagging.run(pRepository, pSession, pAssetId, pColumns, pConnector, pDryRun, false, -1);
	}

	/**
	 * @param pAllColumns also the columns that have a tag or an open suggestion (on-demand pass)
	 * @param pMinConfidence answers kept from this confidence; negative = the setting
	 */
	static Report run(final Repository pRepository, final Session pSession, final String pAssetId, final Map<String, List<String>> pColumns,
		final String pConnector, final boolean pDryRun, final boolean pAllColumns, final int pMinConfidence)
	{
		final Settings settings = LlmTagging.settings(pRepository);
		final Report report = new Report();
		report.connector = pConnector;
		report.values = settings.values;
		report.dryRun = pDryRun;
		report.minConfidence = settings.minConfidence;
		if (pRepository == null || pSession == null)
		{
			report.errors.add("no session yet: the module has not started");
			return report;
		}
		final Adaptation catalog = LlmTagging.catalogDataset(pRepository);
		if (catalog == null)
		{
			report.errors.add("dataset " + CatalogPaths.DATASET + " not found");
			return report;
		}
		final Adaptation asset = pAssetId == null ? null : catalog.getTable(CatalogPaths.ASSET).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pAssetId));
		if (asset == null)
		{
			report.errors.add("asset " + pAssetId + " not found");
			return report;
		}
		final Provider provider;
		try
		{
			provider = Provider.load(pRepository, pConnector, pSession);
		}
		catch (final IllegalStateException ex)
		{
			report.errors.add(ex.getMessage());
			return report;
		}
		report.connector = provider.connector;
		report.provider = provider.name;
		report.model = provider.model;
		final Map<String, Adaptation> tags = new LinkedHashMap<String, Adaptation>();
		for (final Adaptation tag : Tagging.rows(catalog.getTable(CatalogPaths.TAG).createRequest()))
		{
			if (Boolean.TRUE.equals(tag.get(CatalogPaths.Tag.ACTIVE)))
			{
				tags.put(tag.getString(CatalogPaths.Tag.CODE).toUpperCase(Locale.ENGLISH), tag);
			}
		}
		if (tags.isEmpty())
		{
			report.errors.add("no active tag in the catalog");
			return report;
		}
		final List<Adaptation> eligible = new ArrayList<Adaptation>();
		for (final String columnId : pColumns.keySet())
		{
			final Adaptation column = catalog.getTable(CatalogPaths.COLUMN).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(columnId));
			if (column == null || !pAllColumns && Tagging.hasAnyTag(column))
			{
				continue;
			}
			final String status = column.getString(CatalogPaths.Column.STATUS);
			if ((status == null || "ACTIVE".equals(status)) && (pAllColumns || !LlmTagging.hasOpenSuggestion(catalog, columnId)))
			{
				eligible.add(column);
				final List<String> values = pColumns.get(columnId);
				if (values != null && !values.isEmpty())
				{
					report.columnsWithValues++;
				}
			}
		}
		final int batch = settings.batchSize;
		final int minConfidence = pMinConfidence >= 0 ? pMinConfidence : settings.minConfidence;
		final String evidencePrefix = "Language model " + provider.connector + " (" + provider.model + "): ";
		final Map<String, Map<String, Tagging.Candidate>> found = new LinkedHashMap<String, Map<String, Tagging.Candidate>>();
		final int calls = (eligible.size() + batch - 1) / batch;
		for (int from = 0; from < eligible.size(); from += batch)
		{
			// audit D-24: progress of the background job, and its stop when cancelled (outside the catch below)
			CatalogJobs.step(from / batch, calls);
			final List<Adaptation> chunk = eligible.subList(from, Math.min(eligible.size(), from + batch));
			report.columnsSent += chunk.size();
			try
			{
				final String answer = provider.ask(LlmTagging.SYSTEM, LlmTagging.prompt(asset, chunk, pColumns, tags.values(), provider.language, settings.values));
				report.calls++;
				LlmTagging.parse(answer, chunk, tags, minConfidence, evidencePrefix, report, found);
			}
			catch (final Exception ex)
			{
				report.errors.add(String.valueOf(ex.getMessage()));
			}
		}
		CatalogJobs.step(calls, calls);
		// the PERSONAL_DATA umbrella comes with every tag of its family (Tagging.apply): an answer carrying it
		// next to such a tag, or on a column that already has one, is noise (seen on 2026-09-14: 9 of 17 answers)
		for (final Map.Entry<String, Map<String, Tagging.Candidate>> entry : found.entrySet())
		{
			if (!entry.getValue().containsKey(LlmTagging.UMBRELLA))
			{
				continue;
			}
			boolean covered = false;
			for (final Tagging.Candidate c : entry.getValue().values())
			{
				covered |= !LlmTagging.UMBRELLA.equals(c.tag.getString(CatalogPaths.Tag.CODE)) && LlmTagging.UMBRELLA.equals(c.tag.getString(CatalogPaths.Tag.FAMILY));
			}
			final Adaptation column = catalog.getTable(CatalogPaths.COLUMN).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(entry.getKey()));
			final Object current = column == null ? null : column.get(CatalogPaths.Column.TAGS);
			if (current instanceof List)
			{
				for (final Object code : (List<?>) current)
				{
					final Adaptation tag = tags.get(String.valueOf(code).toUpperCase(Locale.ENGLISH));
					covered |= tag != null && LlmTagging.UMBRELLA.equals(tag.getString(CatalogPaths.Tag.FAMILY));
				}
			}
			if (covered)
			{
				entry.getValue().remove(LlmTagging.UMBRELLA);
			}
		}
		for (final Map.Entry<String, Map<String, Tagging.Candidate>> entry : found.entrySet())
		{
			final Adaptation column = catalog.getTable(CatalogPaths.COLUMN).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(entry.getKey()));
			final String name = column == null ? entry.getKey() : LlmTagging.text(column, CatalogPaths.Column.NAME, 200);
			for (final Tagging.Candidate c : entry.getValue().values())
			{
				final String reason = c.evidence.startsWith(evidencePrefix) ? c.evidence.substring(evidencePrefix.length()) : c.evidence;
				report.items.add(new Proposal(entry.getKey(), name, c.tag.getString(CatalogPaths.Tag.CODE), c.confidence, reason, c.evidence));
			}
		}
		if (pDryRun || found.isEmpty())
		{
			return report;
		}
		final ProcedureResult result = ProgrammaticService.createForSession(pSession, catalog.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				for (final Map.Entry<String, Map<String, Tagging.Candidate>> entry : found.entrySet())
				{
					final Adaptation column = catalog.getTable(CatalogPaths.COLUMN).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(entry.getKey()));
					if (column == null)
					{
						continue;
					}
					final int[] counts = Tagging.write(pContext, catalog, column, entry.getValue().values());
					report.suggested += counts[0];
					report.keptRejected += counts[2];
				}
			}
		});
		if (result.hasFailed())
		{
			report.suggested = 0;
			report.errors.add("writing the suggestions failed: " + result.getExceptionFullMessage(Locale.ENGLISH));
		}
		return report;
	}

	static String prompt(final Adaptation pAsset, final List<Adaptation> pColumns, final Map<String, List<String>> pValues,
		final Iterable<Adaptation> pTags, final String pLanguage, final String pValuesMode)
	{
		final StringBuilder sb = new StringBuilder();
		PromptData.open(sb);
		sb.append("Tags (code | family | sensitivity | label: meaning):\n");
		for (final Adaptation tag : pTags)
		{
			sb.append("- ").append(PromptData.clean(tag.getString(CatalogPaths.Tag.CODE))).append(" | ").append(LlmTagging.text(tag, CatalogPaths.Tag.FAMILY, 40)).append(" | ")
				.append(LlmTagging.text(tag, CatalogPaths.Tag.SENSITIVITY, 40)).append(" | ").append(LlmTagging.text(tag, CatalogPaths.Tag.LABEL, 120));
			final String description = LlmTagging.text(tag, CatalogPaths.Tag.DESCRIPTION, 300);
			if (!description.isEmpty())
			{
				sb.append(": ").append(description);
			}
			sb.append('\n');
		}
		LlmTagging.appendTableContext(sb, pAsset);
		sb.append("\n\nColumns:\n");
		for (final Adaptation column : pColumns)
		{
			sb.append("- name: ").append(LlmTagging.text(column, CatalogPaths.Column.NAME, 200));
			final String type = LlmTagging.text(column, CatalogPaths.Column.DATA_TYPE, 40);
			final String nativeType = LlmTagging.text(column, CatalogPaths.Column.NATIVE_TYPE, 60);
			if (!type.isEmpty() || !nativeType.isEmpty())
			{
				sb.append("; type: ").append(type.isEmpty() ? nativeType : type + (nativeType.isEmpty() || nativeType.equalsIgnoreCase(type) ? "" : " (" + nativeType + ")"));
			}
			final String columnBusinessName = LlmTagging.text(column, CatalogPaths.Column.BUSINESS_NAME, 200);
			if (!columnBusinessName.isEmpty())
			{
				sb.append("; business name: ").append(columnBusinessName);
			}
			final String description = LlmTagging.text(column, CatalogPaths.Column.DESCRIPTION, 300);
			if (!description.isEmpty())
			{
				sb.append("; description: ").append(description);
			}
			final Object current = column.get(CatalogPaths.Column.TAGS);
			if (current instanceof List && !((List<?>) current).isEmpty())
			{
				// on demand, tagged columns are sent too: the model sees what is already there
				sb.append("; current tags: ");
				for (int i = 0; i < ((List<?>) current).size(); i++)
				{
					sb.append(i == 0 ? "" : ", ").append(PromptData.clean(String.valueOf(((List<?>) current).get(i))));
				}
			}
			final List<String> values = pValues.get(column.getOccurrencePrimaryKey().format());
			if (values != null && !values.isEmpty())
			{
				sb.append("; sample values").append("raw".equals(pValuesMode) ? "" : " (masked: shape only, a = lower-case letter, A = upper-case letter, 9 = digit, separators kept)").append(": ");
				for (int i = 0; i < values.size(); i++)
				{
					sb.append(i == 0 ? "" : ", ").append('"').append(PromptData.clean(values.get(i).replace("\"", "'"))).append('"');
				}
			}
			sb.append('\n');
		}
		PromptData.close(sb);
		sb.append("For each column, give the tags that clearly apply to what it contains, with a confidence from 0 to 100 and one short sentence of reason. ")
			.append("A column no tag applies to gets an empty list; do not tag on a vague resemblance. Use only the tag codes listed above. ")
			// seen on 2026-09-16: R_NAME of TPCH_SF1.REGION proposed as PERSON_NAME at 90 with the table name in the prompt
			.append("Read every column in the context of its table: the table name, its description and the other columns tell what one row is. ")
			.append("A generic column name (NAME, LABEL, CODE, DESCRIPTION, ADDRESS, PHONE, EMAIL...) describes the thing the table holds: ")
			.append("the NAME of a REGION, PRODUCT or COMPANY table is the name of a region, product or company, not of a person. ")
			.append("Give a tag of the PERSONAL_DATA family only when the rows are people (customers, employees, contacts, patients...) or the values clearly show it, ")
			.append("and say in the reason what the column holds in this table. ")
			.append("PERSONAL_DATA is added automatically with every tag of the PERSONAL_DATA family: give it only to a column that holds personal data no more specific tag describes.");
		if (pLanguage != null && !pLanguage.isEmpty())
		{
			sb.append(" Write the reasons in ").append(pLanguage).append('.');
		}
		sb.append("\nAnswer as JSON: {\"columns\": [{\"name\": \"<column name exactly as given>\", \"tags\": [{\"code\": \"<tag code>\", \"confidence\": <0-100>, \"reason\": \"<one sentence>\"}]}]}");
		return sb.toString();
	}

	/** The table the columns belong to: names, source, size, domain, description and every column name, so a generic name is read in context. */
	static void appendTableContext(final StringBuilder pSb, final Adaptation pAsset)
	{
		final String physicalName = LlmTagging.text(pAsset, CatalogPaths.Asset.PHYSICAL_NAME, 200);
		final String qualifiedName = LlmTagging.text(pAsset, CatalogPaths.Asset.QUALIFIED_NAME, 300);
		pSb.append("\nTable: ").append(physicalName.isEmpty() ? qualifiedName : physicalName);
		final String businessName = LlmTagging.text(pAsset, CatalogPaths.Asset.BUSINESS_NAME, 200);
		if (!businessName.isEmpty())
		{
			pSb.append(" (business name: ").append(businessName).append(')');
		}
		final List<String> details = new ArrayList<String>();
		if (!qualifiedName.isEmpty() && !qualifiedName.equals(physicalName))
		{
			details.add("qualified name " + qualifiedName);
		}
		final String kind = LlmTagging.text(pAsset, CatalogPaths.Asset.KIND, 40);
		if (!kind.isEmpty())
		{
			details.add("kind " + kind);
		}
		final Adaptation catalog = pAsset.getContainer();
		final String source = LlmTagging.label(catalog, CatalogPaths.SOURCE, pAsset.getString(CatalogPaths.Asset.SOURCE), CatalogPaths.Source.LABEL);
		if (!source.isEmpty())
		{
			final String platform = LlmTagging.label(catalog, CatalogPaths.SOURCE, pAsset.getString(CatalogPaths.Asset.SOURCE), CatalogPaths.Source.PLATFORM);
			details.add("source " + source + (platform.isEmpty() ? "" : " (" + platform + ")"));
		}
		final String domain = LlmTagging.label(catalog, CatalogPaths.DOMAIN, pAsset.getString(CatalogPaths.Asset.DOMAIN), CatalogPaths.Domain.LABEL);
		if (!domain.isEmpty())
		{
			details.add("domain " + domain);
		}
		final String rows = LlmTagging.text(pAsset, CatalogPaths.Asset.ROW_COUNT, 20);
		if (!rows.isEmpty())
		{
			details.add(rows + " rows");
		}
		if (!details.isEmpty())
		{
			pSb.append("; ").append(String.join("; ", details));
		}
		final String description = LlmTagging.text(pAsset, CatalogPaths.Asset.DESCRIPTION, 500);
		if (!description.isEmpty())
		{
			pSb.append("\nTable description: ").append(description);
		}
		// the batch may hold only some of the columns: the model sees them all by name
		final Request request = catalog.getTable(CatalogPaths.COLUMN).createRequest();
		request.setXPathFilter("./asset='" + pAsset.getOccurrencePrimaryKey().format().replace("'", "''") + "'");
		final StringBuilder names = new StringBuilder();
		int count = 0;
		for (final Adaptation column : Tagging.rows(request))
		{
			if (count++ == 80)
			{
				names.append(", ...");
				break;
			}
			names.append(names.length() == 0 ? "" : ", ").append(LlmTagging.text(column, CatalogPaths.Column.NAME, 100));
		}
		if (names.length() > 0)
		{
			pSb.append("\nAll columns of the table: ").append(names);
		}
	}

	/** A text field of the record a foreign key points to, or "" (no key, no record, no such field). */
	private static String label(final Adaptation pCatalog, final Path pTable, final String pKey, final Path pField)
	{
		if (pKey == null || pKey.trim().isEmpty())
		{
			return "";
		}
		final Adaptation record = pCatalog.getTable(pTable).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pKey));
		return record == null ? "" : LlmTagging.text(record, pField, 120);
	}

	static void parse(final String pAnswer,final List<Adaptation> pColumns, final Map<String, Adaptation> pTags, final int pMinConfidence,
		final String pEvidencePrefix, final Report pReport, final Map<String, Map<String, Tagging.Candidate>> pFound)
	{
		final JsonNode root = LlmTagging.jsonOf(pAnswer);
		final JsonNode columns = root == null ? null : root.get("columns");
		if (columns == null || !columns.isArray())
		{
			final String text = pAnswer == null ? "" : pAnswer.trim();
			throw new IllegalStateException("the model did not answer with the expected JSON: " + (text.length() > 200 ? text.substring(0, 200) + "..." : text));
		}
		final Map<String, Adaptation> byName = new HashMap<String, Adaptation>();
		for (final Adaptation column : pColumns)
		{
			byName.put(LlmTagging.text(column, CatalogPaths.Column.NAME, 1000).toLowerCase(Locale.ENGLISH), column);
		}
		final Set<String> answered = new LinkedHashSet<String>();
		for (final JsonNode answer : columns)
		{
			final String name = answer.path("name").asText(answer.path("column").asText("")).trim();
			final Adaptation column = byName.get(name.toLowerCase(Locale.ENGLISH));
			final JsonNode tags = answer.get("tags");
			if (column == null || tags == null || !tags.isArray())
			{
				pReport.rejectedEntries++;
				continue;
			}
			answered.add(name.toLowerCase(Locale.ENGLISH));
			int acceptedEntries = 0;
			final String columnId = column.getOccurrencePrimaryKey().format();
			for (final JsonNode t : tags)
			{
				final String code = t.path("code").asText("").trim().toUpperCase(Locale.ENGLISH);
				final Adaptation tag = pTags.get(code);
				final int confidence = LlmTagging.confidence(t.get("confidence"));
				if (tag == null || confidence < pMinConfidence)
				{
					pReport.rejectedEntries++;
					continue;
				}
				String reason = t.path("reason").asText("").trim();
				if (reason.length() > 500)
				{
					reason = reason.substring(0, 500);
				}
				Map<String, Tagging.Candidate> forColumn = pFound.get(columnId);
				if (forColumn == null)
				{
					forColumn = new LinkedHashMap<String, Tagging.Candidate>();
					pFound.put(columnId, forColumn);
				}
				final Tagging.Candidate previous = forColumn.get(code);
				if (previous == null || previous.confidence < confidence)
				{
					forColumn.put(code, new Tagging.Candidate(tag, "LLM", confidence, pEvidencePrefix + (reason.isEmpty() ? "no reason given" : reason)));
					pReport.proposals.add(new String[] { name, code, String.valueOf(confidence), reason });
				}
				acceptedEntries++;
			}
			pReport.outcomes.add(LlmTagging.text(column,CatalogPaths.Column.NAME,1000)+": "+(tags.size()==0?"Model returned no applicable tag (not a non-sensitive clearance)":acceptedEntries+" valid tag proposal(s); "+(tags.size()-acceptedEntries)+" discarded"));
		}
		for (Map.Entry<String,Adaptation> entry : byName.entrySet())
			if(!answered.contains(entry.getKey()))pReport.outcomes.add(LlmTagging.text(entry.getValue(),CatalogPaths.Column.NAME,1000)+": No valid column answer returned");
	}

	/** 0-100; a fraction (0.85) is read as a share. */
	static int confidence(final JsonNode pValue)
	{
		if (pValue == null || pValue.isNull())
		{
			return 0;
		}
		double d = pValue.isTextual() ? LlmTagging.parseDouble(pValue.asText().replace("%", "").trim()) : pValue.asDouble();
		if (d > 0 && d < 1 || d == 1 && (pValue.isFloatingPointNumber() || pValue.isTextual() && pValue.asText().contains(".")))
		{
			d = d * 100;
		}
		return (int) Math.max(0, Math.min(100, Math.round(d)));
	}

	static double parseDouble(final String pText)
	{
		try
		{
			return Double.parseDouble(pText);
		}
		catch (final NumberFormatException ex)
		{
			return 0;
		}
	}

	/** The JSON object in an answer, code fences and surrounding prose tolerated. */
	static JsonNode jsonOf(final String pText)
	{
		if (pText == null)
		{
			return null;
		}
		final String t = pText.trim();
		final int open = t.indexOf('{');
		final int close = t.lastIndexOf('}');
		if (open < 0 || close <= open)
		{
			return null;
		}
		try
		{
			return LlmTagging.MAPPER.readTree(t.substring(open, close + 1));
		}
		catch (final IOException ex)
		{
			return null;
		}
	}

	static String text(final Adaptation pRecord, final Path pPath, final int pMax)
	{
		final Object value = pRecord.getSchemaNode().getNode(pPath) == null ? null : pRecord.get(pPath);
		if (value == null)
		{
			return "";
		}
		final String text = String.valueOf(value).replaceAll("\\s+", " ").trim();
		// every value read here may end up in a prompt: a prompt marker inside it is broken up (see PromptData)
		return PromptData.clean(text.length() > pMax ? text.substring(0, pMax) + "..." : text);
	}

	// ------------------------------------------------------------------ provider

	/** The llm connector of ebx-connectors, read as data, and the chat call of its provider. */
	static final class Provider
	{
		String connector;
		String name;
		String baseUrl;
		String authType;
		String apiKeyHeader;
		String apiKey;
		String model;
		String language;
		Map<String, String> properties = new HashMap<String, String>();
		int connectTimeout;
		int readTimeout;
		/** Audit D-18 (wave 11): the call goes through ebx-connectors' contract ({@link LlmBridge}); no key is read here. */
		boolean viaContract;
		/** Who asks the model through the contract: the person, or the module's system session for the automatic pass. */
		Session session;
		/** The answer size asked: {@code ebx.catalog.llm.maxTokens} (4096), or the connector's {@code maxTokens} when larger. */
		int maxTokens;

		/** The connector, asked by the module (the automatic pass, the status checks). */
		static Provider load(final Repository pRepository, final String pConnector)
		{
			return Provider.load(pRepository, pConnector, null);
		}

		/** The connector, asked by that session (null: the module's own). */
		static Provider load(final Repository pRepository, final String pConnector, final Session pSession)
		{
			final boolean none = pConnector == null || pConnector.trim().isEmpty();
			if (LlmBridge.enabled())
			{
				// audit D-18 (wave 11): Connectors describes the connector and calls the model; the catalog reads no key.
				// Wave 12: none chosen = the default connection of ebx-connectors (field default of llm.connectors)
				return Provider.fromContract(pRepository, none ? "" : pConnector.trim(), pSession);
			}
			if (none)
			{
				throw new IllegalStateException("no connector: set -Debx.catalog.llm.connector (or ?connector=) to the id of an llm connector of ebx-connectors");
			}
			// audit D-18: the connector rows are read as data; a Connectors model without what is read here turns the passes off, said in clear
			final Adaptation connectors = ConnectorsContract.dataset(pRepository, ConnectorsContract.Feature.LANGUAGE_MODEL);
			if (connectors == null)
			{
				throw new IllegalStateException(ConnectorsContract.unavailable(pRepository, ConnectorsContract.Feature.LANGUAGE_MODEL));
			}
			final String id = pConnector.trim();
			final Adaptation row = connectors.getTable(CatalogFlows.CONNECTOR).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(id));
			if (row == null)
			{
				throw new IllegalStateException("no connector '" + id + "' in ebx-connectors");
			}
			final String type = LlmTagging.text(row, ConnectorsContract.Connector.TYPE, 100).toLowerCase(Locale.ENGLISH);
			if (!"llm".equals(type))
			{
				throw new IllegalStateException("connector " + id + " is of type " + type + ", not llm");
			}
			if (Boolean.FALSE.equals(row.get(ConnectorsContract.Connector.ACTIVE)))
			{
				throw new IllegalStateException("connector " + id + " is inactive");
			}
			final Provider p = new Provider();
			p.connector = id;
			p.session = pSession == null ? LlmTagging.session : pSession;
			Provider.readProperties(connectors, id, p.properties, true);
			String url = LlmTagging.text(row, ConnectorsContract.Connector.BASE_URL, 2000);
			while (url.endsWith("/"))
			{
				url = url.substring(0, url.length() - 1);
			}
			if (url.isEmpty())
			{
				throw new IllegalStateException("connector " + id + " has no base URL");
			}
			p.baseUrl = url;
			final String declared = p.property("provider", "auto").toLowerCase(Locale.ENGLISH);
			if (!"auto".equals(declared))
			{
				p.name = declared;
			}
			else
			{
				p.name = Provider.fromUrl(url.toLowerCase(Locale.ENGLISH));
			}
			p.model = p.property("model", Provider.defaultModel(p.name));
			final String language = p.property("language", "");
			// the seeded default ("the language of the text") says nothing a model can act on here
			p.language = language.toLowerCase(Locale.ENGLISH).startsWith("the language") ? "" : language;
			p.authType = LlmTagging.text(row, ConnectorsContract.Connector.AUTH_TYPE, 40).toUpperCase(Locale.ENGLISH);
			p.apiKeyHeader = LlmTagging.text(row, ConnectorsContract.Connector.API_KEY_HEADER, 100);
			p.maxTokens = Provider.maxTokens(p);
			if (!"NONE".equals(p.authType))
			{
				p.apiKey = Provider.secret(row.getString(ConnectorsContract.Connector.API_KEY));
				final String key = p.apiKey == null ? "" : p.apiKey.trim();
				if (key.isEmpty() || "TO_BE_SET".equals(key) || "A_RENSEIGNER".equals(key))
				{
					throw new IllegalStateException("the API key of connector " + id + " is not set: enter it in the connector record (Connectors > Connector > " + id + ")");
				}
			}
			p.connectTimeout = Provider.millis(row.get(ConnectorsContract.Connector.CONNECT_TIMEOUT_MS), 10000);
			p.readTimeout = Math.max(Provider.millis(row.get(ConnectorsContract.Connector.READ_TIMEOUT_MS), 0), LlmTagging.intSetting("timeoutMs", 120000));
			return p;
		}

		/**
		 * The connector through the contract: provider and model as {@code llm.connectors} lists them (asked by the module's
		 * system session: a listing, not a call of the model), the plain properties the prompts use ({@code language},
		 * {@code maxTokens}) read from the Connectors dataset when it has them. Never reads nor decrypts a key. An empty id is
		 * ebx-connectors' default connection. Wave 12: when {@code llm.connectors} gives the connection's own {@code maxTokens}
		 * and it is below what a pass needs ({@link #needed()}), refused here, before any call of the model, in the asker's
		 * language; without that field (contract 1.0.0) nothing is checked.
		 */
		static Provider fromContract(final Repository pRepository, final String pId, final Session pSession)
		{
			final Session asker = pSession == null ? LlmTagging.session : pSession;
			if (asker == null)
			{
				throw new IllegalStateException("no session yet: the module has not started");
			}
			final JsonNode listed = LlmBridge.connector(LlmTagging.session != null ? LlmTagging.session : asker, pId);
			final Provider p = new Provider();
			p.viaContract = true;
			p.connector = listed.path("id").asText(pId);
			p.session = asker;
			final int room = LlmBridge.connectionMaxTokens(listed);
			final String tooSmall = LlmBridge.roomProblem(p.connector, room, Provider.needed(), ConnectorsContractClient.locale(asker));
			if (tooSmall != null)
			{
				throw new IllegalStateException(tooSmall);
			}
			// only the two plain properties the catalog itself uses; the key is a field of the connector row, never read here
			Provider.readProperties(ConnectorsContract.dataset(pRepository, ConnectorsContract.Feature.CONNECTOR_PROPERTIES), p.connector, p.properties, false);
			p.properties.keySet().retainAll(java.util.Arrays.asList("language", "maxTokens"));
			p.name = listed.path("provider").asText("");
			p.model = listed.path("model").asText("");
			final String language = p.property("language", "");
			p.language = language.toLowerCase(Locale.ENGLISH).startsWith("the language") ? "" : language;
			// never more than the connection allows when it says (it has room, checked above): an answer is then never capped
			p.maxTokens = Math.max(Provider.maxTokens(p), room);
			p.readTimeout = LlmTagging.intSetting("timeoutMs", 120000);
			return p;
		}

		/** At least {@code ebx.catalog.llm.maxTokens} (4096): a batch of columns with reasons needs more room than the connector's single-record default. */
		static int maxTokens(final Provider pProvider)
		{
			return Math.max(Provider.needed(), (int) LlmTagging.parseDouble(pProvider.property("maxTokens", "0")));
		}

		/**
		 * The answer size every pass needs: {@code ebx.catalog.llm.maxTokens} (4096). Wave 12 kept one value for all: the tag
		 * and glossary passes send 20 columns per call with a reason each, the semantic pass every column of the asset with a
		 * definition, and the usage draft up to 10 questions and 4,000 characters of limits, which reasoning models (o-series,
		 * Gemini 2.5) answer within the same budget as their thinking.
		 */
		static int needed()
		{
			return Math.max(1, LlmTagging.intSetting("maxTokens", 4096));
		}

		/** The properties of a connector (key, value); references ({@code env:}, {@code file:}) resolved only for the catalog's own client. */
		static void readProperties(final Adaptation pConnectors, final String pId, final Map<String, String> pOut, final boolean pResolve)
		{
			if (pConnectors == null)
			{
				return;
			}
			final Request request = pConnectors.getTable(ConnectorsContract.ConnectorProperty.TABLE).createRequest();
			request.setXPathFilter(ConnectorsContract.ConnectorProperty.CONNECTOR.format() + "='" + pId.replace("'", "''") + "'");
			for (final Adaptation property : Tagging.rows(request))
			{
				final String key = property.getString(ConnectorsContract.ConnectorProperty.KEY);
				final Object value = property.get(ConnectorsContract.ConnectorProperty.VALUE);
				if (key != null && value != null)
				{
					pOut.put(key.trim(), pResolve ? Provider.reference(String.valueOf(value).trim()) : String.valueOf(value).trim());
				}
			}
		}

		String property(final String pKey, final String pDefault)
		{
			final String value = this.properties.get(pKey);
			return value == null || value.trim().isEmpty() ? pDefault : value.trim();
		}

		static int millis(final Object pValue, final int pDefault)
		{
			return pValue instanceof Number && ((Number) pValue).intValue() > 0 ? ((Number) pValue).intValue() : pDefault;
		}

		/** EBX's reversible encryption, then an {@code env:} or {@code file:} reference; a clear value is used as is. */
		static String secret(final String pStored)
		{
			if (pStored == null)
			{
				return null;
			}
			String value = pStored;
			try
			{
				final String clear = com.orchestranetworks.security.PasswordTypeEncryption.decrypt(pStored);
				if (clear != null && !clear.isEmpty())
				{
					value = clear;
				}
			}
			catch (final Exception ex)
			{
				// not encrypted: placeholder, or a value written in clear
			}
			return Provider.reference(value);
		}

		static String reference(final String pValue)
		{
			// the reach of env: and file: is set at JVM level, see SecretReferences
			return SecretReferences.resolve(pValue);
		}

		/** The text of a chat answer in the provider's format (thought parts and non-text chunks left out); a missing node when none. */
		static JsonNode answerText(final String pProvider, final JsonNode pReply)
		{
			final JsonNode parts;
			if ("anthropic".equals(pProvider))
			{
				return pReply.path("content").path(0).path("text");
			}
			if ("ollama".equals(pProvider))
			{
				return pReply.path("message").path("content");
			}
			if ("google".equals(pProvider))
			{
				parts = pReply.path("candidates").path(0).path("content").path("parts");
			}
			else
			{
				final JsonNode content = pReply.path("choices").path(0).path("message").path("content");
				if (!content.isArray())
				{
					return content;
				}
				parts = content;
			}
			final StringBuilder out = new StringBuilder();
			for (final JsonNode part : parts)
			{
				final boolean text = "google".equals(pProvider) ? !part.path("thought").asBoolean(false) : "text".equals(part.path("type").asText());
				if (text && part.path("text").isTextual())
				{
					out.append(part.path("text").asText());
				}
			}
			return out.length() == 0 ? com.fasterxml.jackson.databind.node.MissingNode.getInstance() : LlmTagging.MAPPER.getNodeFactory().textNode(out.toString());
		}

		/** The provider a base URL (lower case) designates; same rules as the llm connector of ebx-connectors. */
		static String fromUrl(final String pUrl)
		{
			if (pUrl.contains("anthropic.com"))
			{
				return "anthropic";
			}
			if (pUrl.contains("generativelanguage.googleapis.com") || pUrl.contains("aiplatform.googleapis.com"))
			{
				return "google";
			}
			if (pUrl.contains("services.ai.azure.com") || pUrl.contains("models.inference.ai.azure.com") || pUrl.contains("models.ai.azure.com"))
			{
				return "azure-ai";
			}
			if (pUrl.contains("openai.azure.com") || pUrl.contains("cognitiveservices.azure.com"))
			{
				return "azure";
			}
			if (pUrl.contains("mistral.ai"))
			{
				return "mistral";
			}
			if (pUrl.contains(":11434") || pUrl.contains("ollama"))
			{
				return "ollama";
			}
			return "openai";
		}

		static String defaultModel(final String pProvider)
		{
			if ("anthropic".equals(pProvider))
			{
				return "claude-sonnet-5";
			}
			if ("google".equals(pProvider))
			{
				return "gemini-2.5-flash";
			}
			if ("mistral".equals(pProvider))
			{
				return "mistral-small-latest";
			}
			return "ollama".equals(pProvider) ? "llama3.2" : "gpt-4o-mini";
		}

		/** The path under the base URL, without doubling a version segment ({@code /v1}) the base URL already ends with. */
		String url(final String pPath)
		{
			final int slash = pPath.indexOf('/', 1);
			return slash > 0 && this.baseUrl.endsWith(pPath.substring(0, slash)) ? this.baseUrl + pPath.substring(slash) : this.baseUrl + pPath;
		}

		/** One user turn; the text of the answer. */
		String ask(final String pSystem, final String pPrompt) throws IOException
		{
			if (this.viaContract)
			{
				// audit D-18 (wave 11): ebx-connectors calls the model with its own client, key and egress rules, under the asker's rights
				return LlmBridge.ask(this.session, this.connector, pSystem, pPrompt, this.maxTokens, this.readTimeout);
			}
			final ObjectNode body = LlmTagging.MAPPER.createObjectNode();
			final Map<String, String> headers = new LinkedHashMap<String, String>();
			headers.put("Content-Type", "application/json");
			headers.put("Accept", "application/json");
			// a batch of columns with reasons needs more room than the connector's single-record default
			final int maxTokens = this.maxTokens > 0 ? this.maxTokens : Provider.maxTokens(this);
			final String temperature = this.property("temperature", "0");
			// the pass always expects JSON: ask the API for it where it has a native mode (jsonMode = auto | true | false)
			final String jsonSetting = this.property("jsonMode", "auto").toLowerCase(Locale.ENGLISH);
			final boolean json = "auto".equals(jsonSetting) ? "google".equals(this.name) || "mistral".equals(this.name) || "ollama".equals(this.name) : "true".equals(jsonSetting);
			final String url;
			if ("google".equals(this.name))
			{
				final boolean vertex = this.baseUrl.toLowerCase(Locale.ENGLISH).contains("aiplatform.googleapis.com");
				if (this.apiKey != null)
				{
					if ("API_KEY_HEADER".equals(this.authType))
					{
						headers.put(this.apiKeyHeader.isEmpty() ? "x-goog-api-key" : this.apiKeyHeader, this.apiKey);
					}
					else if (vertex)
					{
						headers.put("Authorization", "Bearer " + this.apiKey);
					}
					else
					{
						headers.put("x-goog-api-key", this.apiKey);
					}
				}
				body.putObject("systemInstruction").putArray("parts").addObject().put("text", pSystem);
				final ObjectNode content = body.putArray("contents").addObject();
				content.put("role", "user");
				content.putArray("parts").addObject().put("text", pPrompt);
				final ObjectNode generation = body.putObject("generationConfig");
				generation.put("maxOutputTokens", maxTokens);
				if (!"none".equalsIgnoreCase(temperature))
				{
					generation.put("temperature", LlmTagging.parseDouble(temperature));
				}
				if (json)
				{
					generation.put("responseMimeType", "application/json");
				}
				final String model = URLEncoder.encode(this.model.startsWith("models/") ? this.model.substring(7) : this.model, "UTF-8");
				if (vertex)
				{
					url = this.baseUrl + "/v1/projects/" + URLEncoder.encode(this.property("google.project", ""), "UTF-8") + "/locations/"
							+ URLEncoder.encode(this.property("google.location", "us-central1"), "UTF-8") + "/publishers/google/models/" + model + ":generateContent";
				}
				else
				{
					url = this.url("/" + this.property("google.apiVersion", "v1beta") + "/models/" + model + ":generateContent");
				}
			}
			else if ("ollama".equals(this.name))
			{
				if (this.apiKey != null)
				{
					headers.put("Authorization", "Bearer " + this.apiKey);
				}
				body.put("model", this.model);
				body.put("stream", false);
				final ArrayNode messages = body.putArray("messages");
				messages.addObject().put("role", "system").put("content", pSystem);
				messages.addObject().put("role", "user").put("content", pPrompt);
				final ObjectNode options = body.putObject("options");
				options.put("num_predict", maxTokens);
				if (!"none".equalsIgnoreCase(temperature))
				{
					options.put("temperature", LlmTagging.parseDouble(temperature));
				}
				if (json)
				{
					body.put("format", "json");
				}
				url = this.baseUrl + "/api/chat";
			}
			else if ("anthropic".equals(this.name))
			{
				if (this.apiKey != null)
				{
					headers.put("API_KEY_HEADER".equals(this.authType) && !this.apiKeyHeader.isEmpty() ? this.apiKeyHeader : "x-api-key", this.apiKey);
				}
				headers.put("anthropic-version", this.property("anthropic.version", "2023-06-01"));
				body.put("model", this.model);
				body.put("max_tokens", maxTokens);
				if (!"none".equalsIgnoreCase(temperature))
				{
					body.put("temperature", LlmTagging.parseDouble(temperature));
				}
				body.put("system", pSystem);
				final ObjectNode message = body.putArray("messages").addObject();
				message.put("role", "user");
				message.put("content", pPrompt);
				url = this.baseUrl + "/v1/messages";
			}
			else
			{
				if (this.apiKey != null)
				{
					if ("API_KEY_HEADER".equals(this.authType))
					{
						headers.put(this.apiKeyHeader.isEmpty() ? "api-key" : this.apiKeyHeader, this.apiKey);
					}
					else
					{
						headers.put("Authorization", "Bearer " + this.apiKey);
					}
				}
				body.put("model", this.model);
				if (!"none".equalsIgnoreCase(temperature))
				{
					body.put("temperature", LlmTagging.parseDouble(temperature));
				}
				body.put(this.property("openai.maxTokensParam", "max_tokens"), maxTokens);
				final ArrayNode messages = body.putArray("messages");
				final ObjectNode system = messages.addObject();
				system.put("role", "system");
				system.put("content", pSystem);
				final ObjectNode user = messages.addObject();
				user.put("role", "user");
				user.put("content", pPrompt);
				if (json)
				{
					body.putObject("response_format").put("type", "json_object");
				}
				final String version = this.property("azure.apiVersion", "azure-ai".equals(this.name) ? "2024-05-01-preview" : "2024-10-21");
				if ("azure".equals(this.name) && "v1".equalsIgnoreCase(version))
				{
					url = this.baseUrl + "/openai/v1/chat/completions";
				}
				else if ("azure".equals(this.name))
				{
					url = this.baseUrl + "/openai/deployments/" + URLEncoder.encode(this.model, "UTF-8") + "/chat/completions?api-version=" + URLEncoder.encode(version, "UTF-8");
				}
				else if ("azure-ai".equals(this.name))
				{
					url = this.baseUrl + "/models/chat/completions?api-version=" + URLEncoder.encode(version, "UTF-8");
				}
				else
				{
					url = this.url(this.property("openai.path", "/v1/chat/completions"));
				}
			}
			final String answer = LlmTagging.post(url, headers, body.toString(), this.connectTimeout, this.readTimeout, this.name);
			final JsonNode reply = LlmTagging.MAPPER.readTree(answer);
			final JsonNode text = Provider.answerText(this.name, reply);
			if (text.isMissingNode() || text.isNull())
			{
				throw new IOException(this.name + " gave an unexpected answer: " + (answer.length() > 300 ? answer.substring(0, 300) : answer));
			}
			return text.asText();
		}
	}

	static String post(final String pUrl, final Map<String, String> pHeaders, final String pBody, final int pConnectTimeout, final int pReadTimeout,
		final String pProvider) throws IOException
	{
		final HttpURLConnection connection = (HttpURLConnection) new URL(pUrl).openConnection();
		try
		{
			connection.setRequestMethod("POST");
			connection.setConnectTimeout(pConnectTimeout);
			connection.setReadTimeout(pReadTimeout);
			connection.setDoOutput(true);
			for (final Map.Entry<String, String> header : pHeaders.entrySet())
			{
				connection.setRequestProperty(header.getKey(), header.getValue());
			}
			final OutputStream out = connection.getOutputStream();
			try
			{
				out.write(pBody.getBytes(StandardCharsets.UTF_8));
			}
			finally
			{
				out.close();
			}
			final int status = connection.getResponseCode();
			final String answer = LlmTagging.read(status >= 400 ? connection.getErrorStream() : connection.getInputStream());
			if (status >= 300)
			{
				throw new IOException(pProvider + " answered HTTP " + status + ": " + (answer.length() > 300 ? answer.substring(0, 300) : answer));
			}
			return answer;
		}
		finally
		{
			connection.disconnect();
		}
	}

	static String read(final InputStream pStream) throws IOException
	{
		if (pStream == null)
		{
			return "";
		}
		try
		{
			final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
			final byte[] chunk = new byte[8192];
			for (int n = pStream.read(chunk); n >= 0; n = pStream.read(chunk))
			{
				buffer.write(chunk, 0, n);
			}
			return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
		}
		finally
		{
			pStream.close();
		}
	}

	/** Configuration check for the REST status route: the settings, and what loading the connector says. */
	public static ObjectNode status(final Repository pRepository, final String pConnector)
	{
		final ObjectNode out = LlmTagging.MAPPER.createObjectNode();
		final Settings settings = LlmTagging.settings(pRepository);
		out.put("settings", settings.source);
		out.put("automatic", settings.enabled);
		out.put("configuredConnector", settings.connector);
		out.put("connector", pConnector);
		out.put("values", settings.values);
		out.put("maxValues", settings.maxValues);
		out.put("batchSize", settings.batchSize);
		out.put("minConfidence", settings.minConfidence);
		out.put("debounceMs", LlmTagging.intSetting("debounceMs", 5000));
		synchronized (LlmTagging.PENDING)
		{
			out.put("queuedAssets", LlmTagging.PENDING.size());
		}
		try
		{
			final Provider provider = Provider.load(pRepository, pConnector);
			out.put("ready", true);
			// wave 12: the connector actually used (ebx-connectors' default when none is chosen)
			out.put("connectorUsed", provider.connector);
			out.put("maxTokens", provider.maxTokens);
			out.put("provider", provider.name);
			out.put("model", provider.model);
			// audit D-18 (wave 11): through the contract, Connectors holds the URL and the key
			out.put("via", provider.viaContract ? "contract" : "direct");
			if (!provider.viaContract)
			{
				out.put("baseUrl", provider.baseUrl);
			}
		}
		catch (final RuntimeException ex)
		{
			out.put("ready", false);
			out.put("error", ex.getMessage());
		}
		return out;
	}
}
