package com.on.ebx.catalog.ebx;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.ws.rs.core.Response;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.on.ebx.catalog.rest.CatalogResource;
import com.orchestranetworks.rest.inject.SessionContext;

/**
 * Audit D2-05, D2-06, D2-09 (lot L5): the bounds of the ingestion routes, the right checked before the body is read, the source
 * identifier of an OpenLineage namespace and the startup passes that no longer run on the booting thread. Pure: no EBX instance.
 */
public final class OpenLineageLimitsTest
{
	private static final ObjectMapper MAPPER = new ObjectMapper();

	public static void main(final String[] pArgs) throws Exception
	{
		bounds();
		rightBeforeRead();
		sourceIds();
		startup();
		System.out.println("PASS: ingestion bounds (body, events, fields, depth, MCP batch), right before read, collision-free source ids, deferred startup passes");
	}

	private static void bounds() throws Exception
	{
		check(OpenLineageLimits.maxBodyBytes() == 16L * 1024L * 1024L && OpenLineageLimits.maxEvents() == 500 && OpenLineageLimits.maxMcpBatch() == 20, "defaults");
		System.setProperty(OpenLineageLimits.PROP_EVENTS, "abc");
		check(OpenLineageLimits.maxEvents() == 500, "a mistyped property reads as the default");
		System.setProperty(OpenLineageLimits.PROP_EVENTS, "3");
		check(OpenLineageLimits.maxEvents() == 3, "a property sets the bound");
		System.clearProperty(OpenLineageLimits.PROP_EVENTS);

		// body: never more than the bound plus one byte is consumed
		final long[] consumed = new long[1];
		final InputStream endless = new InputStream()
		{
			@Override
			public int read()
			{
				consumed[0]++;
				return 'x';
			}

			@Override
			public int read(final byte[] pBuffer, final int pOffset, final int pLength)
			{
				consumed[0] += pLength;
				return pLength;
			}
		};
		try
		{
			OpenLineageLimits.readBounded(endless, 1000L, OpenLineageLimits.PROP_BODY);
			check(false, "an endless stream must be refused");
		}
		catch (final OpenLineageLimits.TooLarge ex)
		{
			check(ex.violation.status == 413 && OpenLineageLimits.CODE_BODY.equals(ex.violation.code) && OpenLineageLimits.PROP_BODY.equals(ex.violation.property)
				&& ex.violation.limit == 1000L, "413, the code, the bound and the property");
			check(consumed[0] <= 1001L, "at most bound + 1 bytes are read, read " + consumed[0]);
		}
		check(OpenLineageLimits.readBounded(new ByteArrayInputStream(new byte[1000]), 1000L, "p").length == 1000, "a body of exactly the bound passes");
		check(OpenLineageLimits.declaredLength("17000000", 16L * 1024L * 1024L, OpenLineageLimits.PROP_BODY) != null, "a declared 17 MB is refused unread");
		check(OpenLineageLimits.declaredLength("100", 1000L, "p") == null && OpenLineageLimits.declaredLength(null, 1000L, "p") == null, "small or unknown length passes to the bounded read");

		// depth, streamed (no tree)
		final StringBuilder deep = new StringBuilder();
		for (int i = 0; i < 200000; i++) deep.append('[');
		final OpenLineageLimits.Violation tooDeep = OpenLineageLimits.checkDepth(deep.toString().getBytes("UTF-8"), 64);
		check(tooDeep != null && tooDeep.status == 400 && OpenLineageLimits.CODE_DEPTH.equals(tooDeep.code), "200000 nested arrays: 400 CAT-JSON-TOO-DEEP, no stack overflow");
		check(OpenLineageLimits.checkDepth("{\"a\":[{\"b\":[1]}]}".getBytes("UTF-8"), 64) == null, "ordinary nesting passes");
		check(OpenLineageLimits.checkDepth("not json".getBytes("UTF-8"), 64) == null, "not JSON is the parser's to report");

		// events and fields
		final StringBuilder events = new StringBuilder("[");
		for (int i = 0; i < 501; i++) events.append(i == 0 ? "" : ",").append("{\"job\":{}}");
		final OpenLineageLimits.Violation many = OpenLineageLimits.checkEvents(MAPPER.readTree(events.append("]").toString()), 500, 20000);
		check(many != null && many.status == 413 && OpenLineageLimits.CODE_EVENTS.equals(many.code) && OpenLineageLimits.PROP_EVENTS.equals(many.property), "501 events: 413 CAT-EVENTS-TOO-MANY");
		check(OpenLineageLimits.checkEvents(MAPPER.readTree("{\"events\":[{\"job\":{}},{\"job\":{}}]}"), 2, 10) == null, "an events envelope within the bound passes");
		check(OpenLineageLimits.checkEvents(MAPPER.readTree("{\"events\":[{},{},{}]}"), 2, 10) != null, "an events envelope over the bound is refused");
		final StringBuilder fields = new StringBuilder("{\"job\":{},\"outputs\":[{\"facets\":{\"columnLineage\":{\"fields\":{");
		for (int i = 0; i < 11; i++) fields.append(i == 0 ? "" : ",").append("\"c").append(i).append("\":{}");
		final OpenLineageLimits.Violation wide = OpenLineageLimits.checkEvents(MAPPER.readTree(fields.append("}}}}]}").toString()), 500, 10);
		check(wide != null && OpenLineageLimits.CODE_FIELDS.equals(wide.code), "11 column-lineage fields over a bound of 10: CAT-FIELDS-TOO-MANY");

		// MCP batch
		check(OpenLineageLimits.checkBatch(21, 20) != null && OpenLineageLimits.checkBatch(21, 20).status == 400 && OpenLineageLimits.checkBatch(20, 20) == null, "21 messages refused, 20 pass");
	}

