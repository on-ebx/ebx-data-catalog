package com.on.ebx.catalog.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * The natural primary keys of the catalog tables that scans and lineage write (audit D-07). Pure: no EBX type, unit
 * tested without a repository ({@code CatalogKeysTest}).
 * <ul>
 * <li>{@code Asset}: {@code assetKey} = {@code source:qualifiedName};</li>
 * <li>{@code Column}: {@code columnKey} = {@code assetKey.name};</li>
 * <li>{@code LineageEdge}: {@code edgeKey} = {@code from>to}, each end the column key, or the asset key when the edge is
 * table-level;</li>
 * <li>{@code Alert}: {@code alertKey} = {@code kind|subject|occurrence};</li>
 * <li>{@code ProfileSnapshot} (column, profileDate) and {@code TagSuggestion} (column, tag) are composite keys built by
 * EBX from the values ({@code AdaptationTable.computePrimaryKey}), never as a string.</li>
 * </ul>
 * These are exactly the formulas ebx-connectors writes in its catalog documents ({@code CatalogOperations},
 * {@code JdbcConnector}, {@code EbxCatalog}...: {@code assetKey = source:qualifiedName}, {@code columnKey = assetKey.COLUMN},
 * {@code edgeKey = (fromColumnKey|fromAssetKey)>(toColumnKey|toAssetKey)}), so that a scan, the OpenLineage import, a
 * trigger and a user creating a row by hand all land on the same row. Names are kept exactly as the source spells them:
 * no trimming, no case change, no escaping. A single-field key needs none: EBX escapes {@code |} and {@code \} only in a
 * key of several fields ({@code PrimaryKeyUtils.appendFieldString}, 6.3), so the formatted key of an asset, a column, an
 * edge or an alert is the raw value, and a foreign key to them holds that raw value too.
 */
public final class CatalogKeys
{
	private CatalogKeys()
	{
	}

	/** {@code maxLength} of the key fields in DataCatalog.xsd (build_xsd.py). */
	public static final int ASSET_KEY_MAX = 560;
	public static final int COLUMN_KEY_MAX = 820;
	public static final int EDGE_KEY_MAX = 1700;
	public static final int ALERT_KEY_MAX = 1200;

	/** {@code source:qualifiedName}; null when either part is missing. The source id is trimmed (ids never hold spaces), the name is not. */
	public static String assetKey(final String pSource, final String pQualifiedName)
	{
		if (CatalogKeys.blank(pSource) || pQualifiedName == null || pQualifiedName.isEmpty())
		{
			return null;
		}
		return pSource.trim() + ":" + pQualifiedName;
	}

	/** {@code assetKey.name}; null when either part is missing. */
	public static String columnKey(final String pAssetKey, final String pName)
	{
		if (CatalogKeys.blank(pAssetKey) || pName == null || pName.isEmpty())
		{
			return null;
		}
		return pAssetKey + "." + pName;
	}

	/**
	 * {@code from>to}: each end is the column key when there is one, the asset key otherwise (a table-level end). Null
	 * when an end has neither.
	 */
	public static String edgeKey(final String pFromAssetKey, final String pFromColumnKey, final String pToAssetKey, final String pToColumnKey)
	{
		final String from = CatalogKeys.blank(pFromColumnKey) ? pFromAssetKey : pFromColumnKey;
		final String to = CatalogKeys.blank(pToColumnKey) ? pToAssetKey : pToColumnKey;
		if (CatalogKeys.blank(from) || CatalogKeys.blank(to))
		{
			return null;
		}
		return from + ">" + to;
	}

	/**
	 * {@code kind|subject|occurrence}: what makes an alert one event. The same event raised twice (a re-profile the same
	 * day, a scan that sees the same type change again, an SLA check that runs every few minutes) gives the same key, so
	 * {@code CatalogAlerts.create} finds it instead of writing a second row. Longer than the field: cut, with a digest of
	 * the whole key so that two long keys never meet.
	 */
	public static String alertKey(final String pKind, final String pSubject, final String pOccurrence)
	{
		final String key = (pKind == null ? "OTHER" : pKind) + "|" + (pSubject == null ? "" : pSubject) + "|" + (pOccurrence == null ? "" : pOccurrence);
		return CatalogKeys.fit(key, CatalogKeys.ALERT_KEY_MAX);
	}

