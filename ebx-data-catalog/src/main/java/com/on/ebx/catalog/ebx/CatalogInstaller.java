package com.on.ebx.catalog.ebx;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationHome;
import com.onwbp.adaptation.AdaptationName;
import com.onwbp.adaptation.AdaptationReference;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.onwbp.base.text.UserMessage;
import com.orchestranetworks.instance.HomeCreationSpec;
import com.orchestranetworks.instance.HomeKey;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.SchemaLocation;
import com.orchestranetworks.service.LoggingCategory;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.Profile;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Creates the {@code DataCatalog} dataspace and dataset under the reference dataspace at module
 * startup when they are missing, and seeds the reference tables (the tags of the packaged
 * {@code catalog-config.json}, a few domains). Idempotent: existing rows are never touched, only missing seed rows
 * are added. Everything else in the dataset is written by ebx-connectors flows or by users.
 */
public final class CatalogInstaller
{
	private CatalogInstaller()
	{
	}

	/** Lazy installation from any entry point that has a session; safe to invoke repeatedly. */
	/** Set once an installation reached the dataset: the checks below then belong to startup, not to every REST call. */
	static final java.util.concurrent.atomic.AtomicBoolean INSTALLED = new java.util.concurrent.atomic.AtomicBoolean(false);

	/**
	 * Installs when nothing has been installed since the server started. The REST resource calls it on
	 * each request; rerunning the whole installation there (flows, Collibra, sweeps) cost ~0.4 s per
	 * OpenLineage event.
	 * <p>
	 * Only for the system user or an administrator: the installation creates the dataspace and writes with all
	 * privileges, which an ordinary caller's session must never trigger. When the startup installation has not
	 * finished (or failed), such a caller finds the catalog absent until an administrator's call or a restart
	 * installs it.
	 */
	public static void ensure(final Repository pRepository, final Session pSession)
	{
		if (CatalogInstaller.INSTALLED.get() || !CatalogAccess.isPrivileged(pSession))
		{
			return;
		}
		final Repository repository = pRepository == null ? Repository.getDefault() : pRepository;
		CatalogInstaller.install(repository, pSession, CatalogPaths.MODULE_NAME, LoggingCategory.getKernel());
	}