	/** The route answers 403 for a caller without the right and never touches the (enormous) body. */
	private static void rightBeforeRead() throws Exception
	{
		final SessionContext context = (SessionContext) Proxy.newProxyInstance(OpenLineageLimitsTest.class.getClassLoader(), new Class<?>[] { SessionContext.class },
			new InvocationHandler()
			{
				@Override
				public Object invoke(final Object pProxy, final Method pMethod, final Object[] pArgs)
				{
					return null; // no session, no locale: a caller who holds no right
				}
			});
		final AtomicInteger reads = new AtomicInteger();
		final InputStream poisoned = new InputStream()
		{
			@Override
			public int read() throws IOException
			{
				reads.incrementAndGet();
				throw new IOException("the body must not be read");
			}

			@Override
			public int read(final byte[] pBuffer, final int pOffset, final int pLength) throws IOException
			{
				reads.incrementAndGet();
				throw new IOException("the body must not be read");
			}
		};
		final Response response = new CatalogResource(context).openLineage(false, "209715200", poisoned);
		check(response.getStatus() == 403, "no right: 403, got " + response.getStatus());
		check(reads.get() == 0, "no right: the 200 MB body is not read");
	}

	private static void sourceIds()
	{
		// "Aa" and "BB" have the same hashCode: the old truncation + hashCode scheme gave these two namespaces one source
		final String prefix = "snowflake://acme-eu.snowflakecomputing.com/PROD/";
		final String a = prefix + "Aa";
		final String b = prefix + "BB";
		check(a.hashCode() == b.hashCode() && !a.equals(b), "the two namespaces collide on hashCode");
		check(OpenLineageImporter.legacyLongSourceId(a).equals(OpenLineageImporter.legacyLongSourceId(b)), "the old scheme gives them the same id");
		check(!OpenLineageImporter.hashedSourceId(a).equals(OpenLineageImporter.hashedSourceId(b)), "the digest scheme gives them two ids");
		check(OpenLineageImporter.hashedSourceId(a).length() <= 40 && OpenLineageImporter.hashedSourceId(a).startsWith("OL_SNOWFLAKE"), "the id fits the key and stays readable at its start");
		check(OpenLineageImporter.hashedSourceId(a).equals(OpenLineageImporter.hashedSourceId(a)), "stable");
		// readable ids of earlier versions are unchanged
		check("OL_DWH_PROD".equals(OpenLineageImporter.readableSourceId("dwh-prod")), "a short namespace keeps its readable id");
		check("OL_UNKNOWN".equals(OpenLineageImporter.readableSourceId("!!!")), "no letter or digit: OL_UNKNOWN as before");
		check(OpenLineageImporter.readableSourceId(a) == null, "a long namespace has no readable id (digest only)");
		// readable ids that collide: "a-b" and "a.b" are told apart by the digest ids the importer falls back to
		check("OL_A_B".equals(OpenLineageImporter.readableSourceId("a-b")) && "OL_A_B".equals(OpenLineageImporter.readableSourceId("a.b")), "two short namespaces can share a readable id");
		check(!OpenLineageImporter.hashedSourceId("a-b").equals(OpenLineageImporter.hashedSourceId("a.b")), "...and the fallback separates them");
		check(!OpenLineageImporter.hashedSourceId("!!!").equals(OpenLineageImporter.hashedSourceId("???")), "namespaces with no letter at all are separated too");
	}

	private static void startup() throws Exception
	{
		final List<String> ran = new ArrayList<String>();
		final String[] threadOf = new String[1];
		final List<StartupPasses.Pass> passes = new ArrayList<StartupPasses.Pass>();
		passes.add(new StartupPasses.Pass("one")
		{
			@Override
			void run() throws Exception
			{
				Thread.sleep(200L);
				threadOf[0] = Thread.currentThread().getName();
				synchronized (ran) { ran.add("one"); }
			}
		});
		passes.add(new StartupPasses.Pass("fails")
		{
			@Override
			void run()
			{
				throw new IllegalStateException("boom");
			}
		});
		passes.add(new StartupPasses.Pass("three")
		{
			@Override
			void run()
			{
				synchronized (ran) { ran.add("three"); }
			}
		});
		StartupPasses.SCHEDULED.set(false);
		final Thread thread = StartupPasses.schedule(passes, "off", null);
		check(thread == null && ran.isEmpty(), "mode off: nothing runs");
		check(!StartupPasses.SCHEDULED.get(), "mode off schedules nothing");
		final Thread started = StartupPasses.schedule(passes, "deferred", null);
		synchronized (ran)
		{
			check(started != null && ran.isEmpty(), "deferred: the call returns before the first pass (slept 200 ms) has run");
		}
		started.join(5000L);
		check(ran.size() == 2 && ran.get(0).equals("one") && ran.get(1).equals("three"), "the passes ran in order and a failing one did not stop the next: " + ran);
		check(StartupPasses.THREAD_NAME.equals(threadOf[0]) && started.isDaemon(), "on a daemon thread of their own");
		check(StartupPasses.schedule(passes, "deferred", null) == null, "scheduled once per server run");
		check("deferred".equals(StartupPasses.mode()), "default mode is deferred");
		System.setProperty(StartupPasses.PROP_MODE, "OFF");
		check("off".equals(StartupPasses.mode()), "the property switches it off");
		System.clearProperty(StartupPasses.PROP_MODE);
		StartupPasses.SCHEDULED.set(false);
	}

	private static void check(final boolean pOk, final String pMessage)
	{
		if (!pOk)
		{
			throw new AssertionError(pMessage);
		}
	}
}
