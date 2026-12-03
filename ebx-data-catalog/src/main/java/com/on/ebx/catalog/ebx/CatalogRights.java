package com.on.ebx.catalog.ebx;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import com.on.ebx.catalog.ebx.mcp.CatalogMcpTools;
import com.onwbp.base.text.UserMessage;
import com.orchestranetworks.service.LoggingCategory;
import com.orchestranetworks.service.Profile;
import com.orchestranetworks.service.Role;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.ui.selection.EntitySelection;
import com.orchestranetworks.userservice.permission.ServicePermissionRule;
import com.orchestranetworks.userservice.permission.ServicePermissionRuleContext;
import com.orchestranetworks.userservice.permission.UserServicePermission;

/**
 * Audit D-09: who may use which entry point of the catalog: the one place every MCP tool, REST route, user service
 * and record-form pane asks. Nothing is granted by default: a caller who is neither an EBX administrator, nor the
 * system user, nor a member of a role that holds a right is refused everything the module offers.
 * <ul>
 * <li>{@link Right#CONSUME} - search and browse (marketplace, home, explorers, glossary, favorites), read the metadata
 * of what EBX lets the caller read, follow the lineage, read a data contract, request access;</li>
 * <li>{@link Right#STEWARD} - also govern: review tag and term suggestions, request a glossary edit, ask the language
 * model about one asset the caller reviews, inspect the policies a record inherits, decide on an approver's behalf;</li>
 * <li>{@link Right#OWN} - also build and run data products: the product wizard, the usage-notes draft of a product,
 * the publication of an output port;</li>
 * <li>{@link Right#ADMINISTER} - also run the catalog: OpenLineage ingestion, the review sweep, bulk governance, the
 * rules pass over the whole catalog, the choice of the language-model connector, the module status, the data
 * preview, the settings tables (tagging, governance, policies, custom attributes).</li>
 * </ul>
 * Each right includes the ones above it. A right opens an entry point; it never widens what EBX lets the caller read
 * or write: the reads run under the caller's session (records and fields EBX hides stay hidden), the record rules of
 * the module (the asset's reviewer, the product's owner, the governance profile) still apply, and a route that writes
 * with all privileges still checks the EBX permissions of the tables it writes ({@link CatalogAccess#writeRefusal}).
 * Since wave 7 the same rights also guard the rows of every table of the dataset, in the EBX screens and Data Services
 * ({@link CatalogTableRights}).
 * <p>
 * An administrator gives the rights in the table "Access rights" of the catalog dataset ({@link AccessRightTable}): a
 * row maps a role that already exists in the directory (or "Everyone") to a right. Without any row, four role names
 * work out of the box: {@value #DEFAULT_CONSUMER}, {@value #DEFAULT_STEWARD}, {@value #DEFAULT_OWNER} and
 * {@value #DEFAULT_ADMIN} ({@code -Debx.catalog.role.consumer|steward|owner|admin=<role name>} renames them). A session
 * receives the widest right any of its roles brings. The EBX administrator and the system user (workflow steps,
 * scheduled tasks, the module's own startup) hold every right.
 */
public final class CatalogRights
{
	/** What an entry point requires; declared from the narrowest to the widest. */
	public enum Right
	{
		CONSUME, STEWARD, OWN, ADMINISTER;

		/** True when holding this right is enough for an entry point that asks {@code pNeeded}. */
		public boolean covers(final Right pNeeded)
		{
			return pNeeded != null && this.ordinal() >= pNeeded.ordinal();
		}

		/** The right of this name as the table stores it, null for anything else. */
		public static Right named(final String pName)
		{
			for (final Right right : Right.values())
			{
				if (right.name().equals(pName))
				{
					return right;
				}
			}
			return null;
		}
	}

	/** Where the rights given by an administrator come from: role of the directory (or "Everyone") -> right. */
	public interface Grants
	{
		Map<Profile, Right> byProfile();
	}

	private static volatile Grants grants = new AccessRightTable();

	/** Replaces the source of the administrator's rights (the table of the catalog dataset by default); tests only. */
	static void use(final Grants pGrants)
	{
		CatalogRights.grants = pGrants;
	}

