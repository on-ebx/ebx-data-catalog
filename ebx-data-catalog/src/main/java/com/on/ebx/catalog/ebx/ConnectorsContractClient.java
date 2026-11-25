package com.on.ebx.catalog.ebx;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import javax.management.InstanceNotFoundException;
import javax.management.MBeanServer;
import javax.management.ObjectName;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.orchestranetworks.service.LoggingCategory;
import com.orchestranetworks.service.Session;

/**
 * Audit D-18 (wave 11): the versioned contract ebx-connectors offers its sibling modules ({@value #NAME}), as seen from the
 * catalog, in one place. ebx-connectors registers the platform MBean {@value #MBEAN} when it starts: attributes
 * {@code ContractName} and {@code ContractVersion}, operation {@code handle(Object session, String message)} taking one
 * JSON-RPC 2.0 request as text and the caller's {@link Session}. JDK types only, so no class of ebx-connectors is shared
 * (each module has its own class loader). Its reference is ebx-connectors' {@code docs/CONTRACT.md}.
 * <ul>
 * <li>{@link #state()}: whether the contract is offered and compatible (same name, same major version, minor.patch at least
 * {@value #WRITTEN_FOR}); read at each use, because ebx-connectors may start after the catalog or be redeployed.</li>
 * <li>{@link #observe(LoggingCategory)}: one log line when that state changes (INFO compatible, WARN otherwise), at startup
 * and at the first use that sees another state.</li>
 * <li>{@link #call}: one operation, its {@code result}, or a {@link Refusal} carrying the contract's typed error.</li>
 * <li>{@link #message}: a refusal in the user's language, naming the Connectors right an {@code ACCESS_DENIED} lacks.</li>
 * </ul>
 * The features choose between the contract and their older path (reading and writing the Connectors tables, calling the
 * model directly) with a property each: {@code ebx.catalog.llm.via} ({@link LlmBridge}) and {@code ebx.catalog.flows.via}
 * ({@link CatalogFlows}), both {@code auto} by default ({@link Via}).
 */
public final class ConnectorsContractClient
{
	static final String MBEAN = "com.on.ebx.connectors:type=Contract";
	static final String NAME = "ebx-connectors.sibling";
	/** The contract version this catalog was written for. */
	static final String WRITTEN_FOR = "1.0.0";

	static final ObjectMapper MAPPER = new ObjectMapper();

