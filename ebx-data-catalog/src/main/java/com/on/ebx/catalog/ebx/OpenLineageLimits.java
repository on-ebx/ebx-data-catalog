package com.on.ebx.catalog.ebx;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.exc.StreamConstraintsException;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * Audit D2-05: the bounds of what the catalog ingests in one call, {@code POST /openlineage} and the JSON-RPC batch of the MCP
 * endpoint. Every bound is a JVM property with a default that no honest emitter reaches; a call over a bound is refused with a
 * code, the bound and the property to raise (see {@link Violation}). The body is read at most one byte past its bound, and only
 * once the caller's right has been checked. The depth is measured by streaming the tokens (Jackson 2.14 has no read constraint
 * of its own), before any tree is built. Pure apart from the property reads.
 * <ul>
 * <li>{@code ebx.catalog.openlineage.maxBodyBytes} (16 MiB)</li>
 * <li>{@code ebx.catalog.openlineage.maxEvents} (500 events per call)</li>
 * <li>{@code ebx.catalog.openlineage.maxFieldsPerEvent} (20000 schema and column-lineage fields per event)</li>
 * <li>{@code ebx.catalog.openlineage.maxJsonDepth} (64)</li>
 * <li>{@code ebx.catalog.mcp.maxBodyBytes} (1 MiB)</li>
 * <li>{@code ebx.catalog.mcp.maxBatch} (20 messages per batch)</li>
 * </ul>
 */
public final class OpenLineageLimits
{
	public static final String PROP_BODY = "ebx.catalog.openlineage.maxBodyBytes";
	public static final String PROP_EVENTS = "ebx.catalog.openlineage.maxEvents";
	public static final String PROP_FIELDS = "ebx.catalog.openlineage.maxFieldsPerEvent";
	public static final String PROP_DEPTH = "ebx.catalog.openlineage.maxJsonDepth";
	public static final String PROP_MCP_BODY = "ebx.catalog.mcp.maxBodyBytes";
	public static final String PROP_MCP_BATCH = "ebx.catalog.mcp.maxBatch";

	public static final String CODE_BODY = "CAT-BODY-TOO-LARGE";
	public static final String CODE_EVENTS = "CAT-EVENTS-TOO-MANY";
	public static final String CODE_FIELDS = "CAT-FIELDS-TOO-MANY";
	public static final String CODE_DEPTH = "CAT-JSON-TOO-DEEP";
	public static final String CODE_MCP_BATCH = "CAT-MCP-BATCH-TOO-LARGE";

	private static final JsonFactory FACTORY = new JsonFactory();

	private OpenLineageLimits()
	{
	}

	/** A refused call: HTTP status, stable code, the bound that was crossed and the property that sets it. */
	public static final class Violation
	{
		public final int status;
		public final String code;
		/** Key of the bundle text ({@code Messages_*.properties}); its arguments are {@link #limit}, {@link #property}. */
		public final String messageKey;
		public final String property;
		public final long limit;

		Violation(final int pStatus, final String pCode, final String pMessageKey, final String pProperty, final long pLimit)
		{
			this.status = pStatus;
			this.code = pCode;
			this.messageKey = pMessageKey;
			this.property = pProperty;
			this.limit = pLimit;
		}
	}

	public static long maxBodyBytes()
	{
		return OpenLineageLimits.value(OpenLineageLimits.PROP_BODY, 16L * 1024L * 1024L);
	}

	public static int maxEvents()
	{
		return (int) OpenLineageLimits.value(OpenLineageLimits.PROP_EVENTS, 500L);
	}

	public static int maxFieldsPerEvent()
	{
		return (int) OpenLineageLimits.value(OpenLineageLimits.PROP_FIELDS, 20000L);
	}

	public static int maxJsonDepth()
	{
		return (int) OpenLineageLimits.value(OpenLineageLimits.PROP_DEPTH, 64L);
	}

	public static long maxMcpBodyBytes()
	{
		return OpenLineageLimits.value(OpenLineageLimits.PROP_MCP_BODY, 1024L * 1024L);
	}

	public static int maxMcpBatch()
	{
		return (int) OpenLineageLimits.value(OpenLineageLimits.PROP_MCP_BATCH, 20L);
	}

	/** The positive whole number of the property, the default when it is absent, blank, not a number or not positive. */
	static long value(final String pProperty, final long pDefault)
	{
		final String raw = System.getProperty(pProperty);
		if (raw == null || raw.trim().isEmpty())
		{
			return pDefault;
		}
		try
		{
			final long parsed = Long.parseLong(raw.trim());
			return parsed > 0L ? parsed : pDefault;
		}
		catch (final NumberFormatException ex)
		{
			return pDefault;
		}
	}

	/** Refusal for a declared {@code Content-Length} over the bound (nothing is read), null otherwise or when unknown. */
	public static Violation declaredLength(final String pContentLength, final long pMax, final String pProperty)
	{
		if (pContentLength == null || pContentLength.trim().isEmpty())
		{
			return null;
		}
		try
		{
			return Long.parseLong(pContentLength.trim()) > pMax ? OpenLineageLimits.tooLarge(pMax, pProperty) : null;
		}
		catch (final NumberFormatException ex)
		{
			return null;
		}
	}

	/** Thrown by {@link #readBounded} when the stream holds more than the bound. */
	public static final class TooLarge extends Exception
	{
		private static final long serialVersionUID = 1L;
		public final Violation violation;

