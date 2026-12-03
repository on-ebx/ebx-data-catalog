package com.on.ebx.catalog.rest;

import java.io.IOException;
import java.io.InputStream;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.on.ebx.catalog.core.CatalogKeys;
import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.CatalogAccess;
import com.on.ebx.catalog.ebx.CatalogInstaller;
import com.on.ebx.catalog.ebx.CatalogJobs;
import com.on.ebx.catalog.ebx.CatalogRights;
import com.on.ebx.catalog.ebx.CatalogStatus;
import com.on.ebx.catalog.ebx.DataPreview;
import com.on.ebx.catalog.ebx.GlossaryLlm;
import com.on.ebx.catalog.ebx.GlossaryMatching;
import com.on.ebx.catalog.ebx.LlmTagging;
import com.on.ebx.catalog.ebx.OpenLineageImporter;
import com.on.ebx.catalog.ebx.OpenLineageLimits;
import com.on.ebx.catalog.ebx.OutputPorts;
import com.on.ebx.catalog.ebx.People;
import com.on.ebx.catalog.ebx.SourceModel;
import com.on.ebx.catalog.ebx.Stewardship;
import com.on.ebx.catalog.ebx.TagReviews;
import com.on.ebx.catalog.ebx.ui.LineageNeighbors;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.PrimaryKey;
import com.orchestranetworks.rest.inject.SessionContext;
import com.orchestranetworks.service.AccessPermission;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.Session;

/**
 * {@code /ebx-data-catalog/rest/v1}. Audit D-09: every route but the health check {@code GET /openlineage} first asks the
 * caller's catalog right ({@link CatalogRights#route}: CONSUME for the lineage and contract reads, STEWARD for the
 * language-model and glossary passes, OWN for the usage draft and the port publication, ADMINISTER for ingestion, the
 * review sweep and the status) and answers 403 naming the role that has it by default; the record rules below still apply.
 * <ul>
 * <li>{@code POST /openlineage} — one OpenLineage {@code RunEvent} (or a JSON array of them) as
 * emitted by dbt, Airflow, Spark, Marquez-compatible clients. Jobs, runs and lineage edges are
 * created or refreshed; datasets and fields unknown to the catalog are created as assets and
 * columns. {@code ?dryRun=true} reports without writing. The import runs with all privileges, so the caller
 * must be an administrator or a user allowed by EBX to create records in the tables it writes
 * ({@link CatalogAccess#LINEAGE_TABLES}); anyone else is answered {@code 403}.</li>
 * <li>{@code GET /openlineage} — health check for the emitter's configuration.</li>
 * <li>{@code GET /status} — state of the module (dataset, installer, background work, retention, pending suggestions,
 * last run date): an administrator or a user who reads the catalog dataset (audit D-32).</li>
 * <li>{@code POST /tagging/llm?asset=<id>} — the language-model pass on the untagged columns of an
 * asset, now ({@code ?connector=} another llm connector, {@code ?dryRun=true} proposals only);
 * {@code GET /tagging/llm} — its settings and whether the connector is usable. Like the two other routes
 * that call the language model ({@code /glossary/suggestions?llm=true}, {@code /products/{code}/usage/draft}),
 * it answers only a caller who reads the asset and may ask the model about it (the rule of the review screen,
 * {@link TagReviews#canAskModel}); {@code connector} is reserved to administrators.</li>
 * <li>{@code GET /lineage/neighbors?asset=<id>&direction=up|down&offset=0&limit=25} — one page of the assets
 * directly upstream or downstream of an asset, most linked first, one table-level edge each; {@code next}
 * is the cursor of the following page (-1 at the end). What the lineage graphs load first and then extend.</li>
 * <li>{@code GET /lineage/links?asset=<id>[&other=<id>][&column=<id>]&limit=300} — the column-level links of an asset:
 * those shared with one other asset ({@code other}) or those of one of its columns ({@code column}).</li>
 * <li>{@code GET /lineage/attributes?asset=<id>} — the asset attribute by attribute: every column with how many
 * columns feed and consume it, the systems on each side, and which system touches which attribute.</li>
 * </ul>
 */
@Path("/v1")
@Produces(MediaType.APPLICATION_JSON)
public final class CatalogResource
{
	private static final ObjectMapper MAPPER = new ObjectMapper();

	private final SessionContext sessionContext;

	public CatalogResource(@Context final SessionContext pSessionContext)
	{
		this.sessionContext = pSessionContext;
	}

	/**
	 * The contract an emitter reads before trusting this endpoint: {@code module} names the catalog (any
	 * other OpenLineage server answers something else, or nothing), {@code features} what it accepts, and
	 * {@code datasetState} whether the dataset it writes to is really its own ({@code VERIFIED}), not yet
	 * created ({@code ABSENT}, created by the first event) or a same-named dataset of another model
	 * ({@code FOREIGN}: nothing is imported).
	 */
	@GET
	@Path("/openlineage")
	public Response openLineageInfo()
	{
		final String state = CatalogInstaller.datasetState(this.sessionContext.getRepository());
		final ObjectNode out = CatalogResource.MAPPER.createObjectNode();
		out.put("ready", !"FOREIGN".equals(state));
		out.put("accepts", "OpenLineage RunEvent or JobEvent (object) or an array of them, JSON");
		out.put("module", CatalogPaths.MODULE_NAME);
		out.put("contractVersion", CatalogPaths.CONTRACT_VERSION);
		final com.fasterxml.jackson.databind.node.ArrayNode features = out.putArray("features");
		for (final String feature : CatalogPaths.FEATURES)
		{
			features.add(feature);
		}
		out.put("dataspace", CatalogPaths.DATASPACE);
		out.put("dataset", CatalogPaths.DATASET);
		out.put("datasetState", state);
		out.put("user", this.sessionContext.getSession().getUserReference().getUserId());
		return Response.ok(out.toString()).build();
	}

	/**
	 * Audit D-32: the state of the module for an operator or a monitoring probe: dataset, installer, background work,
	 * retention, pending suggestions (bounded), last run date stored. Read only. An administrator, or a user whom EBX lets
	 * read the catalog dataset; nothing else is checked and no secret or business value is returned.
	 */
	@GET
	@Path("/status")
	public Response status()
	{
		final Response refused = this.refused("GET /v1/status");
		if (refused != null)
		{
			return refused;
		}
		final Adaptation dataset = CatalogInstaller.dataset(this.sessionContext.getRepository());
		final Session session = this.sessionContext.getSession();
		if (dataset == null ? !CatalogAccess.isPrivileged(session) : !CatalogAccess.canReadDataset(session, dataset))
		{
			return CatalogResource.fail(dataset == null ? 404 : 403, this.t(dataset == null ? "rest.status.noDataset" : "rest.status.noRead"));
		}
		return Response.ok(CatalogStatus.build(this.sessionContext.getRepository()).toString()).header("Cache-Control", "no-store").build();
	}

