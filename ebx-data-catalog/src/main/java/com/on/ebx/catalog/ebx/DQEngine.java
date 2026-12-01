package com.on.ebx.catalog.ebx;

import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.CatalogPaths.DQRuleOccurrence;
import com.on.ebx.catalog.core.CatalogPaths.DQRuleRun;
import com.on.ebx.catalog.core.CatalogPaths.ProfileSnapshot;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationHome;
import com.onwbp.adaptation.AdaptationName;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.instance.HomeKey;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.SchemaNode;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Data quality (2026-11-25): runs data quality rules (DQRuleOccurrence) and keeps the scores up to date.
 *
 * <p>A rule on a column of an EBX table of this instance is checked on <em>every</em> record, in process (method
 * EBX_EXACT), and keeps the keys of the first failing records. Any other column is estimated from its latest profile
 * (PROFILE_ESTIMATE): exact for completeness and uniqueness, a pass/fail on the observed minimum, maximum and lengths for
 * the others, and an honest "cannot estimate" otherwise. EXTERNAL and MANUAL rules are scored by the tool or the person
 * that measures them. Every run is recorded (DQRuleRun), the rule gets its latest score and status, the column, asset,
 * glossary terms and data products get their weighted score, and a rule that falls below its acceptable threshold
 * raises a DATA_QUALITY alert once per day.</p>
 */
public final class DQEngine
{
	/** JVM property: extra lineage namespaces (comma separated) that name this EBX instance, besides localhost. */
	public static final String PROP_LOCAL_NAMESPACES = "ebx.catalog.dq.localNamespaces";
	/** JVM property: records read at most per exact run (default 2,000,000). */
	public static final String PROP_MAX_RECORDS = "ebx.catalog.dq.maxRecords";

	private static final ObjectMapper JSON = new ObjectMapper();

	private DQEngine()
	{
	}

	/** What a run measured. */
	public static final class Measure
	{
		public String method;
		public long evaluated;
		public long failed;
		public BigDecimal score;
		public List<String> failedKeys = new ArrayList<String>();
		public String message;
		public boolean error;
		/** The rule cannot be measured here (no profile, or a type a profile cannot answer): not a failure of the data or the rule. */
		public boolean notMeasurable;
		/**
		 * The run was refused to this user (a table or field they may not read, a condition rule run by a non-administrator). A
		 * refused run is returned to its caller and never recorded, so the stored state of a rule does not depend on
		 * who tried to run it last.
		 */
		public boolean refused;
		/** The failed-rows file written for this run, if any. */
		public String exceptionFile;
	}

	// ------------------------------------------------------------------ entry points