	public static final String DEFAULT_CONSUMER = "CatalogConsumer";
	public static final String DEFAULT_STEWARD = "CatalogSteward";
	public static final String DEFAULT_OWNER = "CatalogOwner";
	public static final String DEFAULT_ADMIN = "CatalogAdmin";
	public static final String PROPERTY_CONSUMER = "ebx.catalog.role.consumer";
	public static final String PROPERTY_STEWARD = "ebx.catalog.role.steward";
	public static final String PROPERTY_OWNER = "ebx.catalog.role.owner";
	public static final String PROPERTY_ADMIN = "ebx.catalog.role.admin";

	// ------------------------------------------------------------------ entry points and the right each asks

	/** The right each MCP tool asks. Every tool of the server is a read of metadata. */
	private static final Map<String, Right> TOOLS;
	/** The right each REST route asks ({@code METHOD /path} as JAX-RS declares it, under {@code /ebx-data-catalog/rest}). */
	private static final Map<String, Right> ROUTES;
	/** The routes that ask no catalog right, and why. */
	private static final Map<String, String> OPEN_ROUTES;
	/** The right each user service of the catalog asks (by service name). */
	private static final Map<String, Right> SERVICES;
	/** The right each part of the record forms asks, beyond the EBX permission to open the record. */
	private static final Map<String, Right> PANES;
	/** Audit D-24: the right each background job asks ({@link CatalogJobs.Kind}), the same as the entry points that start it. */
	private static final Map<CatalogJobs.Kind, Right> JOBS;
	static
	{
		final Map<String, Right> tools = new LinkedHashMap<String, Right>();
		tools.put(CatalogMcpTools.T_SEARCH, Right.CONSUME);
		tools.put(CatalogMcpTools.T_PRODUCT, Right.CONSUME);
		tools.put(CatalogMcpTools.T_ASSET, Right.CONSUME);
		tools.put(CatalogMcpTools.T_TERM, Right.CONSUME);
		tools.put(CatalogMcpTools.T_LINEAGE, Right.CONSUME);
		tools.put(CatalogMcpTools.T_FRESHNESS, Right.CONSUME);
		tools.put(CatalogMcpTools.T_CONTRACT, Right.CONSUME);
		TOOLS = Collections.unmodifiableMap(tools);

		final Map<String, Right> routes = new LinkedHashMap<String, Right>();
		routes.put("GET /v1/lineage/neighbors", Right.CONSUME);
		routes.put("GET /v1/lineage/links", Right.CONSUME);
		routes.put("GET /v1/lineage/attributes", Right.CONSUME);
		routes.put("GET /v1/ports/{id}/contract", Right.CONSUME);
		// the language model on one asset: also the asset's reviewer or the governance profile (TagReviews.canAskModel)
		routes.put("GET /v1/tagging/llm", Right.STEWARD);
		routes.put("POST /v1/tagging/llm", Right.STEWARD);
		// one asset: also read it; the whole catalog: ADMINISTER or the governance profile; with llm: also canAskModel
		routes.put("POST /v1/glossary/suggestions", Right.STEWARD);
		// deciding for an approver: also the governance profile (ApprovalResource.governanceRefusal)
		routes.put("POST /v1/approvals/requests/{id}/decision", Right.STEWARD);
		routes.put("GET /v1/approvals/requests/{id}/link", Right.STEWARD);
		// also the product's owner or the governance profile (TagReviews.canAskModelForProduct)
		routes.put("POST /v1/products/{code}/usage/draft", Right.OWN);
		// also the EBX permission to modify the port
		routes.put("POST /v1/ports/{id}/publish", Right.OWN);
		// these two write with all privileges: also the EBX permission to create in the tables they write
		routes.put("POST /v1/openlineage", Right.ADMINISTER);
		routes.put("POST /v1/tagging/reviews", Right.ADMINISTER);
		routes.put("GET /v1/status", Right.ADMINISTER);
		// audit D-24: a job's state and its cancel; only its owner (or a catalog administrator) sees it (CatalogJobs.find)
		routes.put("GET /v1/jobs/{id}", Right.CONSUME);
		routes.put("POST /v1/jobs/{id}/cancel", Right.CONSUME);
		// data quality: the failing records of a rule; also the EBX read permission on the rule and on each record listed
		routes.put("GET /v1/dq/rules/{id}/failing.csv", Right.CONSUME);
		// data preview of a table of this instance: also the EBX read permission on the asset, the table and each record; sensitive values masked
		routes.put("POST /v1/preview", Right.CONSUME);
		// what a preview would show (no value), and the model of a source for its diagram: metadata the reader already sees in the catalog
		routes.put("GET /v1/preview/plan", Right.CONSUME);
		routes.put("GET /v1/sources/{id}/model", Right.CONSUME);
		// classification of a source as Snowflake or Databricks policy SQL: a steward reviews it before an administrator runs it
		routes.put("GET /v1/policies/sources/{id}.sql", Right.STEWARD);
		// planned structures (2026-12-03): the DDL, dbt schema and ODCS contract of a planned change, written for the platform team; never run
		routes.put("GET /v1/structures/{id}.sql", Right.STEWARD);
		routes.put("GET /v1/structures/{id}.dbt.yml", Right.STEWARD);
		routes.put("GET /v1/structures/{id}.odcs.yaml", Right.STEWARD);
		// active metadata: a pipeline asks before it runs on an asset it may read; the check is logged by the module
		routes.put("GET /v1/gate", Right.CONSUME);
		// dq9 (2026-11-29): search with the query language, saved searches and the personal dashboard; each reads with the
		// caller's permissions, and a user only changes their own saved searches and widgets
		routes.put("GET /v1/search", Right.CONSUME);
		routes.put("GET /v1/searches", Right.CONSUME);
		routes.put("POST /v1/searches", Right.CONSUME);
		routes.put("DELETE /v1/searches/{id}", Right.CONSUME);
		routes.put("GET /v1/dashboard", Right.CONSUME);
		routes.put("POST /v1/dashboard/widgets", Right.CONSUME);
		routes.put("DELETE /v1/dashboard/widgets/{id}", Right.CONSUME);
		ROUTES = Collections.unmodifiableMap(routes);

		final Map<String, String> open = new LinkedHashMap<String, String>();
		open.put("GET /v1/openlineage", "health check of an OpenLineage emitter: the module's contract and the caller's login, no catalog content");
		open.put("GET /v1/approvals/{token}", "the approval page of a person without EBX access: the signed, single-use link is the authorization");
		open.put("POST /v1/approvals/{token}", "the answer of that page: the signed, single-use link is the authorization");
		open.put("POST /mcp", "MCP transport: each tool asks its own right and tools/list shows only the tools the caller may call");
		open.put("GET /mcp", "MCP transport probe answered 405, no content");
		open.put("DELETE /mcp", "MCP transport probe answered 405, no content");
		open.put("OPTIONS /mcp", "MCP transport probe, no content");
		OPEN_ROUTES = Collections.unmodifiableMap(open);

		final Map<String, Right> services = new LinkedHashMap<String, Right>();
		services.put("CatalogHome", Right.CONSUME);
		services.put("CatalogSearch", Right.CONSUME);
		services.put("CatalogDashboard", Right.CONSUME);
		services.put("DataMarketplace", Right.CONSUME);
		services.put("AssetExplorer", Right.CONSUME);
		services.put("SourceExplorer", Right.CONSUME);
		services.put("ProductExplorer", Right.CONSUME);
		services.put("BusinessGlossary", Right.CONSUME);
		services.put("MyFavorites", Right.CONSUME);
		services.put("About", Right.CONSUME);
		// also opened to the asset's reviewer and the governance profile, who receive its work item (TagReviewServiceDeclaration)
		services.put("TagReview", Right.STEWARD);
		services.put("GlossaryReview", Right.STEWARD);
		services.put("GlossaryEdit", Right.STEWARD);
		services.put("ProductWizard", Right.OWN);
		// 2026-12-01: adding a source is an administrator's task (user guide section 11)
		services.put("SourceWizard", Right.ADMINISTER);
		services.put("BulkGovernance", Right.ADMINISTER);
		// data quality: running rules and importing model rules is the steward's work
		services.put("DataQuality", Right.STEWARD);
		// suggested lineage and policies as SQL; usage analytics of the catalog
		services.put("CatalogTools", Right.STEWARD);
		services.put("CatalogUsage", Right.STEWARD);
		SERVICES = Collections.unmodifiableMap(services);

		final Map<String, Right> panes = new LinkedHashMap<String, Right>();
		panes.put(CatalogRights.PANE_LINEAGE_JOURNEY, Right.CONSUME);
		panes.put(CatalogRights.PANE_POLICIES, Right.STEWARD);
		panes.put(CatalogRights.PANE_USAGE_DRAFT, Right.OWN);
		panes.put(CatalogRights.PANE_PORT_ACTIONS, Right.OWN);
		// 2026-12-03: the tab is open to every reader of the catalog. A table of this repository is read with the reader's own EBX
		// permissions; a table read at its source stays an administrator's (PANE_DATA_PREVIEW_SOURCE, and ebx-connectors checks its own side)
		panes.put(CatalogRights.PANE_DATA_PREVIEW, Right.CONSUME);
		panes.put(CatalogRights.PANE_DATA_PREVIEW_SOURCE, Right.ADMINISTER);
		panes.put(CatalogRights.PANE_SOURCE_MODEL, Right.CONSUME);
		// 2026-12-03: the DDL and files of a planned change, as the REST routes that serve them (STEWARD)
		panes.put(CatalogRights.PANE_STRUCTURE_ARTIFACTS, Right.STEWARD);
		PANES = Collections.unmodifiableMap(panes);

		final Map<CatalogJobs.Kind, Right> jobs = new java.util.EnumMap<CatalogJobs.Kind, Right>(CatalogJobs.Kind.class);
		// the language model on one asset: also the asset's reviewer or the governance profile (TagReviews.canAskModel)
		jobs.put(CatalogJobs.Kind.TAGGING, Right.STEWARD);
		jobs.put(CatalogJobs.Kind.SEMANTIC, Right.STEWARD);
		jobs.put(CatalogJobs.Kind.GLOSSARY, Right.STEWARD);
		// also the product's owner or the governance profile (TagReviews.canAskModelForProduct)
		jobs.put(CatalogJobs.Kind.USAGE_DRAFT, Right.OWN);
		JOBS = Collections.unmodifiableMap(jobs);
	}

