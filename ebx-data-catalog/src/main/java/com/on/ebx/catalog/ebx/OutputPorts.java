package com.on.ebx.catalog.ebx;

import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.PrimaryKey;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.onwbp.base.text.UserMessage;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.LoggingCategory;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.ValueContextForUpdate;
import com.orchestranetworks.workflow.ProcessInstanceKey;
import com.orchestranetworks.workflow.ProcessLauncher;
import com.orchestranetworks.workflow.PublishedProcessKey;
import com.orchestranetworks.workflow.WorkflowEngine;

/**
 * Lot 25: output ports — publishing a data product as a whole, against a versioned contract, on one
 * channel (v1: Snowflake tables, or a {@code NATIVE} EBX read). See the spec and GUIDE §3.17.
 * <ul>
 * <li>{@link #ensureNativePorts} seeds one {@code NATIVE} port per data product that has at least one
 * member asset of an EBX source (self-healing, called from {@link CatalogInstaller#install} like the
 * Connectors flows).</li>
 * <li>{@link #freshness} is the pure function behind {@code OutputPortFreshnessFunction}.</li>
 * <li>{@link #launchPublication} launches the {@code PORT_PUBLISH} process (default publication
 * {@code CatalogPortPublish}) through {@link ProcessWorkflows}, the same pattern as
 * {@link TagReviews#launchSample}.</li>
 * </ul>
 */
public final class OutputPorts
{
	private OutputPorts()
	{
	}

	public static final String WORKFLOW_PROPERTY = "ebx.catalog.portPublishWorkflow";
	public static final String DEFAULT_WORKFLOW = "CatalogPortPublish";

	/** Rows per table a publication sends when the port sets no cap of its own (audit D-19). */
	public static final String MAX_RECORDS_PROPERTY = "ebx.catalog.portMaxRecords";
	public static final int DEFAULT_MAX_RECORDS = 10000;
	/** The most the publisher of ebx-connectors accepts per table (it clamps any larger request to this). */
	public static final int HARD_MAX_RECORDS = 200000;

	/**
	 * The cap of rows per table for a publication: the port's own setting, else {@code -Debx.catalog.portMaxRecords},
	 * else 10,000; never more than what the publisher takes. A value that is not a positive number is ignored. Pure.
	 */
	public static int maxRecords(final Integer pPortSetting, final String pProperty)
	{
		if (pPortSetting != null && pPortSetting.intValue() > 0)
		{
			return Math.min(pPortSetting.intValue(), OutputPorts.HARD_MAX_RECORDS);
		}
		try
		{
			final int fromProperty = pProperty == null || pProperty.trim().isEmpty() ? 0 : Integer.parseInt(pProperty.trim());
			if (fromProperty > 0)
			{
				return Math.min(fromProperty, OutputPorts.HARD_MAX_RECORDS);
			}
		}
		catch (final NumberFormatException ex)
		{
			// not a number: the default
		}
		return OutputPorts.DEFAULT_MAX_RECORDS;
	}

	/** Why a cap set on a port cannot be kept, null when it can (empty means "the module default"). Pure. */
	public static String maxRecordsProblem(final Integer pPortSetting)
	{
		if (pPortSetting == null || pPortSetting.intValue() >= 1 && pPortSetting.intValue() <= OutputPorts.HARD_MAX_RECORDS)
		{
			return null;
		}
		return "Rows per table (cap) is between 1 and " + OutputPorts.HARD_MAX_RECORDS + ", or empty for the module default (" + OutputPorts.DEFAULT_MAX_RECORDS + ").";
	}

	// ------------------------------------------------------------------ freshness

	/**
	 * {@code NOT_APPLICABLE} for a {@code NATIVE} port (EBX itself, always current); {@code NEVER_RUN}
	 * without a {@code lastPublishedAt}; {@code LATE} when {@code maxLagMinutes} is set and exceeded;
	 * else {@code ON_TIME}. Pure function (the seam {@link OutputPortsTest} exercises without a live
	 * repository); {@link #freshness(Adaptation, Date)} reads the three inputs off the record.
	 */
	public static String freshness(final String pKind, final Date pLastPublishedAt, final Integer pMaxLagMinutes, final Date pNow)
	{
		if ("NATIVE".equals(pKind))
		{
			return "NOT_APPLICABLE";
		}
		if (pLastPublishedAt == null)
		{
			return "NEVER_RUN";
		}
		if (pMaxLagMinutes != null && pMaxLagMinutes.intValue() > 0)
		{
			final long lagMs = pMaxLagMinutes.longValue() * 60000L;
			final Date now = pNow == null ? new Date() : pNow;
			if (now.getTime() - pLastPublishedAt.getTime() > lagMs)
			{
				return "LATE";
			}
		}
		return "ON_TIME";
	}