	public static synchronized void install(final Repository pRepository, final Session pSession, final String pModuleName,
		final LoggingCategory pLog)
	{
		try
		{
			AdaptationHome home = pRepository.lookupHome(HomeKey.forBranchName(CatalogPaths.DATASPACE));
			if (home == null)
			{
				final HomeCreationSpec spec = new HomeCreationSpec();
				spec.setKey(HomeKey.forBranchName(CatalogPaths.DATASPACE));
				spec.setParent(pRepository.getReferenceBranch());
				spec.setOwner(Profile.ADMINISTRATOR);
				spec.setLabel(UserMessage.createInfo("Data catalog"));
				spec.setDescription(UserMessage.createInfo("Data catalog: sources, assets, columns, lineage, profiling, tags, glossary, data products, access requests."));
				home = pRepository.createHome(spec, pSession);
				pLog.info("[data-catalog] dataspace DataCatalog created");
			}
			Adaptation dataset = home.findAdaptationOrNull(AdaptationName.forName(CatalogPaths.DATASET));
			if (dataset != null && !CatalogInstaller.belongsTo(dataset, pModuleName))
			{
				// Never write into a dataset of the same name that is not ours (a customer's own DataCatalog, a DMA model...).
				pLog.error("[data-catalog] installation stopped: dataset " + CatalogPaths.DATASPACE + "/" + CatalogPaths.DATASET + " uses the data model "
					+ CatalogInstaller.schemaOf(dataset) + ", not " + CatalogPaths.MODEL_PATH + " of module " + pModuleName
					+ ". Nothing was written. Install the catalog elsewhere with -Debx.catalog.dataspace=<key> (and -Debx.catalog.dataset=<name>).");
				return;
			}
			if (dataset == null)
			{
				final AdaptationHome target = home;
				final ProcedureResult result = ProgrammaticService.createForSession(pSession, home).execute(new Procedure()
				{
					@Override
					public void execute(final ProcedureContext pContext) throws Exception
					{
						pContext.setAllPrivileges(true);
						final Adaptation created = pContext.doCreateRoot(
							SchemaLocation.forPathInModule(CatalogPaths.MODEL_PATH, pModuleName),
							AdaptationReference.forPersistentName(CatalogPaths.DATASET), Profile.ADMINISTRATOR);
						pContext.setInstanceLabel(created, UserMessage.createInfo("Data catalog"));
					}
				});
				if (result.hasFailed())
				{
					pLog.error("[data-catalog] dataset creation failed: " + result.getExceptionFullMessage(java.util.Locale.ENGLISH));
					return;
				}
				dataset = target.findAdaptationOrNull(AdaptationName.forName(CatalogPaths.DATASET));
				pLog.info("[data-catalog] dataset DataCatalog created");
			}
			if (dataset != null)
			{
				CatalogInstaller.seed(pSession, dataset, pLog);
				// lot 17: every free-text owner, steward and expert becomes a Person (independent of seedConfig: it is the user's data)
				People.migrate(pSession, dataset, pLog);
				CatalogInstaller.seedDemoSource(pRepository, pSession, dataset, pLog);
				CatalogFlows.ensureAll(pRepository, pSession, dataset, pLog);
				try
				{
					// UX-004: snapshots stored without their profiling time (their columns read "never profiled")
					ProfileDates.repairOnce(pSession, dataset, pLog);
				}
				catch (final RuntimeException ex)
				{
					pLog.warn("[data-catalog] profile dates not repaired: " + ex);
				}
				CatalogFlows.ensureAlertFlow(pRepository, pSession, pLog);
				final int nativePorts = OutputPorts.ensureNativePorts(pRepository, pSession);
				if (nativePorts > 0)
				{
					pLog.info("[data-catalog] " + nativePorts + " native output port(s) seeded");
				}
				CollibraFlows.ensure(pRepository, pSession, pLog);
				// audit D2-06: the repairs that read whole tables run after the start, on their own thread (StartupPasses)
				CatalogInstaller.scheduleRepairs(pSession, dataset, pLog);
				CatalogInstaller.INSTALLED.set(true);
			}
		}
		catch (final Exception ex)
		{
			pLog.error("[data-catalog] installation failed: " + ex, ex);
		}
	}

	/** Audit D2-06: the one-time passes that scan whole tables, handed to {@link StartupPasses}; none runs on the calling thread. */
	static void scheduleRepairs(final Session pSession, final Adaptation pDataset, final LoggingCategory pLog)
	{
		final java.util.List<StartupPasses.Pass> passes = new java.util.ArrayList<StartupPasses.Pass>();
		passes.add(new StartupPasses.Pass("approval links of the access alerts")
		{
			@Override
			void run()
			{
				// audit D-11: alerts written by earlier versions carried the approval link in clear
				ExternalApprovals.scrubIssuedLinks(pSession, pDataset, pLog);
			}
		});
		passes.add(new StartupPasses.Pass("plain texts of existing alerts")
		{
			@Override
			void run()
			{
				// L7c: the dispatch mapping reads titleText/messageText; alerts older than those fields get them once (bounded)
				AlertTextRepair.fillOnce(pSession, pDataset, pLog);
			}
		});
		passes.add(new StartupPasses.Pass("lineage placeholder columns")
		{
			@Override
			void run()
			{
				ColumnPlaceholders.sweepOnce(pSession, pDataset, pLog);
			}
		});
		passes.add(new StartupPasses.Pass("term suggestions without a column")
		{
			@Override
			void run()
			{
				// audit D-07: term suggestions whose column the natural-key change of the model emptied
				KeyMigration.sweepOnce(pSession, pDataset, pLog);
			}
		});
		passes.add(new StartupPasses.Pass("raw statistics of text columns")
		{
			@Override
			void run()
			{
				// audit D2-02: minValue/maxValue/meanValue written by earlier versions for text columns are real data values
				RawValues.purgeOnce(pSession, pDataset, pLog);
			}
		});
		passes.add(new StartupPasses.Pass("stored trust scores")
		{
			@Override
			void run() throws Exception
			{
				// audit D2-03: no score stays empty after the installation; bounded rounds, then the daily task takes over
				final int stored = TrustScoreStore.fillMissing(pDataset.getHome().getRepository(), pSession);
				pLog.info("[data-catalog] stored trust scores: " + stored + " row(s) scored at start");
			}
		});
		StartupPasses.schedule(passes, StartupPasses.mode(), pLog);
	}