	public static final String PANE_LINEAGE_JOURNEY = "lineageJourney";
	public static final String PANE_POLICIES = "policies";
	public static final String PANE_USAGE_DRAFT = "usageDraft";
	public static final String PANE_PORT_ACTIONS = "portActions";
	public static final String PANE_DATA_PREVIEW = "dataPreview";
	/** Reading rows at the source of an asset, through its connection. */
	public static final String PANE_DATA_PREVIEW_SOURCE = "dataPreviewSource";
	public static final String PANE_SOURCE_MODEL = "sourceModel";
	public static final String PANE_STRUCTURE_ARTIFACTS = "structureArtifacts";

	private CatalogRights()
	{
	}

	/** The right a tool asks; a tool this class does not know asks {@link Right#ADMINISTER}, so that a tool added without a decision is closed. */
	public static Right tool(final String pTool)
	{
		final Right right = pTool == null ? null : CatalogRights.TOOLS.get(pTool);
		return right == null ? Right.ADMINISTER : right;
	}

	/**
	 * The right a REST route asks ({@code "POST /v1/openlineage"}); null for a route of {@link #openRoutes()}; an unknown route
	 * asks {@link Right#ADMINISTER}.
	 */
	public static Right route(final String pRoute)
	{
		if (pRoute != null && CatalogRights.OPEN_ROUTES.containsKey(pRoute))
		{
			return null;
		}
		final Right right = pRoute == null ? null : CatalogRights.ROUTES.get(pRoute);
		return right == null ? Right.ADMINISTER : right;
	}