	public static String freshness(final Adaptation pPort, final Date pNow)
	{
		if (pPort == null)
		{
			return "NOT_APPLICABLE";
		}
		final Object lag = pPort.get(CatalogPaths.OutputPort.MAX_LAG_MINUTES);
		return OutputPorts.freshness(pPort.getString(CatalogPaths.OutputPort.KIND), (Date) pPort.get(CatalogPaths.OutputPort.LAST_PUBLISHED_AT),
			lag instanceof Number ? Integer.valueOf(((Number) lag).intValue()) : null, pNow);
	}

	/** True when the port is {@code ACTIVE}, not {@code NATIVE}, and its freshness is {@code LATE} or {@code NEVER_RUN}. */
	static boolean lateOrNeverRun(final Adaptation pPort, final Date pNow)
	{
		if (!"ACTIVE".equals(pPort.getString(CatalogPaths.OutputPort.STATUS)))
		{
			return false;
		}
		final String freshness = OutputPorts.freshness(pPort, pNow);
		return "LATE".equals(freshness) || "NEVER_RUN".equals(freshness);
	}

	/** True when the product has at least one ACTIVE, non-NATIVE port that is LATE or NEVER_RUN (docks the trust score). */
	public static boolean hasLatePort(final Adaptation pProduct)
	{
		if (pProduct == null)
		{
			return false;
		}
		final Adaptation dataset = pProduct.getContainer();
		if (dataset.getSchemaNode().getNode(CatalogPaths.OUTPUT_PORT) == null)
		{
			return false;
		}
		final Date now = new Date();
		final Request request = dataset.getTable(CatalogPaths.OUTPUT_PORT).createRequest();
		request.setXPathFilter("./dataProduct=" + OutputPorts.q(pProduct.getOccurrencePrimaryKey().format()));
		for (final Adaptation port : OutputPorts.rows(request))
		{
			if (OutputPorts.lateOrNeverRun(port, now))
			{
				return true;
			}
		}
		return false;
	}

	/** Same, batched for several products at once (one XPath request instead of one per product). */
	public static Map<String, Boolean> lateByProduct(final Adaptation pDataset, final Collection<String> pProductIds)
	{
		final Map<String, Boolean> out = new HashMap<String, Boolean>();
		if (pDataset == null || pProductIds.isEmpty() || pDataset.getSchemaNode().getNode(CatalogPaths.OUTPUT_PORT) == null)
		{
			return out;
		}
		final Set<String> ids = new LinkedHashSet<String>(pProductIds);
		final Date now = new Date();
		final List<String> list = new java.util.ArrayList<String>(ids);
		for (int i = 0; i < list.size(); i += 40)
		{
			final StringBuilder filter = new StringBuilder();
			for (final String id : list.subList(i, Math.min(list.size(), i + 40)))
			{
				if (filter.length() > 0) filter.append(" or ");
				filter.append("./dataProduct=").append(OutputPorts.q(id));
			}
			final Request request = pDataset.getTable(CatalogPaths.OUTPUT_PORT).createRequest();
			request.setXPathFilter(filter.toString());
			for (final Adaptation port : OutputPorts.rows(request))
			{
				final String productId = port.getString(CatalogPaths.OutputPort.DATA_PRODUCT);
				if (productId == null)
				{
					continue;
				}
				final boolean late = OutputPorts.lateOrNeverRun(port, now);
				if (late || !out.containsKey(productId))
				{
					out.put(productId, Boolean.valueOf(late || Boolean.TRUE.equals(out.get(productId))));
				}
			}
		}
		return out;
	}

	// ------------------------------------------------------------------ publishing

