package com.on.ebx.catalog.ebx;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.trigger.AccessRequestTrigger;
import com.on.ebx.catalog.ebx.trigger.AlertTrigger;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.Request;
import com.onwbp.base.text.UserMessage;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.ValueContextForUpdate;
import com.orchestranetworks.workflow.ProcessLauncher;
import com.orchestranetworks.workflow.PublishedProcess;
import com.orchestranetworks.workflow.PublishedProcessKey;
import com.orchestranetworks.workflow.WorkflowEngine;

/**
 * Lot 23: which workflow publication runs each catalog process. Each process has one <b>shipped</b> row
 * (lot 24): catalog-wide, created and refreshed by the catalog at every start with the system property of
 * the process or the shipped model, read-only. Rows of the administrator — usually duplicates of a shipped
 * row — choose another publication for the whole catalog, a domain, a source, or a domain on one source.
 * Read at every launch: a change needs no restart.
 * <p>
 * Resolution for a subject (an asset, an access request, an alert): the active row of the process whose
 * scope matches with the most precision (domain and source, then domain, then source, then no scope; at
 * equal precision a row of the administrator before the shipped row, then the lowest id), else the system
 * property of the process, else the shipped publication. For revocations the scheduled task's own
 * {@code publication}, when changed from its default, comes before the shipped row.
 * <p>
 * The contract: the catalog passes fixed inputs, each one only when the publication declares it (EBX
 * refuses a launch carrying an undeclared input), and a workflow must declare at least one of the inputs
 * identifying its subject. What it must do before it ends is described in the GUIDE, §3.16, and on the
 * record form of every row.
 */
public final class ProcessWorkflows
{
	private ProcessWorkflows()
	{
	}

	public static final String ACCESS_REQUEST = "ACCESS_REQUEST";
	public static final String ACCESS_REVOKE = "ACCESS_REVOKE";
	public static final String TAG_REVIEW = "TAG_REVIEW";
	public static final String SAMPLE = "SAMPLE";
	public static final String ALERT_DISPATCH = "ALERT_DISPATCH";
	/** Lot 25: publishing an output port (a whole data product, on one channel). */
	public static final String PORT_PUBLISH = "PORT_PUBLISH";

	/** The notes the first seed (lot 23) wrote, before the shipped flag existed: such rows become the shipped rows. */
	static final String LEGACY_SEED_NOTES = "Created at startup with the publication";

	/** True while the startup seed writes the table: the trigger lets it write the shipped rows. */
	static final ThreadLocal<Boolean> SEEDING = new ThreadLocal<Boolean>();

	/** A catalog process: its shipped publication, the property overriding it, the inputs passed, and those identifying the subject. */
	public static final class Process
	{
		public final String code;
		public final String defaultPublication;
		public final String property;
		public final String subject;
		public final List<String> inputs;
		public final List<String> identifiers;

		Process(final String pCode, final String pDefault, final String pProperty, final String pSubject, final String[] pInputs, final String[] pIdentifiers)
		{
			this.code = pCode;
			this.defaultPublication = pDefault;
			this.property = pProperty;
			this.subject = pSubject;
			this.inputs = Collections.unmodifiableList(Arrays.asList(pInputs));
			this.identifiers = Collections.unmodifiableList(Arrays.asList(pIdentifiers));
		}
	}

	static final Map<String, Process> PROCESSES = new LinkedHashMap<String, Process>();