	/** The typed errors of the contract (error.data.type); anything else reads as {@code OPERATION_FAILED}. */
	static final Set<String> TYPES = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList("INVALID_ARGUMENT", "SESSION_REQUIRED", "DISABLED",
		"ACCESS_DENIED", "NOT_FOUND", "AMBIGUOUS_KEY", "CONNECTOR_UNUSABLE", "NO_DEFAULT_LLM", "NOT_LLM", "LLM_FAILED", "TIMEOUT", "OPERATION_FAILED",
		"INTERNAL", "UNKNOWN_OPERATION", "INVALID_REQUEST")));
	/** Types raised on this side: the MBean is not there, its version does not fit, the model's answer was cut. */
	static final String ABSENT = "ABSENT";
	static final String INCOMPATIBLE = "INCOMPATIBLE";
	static final String TRUNCATED = "TRUNCATED";

	/** The Connectors right each operation asks (docs/CONTRACT.md of ebx-connectors). */
	static final Map<String, String> RIGHTS;
	static
	{
		final Map<String, String> rights = new HashMap<String, String>();
		rights.put("contract.describe", "NONE");
		rights.put("llm.connectors", "READ");
		rights.put("llm.ask", "RUN");
		rights.put("flows.get", "READ");
		rights.put("flows.put", "MANAGE");
		rights.put("flows.delete", "MANAGE");
		rights.put("flows.run", "RUN");
		RIGHTS = Collections.unmodifiableMap(rights);
	}

	private ConnectorsContractClient()
	{
	}

	/** What a {@code ebx.catalog.*.via} property asks. */
	public enum Via
	{
		/** the contract when ebx-connectors offers a compatible one, else the older path (the default) */
		AUTO,
		/** the contract only: a feature fails with a clear message when it is not offered */
		CONTRACT,
		/** the older path only (tables read and written as data, the model called by the catalog itself) */
		LEGACY;

		/** {@code auto}, {@code connectors}, or the name of the older path ({@code direct}, {@code tables}); anything else is AUTO. Pure. */
		static Via parse(final String pValue, final String pLegacyName)
		{
			final String value = pValue == null ? "" : pValue.trim().toLowerCase(Locale.ENGLISH);
			if ("connectors".equals(value) || "contract".equals(value))
			{
				return CONTRACT;
			}
			return value.equals(pLegacyName) ? LEGACY : AUTO;
		}

		/** The property value this choice reads as: {@code auto}, {@code connectors} or the older path's name. Pure. */
		String property(final String pLegacyName)
		{
			return this == CONTRACT ? "connectors" : this == LEGACY ? pLegacyName : "auto";
		}
	}

	/** A refusal of the contract, or of this side: {@code type} is error.data.type, {@link #ABSENT}, {@link #INCOMPATIBLE} or {@link #TRUNCATED}. */
	public static final class Refusal extends Exception
	{
		private static final long serialVersionUID = 1L;
		final String type;
		final String operation;

		Refusal(final String pType, final String pOperation, final String pMessage)
		{
			super(pMessage);
			this.type = pType;
			this.operation = pOperation;
		}

		public String type()
		{
			return this.type;
		}

		public String operation()
		{
			return this.operation;
		}
	}

	/** Whether the contract is usable, and what was found. */
	public static final class State
	{
		/** {@code compatible}, {@code absent} or {@code incompatible} */
		final String state;
		final String name;
		final String version;
		final String reason;

		State(final String pState, final String pName, final String pVersion, final String pReason)
		{
			this.state = pState;
			this.name = pName;
			this.version = pVersion;
			this.reason = pReason;
		}

		public boolean usable()
		{
			return "compatible".equals(this.state);
		}

		public String state()
		{
			return this.state;
		}

		public String version()
		{
			return this.version;
		}

		/** Why it is not usable (English, for a log or the status route); null when usable. */
		public String reason()
		{
			return this.reason;
		}
	}

	/**
	 * Same major version, and minor.patch at least the needed ones; anything but three numbers is incompatible. Pure; the
	 * same rule as ebx-connectors' {@code ContractCatalog.compatible}.
	 */
	static boolean compatible(final String pOffered, final String pNeeded)
	{
		final int[] offered = ConnectorsContractClient.version(pOffered);
		final int[] needed = ConnectorsContractClient.version(pNeeded);
		if (offered == null || needed == null || offered[0] != needed[0])
		{
			return false;
		}
		return offered[1] > needed[1] || offered[1] == needed[1] && offered[2] >= needed[2];
	}

	private static int[] version(final String pVersion)
	{
		final String[] parts = pVersion == null ? new String[0] : pVersion.trim().split("\\.");
		if (parts.length != 3)
		{
			return null;
		}
		final int[] out = new int[3];
		try
		{
			for (int i = 0; i < 3; i++)
			{
				out[i] = Integer.parseInt(parts[i]);
				if (out[i] < 0)
				{
					return null;
				}
			}
		}
		catch (final NumberFormatException ex)
		{
			return null;
		}
		return out;
	}

	private static MBeanServer server()
	{
		return ManagementFactory.getPlatformMBeanServer();
	}

	/** The contract as offered right now. Never throws. */
	public static State state()
	{
		try
		{
			final ObjectName name = new ObjectName(ConnectorsContractClient.MBEAN);
			final String offeredName = String.valueOf(ConnectorsContractClient.server().getAttribute(name, "ContractName"));
			final String version = String.valueOf(ConnectorsContractClient.server().getAttribute(name, "ContractVersion"));
			if (!ConnectorsContractClient.NAME.equals(offeredName))
			{
				return new State("incompatible", offeredName, version, "ebx-connectors offers the contract '" + offeredName + "', the catalog needs '"
					+ ConnectorsContractClient.NAME + "'");
			}
			if (!ConnectorsContractClient.compatible(version, ConnectorsContractClient.WRITTEN_FOR))
			{
				return new State("incompatible", offeredName, version, "ebx-connectors offers contract " + version + ", the catalog needs "
					+ ConnectorsContractClient.WRITTEN_FOR + " (same major version, at least this minor.patch)");
			}
			return new State("compatible", offeredName, version, null);
		}
		catch (final InstanceNotFoundException ex)
		{
			return new State("absent", null, null, "ebx-connectors does not offer its contract (no " + ConnectorsContractClient.MBEAN
				+ "): it is not started, or older than the contract");
		}
		catch (final Exception ex)
		{
			return new State("incompatible", null, null, "the ebx-connectors contract cannot be read: " + ex);
		}
	}

	/** True when the feature uses the contract: CONTRACT always, AUTO when it is usable, LEGACY never. Pure but for {@link #state()}. */
	static boolean route(final Via pVia)
	{
		if (pVia == Via.LEGACY)
		{
			return false;
		}
		// a change of state (ebx-connectors started, stopped, upgraded) is logged at the first use that sees it
		ConnectorsContractClient.observe(null);
		return pVia == Via.CONTRACT || ConnectorsContractClient.state().usable();
	}

	/** The state last logged by {@link #observe}; guarded by the class. */
	private static String observed;
	/** The module's log, kept by {@link #observe} for the uses that have none at hand. */
	private static volatile LoggingCategory log;

	/** Logs the contract's state when it differs from the one logged last (INFO usable, WARN otherwise). Never throws. */
	public static void observe(final LoggingCategory pLog)
	{
		if (pLog != null)
		{
			ConnectorsContractClient.log = pLog;
		}
		final LoggingCategory target = pLog != null ? pLog : ConnectorsContractClient.log;
		final State state = ConnectorsContractClient.state();
		final String key = state.state + "|" + state.version;
		synchronized (ConnectorsContractClient.class)
		{
			if (key.equals(ConnectorsContractClient.observed))
			{
				return;
			}
			ConnectorsContractClient.observed = key;
		}
		if (target == null)
		{
			return;
		}
		try
		{
			final String routes = " (-D" + LlmBridge.PROPERTY + "=" + LlmBridge.via().property("direct") + ", -D" + CatalogFlows.VIA_PROPERTY + "="
				+ CatalogFlows.via().property("tables") + ")";
			if (state.usable())
			{
				target.info("[data-catalog] ebx-connectors contract " + ConnectorsContractClient.NAME + " " + state.version
					+ " offered: the language-model passes and the flows go through it" + routes);
			}
			else
			{
				target.warn("[data-catalog] ebx-connectors contract not usable: " + state.reason
					+ ". With 'auto' the catalog falls back to reading and writing the Connectors tables and calling the model itself;"
					+ " with 'connectors' those features refuse" + routes);
			}
		}
		catch (final RuntimeException ex)
		{
			// a log line is never worth a failure
		}
	}

	/** One operation; its {@code result}, or a Refusal. */
	static JsonNode call(final Session pSession, final String pOperation, final ObjectNode pParams) throws Refusal
	{
		final ObjectNode request = ConnectorsContractClient.MAPPER.createObjectNode();
		request.put("jsonrpc", "2.0");
		request.put("id", 1);
		request.put("method", pOperation);
		request.set("params", pParams == null ? ConnectorsContractClient.MAPPER.createObjectNode() : pParams);
		final State state = ConnectorsContractClient.state();
		if (!state.usable())
		{
			ConnectorsContractClient.observe(null);
			throw new Refusal("absent".equals(state.state) ? ConnectorsContractClient.ABSENT : ConnectorsContractClient.INCOMPATIBLE, pOperation, state.reason);
		}
		final Object text;
		try
		{
			text = ConnectorsContractClient.server().invoke(new ObjectName(ConnectorsContractClient.MBEAN), "handle", new Object[] { pSession, request.toString() },
				new String[] { "java.lang.Object", "java.lang.String" });
		}
		catch (final InstanceNotFoundException ex)
		{
			throw new Refusal(ConnectorsContractClient.ABSENT, pOperation, "ebx-connectors stopped during the call");
		}
		catch (final Exception ex)
		{
			throw new Refusal("INTERNAL", pOperation, "the ebx-connectors contract call failed: " + ex);
		}
		return ConnectorsContractClient.result(pOperation, text == null ? null : String.valueOf(text));
	}

	/** The result of an answer, or the Refusal its error carries. Pure. */
	static JsonNode result(final String pOperation, final String pAnswer) throws Refusal
	{
		final JsonNode answer;
		try
		{
			answer = pAnswer == null || pAnswer.trim().isEmpty() ? null : ConnectorsContractClient.MAPPER.readTree(pAnswer);
		}
		catch (final java.io.IOException ex)
		{
			throw new Refusal("INTERNAL", pOperation, "ebx-connectors answered something that is not JSON");
		}
		if (answer == null || !answer.isObject())
		{
			throw new Refusal("INTERNAL", pOperation, "ebx-connectors gave no answer");
		}
		if (answer.has("error"))
		{
			final JsonNode error = answer.path("error");
			throw new Refusal(ConnectorsContractClient.type(error.path("data").path("type").asText("")), pOperation, error.path("message").asText("refused"));
		}
		if (!answer.has("result"))
		{
			throw new Refusal("INTERNAL", pOperation, "ebx-connectors answered without a result");
		}
		return answer.path("result");
	}

	/** A typed error as this side reads it: {@code RIGHTS} is the brief's name of ACCESS_DENIED; an unknown type is OPERATION_FAILED. Pure. */
	static String type(final String pType)
	{
		final String type = pType == null ? "" : pType.trim().toUpperCase(Locale.ENGLISH);
		if ("RIGHTS".equals(type))
		{
			return "ACCESS_DENIED";
		}
		return ConnectorsContractClient.TYPES.contains(type) ? type : "OPERATION_FAILED";
	}

	/** The Connectors right an operation asks: NONE, READ, RUN or MANAGE. */
	static String right(final String pOperation)
	{
		final String right = ConnectorsContractClient.RIGHTS.get(pOperation);
		return right == null ? "MANAGE" : right;
	}

	/**
	 * A refusal in the user's language. {@code pAction} is what the catalog was doing, as an operation name
	 * ({@code llm.ask}, {@code flows.put}, {@code flows.run}...): its label, and for an {@code ACCESS_DENIED} the right it
	 * needs, which is the right of the action rather than of the call refused (reading a flow before writing it needs READ,
	 * the task MANAGE).
	 */
	public static String message(final Refusal pRefusal, final String pAction, final Locale pLocale)
	{
		final String action = pAction == null ? pRefusal.operation : pAction;
		final String what = ConnectorsContractClient.text(pLocale, "connectors.contract.action." + action);
		final String detail = pRefusal.getMessage() == null ? "" : pRefusal.getMessage();
		if ("ACCESS_DENIED".equals(pRefusal.type))
		{
			final String right = ConnectorsContractClient.right(action);
			return ConnectorsContractClient.text(pLocale, "connectors.contract.refused.ACCESS_DENIED", what, right,
				ConnectorsContractClient.text(pLocale, "connectors.contract.right." + right));
		}
		final String key = "connectors.contract.refused." + pRefusal.type;
		final String specific = ConnectorsContractClient.text(pLocale, key, what, pRefusal.type, detail);
		return key.equals(specific) ? ConnectorsContractClient.text(pLocale, "connectors.contract.refused", what, pRefusal.type, detail) : specific;
	}

	private static String text(final Locale pLocale, final String pKey, final Object... pArgs)
	{
		return com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, pLocale, pKey, pArgs);
	}

	/** The locale of a session for a message; English without one. */
	static Locale locale(final Session pSession)
	{
		try
		{
			final Locale locale = pSession == null ? null : pSession.getLocale();
			return locale == null ? Locale.ENGLISH : locale;
		}
		catch (final RuntimeException ex)
		{
			return Locale.ENGLISH;
		}
	}
}
