package com.on.ebx.catalog.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * The text side of the promotion contract (ebx-connectors' {@code docs/PROMOTION.md}), pure: the request envelope
 * {@code {"method","params"}}, the answers {@code {"result"}} and {@code {"error":{type,message}}}, the canonical form of an
 * item's data and its SHA-256, and the business keys made of several fields.
 */
public final class PromotionJson
{
	/** Jackson with its default read bounds (JsonReadBoundsTest checks that no mapper of the module loosens them). */
	public static final ObjectMapper MAPPER = new ObjectMapper();

	/** The error types of the contract. */
	public static final String INVALID_REQUEST = "INVALID_REQUEST", FORBIDDEN = "FORBIDDEN", UNAVAILABLE = "UNAVAILABLE", INTERNAL = "INTERNAL";

	/** {@code -Debx.catalog.promotion.maxRequestChars}: the longest request read (a promotion file section), 64 million characters by default. */
	public static final String PROP_MAX_REQUEST = "ebx.catalog.promotion.maxRequestChars";
	static final int DEFAULT_MAX_REQUEST = 64 * 1024 * 1024;

	/** A refusal of the contract: one of its error types and a message in English saying what to do. */
	public static final class Failure extends Exception
	{
		private static final long serialVersionUID = 1L;
		private final String type;

		public Failure(final String pType, final String pMessage)
		{
			super(pMessage);
			this.type = pType;
		}

		public String type()
		{
			return this.type;
		}
	}

	/** One request: its method and its params (an empty object when absent). */
	public static final class Request
	{
		public final String method;
		public final ObjectNode params;

		Request(final String pMethod, final ObjectNode pParams)
		{
			this.method = pMethod;
			this.params = pParams;
		}
	}

	private PromotionJson()
	{
	}

	/** The longest request accepted. */
	public static int maxRequestChars()
	{
		try
		{
			final String value = System.getProperty(PromotionJson.PROP_MAX_REQUEST);
			final int parsed = value == null ? PromotionJson.DEFAULT_MAX_REQUEST : Integer.parseInt(value.trim());
			return parsed > 0 ? parsed : PromotionJson.DEFAULT_MAX_REQUEST;
		}
		catch (final NumberFormatException ex)
		{
			return PromotionJson.DEFAULT_MAX_REQUEST;
		}
	}

	/** Reads the envelope; a refusal says what is wrong with its shape. */
	public static Request request(final String pText) throws Failure
	{
		if (pText == null || pText.trim().isEmpty())
		{
			throw new Failure(PromotionJson.INVALID_REQUEST, "The request is empty: send {\"method\": \"describe|inventory|export|check|import\", \"params\": {}}.");
		}
		if (pText.length() > PromotionJson.maxRequestChars())
		{
			throw new Failure(PromotionJson.INVALID_REQUEST, "The request has " + pText.length() + " characters, more than the " + PromotionJson.maxRequestChars()
				+ " this provider reads (-D" + PromotionJson.PROP_MAX_REQUEST + "): export fewer items at a time.");
		}
		final JsonNode root;
		try
		{
			root = PromotionJson.MAPPER.readTree(pText);
		}
		catch (final Exception ex)
		{
			throw new Failure(PromotionJson.INVALID_REQUEST, "The request is not JSON.");
		}
		if (root == null || !root.isObject())
		{
			throw new Failure(PromotionJson.INVALID_REQUEST, "The request must be one JSON object {\"method\", \"params\"}.");
		}
		final JsonNode method = root.get("method");
		if (method == null || !method.isTextual() || method.asText().trim().isEmpty())
		{
			throw new Failure(PromotionJson.INVALID_REQUEST, "The request has no method: describe, inventory, export, check or import.");
		}
		final JsonNode params = root.get("params");
		if (params != null && !params.isNull() && !params.isObject())
		{
			throw new Failure(PromotionJson.INVALID_REQUEST, "params must be a JSON object.");
		}
		return new Request(method.asText().trim(), params == null || params.isNull() ? PromotionJson.MAPPER.createObjectNode() : (ObjectNode) params);
	}

	/** {@code {"result": …}}. */
	public static ObjectNode result(final JsonNode pResult)
	{
		final ObjectNode out = PromotionJson.MAPPER.createObjectNode();
		out.set("result", pResult);
		return out;
	}

	/** {@code {"error": {"type", "message"}}}. */
	public static ObjectNode error(final String pType, final String pMessage)
	{
		final ObjectNode out = PromotionJson.MAPPER.createObjectNode();
		final ObjectNode error = out.putObject("error");
		error.put("type", pType == null ? PromotionJson.INTERNAL : pType);
		error.put("message", pMessage == null || pMessage.isEmpty() ? "Unexpected error." : pMessage);
		return out;
	}

	/** The answer as text; never throws. */
	public static String write(final JsonNode pNode)
	{
		try
		{
			return PromotionJson.MAPPER.writeValueAsString(pNode);
		}
		catch (final Exception ex)
		{
			return "{\"error\":{\"type\":\"INTERNAL\",\"message\":\"The answer could not be written.\"}}";
		}
	}

	/** The JSON text of a node with the keys of every object sorted, no space: the same text for the same data everywhere. */
	public static String canonical(final JsonNode pNode)
	{
		final StringBuilder out = new StringBuilder();
		PromotionJson.canonical(pNode, out);
		return out.toString();
	}

	private static void canonical(final JsonNode pNode, final StringBuilder pOut)
	{
		if (pNode == null || pNode.isNull() || pNode.isMissingNode())
		{
			pOut.append("null");
		}
		else if (pNode.isObject())
		{
			final List<String> names = new ArrayList<String>();
			for (final Iterator<String> it = pNode.fieldNames(); it.hasNext();)
			{
				names.add(it.next());
			}
			Collections.sort(names);
			pOut.append('{');
			for (int i = 0; i < names.size(); i++)
			{
				if (i > 0)
				{
					pOut.append(',');
				}
				PromotionJson.string(names.get(i), pOut);
				pOut.append(':');
				PromotionJson.canonical(pNode.get(names.get(i)), pOut);
			}
			pOut.append('}');
		}
		else if (pNode.isArray())
		{
			pOut.append('[');
			for (int i = 0; i < pNode.size(); i++)
			{
				if (i > 0)
				{
					pOut.append(',');
				}
				PromotionJson.canonical(pNode.get(i), pOut);
			}
			pOut.append(']');
		}
		else if (pNode.isTextual())
		{
			PromotionJson.string(pNode.asText(), pOut);
		}
		else
		{
			// numbers and booleans: their JSON form (the provider writes every value as text, this is for a file edited by hand)
			pOut.append(pNode.toString());
		}
	}

	private static void string(final String pText, final StringBuilder pOut)
	{
		pOut.append('"');
		for (int i = 0; i < pText.length(); i++)
		{
			final char c = pText.charAt(i);
			switch (c)
			{
				case '"':
					pOut.append("\\\"");
					break;
				case '\\':
					pOut.append("\\\\");
					break;
				case '\n':
					pOut.append("\\n");
					break;
				case '\r':
					pOut.append("\\r");
					break;
				case '\t':
					pOut.append("\\t");
					break;
				default:
					if (c < 0x20)
					{
						pOut.append(String.format("\\u%04x", Integer.valueOf(c)));
					}
					else
					{
						pOut.append(c);
					}
			}
		}
		pOut.append('"');
	}

	/**
	 * The dataspaces a section names, as written in the file (before {@code options.dataspaces} is applied): the dataspace part of
	 * every asset and column key of an EBX source the items point at ({@link PromotionModel#dataspaceOf}), the published fields of a
	 * port included; distinct and sorted, each with {@code exists} as {@code pExists} answers it on the target. An item of an unknown
	 * kind or without data names nothing. Empty when the section names none.
	 */
	public static com.fasterxml.jackson.databind.node.ArrayNode dataspaces(final JsonNode pItems, final java.util.function.Predicate<String> pExists)
	{
		final java.util.TreeSet<String> names = new java.util.TreeSet<String>();
		if (pItems != null && pItems.isArray())
		{
			for (final JsonNode item : pItems)
			{
				final PromotionModel.Kind kind = PromotionModel.kind(item.path("kind").asText(""));
				final JsonNode data = item.get("data");
				if (kind == null || data == null || !data.isObject())
				{
					continue;
				}
				PromotionJson.dataspaces(kind.refs, data, names);
				if (kind.child != null)
				{
					for (final JsonNode child : data.path(kind.child.name))
					{
						PromotionJson.dataspaces(kind.child.refs, child, names);
					}
				}
			}
		}
		final com.fasterxml.jackson.databind.node.ArrayNode out = PromotionJson.MAPPER.createArrayNode();
		for (final String name : names)
		{
			out.addObject().put("name", name).put("exists", pExists != null && pExists.test(name));
		}
		return out;
	}

	private static void dataspaces(final List<PromotionModel.Ref> pRefs, final JsonNode pData, final java.util.Set<String> pNames)
	{
		if (pData == null || !pData.isObject())
		{
			return;
		}
		for (final PromotionModel.Ref ref : pRefs)
		{
			if (ref.target == PromotionModel.Target.ITEM)
			{
				continue;
			}
			final JsonNode value = pData.get(ref.field);
			final List<JsonNode> values = new ArrayList<JsonNode>();
			if (value != null && value.isArray())
			{
				for (final JsonNode v : value)
				{
					values.add(v);
				}
			}
			else if (value != null)
			{
				values.add(value);
			}
			for (final JsonNode v : values)
			{
				final String name = v.isTextual() ? PromotionModel.dataspaceOf(v.asText()) : null;
				if (name != null)
				{
					pNames.add(name);
				}
			}
		}
	}

	/** SHA-256 (hex, lower case) of the canonical form of the data. */
	public static String hash(final JsonNode pData)
	{
		try
		{
			final byte[] digest = MessageDigest.getInstance("SHA-256").digest(PromotionJson.canonical(pData).getBytes(StandardCharsets.UTF_8));
			final StringBuilder out = new StringBuilder(64);
			for (final byte b : digest)
			{
				out.append(String.format("%02x", Integer.valueOf(b & 0xff)));
			}
			return out.toString();
		}
		catch (final NoSuchAlgorithmException ex)
		{
			throw new IllegalStateException("SHA-256 is not available in this JVM", ex);
		}
	}

	/**
	 * A business key made of several field values, joined by {@code |}; a {@code |} or {@code \} inside a value is escaped with a
	 * backslash and an empty value stays empty, so that two different rows never share a key by the way it is written.
	 */
	public static String key(final List<String> pParts)
	{
		final StringBuilder out = new StringBuilder();
		for (int i = 0; i < pParts.size(); i++)
		{
			if (i > 0)
			{
				out.append('|');
			}
			final String part = pParts.get(i) == null ? "" : pParts.get(i);
			out.append(pParts.size() == 1 ? part : part.replace("\\", "\\\\").replace("|", "\\|"));
		}
		return out.toString();
	}
}