	/** The right a user service asks; an unknown service asks {@link Right#ADMINISTER}. */
	public static Right service(final String pService)
	{
		final Right right = pService == null ? null : CatalogRights.SERVICES.get(pService);
		return right == null ? Right.ADMINISTER : right;
	}

	/** The right a part of a record form asks; an unknown part asks {@link Right#ADMINISTER}. */
	public static Right pane(final String pPane)
	{
		final Right right = pPane == null ? null : CatalogRights.PANES.get(pPane);
		return right == null ? Right.ADMINISTER : right;
	}

	/** The right a background job asks; a job this class does not know asks {@link Right#ADMINISTER}. */
	public static Right job(final CatalogJobs.Kind pKind)
	{
		final Right right = pKind == null ? null : CatalogRights.JOBS.get(pKind);
		return right == null ? Right.ADMINISTER : right;
	}

	public static Map<CatalogJobs.Kind, Right> jobs()
	{
		return CatalogRights.JOBS;
	}

	public static Map<String, Right> tools()
	{
		return CatalogRights.TOOLS;
	}

	public static Map<String, Right> routes()
	{
		return CatalogRights.ROUTES;
	}

	public static Map<String, String> openRoutes()
	{
		return CatalogRights.OPEN_ROUTES;
	}

	public static Map<String, Right> services()
	{
		return CatalogRights.SERVICES;
	}

