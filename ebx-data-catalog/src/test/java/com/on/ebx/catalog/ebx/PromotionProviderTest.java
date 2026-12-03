package com.on.ebx.catalog.ebx;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javax.management.MBeanServer;
import javax.management.ObjectName;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.on.ebx.catalog.core.PromotionJson;
import com.on.ebx.catalog.core.PromotionModel;
import com.orchestranetworks.service.Session;

/**
 * The transport of the promotion provider (ebx-connectors' docs/PROMOTION.md, section 1): the ObjectName, a management interface of
 * JDK types only, {@code handle} that never throws and answers {@code {"result"}} or {@code {"error":{type,message}}}, describe without
 * a repository, the refusals without a session, registration switched off by {@code -Debx.catalog.promotion=false}, a call through the
 * platform MBean server by name as another web application makes it, and the pure helpers of the operations.
 */
public final class PromotionProviderTest
{
	private PromotionProviderTest()
	{
	}

	public static void main(final String[] pArgs) throws Exception
	{
		PromotionProviderTest.interfaceAndName();
		PromotionProviderTest.envelope();
		PromotionProviderTest.describe();
		PromotionProviderTest.refusals();
		PromotionProviderTest.registration();
		PromotionProviderTest.helpers();
		System.out.println("PASS: promotion provider (ObjectName, JDK-only interface, envelope and errors, describe, refusals, registration, helpers)");
	}

	private static void interfaceAndName() throws Exception
	{
		check("com.on.ebx.promotion:type=Provider,module=ebx-data-catalog".equals(PromotionProvider.objectName()), "ObjectName of the contract");
		final Set<String> names = new HashSet<String>();
		for (final Method m : PromotionProviderMBean.class.getMethods())
		{
			names.add(m.getName());
			for (final Class<?> type : m.getParameterTypes())
			{
				check(type.getName().startsWith("java."), m.getName() + " takes JDK types only: " + type.getName());
			}
			check(m.getReturnType().getName().startsWith("java."), m.getName() + " returns a JDK type");
		}
		check(names.equals(new HashSet<String>(Arrays.asList("getModule", "getContractVersion", "handle"))), "the three members of the contract: " + names);
		final PromotionProvider provider = new PromotionProvider();
		check("ebx-data-catalog".equals(provider.getModule()) && "1.0.0".equals(provider.getContractVersion()), "module and contract version");
	}

	private static JsonNode answer(final PromotionProvider pProvider, final Object pSession, final String pRequest) throws Exception
	{
		return PromotionJson.MAPPER.readTree(pProvider.handle(pSession, pRequest));
	}

	private static void envelope() throws Exception
	{
		final String[] seen = new String[1];
		final PromotionProvider fake = new PromotionProvider(new PromotionProvider.Dispatcher()
		{
			@Override
			public ObjectNode call(final Session pSession, final String pMethod, final ObjectNode pParams) throws PromotionJson.Failure
			{
				seen[0] = pMethod;
				if ("deny".equals(pMethod))
				{
					throw new PromotionJson.Failure(PromotionJson.FORBIDDEN, "no right");
				}
				if ("boom".equals(pMethod))
				{
					throw new IllegalStateException("secret detail at line 12");
				}
				return PromotionJson.MAPPER.createObjectNode().put("echo", pParams.path("x").asText());
			}
		});
		final JsonNode ok = PromotionProviderTest.answer(fake, null, "{\"method\":\"inventory\",\"params\":{\"x\":\"y\"}}");
		check("y".equals(ok.path("result").path("echo").asText()) && !ok.has("error") && "inventory".equals(seen[0]), "a result: " + ok);
		final JsonNode denied = PromotionProviderTest.answer(fake, null, "{\"method\":\"deny\"}");
		check("FORBIDDEN".equals(denied.path("error").path("type").asText()) && "no right".equals(denied.path("error").path("message").asText()) && !denied.has("result"),
			"a typed error: " + denied);
		final JsonNode boom = PromotionProviderTest.answer(fake, null, "{\"method\":\"boom\"}");
		check("INTERNAL".equals(boom.path("error").path("type").asText()) && !boom.path("error").path("message").asText().contains("line 12"),
			"an unexpected failure: INTERNAL, without its detail: " + boom);
		check("INVALID_REQUEST".equals(PromotionProviderTest.answer(fake, null, "nope").path("error").path("type").asText()), "not JSON");
		check("INVALID_REQUEST".equals(PromotionProviderTest.answer(fake, "a string", "{\"method\":\"inventory\"}").path("error").path("type").asText()),
			"a first argument that is not a Session");
		check("INVALID_REQUEST".equals(PromotionProviderTest.answer(fake, null, null).path("error").path("type").asText()), "no request");
		// the caller's class loader is put back
		final ClassLoader before = Thread.currentThread().getContextClassLoader();
		fake.handle(null, "{\"method\":\"inventory\"}");
		check(Thread.currentThread().getContextClassLoader() == before, "the context class loader is put back");
	}