	/**
	 * Why a port cannot be published (null: it can). A NATIVE port is EBX itself: nothing to publish.
	 * Pure function; {@link #problem(Adaptation)} reads the three inputs off the record.
	 */
	public static String problem(final String pKind, final String pConnectorsMappings, final String pTargetSchema)
	{
		if ("NATIVE".equals(pKind))
		{
			return "A NATIVE port is EBX itself: there is nothing to publish.";
		}
		if (pConnectorsMappings == null || pConnectorsMappings.trim().isEmpty())
		{
			return "This port has no Connectors mapping configured (connectorsMappings).";
		}
		if (pTargetSchema == null || pTargetSchema.trim().isEmpty())
		{
			return "This port has no target schema configured (targetSchema).";
		}
		return null;
	}

	public static String problem(final Adaptation pPort)
	{
		if (pPort == null)
		{
			return "Output port not found.";
		}
		final String problem = OutputPorts.problem(pPort.getString(CatalogPaths.OutputPort.KIND), pPort.getString(CatalogPaths.OutputPort.CONNECTORS_MAPPINGS),
			pPort.getString(CatalogPaths.OutputPort.TARGET_SCHEMA));
		// the port's mappings must publish exactly the product's member tables (PortCoverage)
		return problem != null ? problem : PortCoverage.of(pPort).problem();
	}

	/**
	 * Launches {@code PORT_PUBLISH} ({@link ProcessWorkflows}, default publication {@code CatalogPortPublish})
	 * with the port's own mappings, schema, product code and contract version. Returns the launched
	 * instance key (formatted); throws when the port cannot be published or the launch fails.
	 */
	public static String launchPublication(final Repository pRepository, final Session pSession, final Adaptation pPort, final boolean pDryRun) throws OperationException
	{
		final String problem = OutputPorts.problem(pPort);
		if (problem != null)
		{
			throw OperationException.createError(problem);
		}
		final Adaptation product = OutputPorts.product(pPort);
		final WorkflowEngine engine = WorkflowEngine.getFromRepository(pRepository, pSession);
		final ProcessWorkflows.Choice workflow = ProcessWorkflows.forPort(ProcessWorkflows.PORT_PUBLISH, pPort);
		final ProcessLauncher launcher;
		try
		{
			launcher = engine.getProcessLauncher(PublishedProcessKey.forName(workflow.publication));
		}
		catch (final RuntimeException ex)
		{
			throw OperationException.createError("Workflow publication '" + workflow.publication + "' (" + workflow.origin + ") is not available: "
				+ (ex.getMessage() == null ? ex.toString() : ex.getMessage()));
		}
		ProcessWorkflows.input(launcher, "portId", pPort.getOccurrencePrimaryKey().format());
		ProcessWorkflows.input(launcher, "mappings", pPort.getString(CatalogPaths.OutputPort.CONNECTORS_MAPPINGS));
		ProcessWorkflows.input(launcher, "schema", pPort.getString(CatalogPaths.OutputPort.TARGET_SCHEMA));
		ProcessWorkflows.input(launcher, "product", product == null ? null : product.getString(CatalogPaths.DataProduct.CODE));
		ProcessWorkflows.input(launcher, "contractVersion", pPort.getString(CatalogPaths.OutputPort.CONTRACT_VERSION));
		ProcessWorkflows.input(launcher, "dryRun", String.valueOf(pDryRun));
		ProcessWorkflows.input(launcher, "recreate", "false");
		final Object portCap = pPort.getSchemaNode().getNode(CatalogPaths.OutputPort.MAX_RECORDS) == null ? null : pPort.get(CatalogPaths.OutputPort.MAX_RECORDS);
		ProcessWorkflows.input(launcher, "maxRecords", String.valueOf(OutputPorts.maxRecords(portCap instanceof Number ? Integer.valueOf(((Number) portCap).intValue()) : null,
			System.getProperty(OutputPorts.MAX_RECORDS_PROPERTY))));
		// what the target shows about the product (table comment, tags); a workflow variable holds 180 characters at most (CLAUDE.md §7)
		ProcessWorkflows.input(launcher, "title", OutputPorts.limited(product, CatalogPaths.DataProduct.NAME));
		ProcessWorkflows.input(launcher, "description", OutputPorts.limited(product, CatalogPaths.DataProduct.DESCRIPTION));
		ProcessWorkflows.input(launcher, "owner", OutputPorts.limited(product, CatalogPaths.DataProduct.OWNER));
		ProcessWorkflows.input(launcher, "domain", OutputPorts.limited(product, CatalogPaths.DataProduct.DOMAIN));
		launcher.setLabel(UserMessage.createInfo((pDryRun ? "Simulate publish: " : "Publish: ") + pPort.getString(CatalogPaths.OutputPort.CODE)));
		// audit D-20: who launched it, written before the launch so that no publication leaves without its author
		OutputPorts.stampLaunch(pSession, pPort);
		final ProcessInstanceKey key = launcher.launchProcess();
		return key.format();
	}