		TooLarge(final Violation pViolation)
		{
			super(pViolation.code);
			this.violation = pViolation;
		}
	}

	/** The stream's bytes; at most {@code pMax + 1} are consumed, and {@link TooLarge} says the stream held more than {@code pMax}. */
	public static byte[] readBounded(final InputStream pIn, final long pMax, final String pProperty) throws IOException, TooLarge
	{
		if (pIn == null)
		{
			return new byte[0];
		}
		final ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(pMax, 8192L));
		final byte[] buffer = new byte[8192];
		long total = 0L;
		while (true)
		{
			final int n = pIn.read(buffer, 0, (int) Math.min(buffer.length, pMax + 1L - total));
			if (n < 0)
			{
				return out.toByteArray();
			}
			total += n;
			if (total > pMax)
			{
				throw new TooLarge(OpenLineageLimits.tooLarge(pMax, pProperty));
			}
			out.write(buffer, 0, n);
		}
	}

	private static Violation tooLarge(final long pMax, final String pProperty)
	{
		return new Violation(413, OpenLineageLimits.CODE_BODY, "rest.limit.body", pProperty, pMax);
	}

	/** Violation for a body nested deeper than the bound, found by streaming its tokens; null when within it or not JSON (the parse reports that). */
	public static Violation checkDepth(final byte[] pBody, final int pMaxDepth)
	{
		int depth = 0;
		try
		{
			final JsonParser parser = OpenLineageLimits.FACTORY.createParser(pBody);
			try
			{
				for (JsonToken t = parser.nextToken(); t != null; t = parser.nextToken())
				{
					if (t == JsonToken.START_OBJECT || t == JsonToken.START_ARRAY)
					{
						depth++;
						if (depth > pMaxDepth)
						{
							return new Violation(400, OpenLineageLimits.CODE_DEPTH, "rest.limit.depth", OpenLineageLimits.PROP_DEPTH, pMaxDepth);
						}
					}
					else if (t == JsonToken.END_OBJECT || t == JsonToken.END_ARRAY)
					{
						depth--;
					}
				}
			}
			finally
			{
				parser.close();
			}
		}
		catch (final JsonParseException notJson)
		{
			return null;
		}
		catch (final StreamConstraintsException overBound)
		{
			// audit X3-08: Jackson (2.15+) refuses a document nested past ITS bound (1000) before this count reaches a bound an operator raised above it:
			// that is the same refusal as ours, coded; any other read constraint (a string or a number too long) is the parse's to report as a 400
			final int jacksonDepth = JsonReadBounds.jackson().getMaxNestingDepth();
			return depth >= jacksonDepth
				? new Violation(400, OpenLineageLimits.CODE_DEPTH, "rest.limit.depth", OpenLineageLimits.PROP_DEPTH, Math.min(pMaxDepth, jacksonDepth)) : null;
		}
		catch (final IOException ex)
		{
			return null;
		}
		return null;
	}

	/** The events of a body: an array, an object with an {@code events} array, or the object itself. */
	public static int eventCount(final JsonNode pBody)
	{
		if (pBody.isArray())
		{
			return pBody.size();
		}
		if (pBody.has("events") && pBody.get("events").isArray())
		{
			return pBody.get("events").size();
		}
		return 1;
	}

	/** Violation when the body holds more events than {@code pMaxEvents} or an event more fields than {@code pMaxFields}; null otherwise. */
	public static Violation checkEvents(final JsonNode pBody, final int pMaxEvents, final int pMaxFields)
	{
		if (OpenLineageLimits.eventCount(pBody) > pMaxEvents)
		{
			return new Violation(413, OpenLineageLimits.CODE_EVENTS, "rest.limit.events", OpenLineageLimits.PROP_EVENTS, pMaxEvents);
		}
		final JsonNode events = pBody.isArray() ? pBody : pBody.has("events") && pBody.get("events").isArray() ? pBody.get("events") : null;
		if (events == null)
		{
			return OpenLineageLimits.fields(pBody, pMaxFields);
		}
		for (final JsonNode event : events)
		{
			final Violation v = OpenLineageLimits.fields(event, pMaxFields);
			if (v != null)
			{
				return v;
			}
		}
		return null;
	}

	/** Schema fields plus column-lineage fields of every input and output of one event. */
	private static Violation fields(final JsonNode pEvent, final int pMaxFields)
	{
		long count = 0L;
		for (final String side : new String[] { "inputs", "outputs" })
		{
			for (final JsonNode dataset : pEvent.path(side))
			{
				count += dataset.path("facets").path("schema").path("fields").size();
				count += dataset.path("facets").path("columnLineage").path("fields").size();
				if (count > pMaxFields)
				{
					return new Violation(413, OpenLineageLimits.CODE_FIELDS, "rest.limit.fields", OpenLineageLimits.PROP_FIELDS, pMaxFields);
				}
			}
		}
		return null;
	}

	/** Violation for a JSON-RPC batch of more than {@code pMax} messages; null otherwise. */
	public static Violation checkBatch(final int pSize, final int pMax)
	{
		return pSize > pMax ? new Violation(400, OpenLineageLimits.CODE_MCP_BATCH, "rest.limit.mcpBatch", OpenLineageLimits.PROP_MCP_BATCH, pMax) : null;
	}
}
