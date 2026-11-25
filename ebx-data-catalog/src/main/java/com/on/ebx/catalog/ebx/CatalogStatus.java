package com.on.ebx.catalog.ebx;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.CatalogVersion;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.onwbp.adaptation.RequestSortCriteria;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.schema.Path;

/**
 * The answer of {@code GET /rest/v1/status} (audit D-32): what an operator or a monitoring probe needs to know
 * about the module without reading a log. Read only, bounded (the pending suggestions are counted up to
 * {@link #COUNT_CAP}, the last event is one sorted row), no secret and no business value: states, counts and one date.
 */
public final class CatalogStatus
{
	private CatalogStatus()
	{
	}

	/** A pending-suggestion count stops here; the answer then says {@code capped}. */
	static final int COUNT_CAP = 1000;

	private static final ObjectMapper MAPPER = new ObjectMapper();

	public static ObjectNode build(final Repository pRepository)
	{
		final ObjectNode out = CatalogStatus.MAPPER.createObjectNode();
		final String state = CatalogInstaller.datasetState(pRepository);
		out.put("module", CatalogPaths.MODULE_NAME);
		out.set("version", CatalogStatus.version());
		out.put("contractVersion", CatalogPaths.CONTRACT_VERSION);
		out.put("dataset", CatalogPaths.DATASPACE + "/" + CatalogPaths.DATASET);
		out.put("datasetState", state);
		out.put("datasetPresent", "VERIFIED".equals(state));
		out.put("installerCompleted", CatalogInstaller.installed());
		final ObjectNode work = out.putObject("backgroundWork");
		work.put("tagReviews", TagReviews.WORK.state());
		work.put("languageModelTagging", LlmTagging.WORK.state());
		work.put("retention", Retention.WORK.state());
		// audit D-24: language-model jobs started by a screen or by a route with async=true, waiting or running
		work.put("languageModelJobs", CatalogJobs.active());
		out.put("retentionEnabled", Retention.enabled());
		// audit D3-12: the cookie-only tolerance of POST /openlineage (closed unless a property names an end date)
		final ObjectNode csrf = out.putObject("csrfOpenLineageCookieOnly");
		final java.util.Map<String, Object> tolerance = com.on.ebx.catalog.rest.CsrfGuard.toleranceState();
		csrf.put("open", (Boolean) tolerance.get("open"));
		if (tolerance.get("until") == null) csrf.putNull("until");
		else csrf.put("until", (String) tolerance.get("until"));
		csrf.put("property", (String) tolerance.get("property"));
		// audit X3-08: the bounds with which the module reads JSON (its own, then Jackson's), and the Jackson that is loaded
		out.set("jsonReadLimits", JsonReadBounds.describe());
		// audit D3-13: what env: and file: secret references may read on the catalog's direct language-model path
		SecretReferences.status(out.putObject("secretReferences"));
		// audit D-18: what the installed ebx-connectors offers the catalog, feature by feature (a missing table or field turns one off)
		final ObjectNode connectors = out.putObject("connectors");
		connectors.put("installed", ConnectorsContract.installed(pRepository) != null);
		final ObjectNode features = connectors.putObject("features");
		for (final ConnectorsContract.Feature feature : ConnectorsContract.Feature.values())
		{
			final java.util.List<String> missing = ConnectorsContract.missing(pRepository, feature);
			if (missing.isEmpty())
			{
				features.put(feature.name(), ConnectorsContract.installed(pRepository) != null ? "available" : "off");
			}
			else
			{
				final com.fasterxml.jackson.databind.node.ArrayNode list = features.putObject(feature.name()).put("state", "off").putArray("missing");
				for (final String item : missing) list.add(item);
			}
		}
		// audit D-18 (wave 11): the versioned contract of ebx-connectors, and the route each feature takes now
		CatalogStatus.contract(connectors.putObject("contract"), ConnectorsContractClient.state(), LlmBridge.via(), CatalogFlows.via());
		final Adaptation dataset = CatalogInstaller.dataset(pRepository);
		if (dataset != null)
		{
			final ObjectNode pending = out.putObject("pendingSuggestions");
			CatalogStatus.pending(pending, "tags", dataset, CatalogPaths.TAG_SUGGESTION, CatalogPaths.TagSuggestion.STATUS);
			CatalogStatus.pending(pending, "terms", dataset, CatalogPaths.TERM_SUGGESTION, CatalogPaths.TermSuggestion.STATUS);
			final Date last = CatalogStatus.lastRunEvent(dataset);
			if (last == null) out.putNull("lastRunEventAt");
			else out.put("lastRunEventAt", CatalogStatus.iso(last));
		}
		return out;
	}

