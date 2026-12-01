package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import com.on.ebx.catalog.core.CatalogKeys;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.ui.Messages;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Creates {@code Alert} rows from inside a running procedure (the triggers' transaction). Sending
 * is not done here: {@code AlertTrigger} launches the dispatch workflow after the row is committed.
 */
public final class CatalogAlerts
{
	private CatalogAlerts()
	{
	}

	/**
	 * Creates the alert of one event, or returns the alert already raised for it (audit D-07). {@code pOccurrence} is what
	 * tells two events on the same subject apart (a day, a breach, a routing); the key is
	 * {@link CatalogKeys#alertKey kind|subject|occurrence}, the subject being the column, else the asset, else the output
	 * port. An alert already there is returned as it is: same event, one alert, one dispatch.
	 */
	public static Adaptation create(final ProcedureContext pContext, final Adaptation pDataset, final String pKind, final String pSeverity,
		final Adaptation pAsset, final Adaptation pColumn, final String pOccurrence, final String pTitle, final String pMessage, final String pRecipients)
		throws OperationException
	{
		return CatalogAlerts.create(pContext, pDataset, pKind, pSeverity, pAsset, pColumn, null, pOccurrence, pTitle, pMessage, pRecipients);
	}

	/**
	 * Lot 26: same as the asset/column overload, plus an optional output port —
	 * used by {@code PortSlaTask} for a {@code SLA} alert, which names a port rather than an asset.
	 */
	public static Adaptation create(final ProcedureContext pContext, final Adaptation pDataset, final String pKind, final String pSeverity,
		final Adaptation pAsset, final Adaptation pColumn, final Adaptation pOutputPort, final String pOccurrence, final String pTitle, final String pMessage,
		final String pRecipients) throws OperationException
	{
		final AdaptationTable alerts = pDataset.getTable(CatalogPaths.ALERT);
		final String key = CatalogAlerts.key(pKind, pAsset, pColumn, pOutputPort, pOccurrence);
		final Adaptation existing = CatalogRecords.alert(pDataset, key);
		if (existing != null)
		{
			return existing;
		}
		final ValueContextForUpdate row = pContext.getContextForNewOccurrence(alerts);
		row.setValue(key, CatalogPaths.Alert.ALERT_KEY);
		row.setValue(pKind, CatalogPaths.Alert.KIND);
		row.setValue(pSeverity, CatalogPaths.Alert.SEVERITY);
		row.setValue(pAsset == null ? null : pAsset.getOccurrencePrimaryKey().format(), CatalogPaths.Alert.ASSET);
		row.setValue(pColumn == null ? null : pColumn.getOccurrencePrimaryKey().format(), CatalogPaths.Alert.COLUMN);
		row.setValue(pOutputPort == null ? null : pOutputPort.getOccurrencePrimaryKey().format(), CatalogPaths.Alert.OUTPUT_PORT);
		row.setValue(CatalogAlerts.cut(pTitle, 255), CatalogPaths.Alert.TITLE);
		row.setValue(CatalogAlerts.cut(pMessage, 4000), CatalogPaths.Alert.MESSAGE);
		row.setValue(pRecipients == null || pRecipients.isEmpty() ? null : CatalogAlerts.cut(pRecipients, 1000), CatalogPaths.Alert.RECIPIENTS);
		row.setValue("NEW", CatalogPaths.Alert.STATUS);
		row.setValue(new Date(), CatalogPaths.Alert.CREATED_AT);
		return pContext.doCreateOccurrence(row, alerts);
	}

	/** The key of an alert: kind|subject|occurrence, the subject being the column, else the asset, else the output port. */
	static String key(final String pKind, final Adaptation pAsset, final Adaptation pColumn, final Adaptation pOutputPort, final String pOccurrence)
	{
		final Adaptation subject = pColumn != null ? pColumn : pAsset != null ? pAsset : pOutputPort;
		return CatalogKeys.alertKey(pKind, subject == null ? null : subject.getOccurrencePrimaryKey().format(), pOccurrence);
	}

	/**
	 * L7c: a stored alert text as the plain text the dispatch mapping sends: rendered in {@code pLocale} (the instance's default),
	 * cut to {@code pMax}; an alert written as plain text by an earlier build is copied as it is. Pure.
	 */
	public static String plainText(final String pStored, final Locale pLocale, final int pMax)
	{
		final String text = CatalogAlerts.render(pStored, pLocale);
		return text == null || text.isEmpty() ? null : CatalogAlerts.cut(text, pMax);
	}

	private static String cut(final String pValue, final int pMax)
	{
		return pValue == null || pValue.length() <= pMax ? pValue : pValue.substring(0, pMax - 1) + "…";
	}

	// ------------------------------------------------------------------ stored texts: a code and its arguments (audit D2-12)

	private static final ObjectMapper JSON = new ObjectMapper();
	private static final String CODED_PREFIX = "{\"k\":\"alert.";

	/**
	 * A text kept as a bundle key ({@code alert.*}) and its arguments, to be rendered in the reader's language by {@link #render}.
	 * An argument is a string, a number, or another coded text ({@link #code}) rendered first. The value is JSON, readable as is.
	 */
	public static String code(final String pKey, final Object... pArgs)
	{
		return CatalogAlerts.node(pKey, pArgs).toString();
	}

	/**
	 * A free text (typed by a person, sent by a caller) as an argument of {@link #code}: it is never read as a coded text, whatever it
	 * starts with.
	 */
	public static String free(final String pText)
	{
		return CatalogAlerts.isCoded(pText) ? " " + pText : pText;
	}

	/** Longest title an alert keeps ({@link #create} cuts there). */
	static final int TITLE_MAX = 255;

	/**
	 * {@link #code} for a title made around one free text (the name of a rule, of an asset): the free text is shortened until the coded
	 * title fits the title field, so that what is stored is never cut in the middle of its JSON (it would then show as stored).
	 */
	public static String title(final String pKey, final String pFree)
	{
		String free = pFree == null ? "" : CatalogAlerts.free(pFree);
		String coded = CatalogAlerts.code(pKey, free);
		while (coded.length() > CatalogAlerts.TITLE_MAX && free.length() > 1)
		{
			free = free.substring(0, Math.max(1, free.length() - (coded.length() - CatalogAlerts.TITLE_MAX) - 1));
			coded = CatalogAlerts.code(pKey, free + "\u2026");
		}
		return coded;
	}

	/** A text made of several coded lines, joined by a line break when rendered. */
	public static String lines(final List<String> pCoded)
	{
		final ObjectNode node = JSON.createObjectNode();
		final ArrayNode parts = node.putArray("l");
		for (final String coded : pCoded)
		{
			parts.add(CatalogAlerts.parse(coded));
		}
		return node.toString();
	}

	private static ObjectNode node(final String pKey, final Object[] pArgs)
	{
		final ObjectNode node = JSON.createObjectNode();
		node.put("k", pKey);
		final ArrayNode args = node.putArray("a");
		for (final Object arg : pArgs)
		{
			if (arg == null) args.addNull();
			else if (arg instanceof Number) args.add(((Number) arg).longValue());
			else if (arg instanceof String && CatalogAlerts.isCoded((String) arg)) args.add(CatalogAlerts.parse((String) arg));
			else args.add(String.valueOf(arg));
		}
		return node;
	}

	private static JsonNode parse(final String pCoded)
	{
		try
		{
			return JSON.readTree(pCoded);
		}
		catch (final java.io.IOException ex)
		{
			throw new IllegalArgumentException("Not a coded alert text: " + pCoded, ex);
		}
	}

	/** True for a text written by {@link #code} or {@link #lines}; an older alert, stored as plain text, is not. */
	public static boolean isCoded(final String pStored)
	{
		return pStored != null && (pStored.startsWith(CODED_PREFIX) || pStored.startsWith("{\"l\":[{\"k\":\"alert."));
	}

	/**
	 * The text of an alert in the reader's language: a coded text is read from the {@code alert.*} bundle keys (English for a
	 * locale the bundle lacks); a text stored as plain text by an earlier build comes back as it is, null as null.
	 */
	public static String render(final String pStored, final Locale pLocale)
	{
		if (!CatalogAlerts.isCoded(pStored))
		{
			return pStored;
		}
		final JsonNode root;
		try
		{
			root = JSON.readTree(pStored);
		}
		catch (final java.io.IOException ex)
		{
			return pStored; // cut by the column length or hand-edited: shown as stored rather than hidden
		}
		return CatalogAlerts.render(root, pLocale);
	}

	private static String render(final JsonNode pNode, final Locale pLocale)
	{
		if (pNode.has("l"))
		{
			final StringBuilder sb = new StringBuilder();
			for (final JsonNode line : pNode.get("l"))
			{
				sb.append(sb.length() > 0 ? "\n" : "").append(CatalogAlerts.render(line, pLocale));
			}
			return sb.toString();
		}
		final List<Object> args = new ArrayList<Object>();
		for (final JsonNode arg : pNode.path("a"))
		{
			if (arg.isNull()) args.add("");
			else if (arg.isObject()) args.add(CatalogAlerts.render(arg, pLocale));
			else if (arg.isNumber()) args.add(Long.valueOf(arg.asLong()));
			else args.add(arg.asText());
		}
		return Messages.get(Messages.class, pLocale, pNode.path("k").asText(), args.toArray());
	}
}