	static
	{
		ProcessWorkflows.add(new Process(ProcessWorkflows.ACCESS_REQUEST, AccessRequestTrigger.DEFAULT_WORKFLOW, AccessRequestTrigger.WORKFLOW_PROPERTY, "access request",
			new String[] { "requestId", "dataspace", "dataset", "xpath", "requester", "requestLabel" }, new String[] { "requestId", "xpath" }));
		ProcessWorkflows.add(new Process(ProcessWorkflows.ACCESS_REVOKE, "CatalogAccessRevoke", null, "access request",
			new String[] { "requestId", "dataspace", "dataset", "xpath" }, new String[] { "requestId", "xpath" }));
		ProcessWorkflows.add(new Process(ProcessWorkflows.TAG_REVIEW, TagReviews.DEFAULT_WORKFLOW, TagReviews.WORKFLOW_PROPERTY, "asset",
			new String[] { "dataspace", "dataset", "assetId", "xpath", "assetLabel", "reviewer" }, new String[] { "assetId", "xpath" }));
		ProcessWorkflows.add(new Process(ProcessWorkflows.SAMPLE, TagReviews.DEFAULT_SAMPLE_WORKFLOW, TagReviews.SAMPLE_WORKFLOW_PROPERTY, "table",
			new String[] { "dataspace", "dataset", "tablePath", "mappings", "inputs" }, new String[] { "inputs" }));
		ProcessWorkflows.add(new Process(ProcessWorkflows.ALERT_DISPATCH, AlertTrigger.DEFAULT_WORKFLOW, AlertTrigger.WORKFLOW_PROPERTY, "alert",
			new String[] { "mappings", "dataspace", "dataset", "xpath" }, new String[] { "xpath" }));
		ProcessWorkflows.add(new Process(ProcessWorkflows.PORT_PUBLISH, OutputPorts.DEFAULT_WORKFLOW, OutputPorts.WORKFLOW_PROPERTY, "output port",
			new String[] { "portId", "mappings", "schema", "product", "contractVersion", "dryRun", "recreate", "maxRecords", "title", "description", "owner", "domain" }, new String[] { "portId" }));
	}

	static void add(final Process pProcess)
	{
		ProcessWorkflows.PROCESSES.put(pProcess.code, pProcess);
	}

	/**
	 * Sets an input only when the publication declares it: EBX refuses to launch with an undeclared one
	 * ("This variable 'requester' name is not declared in the process definition of data context", seen
	 * 2026-09-15), and a replacement workflow may declare fewer inputs than the shipped one.
	 */
	public static void input(final ProcessLauncher pLauncher, final String pName, final String pValue)
	{
		if (pLauncher.isDefinedAsInputParameter(pName))
		{
			pLauncher.setInputParameter(pName, pValue);
		}
	}

	/**
	 * Second pass of 2026-10-14: why the writer of a transaction may NOT launch {@code pPublication}, or null when they may. A
	 * table trigger launches in the writer's transaction and on their behalf ({@code WorkflowEngine.getFromProcedureContext}),
	 * and {@code ProcessLauncher.launchProcess} checks no launch right unless the EBX property
	 * {@code ebx.manager.workflow.launcher.checkPermission.activated} is set (its Javadoc): the catalog asks
	 * {@link WorkflowEngine#isUserAuthorizedToLaunch} itself, so that writing a row never launches a workflow its writer could not
	 * launch from EBX's own launcher. The system user (module tasks, startup) is not asked.
	 */
	public static String launchRefusal(final ProcedureContext pContext, final String pPublication)
	{
		final Session session = pContext == null ? null : pContext.getSession();
		if (session == null || session.isSystemUser()) return null;
		final String user = session.getUserReference() == null ? "?" : session.getUserReference().getUserId();
		try
		{
			return WorkflowEngine.getFromProcedureContext(pContext).isUserAuthorizedToLaunch(PublishedProcessKey.forName(pPublication)) ? null
				: ProcessWorkflows.refusalText(user, pPublication);
		}
		catch (final RuntimeException unknown)
		{
			return ProcessWorkflows.refusalText(user, pPublication) + " (the launch right could not be read: " + unknown.getMessage() + ")";
		}
	}

	/** The sentence a refused launch leaves in the log or on the row. Pure. */
	static String refusalText(final String pUser, final String pPublication)
	{
		return "user " + pUser + " may not launch the workflow publication '" + pPublication
			+ "' (EBX: Workflow models > the model > Permissions > Launch workflows); nothing was launched";
	}