	private static void describe() throws Exception
	{
		final PromotionProvider provider = new PromotionProvider();
		final JsonNode d = PromotionProviderTest.answer(provider, null, "{\"method\":\"describe\"}").path("result");
		check("ebx-data-catalog".equals(d.path("module").asText()) && "1.0.0".equals(d.path("contract").asText()) && d.has("version"), "describe: " + d);
		check("Data catalog configuration".equals(d.path("label").asText()), "the label from the bundle: " + d.path("label"));
		check(d.path("kinds").size() == PromotionModel.kinds().size(), "every kind described");
		for (final JsonNode kind : d.path("kinds"))
		{
			check(PromotionModel.kind(kind.path("kind").asText()) != null, "a kind of the model: " + kind);
			check(!kind.path("label").asText().startsWith("promotion.") && !kind.path("plural").asText().startsWith("promotion."), "labelled from the bundle: " + kind);
		}
		// in French
		final JsonNode french = PromotionProviderTest.describeIn(Locale.FRENCH);
		check("Configuration du catalogue de données".equals(french.path("label").asText()), "French label: " + french.path("label"));
	}

	private static JsonNode describeIn(final Locale pLocale) throws Exception
	{
		final Session session = (Session) java.lang.reflect.Proxy.newProxyInstance(Session.class.getClassLoader(), new Class<?>[] { Session.class },
			new java.lang.reflect.InvocationHandler()
			{
				@Override
				public Object invoke(final Object pProxy, final Method pMethod, final Object[] pArgs)
				{
					if ("getLocale".equals(pMethod.getName()))
					{
						return pLocale;
					}
					throw new UnsupportedOperationException(pMethod.getName());
				}
			});
		return new PromotionService(session, null).call("describe", PromotionJson.MAPPER.createObjectNode());
	}

	private static void refusals() throws Exception
	{
		final PromotionProvider provider = new PromotionProvider();
		for (final String method : new String[] { "inventory", "export", "check", "import" })
		{
			final JsonNode a = PromotionProviderTest.answer(provider, null, "{\"method\":\"" + method + "\",\"params\":{}}");
			check("FORBIDDEN".equals(a.path("error").path("type").asText()), method + " without a session is refused: " + a);
		}
		final JsonNode unknown = PromotionProviderTest.answer(provider, null, "{\"method\":\"delete\"}");
		check("INVALID_REQUEST".equals(unknown.path("error").path("type").asText()) && unknown.path("error").path("message").asText().contains("describe"),
			"an unknown method names the five: " + unknown);
	}

	private static void registration() throws Exception
	{
		final MBeanServer server = ManagementFactory.getPlatformMBeanServer();
		final ObjectName name = new ObjectName(PromotionProvider.objectName());
		final com.orchestranetworks.service.LoggingCategory log = com.orchestranetworks.service.LoggingCategory.getKernel();
		System.setProperty(PromotionProvider.ENABLED_PROPERTY, "false");
		try
		{
			PromotionProvider.register(log);
			check(!server.isRegistered(name), "-Debx.catalog.promotion=false registers nothing");
		}
		finally
		{
			System.clearProperty(PromotionProvider.ENABLED_PROPERTY);
		}
		PromotionProvider.register(log);
		check(server.isRegistered(name), "registered at startup");
		PromotionProvider.register(log);
		check(server.isRegistered(name), "a second registration replaces the first");
		// as another web application calls it: by name, JDK types only
		check("1.0.0".equals(server.getAttribute(name, "ContractVersion")) && "ebx-data-catalog".equals(server.getAttribute(name, "Module")), "attributes by name");
		final String answer = (String) server.invoke(name, "handle", new Object[] { null, "{\"method\":\"describe\"}" }, new String[] { "java.lang.Object", "java.lang.String" });
		check(PromotionJson.MAPPER.readTree(answer).path("result").path("module").asText().equals("ebx-data-catalog"), "handle by reflection: " + answer);
		PromotionProvider.unregister();
		check(!server.isRegistered(name), "unregistered at the stop");
		PromotionProvider.unregister();
	}

	private static void helpers() throws Exception
	{
		final List<String> keys = PromotionService.policyKeys("[{\"id\":\"P1\",\"version\":\"v1\"},{\"id\":\"P2\",\"version\":\"2\"},{\"id\":\"\"}]");
		check(keys.equals(Arrays.asList("P1|v1", "P2|2")), "policy keys of a tag's bindings: " + keys);
		check(PromotionService.policyKeys("not json").isEmpty() && PromotionService.policyKeys(null).isEmpty() && PromotionService.policyKeys("  ").isEmpty(), "nothing for an unreadable value");
		check(PromotionService.values(PromotionJson.MAPPER.readTree("[\"a\",\"\",null,\"b\"]")).equals(Arrays.asList("a", "b")), "texts of an array");
		check(PromotionService.values(PromotionJson.MAPPER.readTree("\"x\"")).equals(Arrays.asList("x")) && PromotionService.values(null).isEmpty()
			&& PromotionService.values(PromotionJson.MAPPER.readTree("null")).isEmpty(), "one text, nothing for null");
	}

	private static void check(final boolean pOk, final String pMessage)
	{
		if (!pOk)
		{
			throw new AssertionError(pMessage);
		}
	}
}
