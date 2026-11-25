package com.on.ebx.catalog.ebx;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.management.ObjectName;
import javax.management.StandardMBean;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.orchestranetworks.service.Session;

/**
 * Audit D-18 (wave 11): the catalog's side of ebx-connectors' contract {@code ebx-connectors.sibling}, offline, against a
 * fake {@code com.on.ebx.connectors:type=Contract} registered in this JVM's platform MBean server: contract absent,
 * present, of another major version, and refusing; the language-model passes through {@code llm.ask} (no key read), the
 * flows through {@code flows.get} / {@code flows.put} (same labels, edits idempotent), and the messages naming the
 * Connectors right a refusal lacks. Wave 12: a connection whose own {@code maxTokens} is below what a pass needs is refused
 * before any {@code llm.ask}, an answer capped and cut there says the value to set, a contract 1.0.0 without these fields
 * behaves as before, and an empty connector choice takes the default connection of ebx-connectors.
 */
public final class ConnectorsContractClientTest
{
	/** The interface of the fake contract: what ebx-connectors' InJvmContractMBean exposes. */
	public interface Contract
	{
		String getContractName();

		String getContractVersion();

		String describe();

		String handle(Object pSession, String pMessage);
	}

	/** Answers a request (method, params, session) with a JSON-RPC answer text. */
	interface Answers
	{
		String answer(String pMethod, JsonNode pParams, Object pSession) throws Exception;
	}

	public static final class FakeContract implements Contract
	{
		final String name;
		final String version;
		Answers answers;
		final List<JsonNode> requests = new ArrayList<JsonNode>();
		final List<Object> sessions = new ArrayList<Object>();

		FakeContract(final String pName, final String pVersion, final Answers pAnswers)
		{
			this.name = pName;
			this.version = pVersion;
			this.answers = pAnswers;
		}

		@Override
		public String getContractName()
		{
			return this.name;
		}

		@Override
		public String getContractVersion()
		{
			return this.version;
		}

		@Override
		public String describe()
		{
			return "{}";
		}

		@Override
		public String handle(final Object pSession, final String pMessage)
		{
			try
			{
				final JsonNode request = ConnectorsContractClient.MAPPER.readTree(pMessage);
				this.requests.add(request);
				this.sessions.add(pSession);
				return this.answers.answer(request.path("method").asText(), request.path("params"), pSession);
			}
			catch (final Exception ex)
			{
				throw new IllegalStateException(ex);
			}
		}

		List<JsonNode> calls(final String pMethod)
		{
			final List<JsonNode> out = new ArrayList<JsonNode>();
			for (final JsonNode request : this.requests)
			{
				if (pMethod.equals(request.path("method").asText()))
				{
					out.add(request.path("params"));
				}
			}
			return out;
		}
	}