	/** The occurrence of a day, {@code yyyy-MM-dd} in the server's time zone (the zone EBX reads an {@code xs:date} in). */
	public static String day(final Date pDate)
	{
		return pDate == null ? "" : new SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH).format(pDate);
	}

	/** The occurrence of an instant, {@code yyyy-MM-dd'T'HH:mm:ss.SSS} in the server's time zone. */
	public static String instant(final Date pDate)
	{
		return pDate == null ? "" : new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.ENGLISH).format(pDate);
	}

	/** The key itself when it fits; otherwise its first characters, {@code #} and 16 hexadecimal digits of its SHA-256. */
	public static String fit(final String pKey, final int pMax)
	{
		if (pKey == null || pKey.length() <= pMax)
		{
			return pKey;
		}
		final String digest = CatalogKeys.sha256(pKey).substring(0, 16);
		return pKey.substring(0, pMax - 17) + "#" + digest;
	}

	/** An XPath string literal: {@code 'value'}, quotes doubled. */
	public static String literal(final String pValue)
	{
		return "'" + (pValue == null ? "" : pValue.replace("'", "''")) + "'";
	}

	/** {@code ./field='value'} for a string or a foreign key holding a single-field key. */
	public static String equals(final String pField, final String pValue)
	{
		return pField + "=" + CatalogKeys.literal(pValue);
	}

	/** {@code /root/Table[./keyField='key']}: the record path a workflow or a web component is given. */
	public static String recordXPath(final String pTablePath, final String pKeyField, final String pKey)
	{
		return pTablePath + "[" + CatalogKeys.equals(pKeyField, pKey) + "]";
	}

	/**
	 * The asset key a column key starts with, given the column's name: {@code columnKey} minus {@code .name}; null when
	 * the column key was not built by {@link #columnKey} (a connector with its own column identity, SharePoint for
	 * instance).
	 */
	public static String assetKeyOfColumn(final String pColumnKey, final String pName)
	{
		if (pColumnKey == null || pName == null || !pColumnKey.endsWith("." + pName) || pColumnKey.length() <= pName.length() + 1)
		{
			return null;
		}
		return pColumnKey.substring(0, pColumnKey.length() - pName.length() - 1);
	}

	/**
	 * A token made only of {@code [A-Za-z0-9_]}, unique per key, for an HTML id or a JavaScript name built from a key
	 * (a key now holds quotes, spaces, dots, colons...).
	 */
	public static String domToken(final String pKey)
	{
		return "k" + CatalogKeys.sha256(pKey == null ? "" : pKey).substring(0, 20);
	}

	/**
	 * What a request may name as a key (a REST or MCP parameter): not blank, at most {@code pMax} characters, no control
	 * character. Replaces the "digits only" check of the integer ids. Pure.
	 */
	public static boolean plausible(final String pKey, final int pMax)
	{
		if (CatalogKeys.blank(pKey) || pKey.length() > pMax)
		{
			return false;
		}
		for (int i = 0; i < pKey.length(); i++)
		{
			if (Character.isISOControl(pKey.charAt(i))) return false;
		}
		return true;
	}

	static boolean blank(final String pValue)
	{
		return pValue == null || pValue.trim().isEmpty();
	}

	static String sha256(final String pValue)
	{
		try
		{
			final byte[] hash = MessageDigest.getInstance("SHA-256").digest(pValue.getBytes(StandardCharsets.UTF_8));
			final StringBuilder sb = new StringBuilder(hash.length * 2);
			for (final byte b : hash)
			{
				sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
			}
			return sb.toString();
		}
		catch (final NoSuchAlgorithmException ex)
		{
			throw new IllegalStateException(ex);
		}
	}
}