	private static String schemaOf(final Adaptation pDataset)
	{
		try
		{
			return String.valueOf(pDataset.getSchemaLocation().format());
		}
		catch (final RuntimeException ex)
		{
			return "?";
		}
	}

	/**
	 * True only when the dataset's model is {@code DataCatalog.xsd} packaged by this module
	 * (urn:ebx:module:&lt;module&gt;:/WEB-INF/ebx/schemas/DataCatalog.xsd). A dataset with the same name on a
	 * DMA publication or on another module's model is not the catalog, whatever it is called.
	 */
	static boolean belongsTo(final Adaptation pDataset, final String pModuleName)
	{
		try
		{
			final SchemaLocation location = pDataset.getSchemaLocation();
			final String module = pModuleName == null ? CatalogPaths.MODULE_NAME : pModuleName;
			return location.isPackagedInModule() && module.equals(location.getModuleName())
				&& CatalogInstaller.samePath(CatalogPaths.MODEL_PATH, location.getPathInModule());
		}
		catch (final RuntimeException ex)
		{
			return false;
		}
	}

	static boolean samePath(final String pExpected, final String pActual)
	{
		if (pActual == null)
		{
			return false;
		}
		final String a = pActual.trim().startsWith("/") ? pActual.trim() : "/" + pActual.trim();
		return pExpected.equals(a);
	}

	/**
	 * The catalog dataset, or null when it does not exist or is not ours ({@link #belongsTo}). Every
	 * reader and writer of the catalog goes through this: a same-named dataset of a customer is never touched.
	 */
	public static Adaptation dataset(final Repository pRepository)
	{
		final Adaptation dataset = CatalogInstaller.rawDataset(pRepository);
		return dataset != null && CatalogInstaller.belongsTo(dataset, CatalogPaths.MODULE_NAME) ? dataset : null;
	}

	/** True once an installation reached the dataset since the server started (the status route reports it). */
	public static boolean installed()
	{
		return CatalogInstaller.INSTALLED.get();
	}

	/** {@code VERIFIED}, {@code ABSENT} or {@code FOREIGN} (a dataset of that name on another model), for the REST contract. */
	public static String datasetState(final Repository pRepository)
	{
		final Adaptation dataset = CatalogInstaller.rawDataset(pRepository);
		return dataset == null ? "ABSENT" : CatalogInstaller.belongsTo(dataset, CatalogPaths.MODULE_NAME) ? "VERIFIED" : "FOREIGN";
	}

	private static Adaptation rawDataset(final Repository pRepository)
	{
		if (pRepository == null)
		{
			return null;
		}
		final AdaptationHome home = pRepository.lookupHome(HomeKey.forBranchName(CatalogPaths.DATASPACE));
		return home == null ? null : home.findAdaptationOrNull(AdaptationName.forName(CatalogPaths.DATASET));
	}

	// ------------------------------------------------------------------ seed

	/**
	 * The tags come from one file only, packaged with the module's classes (section {@code Tag}): code,
	 * label, family, sensitivity, description, detection pattern (Java regex on sampled values),
	 * threshold %, column-name hints, accepted data types, people-only flag, auto-apply, active. The same
	 * file is what data-catalog-module/config/load_config.py loads and exports, so there is no second
	 * list to keep in step with the code.
	 */
	static final String CONFIG_RESOURCE = "/com/on/ebx/catalog/catalog-config.json";

	/** The fields a tag got when the column-name vocabulary moved from the code to the Tag table (2026-09-15). */
	static final String[] NAME_RULE_FIELDS = { "nameHints", "dataTypes", "peopleOnly" };

	static final String[][] DOMAINS = {
		{ "CUSTOMER", "Customer", "Customers, contacts, accounts and their interactions.", "10" },
		{ "SALES", "Sales", "Orders, invoices, revenue.", "20" },
		{ "FINANCE", "Finance", "Ledger, budgets, controlling.", "30" },
		{ "HR", "Human resources", "Employees, payroll, organisation.", "40" },
		{ "PRODUCT", "Product", "Products, materials, catalogues.", "50" },
		{ "REFERENCE", "Reference data", "Countries, currencies, code lists.", "90" },
	};

