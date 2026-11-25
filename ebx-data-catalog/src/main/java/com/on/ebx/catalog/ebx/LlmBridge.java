package com.on.ebx.catalog.ebx;

import java.io.IOException;
import java.util.Locale;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.orchestranetworks.service.Session;

/**
 * Audit D-18 (wave 11): the language-model call made by ebx-connectors through its contract ({@link ConnectorsContractClient},
 * operation {@code llm.ask}) instead of the catalog's own client. The passes then neither read nor decrypt the connector's
 * key and open no connection themselves: Connectors calls the model with its own client, stored key and outbound rules.
 * <p>
 * {@code -Debx.catalog.llm.via}: {@code auto} (default) uses the contract when ebx-connectors offers a compatible one and
 * the catalog's own client otherwise (an older ebx-connectors); {@code connectors} uses the contract only (a pass then
 * fails with a clear message when it is not offered); {@code direct} keeps the catalog's own client.
 * <p>
 * What the contract is asked is what the catalog's own client sends: an answer of at least {@code ebx.catalog.llm.maxTokens}
 * (4096) tokens or the connector's {@code maxTokens} property when larger, a JSON answer (every pass parses one), and the
 * catalog's read timeout {@code ebx.catalog.llm.timeoutMs} (120000). The person's session goes with the call: Connectors
 * asks its right RUN of whoever asks the model (the module's system session for the automatic pass), and a refusal names it.
 * <p>
 * Wave 12: an ebx-connectors after contract 1.0.0 caps an answer at the connection's own {@code maxTokens} (often 1024),
 * lists that value in {@code llm.connectors} and says {@code capped} / {@code maxTokensApplied} in the answer. A pass then
 * refuses before any call when the connection allows less than it needs ({@link #roomProblem}), and an answer cut at a
 * lower cap reads the same way ({@link #cappedProblem}): both name the connection and the value to set. Without these fields
 * (contract 1.0.0) nothing changes. With no connection chosen in the catalog, the default one of ebx-connectors is used
 * ({@link #pick}, field {@code default} of {@code llm.connectors}).
 */
final class LlmBridge
{
	static final String PROPERTY = "ebx.catalog.llm.via";

	private LlmBridge()
	{
	}

	/** {@code -Debx.catalog.llm.via}: auto (default), connectors or direct. */
	static ConnectorsContractClient.Via via()
	{
		return ConnectorsContractClient.Via.parse(System.getProperty(LlmBridge.PROPERTY, "auto"), "direct");
	}

	/** True when the passes call the model through the contract now. */
	static boolean enabled()
	{
		return ConnectorsContractClient.route(LlmBridge.via());
	}

	/** The parameters of {@code llm.ask}, bounded as the contract accepts them. Pure. */
	static ObjectNode askParams(final String pConnector, final String pSystem, final String pPrompt, final int pMaxTokens, final int pTimeoutMs)
	{
		final ObjectNode params = ConnectorsContractClient.MAPPER.createObjectNode();
		if (pConnector != null && !pConnector.trim().isEmpty())
		{
			params.put("connector", pConnector.trim());
		}
		if (pSystem != null)
		{
			params.put("system", pSystem);
		}
		params.put("prompt", pPrompt == null ? "" : pPrompt);
		params.put("maxTokens", Math.max(1, Math.min(65536, pMaxTokens)));
		// every pass of the catalog parses a JSON answer
		params.put("json", true);
		params.put("timeoutMs", Math.max(1000, Math.min(600000, pTimeoutMs)));
		return params;
	}

	/** The text of an {@code llm.ask} result; a Refusal when the answer was cut at maxTokens or carries no text. Pure. */
	static String text(final JsonNode pResult, final int pMaxTokens) throws ConnectorsContractClient.Refusal
	{
		if (pResult.path("truncated").asBoolean(false))
		{
			throw new ConnectorsContractClient.Refusal(ConnectorsContractClient.TRUNCATED, "llm.ask", "the model stopped at " + pMaxTokens
				+ " tokens: lower ebx.catalog.llm.batchSize (fewer columns per call) or raise ebx.catalog.llm.maxTokens");
		}
		final JsonNode text = pResult.path("text");
		if (!text.isTextual())
		{
			throw new ConnectorsContractClient.Refusal("LLM_FAILED", "llm.ask", "ebx-connectors returned no text from the model");
		}
		return text.asText();
	}

	/** One call of the model through the contract, as the given session; an IOException with the reason in the session's language. */
	static String ask(final Session pSession, final String pConnector, final String pSystem, final String pPrompt, final int pMaxTokens, final int pTimeoutMs)
		throws IOException
	{
		final ObjectNode params = LlmBridge.askParams(pConnector, pSystem, pPrompt, pMaxTokens, pTimeoutMs);
		try
		{
			final JsonNode result = ConnectorsContractClient.call(pSession, "llm.ask", params);
			// wave 12: cut at the connection's own cap, below what was asked: the person must raise it, not the batch size
			final String capped = LlmBridge.cappedProblem(result, pConnector, params.path("maxTokens").asInt(), ConnectorsContractClient.locale(pSession));
			if (capped != null)
			{
				throw new IOException(capped);
			}
			return LlmBridge.text(result, params.path("maxTokens").asInt());
		}
		catch (final ConnectorsContractClient.Refusal ex)
		{
			throw new IOException(ConnectorsContractClient.message(ex, "llm.ask", ConnectorsContractClient.locale(pSession)));
		}
	}