	static String result(final String pJson)
	{
		return "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":" + pJson + "}";
	}

	static String error(final String pType, final String pMessage)
	{
		return "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32003,\"message\":\"" + pMessage + "\",\"data\":{\"type\":\"" + pType
			+ "\",\"contract\":\"ebx-connectors.sibling\",\"version\":\"1.0.0\"}}}";
	}

	static void register(final FakeContract pContract) throws Exception
	{
		ConnectorsContractClientTest.unregister();
		ManagementFactory.getPlatformMBeanServer().registerMBean(new StandardMBean(pContract, Contract.class), new ObjectName(ConnectorsContractClient.MBEAN));
	}

	static void unregister() throws Exception
	{
		final ObjectName name = new ObjectName(ConnectorsContractClient.MBEAN);
		if (ManagementFactory.getPlatformMBeanServer().isRegistered(name))
		{
			ManagementFactory.getPlatformMBeanServer().unregisterMBean(name);
		}
	}

	/** A session object: the contract carries it as an Object; only its locale is read here. */
	static Session session(final Locale pLocale)
	{
		return (Session) java.lang.reflect.Proxy.newProxyInstance(Session.class.getClassLoader(), new Class<?>[] { Session.class }, (pProxy, pMethod, pArgs) -> {
			if ("getLocale".equals(pMethod.getName()))
			{
				return pLocale;
			}
			if ("toString".equals(pMethod.getName()))
			{
				return "session(" + pLocale + ")";
			}
			if ("hashCode".equals(pMethod.getName()))
			{
				return Integer.valueOf(System.identityHashCode(pProxy));
			}
			if ("equals".equals(pMethod.getName()))
			{
				return Boolean.valueOf(pProxy == pArgs[0]);
			}
			return null;
		});
	}

	public static void main(final String[] args) throws Exception
	{
		final Session english = ConnectorsContractClientTest.session(Locale.ENGLISH);
		final Session french = ConnectorsContractClientTest.session(Locale.FRENCH);
		try
		{
			ConnectorsContractClientTest.versionsAndProperties();
			ConnectorsContractClientTest.absent(english);
			ConnectorsContractClientTest.incompatible();
			ConnectorsContractClientTest.languageModel(english, french);
			ConnectorsContractClientTest.connectionRoom(english, french);
			ConnectorsContractClientTest.flows(english, french);
			ConnectorsContractClientTest.status();
		}
		finally
		{
			ConnectorsContractClientTest.unregister();
			System.clearProperty(LlmBridge.PROPERTY);
			System.clearProperty(CatalogFlows.VIA_PROPERTY);
		}
		System.out.println("PASS: ConnectorsContractClientTest (versions, contract absent / compatible / other major / refusing, llm.ask without any key read,"
			+ " connection maxTokens below need refused up front, capped answers, 1.0.0 without the fields, default connection,"
			+ " flows.get + flows.put with the same labels and idempotent edits, rights named in English and French, status)");
	}

	private static void versionsAndProperties()
	{
		check(ConnectorsContractClient.compatible("1.0.0", "1.0.0"), "same version");
		check(ConnectorsContractClient.compatible("1.3.0", "1.0.0") && ConnectorsContractClient.compatible("1.0.4", "1.0.0"), "a later minor or patch");
		check(!ConnectorsContractClient.compatible("2.0.0", "1.0.0") && !ConnectorsContractClient.compatible("0.9.9", "1.0.0"), "another major");
		check(!ConnectorsContractClient.compatible("1.0", "1.0.0") && !ConnectorsContractClient.compatible("1.x.0", "1.0.0") && !ConnectorsContractClient.compatible(null, "1.0.0"),
			"not three numbers");
		check(!ConnectorsContractClient.compatible("1.0.0", "1.1.0"), "an older minor than needed");
		System.clearProperty(LlmBridge.PROPERTY);
		check(LlmBridge.via() == ConnectorsContractClient.Via.AUTO, "llm: auto by default");
		System.setProperty(LlmBridge.PROPERTY, "direct");
		check(LlmBridge.via() == ConnectorsContractClient.Via.LEGACY, "llm: direct");
		System.setProperty(LlmBridge.PROPERTY, " Connectors ");
		check(LlmBridge.via() == ConnectorsContractClient.Via.CONTRACT, "llm: connectors, any case");
		System.setProperty(LlmBridge.PROPERTY, "nonsense");
		check(LlmBridge.via() == ConnectorsContractClient.Via.AUTO, "llm: an unknown value is auto");
		System.clearProperty(LlmBridge.PROPERTY);
		System.clearProperty(CatalogFlows.VIA_PROPERTY);
		check(CatalogFlows.via() == ConnectorsContractClient.Via.AUTO, "flows: auto by default");
		System.setProperty(CatalogFlows.VIA_PROPERTY, "tables");
		check(CatalogFlows.via() == ConnectorsContractClient.Via.LEGACY && "tables".equals(CatalogFlows.via().property("tables")), "flows: tables");
		System.setProperty(CatalogFlows.VIA_PROPERTY, "direct");
		check(CatalogFlows.via() == ConnectorsContractClient.Via.AUTO, "flows: direct is the llm's word, read as auto");
		System.clearProperty(CatalogFlows.VIA_PROPERTY);
		check("ACCESS_DENIED".equals(ConnectorsContractClient.type("RIGHTS")) && "OPERATION_FAILED".equals(ConnectorsContractClient.type("SOMETHING_NEW"))
			&& "TIMEOUT".equals(ConnectorsContractClient.type("timeout")), "error types");
		check("RUN".equals(ConnectorsContractClient.right("llm.ask")) && "MANAGE".equals(ConnectorsContractClient.right("flows.put"))
			&& "READ".equals(ConnectorsContractClient.right("flows.get")) && "RUN".equals(ConnectorsContractClient.right("flows.run")), "rights of the operations");
	}

	private static void absent(final Session pSession) throws Exception
	{
		ConnectorsContractClientTest.unregister();
		final ConnectorsContractClient.State state = ConnectorsContractClient.state();
		check("absent".equals(state.state()) && !state.usable() && state.reason().contains(ConnectorsContractClient.MBEAN), "no MBean: absent, said why");
		check(!ConnectorsContractClient.route(ConnectorsContractClient.Via.AUTO), "auto falls back to the older path");
		check(ConnectorsContractClient.route(ConnectorsContractClient.Via.CONTRACT), "connectors keeps the contract (and fails clearly)");
		check(!ConnectorsContractClient.route(ConnectorsContractClient.Via.LEGACY), "the older path on demand");
		check(!LlmBridge.enabled() && !CatalogFlows.viaContract(), "the defaults fall back");
		try
		{
			ConnectorsContractClient.call(pSession, "llm.ask", null);
			check(false, "a call without the contract is refused");
		}
		catch (final ConnectorsContractClient.Refusal ex)
		{
			check(ConnectorsContractClient.ABSENT.equals(ex.type()), "refused ABSENT: " + ex.type());
			final String message = ConnectorsContractClient.message(ex, "llm.ask", Locale.ENGLISH);
			check(message.startsWith("Asking the language model is not possible") && message.contains("does not offer its contract"), "absent message: " + message);
		}
		// -Debx.catalog.llm.via=connectors without the contract: the pass says so, it does not call the provider itself
		System.setProperty(LlmBridge.PROPERTY, "connectors");
		try
		{
			LlmTagging.Provider.load(null, "Claude", pSession);
			check(false, "connectors without the contract fails");
		}
		catch (final IllegalStateException ex)
		{
			check(ex.getMessage().contains("does not offer its contract"), "a clear message: " + ex.getMessage());
		}
		finally
		{
			System.clearProperty(LlmBridge.PROPERTY);
		}
	}

	private static void incompatible() throws Exception
	{
		ConnectorsContractClientTest.register(new FakeContract(ConnectorsContractClient.NAME, "2.0.0", (m, p, s) -> ConnectorsContractClientTest.result("{}")));
		ConnectorsContractClient.State state = ConnectorsContractClient.state();
		check("incompatible".equals(state.state()) && "2.0.0".equals(state.version()) && state.reason().contains("needs 1.0.0"), "another major: " + state.reason());
		check(!ConnectorsContractClient.route(ConnectorsContractClient.Via.AUTO), "auto falls back on another major");
		try
		{
			ConnectorsContractClient.call(null, "flows.get", null);
			check(false, "no call on another major");
		}
		catch (final ConnectorsContractClient.Refusal ex)
		{
			check(ConnectorsContractClient.INCOMPATIBLE.equals(ex.type()), "refused INCOMPATIBLE");
		}
		ConnectorsContractClientTest.register(new FakeContract("ebx-connectors.other", "1.0.0", (m, p, s) -> ConnectorsContractClientTest.result("{}")));
		state = ConnectorsContractClient.state();
		check("incompatible".equals(state.state()) && state.reason().contains("ebx-connectors.other"), "another contract name: " + state.reason());
		ConnectorsContractClientTest.register(new FakeContract(ConnectorsContractClient.NAME, "1.4.2", (m, p, s) -> ConnectorsContractClientTest.result("{}")));
		check(ConnectorsContractClient.state().usable() && ConnectorsContractClient.route(ConnectorsContractClient.Via.AUTO), "a later minor is used");
	}

	private static void languageModel(final Session pEnglish, final Session pFrench) throws Exception
	{
		final String listing = "{\"connectors\":[{\"id\":\"Claude\",\"label\":\"Claude\",\"provider\":\"anthropic\",\"model\":\"claude-sonnet-5\",\"active\":true,"
			+ "\"secretSet\":true,\"usable\":true},{\"id\":\"Off\",\"provider\":\"openai\",\"model\":\"gpt\",\"active\":false,\"secretSet\":true,\"usable\":false}],"
			+ "\"default\":\"Claude\",\"defaultSource\":\"only-usable\"}";
		final String[] next = { ConnectorsContractClientTest.result("{\"text\":\"{\\\"tags\\\":[]}\",\"model\":\"claude-sonnet-5\",\"provider\":\"anthropic\","
			+ "\"connector\":\"Claude\",\"usage\":{\"inputTokens\":10,\"outputTokens\":5,\"totalTokens\":15},\"truncated\":false,\"durationMs\":12}") };
		final FakeContract fake = new FakeContract(ConnectorsContractClient.NAME, "1.0.0", (m, p, s) -> "llm.connectors".equals(m) ? ConnectorsContractClientTest.result(listing) : next[0]);
		ConnectorsContractClientTest.register(fake);
		check(LlmBridge.enabled(), "auto uses the contract when it is offered");
		final LlmTagging.Provider provider = LlmTagging.Provider.load(null, "Claude", pEnglish);
		check(provider.viaContract && provider.apiKey == null && provider.baseUrl == null, "through the contract no key and no URL is read");
		check("anthropic".equals(provider.name) && "claude-sonnet-5".equals(provider.model) && provider.session == pEnglish, "provider and model from llm.connectors");
		check(provider.maxTokens == 4096 && provider.readTimeout == 120000, "4096 tokens and the catalog's timeout: " + provider.maxTokens + " " + provider.readTimeout);
		check("{\"tags\":[]}".equals(provider.ask("be brief", "say \"hi\"")), "the text of the model");
		final JsonNode ask = fake.calls("llm.ask").get(0);
		check("Claude".equals(ask.path("connector").asText()) && "be brief".equals(ask.path("system").asText()) && "say \"hi\"".equals(ask.path("prompt").asText())
			&& ask.path("maxTokens").asInt() == 4096 && ask.path("json").asBoolean() && ask.path("timeoutMs").asInt() == 120000, "llm.ask parameters: " + ask);
		check(fake.sessions.get(fake.sessions.size() - 1) == pEnglish, "the asker's session goes with llm.ask");
		check(LlmBridge.askParams(null, null, "p", 999999, 10).path("maxTokens").asInt() == 65536 && LlmBridge.askParams(null, null, "p", 0, 10).path("timeoutMs").asInt() == 1000
			&& !LlmBridge.askParams(" ", null, "p", 1, 1).has("connector"), "parameters kept in the contract's bounds");
		// an unusable connector is said before any call of the model
		try
		{
			LlmTagging.Provider.load(null, "Off", pEnglish);
			check(false, "an inactive connector is refused");
		}
		catch (final IllegalStateException ex)
		{
			check(ex.getMessage().contains("inactive"), "inactive: " + ex.getMessage());
		}
		try
		{
			LlmTagging.Provider.load(null, "Nope", pEnglish);
			check(false, "an unknown connector is refused");
		}
		catch (final IllegalStateException ex)
		{
			check(ex.getMessage().contains("no llm connector 'Nope'"), "unknown: " + ex.getMessage());
		}
		// a cut answer is an error, never half a JSON document
		next[0] = ConnectorsContractClientTest.result("{\"text\":\"{\\\"tags\\\":[\",\"truncated\":true}");
		try
		{
			provider.ask("s", "p");
			check(false, "a cut answer fails");
		}
		catch (final java.io.IOException ex)
		{
			check(ex.getMessage().contains("was cut") && ex.getMessage().contains("4096"), "truncated: " + ex.getMessage());
		}
		// the right a refusal lacks, in the asker's language
		next[0] = ConnectorsContractClientTest.error("ACCESS_DENIED", "Connectors right RUN required");
		try
		{
			provider.ask("s", "p");
			check(false, "a refusal fails");
		}
		catch (final java.io.IOException ex)
		{
			check(ex.getMessage().contains("RUN (role ConnectorsOperator)") && ex.getMessage().startsWith("Asking the language model was refused"), "rights (en): " + ex.getMessage());
		}
		final LlmTagging.Provider french = LlmTagging.Provider.load(null, "Claude", pFrench);
		try
		{
			french.ask("s", "p");
			check(false, "a refusal fails (fr)");
		}
		catch (final java.io.IOException ex)
		{
			check(ex.getMessage().contains("RUN (r\u00f4le ConnectorsOperator)") && ex.getMessage().startsWith("La question au mod\u00e8le de langage a \u00e9t\u00e9 refus\u00e9e"),
				"rights (fr): " + ex.getMessage());
		}
		next[0] = ConnectorsContractClientTest.error("TIMEOUT", "no answer within 120000 ms");
		try
		{
			provider.ask("s", "p");
			check(false, "a timeout fails");
		}
		catch (final java.io.IOException ex)
		{
			check(ex.getMessage().contains("did not answer in time") && ex.getMessage().contains("120000"), "timeout: " + ex.getMessage());
		}
		next[0] = ConnectorsContractClientTest.error("BRAND_NEW_TYPE", "something");
		try
		{
			provider.ask("s", "p");
			check(false, "an unknown error fails");
		}
		catch (final java.io.IOException ex)
		{
			check(ex.getMessage().contains("OPERATION_FAILED") && ex.getMessage().contains("something"), "unknown type: " + ex.getMessage());
		}
		next[0] = "not json";
		try
		{
			provider.ask("s", "p");
			check(false, "a broken answer fails");
		}
		catch (final java.io.IOException ex)
		{
			check(ex.getMessage().contains("not JSON"), "broken answer: " + ex.getMessage());
		}
		// -Debx.catalog.llm.via=direct: the catalog's own client, even with the contract offered (no llm.connectors call)
		System.setProperty(LlmBridge.PROPERTY, "direct");
		final int before = fake.calls("llm.connectors").size();
		try
		{
			LlmTagging.Provider.load(null, "Claude", pEnglish);
		}
		catch (final IllegalStateException expected)
		{
			// no repository here: the direct path reads the Connectors dataset and says it is absent
		}
		finally
		{
			System.clearProperty(LlmBridge.PROPERTY);
		}
		check(fake.calls("llm.connectors").size() == before, "direct does not use the contract");
	}

	/** Wave 12: the connection's own maxTokens (llm.connectors), the capped answers (llm.ask), the default connection. */
	private static void connectionRoom(final Session pEnglish, final Session pFrench) throws Exception
	{
		final String answer = "{\"text\":\"{\\\"tags\\\":[]}\",\"model\":\"m\",\"provider\":\"openai\",\"connector\":\"%s\",\"truncated\":false}";
		final String listing = "{\"connectors\":[{\"id\":\"Small\",\"provider\":\"openai\",\"model\":\"gpt-4o\",\"active\":true,\"secretSet\":true,\"usable\":true,\"maxTokens\":1024},"
			+ "{\"id\":\"Big\",\"provider\":\"anthropic\",\"model\":\"claude-sonnet-5\",\"active\":true,\"secretSet\":true,\"usable\":true,\"maxTokens\":8192},"
			+ "{\"id\":\"Exact\",\"provider\":\"openai\",\"model\":\"gpt-4o\",\"active\":true,\"secretSet\":true,\"usable\":true,\"maxTokens\":4096},"
			+ "{\"id\":\"Old\",\"provider\":\"openai\",\"model\":\"gpt-4o\",\"active\":true,\"secretSet\":true,\"usable\":true}],"
			+ "\"default\":\"Big\",\"defaultSource\":\"property\"}";
		final String[] listed = { listing };
		final String[] next = { ConnectorsContractClientTest.result(String.format(answer, "Big")) };
		final FakeContract fake = new FakeContract(ConnectorsContractClient.NAME, "1.1.0", (m, p, s) -> "llm.connectors".equals(m) ? ConnectorsContractClientTest.result(listed[0]) : next[0]);
		ConnectorsContractClientTest.register(fake);
		// (a) a connection that answers 1024 tokens while a pass needs 4096: refused before any call of the model, value named
		try
		{
			LlmTagging.Provider.load(null, "Small", pEnglish);
			check(false, "a connection below the need is refused");
		}
		catch (final IllegalStateException ex)
		{
			check(ex.getMessage().startsWith("Asking the language model is not possible") && ex.getMessage().contains("answers at most 1024 tokens")
				&& ex.getMessage().contains("Raise maxTokens of connection Small to at least 4096"), "too low (en): " + ex.getMessage());
		}
		try
		{
			LlmTagging.Provider.load(null, "Small", pFrench);
			check(false, "a connection below the need is refused (fr)");
		}
		catch (final IllegalStateException ex)
		{
			check(ex.getMessage().contains("Portez le maxTokens de la connexion Small \u00e0 au moins 4096") && ex.getMessage().contains("1024"), "too low (fr): " + ex.getMessage());
		}
		check(fake.calls("llm.ask").isEmpty(), "no llm.ask for a connection refused up front");
		// a lower need (-Debx.catalog.llm.maxTokens) fits the same connection
		System.setProperty("ebx.catalog.llm.maxTokens", "1000");
		try
		{
			check(LlmTagging.Provider.load(null, "Small", pEnglish).maxTokens == 1024, "a need under the connection's maxTokens passes, asking what the connection allows");
		}
		finally
		{
			System.clearProperty("ebx.catalog.llm.maxTokens");
		}
		// room enough: asks what the connection allows (never capped), exactly the need when equal
		final LlmTagging.Provider big = LlmTagging.Provider.load(null, "Big", pEnglish);
		check(big.maxTokens == 8192, "a larger connection: its own maxTokens is asked: " + big.maxTokens);
		check("{\"tags\":[]}".equals(big.ask("s", "p")) && fake.calls("llm.ask").get(0).path("maxTokens").asInt() == 8192, "llm.ask with 8192");
		check(LlmTagging.Provider.load(null, "Exact", pEnglish).maxTokens == 4096, "equal to the need: accepted");
		// (c) contract 1.0.0 shape (no maxTokens in the listing): nothing checked, 4096 asked as before
		final LlmTagging.Provider old = LlmTagging.Provider.load(null, "Old", pEnglish);
		check(old.maxTokens == 4096, "no maxTokens listed: the need is asked: " + old.maxTokens);
		check(LlmBridge.connectionMaxTokens(ConnectorsContractClientTest.json("{\"maxTokens\":\"1024\"}")) == -1
			&& LlmBridge.connectionMaxTokens(ConnectorsContractClientTest.json("{\"maxTokens\":0}")) == -1 && LlmBridge.connectionMaxTokens(null) == -1,
			"only a positive integer is a connection's maxTokens");
		check(LlmBridge.roomProblem("X", -1, 4096, Locale.ENGLISH) == null && LlmBridge.roomProblem("X", 4096, 4096, Locale.ENGLISH) == null
			&& LlmBridge.roomProblem("X", 4095, 4096, Locale.ENGLISH) != null, "room: unknown or enough passes, one token short refuses");
		// (b) an answer capped below what was asked and cut there: the value to set, never "lower the batch size"
		next[0] = ConnectorsContractClientTest.result("{\"text\":\"{\\\"tags\\\":[\",\"connector\":\"Old\",\"truncated\":true,\"capped\":true,\"maxTokensApplied\":1024}");
		try
		{
			old.ask("s", "p");
			check(false, "a capped and cut answer fails");
		}
		catch (final java.io.IOException ex)
		{
			check(ex.getMessage().contains("was cut at 1024 tokens") && ex.getMessage().contains("Raise maxTokens of connection Old to at least 4096"), "capped (en): " + ex.getMessage());
		}
		final LlmTagging.Provider oldFrench = LlmTagging.Provider.load(null, "Old", pFrench);
		try
		{
			oldFrench.ask("s", "p");
			check(false, "a capped and cut answer fails (fr)");
		}
		catch (final java.io.IOException ex)
		{
			check(ex.getMessage().contains("coup\u00e9e \u00e0 1024 jetons") && ex.getMessage().contains("au moins 4096"), "capped (fr): " + ex.getMessage());
		}
		// capped but complete: the answer is used
		next[0] = ConnectorsContractClientTest.result("{\"text\":\"{}\",\"connector\":\"Old\",\"truncated\":false,\"capped\":true,\"maxTokensApplied\":1024}");
		check("{}".equals(old.ask("s", "p")), "a capped answer that fits is used");
		// truncated without capped (contract 1.0.0, or cut at what was asked): the message of before
		next[0] = ConnectorsContractClientTest.result("{\"text\":\"{\\\"tags\\\":[\",\"truncated\":true}");
		try
		{
			old.ask("s", "p");
			check(false, "a cut answer fails");
		}
		catch (final java.io.IOException ex)
		{
			check(ex.getMessage().contains("was cut") && ex.getMessage().contains("batchSize"), "truncated, not capped: " + ex.getMessage());
		}
		// no connector chosen in the catalog: the default connection of ebx-connectors, checked the same way
		next[0] = ConnectorsContractClientTest.result(String.format(answer, "Big"));
		final LlmTagging.Provider chosen = LlmTagging.Provider.load(null, "", pEnglish);
		check("Big".equals(chosen.connector) && chosen.maxTokens == 8192, "empty choice: Connectors' default connection: " + chosen.connector);
		chosen.ask("s", "p");
		final List<JsonNode> asks = fake.calls("llm.ask");
		check("Big".equals(asks.get(asks.size() - 1).path("connector").asText()), "llm.ask names the default connection it was checked for");
		check(LlmTagging.Provider.load(null, null, pEnglish).connector.equals("Big"), "null choice: same");
		listed[0] = listing.replace("\"default\":\"Big\"", "\"default\":\"Small\"");
		try
		{
			LlmTagging.Provider.load(null, "", pEnglish);
			check(false, "a default connection below the need is refused");
		}
		catch (final IllegalStateException ex)
		{
			check(ex.getMessage().contains("connection Small to at least 4096"), "default too low: " + ex.getMessage());
		}
		listed[0] = "{\"connectors\":[],\"default\":null,\"defaultSource\":\"none\",\"defaultProblem\":\"no llm connector is usable\"}";
		try
		{
			LlmTagging.Provider.load(null, " ", pEnglish);
			check(false, "no default: refused");
		}
		catch (final IllegalStateException ex)
		{
			check(ex.getMessage().contains("no default one") && ex.getMessage().contains("no llm connector is usable"), "no default: " + ex.getMessage());
		}
		// the background task's message carries what a pass reported
		final LlmTagging.Report report = new LlmTagging.Report();
		check(CatalogJobs.reportedErrors(report) == null && CatalogJobs.reportedErrors(null) == null && CatalogJobs.reportedErrors("x") == null, "no errors, no note");
		report.errors.add("too small");
		report.errors.add("");
		check("too small".equals(CatalogJobs.reportedErrors(report)), "a report's errors");
		check("a | b".equals(CatalogJobs.reportedErrors(ConnectorsContractClientTest.json("{\"errors\":[\"a\",\"b\"]}"))), "the JSON a REST job keeps");
	}

	private static void flows(final Session pEnglish, final Session pFrench) throws Exception
	{
		// the flows of a Snowflake source with access statements, and of a Power BI and a SharePoint one
		final CatalogFlows.SourceInfo snow = ConnectorsContractClientTest.info("SNOW_DEMO", "SNOW", "snowflake", "SALES,FINANCE", "GRANT SELECT ON ${asset} TO ${user}",
			"REVOKE SELECT ON ${asset} FROM ${user}", "catalog", "profile", "sample", "usage", "lineage", "execute");
		final Map<String, FlowSpec> specs = CatalogFlows.specs(snow);
		check(specs.keySet().equals(new LinkedHashSet<String>(Arrays.asList("Catalog scan: SNOW_DEMO", "Catalog profile: SNOW_DEMO", "Catalog sample: SNOW_DEMO",
			"Catalog usage: SNOW_DEMO", "Catalog lineage: SNOW_DEMO", AccessRequests.grantLabel("SNOW_DEMO"), AccessRequests.revokeLabel("SNOW_DEMO")))), "snowflake flows: " + specs.keySet());
		check(Arrays.asList(CatalogFlows.rootLabels("SNOW_DEMO")).containsAll(specs.keySet()), "every flow is looked at by its label");
		final ObjectNode scan = specs.get("Catalog scan: SNOW_DEMO").document("SNOW");
		check(!scan.has("label") && "SNOW".equals(scan.path("connector").asText()) && "catalog".equals(scan.path("operation").asText())
			&& "INBOUND".equals(scan.path("direction").asText()) && "/root/Asset".equals(scan.path("tablePath").asText()) && "DataCatalog".equals(scan.path("dataset").asText())
			&& "tables".equals(scan.path("itemsPath").asText()) && scan.path("createIfMissing").asBoolean() && scan.path("active").asBoolean(), "scan document: " + scan);
		check("SALES,FINANCE".equals(scan.path("inputs").path("schemas").asText()) && "TABLE,VIEW".equals(scan.path("inputs").path("types").asText()), "scan inputs");
		final JsonNode columns = scan.path("children").path(0);
		check("Catalog scan columns: SNOW_DEMO".equals(columns.path("label").asText()) && "columns".equals(columns.path("collectionPath").asText())
			&& "./asset".equals(columns.path("parentLinkField").asText()) && "./name".equals(columns.path("childKeyFields").asText()) && !columns.path("deleteMissing").asBoolean(true),
			"columns sub-object: " + columns);
		check(scan.path("rules").path(0).path("position").asInt() == 10 && scan.path("rules").path(1).path("position").asInt() == 20
			&& "IF_EMPTY".equals(scan.path("rules").path(0).path("policy").asText()) && !scan.path("rules").path(11).has("sourcePath")
			&& "constant(ACTIVE)".equals(scan.path("rules").path(11).path("transformation").asText()), "rules: positions 10, 20..., empty source left out");
		check(!specs.get("Catalog usage: SNOW_DEMO").document("SNOW").path("createIfMissing").asBoolean(true), "the usage feed never creates an asset");
		check("OUTBOUND".equals(specs.get(AccessRequests.grantLabel("SNOW_DEMO")).document("SNOW").path("direction").asText())
			&& specs.get(AccessRequests.grantLabel("SNOW_DEMO")).document("SNOW").path("inputs").path("sql").asText().contains("lookup(/root/Asset,./assetKey,./qualifiedName)"), "grant flow");
		final CatalogFlows.SourceInfo bi = ConnectorsContractClientTest.info("PBI", "PowerBI", "powerbi", "", null, null, "catalog", "usage", "lineage", "refreshes", "profile");
		final Map<String, FlowSpec> biSpecs = CatalogFlows.specs(bi);
		check(biSpecs.keySet().equals(new LinkedHashSet<String>(Arrays.asList("Catalog scan: PBI", "Catalog usage: PBI", "Catalog lineage: PBI", "Catalog jobs: PBI"))),
			"power bi: no profile nor sample, a jobs flow: " + biSpecs.keySet());
		check(biSpecs.get("Catalog jobs: PBI").mappings() == 2 && "Catalog jobs: PBI / runs".equals(biSpecs.get("Catalog jobs: PBI").document("PowerBI").path("children").path(0).path("label").asText()),
			"jobs with their runs");
		check(biSpecs.get("Catalog usage: PBI").document("PowerBI").path("inputs").has("schemas"), "a BI usage flow reads the schema filter");
		final CatalogFlows.SourceInfo sp = ConnectorsContractClientTest.info("SP", "SharePoint", "sharepoint", "", null, null, "catalog", "glossary");
		final Map<String, FlowSpec> spSpecs = CatalogFlows.specs(sp);
		check(spSpecs.containsKey("Catalog glossary: SP") && "./sourceDefinitionId".equals(spSpecs.get("Catalog scan: SP").document("SharePoint").path("children").path(0).path("childKeyFields").asText()),
			"sharepoint: glossary flow, columns keyed by their definition");

		// a new flow: edited once (the rules later versions add), then stable; the same edits as the row path
		final ObjectNode created = specs.get("Catalog scan: SNOW_DEMO").document("SNOW");
		final int[] deactivated = new int[1];
		check(CatalogFlows.edit("Catalog scan: SNOW_DEMO", created, snow, deactivated), "a new scan learns the source-owned rules");
		check(ConnectorsContractClientTest.targets(created).contains("./sourceExtendedProperties") && ConnectorsContractClientTest.targets(CatalogFlows.child(created, "Catalog scan columns: SNOW_DEMO"))
			.contains("./sourceDefinition"), "scan and columns rules added");
		check(!CatalogFlows.edit("Catalog scan: SNOW_DEMO", created, snow, deactivated) && deactivated[0] == 0, "a second pass changes nothing");
		// gone columns (2026-10-17): a new scan flow carries the two rules; an existing one is upgraded by the edit, once; the columns feed
		// stamps lastSeen with the scan's time only for the columns it returns (its own ALWAYS rule), nothing else in the flow writes it
		check(ConnectorsContractClientTest.targets(created).contains("./columnsComplete") && ConnectorsContractClientTest.targets(created).contains("./columnsScannedAt"),
			"a new scan carries columnsComplete and columnsScannedAt");
		final ObjectNode upgradedOld = specs.get("Catalog scan: SNOW_DEMO").document("SNOW");
		final com.fasterxml.jackson.databind.node.ArrayNode kept = upgradedOld.putArray("rules");
		for (final JsonNode rule : created.path("rules"))
		{
			if (!"./columnsComplete".equals(rule.path("targetPath").asText()) && !"./columnsScannedAt".equals(rule.path("targetPath").asText())) kept.add(rule);
		}
		check(CatalogFlows.edit("Catalog scan: SNOW_DEMO", upgradedOld, snow, deactivated) && ConnectorsContractClientTest.targets(upgradedOld).contains("./columnsComplete")
			&& ConnectorsContractClientTest.targets(upgradedOld).contains("./columnsScannedAt"), "an existing scan flow learns the two rules");
		int lastSeenWriters = 0;
		for (final JsonNode rule : CatalogFlows.child(created, "Catalog scan columns: SNOW_DEMO").path("rules"))
		{
			if ("./lastSeen".equals(rule.path("targetPath").asText()))
			{
				lastSeenWriters++;
				check("scannedAt".equals(rule.path("sourcePath").asText()) && "ALWAYS".equals(rule.path("policy").asText()), "lastSeen of a column is the scan's time");
			}
		}
		check(lastSeenWriters == 1, "one rule writes Column.lastSeen");
		for (final Map.Entry<String, FlowSpec> entry : specs.entrySet())
		{
			final ObjectNode doc = entry.getValue().document("SNOW");
			CatalogFlows.edit(entry.getKey(), doc, snow, deactivated);
			check(!CatalogFlows.edit(entry.getKey(), doc, snow, deactivated), "idempotent: " + entry.getKey());
		}

		// an old profile flow, as flows.get reads it: tables=*, a lookup by integer id, the key rewritten ALWAYS, no method rule
		final String legacy = "{\"connector\":\"SNOW\",\"operation\":\"profile\",\"direction\":\"INBOUND\",\"label\":\"Catalog profile: SNOW_DEMO\",\"dataspace\":\"DataCatalog\","
			+ "\"dataset\":\"DataCatalog\",\"tablePath\":\"/root/ProfileSnapshot\",\"active\":true,\"itemsPath\":\"columns\",\"keyPredicate\":\"./columnKey='${columnKey}'\","
			+ "\"inputs\":{\"source\":\"SNOW_DEMO\",\"schemas\":\"SALES\",\"tables\":\"*\"},\"rules\":[{\"position\":10,\"sourcePath\":\"columnKey\",\"targetPath\":\"./column\","
			+ "\"transformation\":\"lookup(/root/Column,./columnKey,./id)\",\"policy\":\"ALWAYS\",\"active\":true},{\"position\":20,\"sourcePath\":\"profileDate\","
			+ "\"targetPath\":\"./profileDate\",\"policy\":\"ALWAYS\",\"active\":true}],\"children\":[]}";
		final String upToDateScan = created.toString();
		final FakeContract fake = new FakeContract(ConnectorsContractClient.NAME, "1.0.0", (m, p, s) -> {
			if ("flows.get".equals(m))
			{
				final String key = p.path("key").asText();
				if ("Catalog profile: SNOW_DEMO".equals(key))
				{
					return ConnectorsContractClientTest.result("{\"key\":\"" + key + "\",\"found\":true,\"mappingId\":159,\"flow\":" + legacy + "}");
				}
				if ("Catalog scan: SNOW_DEMO".equals(key))
				{
					return ConnectorsContractClientTest.result("{\"key\":\"" + key + "\",\"found\":true,\"mappingId\":157,\"flow\":" + upToDateScan + "}");
				}
				return ConnectorsContractClientTest.result("{\"key\":\"" + key + "\",\"found\":false}");
			}
			if ("flows.put".equals(m))
			{
				return ConnectorsContractClientTest.result("{\"key\":\"" + p.path("key").asText() + "\",\"mappingId\":200,\"created\":true}");
			}
			return ConnectorsContractClientTest.error("UNKNOWN_OPERATION", m);
		});
		ConnectorsContractClientTest.register(fake);
		check(CatalogFlows.viaContract(), "auto declares the flows through the contract when it is offered");
		final int[] counted = new int[1];
		final CatalogFlows.Declared declared = CatalogFlows.declare(pEnglish, "SNOW", CatalogFlows.rootLabels("SNOW_DEMO"), specs,
			(pKey, pFlow) -> CatalogFlows.edit(pKey, pFlow, snow, counted));
		check(declared.refusals.isEmpty() && declared.updated == 1 && declared.created == 5, "1 updated (profile), 5 created: " + declared.created + "/" + declared.updated);
		check(fake.calls("flows.get").size() == 9, "every label of the source is looked up: " + fake.calls("flows.get").size());
		final List<String> put = new ArrayList<String>();
		JsonNode profile = null;
		for (final JsonNode params : fake.calls("flows.put"))
		{
			put.add(params.path("key").asText());
			check(!params.path("flow").has("id") && !params.path("flow").has("updateById"), "the key designates the mapping, never an id");
			if ("Catalog profile: SNOW_DEMO".equals(params.path("key").asText()))
			{
				profile = params.path("flow");
			}
		}
		check(!put.contains("Catalog scan: SNOW_DEMO"), "an up-to-date flow is not written again (its id and rows stay): " + put);
		check(put.containsAll(Arrays.asList("Catalog sample: SNOW_DEMO", "Catalog usage: SNOW_DEMO", "Catalog lineage: SNOW_DEMO", AccessRequests.grantLabel("SNOW_DEMO"),
			AccessRequests.revokeLabel("SNOW_DEMO"))), "the missing flows are created: " + put);
		check(profile != null && CatalogFlows.TABLES_INPUT.equals(profile.path("inputs").path("tables").asText()) && "SALES,FINANCE".equals(profile.path("inputs").path("schemas").asText())
			&& CatalogFlows.COLUMN_LOOKUP.equals(profile.path("rules").path(0).path("transformation").asText())
			&& "IF_EMPTY".equals(profile.path("rules").path(0).path("policy").asText()) && "IF_EMPTY".equals(profile.path("rules").path(1).path("policy").asText())
			&& ConnectorsContractClientTest.targets(profile).contains("./method") && profile.path("rules").path(2).path("position").asInt() == 30
			&& "Catalog profile: SNOW_DEMO".equals(profile.path("label").asText()), "the old profile flow brought up to date, its label kept: " + profile);
		// a connector that no longer offers profile: the existing flow is deactivated, not deleted
		final CatalogFlows.SourceInfo noProfile = ConnectorsContractClientTest.info("SNOW_DEMO", "SNOW", "snowflake", "SALES", null, null, "catalog", "sample");
		final ObjectNode old = (ObjectNode) json(legacy);
		final int[] off = new int[1];
		check(CatalogFlows.edit("Catalog profile: SNOW_DEMO", old, noProfile, off) && !old.path("active").asBoolean(true) && off[0] == 1, "deactivated when not offered");

		// a refusal: the person lacks MANAGE; nothing more is tried, the message names the right of the task
		fake.answers = (m, p, s) -> ConnectorsContractClientTest.error("ACCESS_DENIED", "Connectors right READ required");
		final int calls = fake.requests.size();
		final CatalogFlows.Declared refused = CatalogFlows.declare(pFrench, "SNOW", CatalogFlows.rootLabels("SNOW_DEMO"), specs, null);
		check(refused.stopped && refused.refusals.size() == 1 && fake.requests.size() == calls + 1, "stopped at the first refusal of rights");
		CatalogFlows.PROBLEMS.put("SNOW_DEMO", refused.refusals.get(0));
		final String en = CatalogFlows.problem("SNOW_DEMO", Locale.ENGLISH);
		final String fr = CatalogFlows.problem("SNOW_DEMO", Locale.FRENCH);
		check(en.contains("MANAGE (role ConnectorsDesigner)") && en.startsWith("Creating or updating the flows of a source was refused"), "flows rights (en): " + en);
		check(fr.contains("MANAGE (r\u00f4le ConnectorsDesigner)") && fr.startsWith("La cr\u00e9ation ou la mise \u00e0 jour des flux"), "flows rights (fr): " + fr);
		CatalogFlows.PROBLEMS.remove("SNOW_DEMO");
		check(CatalogFlows.problem("SNOW_DEMO", Locale.ENGLISH) == null, "no problem once cleared");
		// an ambiguous label is reported, the other flows still go through
		fake.answers = (m, p, s) -> "Catalog profile: SNOW_DEMO".equals(p.path("key").asText()) ? ConnectorsContractClientTest.error("AMBIGUOUS_KEY", "ids 3 and 4")
			: ConnectorsContractClientTest.result("{\"found\":false}");
		final CatalogFlows.Declared ambiguous = CatalogFlows.declare(pEnglish, "SNOW", CatalogFlows.rootLabels("SNOW_DEMO"), specs, null);
		check(!ambiguous.stopped && ambiguous.refusals.size() == 1 && ambiguous.created > 0, "an ambiguous label does not stop the others");
		check(ConnectorsContractClient.message(ambiguous.refusals.get(0), "flows.put", Locale.ENGLISH).contains("same label (ids 3 and 4)"), "ambiguous message");
		// flows.run: the key, the run-time inputs, the session
		fake.answers = (m, p, s) -> ConnectorsContractClientTest.result("{\"key\":\"" + p.path("key").asText() + "\",\"mappingId\":159,\"status\":\"OK\"}");
		final java.util.Map<String, String> inputs = new java.util.LinkedHashMap<String, String>();
		inputs.put("tables", "SALES.ORDERS");
		final JsonNode run = CatalogFlows.run(pEnglish, "Catalog profile: SNOW_DEMO", inputs, false);
		final JsonNode runParams = fake.calls("flows.run").get(0);
		check("OK".equals(run.path("status").asText()) && "SALES.ORDERS".equals(runParams.path("inputs").path("tables").asText()) && !runParams.has("dryRun"), "flows.run: " + runParams);
		// without the contract, flows.run is refused (an older ebx-connectors runs flows from its own screen)
		ConnectorsContractClientTest.unregister();
		try
		{
			CatalogFlows.run(pEnglish, "Catalog profile: SNOW_DEMO", null, true);
			check(false, "no run without the contract");
		}
		catch (final ConnectorsContractClient.Refusal ex)
		{
			check(ConnectorsContractClient.ABSENT.equals(ex.type()), "run refused ABSENT");
		}
		// the alert and Collibra flows are declared the same way
		check(CatalogFlows.alertSpecs("ChatWebhook").size() == 2 && "OUTBOUND".equals(CatalogFlows.alertSpecs("ChatWebhook").get(CatalogFlows.ALERT_FLOW_LABEL).document("ChatWebhook")
			.path("direction").asText()), "alert flows");
		check(CollibraFlows.specs("Collibra").keySet().equals(new LinkedHashSet<String>(Arrays.asList(CollibraFlows.glossaryLabel("Collibra"), CollibraFlows.assetsLabel("Collibra"),
			CollibraFlows.columnsLabel("Collibra"), CollibraFlows.lineageLabel("Collibra")))), "Collibra flows");
	}

	private static JsonNode json(final String pJson) throws Exception
	{
		return ConnectorsContractClient.MAPPER.readTree(pJson);
	}

	private static void status()
	{
		final ObjectNode out = ConnectorsContractClient.MAPPER.createObjectNode();
		CatalogStatus.contract(out, new ConnectorsContractClient.State("absent", null, null, "no MBean"), ConnectorsContractClient.Via.AUTO, ConnectorsContractClient.Via.AUTO);
		check("absent".equals(out.path("state").asText()) && out.path("offered").isNull() && "1.0.0".equals(out.path("needed").asText())
			&& "direct".equals(out.path("languageModel").path("route").asText()) && "tables".equals(out.path("flows").path("route").asText())
			&& "auto".equals(out.path("flows").path("via").asText()), "status without the contract: " + out);
		final ObjectNode on = ConnectorsContractClient.MAPPER.createObjectNode();
		CatalogStatus.contract(on, new ConnectorsContractClient.State("compatible", ConnectorsContractClient.NAME, "1.0.0", null), ConnectorsContractClient.Via.AUTO,
			ConnectorsContractClient.Via.LEGACY);
		check("contract".equals(on.path("languageModel").path("route").asText()) && "tables".equals(on.path("flows").path("route").asText())
			&& "tables".equals(on.path("flows").path("via").asText()) && !on.has("reason"), "status with the contract: " + on);
	}

	private static CatalogFlows.SourceInfo info(final String pId, final String pConnector, final String pType, final String pSchemas, final String pGrant, final String pRevoke,
		final String... pOffered)
	{
		final CatalogFlows.SourceInfo info = new CatalogFlows.SourceInfo();
		info.sourceId = pId;
		info.connector = pConnector;
		info.type = pType;
		info.schemaFilter = pSchemas;
		info.grantSql = pGrant;
		info.revokeSql = pRevoke;
		info.offered = new LinkedHashSet<String>(Arrays.asList(pOffered));
		return info;
	}

	private static List<String> targets(final JsonNode pFlow)
	{
		final List<String> out = new ArrayList<String>();
		for (final JsonNode rule : pFlow.path("rules"))
		{
			out.add(rule.path("targetPath").asText());
		}
		return out;
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