	/** Runs one occurrence in its own procedure; returns the measure (null when the rule is disabled or scored outside). */
	public static Measure runNow(final Repository pRepository, final Session pSession, final String pOccurrenceId) throws OperationException
	{
		final Adaptation dataset = CatalogInstaller.dataset(pRepository);
		if (dataset == null)
		{
			return null;
		}
		final Measure[] out = new Measure[1];
		final ProcedureResult r = ProgrammaticService.createForSession(pSession, dataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				final Adaptation occ = CatalogRecords.byKey(dataset, CatalogPaths.DQ_RULE_OCCURRENCE, pOccurrenceId);
				if (occ != null)
				{
					out[0] = DQEngine.run(pContext, dataset, occ);
				}
			}
		});
		if (r.hasFailed())
		{
			throw r.getException();
		}
		return out[0];
	}

	/** The rule occurrences due to run now (enabled, measured here, by their frequency and last run), at most {@code pLimit}. */
	public static List<String> due(final Adaptation pDataset, final Date pNow, final int pLimit, final boolean pIncludeOnScan)
	{
		final List<String> ids = new ArrayList<String>();
		final RequestResult rows = pDataset.getTable(CatalogPaths.DQ_RULE_OCCURRENCE).createRequest().execute();
		try
		{
			for (Adaptation o; (o = rows.nextAdaptation()) != null && ids.size() < pLimit;)
			{
				if (!Boolean.TRUE.equals(o.get(DQRuleOccurrence.ENABLED)))
				{
					continue;
				}
				final String method = o.getString(DQRuleOccurrence.METHOD);
				if ("EXTERNAL".equals(method) || "MANUAL".equals(method))
				{
					continue;
				}
				if (DQEngine.isDue(o.getString(DQRuleOccurrence.FREQUENCY), (Date) o.get(DQRuleOccurrence.LAST_RUN_AT), pNow, pIncludeOnScan))
				{
					ids.add(o.getOccurrencePrimaryKey().format());
				}
			}
		}
		finally
		{
			rows.close();
		}
		return ids;
	}

	/** Pure: due by frequency (DAILY 23 h, WEEKLY 6.9 days, MONTHLY 29 days so a fixed daily schedule never slips); MANUAL never. */
	static boolean isDue(final String pFrequency, final Date pLastRun, final Date pNow, final boolean pIncludeOnScan)
	{
		if ("MANUAL".equals(pFrequency))
		{
			return false;
		}
		if (pLastRun == null)
		{
			return true;
		}
		final long age = pNow.getTime() - pLastRun.getTime();
		if ("ON_SCAN".equals(pFrequency))
		{
			return pIncludeOnScan;
		}
		if ("WEEKLY".equals(pFrequency))
		{
			return age >= 6L * 86400000L + 21L * 3600000L;
		}
		if ("MONTHLY".equals(pFrequency))
		{
			return age >= 29L * 86400000L;
		}
		return age >= 23L * 3600000L;
	}

	// ------------------------------------------------------------------ one run

	/** Runs {@code pOccurrence} in {@code pContext}: measures, records the run, updates the rule, rolls up, alerts. */
	public static Measure run(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pOccurrence) throws OperationException
	{
		final String method = pOccurrence.getString(DQRuleOccurrence.METHOD);
		if ("EXTERNAL".equals(method) || "MANUAL".equals(method))
		{
			return null;
		}
		final Adaptation column = CatalogRecords.byKey(pDataset, CatalogPaths.COLUMN, pOccurrence.getString(DQRuleOccurrence.COLUMN));
		final Measure m;
		if (column == null)
		{
			m = DQEngine.error(DQEngine.t("dq.engine.columnGone"));
		}
		else
		{
			// with a failed-rows folder, an exact run keeps every failing key, for the file
			final String folder = DQOperations.settings(pDataset).exceptionFolder;
			final LocalField stored = "PROFILE_ESTIMATE".equals(method) ? null : DQEngine.local(pDataset, column);
			m = stored != null && !DQEngine.seesEveryRecord(pContext.getSession(), stored.table) ? DQEngine.refused(DQEngine.t("dq.engine.recordsHidden"))
				: DQEngine.measure(pDataset, pOccurrence, column, method, folder == null || folder.trim().isEmpty() ? DQEvaluation.MAX_FAILED_KEYS : DQEngine.ALL_KEYS, pContext.getSession());
		}
		DQEngine.finish(pContext, pDataset, pOccurrence, column, m, true);
		return m;
	}

	/** Records a measure taken: the failed-rows file when one is configured, then the run, the rule, the roll-up and the alerts. */
	private static void finish(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pOccurrence, final Adaptation pColumn, final Measure pMeasure,
		final boolean pRollUp) throws OperationException
	{
		if (pMeasure.refused)
		{
			return; // told to the caller, not written: see Measure.refused
		}
		final String folder = DQOperations.settings(pDataset).exceptionFolder;
		if (pColumn != null && folder != null && !folder.trim().isEmpty() && pMeasure.method != null && pMeasure.method.startsWith("EBX_") && !pMeasure.failedKeys.isEmpty())
		{
			pMeasure.exceptionFile = DQOperations.writeExceptions(pDataset, pOccurrence, DQEngine.local(pDataset, pColumn), pMeasure.failedKeys, folder, pContext.getSession());
		}
		DQEngine.record(pContext, pDataset, pOccurrence, pColumn, pMeasure, pRollUp);
	}

	/**
	 * Runs several occurrences, in order; one measure per id (null for a rule skipped: unknown, disabled or scored outside).
	 * 2026-11-30: the exact rules on one EBX table share a single read of that table, with the session's
	 * permissions; each rule is then recorded in its own procedure. Other rules run one by one as before. A rule that fails gives an
	 * error measure, so one bad rule never stops the others. Second review (2026-12-01): the rules that shared a read no longer roll
	 * their scores up one by one (each roll-up reloads every rule, every product and every scorecard); the columns and assets they
	 * touched are rolled up once, in one procedure, after the last of them is recorded.
	 */
	public static List<Measure> runBatch(final Repository pRepository, final Session pSession, final List<String> pIds)
	{
		final List<Measure> out = new ArrayList<Measure>(java.util.Collections.<Measure> nCopies(pIds.size(), null));
		final Adaptation dataset = CatalogInstaller.dataset(pRepository);
		if (dataset == null)
		{
			return out;
		}
		final String folder = DQOperations.settings(dataset).exceptionFolder;
		final int keyLimit = folder == null || folder.trim().isEmpty() ? DQEvaluation.MAX_FAILED_KEYS : DQEngine.ALL_KEYS;
		final Map<String, List<Scan>> byTable = new java.util.LinkedHashMap<String, List<Scan>>();
		final Map<Scan, Integer> position = new java.util.IdentityHashMap<Scan, Integer>();
		final Set<String> touchedColumns = new LinkedHashSet<String>(), touchedAssets = new LinkedHashSet<String>();
		for (int i = 0; i < pIds.size(); i++)
		{
			final String id = pIds.get(i);
			try
			{
				final Adaptation occ = CatalogRecords.byKey(dataset, CatalogPaths.DQ_RULE_OCCURRENCE, id);
				if (occ == null)
				{
					continue;
				}
				final String method = occ.getString(DQRuleOccurrence.METHOD);
				if ("EXTERNAL".equals(method) || "MANUAL".equals(method))
				{
					continue;
				}
				final Adaptation column = CatalogRecords.byKey(dataset, CatalogPaths.COLUMN, occ.getString(DQRuleOccurrence.COLUMN));
				final LocalField local = column == null || "PROFILE_ESTIMATE".equals(method) ? null : DQEngine.local(dataset, column);
				final DQEvaluation.Rule rule = new DQEvaluation.Rule(occ.getString(DQRuleOccurrence.RULE_TYPE), occ.getString(DQRuleOccurrence.EXPRESSION),
					occ.getString(DQRuleOccurrence.MIN_VALUE), occ.getString(DQRuleOccurrence.MAX_VALUE));
				if (local == null || "XPATH_PREDICATE".equals(rule.type))
				{
					out.set(i, DQEngine.runNow(pRepository, pSession, id));
					continue;
				}
				final List<Scan> deferred = new ArrayList<Scan>(1);
				final Measure early = !DQEngine.seesEveryRecord(pSession, local.table) ? DQEngine.refused(DQEngine.t("dq.engine.recordsHidden"))
					: DQEngine.exact(dataset, rule, local, column, occ, keyLimit, pSession, deferred);
				if (early != null)
				{
					out.set(i, DQEngine.recordNow(pRepository, pSession, dataset, id, early, true));
					continue;
				}
				final String tableKey = local.table.getContainerAdaptation().getAdaptationName().getStringName() + "|" + local.table.getTablePath().format() + "|"
					+ local.table.getContainerAdaptation().getHome().getKey().getName();
				List<Scan> group = byTable.get(tableKey);
				if (group == null)
				{
					group = new ArrayList<Scan>();
					byTable.put(tableKey, group);
				}
				group.add(deferred.get(0));
				position.put(deferred.get(0), Integer.valueOf(i));
			}
			catch (final Exception ex)
			{
				out.set(i, DQEngine.error(DQEngine.t("dq.engine.notRun", String.valueOf(ex.getMessage()))));
			}
		}
		for (final List<Scan> group : byTable.values())
		{
			try
			{
				DQEngine.scan(group.get(0).local.table, group, pSession);
			}
			catch (final RuntimeException ex)
			{
				for (final Scan s : group)
				{
					s.result = DQEngine.error(DQEngine.t("dq.engine.exactFailed", String.valueOf(ex.getMessage())));
				}
			}
			for (final Scan s : group)
			{
				final int i = position.get(s).intValue();
				try
				{
					out.set(i, DQEngine.recordNow(pRepository, pSession, dataset, pIds.get(i), s.result, false));
					if (s.result != null && !s.result.refused && s.column != null)
					{
						touchedColumns.add(s.column.getOccurrencePrimaryKey().format());
						final String assetKey = s.column.getString(CatalogPaths.Column.ASSET);
						if (assetKey != null)
						{
							touchedAssets.add(assetKey);
						}
					}
				}
				catch (final Exception ex)
				{
					out.set(i, DQEngine.error(DQEngine.t("dq.engine.notRecorded", String.valueOf(ex.getMessage()))));
				}
			}
		}
		if (!touchedColumns.isEmpty() || !touchedAssets.isEmpty())
		{
			try
			{
				DQEngine.rollUpNow(pSession, dataset, touchedColumns, touchedAssets);
			}
			catch (final Exception ex)
			{
				// the runs are recorded; the scores of the columns, assets, terms, products and scorecards are those of the previous run
				com.orchestranetworks.service.LoggingCategory.getKernel().warn("[data-catalog] data quality: the scores were not rolled up after a batch of " + touchedColumns.size() + " column(s): " + ex);
			}
		}
		return out;
	}

	/** Rolls up, in one procedure, the scores of the columns and assets a batch of runs touched. */
	private static void rollUpNow(final Session pSession, final Adaptation pDataset, final Set<String> pColumns, final Set<String> pAssets) throws OperationException
	{
		final ProcedureResult r = ProgrammaticService.createForSession(pSession, pDataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				ModuleWrites.privileged(pContext, new ModuleWrites.Body()
				{
					@Override
					public void run() throws OperationException
					{
						DQEngine.rollupMany(pContext, pDataset, pColumns, pAssets);
					}
				});
			}
		});
		if (r.hasFailed())
		{
			throw r.getException();
		}
	}

	/** Records an already taken measure of one occurrence in its own procedure. */
	private static Measure recordNow(final Repository pRepository, final Session pSession, final Adaptation pDataset, final String pOccurrenceId, final Measure pMeasure,
		final boolean pRollUp) throws OperationException
	{
		final ProcedureResult r = ProgrammaticService.createForSession(pSession, pDataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				final Adaptation occ = CatalogRecords.byKey(pDataset, CatalogPaths.DQ_RULE_OCCURRENCE, pOccurrenceId);
				if (occ != null)
				{
					DQEngine.finish(pContext, pDataset, occ, CatalogRecords.byKey(pDataset, CatalogPaths.COLUMN, occ.getString(DQRuleOccurrence.COLUMN)), pMeasure, pRollUp);
				}
			}
		});
		if (r.hasFailed())
		{
			throw r.getException();
		}
		return pMeasure;
	}

	/** Most failing keys an exact measure keeps when they are all wanted (export, failed-rows file). */
	public static final int ALL_KEYS = 1000000;

	/** Every failing record key of an exact rule, measured now with the reader's session (nothing written); null when the rule is not an exact one. */
	public static Measure failingNow(final Adaptation pDataset, final Adaptation pOccurrence, final Session pSession)
	{
		final Adaptation column = CatalogRecords.byKey(pDataset, CatalogPaths.COLUMN, pOccurrence.getString(DQRuleOccurrence.COLUMN));
		if (column == null || DQEngine.local(pDataset, column) == null)
		{
			return null;
		}
		return DQEngine.measure(pDataset, pOccurrence, column, "EBX_EXACT", DQEngine.ALL_KEYS, pSession);
	}

	/** Measures without writing anything. */
	static Measure measure(final Adaptation pDataset, final Adaptation pOccurrence, final Adaptation pColumn, final String pMethod, final Session pSession)
	{
		return DQEngine.measure(pDataset, pOccurrence, pColumn, pMethod, DQEvaluation.MAX_FAILED_KEYS, pSession);
	}

	/**
	 * Measures with the permissions of {@code pSession} (2026-11-30): the business table is read through that session, so a
	 * rule only counts and lists the records its runner may read, and a field the runner may not read is not measured at all. A scheduled
	 * run uses the session of the scheduled task.
	 */
	static Measure measure(final Adaptation pDataset, final Adaptation pOccurrence, final Adaptation pColumn, final String pMethod, final int pKeyLimit,
		final Session pSession)
	{
		final DQEvaluation.Rule rule = new DQEvaluation.Rule(pOccurrence.getString(DQRuleOccurrence.RULE_TYPE), pOccurrence.getString(DQRuleOccurrence.EXPRESSION),
			pOccurrence.getString(DQRuleOccurrence.MIN_VALUE), pOccurrence.getString(DQRuleOccurrence.MAX_VALUE));
		final LocalField local = "PROFILE_ESTIMATE".equals(pMethod) ? null : DQEngine.local(pDataset, pColumn);
		if (local != null)
		{
			try
			{
				return DQEngine.exact(pDataset, rule, local, pOccurrence, pKeyLimit, pSession);
			}
			catch (final RuntimeException ex)
			{
				return DQEngine.error(DQEngine.t("dq.engine.exactFailed", String.valueOf(ex.getMessage())));
			}
		}
		return DQEngine.estimate(pDataset, rule, pColumn);
	}

	/**
	 * Whether {@code pSession} may read {@code pTable} at all: its dataspace, its dataset and the table node. A
	 * session set on a request filters the records by the access rules, but does not hide the rows of a table that
	 * permissions hide as a whole, so every read of a business table checks this first.
	 */
	/**
	 * Whether {@code pSession} reads every record of {@code pTable}. 2026-12-01: a run whose score is STORED is refused to a runner from
	 * whom an access rule hides some records; otherwise the score of a rule, of its column and of its asset would be the score of the
	 * records the last runner happened to see. The list of failing records a reader asks for themselves ({@link #failingNow}) is not
	 * concerned: it lists what that reader may read. Tables the runner cannot read at all are refused before, by {@link #readableTable}.
	 */
	static boolean seesEveryRecord(final Session pSession, final AdaptationTable pTable)
	{
		if (pSession == null || pTable == null || pSession.isSystemUser() || !DQEngine.readableTable(pSession, pTable))
		{
			return true;
		}
		final Request mine = pTable.createRequest();
		mine.setSession(pSession);
		final RequestResult seen = mine.execute();
		final RequestResult all = pTable.createRequestResult(null);
		try
		{
			return seen.getSize() == all.getSize();
		}
		finally
		{
			seen.close();
			all.close();
		}
	}

	public static boolean readableTable(final Session pSession, final AdaptationTable pTable)
	{
		if (pSession == null || pTable == null)
		{
			return false;
		}
		final Adaptation container = pTable.getContainerAdaptation();
		final com.orchestranetworks.service.SessionPermissions permissions = pSession.getPermissions();
		return !permissions.getHomeAccessPermission(container.getHome()).isHidden() && !permissions.getAdaptationAccessPermission(container).isHidden()
			&& !permissions.getNodeAccessPermission(pTable.getTableNode(), container).isHidden();
	}

	/** Whether {@code pSession} may read the field {@code pField} of {@code pTable}: the table ({@link #readableTable}), then the field. */
	public static boolean readableField(final Session pSession, final AdaptationTable pTable, final Path pField)
	{
		if (!DQEngine.readableTable(pSession, pTable))
		{
			return false;
		}
		final com.orchestranetworks.schema.SchemaNode node = pTable.getTableOccurrenceRootNode().getNode(pField);
		return node != null && !pSession.getPermissions().getNodeAccessPermission(node, pTable.getContainerAdaptation()).isHidden();
	}

	/** Whether {@code pSession} may read the field of {@code pLocal} in its table. */
	static boolean readable(final Session pSession, final LocalField pLocal)
	{
		return DQEngine.readableField(pSession, pLocal.table, pLocal.field);
	}

	/** A field of an EBX table of this instance. */
	public static final class LocalField
	{
		final AdaptationTable table;
		final Path field;

		/** The EBX table the column lives in. */
		public AdaptationTable table()
		{
			return this.table;
		}

		/** The field of the column in that table. */
		public Path field()
		{
			return this.field;
		}

		LocalField(final AdaptationTable pTable, final Path pField)
		{
			this.table = pTable;
			this.field = pField;
		}
	}

	/** The EBX table field behind a catalog column, when its source is this instance; null otherwise. */
	public static LocalField local(final Adaptation pDataset, final Adaptation pColumn)
	{
		final Adaptation asset = CatalogRecords.byKey(pDataset, CatalogPaths.ASSET, pColumn.getString(CatalogPaths.Column.ASSET));
		final AdaptationTable table = asset == null ? null : DQEngine.localTable(pDataset, asset);
		if (table == null)
		{
			return null;
		}
		try
		{
			final Path field = Path.parse("./" + pColumn.getString(CatalogPaths.Column.NAME));
			final SchemaNode node = table.getTableOccurrenceRootNode().getNode(field);
			return node == null ? null : new LocalField(table, field);
		}
		catch (final RuntimeException notHere)
		{
			return null;
		}
	}

	/** The EBX table behind a catalog asset, when its source is this instance; null otherwise. */
	public static AdaptationTable localTable(final Adaptation pDataset, final Adaptation pAsset)
	{
		final Adaptation source = CatalogRecords.byKey(pDataset, CatalogPaths.SOURCE, pAsset.getString(CatalogPaths.Asset.SOURCE));
		if (source == null || !"EBX".equals(source.getString(CatalogPaths.Source.PLATFORM))
			|| !DQEngine.isLocalNamespace(source.getString(CatalogPaths.Source.LINEAGE_NAMESPACE), System.getProperty(PROP_LOCAL_NAMESPACES)))
		{
			return null;
		}
		final String[] parts = DQEngine.split(pAsset.getString(CatalogPaths.Asset.QUALIFIED_NAME));
		if (parts == null)
		{
			return null;
		}
		try
		{
			final Repository repository = pDataset.getHome().getRepository();
			final AdaptationHome home = repository.lookupHome(HomeKey.forBranchName(parts[0]));
			final Adaptation ds = home == null ? null : home.findAdaptationOrNull(AdaptationName.forName(parts[1]));
			if (ds == null)
			{
				return null;
			}
			final Path tablePath = Path.parse(parts[2]);
			return ds.getSchemaNode().getNode(tablePath) == null ? null : ds.getTable(tablePath);
		}
		catch (final RuntimeException notHere)
		{
			return null;
		}
	}

	/** Pure: "Dataspace/Dataset/root/Table/Sub" into {dataspace, dataset, "/root/Table/Sub"}; null when it does not look like an EBX table. */
	static String[] split(final String pQualifiedName)
	{
		if (pQualifiedName == null)
		{
			return null;
		}
		final int a = pQualifiedName.indexOf('/');
		final int b = a < 0 ? -1 : pQualifiedName.indexOf('/', a + 1);
		if (a <= 0 || b <= a + 1 || b == pQualifiedName.length() - 1)
		{
			return null;
		}
		final String path = pQualifiedName.substring(b);
		if (!path.startsWith("/root/"))
		{
			return null;
		}
		return new String[] { pQualifiedName.substring(0, a), pQualifiedName.substring(a + 1, b), path };
	}

	/** Pure: true for ebx://localhost..., ebx://127.0.0.1..., ebx://[::1]... or a namespace listed in {@code pExtra}. */
	static boolean isLocalNamespace(final String pNamespace, final String pExtra)
	{
		if (pNamespace == null || pNamespace.trim().isEmpty())
		{
			return false;
		}
		final String ns = pNamespace.trim();
		if (pExtra != null)
		{
			for (final String e : pExtra.split(","))
			{
				if (!e.trim().isEmpty() && e.trim().equalsIgnoreCase(ns))
				{
					return true;
				}
			}
		}
		try
		{
			final URI uri = URI.create(ns);
			final String host = uri.getHost();
			return "ebx".equalsIgnoreCase(uri.getScheme()) && host != null
				&& ("localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host) || "[::1]".equals(host) || "::1".equals(host));
		}
		catch (final IllegalArgumentException notUri)
		{
			return false;
		}
	}

	private static Measure exact(final Adaptation pDataset, final DQEvaluation.Rule pRule, final LocalField pLocal, final Adaptation pOccurrence, final int pKeyLimit,
		final Session pSession)
	{
		final Adaptation column = CatalogRecords.byKey(pDataset, CatalogPaths.COLUMN, pOccurrence.getString(DQRuleOccurrence.COLUMN));
		return DQEngine.exact(pDataset, pRule, pLocal, column, pOccurrence, pKeyLimit, pSession, null);
	}

	/**
	 * The exact check of one rule. With {@code pDeferred} non-null, a rule ready to read its table is added to it and null is returned
	 * (the caller scans the table once for all of them); otherwise the table is read now.
	 */
	private static Measure exact(final Adaptation pDataset, final DQEvaluation.Rule pRule, final LocalField pLocal, final Adaptation pColumn, final Adaptation pOccurrence,
		final int pKeyLimit, final Session pSession, final List<Scan> pDeferred)
	{
		if (pSession == null)
		{
			return DQEngine.refused(DQEngine.t("dq.engine.noSession"));
		}
		if (!DQEngine.readable(pSession, pLocal))
		{
			return DQEngine.refused(DQEngine.t("dq.engine.fieldNotReadable", pLocal.field.format()));
		}
		final Measure m = new Measure();
		m.method = "EBX_EXACT";
		final long max = DQEngine.maxRecords();
		if ("XPATH_PREDICATE".equals(pRule.type))
		{
			if (pRule.expression == null)
			{
				return DQEngine.error(DQEngine.t("dq.engine.xpathNeedsCondition"));
			}
			// the condition is free text that can name any field of the table: only an administrator runs it
			if (!CatalogRights.has(pSession, CatalogRights.Right.ADMINISTER))
			{
				return DQEngine.refused(DQEngine.t("dq.engine.xpathAdminOnly"));
			}
			final Request allRequest = pLocal.table.createRequest();
			allRequest.setSession(pSession);
			final RequestResult all = allRequest.execute();
			final Request bad = pLocal.table.createRequest();
			bad.setSession(pSession);
			bad.setXPathFilter("not(" + pRule.expression + ")");
			final RequestResult failing = bad.execute();
			try
			{
				m.evaluated = all.getSize();
				m.failed = failing.getSize();
				for (Adaptation r; m.failedKeys.size() < pKeyLimit && (r = failing.nextAdaptation()) != null;)
				{
					m.failedKeys.add(r.getOccurrencePrimaryKey().format());
				}
			}
			finally
			{
				all.close();
				failing.close();
			}
			m.score = DQEvaluation.score(m.evaluated, m.failed);
			m.message = DQEngine.t("dq.engine.checkedAll", pLocal.table.getTablePath().format());
			return m;
		}
		Path secondaryField = null;
		Set<String> reference = null;
		final String secondaryKey = pOccurrence.getString(DQRuleOccurrence.SECONDARY_COLUMN);
		if (secondaryKey != null && ("CROSS_FIELD".equals(pRule.type) || "REFERENCE_CHECK".equals(pRule.type)))
		{
			final Adaptation secondary = CatalogRecords.byKey(pDataset, CatalogPaths.COLUMN, secondaryKey);
			final LocalField other = secondary == null ? null : DQEngine.local(pDataset, secondary);
			if (other == null)
			{
				return DQEngine.error(DQEngine.t("dq.engine.secondaryNotLocal"));
			}
			if (!DQEngine.readable(pSession, other))
			{
				return DQEngine.refused(DQEngine.t("dq.engine.secondaryNotReadable", other.field.format()));
			}
			if ("CROSS_FIELD".equals(pRule.type))
			{
				if (!other.table.getTablePath().equals(pLocal.table.getTablePath()) || other.table.getContainerAdaptation() != pLocal.table.getContainerAdaptation())
				{
					return DQEngine.error(DQEngine.t("dq.engine.sameTable"));
				}
				secondaryField = other.field;
			}
			else
			{
				reference = DQEngine.values(other, max, pSession);
				if (reference == null)
				{
					return DQEngine.refused(DQEngine.t("dq.engine.fieldHiddenOnRecords", other.field.format()));
				}
			}
		}
		final DQEvaluation.Check check = new DQEvaluation.Check(pRule, reference, new Date()).keepKeys(pKeyLimit);
		if (check.configurationError() != null)
		{
			final String reason = check.configurationError();
			return DQEngine.error(reason.startsWith("dq.config.") ? DQEngine.t(reason) : reason);
		}
		final Scan one = new Scan(pDataset, pLocal, pColumn, pRule, check, secondaryField);
		if (pDeferred != null)
		{
			pDeferred.add(one);
			return null;
		}
		DQEngine.scan(pLocal.table, java.util.Collections.singletonList(one), pSession);
		return one.result;
	}

	/**
	 * One exact rule ready to be fed the rows of its table. 2026-11-30: the rules of one table share one read of it
	 * ({@link #scan}) instead of each reading the whole table.
	 */
	static final class Scan
	{
		final Adaptation dataset;
		final LocalField local;
		final Adaptation column;
		final DQEvaluation.Rule rule;
		final DQEvaluation.Check check;
		final Path secondaryField;
		Measure result;

		Scan(final Adaptation pDataset, final LocalField pLocal, final Adaptation pColumn, final DQEvaluation.Rule pRule, final DQEvaluation.Check pCheck,
			final Path pSecondaryField)
		{
			this.dataset = pDataset;
			this.local = pLocal;
			this.column = pColumn;
			this.rule = pRule;
			this.check = pCheck;
			this.secondaryField = pSecondaryField;
		}
	}

	/**
	 * Reads {@code pTable} once, with the reader's session, and feeds every row to each of {@code pScans}. Above the record cap
	 * ({@link #PROP_MAX_RECORDS}) the table is not read: a rule whose column has a profile is estimated from it (and says so), and
	 * only the others read the first records, as a partial measure.
	 */
	static void scan(final AdaptationTable pTable, final List<Scan> pScans, final Session pSession)
	{
		final long max = DQEngine.maxRecords();
		final String where = pTable.getTablePath().format();
		final Request request = pTable.createRequest();
		request.setSession(pSession);
		final RequestResult rows = request.execute();
		try
		{
			List<Scan> reading = pScans;
			final long size = rows.getSize();
			if (size > max)
			{
				reading = new ArrayList<Scan>();
				for (final Scan s : pScans)
				{
					final Measure estimated = DQEngine.estimate(s.dataset, s.rule, s.column);
					if (estimated != null && !estimated.error && !estimated.notMeasurable)
					{
						estimated.message = DQEngine.t("dq.engine.overCap", where, String.valueOf(size), String.valueOf(max), DQEngine.PROP_MAX_RECORDS) + " "
							+ (estimated.message == null ? "" : estimated.message);
						s.result = estimated;
					}
					else
					{
						reading.add(s);
					}
				}
				if (reading.isEmpty())
				{
					return;
				}
			}
			// an access rule can also hide a field record by record. The fields the rules read are checked on
			// every record (each field once per record, not once per rule); a rule that meets a hidden value is not measured for this
			// runner, like a rule on a field hidden for the whole dataset. The system user (scheduled runs) is not checked.
			final com.orchestranetworks.service.SessionPermissions permissions = pSession.isSystemUser() ? null : pSession.getPermissions();
			final Map<Path, SchemaNode> fields = new java.util.LinkedHashMap<Path, SchemaNode>();
			final Set<Path> hidden = new HashSet<Path>();
			if (permissions != null)
			{
				for (final Scan s : reading)
				{
					fields.put(s.local.field, pTable.getTableOccurrenceRootNode().getNode(s.local.field));
					if (s.secondaryField != null)
					{
						fields.put(s.secondaryField, pTable.getTableOccurrenceRootNode().getNode(s.secondaryField));
					}
				}
			}
			long n = 0;
			boolean truncated = false;
			for (Adaptation r; (r = rows.nextAdaptation()) != null;)
			{
				if (n++ >= max)
				{
					truncated = true;
					break;
				}
				if (hidden.size() < fields.size())
				{
					for (final Map.Entry<Path, SchemaNode> f : fields.entrySet())
					{
						if (f.getValue() != null && !hidden.contains(f.getKey()) && permissions.getNodeAccessPermission(f.getValue(), r).isHidden())
						{
							hidden.add(f.getKey());
						}
					}
				}
				final String key = r.getOccurrencePrimaryKey().format();
				for (final Scan s : reading)
				{
					s.check.accept(key, DQEngine.value(r.get(s.local.field)), s.secondaryField == null ? null : DQEngine.value(r.get(s.secondaryField)));
				}
			}
			for (final Scan s : reading)
			{
				final Path hiddenField = hidden.contains(s.local.field) ? s.local.field : s.secondaryField != null && hidden.contains(s.secondaryField) ? s.secondaryField : null;
				if (hiddenField != null)
				{
					s.result = DQEngine.refused(DQEngine.t("dq.engine.fieldHiddenOnRecords", hiddenField.format()));
					continue;
				}
				final Measure m = new Measure();
				m.method = truncated ? "EBX_PARTIAL" : "EBX_EXACT";
				m.evaluated = s.check.evaluated();
				m.failed = s.check.failed();
				m.failedKeys = s.check.failedKeys();
				m.score = s.check.score();
				// 2026-11-30: a run stopped at the cap is not exact
				m.message = truncated ? DQEngine.t("dq.engine.partial", String.valueOf(max), where, DQEngine.PROP_MAX_RECORDS) : DQEngine.t("dq.engine.checkedAll", where);
				s.result = m;
			}
		}
		finally
		{
			rows.close();
		}
	}

	/** The values of a field as the session may read them; null when an access rule hides the field on one of the records. */
	private static Set<String> values(final LocalField pField, final long pMax, final Session pSession)
	{
		final Set<String> out = new HashSet<String>();
		final SchemaNode node = pSession.isSystemUser() ? null : pField.table.getTableOccurrenceRootNode().getNode(pField.field);
		final Request request = pField.table.createRequest();
		request.setSession(pSession);
		final RequestResult rows = request.execute();
		try
		{
			long n = 0;
			for (Adaptation r; (r = rows.nextAdaptation()) != null && n++ < pMax;)
			{
				if (node != null && pSession.getPermissions().getNodeAccessPermission(node, r).isHidden())
				{
					return null;
				}
				final String v = DQEvaluation.text(DQEngine.value(r.get(pField.field)));
				if (v != null)
				{
					out.add(v);
				}
			}
		}
		finally
		{
			rows.close();
		}
		return out;
	}

	/** A multi-valued field counts as present when its list has a value; its text is the values joined. */
	private static Object value(final Object pRaw)
	{
		if (pRaw instanceof List)
		{
			final List<?> l = (List<?>) pRaw;
			if (l.isEmpty())
			{
				return null;
			}
			if (l.size() == 1)
			{
				return l.get(0);
			}
			final StringBuilder b = new StringBuilder();
			for (final Object o : l)
			{
				b.append(b.length() == 0 ? "" : "|").append(o);
			}
			return b.toString();
		}
		return pRaw;
	}

	/** Estimate from the latest profile of the column. */
	static Measure estimate(final Adaptation pDataset, final DQEvaluation.Rule pRule, final Adaptation pColumn)
	{
		final Adaptation profile = DQEngine.latestProfile(pDataset, pColumn.getOccurrencePrimaryKey().format());
		if (profile == null)
		{
			return DQEngine.notMeasurable(DQEngine.t("dq.engine.noProfile"));
		}
		final Measure m = new Measure();
		m.method = "PROFILE_ESTIMATE";
		final long rows = DQEngine.longOf(profile.get(ProfileSnapshot.ROW_COUNT));
		final long nulls = profile.get(ProfileSnapshot.NULL_COUNT) != null ? DQEngine.longOf(profile.get(ProfileSnapshot.NULL_COUNT))
			: DQEngine.rate(profile.get(ProfileSnapshot.NULL_RATE), rows);
		final long distinct = DQEngine.longOf(profile.get(ProfileSnapshot.DISTINCT_COUNT));
		m.evaluated = rows;
		final String t = pRule.type;
		if ("NOT_NULL".equals(t))
		{
			m.failed = nulls;
		}
		else if ("UNIQUE".equals(t))
		{
			m.failed = Math.max(0L, rows - nulls - distinct);
		}
		else if ("RANGE_CHECK".equals(t))
		{
			final BigDecimal lo = DQEvaluation.number(profile.getString(ProfileSnapshot.MIN_VALUE)), hi = DQEvaluation.number(profile.getString(ProfileSnapshot.MAX_VALUE));
			final BigDecimal min = DQEvaluation.number(pRule.minValue), max = DQEvaluation.number(pRule.maxValue);
			if (lo == null || hi == null)
			{
				return DQEngine.error(DQEngine.t("dq.engine.noMinMax"));
			}
			if ((min != null && lo.compareTo(min) < 0) || (max != null && hi.compareTo(max) > 0))
			{
				return DQEngine.error(DQEngine.t("dq.engine.outOfRange", lo.toPlainString(), hi.toPlainString()));
			}
			m.failed = 0;
		}
		else if ("STRING_MAX_LENGTH".equals(t) || "STRING_MIN_LENGTH".equals(t))
		{
			final boolean isMax = "STRING_MAX_LENGTH".equals(t);
			final Object len = profile.get(isMax ? ProfileSnapshot.MAX_LENGTH : ProfileSnapshot.MIN_LENGTH);
			final BigDecimal limit = DQEvaluation.number(isMax ? (pRule.maxValue != null ? pRule.maxValue : pRule.expression) : (pRule.minValue != null ? pRule.minValue : pRule.expression));
			if (!(len instanceof Number) || limit == null)
			{
				return DQEngine.error(DQEngine.t("dq.engine.noLengths"));
			}
			final boolean ok = isMax ? ((Number) len).intValue() <= limit.intValue() : ((Number) len).intValue() >= limit.intValue();
			if (!ok)
			{
				return DQEngine.error(DQEngine.t(isMax ? "dq.engine.lengthMax" : "dq.engine.lengthMin", String.valueOf(len)));
			}
			m.failed = 0;
		}
		else
		{
			return DQEngine.notMeasurable(DQEngine.t("dq.engine.typeNotEstimated", String.valueOf(t)));
		}
		m.score = DQEvaluation.score(m.evaluated, m.failed);
		m.message = DQEngine.t("dq.engine.estimated", DQEngine.day(profile.get(ProfileSnapshot.PROFILED_AT)), String.valueOf(rows));
		return m;
	}

	private static Adaptation latestProfile(final Adaptation pDataset, final String pColumnKey)
	{
		final Request q = pDataset.getTable(CatalogPaths.PROFILE_SNAPSHOT).createRequest();
		q.setXPathFilter("./column='" + pColumnKey.replace("'", "''") + "'");
		final RequestResult rows = q.execute();
		Adaptation best = null;
		Date bestAt = null;
		try
		{
			for (Adaptation r; (r = rows.nextAdaptation()) != null;)
			{
				final Date at = (Date) r.get(ProfileSnapshot.PROFILED_AT);
				if (best == null || (at != null && (bestAt == null || at.after(bestAt))))
				{
					best = r;
					bestAt = at;
				}
			}
		}
		finally
		{
			rows.close();
		}
		return best;
	}

	/** A text of the engine in the deployment's language: the message of a run is stored with it and read later, by anyone. */
	private static String t(final String pKey, final Object... pArgs)
	{
		return CatalogLocales.text(pKey, pArgs);
	}

	private static Measure notMeasurable(final String pMessage)
	{
		final Measure m = DQEngine.error(pMessage);
		m.notMeasurable = true;
		return m;
	}

	private static Measure refused(final String pMessage)
	{
		final Measure m = DQEngine.error(pMessage);
		m.refused = true;
		return m;
	}

	private static Measure error(final String pMessage)
	{
		final Measure m = new Measure();
		m.error = true;
		m.message = pMessage;
		return m;
	}

	// ------------------------------------------------------------------ writing a run

	/** Records a measure: the run row, the rule's latest score and status, the rollups, the alert. */
	static void record(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pOccurrence, final Adaptation pColumn, final Measure pMeasure)
		throws OperationException
	{
		DQEngine.record(pContext, pDataset, pOccurrence, pColumn, pMeasure, true);
	}

	/** As {@link #record}; with {@code pRollUp} false the caller rolls the scores up itself, once for several runs. */
	static void record(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pOccurrence, final Adaptation pColumn, final Measure pMeasure,
		final boolean pRollUp) throws OperationException
	{
		ModuleWrites.privileged(pContext, new ModuleWrites.Body()
		{
			@Override
			public void run() throws OperationException
			{
				DQEngine.recordPrivileged(pContext, pDataset, pOccurrence, pColumn, pMeasure, pRollUp);
			}
		});
	}

	private static void recordPrivileged(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pOccurrence, final Adaptation pColumn,
		final Measure pMeasure, final boolean pRollUp) throws OperationException
	{
		final Date now = new Date();
		final Integer target = (Integer) pOccurrence.get(DQRuleOccurrence.TARGET), acceptable = (Integer) pOccurrence.get(DQRuleOccurrence.ACCEPTABLE);
		final String previousStatus = pOccurrence.getString(DQRuleOccurrence.STATUS);
		final String status = pMeasure.notMeasurable ? "NOT_RUN" : pMeasure.error ? "ERROR" : DQEvaluation.status(pMeasure.score, target, acceptable);
		final String assetKey = pColumn == null ? pOccurrence.getString(DQRuleOccurrence.ASSET) : pColumn.getString(CatalogPaths.Column.ASSET);
		final Adaptation asset = assetKey == null ? null : CatalogRecords.byKey(pDataset, CatalogPaths.ASSET, assetKey);
		String alertKey = null;
		if ("BAD".equals(status) && !"BAD".equals(previousStatus) && asset != null && DQOperations.settings(pDataset).alerts)
		{
			final String crit = pOccurrence.getString(DQRuleOccurrence.CRITICALITY);
			final Adaptation alert = CatalogAlerts.create(pContext, pDataset, "DATA_QUALITY", "CRITICAL".equals(crit) || "HIGH".equals(crit) ? "CRITICAL" : "WARNING",
				asset, pColumn, pOccurrence.getOccurrencePrimaryKey().format() + "|" + new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH).format(now),
				// a code and its arguments, rendered in the reader's language (CatalogAlerts.render), as the SLA alerts are
				CatalogAlerts.title("alert.dq.title.below", pOccurrence.getString(DQRuleOccurrence.NAME)),
				CatalogAlerts.code("alert.dq.below", pMeasure.score.toPlainString(), String.valueOf(acceptable == null ? 80 : acceptable.intValue()),
					String.valueOf(target == null ? 95 : target.intValue()), String.valueOf(pMeasure.failed), String.valueOf(pMeasure.evaluated)),
				null);
			alertKey = alert == null ? null : alert.getOccurrencePrimaryKey().format();
		}
		// the run
		final AdaptationTable runs = pDataset.getTable(CatalogPaths.DQ_RULE_RUN);
		final ValueContextForUpdate run = pContext.getContextForNewOccurrence(runs);
		run.setValue(DQEngine.cut(pOccurrence.getString(DQRuleOccurrence.NAME), 255), DQRuleRun.RULE_LABEL);
		run.setValue(pOccurrence.getString(DQRuleOccurrence.RULE_TYPE), DQRuleRun.RULE_TYPE);
		run.setValue(assetKey, DQRuleRun.ASSET);
		run.setValue(pColumn == null ? null : pColumn.getOccurrencePrimaryKey().format(), DQRuleRun.COLUMN);
		run.setValue(now, DQRuleRun.EXECUTED_AT);
		run.setValue(pMeasure.notMeasurable ? "SKIPPED" : pMeasure.error ? "ERROR" : (pMeasure.failed == 0 ? "PASSED" : "FAILED"), DQRuleRun.STATUS);
		run.setValue(pMeasure.error ? null : BigDecimal.valueOf(pMeasure.evaluated), DQRuleRun.RECORDS_EVALUATED);
		run.setValue(pMeasure.error ? null : BigDecimal.valueOf(pMeasure.failed), DQRuleRun.RECORDS_FAILED);
		run.setValue(pMeasure.score, DQRuleRun.PASS_RATE);
		run.setValue(DQEngine.cut(pMeasure.message, 4000), DQRuleRun.EXECUTION_MESSAGE);
		run.setValue(alertKey, DQRuleRun.TRIGGERED_ALERT);
		run.setValue(pOccurrence.getOccurrencePrimaryKey().format(), DQRuleRun.OCCURRENCE);
		run.setValue(pOccurrence.getString(DQRuleOccurrence.DIMENSION), DQRuleRun.DIMENSION);
		run.setValue(pMeasure.method == null ? pOccurrence.getString(DQRuleOccurrence.METHOD) : pMeasure.method, DQRuleRun.METHOD);
		run.setValue(pMeasure.score, DQRuleRun.SCORE);
		run.setValue(status, DQRuleRun.SCORE_STATUS);
		run.setValue(pMeasure.failedKeys.isEmpty() ? null
			: DQEngine.json(pMeasure.failedKeys.size() > DQEvaluation.MAX_FAILED_KEYS ? pMeasure.failedKeys.subList(0, DQEvaluation.MAX_FAILED_KEYS) : pMeasure.failedKeys),
			DQRuleRun.FAILED_KEYS);
		if (runs.getTableOccurrenceRootNode().getNode(DQRuleRun.EXCEPTION_FILE) != null)
		{
			run.setValue(pMeasure.exceptionFile, DQRuleRun.EXCEPTION_FILE);
		}
		final Adaptation runRow = pContext.doCreateOccurrence(run, runs);
		// the rule
		final ValueContextForUpdate occ = pContext.getContext(pOccurrence.getAdaptationName());
		// a run that failed (status ERROR) keeps the last measured score and row counts on the rule.
		// The roll-ups then go on counting the rule with its last known score, and show ERROR, instead of rising because a failing rule
		// dropped out of them. A rule that cannot be measured at all (NOT_RUN: no profile) has no score, as before.
		if (!DQEvaluation.keepsLastScore(pMeasure.error, pMeasure.notMeasurable))
		{
			occ.setValue(pOccurrence.get(DQRuleOccurrence.SCORE), DQRuleOccurrence.PREVIOUS_SCORE);
			occ.setValue(pMeasure.score, DQRuleOccurrence.SCORE);
			occ.setValue(pMeasure.error ? null : BigDecimal.valueOf(pMeasure.evaluated), DQRuleOccurrence.TOTAL_ROWS);
			occ.setValue(pMeasure.error ? null : BigDecimal.valueOf(pMeasure.failed), DQRuleOccurrence.FAILED_ROWS);
		}
		occ.setValue(status, DQRuleOccurrence.STATUS);
		occ.setValue(now, DQRuleOccurrence.LAST_RUN_AT);
		if (pOccurrence.getSchemaNode().getNode(DQRuleOccurrence.LAST_METHOD) != null)
		{
			occ.setValue(pMeasure.method == null ? pOccurrence.getString(DQRuleOccurrence.METHOD) : pMeasure.method, DQRuleOccurrence.LAST_METHOD);
		}
		occ.setValue(DQEngine.cut(pMeasure.message, 2000), DQRuleOccurrence.MESSAGE);
		if (pOccurrence.getSchemaNode().getNode(DQRuleOccurrence.EXCEPTION_FILE) != null && pMeasure.exceptionFile != null)
		{
			occ.setValue(pMeasure.exceptionFile, DQRuleOccurrence.EXCEPTION_FILE);
		}
		final Adaptation updated = pContext.doModifyContent(pOccurrence, occ);
		// tickets and notifications
		final DQOperations.Outcome outcome = new DQOperations.Outcome();
		outcome.occurrence = updated == null ? pOccurrence : updated;
		outcome.column = pColumn;
		outcome.asset = asset;
		outcome.previousScore = (BigDecimal) pOccurrence.get(DQRuleOccurrence.SCORE);
		outcome.score = pMeasure.score;
		outcome.previousStatus = previousStatus;
		outcome.status = status;
		outcome.failed = pMeasure.failed;
		outcome.evaluated = pMeasure.evaluated;
		outcome.alertKey = alertKey;
		outcome.runKey = runRow == null ? null : runRow.getOccurrencePrimaryKey().format();
		DQOperations.afterRun(pContext, pDataset, outcome);
		if (pRollUp)
		{
			DQEngine.rollupFor(pContext, pDataset, pColumn == null ? null : pColumn.getOccurrencePrimaryKey().format(), assetKey);
		}
	}

	/** Records a score measured outside (manual entry or an external tool): same bookkeeping as a run, measured by {@code pMethod}. */
	public static void recordExternal(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pOccurrence, final BigDecimal pScore,
		final Long pTotal, final Long pFailed, final String pMessage) throws OperationException
	{
		final Adaptation column = CatalogRecords.byKey(pDataset, CatalogPaths.COLUMN, pOccurrence.getString(DQRuleOccurrence.COLUMN));
		final Measure m = new Measure();
		m.method = pOccurrence.getString(DQRuleOccurrence.METHOD);
		m.score = pScore;
		m.evaluated = pTotal == null ? 0 : pTotal.longValue();
		m.failed = pFailed == null ? 0 : pFailed.longValue();
		m.message = pMessage;
		DQEngine.record(pContext, pDataset, pOccurrence, column, m);
	}

	// ------------------------------------------------------------------ rollups

	/** Recomputes the score of the column, its asset, the glossary term of the column and the products holding the asset. */
	public static void rollupFor(final ProcedureContext pContext, final Adaptation pDataset, final String pColumnKey, final String pAssetKey) throws OperationException
	{
		DQEngine.rollupMany(pContext, pDataset, pColumnKey == null ? java.util.Collections.<String> emptySet() : java.util.Collections.singleton(pColumnKey),
			pAssetKey == null ? java.util.Collections.<String> emptySet() : java.util.Collections.singleton(pAssetKey));
	}

	/**
	 * Recomputes the scores that depend on several columns and assets, reading the rules once: each column and its glossary term, each
	 * asset, the products holding one of the assets, their domains, then every scorecard. A term, a product or a domain shared by
	 * several of them is written once.
	 */
	static void rollupMany(final ProcedureContext pContext, final Adaptation pDataset, final java.util.Collection<String> pColumnKeys,
		final java.util.Collection<String> pAssetKeys) throws OperationException
	{
		final List<Adaptation> all = DQEngine.occurrences(pDataset, null);
		final Map<String, String> termOfColumn = new HashMap<String, String>();
		final Set<String> termsDone = new HashSet<String>();
		for (final String columnKey : pColumnKeys)
		{
			DQEngine.write(pContext, pDataset, CatalogPaths.COLUMN, columnKey, DQEngine.rollup(all, CatalogPaths.DQRuleOccurrence.COLUMN, columnKey));
			final Adaptation column = CatalogRecords.byKey(pDataset, CatalogPaths.COLUMN, columnKey);
			final String term = column == null ? null : column.getString(CatalogPaths.Column.GLOSSARY_TERM);
			if (term != null && termsDone.add(term))
			{
				final List<Adaptation> ofTerm = new ArrayList<Adaptation>();
				for (final Adaptation o : all)
				{
					final String col = o.getString(DQRuleOccurrence.COLUMN);
					String t = termOfColumn.get(col);
					if (t == null && !termOfColumn.containsKey(col))
					{
						final Adaptation c = CatalogRecords.byKey(pDataset, CatalogPaths.COLUMN, col);
						t = c == null ? null : c.getString(CatalogPaths.Column.GLOSSARY_TERM);
						termOfColumn.put(col, t);
					}
					if (term.equals(t))
					{
						ofTerm.add(o);
					}
				}
				DQEngine.write(pContext, pDataset, CatalogPaths.GLOSSARY_TERM, term, DQEvaluation.rollup(DQEngine.scored(ofTerm)));
			}
		}
		final Set<String> assetKeys = new LinkedHashSet<String>(pAssetKeys);
		final Set<String> domains = new LinkedHashSet<String>();
		for (final String assetKey : assetKeys)
		{
			DQEngine.write(pContext, pDataset, CatalogPaths.ASSET, assetKey, DQEngine.rollup(all, DQRuleOccurrence.ASSET, assetKey));
			final Adaptation asset = CatalogRecords.byKey(pDataset, CatalogPaths.ASSET, assetKey);
			final String domain = asset == null ? null : asset.getString(CatalogPaths.Asset.DOMAIN);
			if (domain != null)
			{
				domains.add(domain);
			}
		}
		if (!assetKeys.isEmpty())
		{
			// the products holding one of the assets
			final RequestResult products = pDataset.getTable(CatalogPaths.DATA_PRODUCT).createRequest().execute();
			try
			{
				for (Adaptation p; (p = products.nextAdaptation()) != null;)
				{
					final Object members = p.get(CatalogPaths.DataProduct.ASSETS);
					if (!(members instanceof List))
					{
						continue;
					}
					final Set<String> keys = new LinkedHashSet<String>();
					boolean concerned = false;
					for (final Object k : (List<?>) members)
					{
						keys.add(String.valueOf(k));
						concerned |= assetKeys.contains(String.valueOf(k));
					}
					if (!concerned)
					{
						continue;
					}
					final List<Adaptation> ofProduct = new ArrayList<Adaptation>();
					for (final Adaptation o : all)
					{
						if (keys.contains(o.getString(DQRuleOccurrence.ASSET)))
						{
							ofProduct.add(o);
						}
					}
					DQEngine.write(pContext, pDataset, CatalogPaths.DATA_PRODUCT, p.getOccurrencePrimaryKey().format(), DQEvaluation.rollup(DQEngine.scored(ofProduct)));
				}
			}
			finally
			{
				products.close();
			}
		}
		// the domains of the assets
		for (final String domain : domains)
		{
			final Set<String> ofDomain = new LinkedHashSet<String>();
			final Request q = pDataset.getTable(CatalogPaths.ASSET).createRequest();
			q.setXPathFilter("./domain='" + domain.replace("'", "''") + "'");
			final RequestResult assets = q.execute();
			try
			{
				for (Adaptation a; (a = assets.nextAdaptation()) != null;)
				{
					ofDomain.add(a.getOccurrencePrimaryKey().format());
				}
			}
			finally
			{
				assets.close();
			}
			final List<Adaptation> rules = new ArrayList<Adaptation>();
			for (final Adaptation o : all)
			{
				if (ofDomain.contains(o.getString(DQRuleOccurrence.ASSET)))
				{
					rules.add(o);
				}
			}
			DQEngine.write(pContext, pDataset, CatalogPaths.DOMAIN, domain, DQEvaluation.rollup(DQEngine.scored(rules)));
		}
		DQEngine.rollupScorecards(pContext, pDataset, all);
	}

	/** Recomputes every scorecard: its explicit rules, the rules of its assets and the rules of the columns carrying its terms. */
	static void rollupScorecards(final ProcedureContext pContext, final Adaptation pDataset, final List<Adaptation> pAll) throws OperationException
	{
		if (!DQOperations.hasTable(pDataset, CatalogPaths.DQ_SCORECARD))
		{
			return;
		}
		final RequestResult cards = pDataset.getTable(CatalogPaths.DQ_SCORECARD).createRequest().execute();
		try
		{
			for (Adaptation card; (card = cards.nextAdaptation()) != null;)
			{
				DQEngine.write(pContext, pDataset, CatalogPaths.DQ_SCORECARD, card.getOccurrencePrimaryKey().format(),
					DQEvaluation.rollup(DQEngine.scored(DQEngine.rulesOfScorecard(pDataset, card, pAll))));
			}
		}
		finally
		{
			cards.close();
		}
	}

	/** Scores one scorecard (on save), with its own privileges. */
	public static void scoreScorecard(final ProcedureContext pContext, final Adaptation pCard) throws OperationException
	{
		final Adaptation dataset = pCard.getContainer();
		ModuleWrites.privileged(pContext, new ModuleWrites.Body()
		{
			@Override
			public void run() throws OperationException
			{
				DQEngine.write(pContext, dataset, CatalogPaths.DQ_SCORECARD, pCard.getOccurrencePrimaryKey().format(),
					DQEvaluation.rollup(DQEngine.scored(DQEngine.rulesOfScorecard(dataset, pCard, DQEngine.occurrences(dataset, null)))));
			}
		});
	}

	/** The rules a scorecard counts, without duplicates. */
	public static List<Adaptation> rulesOfScorecard(final Adaptation pDataset, final Adaptation pCard, final List<Adaptation> pAll)
	{
		final Set<String> rules = DQEngine.strings(pCard.get(CatalogPaths.DQScorecard.RULES));
		final Set<String> assets = DQEngine.strings(pCard.get(CatalogPaths.DQScorecard.ASSETS));
		final Set<String> terms = DQEngine.strings(pCard.get(CatalogPaths.DQScorecard.GLOSSARY_TERMS));
		final Map<String, String> termOfColumn = new HashMap<String, String>();
		final List<Adaptation> out = new ArrayList<Adaptation>();
		for (final Adaptation o : pAll)
		{
			boolean in = rules.contains(o.getOccurrencePrimaryKey().format()) || assets.contains(o.getString(DQRuleOccurrence.ASSET));
			if (!in && !terms.isEmpty())
			{
				final String col = o.getString(DQRuleOccurrence.COLUMN);
				if (!termOfColumn.containsKey(col))
				{
					final Adaptation c = CatalogRecords.byKey(pDataset, CatalogPaths.COLUMN, col);
					termOfColumn.put(col, c == null ? null : c.getString(CatalogPaths.Column.GLOSSARY_TERM));
				}
				in = terms.contains(termOfColumn.get(col));
			}
			if (in)
			{
				out.add(o);
			}
		}
		return out;
	}

	private static Set<String> strings(final Object pList)
	{
		final Set<String> out = new LinkedHashSet<String>();
		if (pList instanceof List)
		{
			for (final Object o : (List<?>) pList)
			{
				if (o != null)
				{
					out.add(String.valueOf(o));
				}
			}
		}
		return out;
	}

	private static DQEvaluation.Rollup rollup(final List<Adaptation> pAll, final Path pField, final String pKey)
	{
		final List<Adaptation> mine = new ArrayList<Adaptation>();
		for (final Adaptation o : pAll)
		{
			if (pKey.equals(o.getString(pField)))
			{
				mine.add(o);
			}
		}
		return DQEvaluation.rollup(DQEngine.scored(mine));
	}

	static List<DQEvaluation.Scored> scored(final List<Adaptation> pOccurrences)
	{
		final List<DQEvaluation.Scored> out = new ArrayList<DQEvaluation.Scored>();
		for (final Adaptation o : pOccurrences)
		{
			if (Boolean.FALSE.equals(o.get(DQRuleOccurrence.ENABLED)))
			{
				continue;
			}
			out.add(new DQEvaluation.Scored((BigDecimal) o.get(DQRuleOccurrence.SCORE), o.getString(DQRuleOccurrence.CRITICALITY),
				o.getString(DQRuleOccurrence.DIMENSION), o.getString(DQRuleOccurrence.STATUS)));
		}
		return out;
	}

	/** Every rule occurrence, or those matching {@code pXPath}. */
	public static List<Adaptation> occurrences(final Adaptation pDataset, final String pXPath)
	{
		return DQEngine.occurrences(pDataset, pXPath, null);
	}

	/** The rule occurrences matching the filter, as the given session may see them (all of them with a null session). */
	public static List<Adaptation> occurrences(final Adaptation pDataset, final String pXPath, final com.orchestranetworks.service.Session pSession)
	{
		final Request q = pDataset.getTable(CatalogPaths.DQ_RULE_OCCURRENCE).createRequest();
		if (pSession != null)
		{
			q.setSession(pSession);
		}
		if (pXPath != null)
		{
			q.setXPathFilter(pXPath);
		}
		final RequestResult rows = q.execute();
		final List<Adaptation> out = new ArrayList<Adaptation>();
		try
		{
			for (Adaptation r; (r = rows.nextAdaptation()) != null;)
			{
				out.add(r);
			}
		}
		finally
		{
			rows.close();
		}
		return out;
	}

	private static void write(final ProcedureContext pContext, final Adaptation pDataset, final Path pTable, final String pKey, final DQEvaluation.Rollup pRollup)
		throws OperationException
	{
		final AdaptationTable table = pDataset.getTable(pTable);
		if (table.getTableOccurrenceRootNode().getNode(CatalogPaths.Column.DQ_SCORE) == null)
		{
			return; // the model of this instance has no score fields yet
		}
		final Adaptation row = table.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pKey));
		if (row == null)
		{
			return;
		}
		final ValueContextForUpdate u = pContext.getContext(row.getAdaptationName());
		u.setValue(pRollup.score, CatalogPaths.Column.DQ_SCORE);
		u.setValue(pRollup.rules == 0 ? null : pRollup.status, CatalogPaths.Column.DQ_STATUS);
		u.setValue(Integer.valueOf(pRollup.rules), CatalogPaths.Column.DQ_RULE_COUNT);
		u.setValue(pRollup.rules == 0 ? null : pRollup.dimensionsJson(), CatalogPaths.Column.DQ_DIMENSIONS);
		u.setValue(new Date(), CatalogPaths.Column.DQ_UPDATED_AT);
		pContext.doModifyContent(row, u);
		DQOperations.snapshot(pContext, pDataset, DQEngine.scopeOf(pTable), pKey, pRollup);
	}

	static String scopeOf(final Path pTable)
	{
		if (pTable.equals(CatalogPaths.COLUMN))
		{
			return "COLUMN";
		}
		if (pTable.equals(CatalogPaths.ASSET))
		{
			return "ASSET";
		}
		if (pTable.equals(CatalogPaths.GLOSSARY_TERM))
		{
			return "TERM";
		}
		if (pTable.equals(CatalogPaths.DATA_PRODUCT))
		{
			return "PRODUCT";
		}
		if (pTable.equals(CatalogPaths.DOMAIN))
		{
			return "DOMAIN";
		}
		return "SCORECARD";
	}

	// ------------------------------------------------------------------ helpers

	static long maxRecords()
	{
		try
		{
			return Math.max(1L, Long.parseLong(System.getProperty(PROP_MAX_RECORDS, "2000000").trim()));
		}
		catch (final NumberFormatException ex)
		{
			return 2000000L;
		}
	}

	private static long longOf(final Object pValue)
	{
		return pValue instanceof Number ? ((Number) pValue).longValue() : 0L;
	}

	private static long rate(final Object pRate, final long pRows)
	{
		return pRate instanceof BigDecimal ? ((BigDecimal) pRate).multiply(BigDecimal.valueOf(pRows)).setScale(0, java.math.RoundingMode.HALF_UP).longValue() : 0L;
	}

	private static String day(final Object pDate)
	{
		return pDate instanceof Date ? new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH).format((Date) pDate) : DQEngine.t("dq.engine.unknownDate");
	}

	private static String cut(final String pText, final int pMax)
	{
		return pText == null || pText.length() <= pMax ? pText : pText.substring(0, pMax);
	}

	private static String json(final List<String> pValues)
	{
		try
		{
			return JSON.writeValueAsString(pValues);
		}
		catch (final Exception ex)
		{
			return null;
		}
	}
}