	/**
	 * The {@code llm} connector {@code pId} as {@code llm.connectors} lists it ({@code id, label, provider, model, active,
	 * secretSet, usable, problem}); an IllegalStateException with the reason when it is not listed or cannot be used.
	 */
	static JsonNode connector(final Session pSession, final String pId)
	{
		final JsonNode listed;
		try
		{
			listed = ConnectorsContractClient.call(pSession, "llm.connectors", null);
		}
		catch (final ConnectorsContractClient.Refusal ex)
		{
			throw new IllegalStateException(ConnectorsContractClient.message(ex, "llm.connectors", ConnectorsContractClient.locale(pSession)));
		}
		return LlmBridge.pick(listed, pId);
	}

	/**
	 * The connector of that id in an {@code llm.connectors} result, or with an empty id the default one ebx-connectors names
	 * ({@code default}); IllegalStateException when absent or unusable. Pure.
	 */
	static JsonNode pick(final JsonNode pListed, final String pId)
	{
		String id = pId == null ? "" : pId.trim();
		if (id.isEmpty())
		{
			// no connection chosen in the catalog's Tagging settings: ebx-connectors' own default (wave 12)
			final JsonNode chosen = pListed.path("default");
			if (!chosen.isTextual() || chosen.asText().trim().isEmpty())
			{
				final String problem = pListed.path("defaultProblem").asText("");
				throw new IllegalStateException("no language-model connector chosen in Tagging settings, and ebx-connectors has no default one"
					+ (problem.isEmpty() ? "" : ": " + problem));
			}
			id = chosen.asText().trim();
		}
		for (final JsonNode item : pListed.path("connectors"))
		{
			if (id.equals(item.path("id").asText()))
			{
				if (!item.path("usable").asBoolean(false))
				{
					final String problem = item.path("problem").asText("");
					throw new IllegalStateException("connector " + id + " cannot be used: "
						+ (!problem.isEmpty() ? problem : !item.path("active").asBoolean(true) ? "it is inactive" : "its key is not set (enter it in the connector record of Connectors)"));
				}
				return item;
			}
		}
		throw new IllegalStateException("no llm connector '" + id + "' in ebx-connectors");
	}

	/**
	 * The most a connection answers, as {@code llm.connectors} lists it (field {@code maxTokens}, ebx-connectors after contract
	 * 1.0.0); -1 when it is not given, as with contract 1.0.0. Pure.
	 */
	static int connectionMaxTokens(final JsonNode pConnector)
	{
		final JsonNode value = pConnector == null ? null : pConnector.get("maxTokens");
		return value != null && value.isIntegralNumber() && value.asInt() > 0 ? value.asInt() : -1;
	}

	/**
	 * Why a pass cannot run on that connection, in that language: it answers at most {@code pConnectionMax} tokens and the
	 * pass needs {@code pNeeded}. Null when it has room, or when ebx-connectors does not say ({@code pConnectionMax} &lt; 1). Pure.
	 */
	static String roomProblem(final String pConnector, final int pConnectionMax, final int pNeeded, final Locale pLocale)
	{
		if (pConnectionMax < 1 || pConnectionMax >= pNeeded)
		{
			return null;
		}
		return LlmBridge.say(pLocale, "llm.maxTokens.tooLow", LlmBridge.say(pLocale, "connectors.contract.action.llm.ask"), pConnector,
			String.valueOf(pConnectionMax), String.valueOf(pNeeded));
	}

	/**
	 * Why an {@code llm.ask} answer is unusable because ebx-connectors capped it below what was asked ({@code capped}) and it
	 * was cut there ({@code truncated}), in that language; null otherwise (an answer that fits under a lower cap is fine, and
	 * a contract 1.0.0 answer has no {@code capped}). Pure.
	 */
	static String cappedProblem(final JsonNode pResult, final String pConnector, final int pAsked, final Locale pLocale)
	{
		if (pResult == null || !pResult.path("capped").asBoolean(false) || !pResult.path("truncated").asBoolean(false))
		{
			return null;
		}
		final String named = pResult.path("connector").asText("").trim();
		final String connector = !named.isEmpty() ? named : pConnector == null || pConnector.trim().isEmpty() ? "?" : pConnector.trim();
		final int applied = pResult.path("maxTokensApplied").asInt(0);
		return LlmBridge.say(pLocale, "llm.maxTokens.capped", LlmBridge.say(pLocale, "connectors.contract.action.llm.ask"), connector,
			applied > 0 ? String.valueOf(applied) : "?", String.valueOf(pAsked));
	}

	private static String say(final Locale pLocale, final String pKey, final Object... pArgs)
	{
		return com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, pLocale, pKey, pArgs);
	}
}