	/**
	 * {@code {name, needed, state (compatible | absent | incompatible), offered, reason?, languageModel {via, route}, flows {via,
	 * route}}}: {@code via} is the property's value (auto, connectors, direct or tables), {@code route} what is used now
	 * ({@code contract}, {@code direct}, {@code tables}). Pure.
	 */
	static void contract(final ObjectNode pOut, final ConnectorsContractClient.State pState, final ConnectorsContractClient.Via pLlm,
		final ConnectorsContractClient.Via pFlows)
	{
		pOut.put("name", ConnectorsContractClient.NAME);
		pOut.put("needed", ConnectorsContractClient.WRITTEN_FOR);
		pOut.put("state", pState.state());
		if (pState.version() == null) pOut.putNull("offered");
		else pOut.put("offered", pState.version());
		if (pState.reason() != null) pOut.put("reason", pState.reason());
		final boolean usable = pState.usable();
		final ObjectNode llm = pOut.putObject("languageModel");
		llm.put("via", pLlm.property("direct"));
		llm.put("route", pLlm == ConnectorsContractClient.Via.CONTRACT || pLlm == ConnectorsContractClient.Via.AUTO && usable ? "contract" : "direct");
		final ObjectNode flows = pOut.putObject("flows");
		flows.put("via", pFlows.property("tables"));
		flows.put("route", pFlows == ConnectorsContractClient.Via.CONTRACT || pFlows == ConnectorsContractClient.Via.AUTO && usable ? "contract" : "tables");
	}

	/** {@code {version, commit, buildTime}} of this build (audit D-16); {@code "unknown"} for a build that was not stamped. */
	static ObjectNode version()
	{
		return CatalogStatus.version(CatalogVersion.current());
	}

	/**
	 * As {@link #version()} for a given stamp. {@code fromModifiedTree} (audit D3-02, 1.4.2) is true when the build was made from a tree with
	 * uncommitted changes: the commit named here is then NOT what is installed, and a delivery package is never built that way.
	 */
	static ObjectNode version(final CatalogVersion pCurrent)
	{
		final ObjectNode node = CatalogStatus.MAPPER.createObjectNode();
		node.put("version", pCurrent.version());
		node.put("commit", pCurrent.commit());
		node.put("buildTime", pCurrent.buildTime());
		node.put("fromModifiedTree", pCurrent.fromModifiedTree());
		return node;
	}

	/** {@code {count, capped}} of the PENDING rows of a table; absent from the answer when the loaded model has not the table. */
	private static void pending(final ObjectNode pOut, final String pName, final Adaptation pDataset, final Path pTable, final Path pStatus)
	{
		if (pDataset.getSchemaNode().getNode(pTable) == null)
		{
			return;
		}
		final Request request = pDataset.getTable(pTable).createRequest();
		request.setXPathFilter(pStatus.format() + "='PENDING'");
		int counted = 0;
		final RequestResult rows = request.execute();
		try
		{
			while (counted <= CatalogStatus.COUNT_CAP && rows.nextAdaptation() != null)
			{
				counted++;
			}
		}
		finally
		{
			rows.close();
		}
		final ObjectNode node = pOut.putObject(pName);
		node.put("count", Math.min(counted, CatalogStatus.COUNT_CAP));
		node.put("capped", counted > CatalogStatus.COUNT_CAP);
	}

	/**
	 * Newest date a run carries, whichever producer wrote it: an OpenLineage event stores its event time as the start or the
	 * end of its run, so the answer is the newest of the two. Null when there is no run (or the table is not in the loaded model).
	 */
	private static Date lastRunEvent(final Adaptation pDataset)
	{
		if (pDataset.getSchemaNode().getNode(CatalogPaths.RUN) == null)
		{
			return null;
		}
		return CatalogStatus.newest(CatalogStatus.top(pDataset, CatalogPaths.Run.ENDED_AT), CatalogStatus.top(pDataset, CatalogPaths.Run.STARTED_AT));
	}

	private static Date top(final Adaptation pDataset, final Path pDateField)
	{
		final Request request = pDataset.getTable(CatalogPaths.RUN).createRequest();
		request.setXPathFilter("osd:is-not-null(" + pDateField.format() + ")");
		request.setSortCriteria(new RequestSortCriteria().add(pDateField, false));
		final RequestResult rows = request.execute();
		try
		{
			final Adaptation first = rows.nextAdaptation();
			return first == null ? null : (Date) first.get(pDateField);
		}
		finally
		{
			rows.close();
		}
	}

	/** The later of two dates, either of which may be null. Pure. */
	static Date newest(final Date pA, final Date pB)
	{
		return pA == null ? pB : pB == null ? pA : pA.after(pB) ? pA : pB;
	}

	/** {@code yyyy-MM-dd'T'HH:mm:ss}, never {@code LocalDateTime.toString()} (it drops zero seconds). */
	static String iso(final Date pDate)
	{
		return new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ENGLISH).format(pDate);
	}
}