	public static Map<String, Right> panes()
	{
		return CatalogRights.PANES;
	}

	// ------------------------------------------------------------------ what a session holds

	/** True when this session may use an entry point that asks {@code pNeeded}; no session, no right. */
	public static boolean has(final Session pSession, final Right pNeeded)
	{
		final Right granted = CatalogRights.granted(pSession);
		return granted != null && granted.covers(pNeeded);
	}

	/** The widest right of this session, null when it has none. */
	public static Right granted(final Session pSession)
	{
		if (pSession == null)
		{
			return null;
		}
		try
		{
			if (pSession.isSystemUser() || pSession.isUserInRole(Profile.ADMINISTRATOR) || CatalogRights.inRole(pSession, CatalogRights.adminRole()))
			{
				return Right.ADMINISTER;
			}
			Right widest = CatalogRights.inRole(pSession, CatalogRights.ownerRole()) ? Right.OWN
				: CatalogRights.inRole(pSession, CatalogRights.stewardRole()) ? Right.STEWARD
					: CatalogRights.inRole(pSession, CatalogRights.consumerRole()) ? Right.CONSUME : null;
			// the rows of the "Access rights" table: the widest right any role of the session brings
			final Grants source = CatalogRights.grants;
			final Map<Profile, Right> given = source == null ? null : source.byProfile();
			if (given != null)
			{
				for (final Map.Entry<Profile, Right> one : given.entrySet())
				{
					final Right right = one.getValue();
					if (right != null && (widest == null || !widest.covers(right)) && pSession.isUserInRole(one.getKey()))
					{
						widest = right;
					}
				}
			}
			return widest;
		}
		catch (final RuntimeException ex)
		{
			// a directory or a table that cannot answer grants nothing
			return null;
		}
	}

	private static boolean inRole(final Session pSession, final String pRole)
	{
		if (pRole == null || pRole.isEmpty())
		{
			return false;
		}
		try
		{
			return pSession.isUserInRole(Role.forSpecificRole(pRole));
		}
		catch (final RuntimeException ex)
		{
			// a role name the directory refuses is a role nobody holds
			return false;
		}
	}

	public static String consumerRole()
	{
		return CatalogRights.roleName(CatalogRights.PROPERTY_CONSUMER, CatalogRights.DEFAULT_CONSUMER);
	}

	public static String stewardRole()
	{
		return CatalogRights.roleName(CatalogRights.PROPERTY_STEWARD, CatalogRights.DEFAULT_STEWARD);
	}

	public static String ownerRole()
	{
		return CatalogRights.roleName(CatalogRights.PROPERTY_OWNER, CatalogRights.DEFAULT_OWNER);
	}

	public static String adminRole()
	{
		return CatalogRights.roleName(CatalogRights.PROPERTY_ADMIN, CatalogRights.DEFAULT_ADMIN);
	}

	private static String roleName(final String pProperty, final String pDefault)
	{
		final String name = System.getProperty(pProperty);
		return name == null || name.trim().isEmpty() ? pDefault : name.trim();
	}

	/** Who may file or re-assign an access request for someone else (the marketplace, AccessRequestTrigger): ADMINISTER. */
	public static boolean mayFileForOthers(final Session pSession)
	{
		return CatalogRights.has(pSession, Right.ADMINISTER);
	}

	/** The role that grants exactly this right (a wider role grants it too). */
	public static String roleFor(final Right pRight)
	{
		return pRight == Right.ADMINISTER ? CatalogRights.adminRole()
			: pRight == Right.OWN ? CatalogRights.ownerRole() : pRight == Right.STEWARD ? CatalogRights.stewardRole() : CatalogRights.consumerRole();
	}