	/** Writes {@code lastLaunchedBy/At} on the port (all privileges, the trigger lets this write through); skipped while the loaded model has not the fields yet. */
	static void stampLaunch(final Session pSession, final Adaptation pPort) throws OperationException
	{
		if (pPort.getSchemaNode().getNode(CatalogPaths.OutputPort.LAST_LAUNCHED_BY) == null)
		{
			return;
		}
		final String actor = OutputPortAudit.actor(pSession.isSystemUser(), pSession.getUserReference() == null ? null : pSession.getUserReference().getUserId());
		final ProcedureResult result;
		OutputPortAudit.stamping(true);
		try
		{
			result = ProgrammaticService.createForSession(pSession, pPort.getHome()).execute(new Procedure()
			{
				@Override
				public void execute(final ProcedureContext pContext) throws Exception
				{
					pContext.setAllPrivileges(true);
					final ValueContextForUpdate row = pContext.getContext(pPort.getAdaptationName());
					row.setValue(actor, CatalogPaths.OutputPort.LAST_LAUNCHED_BY);
					row.setValue(new Date(), CatalogPaths.OutputPort.LAST_LAUNCHED_AT);
					pContext.doModifyContent(pPort, row);
				}
			});
		}
		finally
		{
			OutputPortAudit.stamping(false);
		}
		if (result.hasFailed())
		{
			throw OperationException.createError("Output port " + pPort.getString(CatalogPaths.OutputPort.CODE) + ": the launch could not be recorded, nothing was launched: "
				+ result.getExceptionFullMessage(Locale.ENGLISH));
		}
	}

	/** A text field of the product, cut for a workflow variable; empty when the product or the value is missing. */
	static String limited(final Adaptation pProduct, final Path pPath)
	{
		return OutputPorts.limit(pProduct == null ? null : pProduct.getString(pPath));
	}

	/** Trimmed, whitespace collapsed, at most 180 characters (what a workflow variable holds, CLAUDE.md §7); empty for null. */
	static String limit(final String pValue)
	{
		if (pValue == null)
		{
			return "";
		}
		final String text = pValue.trim().replaceAll("\\s+", " ");
		return text.length() <= 180 ? text : text.substring(0, 177) + "...";
	}