	@POST
	@Path("/openlineage")
	@Consumes(MediaType.WILDCARD)
	public Response openLineage(@QueryParam("dryRun") @DefaultValue("false") final boolean pDryRun, @HeaderParam("Content-Length") final String pContentLength,
		final InputStream pBody)
	{
		// Before the body is read and before anything is installed: the import below skips every EBX permission.
		final Response refused = this.refused("POST /v1/openlineage");
		if (refused != null)
		{
			return refused;
		}
		final String refusal = CatalogAccess.writeRefusal(this.sessionContext.getSession(), CatalogInstaller.dataset(this.sessionContext.getRepository()),
			"POST /openlineage", CatalogAccess.LINEAGE_TABLES);
		if (refusal != null)
		{
			return CatalogResource.fail(403, refusal);
		}
		// audit D2-05: only a caller who may write is read, and never beyond the bound (a declared length over it is refused unread)
		final JsonNode[] parsed = new JsonNode[1];
		final int[] length = new int[1];
		final Response unreadable = CatalogResource.readBody(pContentLength, pBody, this.locale(), parsed, length);
		if (unreadable != null)
		{
			return unreadable;
		}
		final JsonNode body = parsed[0];
		final OpenLineageLimits.Violation tooMany = OpenLineageLimits.checkEvents(body, OpenLineageLimits.maxEvents(), OpenLineageLimits.maxFieldsPerEvent());
		if (tooMany != null)
		{
			return this.violation(tooMany);
		}
		CatalogInstaller.ensure(this.sessionContext.getRepository(), this.sessionContext.getSession());
		if ("FOREIGN".equals(CatalogInstaller.datasetState(this.sessionContext.getRepository())))
		{
			return CatalogResource.fail(409, this.t("rest.openlineage.foreign", CatalogPaths.DATASPACE + "/" + CatalogPaths.DATASET));
		}
		final OpenLineageImporter.Report report = new OpenLineageImporter(this.sessionContext.getRepository(), this.sessionContext.getSession())
			.importEvents(body, pDryRun);
		report.details.add(this.t("rest.openlineage.received", String.valueOf(length[0]), String.valueOf(OpenLineageLimits.eventCount(body))));
		return Response.status(report.errors.isEmpty() ? 200 : 207).entity(report.toJson().toString()).build();
	}

	/**
	 * Audit D2-05, X3-08: the body of POST /openlineage, read at most one byte past its bound, its nesting counted by streaming, then parsed. Returns the
	 * refusal to send (413 body too large, 400 nested past the bound or not JSON, never a 500 or a StackOverflowError: a Jackson read constraint is an
	 * IOException like any other parse error), or null with the tree in {@code pParsed[0]} and its size in bytes in {@code pLength[0]}.
	 */
	static Response readBody(final String pContentLength, final InputStream pBody, final java.util.Locale pLocale, final JsonNode[] pParsed, final int[] pLength)
	{
		final long maxBody = OpenLineageLimits.maxBodyBytes();
		final OpenLineageLimits.Violation declared = OpenLineageLimits.declaredLength(pContentLength, maxBody, OpenLineageLimits.PROP_BODY);
		if (declared != null)
		{
			return CatalogResource.violation(declared, pLocale);
		}
		final byte[] raw;
		try
		{
			raw = OpenLineageLimits.readBounded(pBody, maxBody, OpenLineageLimits.PROP_BODY);
		}
		catch (final OpenLineageLimits.TooLarge ex)
		{
			return CatalogResource.violation(ex.violation, pLocale);
		}
		catch (final IOException ex)
		{
			return CatalogResource.fail(400, CatalogResource.text(pLocale, "rest.openlineage.notJson", String.valueOf(ex.getMessage())));
		}
		final OpenLineageLimits.Violation deep = OpenLineageLimits.checkDepth(raw, OpenLineageLimits.maxJsonDepth());
		if (deep != null)
		{
			return CatalogResource.violation(deep, pLocale);
		}
		final JsonNode body;
		try
		{
			body = raw.length == 0 ? null : CatalogResource.MAPPER.readTree(raw);
		}
		catch (final Exception ex)
		{
			return CatalogResource.fail(400, CatalogResource.text(pLocale, "rest.openlineage.notJson", String.valueOf(ex.getMessage())));
		}
		if (body == null || body.isNull() || body.isMissingNode())
		{
			return CatalogResource.fail(400, CatalogResource.text(pLocale, "rest.openlineage.empty"));
		}
		pParsed[0] = body;
		pLength[0] = raw.length;
		return null;
	}

	/** Audit D2-05: the answer for a call over a bound: its status, the code, the bound and the property that sets it, in the caller's language. */
	private Response violation(final OpenLineageLimits.Violation pViolation)
	{
		return CatalogResource.violation(pViolation, this.locale());
	}

	static Response violation(final OpenLineageLimits.Violation pViolation, final java.util.Locale pLocale)
	{
		final ObjectNode out = CatalogResource.MAPPER.createObjectNode();
		out.put("code", pViolation.code);
		out.put("property", pViolation.property);
		out.put("limit", pViolation.limit);
		out.put("error", "[" + pViolation.code + "] " + CatalogResource.text(pLocale, pViolation.messageKey, String.valueOf(pViolation.limit), pViolation.property));
		return Response.status(pViolation.status).entity(out.toString()).build();
	}

