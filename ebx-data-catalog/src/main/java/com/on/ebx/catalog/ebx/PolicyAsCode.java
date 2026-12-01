package com.on.ebx.catalog.ebx;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;

/**
 * 2026-11-26: the catalog's classification as code for the platform that holds the data (data access
 * Management enforcing policies in Snowflake and Databricks). For the source's tables: a sensitivity tag on every classified
 * column and a masking policy on the Confidential and Restricted ones, readable only by the role given. The script is written
 * for a DBA to review and run; the catalog does not run it (grants of approved access requests already go through the
 * source's grant SQL).
 */
public final class PolicyAsCode
{
	private PolicyAsCode()
	{
	}

	/** Written in place of the role when none is given: not a role name of any platform. */
	public static final String ROLE_PLACEHOLDER = "ROLE_TO_SET";

	/** What a role name may hold: the rule of the policies route, applied to every path that writes a role into SQL. */
	public static boolean validRole(final String pRole)
	{
		return pRole != null && pRole.trim().matches("[A-Za-z0-9_.@-]{1,120}");
	}

	/** A text for a {@code --} comment line: on one line, so that nothing after a line break can become a statement. */
	public static String oneLine(final String pText)
	{
		return pText == null ? "" : pText.replaceAll("[\\r\\n\\u0085\\u2028\\u2029]+", " ").trim();
	}

	/** The SQL script for a whole source, tags and masking policies; a comment-only script for a platform not covered. */
	public static String script(final Adaptation pDataset, final Adaptation pSource, final String pUnmaskRole)
	{
		return PolicyAsCode.script(pDataset, pSource, null, pUnmaskRole, true, true);
	}