	/** {@link #launchRefusal}, logged once per (user, publication) when it refuses. */
	public static boolean mayLaunchFromTrigger(final ProcedureContext pContext, final String pPublication, final String pWhat)
	{
		final String refusal = ProcessWorkflows.launchRefusal(pContext, pPublication);
		if (refusal == null) return true;
		if (ProcessWorkflows.REFUSALS_LOGGED.add(refusal))
		{
			com.orchestranetworks.service.LoggingCategory.getKernel().warn("[data-catalog] " + pWhat + " not opened: " + refusal + ". Logged once per user and publication.");
		}
		return false;
	}

	private static final java.util.Set<String> REFUSALS_LOGGED = java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());

	/** The process of a code, or null. */
	public static Process process(final String pCode)
	{
		return pCode == null ? null : ProcessWorkflows.PROCESSES.get(pCode);
	}

	/** True while the startup seed writes the table. */
	public static boolean seeding()
	{
		return Boolean.TRUE.equals(ProcessWorkflows.SEEDING.get());
	}

	/** True for the shipped row of a process. */
	public static boolean shipped(final Adaptation pRow)
	{
		return pRow != null && Boolean.TRUE.equals(pRow.get(CatalogPaths.ProcessWorkflow.SHIPPED));
	}

	/** The publication the shipped row carries: the system property of the process, else the shipped model. */
	static String defaultPublication(final Process pProcess)
	{
		final String property = pProcess.property == null ? null : ProcessWorkflows.text(System.getProperty(pProcess.property));
		return property == null ? pProcess.defaultPublication : property;
	}

	// ------------------------------------------------------------------ resolution

	/** The publication chosen for one launch, and where the choice comes from (for the logs). */
	public static final class Choice
	{
		public final String publication;
		public final String origin;

		Choice(final String pPublication, final String pOrigin)
		{
			this.publication = pPublication;
			this.origin = pOrigin;
		}
	}

	/** For a subject known by its domain and source (either may be null); {@code pFallback} is the revocation task's publication, else null. */
	public static Choice resolve(final Adaptation pDataset, final String pProcess, final String pDomain, final String pSource, final String pFallback)
	{
		final Process process = ProcessWorkflows.process(pProcess);
		if (process == null)
		{
			throw new IllegalArgumentException("Unknown catalog process " + pProcess);
		}
		Adaptation best = null;
		int bestRank = -1;
		if (pDataset != null && pDataset.getSchemaNode().getNode(CatalogPaths.PROCESS_WORKFLOW) != null)
		{
			final Request request = pDataset.getTable(CatalogPaths.PROCESS_WORKFLOW).createRequest();
			request.setXPathFilter("./process='" + process.code + "'");
			for (final Adaptation row : Tagging.rows(request))
			{
				final String domain = ProcessWorkflows.text(row.get(CatalogPaths.ProcessWorkflow.DOMAIN));
				final String source = ProcessWorkflows.text(row.get(CatalogPaths.ProcessWorkflow.SOURCE));
				if (Boolean.FALSE.equals(row.get(CatalogPaths.ProcessWorkflow.ACTIVE)) || ProcessWorkflows.text(row.get(CatalogPaths.ProcessWorkflow.PUBLICATION)) == null
					|| domain != null && !domain.equals(pDomain) || source != null && !source.equals(pSource))
				{
					continue;
				}
				final int rank = (domain == null ? 0 : 2) + (source == null ? 0 : 1);
				if (ProcessWorkflows.better(row, rank, best, bestRank))
				{
					best = row;
					bestRank = rank;
				}
			}
		}
		final String fallback = ProcessWorkflows.text(pFallback);
		final boolean fallbackChanged = fallback != null && !fallback.equals(process.defaultPublication);
		if (best != null && (bestRank > 0 || !ProcessWorkflows.shipped(best) || !fallbackChanged))
		{
			return new Choice(ProcessWorkflows.text(best.get(CatalogPaths.ProcessWorkflow.PUBLICATION)), (ProcessWorkflows.shipped(best) ? "shipped row " : "process workflow row ")
				+ best.getOccurrencePrimaryKey().format() + ", "
				+ ProcessWorkflows.scope(ProcessWorkflows.text(best.get(CatalogPaths.ProcessWorkflow.DOMAIN)), ProcessWorkflows.text(best.get(CatalogPaths.ProcessWorkflow.SOURCE))));
		}
		if (fallbackChanged)
		{
			return new Choice(fallback, "publication property of the scheduled task");
		}
		final String property = process.property == null ? null : ProcessWorkflows.text(System.getProperty(process.property));
		if (property != null)
		{
			return new Choice(property, "system property " + process.property);
		}
		return new Choice(process.defaultPublication, "shipped default");
	}

	/** More precise first; at equal precision a row of the administrator before the shipped row; then the lowest id. */
	static boolean better(final Adaptation pRow, final int pRank, final Adaptation pBest, final int pBestRank)
	{
		if (pBest == null || pRank != pBestRank)
		{
			return pBest == null || pRank > pBestRank;
		}
		final boolean rowShipped = ProcessWorkflows.shipped(pRow);
		final boolean bestShipped = ProcessWorkflows.shipped(pBest);
		if (rowShipped != bestShipped)
		{
			return bestShipped;
		}
		return ProcessWorkflows.id(pRow) < ProcessWorkflows.id(pBest);
	}

	/** For an asset: its domain and its source. */
	public static Choice forAsset(final String pProcess, final Adaptation pAsset)
	{
		return ProcessWorkflows.resolve(pAsset.getContainer(), pProcess, ProcessWorkflows.text(pAsset.get(CatalogPaths.Asset.DOMAIN)),
			ProcessWorkflows.text(pAsset.get(CatalogPaths.Asset.SOURCE)), null);
	}

	/** For an access request: the domain of its asset, else of its data product; the source of its asset (the product's first member for a product). */
	public static Choice forRequest(final String pProcess, final Adaptation pRequest, final String pFallback)
	{
		final Adaptation asset = AccessRequests.asset(pRequest);
		String domain = asset == null ? null : ProcessWorkflows.text(asset.get(CatalogPaths.Asset.DOMAIN));
		final String productId = ProcessWorkflows.text(pRequest.get(CatalogPaths.AccessRequest.DATA_PRODUCT));
		if (domain == null && productId != null)
		{
			final Adaptation product = pRequest.getContainer().getTable(CatalogPaths.DATA_PRODUCT).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(productId));
			domain = product == null ? null : ProcessWorkflows.text(product.get(CatalogPaths.DataProduct.DOMAIN));
		}
		return ProcessWorkflows.resolve(pRequest.getContainer(), pProcess, domain, asset == null ? null : ProcessWorkflows.text(asset.get(CatalogPaths.Asset.SOURCE)), pFallback);
	}

	/** For an alert: the domain and source of its asset, or of its column's asset. */
	public static Choice forAlert(final String pProcess, final Adaptation pAlert)
	{
		final Adaptation dataset = pAlert.getContainer();
		String assetId = ProcessWorkflows.text(pAlert.get(CatalogPaths.Alert.ASSET));
		final String columnId = ProcessWorkflows.text(pAlert.get(CatalogPaths.Alert.COLUMN));
		if (assetId == null && columnId != null)
		{
			final Adaptation column = dataset.getTable(CatalogPaths.COLUMN).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(columnId));
			assetId = column == null ? null : ProcessWorkflows.text(column.get(CatalogPaths.Column.ASSET));
		}
		final Adaptation asset = assetId == null ? null : dataset.getTable(CatalogPaths.ASSET).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(assetId));
		return asset == null ? ProcessWorkflows.resolve(dataset, pProcess, null, null, null) : ProcessWorkflows.forAsset(pProcess, asset);
	}

	/** For an output port: the domain of its data product, the port's own target source. */
	public static Choice forPort(final String pProcess, final Adaptation pPort)
	{
		final String productId = ProcessWorkflows.text(pPort.getString(CatalogPaths.OutputPort.DATA_PRODUCT));
		String domain = null;
		if (productId != null)
		{
			final Adaptation product = pPort.getContainer().getTable(CatalogPaths.DATA_PRODUCT).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(productId));
			domain = product == null ? null : ProcessWorkflows.text(product.get(CatalogPaths.DataProduct.DOMAIN));
		}
		return ProcessWorkflows.resolve(pPort.getContainer(), pProcess, domain, ProcessWorkflows.text(pPort.get(CatalogPaths.OutputPort.TARGET_SOURCE)), null);
	}

	/** "the whole catalog", "domain X", "source Y", "domain X on source Y". */
	public static String scope(final String pDomain, final String pSource)
	{
		if (pDomain == null)
		{
			return pSource == null ? "the whole catalog" : "source " + pSource;
		}
		return "domain " + pDomain + (pSource == null ? "" : " on source " + pSource);
	}

	// ------------------------------------------------------------------ contract check

	/** What a publication offers a process: whether it exists, and which of the passed inputs it declares. */
	public static final class Check
	{
		public final String process;
		public final String publication;
		public boolean found;
		public boolean available = true;
		public boolean inputsKnown;
		public String label;
		public String error;
		public final List<String> declared = new ArrayList<String>();
		public final List<String> undeclared = new ArrayList<String>();

		Check(final String pProcess, final String pPublication)
		{
			this.process = pProcess;
			this.publication = pPublication;
		}

		/** Why an active row with this publication cannot work; null when it can. */
		public String problem()
		{
			final Process definition = ProcessWorkflows.process(this.process);
			if (definition == null)
			{
				return "Unknown process " + this.process + ".";
			}
			if (!this.found)
			{
				return "The workflow publication '" + this.publication + "' does not exist on this instance. Publish it first, or save this row inactive.";
			}
			if (this.inputsKnown && Collections.disjoint(this.declared, definition.identifiers))
			{
				return "The workflow publication '" + this.publication + "' declares none of the input variables " + ProcessWorkflows.join(definition.identifiers, " or ")
					+ ": it could not tell which " + definition.subject + " it handles. Declare one of them as an input variable of the model, publish it again, then save this row.";
			}
			return null;
		}

		/** The text stored in {@code contractCheck}. */
		public String report()
		{
			return "Checked on " + new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ENGLISH).format(new Date()) + ". " + this.findings();
		}

		/** The report without its date, to tell whether a stored report is still true. */
		String findings()
		{
			final StringBuilder out = new StringBuilder();
			if (this.found)
			{
				out.append("Publication '").append(this.publication).append('\'');
				if (this.label != null && !this.label.equals(this.publication))
				{
					out.append(" (").append(this.label).append(')');
				}
				out.append(this.available ? "." : ", currently not available.");
				if (this.inputsKnown)
				{
					out.append("\nDeclared inputs: ").append(this.declared.isEmpty() ? "none" : ProcessWorkflows.join(this.declared, ", ")).append('.');
					if (!this.undeclared.isEmpty())
					{
						out.append("\nPassed but not declared, so not received: ").append(ProcessWorkflows.join(this.undeclared, ", ")).append('.');
					}
				}
				else
				{
					out.append("\nInputs not checked").append(this.error == null ? "" : ": " + this.error).append('.');
				}
			}
			else if (this.error != null)
			{
				out.append(this.error).append(this.error.endsWith(".") ? "" : ".");
			}
			final String problem = this.problem();
			out.append('\n').append(problem == null ? "Can run " + this.process + "." : problem);
			return out.toString();
		}
	}

	/** Reads the publication without launching anything; the declared inputs need a session. */
	public static Check check(final Repository pRepository, final Session pSession, final String pProcess, final String pPublication)
	{
		final Check check = new Check(pProcess, ProcessWorkflows.text(pPublication));
		final Process process = ProcessWorkflows.process(pProcess);
		if (process == null || check.publication == null)
		{
			return check;
		}
		try
		{
			final WorkflowEngine engine = WorkflowEngine.getFromRepository(pRepository, pSession);
			final PublishedProcessKey key = PublishedProcessKey.forName(check.publication);
			final PublishedProcess published = engine.getPublishedProcess(key);
			if (published == null)
			{
				return check;
			}
			check.found = true;
			check.available = published.isAvailable();
			final UserMessage label = published.getLabel();
			check.label = label == null ? null : ProcessWorkflows.text(label.formatMessage(Locale.ENGLISH));
			if (pSession != null)
			{
				final ProcessLauncher launcher = engine.getProcessLauncher(key);
				for (final String input : process.inputs)
				{
					(launcher.isDefinedAsInputParameter(input) ? check.declared : check.undeclared).add(input);
				}
				check.inputsKnown = true;
			}
		}
		catch (final RuntimeException ex)
		{
			check.error = ex.getMessage() == null ? ex.toString() : ex.getMessage();
		}
		return check;
	}

	// ------------------------------------------------------------------ startup

	/**
	 * Startup ({@code ebx.catalog.seedConfig}): the shipped row of each process is created (when its
	 * publication is published) or refreshed — catalog-wide, active, publication = system property or shipped
	 * model, notes and contract check — and the contract check of every other row is recomputed, so a model
	 * republished since shows. The rows the first seed wrote (lot 23, no shipped flag) become the shipped rows.
	 * Returns the number of shipped rows created.
	 */
	public static int seed(final ProcedureContext pContext, final Adaptation pDataset, final Session pSession) throws OperationException
	{
		if (pDataset.getSchemaNode().getNode(CatalogPaths.PROCESS_WORKFLOW) == null)
		{
			return 0;
		}
		final AdaptationTable table = pDataset.getTable(CatalogPaths.PROCESS_WORKFLOW);
		final Repository repository = pDataset.getHome().getRepository();
		final boolean privileges = pContext.isAllPrivileges();
		int created = 0;
		ProcessWorkflows.SEEDING.set(Boolean.TRUE);
		pContext.setAllPrivileges(true); // the shipped rows are read-only for everybody else
		try
		{
			for (final Process process : ProcessWorkflows.PROCESSES.values())
			{
				final String publication = ProcessWorkflows.defaultPublication(process);
				final String origin = publication.equals(process.defaultPublication) ? "the shipped model" : "the system property " + process.property;
				final String notes = "Shipped with the catalog. Runs " + publication + " (" + origin + ") for every subject that no other active row covers."
					+ " Read-only and refreshed at each start: duplicate this row to run another workflow for a domain, a source or the whole catalog.";
				final Check shippedCheck = ProcessWorkflows.check(repository, pSession, process.code, publication);
				Adaptation shippedRow = null;
				final Request request = table.createRequest();
				request.setXPathFilter("./process='" + process.code + "'");
				for (final Adaptation row : Tagging.rows(request))
				{
					if (shippedRow == null && (ProcessWorkflows.shipped(row) || ProcessWorkflows.legacySeeded(row)))
					{
						shippedRow = row;
						continue;
					}
					final Check check = ProcessWorkflows.check(repository, pSession, process.code, ProcessWorkflows.text(row.get(CatalogPaths.ProcessWorkflow.PUBLICATION)));
					if (!ProcessWorkflows.sameFindings(row, check))
					{
						final ValueContextForUpdate value = pContext.getContext(row.getAdaptationName());
						value.setValue(check.report(), CatalogPaths.ProcessWorkflow.CONTRACT_CHECK);
						pContext.doModifyContent(row, value);
					}
				}
				if (shippedRow == null)
				{
					if (shippedCheck.problem() != null)
					{
						continue; // not published yet (the demo installer imports the workflows after the first start): the next start adds the row
					}
					final ValueContextForUpdate value = pContext.getContextForNewOccurrence(table);
					value.setValue(process.code, CatalogPaths.ProcessWorkflow.PROCESS);
					ProcessWorkflows.writeShipped(value, publication, notes, shippedCheck);
					pContext.doCreateOccurrence(value, table);
					created++;
				}
				else if (!ProcessWorkflows.shipped(shippedRow) || !publication.equals(ProcessWorkflows.text(shippedRow.get(CatalogPaths.ProcessWorkflow.PUBLICATION)))
					|| !notes.equals(shippedRow.getString(CatalogPaths.ProcessWorkflow.NOTES)) || !ProcessWorkflows.sameFindings(shippedRow, shippedCheck)
					|| Boolean.FALSE.equals(shippedRow.get(CatalogPaths.ProcessWorkflow.ACTIVE)) || shippedRow.get(CatalogPaths.ProcessWorkflow.DOMAIN) != null
					|| shippedRow.get(CatalogPaths.ProcessWorkflow.SOURCE) != null)
				{
					final ValueContextForUpdate value = pContext.getContext(shippedRow.getAdaptationName());
					ProcessWorkflows.writeShipped(value, publication, notes, shippedCheck);
					pContext.doModifyContent(shippedRow, value);
				}
			}
		}
		finally
		{
			pContext.setAllPrivileges(privileges);
			ProcessWorkflows.SEEDING.remove();
		}
		return created;
	}

	static void writeShipped(final ValueContextForUpdate pValue, final String pPublication, final String pNotes, final Check pCheck)
	{
		pValue.setValue(pPublication, CatalogPaths.ProcessWorkflow.PUBLICATION);
		pValue.setValue(null, CatalogPaths.ProcessWorkflow.DOMAIN);
		pValue.setValue(null, CatalogPaths.ProcessWorkflow.SOURCE);
		pValue.setValue(Boolean.TRUE, CatalogPaths.ProcessWorkflow.ACTIVE);
		pValue.setValue(Boolean.TRUE, CatalogPaths.ProcessWorkflow.SHIPPED);
		pValue.setValue(pCheck.report(), CatalogPaths.ProcessWorkflow.CONTRACT_CHECK);
		pValue.setValue(pNotes, CatalogPaths.ProcessWorkflow.NOTES);
	}

	/** A catalog-wide row written by the first seed, before the shipped flag existed. */
	static boolean legacySeeded(final Adaptation pRow)
	{
		final String notes = pRow.getString(CatalogPaths.ProcessWorkflow.NOTES);
		return pRow.get(CatalogPaths.ProcessWorkflow.SHIPPED) == null && notes != null && notes.startsWith(ProcessWorkflows.LEGACY_SEED_NOTES)
			&& pRow.get(CatalogPaths.ProcessWorkflow.DOMAIN) == null && pRow.get(CatalogPaths.ProcessWorkflow.SOURCE) == null;
	}

	/** True when the stored contract check says the same thing as a fresh one, whatever its date. */
	static boolean sameFindings(final Adaptation pRow, final Check pCheck)
	{
		final String stored = pRow.getString(CatalogPaths.ProcessWorkflow.CONTRACT_CHECK);
		final int dot = stored == null ? -1 : stored.indexOf(". ");
		return dot > 0 && stored.startsWith("Checked on ") && stored.substring(dot + 2).equals(pCheck.findings());
	}

	// ------------------------------------------------------------------ helpers

	static String text(final Object pValue)
	{
		return pValue == null || String.valueOf(pValue).trim().isEmpty() ? null : String.valueOf(pValue).trim();
	}

	static long id(final Adaptation pRow)
	{
		final Object id = pRow == null ? null : pRow.get(CatalogPaths.ProcessWorkflow.ID);
		return id instanceof Number ? ((Number) id).longValue() : Long.MAX_VALUE;
	}

	static String join(final List<String> pValues, final String pSeparator)
	{
		final StringBuilder out = new StringBuilder();
		for (final String value : pValues)
		{
			out.append(out.length() == 0 ? "" : pSeparator).append(value);
		}
		return out.toString();
	}
}