	private static String text(final java.util.Locale pLocale, final String pKey, final Object... pArgs)
	{
		return com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, pLocale, pKey, pArgs);
	}

	@GET
	@Path("/tagging/llm")
	public Response llmTaggingInfo(@QueryParam("connector") final String pConnector)
	{
		final Response refused = this.refused("GET /v1/tagging/llm");
		if (refused != null)
		{
			return refused;
		}
		final Response reserved = this.connectorRefusal(pConnector);
		if (reserved != null)
		{
			return reserved;
		}
		final String connector = pConnector == null || pConnector.trim().isEmpty() ? LlmTagging.connectorId() : pConnector.trim();
		return Response.ok(LlmTagging.status(this.sessionContext.getRepository(), connector).toString()).build();
	}

	@POST
	@Path("/tagging/llm")
	@Consumes(MediaType.WILDCARD)
	public Response llmTagging(@QueryParam("asset") final String pAsset, @QueryParam("connector") final String pConnector,
		@QueryParam("dryRun") @DefaultValue("false") final boolean pDryRun, @QueryParam("async") @DefaultValue("false") final boolean pAsync)
	{
		final Response denied = this.refused("POST /v1/tagging/llm");
		if (denied != null)
		{
			return denied;
		}
		if (pAsset == null || pAsset.trim().isEmpty())
		{
			return CatalogResource.fail(400, this.t("rest.assetRequired"));
		}
		CatalogInstaller.ensure(this.sessionContext.getRepository(), this.sessionContext.getSession());
		final Response refused = this.modelRefusalForAsset(pAsset.trim(), pConnector);
		if (refused != null)
		{
			return refused;
		}
		final String connector = pConnector == null || pConnector.trim().isEmpty() ? LlmTagging.connectorId() : pConnector.trim();
		if (pAsync)
		{
			final com.orchestranetworks.instance.Repository repository = this.sessionContext.getRepository();
			final Session session = this.sessionContext.getSession();
			final String asset = pAsset.trim();
			return this.started(CatalogJobs.Kind.TAGGING, asset, () -> LlmTagging.runAsset(repository, session, asset, connector, pDryRun).toJson());
		}
		final LlmTagging.Report report = LlmTagging.runAsset(this.sessionContext.getRepository(), this.sessionContext.getSession(), pAsset.trim(), connector, pDryRun);
		return Response.status(report.errors.isEmpty() ? 200 : 207).entity(report.toJson().toString()).build();
	}

	/**
	 * 2026-09-30: {@code POST /glossary/suggestions} suggests glossary terms on the columns that have none.
	 * Without {@code llm}: the rules (the column name or business name is the term's label or a synonym, the
	 * column carries a tag the term carries), over one {@code asset} or the whole catalog. With
	 * {@code llm=true}: the language model of the tagging settings (or {@code connector}) over one
	 * {@code asset}; {@code all=true} also sends the columns that already have a term (answers reported, not
	 * written). Every suggestion stays PENDING until a person decides it; {@code dryRun=true} writes nothing.
	 */
	@POST
	@Path("/glossary/suggestions")
	@Consumes(MediaType.WILDCARD)
	public Response glossarySuggestions(@QueryParam("asset") final String pAsset, @QueryParam("llm") @DefaultValue("false") final boolean pLlm,
		@QueryParam("connector") final String pConnector, @QueryParam("dryRun") @DefaultValue("false") final boolean pDryRun,
		@QueryParam("all") @DefaultValue("false") final boolean pAll, @QueryParam("async") @DefaultValue("false") final boolean pAsync)
	{
		final Response denied = this.refused("POST /v1/glossary/suggestions");
		if (denied != null)
		{
			return denied;
		}
		final String asset = pAsset == null || pAsset.trim().isEmpty() ? null : pAsset.trim();
		CatalogInstaller.ensure(this.sessionContext.getRepository(), this.sessionContext.getSession());
		if (!pLlm)
		{
			// The report of the rules lists column names: one asset for who reads it, the whole catalog for who governs it.
			final Session session = this.sessionContext.getSession();
			final Adaptation dataset = CatalogInstaller.dataset(this.sessionContext.getRepository());
			// second pass of 2026-10-14: EBX's record rules bind administrators too: the asset must be readable by the caller
			if (asset != null && !CatalogAccess.canRead(session, CatalogResource.record(dataset, CatalogPaths.ASSET, asset)))
			{
				return CatalogResource.fail(404, this.t("rest.assetNotFound", asset));
			}
			if (asset == null && dataset != null && !CatalogRights.has(session, CatalogRights.Right.ADMINISTER) && !session.isUserInRole(Stewardship.settings(dataset).fallback()))
			{
				CatalogRights.logDenied(session, "REST POST /v1/glossary/suggestions over the whole catalog", CatalogRights.Right.ADMINISTER);
				return CatalogResource.fail(403, this.t("rest.wholeCatalogPass") + " " + CatalogRights.refusal(this.t("rest.wholeCatalogPass.what"), CatalogRights.Right.ADMINISTER, this.locale()));
			}
			final GlossaryMatching.Report report = GlossaryMatching.sweep(this.sessionContext.getRepository(), this.sessionContext.getSession(), asset, null, pDryRun);
			return Response.status(report.errors.isEmpty() ? 200 : 207).entity(report.toJson().toString()).build();
		}
		if (asset == null)
		{
			return CatalogResource.fail(400, this.t("rest.glossary.assetRequiredForLlm"));
		}
		final Response refused = this.modelRefusalForAsset(asset, pConnector);
		if (refused != null)
		{
			return refused;
		}
		final String connector = pConnector == null || pConnector.trim().isEmpty() ? LlmTagging.connectorId() : pConnector.trim();
		if (pAsync)
		{
			final com.orchestranetworks.instance.Repository repository = this.sessionContext.getRepository();
			final Session session = this.sessionContext.getSession();
			return this.started(CatalogJobs.Kind.GLOSSARY, asset, () -> GlossaryLlm.run(repository, session, asset, connector, pDryRun, pAll).toJson());
		}
		final GlossaryLlm.Report report = GlossaryLlm.run(this.sessionContext.getRepository(), this.sessionContext.getSession(), asset, connector, pDryRun, pAll);
		return Response.status(report.errors.isEmpty() ? 200 : 207).entity(report.toJson().toString()).build();
	}

	/**
	 * 2026-10-01: {@code GET /ports/{id}/contract} — the ODCS v3 data contract of an output port (id or code), built from
	 * the catalog at each call under the caller's rights: YAML by default, JSON with {@code format=json}. The same
	 * contract as the MCP tool {@code get_contract}; a port's {@code schemaUrl} can point here.
	 */
	@GET
	@Path("/ports/{id}/contract")
	@Produces({ "application/yaml", MediaType.APPLICATION_JSON })
	public Response contract(@PathParam("id") final String pId, @QueryParam("format") @DefaultValue("yaml") final String pFormat)
	{
		final Response refused = this.refused("GET /v1/ports/{id}/contract");
		if (refused != null)
		{
			return refused;
		}
		final com.fasterxml.jackson.databind.node.ObjectNode args = CatalogResource.MAPPER.createObjectNode();
		args.put("port", pId);
		final ObjectNode contract = new com.on.ebx.catalog.ebx.mcp.CatalogMcpTools(this.sessionContext.getSession(), this.sessionContext.getRepository(),
			this.sessionContext.getLocale()).invoke(com.on.ebx.catalog.ebx.mcp.CatalogMcpTools.T_CONTRACT, args);
		if (contract.has("error"))
		{
			return CatalogResource.fail(404, contract.get("error").asText());
		}
		if ("json".equalsIgnoreCase(pFormat))
		{
			return Response.ok(contract.toString(), MediaType.APPLICATION_JSON).build();
		}
		try
		{
			final String yaml = CatalogResource.yaml(contract);
			return Response.ok(yaml, "application/yaml").header("Content-Disposition", "inline; filename=\"" + pId.replaceAll("[^A-Za-z0-9._-]", "_") + ".odcs.yaml\"").build();
		}
		catch (final Exception ex)
		{
			return CatalogResource.fail(500, this.t("rest.contractYaml", String.valueOf(ex.getMessage())));
		}
	}

	/** Audit X3-08: the YAML text of a contract. The module only WRITES YAML (never reads it): Jackson's YAMLMapper over SnakeYAML. */
	static String yaml(final ObjectNode pContract) throws com.fasterxml.jackson.core.JsonProcessingException
	{
		return new com.fasterxml.jackson.dataformat.yaml.YAMLMapper().writeValueAsString(pContract);
	}

	/**
	 * 2026-10-01: {@code POST /products/{code}/usage/draft} — the language model of the tagging settings proposes the
	 * questions the product answers and its limits, from its description, tables, columns and glossary terms. Written
	 * into the product as a DRAFT only when both fields are empty (a person's text is never replaced); {@code dryRun=true}
	 * only answers the proposal.
	 */
	@POST
	@Path("/products/{code}/usage/draft")
	@Consumes(MediaType.WILDCARD)
	public Response usageDraft(@PathParam("code") final String pCode, @QueryParam("dryRun") @DefaultValue("false") final boolean pDryRun,
		@QueryParam("connector") final String pConnector, @QueryParam("async") @DefaultValue("false") final boolean pAsync)
	{
		final Response refused = this.refused("POST /v1/products/{code}/usage/draft");
		if (refused != null)
		{
			return refused;
		}
		final Session session = this.sessionContext.getSession();
		final Adaptation product = CatalogResource.record(CatalogInstaller.dataset(this.sessionContext.getRepository()), CatalogPaths.DATA_PRODUCT, pCode);
		// second pass of 2026-10-14: the product must be readable by every caller (EBX's record rules bind administrators too)
		if (!CatalogAccess.canRead(session, product))
		{
			return CatalogResource.fail(404, this.t("rest.productNotFound", pCode));
		}
		if (!CatalogAccess.isPrivileged(session) && !TagReviews.canAskModelForProduct(product, session))
		{
			return CatalogResource.fail(403, this.t("rest.productModel"));
		}
		final Response reserved = this.connectorRefusal(pConnector);
		if (reserved != null)
		{
			return reserved;
		}
		final String connector = pConnector == null || pConnector.trim().isEmpty() ? LlmTagging.connectorId() : pConnector.trim();
		if (pAsync)
		{
			final com.orchestranetworks.instance.Repository repository = this.sessionContext.getRepository();
			return this.started(CatalogJobs.Kind.USAGE_DRAFT, pCode, () -> com.on.ebx.catalog.ebx.UsageDraft.run(repository, session, pCode, connector, pDryRun).toJson());
		}
		final com.on.ebx.catalog.ebx.UsageDraft.Report report = com.on.ebx.catalog.ebx.UsageDraft.run(this.sessionContext.getRepository(),
			this.sessionContext.getSession(), pCode, connector, pDryRun);
		return Response.status(report.errors.isEmpty() ? 200 : 207).entity(report.toJson().toString()).build();
	}

	/**
	 * {@code POST /tagging/reviews}: opens the tag review ({@code CatalogTagReview}) of every asset that
	 * has pending suggestions and no running review — what the startup sweep does, on request. It runs with
	 * all privileges over the whole catalog: for an administrator, or a user allowed by EBX to create assets.
	 */
	@POST
	@Path("/tagging/reviews")
	@Consumes(MediaType.WILDCARD)
	public Response openTagReviews()
	{
		final Response refused = this.refused("POST /v1/tagging/reviews");
		if (refused != null)
		{
			return refused;
		}
		final String refusal = CatalogAccess.writeRefusal(this.sessionContext.getSession(), CatalogInstaller.dataset(this.sessionContext.getRepository()),
			"POST /tagging/reviews", CatalogAccess.TAG_REVIEW_TABLES);
		if (refusal != null)
		{
			return CatalogResource.fail(403, refusal);
		}
		CatalogInstaller.ensure(this.sessionContext.getRepository(), this.sessionContext.getSession());
		final int[] counts = com.on.ebx.catalog.ebx.TagReviews.openAll(this.sessionContext.getRepository(), this.sessionContext.getSession());
		final ObjectNode out = CatalogResource.MAPPER.createObjectNode();
		out.put("assetsWithPending", counts[0]);
		out.put("reviewsOpened", counts[1]);
		return Response.ok(out.toString()).build();
	}

	/**
	 * Lot 25: launches the {@code PORT_PUBLISH} process of output port {@code id} — the "Publish" /
	 * "Simulate" buttons of the record forms, which POST here and render the answer inline
	 * ({@code {"instance": "..."}}, or {@code 404}/{@code 409}/{@code 500} with {@code {"error": "..."}}).
	 */
	@POST
	@Path("/ports/{id}/publish")
	@Consumes(MediaType.WILDCARD)
	public Response publishPort(@PathParam("id") final String pId, @QueryParam("dryRun") @DefaultValue("false") final boolean pDryRun)
	{
		final Response refused = this.refused("POST /v1/ports/{id}/publish");
		if (refused != null)
		{
			return refused;
		}
		CatalogInstaller.ensure(this.sessionContext.getRepository(), this.sessionContext.getSession());
		final Adaptation dataset = CatalogInstaller.dataset(this.sessionContext.getRepository());
		if (dataset == null || pId == null || !pId.trim().matches("[0-9]{1,18}"))
		{
			return CatalogResource.fail(404, this.t("rest.unknownPort"));
		}
		final Adaptation port = dataset.getSchemaNode().getNode(CatalogPaths.OUTPUT_PORT) == null ? null
			: dataset.getTable(CatalogPaths.OUTPUT_PORT).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pId.trim()));
		if (port == null)
		{
			return CatalogResource.fail(404, this.t("rest.unknownPort"));
		}
		// A publication rewrites tables on the target platform: only someone allowed to edit the port may launch it.
		final AccessPermission access = this.sessionContext.getSession().getPermissions().getNodeAccessPermission(port.getSchemaNode(), port);
		if (access == null || access.isHidden())
		{
			return CatalogResource.fail(404, this.t("rest.unknownPort")); // rule of 2026-10-14: a port the caller may not read is unknown to them
		}
		if (!access.isReadWrite())
		{
			return CatalogResource.fail(403, this.t("rest.portWrite"));
		}
		// rule of 2026-10-14: the publication is a workflow; EBX's launch right on it is required as in its own launcher
		if (!com.on.ebx.catalog.ebx.FieldAccess.of(this.sessionContext.getSession()).mayLaunch(this.sessionContext.getRepository(),
			com.on.ebx.catalog.ebx.ProcessWorkflows.forPort(com.on.ebx.catalog.ebx.ProcessWorkflows.PORT_PUBLISH, port).publication))
		{
			return CatalogResource.fail(403, this.t("rest.portLaunch"));
		}
		final String problem = OutputPorts.problem(port);
		if (problem != null)
		{
			return CatalogResource.fail(409, problem);
		}
		try
		{
			final String instance = OutputPorts.launchPublication(this.sessionContext.getRepository(), this.sessionContext.getSession(), port, pDryRun);
			final ObjectNode out = CatalogResource.MAPPER.createObjectNode();
			out.put("instance", instance);
			out.put("dryRun", pDryRun);
			return Response.ok(out.toString()).build();
		}
		catch (final OperationException ex)
		{
			return CatalogResource.fail(500, ex.getMessage() == null ? ex.toString() : ex.getMessage());
		}
	}

	/** 2026-11-26: {@code GET /policies/sources/{id}.sql?role=} — the classification of a source as Snowflake or Databricks policies, see {@link com.on.ebx.catalog.ebx.PolicyAsCode}. */
	@GET
	@Path("/policies/sources/{id}.sql")
	@Produces("text/plain")
	public Response policies(@PathParam("id") final String pId, @QueryParam("role") final String pRole)
	{
		final Response refused = this.refused("GET /v1/policies/sources/{id}.sql");
		if (refused != null)
		{
			return refused;
		}
		if (pId == null || !pId.matches("[A-Za-z0-9_.:-]{1,200}") || pRole != null && !pRole.matches("[A-Za-z0-9_.@-]{1,120}"))
		{
			return CatalogResource.fail(400, this.t("rest.policies.names"));
		}
		final Adaptation dataset = People.dataset(this.sessionContext.getRepository());
		if (dataset == null)
		{
			return CatalogResource.fail(404, this.t("rest.notInstalled"));
		}
		final Adaptation source = dataset.getTable(CatalogPaths.SOURCE).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pId));
		if (source == null || this.sessionContext.getSession().getPermissions().getAdaptationAccessPermission(source).isHidden())
		{
			return CatalogResource.fail(404, this.t("rest.sourceNotFound", pId));
		}
		return Response.ok(com.on.ebx.catalog.ebx.PolicyAsCode.script(dataset, source, pRole), "text/plain; charset=UTF-8")
			.header("Content-Disposition", "attachment; filename=\"catalog-policies-" + pId.replaceAll("[^A-Za-z0-9_-]", "_") + ".sql\"").build();
	}

	/** 2026-12-03, planned structures: {@code GET /structures/{id}.sql} — the DDL of a planned change, in the dialect of its source. Never run by the module. */
	@GET
	@Path("/structures/{id}.sql")
	@Produces("text/plain")
	public Response structureDdl(@PathParam("id") final String pId)
	{
		return this.structureFile("GET /v1/structures/{id}.sql", pId, "sql");
	}

	/** 2026-12-03: {@code GET /structures/{id}.dbt.yml} — a dbt schema file for the new tables of a planned change. */
	@GET
	@Path("/structures/{id}.dbt.yml")
	@Produces("application/yaml")
	public Response structureDbt(@PathParam("id") final String pId)
	{
		return this.structureFile("GET /v1/structures/{id}.dbt.yml", pId, "dbt");
	}

	/** 2026-12-03: {@code GET /structures/{id}.odcs.yaml} — the ODCS v3 contract of the new tables of a planned change. */
	@GET
	@Path("/structures/{id}.odcs.yaml")
	@Produces("application/yaml")
	public Response structureContract(@PathParam("id") final String pId)
	{
		return this.structureFile("GET /v1/structures/{id}.odcs.yaml", pId, "odcs");
	}

	private Response structureFile(final String pRoute, final String pId, final String pKind)
	{
		final Response refused = this.refused(pRoute);
		if (refused != null)
		{
			return refused;
		}
		if (pId == null || !pId.matches("[0-9]{1,18}"))
		{
			return CatalogResource.fail(404, this.t("rest.structureNotFound", String.valueOf(pId)));
		}
		final Adaptation dataset = People.dataset(this.sessionContext.getRepository());
		if (dataset == null || dataset.getTable(CatalogPaths.STRUCTURE_CHANGE) == null)
		{
			return CatalogResource.fail(404, this.t("rest.notInstalled"));
		}
		final Session session = this.sessionContext.getSession();
		final Adaptation change = com.on.ebx.catalog.ebx.CatalogRecords.byKey(dataset, CatalogPaths.STRUCTURE_CHANGE, pId);
		if (change == null || session.getPermissions().getAdaptationAccessPermission(change).isHidden())
		{
			return CatalogResource.fail(404, this.t("rest.structureNotFound", pId));
		}
		final String name = "planned-structure-" + pId;
		try
		{
			if ("sql".equals(pKind))
			{
				return Response.ok(com.on.ebx.catalog.ebx.StructureChanges.ddl(dataset, change, session), "text/plain; charset=UTF-8")
					.header("Content-Disposition", "attachment; filename=\"" + name + ".sql\"").header("Cache-Control", "no-store").build();
			}
			if ("dbt".equals(pKind))
			{
				return Response.ok(com.on.ebx.catalog.ebx.StructureChanges.dbt(dataset, change, session), "application/yaml; charset=UTF-8")
					.header("Content-Disposition", "attachment; filename=\"" + name + ".dbt.yml\"").header("Cache-Control", "no-store").build();
			}
			return Response.ok(CatalogResource.yaml(com.on.ebx.catalog.ebx.StructureChanges.contract(dataset, change, session)), "application/yaml; charset=UTF-8")
				.header("Content-Disposition", "attachment; filename=\"" + name + ".odcs.yaml\"").header("Cache-Control", "no-store").build();
		}
		catch (final Exception ex)
		{
			return CatalogResource.fail(500, this.t("rest.contractYaml", String.valueOf(ex.getMessage())));
		}
	}

	/**
	 * Audit D-24: {@code GET /jobs/{id}} - a background job started with {@code async=true} (or by a screen): its state
	 * ({@code QUEUED}, {@code RUNNING}, {@code DONE}, {@code FAILED}, {@code CANCELLED}), progress ({@code done} of
	 * {@code total} model calls), {@code error}, and {@code result} (what the synchronous route answers) once done.
	 * Only the user who started it, or a catalog administrator, sees it; anyone else gets 404.
	 */
	@GET
	@Path("/jobs/{id}")
	public Response job(@PathParam("id") final String pId)
	{
		final Response refused = this.refused("GET /v1/jobs/{id}");
		if (refused != null)
		{
			return refused;
		}
		final CatalogJobs.Job job = CatalogJobs.find(this.sessionContext.getSession(), pId);
		return job == null ? CatalogResource.fail(404, this.t("rest.unknownJob")) : Response.ok(CatalogResource.jobJson(job).toString()).header("Cache-Control", "no-store").build();
	}

	/** Audit D-24: {@code POST /jobs/{id}/cancel} - stops a job: at once while it waits, at its next checkpoint while it runs. */
	@POST
	@Path("/jobs/{id}/cancel")
	@Consumes(MediaType.WILDCARD)
	public Response cancelJob(@PathParam("id") final String pId)
	{
		final Response refused = this.refused("POST /v1/jobs/{id}/cancel");
		if (refused != null)
		{
			return refused;
		}
		final CatalogJobs.Job job = CatalogJobs.find(this.sessionContext.getSession(), pId);
		if (job == null)
		{
			return CatalogResource.fail(404, this.t("rest.unknownJob"));
		}
		CatalogJobs.cancel(job);
		return Response.ok(CatalogResource.jobJson(job).toString()).build();
	}

	/** {@code 202} with the job just started, or why it could not start. The caller checked the rights of the route and the record. */
	private Response started(final CatalogJobs.Kind pKind, final String pSubject, final java.util.concurrent.Callable<?> pWork)
	{
		try
		{
			final CatalogJobs.Job job = CatalogJobs.submit(this.sessionContext.getSession(), pKind, pSubject, pWork);
			if (job == null)
			{
				return CatalogResource.fail(403, CatalogRights.refusal(this.t("rights.job"), CatalogRights.job(pKind), this.locale()));
			}
			return Response.status(202).entity(CatalogResource.jobJson(job).toString()).build();
		}
		catch (final IllegalStateException ex)
		{
			return CatalogResource.fail(429, this.t("rest.tooManyJobs"));
		}
	}

	private static ObjectNode jobJson(final CatalogJobs.Job pJob)
	{
		final ObjectNode out = pJob.toJson();
		final Object result = pJob.result();
		if (result instanceof JsonNode)
		{
			out.set("result", (JsonNode) result);
		}
		return out;
	}

	/**
	 * Data quality round 2: {@code GET /dq/rules/{id}/failing.csv} — every record failing an exact rule, measured now (
	 * failed rows of a rule occurrence). Only the records the caller may read are listed; the rule itself must be readable.
	 */
	@GET
	@Path("/dq/rules/{id}/failing.csv")
	@Produces("text/csv")
	public Response failingRows(@PathParam("id") final String pId)
	{
		final Response refused = this.refused("GET /v1/dq/rules/{id}/failing.csv");
		if (refused != null)
		{
			return refused;
		}
		if (pId == null || !pId.trim().matches("[0-9]{1,18}"))
		{
			return CatalogResource.fail(400, this.t("rest.dq.ruleId"));
		}
		final Adaptation dataset = People.dataset(this.sessionContext.getRepository());
		if (dataset == null || dataset.getSchemaNode().getNode(CatalogPaths.DQ_RULE_OCCURRENCE) == null)
		{
			return CatalogResource.fail(404, this.t("rest.notInstalled"));
		}
		final com.orchestranetworks.service.Session session = this.sessionContext.getSession();
		final Adaptation rule = dataset.getTable(CatalogPaths.DQ_RULE_OCCURRENCE).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pId.trim()));
		if (rule == null || session.getPermissions().getAdaptationAccessPermission(rule).isHidden())
		{
			return CatalogResource.fail(404, this.t("rest.dq.ruleNotFound", pId.trim()));
		}
		final com.on.ebx.catalog.ebx.DQEngine.Measure m = com.on.ebx.catalog.ebx.DQEngine.failingNow(dataset, rule, session);
		final Adaptation column = com.on.ebx.catalog.ebx.CatalogRecords.byKey(dataset, CatalogPaths.COLUMN, rule.getString(CatalogPaths.DQRuleOccurrence.COLUMN));
		final com.on.ebx.catalog.ebx.DQEngine.LocalField local = column == null ? null : com.on.ebx.catalog.ebx.DQEngine.local(dataset, column);
		if (m == null || local == null)
		{
			return CatalogResource.fail(409, this.t("rest.dq.notLocalRule"));
		}
		if (m.refused || m.error)
		{
			// 2026-12-01: an empty file read as "nothing fails" when the truth was "you may not read this table" (seen with a steward)
			return CatalogResource.fail(m.refused ? 403 : 409, m.message == null ? this.t("rest.dq.notLocalRule") : m.message);
		}
		// one pass: csv() leaves out the records the caller may not open (2026-12-01: a first pass here read every record a second
		// time, 24 s for 300,000 failing records on an instance)
		final java.io.StringWriter out = new java.io.StringWriter();
		try
		{
			com.on.ebx.catalog.ebx.DQOperations.csv(out, dataset, rule, local, m.failedKeys, session);
		}
		catch (final java.io.IOException ex)
		{
			return CatalogResource.fail(500, ex.getMessage());
		}
		return Response.ok(out.toString(), "text/csv; charset=UTF-8")
			.header("Content-Disposition", "attachment; filename=\"dq-rule-" + pId.trim() + "-failing.csv\"").build();
	}

	/**
	 * {@code GET /preview/plan?asset=} — what a data preview of the asset would show, without any value: its columns in order, each
	 * with whether its values are shown or masked and why ({@link com.on.ebx.catalog.core.PreviewRules}), where the rows come from
	 * (this repository, or the source through ebx-connectors) and what stands in the way, if anything. See {@link DataPreview#plan}.
	 */
	@GET
	@Path("/preview/plan")
	public Response previewPlan(@QueryParam("asset") final String pAsset)
	{
		final Response refused = this.refused("GET /v1/preview/plan");
		if (refused != null)
		{
			return refused;
		}
		final Adaptation asset = this.previewAsset(pAsset);
		if (asset == null)
		{
			return this.previewAssetProblem(pAsset);
		}
		return CatalogResource.notStored(Response.ok(DataPreview.plan(this.sessionContext.getSession(), asset.getContainer(), asset).toString()));
	}

	/**
	 * {@code POST /preview?asset=} — the first rows (20 at most, never an offset) of an asset that is a table of this EBX instance,
	 * read with the caller's own EBX permissions (a table, a record or a field EBX hides stays out) and masked column by column
	 * ({@link DataPreview#rows}). The answer carries the plan ({@code columns}, {@code counts}) and {@code rows}, each an array
	 * aligned with {@code columns}: a text, null (empty, or a masked column: its value is not read), or {@code {"hidden":true}}.
	 * Other assets: 409 (ebx-connectors serves them). Nothing is stored; the answer is marked {@code no-store}.
	 */
	@POST
	@Path("/preview")
	public Response preview(@QueryParam("asset") final String pAsset)
	{
		final Response refused = this.refused("POST /v1/preview");
		if (refused != null)
		{
			return refused;
		}
		final Adaptation asset = this.previewAsset(pAsset);
		if (asset == null)
		{
			return this.previewAssetProblem(pAsset);
		}
		final ObjectNode out = DataPreview.rows(this.sessionContext.getSession(), asset.getContainer(), asset);
		return out == null ? CatalogResource.fail(409, this.t("rest.preview.notLocal")) : CatalogResource.notStored(Response.ok(out.toString()));
	}

	/** The asset of a preview call when the caller reads it; null otherwise ({@link #previewAssetProblem} says which answer to give). */
	private Adaptation previewAsset(final String pAsset)
	{
		if (!CatalogKeys.plausible(pAsset, CatalogKeys.ASSET_KEY_MAX))
		{
			return null;
		}
		final Adaptation asset = CatalogResource.record(People.dataset(this.sessionContext.getRepository()), CatalogPaths.ASSET, pAsset.trim());
		return asset != null && CatalogAccess.canRead(this.sessionContext.getSession(), asset) ? asset : null;
	}

	private Response previewAssetProblem(final String pAsset)
	{
		if (!CatalogKeys.plausible(pAsset, CatalogKeys.ASSET_KEY_MAX))
		{
			return CatalogResource.fail(400, this.t("rest.assetRequired"));
		}
		if (People.dataset(this.sessionContext.getRepository()) == null)
		{
			return CatalogResource.fail(404, this.t("rest.notInstalled"));
		}
		// an asset the caller may not read is unknown to them
		return CatalogResource.fail(404, this.t("rest.assetNotFound", pAsset.trim()));
	}

	/** An answer that holds values of the data, or what protects them: never kept by a browser or a proxy. */
	private static Response notStored(final Response.ResponseBuilder pAnswer)
	{
		return pAnswer.header("Cache-Control", "no-store, private").header("Pragma", "no-cache").header("X-Content-Type-Options", "nosniff").build();
	}

	/**
	 * {@code GET /sources/{id}/model?schema=&schema=&deduce=} — the model of a source for its diagram: schemas, the tables of the
	 * schemas asked for (the choice is the module's when none is) with their columns, and the relations between them, declared by
	 * the source or deduced from column names ({@code deduce=false} leaves those out). Metadata only, as the last scan found it,
	 * limited to what the caller reads. See {@link SourceModel}.
	 */
	@GET
	@Path("/sources/{id}/model")
	public Response sourceModel(@PathParam("id") final String pId, @QueryParam("schema") final java.util.List<String> pSchemas,
		@QueryParam("deduce") @DefaultValue("true") final boolean pDeduce)
	{
		final Response refused = this.refused("GET /v1/sources/{id}/model");
		if (refused != null)
		{
			return refused;
		}
		if (!CatalogKeys.plausible(pId, 255) || pSchemas != null && pSchemas.size() > 200)
		{
			return CatalogResource.fail(400, this.t("rest.keys"));
		}
		final Adaptation dataset = People.dataset(this.sessionContext.getRepository());
		if (dataset == null)
		{
			return CatalogResource.fail(404, this.t("rest.notInstalled"));
		}
		final Adaptation source = CatalogResource.record(dataset, CatalogPaths.SOURCE, pId.trim());
		if (source == null || !CatalogAccess.canRead(this.sessionContext.getSession(), source))
		{
			return CatalogResource.fail(404, this.t("rest.sourceNotFound", pId.trim()));
		}
		return Response.ok(SourceModel.model(this.sessionContext.getSession(), dataset, source, pSchemas, pDeduce).toString()).header("Cache-Control", "no-store, private").build();
	}

	/**
	 * Active metadata: {@code GET /gate?asset=&job=&strict=} — the pipeline gate (circuit breaker). A pipeline asks before it runs on
	 * an asset (its id or qualified name). The answer: {@code verdict} PASS, WARN or BLOCK, the gate {@code mode}, the quality
	 * {@code score} and the {@code reasons}. With {@code strict=true} a block answers HTTP 409, so {@code curl --fail} stops the
	 * pipeline. Every check is logged on the asset; a block raises an alert and fires the automation rules. The asset must be
	 * readable by the caller.
	 */
	@GET
	@Path("/gate")
	public Response gate(@QueryParam("asset") final String pAsset, @QueryParam("job") final String pJob, @QueryParam("strict") final String pStrict)
	{
		final Response refused = this.refused("GET /v1/gate");
		if (refused != null)
		{
			return refused;
		}
		final Adaptation dataset = People.dataset(this.sessionContext.getRepository());
		if (dataset == null || dataset.getTable(CatalogPaths.PIPELINE_GATE_CHECK) == null)
		{
			return CatalogResource.fail(404, this.t("rest.gate.none"));
		}
		if (com.on.ebx.catalog.ebx.PipelineGate.ambiguous(dataset, pAsset))
		{
			// the verdict of whichever source came first would be a wrong answer: the pipeline names its asset by its id
			return CatalogResource.fail(409, this.t("rest.gate.ambiguous", String.valueOf(pAsset)));
		}
		final Adaptation asset = com.on.ebx.catalog.ebx.PipelineGate.find(dataset, pAsset);
		final com.orchestranetworks.service.Session session = this.sessionContext.getSession();
		if (asset == null || session.getPermissions().getAdaptationAccessPermission(asset).isHidden())
		{
			return CatalogResource.fail(404, this.t("rest.assetNotFound", String.valueOf(pAsset)));
		}
		final com.on.ebx.catalog.ebx.PipelineGate.Verdict[] out = new com.on.ebx.catalog.ebx.PipelineGate.Verdict[1];
		final com.orchestranetworks.service.ProcedureResult res = com.orchestranetworks.service.ProgrammaticService.createForSession(session, dataset.getHome())
			.execute(ctx -> out[0] = com.on.ebx.catalog.ebx.PipelineGate.check(ctx, dataset, asset, pJob, session.getUserReference() == null ? null
				: session.getUserReference().getUserId()));
		if (res.hasFailed() || out[0] == null)
		{
			return CatalogResource.fail(500, this.t("rest.gate.failed", res.getException() == null ? this.t("rest.unknownError") : String.valueOf(res.getException().getMessage())));
		}
		final com.on.ebx.catalog.ebx.PipelineGate.Verdict v = out[0];
		final ObjectNode json = new ObjectMapper().createObjectNode();
		json.put("asset", asset.getOccurrencePrimaryKey().format());
		json.put("qualifiedName", asset.getString(CatalogPaths.Asset.QUALIFIED_NAME));
		json.put("verdict", v.verdict);
		json.put("mode", v.mode);
		if (v.score != null)
		{
			json.put("score", v.score.setScale(2, java.math.RoundingMode.HALF_UP));
		}
		// 2026-12-01: the check is recorded with every reason; the caller is told the ones it may read, and how many it may not
		final com.on.ebx.catalog.ebx.PipelineGate.Verdict told = com.on.ebx.catalog.ebx.PipelineGate.evaluate(dataset, asset, this.locale(), session);
		final com.fasterxml.jackson.databind.node.ArrayNode reasons = json.putArray("reasons");
		told.reasons.forEach(reasons::add);
		if (told.reasonsNotVisible > 0)
		{
			json.put("reasonsNotVisible", told.reasonsNotVisible);
		}
		if (v.checkId != null)
		{
			json.put("check", v.checkId.longValue());
		}
		final boolean strict = "true".equalsIgnoreCase(pStrict) || "1".equals(pStrict);
		return Response.status(strict && "BLOCK".equals(v.verdict) ? 409 : 200).entity(json.toString()).build();
	}

	/** {@code GET /lineage/neighbors}: see {@link LineageNeighbors#neighbors}. */
	@GET
	@Path("/lineage/neighbors")
	public Response lineageNeighbors(@QueryParam("asset") final String pAsset, @QueryParam("direction") @DefaultValue("down") final String pDirection,
		@QueryParam("offset") @DefaultValue("0") final int pOffset, @QueryParam("limit") @DefaultValue("25") final int pLimit)
	{
		final Response refused = this.refused("GET /v1/lineage/neighbors");
		if (refused != null)
		{
			return refused;
		}
		if (!CatalogKeys.plausible(pAsset, CatalogKeys.ASSET_KEY_MAX))
		{
			return CatalogResource.fail(400, this.t("rest.assetRequired"));
		}
		if (!"up".equals(pDirection) && !"down".equals(pDirection))
		{
			return CatalogResource.fail(400, this.t("rest.direction"));
		}
		final Adaptation dataset = People.dataset(this.sessionContext.getRepository());
		if (dataset == null)
		{
			return CatalogResource.fail(404, this.t("rest.notInstalled"));
		}
		final ObjectNode out = LineageNeighbors.neighbors(dataset, this.sessionContext.getSession().getPermissions(), pAsset.trim(), pDirection, pOffset, pLimit);
		return out == null ? CatalogResource.fail(404, this.t("rest.assetNotFound", pAsset.trim())) : Response.ok(out.toString()).build();
	}

	/** {@code GET /lineage/links}: see {@link LineageNeighbors#links}. */
	@GET
	@Path("/lineage/links")
	public Response lineageLinks(@QueryParam("asset") final String pAsset, @QueryParam("other") final String pOther, @QueryParam("column") final String pColumn,
		@QueryParam("limit") @DefaultValue("300") final int pLimit)
	{
		final Response refused = this.refused("GET /v1/lineage/links");
		if (refused != null)
		{
			return refused;
		}
		if (!CatalogKeys.plausible(pAsset, CatalogKeys.ASSET_KEY_MAX) || pOther != null && !CatalogKeys.plausible(pOther, CatalogKeys.ASSET_KEY_MAX)
			|| pColumn != null && !CatalogKeys.plausible(pColumn, CatalogKeys.COLUMN_KEY_MAX))
		{
			return CatalogResource.fail(400, this.t("rest.keys"));
		}
		final Adaptation dataset = People.dataset(this.sessionContext.getRepository());
		if (dataset == null)
		{
			return CatalogResource.fail(404, this.t("rest.notInstalled"));
		}
		final ObjectNode out = LineageNeighbors.links(dataset, this.sessionContext.getSession().getPermissions(), pAsset.trim(), pOther == null ? null : pOther.trim(),
			pColumn == null ? null : pColumn.trim(), pLimit);
		return out == null ? CatalogResource.fail(404, this.t("rest.assetNotFound", pAsset.trim())) : Response.ok(out.toString()).build();
	}

	/** {@code GET /lineage/attributes}: see {@link LineageNeighbors#attributes}. */
	@GET
	@Path("/lineage/attributes")
	public Response lineageAttributes(@QueryParam("asset") final String pAsset)
	{
		final Response refused = this.refused("GET /v1/lineage/attributes");
		if (refused != null)
		{
			return refused;
		}
		if (!CatalogKeys.plausible(pAsset, CatalogKeys.ASSET_KEY_MAX))
		{
			return CatalogResource.fail(400, this.t("rest.assetRequired"));
		}
		final Adaptation dataset = People.dataset(this.sessionContext.getRepository());
		if (dataset == null)
		{
			return CatalogResource.fail(404, this.t("rest.notInstalled"));
		}
		final ObjectNode out = LineageNeighbors.attributes(dataset, this.sessionContext.getSession().getPermissions(), pAsset.trim());
		return out == null ? CatalogResource.fail(404, this.t("rest.assetNotFound", pAsset.trim())) : Response.ok(out.toString()).build();
	}

	/**
	 * Why the caller may not have the language model work on asset {@code pAssetId}; null when it may. A call costs
	 * money and sends metadata out, and its report lists column names and sampled values: the caller must read
	 * the asset and pass the rule of the review screen. An administrator is not held up (and gets the usual
	 * "asset not found" report for an unknown id).
	 */
	private Response modelRefusalForAsset(final String pAssetId, final String pConnector)
	{
		final Session session = this.sessionContext.getSession();
		final Adaptation asset = CatalogResource.record(CatalogInstaller.dataset(this.sessionContext.getRepository()), CatalogPaths.ASSET, pAssetId);
		// second pass of 2026-10-14: an asset the caller may not read is unknown to them, administrators included (record rules)
		if (asset != null && !CatalogAccess.canRead(session, asset) || asset == null && !CatalogAccess.isPrivileged(session))
		{
			return CatalogResource.fail(404, this.t("rest.assetNotFound", pAssetId));
		}
		if (!CatalogAccess.isPrivileged(session) && !TagReviews.canAskModel(asset, session))
		{
			return CatalogResource.fail(403, this.t("rest.assetModel"));
		}
		return this.connectorRefusal(pConnector);
	}

	/** Choosing the llm connector (where the metadata goes, on whose key) is a catalog administrator's decision. */
	private Response connectorRefusal(final String pConnector)
	{
		final Session session = this.sessionContext.getSession();
		if (pConnector == null || pConnector.trim().isEmpty() || CatalogRights.has(session, CatalogRights.Right.ADMINISTER))
		{
			return null;
		}
		CatalogRights.logDenied(session, "REST parameter connector", CatalogRights.Right.ADMINISTER);
		return CatalogResource.fail(403, this.t("rest.connectorReserved") + " "
			+ CatalogRights.refusal(this.t("rights.connector"), CatalogRights.Right.ADMINISTER, this.locale()));
	}

	/**
	 * Audit D-09: null when the caller holds the catalog right this route asks ({@link CatalogRights#route}); the 403 to
	 * return otherwise. Asked first, before the route reads, installs or writes anything. A route of
	 * {@link CatalogRights#openRoutes()} asks nothing.
	 */
	private Response refused(final String pRoute)
	{
		final CatalogRights.Right needed = CatalogRights.route(pRoute);
		final Session session = this.sessionContext.getSessionOrNull();
		if (needed == null || CatalogRights.has(session, needed))
		{
			return null;
		}
		CatalogRights.logDenied(session, "REST " + pRoute, needed);
		return CatalogResource.fail(403, CatalogRights.refusal(this.t("rights.route", pRoute), needed, this.locale()));
	}

	/** The record of that key, or null (no dataset, no such table in the deployed model, malformed or unknown key). */
	private static Adaptation record(final Adaptation pDataset, final com.orchestranetworks.schema.Path pTable, final String pKey)
	{
		if (pDataset == null || pKey == null || pKey.trim().isEmpty() || pDataset.getSchemaNode().getNode(pTable) == null)
		{
			return null;
		}
		try
		{
			return pDataset.getTable(pTable).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pKey.trim()));
		}
		catch (final RuntimeException malformed)
		{
			return null;
		}
	}

	/** Audit D-23: the caller's locale (English when unknown): the screens show these answers. */
	private java.util.Locale locale()
	{
		try
		{
			final java.util.Locale locale = this.sessionContext.getLocale();
			return locale == null ? java.util.Locale.ENGLISH : locale;
		}
		catch (final RuntimeException ex)
		{
			return java.util.Locale.ENGLISH;
		}
	}

	/** A text of the REST answers, in the caller's locale. */
	private String t(final String pKey, final Object... pArgs)
	{
		return com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, this.locale(), pKey, pArgs);
	}

	/**
	 * {@code GET /search?q=&offset=&limit=} runs a catalog query (words, quoted phrases, field filters,
	 * comparisons, NOT, lineage and glossary filters, custom attributes) over the assets the caller may read.
	 */
	@GET
	@Path("/search")
	@Produces(MediaType.APPLICATION_JSON)
	public Response search(@QueryParam("q") final String pQuery, @DefaultValue("0") @QueryParam("offset") final int pOffset,
		@DefaultValue("200") @QueryParam("limit") final int pLimit)
	{
		final Response refused = this.refused("GET /v1/search");
		if (refused != null)
		{
			return refused;
		}
		final Adaptation dataset = this.catalogWith(CatalogPaths.SAVED_SEARCH);
		if (dataset == null)
		{
			return CatalogResource.fail(404, this.t("rest.search.none"));
		}
		return Response.ok(com.on.ebx.catalog.ebx.SearchViews.search(dataset, this.sessionContext.getSession(), pQuery, pOffset, pLimit).toString()).build();
	}

	/** dq9: the caller's saved searches and the shared ones. */
	@GET
	@Path("/searches")
	@Produces(MediaType.APPLICATION_JSON)
	public Response searches()
	{
		final Response refused = this.refused("GET /v1/searches");
		if (refused != null)
		{
			return refused;
		}
		final Adaptation dataset = this.catalogWith(CatalogPaths.SAVED_SEARCH);
		if (dataset == null)
		{
			return CatalogResource.fail(404, this.t("rest.searches.none"));
		}
		return Response.ok(com.on.ebx.catalog.ebx.SearchViews.savedSearches(dataset, this.sessionContext.getSession()).toString()).build();
	}

	/** dq9: saves a search for the caller: {@code {"name","query","shared"}}. */
	@POST
	@Path("/searches")
	@Consumes(MediaType.APPLICATION_JSON)
	@Produces(MediaType.APPLICATION_JSON)
	public Response saveSearch(final String pBody)
	{
		final Response refused = this.refused("POST /v1/searches");
		if (refused != null)
		{
			return refused;
		}
		final Adaptation dataset = this.catalogWith(CatalogPaths.SAVED_SEARCH);
		if (dataset == null)
		{
			return CatalogResource.fail(404, this.t("rest.searches.none"));
		}
		try
		{
			final JsonNode in = CatalogResource.MAPPER.readTree(pBody == null ? "{}" : pBody);
			final String id = com.on.ebx.catalog.ebx.SearchViews.saveSearch(dataset, this.sessionContext.getSession(), in.path("name").asText(null),
				in.path("query").asText(null), in.path("shared").asBoolean(false));
			return Response.status(201).entity(CatalogResource.MAPPER.createObjectNode().put("id", id).toString()).build();
		}
		catch (final java.io.IOException | IllegalArgumentException bad)
		{
			return CatalogResource.fail(400, bad.getMessage());
		}
		catch (final IllegalStateException failed)
		{
			return CatalogResource.fail(500, failed.getMessage());
		}
	}

	/** dq9: deletes one of the caller's saved searches. */
	@jakarta.ws.rs.DELETE
	@Path("/searches/{id}")
	public Response deleteSearch(@PathParam("id") final String pId)
	{
		final Response refused = this.refused("DELETE /v1/searches/{id}");
		if (refused != null)
		{
			return refused;
		}
		final Adaptation dataset = this.catalogWith(CatalogPaths.SAVED_SEARCH);
		return dataset != null && com.on.ebx.catalog.ebx.SearchViews.deleteOwned(dataset, this.sessionContext.getSession(), CatalogPaths.SAVED_SEARCH, pId)
			? Response.noContent().build() : CatalogResource.fail(404, this.t("rest.searches.notYours", String.valueOf(pId)));
	}

	/** dq9: the caller's dashboard, widgets computed now. */
	@GET
	@Path("/dashboard")
	@Produces(MediaType.APPLICATION_JSON)
	public Response dashboard()
	{
		final Response refused = this.refused("GET /v1/dashboard");
		if (refused != null)
		{
			return refused;
		}
		final Adaptation dataset = this.catalogWith(CatalogPaths.DASHBOARD_WIDGET);
		if (dataset == null)
		{
			return CatalogResource.fail(404, this.t("rest.dashboard.none"));
		}
		return Response.ok(com.on.ebx.catalog.ebx.SearchViews.dashboard(dataset, this.sessionContext.getSession()).toString()).build();
	}

	/** dq9: adds a widget: {@code {"title","kind":"COUNT|LIST|BREAKDOWN|DQ|PENDING","search":"<saved search id>","breakdownBy","width"}}. */
	@POST
	@Path("/dashboard/widgets")
	@Consumes(MediaType.APPLICATION_JSON)
	@Produces(MediaType.APPLICATION_JSON)
	public Response addWidget(final String pBody)
	{
		final Response refused = this.refused("POST /v1/dashboard/widgets");
		if (refused != null)
		{
			return refused;
		}
		final Adaptation dataset = this.catalogWith(CatalogPaths.DASHBOARD_WIDGET);
		if (dataset == null)
		{
			return CatalogResource.fail(404, this.t("rest.dashboard.none"));
		}
		try
		{
			final JsonNode in = CatalogResource.MAPPER.readTree(pBody == null ? "{}" : pBody);
			final String id = com.on.ebx.catalog.ebx.SearchViews.addWidget(dataset, this.sessionContext.getSession(), in.path("title").asText(null),
				in.path("kind").asText(null), in.path("search").asText(null), in.path("breakdownBy").asText(null), in.path("width").asText(null));
			return Response.status(201).entity(CatalogResource.MAPPER.createObjectNode().put("id", id).toString()).build();
		}
		catch (final java.io.IOException | IllegalArgumentException bad)
		{
			return CatalogResource.fail(400, bad.getMessage());
		}
		catch (final IllegalStateException failed)
		{
			return CatalogResource.fail(500, failed.getMessage());
		}
	}

	/** dq9: removes one of the caller's widgets. */
	@jakarta.ws.rs.DELETE
	@Path("/dashboard/widgets/{id}")
	public Response deleteWidget(@PathParam("id") final String pId)
	{
		final Response refused = this.refused("DELETE /v1/dashboard/widgets/{id}");
		if (refused != null)
		{
			return refused;
		}
		final Adaptation dataset = this.catalogWith(CatalogPaths.DASHBOARD_WIDGET);
		return dataset != null && com.on.ebx.catalog.ebx.SearchViews.deleteOwned(dataset, this.sessionContext.getSession(), CatalogPaths.DASHBOARD_WIDGET, pId)
			? Response.noContent().build() : CatalogResource.fail(404, this.t("rest.dashboard.notYours", String.valueOf(pId)));
	}

	private Adaptation catalogWith(final com.orchestranetworks.schema.Path pTable)
	{
		final Adaptation dataset = People.dataset(this.sessionContext.getRepository());
		return dataset == null || dataset.getSchemaNode().getNode(pTable) == null ? null : dataset;
	}

	private static Response fail(final int pStatus, final String pMessage)
	{
		final ObjectNode out = CatalogResource.MAPPER.createObjectNode();
		out.put("error", pMessage);
		return Response.status(pStatus).entity(out.toString()).build();
	}
}