	/**
	 * The script for a source, or for one of its assets ({@code pAsset} not null), with the classification tags ({@code pTags}), the
	 * masking policies ({@code pMasking}), or both. 2026-12-01: a push for one table carried the whole source, a push of tags alone
	 * carried masking policies, and without a role those masked every classified text column for everybody.
	 */
	public static String script(final Adaptation pDataset, final Adaptation pSource, final Adaptation pAsset, final String pUnmaskRole, final boolean pTags,
		final boolean pMasking)
	{
		final List<String> skipped = new ArrayList<String>();
		final Map<String, List<String[]>> byTable = PolicyAsCode.classified(pDataset, pSource, pAsset, skipped);
		return PolicyAsCode.render(pSource.getString(CatalogPaths.Source.PLATFORM), pSource.getString(CatalogPaths.Source.ID), pUnmaskRole, pTags, pMasking, byTable, skipped,
			new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ENGLISH).format(new Date()));
	}

	/** Pure: the script, from the classified columns per table ({name, sensitivity, data type}) and the assets left out. */
	static String render(final String pPlatform, final String pSourceId, final String pUnmaskRole, final boolean pTags, final boolean pMasking,
		final Map<String, List<String[]>> pByTable, final List<String> pSkipped, final String pGenerated)
	{
		final String platform = pPlatform;
		// no role is assumed. Without one the script names a placeholder no platform has, so it cannot be run by mistake
		final boolean noRole = !PolicyAsCode.validRole(pUnmaskRole);
		final String role = noRole ? PolicyAsCode.ROLE_PLACEHOLDER : pUnmaskRole.trim();
		final StringBuilder b = new StringBuilder();
		b.append("-- Data catalog policies for source ").append(PolicyAsCode.oneLine(pSourceId)).append(" (").append(PolicyAsCode.oneLine(platform)).append(")\n");
		b.append("-- Generated ").append(pGenerated).append(" from the catalog classification. Review, then run as an administrator of the platform.\n");
		if (pMasking)
		{
			b.append("-- Masked for everyone but role ").append(role)
				.append(": TEXT columns classified Confidential or Restricted. A classified column of another type is NOT masked: each is listed at the end.\n");
			if (noRole)
			{
				b.append("-- NO ROLE WAS GIVEN: replace ").append(PolicyAsCode.ROLE_PLACEHOLDER).append(" by the role that may read the values in clear before running this script.\n");
			}
		}
		b.append("\n");
		for (final String s : pSkipped)
		{
			b.append("-- ").append(PolicyAsCode.oneLine(s)).append(" is not a table: nothing is written for it; classify and protect its base tables.\n");
		}
		if (pByTable.isEmpty())
		{
			b.append("-- No classified column on ").append(pSkipped.isEmpty() ? "these tables yet" : "the tables of this script").append(".\n");
			return b.toString();
		}
		if (!pTags && !pMasking)
		{
			return b.toString();
		}
		final List<String> notMasked = new ArrayList<String>();
		if ("SNOWFLAKE".equals(platform))
		{
			if (pTags)
			{
				b.append("CREATE TAG IF NOT EXISTS ebx_sensitivity ALLOWED_VALUES 'PUBLIC', 'INTERNAL', 'CONFIDENTIAL', 'RESTRICTED';\n");
			}
			if (pMasking)
			{
				b.append("CREATE MASKING POLICY IF NOT EXISTS ebx_mask_text AS (val STRING) RETURNS STRING ->\n  CASE WHEN IS_ROLE_IN_SESSION(")
					.append(PolicyAsCode.literal(role)).append(") THEN val ELSE '***MASKED***' END;\n");
			}
			b.append('\n');
			for (final Map.Entry<String, List<String[]>> t : pByTable.entrySet())
			{
				final String table = PolicyAsCode.snowflakeName(t.getKey());
				for (final String[] c : t.getValue())
				{
					final String col = PolicyAsCode.quote(c[0], '"');
					if (pTags)
					{
						b.append("ALTER TABLE ").append(table).append(" MODIFY COLUMN ").append(col).append(" SET TAG ebx_sensitivity = ").append(PolicyAsCode.literal(c[1])).append(";\n");
					}
					if (pMasking && PolicyAsCode.masked(c[1]))
					{
						if (PolicyAsCode.text(c[2]))
						{
							b.append("ALTER TABLE ").append(table).append(" MODIFY COLUMN ").append(col).append(" SET MASKING POLICY ebx_mask_text;\n");
						}
						else
						{
							notMasked.add(t.getKey() + "." + c[0] + " (" + c[2] + ", " + c[1] + ")");
						}
					}
				}
			}
			return PolicyAsCode.withNotMasked(b, notMasked);
		}
		if ("DATABRICKS".equals(platform))
		{
			b.append("-- Unity Catalog: tags on columns").append(pMasking ? ", and a column mask function in the schema of each table" : "").append(".\n");
			if (pMasking)
			{
				final java.util.Set<String> schemas = new java.util.LinkedHashSet<String>();
				for (final String t : pByTable.keySet())
				{
					final int dot = t.lastIndexOf('.');
					if (dot > 0)
					{
						schemas.add(t.substring(0, dot));
					}
				}
				for (final String s : schemas)
				{
					b.append("CREATE FUNCTION IF NOT EXISTS ").append(PolicyAsCode.databricksName(s + ".ebx_mask_text")).append("(val STRING) RETURN CASE WHEN is_account_group_member(")
						.append(PolicyAsCode.literal(role)).append(") THEN val ELSE '***MASKED***' END;\n");
				}
			}
			b.append('\n');
			for (final Map.Entry<String, List<String[]>> t : pByTable.entrySet())
			{
				final String table = PolicyAsCode.databricksName(t.getKey());
				final int dot = t.getKey().lastIndexOf('.');
				final String fn = dot > 0 ? PolicyAsCode.databricksName(t.getKey().substring(0, dot) + ".ebx_mask_text") : "ebx_mask_text";
				for (final String[] c : t.getValue())
				{
					final String col = PolicyAsCode.quote(c[0], '`');
					if (pTags)
					{
						b.append("ALTER TABLE ").append(table).append(" ALTER COLUMN ").append(col).append(" SET TAGS ('ebx_sensitivity' = ").append(PolicyAsCode.literal(c[1])).append(");\n");
					}
					if (pMasking && PolicyAsCode.masked(c[1]))
					{
						if (PolicyAsCode.text(c[2]))
						{
							b.append("ALTER TABLE ").append(table).append(" ALTER COLUMN ").append(col).append(" SET MASK ").append(fn).append(";\n");
						}
						else
						{
							notMasked.add(t.getKey() + "." + c[0] + " (" + c[2] + ", " + c[1] + ")");
						}
					}
				}
			}
			return PolicyAsCode.withNotMasked(b, notMasked);
		}
		b.append("-- Platform ").append(PolicyAsCode.oneLine(platform)).append(" is not covered: Snowflake and Databricks are. The classification below is what it would carry.\n");
		for (final Map.Entry<String, List<String[]>> t : pByTable.entrySet())
		{
			for (final String[] c : t.getValue())
			{
				b.append("-- ").append(PolicyAsCode.oneLine(t.getKey())).append('.').append(PolicyAsCode.oneLine(c[0])).append(": ").append(c[1]).append('\n');
			}
		}
		return b.toString();
	}

	private static String withNotMasked(final StringBuilder pScript, final List<String> pNotMasked)
	{
		for (final String c : pNotMasked)
		{
			pScript.append("-- NOT MASKED (not a text column): ").append(PolicyAsCode.oneLine(c)).append('\n');
		}
		return pScript.toString();
	}

	/**
	 * Table qualified name → {column name, sensitivity, data type} of its classified columns, for the active tables of the source or for
	 * {@code pAsset} alone; an asset that is not a table (a view, a file, a report) goes to {@code pSkipped}.
	 */
	static Map<String, List<String[]>> classified(final Adaptation pDataset, final Adaptation pSource, final Adaptation pAsset, final List<String> pSkipped)
	{
		final Map<String, List<String[]>> out = new LinkedHashMap<String, List<String[]>>();
		final List<Adaptation> assets = new ArrayList<Adaptation>();
		if (pAsset != null)
		{
			assets.add(pAsset);
		}
		else
		{
			final Request q = pDataset.getTable(CatalogPaths.ASSET).createRequest();
			q.setXPathFilter("./source='" + DQOperations.q(pSource.getOccurrencePrimaryKey().format()) + "' and ./status='ACTIVE'");
			final RequestResult found = q.execute();
			try
			{
				for (Adaptation a; (a = found.nextAdaptation()) != null;)
				{
					assets.add(a);
				}
			}
			finally
			{
				found.close();
			}
		}
		for (final Adaptation a : assets)
		{
			final String qn = a.getString(CatalogPaths.Asset.QUALIFIED_NAME);
			if (qn == null)
			{
				continue;
			}
			if (!PolicyAsCode.isTable(a.getString(CatalogPaths.Asset.KIND)))
			{
				pSkipped.add(qn);
				continue;
			}
			final Request cq = pDataset.getTable(CatalogPaths.COLUMN).createRequest();
			cq.setXPathFilter("./asset='" + DQOperations.q(a.getOccurrencePrimaryKey().format()) + "' and osd:is-not-null(./sensitivity)");
			final RequestResult cols = cq.execute();
			try
			{
				for (Adaptation c; (c = cols.nextAdaptation()) != null;)
				{
					final String name = c.getString(CatalogPaths.Column.NAME);
					if (name == null || name.contains("[") || name.contains("/"))
					{
						continue; // nested or array fields: not addressable by a column policy
					}
					out.computeIfAbsent(qn, k -> new ArrayList<String[]>())
						.add(new String[] { name, c.getString(CatalogPaths.Column.SENSITIVITY), c.getString(CatalogPaths.Column.DATA_TYPE) });
				}
			}
			finally
			{
				cols.close();
			}
		}
		return out;
	}

	/** The statements of both generators are written for tables (ALTER TABLE, COMMENT ON TABLE): a view or a file gets none. */
	static boolean isTable(final String pKind)
	{
		return pKind == null || "TABLE".equals(pKind);
	}

	static boolean masked(final String pSensitivity)
	{
		return "CONFIDENTIAL".equals(pSensitivity) || "RESTRICTED".equals(pSensitivity);
	}

	static boolean text(final String pType)
	{
		return pType == null || pType.toUpperCase(Locale.ENGLISH).matches(".*(CHAR|STRING|TEXT).*");
	}

	/** "PUBLIC.COMPANIES" → "PUBLIC"."COMPANIES" (each part quoted, quotes doubled). */
	static String snowflakeName(final String pQualified)
	{
		final StringBuilder b = new StringBuilder();
		for (final String part : pQualified.split("\\."))
		{
			b.append(b.length() == 0 ? "" : ".").append(PolicyAsCode.quote(part, '"'));
		}
		return b.toString();
	}

	static String databricksName(final String pQualified)
	{
		final StringBuilder b = new StringBuilder();
		for (final String part : pQualified.split("\\."))
		{
			b.append(b.length() == 0 ? "" : ".").append(PolicyAsCode.quote(part, '`'));
		}
		return b.toString();
	}

	static String quote(final String pName, final char pQuote)
	{
		return pQuote + pName.replace(String.valueOf(pQuote), String.valueOf(pQuote) + pQuote) + pQuote;
	}

	static String literal(final String pValue)
	{
		return "'" + String.valueOf(pValue).replace("'", "''") + "'";
	}
}