	static Adaptation product(final Adaptation pPort)
	{
		final String id = pPort.getString(CatalogPaths.OutputPort.DATA_PRODUCT);
		return id == null ? null : pPort.getContainer().getTable(CatalogPaths.DATA_PRODUCT).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(id));
	}

	// ------------------------------------------------------------------ native port seed

	/**
	 * One {@code NATIVE} port (EBX itself, authoritative, ACTIVE, accessMode OPEN) for every data
	 * product that has at least one member asset whose source platform is {@code EBX}, when it does not
	 * already have one. Idempotent (checked by data product + kind); never created silently for a
	 * product without any EBX member. Called at every start, like the Connectors flows.
	 */
	public static int ensureNativePorts(final Repository pRepository, final Session pSession)
	{
		final Adaptation dataset = CatalogInstaller.dataset(pRepository);
		if (dataset == null || dataset.getSchemaNode().getNode(CatalogPaths.OUTPUT_PORT) == null)
		{
			return 0;
		}
		final int[] created = new int[1];
		final ProcedureResult result = ProgrammaticService.createForSession(pSession, dataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				pContext.setAllPrivileges(true);
				final AdaptationTable products = dataset.getTable(CatalogPaths.DATA_PRODUCT);
				final AdaptationTable assets = dataset.getTable(CatalogPaths.ASSET);
				final AdaptationTable sources = dataset.getTable(CatalogPaths.SOURCE);
				final AdaptationTable ports = dataset.getTable(CatalogPaths.OUTPUT_PORT);
				for (final Adaptation product : OutputPorts.rows(products.createRequest()))
				{
					final Object memberIds = product.get(CatalogPaths.DataProduct.ASSETS);
					if (!(memberIds instanceof List) || ((List<?>) memberIds).isEmpty())
					{
						continue;
					}
					if (!OutputPorts.hasEbxMember((List<?>) memberIds, assets, sources) || OutputPorts.nativePort(ports, product) != null)
					{
						continue;
					}
					OutputPorts.createNativePort(pContext, ports, product);
					created[0]++;
				}
			}
		});
		if (result.hasFailed())
		{
			LoggingCategory.getKernel().warn("[data-catalog] native output ports not seeded: " + result.getExceptionFullMessage(Locale.ENGLISH));
			return 0;
		}
		return created[0];
	}

	/** True when one of these asset ids belongs to a source whose platform is {@code EBX}. */
	static boolean hasEbxMember(final List<?> pAssetIds, final AdaptationTable pAssets, final AdaptationTable pSources)
	{
		for (final Object id : pAssetIds)
		{
			final Adaptation asset = OutputPorts.byId(pAssets, String.valueOf(id));
			final String sourceId = asset == null ? null : asset.getString(CatalogPaths.Asset.SOURCE);
			final Adaptation source = sourceId == null ? null : OutputPorts.byId(pSources, sourceId);
			if (source != null && "EBX".equals(source.getString(CatalogPaths.Source.PLATFORM)))
			{
				return true;
			}
		}
		return false;
	}

	/** The {@code NATIVE} port of a product: EBX itself, authoritative, ACTIVE, open. The caller checks that none exists yet. */
	static Adaptation createNativePort(final ProcedureContext pContext, final AdaptationTable pPorts, final Adaptation pProduct) throws OperationException
	{
		final ValueContextForUpdate row = pContext.getContextForNewOccurrence(pPorts);
		row.setValue(OutputPorts.nativeCode(pProduct.getString(CatalogPaths.DataProduct.CODE)), CatalogPaths.OutputPort.CODE);
		row.setValue(pProduct.getOccurrencePrimaryKey().format(), CatalogPaths.OutputPort.DATA_PRODUCT);
		row.setValue("NATIVE", CatalogPaths.OutputPort.KIND);
		row.setValue("1", CatalogPaths.OutputPort.CONTRACT_VERSION);
		row.setValue(Boolean.TRUE, CatalogPaths.OutputPort.AUTHORITATIVE);
		row.setValue("ACTIVE", CatalogPaths.OutputPort.STATUS);
		row.setValue("OPEN", CatalogPaths.OutputPort.ACCESS_MODE);
		return pContext.doCreateOccurrence(row, pPorts);
	}

	/** The code a data product's NATIVE port gets, e.g. {@code COMPANY_360.EBX}. Pure, for {@code OutputPortsTest}. */
	public static String nativeCode(final String pProductCode)
	{
		return pProductCode + ".EBX";
	}

	static Adaptation nativePort(final AdaptationTable pPorts, final Adaptation pProduct)
	{
		final Request request = pPorts.createRequest();
		request.setXPathFilter("./dataProduct=" + OutputPorts.q(pProduct.getOccurrencePrimaryKey().format()) + " and ./kind='NATIVE'");
		return OutputPorts.first(request);
	}

	static Adaptation byId(final AdaptationTable pTable, final String pId)
	{
		try
		{
			return pTable.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pId));
		}
		catch (final RuntimeException ex)
		{
			return null;
		}
	}

	// ------------------------------------------------------------------ helpers

	static String q(final String pValue)
	{
		return "'" + (pValue == null ? "" : pValue.replace("'", "''")) + "'";
	}

	static Adaptation first(final Request pRequest)
	{
		final RequestResult rows = pRequest.execute();
		try
		{
			return rows.nextAdaptation();
		}
		finally
		{
			rows.close();
		}
	}

	static List<Adaptation> rows(final Request pRequest)
	{
		final List<Adaptation> out = new java.util.ArrayList<Adaptation>();
		final RequestResult rows = pRequest.execute();
		try
		{
			for (Adaptation r = rows.nextAdaptation(); r != null; r = rows.nextAdaptation()) out.add(r);
		}
		finally
		{
			rows.close();
		}
		return out;
	}
}