	/**
	 * Configuration data (tags with their detection patterns and name hints, domains): created when
	 * missing, never overwritten, so a customer's own list survives restarts. One exception, the
	 * upgrade to name hints kept in the Tag table: while no tag has any name hint yet, the existing
	 * tags of the file get their {@code nameHints}, {@code dataTypes} and {@code peopleOnly} (those
	 * fields only). Disable everything with {@code -Debx.catalog.seedConfig=false} to start from an
	 * empty configuration and load your own (data-catalog-module/config/load_config.py loads a JSON
	 * export through Data Services).
	 */
	private static void seed(final Session pSession, final Adaptation pDataset, final LoggingCategory pLog)
	{
		if ("false".equalsIgnoreCase(System.getProperty("ebx.catalog.seedConfig", "true")))
		{
			return;
		}
		final JsonNode configTags = CatalogInstaller.packagedTags(pLog);
		final JsonNode configTerms = CatalogInstaller.packagedSection("GlossaryTerm", pLog);
		final int[] counts = new int[8];
		final ProcedureResult result = ProgrammaticService.createForSession(pSession, pDataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				pContext.setAllPrivileges(true);
				final AdaptationTable tags = pDataset.getTable(CatalogPaths.TAG);
				final boolean firstHints = tags.getTableOccurrenceRootNode().getNode(CatalogPaths.Tag.NAME_HINTS) != null && CatalogInstaller.noTagHasHints(tags);
				for (final JsonNode row : configTags)
				{
					final String code = row.path("code").asText("");
					if (code.isEmpty())
					{
						continue;
					}
					final Adaptation existing = tags.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(code));
					if (existing == null)
					{
						final ValueContextForUpdate value = pContext.getContextForNewOccurrence(tags);
						final Iterator<Map.Entry<String, JsonNode>> fields = row.fields();
						while (fields.hasNext())
						{
							final Map.Entry<String, JsonNode> field = fields.next();
							CatalogInstaller.set(value, field.getKey(), field.getValue());
						}
						pContext.doCreateOccurrence(value, tags);
						counts[0]++;
					}
					else if (firstHints && row.has("nameHints"))
					{
						final ValueContextForUpdate value = pContext.getContext(existing.getAdaptationName());
						for (final String field : CatalogInstaller.NAME_RULE_FIELDS)
						{
							if (row.has(field)) CatalogInstaller.set(value, field, row.get(field));
						}
						pContext.doModifyContent(existing, value);
						counts[3]++;
					}
				}
				// 2026-09-30: the concepts the BUSINESS identifier tags stand for, as glossary terms carrying those tags
				counts[5] += CatalogInstaller.seedTerms(pContext, pDataset, configTerms, counts);
				counts[7] += CatalogInstaller.backfillProductFieldTerms(pContext, pDataset);
				final AdaptationTable domains = pDataset.getTable(CatalogPaths.DOMAIN);
				for (final String[] domain : CatalogInstaller.DOMAINS)
				{
					if (domains.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(domain[0])) != null)
					{
						continue;
					}
					final ValueContextForUpdate value = pContext.getContextForNewOccurrence(domains);
					value.setValue(domain[0], CatalogPaths.Domain.CODE);
					value.setValue(domain[1], CatalogPaths.Domain.LABEL);
					value.setValue(domain[2], CatalogPaths.Domain.DESCRIPTION);
					value.setValue(Integer.valueOf(domain[3]), CatalogPaths.Domain.DISPLAY_ORDER);
					pContext.doCreateOccurrence(value, domains);
					counts[1]++;
				}
				// the tagging settings record, carrying over a -Debx.catalog.llm.* configuration made before the table existed
				final AdaptationTable settings = pDataset.getSchemaNode().getNode(CatalogPaths.TAGGING_SETTINGS) == null ? null
					: pDataset.getTable(CatalogPaths.TAGGING_SETTINGS);
				if (settings != null && settings.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(CatalogPaths.TaggingSettings.DEFAULT_CODE)) == null)
				{
					final LlmTagging.Settings current = LlmTagging.propertySettings();
					final ValueContextForUpdate value = pContext.getContextForNewOccurrence(settings);
					value.setValue(CatalogPaths.TaggingSettings.DEFAULT_CODE, CatalogPaths.TaggingSettings.CODE);
					value.setValue(Boolean.valueOf(current.enabled), CatalogPaths.TaggingSettings.LLM_ENABLED);
					value.setValue(current.connector.isEmpty() ? null : current.connector, CatalogPaths.TaggingSettings.LLM_CONNECTOR);
					value.setValue(current.values.toUpperCase(java.util.Locale.ENGLISH), CatalogPaths.TaggingSettings.SAMPLE_VALUES);
					value.setValue(Integer.valueOf(current.maxValues), CatalogPaths.TaggingSettings.MAX_VALUES);
					value.setValue(Integer.valueOf(current.batchSize), CatalogPaths.TaggingSettings.BATCH_SIZE);
					value.setValue(Integer.valueOf(current.minConfidence), CatalogPaths.TaggingSettings.MIN_CONFIDENCE);
					pContext.doCreateOccurrence(value, settings);
					counts[2]++;
				}
				// lot 17: the governance settings (administrators stand in for people without EBX access, links off) with a fresh signing secret
				final AdaptationTable governance = pDataset.getSchemaNode().getNode(CatalogPaths.GOVERNANCE_SETTINGS) == null ? null
					: pDataset.getTable(CatalogPaths.GOVERNANCE_SETTINGS);
				if (governance != null && governance.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(CatalogPaths.GovernanceSettings.DEFAULT_CODE)) == null)
				{
					final byte[] secret = new byte[32];
					new java.security.SecureRandom().nextBytes(secret);
					final ValueContextForUpdate value = pContext.getContextForNewOccurrence(governance);
					value.setValue(CatalogPaths.GovernanceSettings.DEFAULT_CODE, CatalogPaths.GovernanceSettings.CODE);
					value.setValue(Profile.ADMINISTRATOR.format(), CatalogPaths.GovernanceSettings.FALLBACK_PROFILE);
					value.setValue(Boolean.TRUE, CatalogPaths.GovernanceSettings.NOTIFY_EXTERNAL);
					value.setValue(Boolean.FALSE, CatalogPaths.GovernanceSettings.EXTERNAL_APPROVAL_LINKS);
					value.setValue(Integer.valueOf(7), CatalogPaths.GovernanceSettings.LINK_VALIDITY_DAYS);
					value.setValue("http://localhost:8080", CatalogPaths.GovernanceSettings.PUBLIC_BASE_URL);
					value.setValue(new com.orchestranetworks.security.PasswordTypeEncryption().encrypt(java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(secret)),
						CatalogPaths.GovernanceSettings.LINK_SECRET);
					pContext.doCreateOccurrence(value, governance);
					counts[2]++;
				}
				// lot 23: one catalog-wide row per process, naming the publication the process runs today
				counts[4] += ProcessWorkflows.seed(pContext, pDataset, pSession);
				// data quality (2026-11-25): the seven dimensions of data quality, missing ones only
				final int closed = DQSeed.closeDecidedAccessAlerts(pContext, pDataset);
				final int automations = DQSeed.automationRules(pContext, pDataset);
				if (automations > 0)
				{
					pLog.info("[data-catalog] seeded " + automations + " example automation rule(s)");
				}
				if (closed > 0)
				{
					pLog.info("[data-catalog] closed " + closed + " alert(s) about access requests decided since");
				}
				if (DQSeed.trustSettings(pContext, pDataset) > 0)
				{
					pLog.info("[data-catalog] created the data quality settings row DEFAULT, with tickets, alerts and the volume and freshness watch off");
				}
				final int dims = DQSeed.dimensions(pContext, pDataset);
				if (dims > 0)
				{
					pLog.info("[data-catalog] seeded " + dims + " data quality dimension(s)");
				}
			}
		});
		if (result.hasFailed())
		{
			pLog.error("[data-catalog] seed failed: " + result.getExceptionFullMessage(java.util.Locale.ENGLISH));
			return;
		}
		if (counts[0] + counts[1] + counts[2] + counts[3] + counts[4] + counts[5] + counts[6] + counts[7] > 0)
		{
			pLog.info("[data-catalog] seeded " + counts[0] + " tag(s), " + counts[1] + " domain(s)" + (counts[2] == 0 ? "" : ", the tagging settings")
				+ (counts[3] == 0 ? "" : ", name hints on " + counts[3] + " existing tag(s)")
				+ (counts[4] == 0 ? "" : ", " + counts[4] + " process workflow row(s)")
				+ (counts[5] + counts[6] == 0 ? "" : ", " + counts[5] + " glossary term(s), carried tags on " + counts[6] + " existing term(s)")
				+ (counts[7] == 0 ? "" : ", the term of " + counts[7] + " product field(s)"));
		}
	}

	/**
	 * The {@code GlossaryTerm} section of the packaged file: a missing term is created; an existing one
	 * (same code) that carries no tag yet gets the file's {@code tags}, nothing else, so a customer's
	 * definitions stay theirs. Returns the terms created; {@code pCounts[6]} counts the terms given tags.
	 */
	static int seedTerms(final ProcedureContext pContext, final Adaptation pDataset, final JsonNode pTerms, final int[] pCounts) throws OperationException
	{
		final AdaptationTable terms = pDataset.getTable(CatalogPaths.GLOSSARY_TERM);
		if (terms.getTableOccurrenceRootNode().getNode(CatalogPaths.GlossaryTerm.TAGS) == null)
		{
			return 0;
		}
		int created = 0;
		for (final JsonNode row : pTerms)
		{
			final String code = row.path("code").asText("");
			if (code.isEmpty())
			{
				continue;
			}
			final Adaptation existing = terms.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(code));
			if (existing == null)
			{
				final ValueContextForUpdate value = pContext.getContextForNewOccurrence(terms);
				final Iterator<Map.Entry<String, JsonNode>> fields = row.fields();
				while (fields.hasNext())
				{
					final Map.Entry<String, JsonNode> field = fields.next();
					CatalogInstaller.set(value, field.getKey(), field.getValue());
				}
				pContext.doCreateOccurrence(value, terms);
				created++;
			}
			else if (row.has("tags") && GlossaryMatching.strings(existing.get(CatalogPaths.GlossaryTerm.TAGS)).isEmpty())
			{
				final ValueContextForUpdate value = pContext.getContext(existing.getAdaptationName());
				CatalogInstaller.set(value, "tags", row.get("tags"));
				pContext.doModifyContent(existing, value);
				pCounts[6]++;
			}
		}
		return created;
	}

	/** Product fields published before 2026-09-30 take their source column's term (fields that have one are left alone). */
	static int backfillProductFieldTerms(final ProcedureContext pContext, final Adaptation pDataset) throws OperationException
	{
		if (pDataset.getSchemaNode().getNode(CatalogPaths.PRODUCT_FIELD) == null
			|| pDataset.getTable(CatalogPaths.PRODUCT_FIELD).getTableOccurrenceRootNode().getNode(CatalogPaths.ProductField.GLOSSARY_TERM) == null)
		{
			return 0;
		}
		int filled = 0;
		final Request request = pDataset.getTable(CatalogPaths.PRODUCT_FIELD).createRequest();
		request.setXPathFilter("osd:is-null(./glossaryTerm) and osd:is-not-null(./sourceColumn)");
		for (final Adaptation field : Tagging.rows(request))
		{
			final Adaptation column = pDataset.getTable(CatalogPaths.COLUMN).lookupAdaptationByPrimaryKey(
				PrimaryKey.parseString(field.getString(CatalogPaths.ProductField.SOURCE_COLUMN)));
			final String term = column == null ? null : column.getString(CatalogPaths.Column.GLOSSARY_TERM);
			if (term == null)
			{
				continue;
			}
			final ValueContextForUpdate value = pContext.getContext(field.getAdaptationName());
			value.setValue(term, CatalogPaths.ProductField.GLOSSARY_TERM);
			pContext.doModifyContent(field, value);
			filled++;
		}
		return filled;
	}

	/** The {@code Tag} section of the packaged configuration file; empty, with an error in the log, when the file cannot be read. */
	static JsonNode packagedTags(final LoggingCategory pLog)
	{
		return CatalogInstaller.packagedSection("Tag", pLog);
	}

	/** One section of the packaged configuration file; empty, with an error in the log, when the file cannot be read. */
	static JsonNode packagedSection(final String pSection, final LoggingCategory pLog)
	{
		final ObjectMapper mapper = new ObjectMapper();
		try (InputStream in = CatalogInstaller.class.getResourceAsStream(CatalogInstaller.CONFIG_RESOURCE))
		{
			if (in == null)
			{
				pLog.error("[data-catalog] " + CatalogInstaller.CONFIG_RESOURCE + " is missing from the module's classes: no tag seeded");
				return mapper.createArrayNode();
			}
			final JsonNode tags = mapper.readTree(in).path(pSection);
			return tags.isArray() ? tags : mapper.createArrayNode();
		}
		catch (final IOException ex)
		{
			pLog.error("[data-catalog] " + CatalogInstaller.CONFIG_RESOURCE + " could not be read: no tag seeded (" + ex + ")");
			return mapper.createArrayNode();
		}
	}

	/** Sets one field of a configuration row from its JSON value; a field the deployed model does not have is skipped. */
	static void set(final ValueContextForUpdate pValue, final String pField, final JsonNode pJson)
	{
		final Path path = Path.parse("./" + pField);
		if (pValue.getNode(path) == null)
		{
			return;
		}
		if (pJson == null || pJson.isNull())
		{
			pValue.setValue(null, path);
		}
		else if (pJson.isArray())
		{
			final List<Object> list = new ArrayList<Object>();
			for (final JsonNode item : pJson)
			{
				list.add(item.asText());
			}
			pValue.setValue(list.isEmpty() ? null : list, path);
		}
		else
		{
			pValue.setValueFromXsString(pJson.asText(), path);
		}
	}

	/** True while no tag carries a name hint: the Tag table has not been through the move of the vocabulary yet. */
	@SuppressWarnings("unchecked")
	static boolean noTagHasHints(final AdaptationTable pTags)
	{
		final RequestResult rows = pTags.createRequest().execute();
		try
		{
			for (Adaptation tag; (tag = rows.nextAdaptation()) != null;)
			{
				final Object hints = tag.get(CatalogPaths.Tag.NAME_HINTS);
				if (hints instanceof List && !((List<Object>) hints).isEmpty())
				{
					return false;
				}
			}
			return true;
		}
		finally
		{
			rows.close();
		}
	}

	/**
	 * Demonstration source {@code DEMO_H2}: the {@code catalogdemo} H2 database served by the same
	 * H2 server as the EBX repository (data-catalog-module/demo/load_demo.sh creates it). Needs the
	 * Connectors dataset: an {@code h2} connector {@code CatalogDemoH2} is created there when
	 * missing, then the source, whose trigger creates the scan and profile flows. Skipped silently
	 * when ebx-connectors is not installed. <b>Sample data is opt-in</b>: nothing is seeded unless
	 * {@code -Debx.catalog.seedDemo=true} — the same source can be created without a restart by
	 * data-catalog-module/demo/seed_source.py (or the whole demo by demo/install_demo.sh).
	 */
	private static void seedDemoSource(final Repository pRepository, final Session pSession, final Adaptation pDataset, final LoggingCategory pLog)
	{
		if (!"true".equalsIgnoreCase(System.getProperty("ebx.catalog.seedDemo", "false")))
		{
			return;
		}
		final AdaptationTable sources = pDataset.getTable(CatalogPaths.SOURCE);
		final Adaptation existing = sources.lookupAdaptationByPrimaryKey(PrimaryKey.parseString("DEMO_H2"));
		if (existing != null)
		{
			// additive migration: the access statements arrived with lot 5
			if (existing.getString(CatalogPaths.Source.GRANT_SQL) == null && pDataset.getSchemaNode().getNode(CatalogPaths.SOURCE).getNode(CatalogPaths.Source.GRANT_SQL) != null)
			{
				final ProcedureResult result = ProgrammaticService.createForSession(pSession, pDataset.getHome()).execute(new Procedure()
				{
					@Override
					public void execute(final ProcedureContext pContext) throws Exception
					{
						pContext.setAllPrivileges(true);
						final ValueContextForUpdate row = pContext.getContext(existing.getAdaptationName());
						row.setValue("GRANT SELECT ON ${asset} TO ${user}", CatalogPaths.Source.GRANT_SQL);
						row.setValue("REVOKE SELECT ON ${asset} FROM ${user}", CatalogPaths.Source.REVOKE_SQL);
						if (existing.getString(CatalogPaths.Source.LINEAGE_NAMESPACE) == null)
						{
							row.setValue("h2://localhost:9092/catalogdemo", CatalogPaths.Source.LINEAGE_NAMESPACE);
						}
						pContext.doModifyContent(existing, row);
					}
				});
				if (result.hasFailed())
				{
					pLog.warn("[data-catalog] demo source DEMO_H2: access statements not set: " + result.getExceptionFullMessage(java.util.Locale.ENGLISH));
				}
			}
			return;
		}
		final Adaptation connectors = CatalogFlows.connectorsDataset(pRepository);
		if (connectors == null)
		{
			pLog.info("[data-catalog] demo source not seeded: the Connectors dataset is not available yet");
			return;
		}
		final AdaptationTable connectorTable = connectors.getTable(CatalogFlows.CONNECTOR);
		if (connectorTable.lookupAdaptationByPrimaryKey(PrimaryKey.parseString("CatalogDemoH2")) == null)
		{
			final ProcedureResult result = ProgrammaticService.createForSession(pSession, connectors.getHome()).execute(new Procedure()
			{
				@Override
				public void execute(final ProcedureContext pContext) throws Exception
				{
					pContext.setAllPrivileges(true);
					final ValueContextForUpdate row = pContext.getContextForNewOccurrence(connectorTable);
					// audit D-18: the fields of a Connectors row are named in ConnectorsContract
					for (final String[] value : ConnectorsContract.DEMO_H2_CONNECTOR)
					{
						if (row.getNode(com.orchestranetworks.schema.Path.parse(value[0])) != null)
						{
							row.setValueFromXsString(value[1], com.orchestranetworks.schema.Path.parse(value[0]));
						}
					}
					pContext.doCreateOccurrence(row, connectorTable);
				}
			});
			if (result.hasFailed())
			{
				pLog.warn("[data-catalog] demo connector CatalogDemoH2 not created: " + result.getExceptionFullMessage(java.util.Locale.ENGLISH));
				return;
			}
			pLog.info("[data-catalog] demo connector CatalogDemoH2 created in the Connectors dataset");
		}
		final ProcedureResult result = ProgrammaticService.createForSession(pSession, pDataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				pContext.setAllPrivileges(true);
				final ValueContextForUpdate row = pContext.getContextForNewOccurrence(sources);
				row.setValue("DEMO_H2", CatalogPaths.Source.ID);
				row.setValue("Demo warehouse (H2)", CatalogPaths.Source.LABEL);
				row.setValue("H2", CatalogPaths.Source.PLATFORM);
				row.setValue("DEV", CatalogPaths.Source.ENVIRONMENT);
				row.setValue("CatalogDemoH2", CatalogPaths.Source.CONNECTOR);
				row.setValue("SALES,FINANCE,HR,PRODUCT,MARKETING,REFERENCE", CatalogPaths.Source.SCHEMA_FILTER);
				row.setValue("h2://localhost:9092/catalogdemo", CatalogPaths.Source.LINEAGE_NAMESPACE);
				row.setValue("GRANT SELECT ON ${asset} TO ${user}", CatalogPaths.Source.GRANT_SQL);
				row.setValue("REVOKE SELECT ON ${asset} FROM ${user}", CatalogPaths.Source.REVOKE_SQL);
				row.setValue("NEVER", CatalogPaths.Source.LAST_SCAN_STATUS);
				row.setValue(Boolean.TRUE, CatalogPaths.Source.ACTIVE);
				pContext.doCreateOccurrence(row, sources); // SourceTrigger creates the flows
			}
		});
		if (result.hasFailed())
		{
			pLog.warn("[data-catalog] demo source DEMO_H2 not created: " + result.getExceptionFullMessage(java.util.Locale.ENGLISH));
			return;
		}
		pLog.info("[data-catalog] demo source DEMO_H2 created");
	}
}