	/** What a refused caller reads: the action, and the narrowest role that would have allowed it. */
	/** Audit D-23: the same refusal in the caller's locale (a screen shows it); {@code pWhat} is already in that locale. */
	public static String refusal(final String pWhat, final Right pNeeded, final java.util.Locale pLocale)
	{
		final Right needed = pNeeded == null ? Right.ADMINISTER : pNeeded;
		return com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, pLocale, "rights.refusal", pWhat, needed.name(), CatalogRights.roleFor(needed));
	}

	public static String refusal(final String pWhat, final Right pNeeded)
	{
		final Right needed = pNeeded == null ? Right.ADMINISTER : pNeeded;
		return "Access denied: " + pWhat + " requires the data catalog right " + needed + ". An EBX administrator gives it to one of your roles in the table"
			+ " 'Access rights' of the data catalog dataset (the role '" + CatalogRights.roleFor(needed) + "' has it by default).";
	}

	/** The login of a session for the log; never throws. */
	public static String userOf(final Session pSession)
	{
		try
		{
			return pSession == null || pSession.getUserReference() == null ? "(no session)" : pSession.getUserReference().getUserId();
		}
		catch (final RuntimeException ex)
		{
			return "(unknown)";
		}
	}

	/**
	 * At startup, one line on who may use the catalog: the rows of "Access rights" and which default roles exist in the
	 * directory; a warning when nobody but the EBX administrator can (no row, no default role). Never throws.
	 */
	public static void logStartup(final com.orchestranetworks.instance.Repository pRepository, final LoggingCategory pLog)
	{
		try
		{
			final Map<Profile, Right> rows = AccessRightTable.read(CatalogInstaller.dataset(pRepository));
			final com.orchestranetworks.service.directory.DirectoryHandler directory = com.orchestranetworks.service.directory.DirectoryHandler.getInstance(pRepository);
			final StringBuilder roles = new StringBuilder();
			for (final Right right : Right.values())
			{
				final String name = CatalogRights.roleFor(right);
				boolean defined;
				try
				{
					defined = directory.isSpecificRoleDefined(Role.forSpecificRole(name));
				}
				catch (final RuntimeException ex)
				{
					defined = false;
				}
				if (defined)
				{
					roles.append(roles.length() == 0 ? "" : ", ").append(name).append(" (").append(right).append(')');
				}
			}
			pLog.info("[data-catalog] rights (audit D-09): " + rows.size() + " row(s) in the table Access rights" + (rows.isEmpty() ? "" : " " + rows)
				+ "; default roles present in the directory: " + (roles.length() == 0 ? "none" : roles.toString()) + ".");
			if (rows.isEmpty() && roles.length() == 0)
			{
				pLog.warn("[data-catalog] nobody but the EBX administrator can use the catalog's screens, MCP tools and REST routes: give a right to an existing role in "
					+ "the table Access rights of " + com.on.ebx.catalog.core.CatalogPaths.DATASPACE + "/" + com.on.ebx.catalog.core.CatalogPaths.DATASET
					+ " (Everyone -> CONSUME restores the reading every user had in v1.1.0), or create the role " + CatalogRights.consumerRole() + ".");
			}
		}
		catch (final RuntimeException ex)
		{
			// a startup log line is never worth a failed startup
		}
		catch (final LinkageError ex)
		{
			// same
		}
	}

	/** One line in the kernel log for a refused call; never throws. */
	public static void logDenied(final Session pSession, final String pWhat, final Right pNeeded)
	{
		try
		{
			LoggingCategory.getKernel().warn("[data-catalog] access denied: user " + CatalogRights.userOf(pSession) + ", " + pWhat + " (needs " + pNeeded + ")");
		}
		catch (final RuntimeException ex)
		{
			// no log (offline tests, shutdown): the refusal itself is the answer
		}
		catch (final LinkageError ex)
		{
			// same
		}
	}

	/** Enabled when the session holds the right, otherwise disabled with the refusal as its reason. */
	public static UserServicePermission permission(final Session pSession, final Right pNeeded, final String pService)
	{
		if (CatalogRights.has(pSession, pNeeded))
		{
			return UserServicePermission.getEnabled();
		}
		return UserServicePermission.getDisabled(UserMessage.createInfo(CatalogRights.refusal("the service " + pService, pNeeded)));
	}

	/**
	 * The permission rule of a user service: the action is neither shown to nor executable by a session that does not
	 * hold the right the service asks ({@link #service(String)}).
	 */
	public static ServicePermissionRule<EntitySelection> rule(final String pService)
	{
		final Right needed = CatalogRights.service(pService);
		return new ServicePermissionRule<EntitySelection>()
		{
			@Override
			public UserServicePermission getPermission(final ServicePermissionRuleContext<EntitySelection> pContext)
			{
				return CatalogRights.permission(pContext.getSession(), needed, pService);
			}
		};
	}
}
