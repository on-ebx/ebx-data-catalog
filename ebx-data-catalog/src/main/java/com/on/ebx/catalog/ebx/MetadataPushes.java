package com.on.ebx.catalog.ebx;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.CatalogPaths.Asset;
import com.on.ebx.catalog.core.CatalogPaths.Column;
import com.on.ebx.catalog.core.CatalogPaths.MetadataPush;
import com.on.ebx.catalog.core.CatalogPaths.Source;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * 2026-11-27, active metadata: catalog metadata written back to the platform that holds the data. A push is prepared (by a
 * steward, or by an automation rule) as SQL for the platform: descriptions, glossary terms and classification as comments,
 * classification as tags, and column access for a role. A second person, a steward, approves it.
 * <p>
 * 2026-11-30: the catalog no longer connects to platforms. Applying an approved push belongs to the Connectors
 * module, which holds the platform connections and their secrets; it is not part of this release and will be added once proven
 * on a real database. Until then an approved push keeps its SQL for a database administrator, and Apply says so. The role an
 * access restriction names comes from {@code -Debx.catalog.push.role}; without it a push writes comments only.
 */
public final class MetadataPushes
{
	private MetadataPushes()
	{
	}

	/** Prepares a push unless one for the same source and asset is already waiting for approval; returns null then. */
	public static Adaptation prepareIfNone(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pSource, final Adaptation pAsset,
		final List<String> pKinds, final String pRole, final String pOrigin, final String pRuleCode, final String pBy) throws OperationException
	{
		final Request q = pDataset.getTable(CatalogPaths.METADATA_PUSH).createRequest();
		// a draft waits already; or a steward rejected what this rule prepared for the same table: the rule does not insist (2026-12-01)
		q.setXPathFilter("(./status='DRAFT'" + (pRuleCode == null ? "" : " or (./status='REJECTED' and ./automationRule='" + DQOperations.q(pRuleCode) + "')") + ") and ./source='"
			+ DQOperations.q(pSource.getOccurrencePrimaryKey().format()) + "'"
			+ (pAsset == null ? " and osd:is-null(./asset)" : " and ./asset='" + DQOperations.q(pAsset.getOccurrencePrimaryKey().format()) + "'"));
		final RequestResult r = q.execute();
		try
		{
			if (r.nextAdaptation() != null)
			{
				return null;
			}
		}
		finally
		{
			r.close();
		}
		return MetadataPushes.prepare(pContext, pDataset, pSource, pAsset, pKinds, pRole, pOrigin, pRuleCode, pBy);
	}

	/** Prepares a push (status To approve) with its SQL. */
	public static Adaptation prepare(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pSource, final Adaptation pAsset,
		final List<String> pKinds, final String pRole, final String pOrigin, final String pRuleCode, final String pBy) throws OperationException
	{
		// 2026-12-01: a role comes from a free text field of an automation rule or from a JVM option: the rule of the policies route applies
		final String asked = pRole != null && !pRole.trim().isEmpty() ? pRole.trim() : MetadataPushes.defaultRole();
		final String role = PolicyAsCode.validRole(asked) ? asked.trim() : null;
		final List<String> kinds = new ArrayList<String>(pKinds == null || pKinds.isEmpty() ? java.util.Arrays.asList("DESCRIPTIONS", "ACCESS") : pKinds);
		// 2026-11-30: no made-up role; without one, nothing about access is prepared
		if (role == null)
		{
			kinds.remove("ACCESS");
		}
		final List<String> all = MetadataPushes.sql(pDataset, pSource, pAsset, kinds, role);
		if (asked != null && role == null)
		{
			all.add(1, "-- The role given for this push is not a role name (letters, digits, _ . @ -): nothing about access was prepared.");
		}
		final List<String> sql = MetadataPushes.whole(all, MetadataPushes.SQL_MAX);
		final AdaptationTable pushes = pDataset.getTable(CatalogPaths.METADATA_PUSH);
		final ValueContextForUpdate row = pContext.getContextForNewOccurrence(pushes);
		// the title is stored: written in the deployment's language
		final String what = pAsset == null ? CatalogLocales.text("push.everyTable", pSource.getString(Source.LABEL)) : PipelineGate.name(pAsset);
		row.setValue(DQOperations.cut(CatalogLocales.text("push.title", pSource.getString(Source.LABEL), what), 255), MetadataPush.TITLE);
		row.setValue(pSource.getOccurrencePrimaryKey().format(), MetadataPush.SOURCE);
		row.setValue(pAsset == null ? null : pAsset.getOccurrencePrimaryKey().format(), MetadataPush.ASSET);
		row.setValue(new ArrayList<String>(kinds), MetadataPush.KINDS);
		row.setValue(kinds.contains("ACCESS") ? role : null, MetadataPush.ROLE);
		row.setValue("DRAFT", MetadataPush.STATUS);
		row.setValue(pOrigin, MetadataPush.ORIGIN);
		row.setValue(pRuleCode, MetadataPush.AUTOMATION_RULE);
		row.setValue(Integer.valueOf(MetadataPushes.statements(sql)), MetadataPush.STATEMENTS);
		row.setValue(String.join("\n", sql), MetadataPush.SQL_TEXT);
		row.setValue(DQOperations.cut(pBy, 120), MetadataPush.PREPARED_BY);
		row.setValue(new Date(), MetadataPush.PREPARED_AT);
		return pContext.doCreateOccurrence(row, pushes);
	}

	/** The SQL of a push: comment lines (starting with --) and statements, one per line. */
	public static List<String> sql(final Adaptation pDataset, final Adaptation pSource, final Adaptation pAsset, final List<String> pKinds, final String pRole)
	{
		final String platform = pSource.getString(Source.PLATFORM);
		final List<String> out = new ArrayList<String>();
		out.add("-- Catalog metadata for " + PolicyAsCode.oneLine(pSource.getString(Source.LABEL)) + " (" + PolicyAsCode.oneLine(platform) + "), prepared "
			+ new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ENGLISH).format(new Date()) + ". The catalog does not run it: once a second steward has approved it, an administrator of the platform runs it there.");
		final boolean pg = "POSTGRESQL".equals(platform), sf = "SNOWFLAKE".equals(platform), db = "DATABRICKS".equals(platform);
		if (!pg && !sf && !db)
		{
			out.add("-- " + PolicyAsCode.oneLine(platform) + " is not covered: PostgreSQL, Snowflake and Databricks are. Nothing prepared.");
			return out;
		}
		for (final Adaptation asset : MetadataPushes.assets(pDataset, pSource, pAsset))
		{
			final String qn = asset.getString(Asset.QUALIFIED_NAME);
			if (qn == null || qn.contains("/"))
			{
				continue;
			}
			if (!PolicyAsCode.isTable(asset.getString(Asset.KIND)))
			{
				// the statements below are written for tables: a view or a file gets none (2026-12-01)
				out.add("-- " + PolicyAsCode.oneLine(qn) + " is not a table: nothing is written for it.");
				continue;
			}
			final String table = pg ? MetadataPushes.pgName(qn) : sf ? PolicyAsCode.snowflakeName(qn) : PolicyAsCode.databricksName(qn);
			final List<Adaptation> cols = MetadataPushes.columns(pDataset, asset);
			final List<String> part = new ArrayList<String>();
			if (pKinds.contains("DESCRIPTIONS"))
			{
				final String d = asset.getString(Asset.DESCRIPTION);
				if (d != null && !d.trim().isEmpty())
				{
					part.add("COMMENT ON TABLE " + table + " IS " + PolicyAsCode.literal(MetadataPushes.text(d)) + ";");
				}
				for (final Adaptation c : cols)
				{
					final String comment = MetadataPushes.columnComment(pDataset, c);
					if (comment == null)
					{
						continue;
					}
					final String col = c.getString(Column.NAME);
					part.add(pg ? "COMMENT ON COLUMN " + table + "." + PolicyAsCode.quote(col, '"') + " IS " + PolicyAsCode.literal(comment) + ";"
						: sf ? "ALTER TABLE " + table + " MODIFY COLUMN " + PolicyAsCode.quote(col, '"') + " COMMENT " + PolicyAsCode.literal(comment) + ";"
							: "ALTER TABLE " + table + " ALTER COLUMN " + PolicyAsCode.quote(col, '`') + " COMMENT " + PolicyAsCode.literal(comment) + ";");
				}
			}
			if (pKinds.contains("TAGS") && pg)
			{
				part.add("-- PostgreSQL has no column tags: the classification travels in the column comments.");
			}
			if (pKinds.contains("ACCESS") && pg)
			{
				// column privileges: the role keeps every column but the Confidential and Restricted ones (columns not classified yet
				// stay readable: the push withholds what the catalog knows is sensitive, it does not lock what nobody has looked at)
				final List<String> open = new ArrayList<String>();
				boolean anyClosed = false;
				for (final Adaptation c : cols)
				{
					final String n = c.getString(Column.NAME);
					if (n == null || n.contains("/") || n.contains("["))
					{
						continue;
					}
					if (PolicyAsCode.masked(c.getString(Column.SENSITIVITY)))
					{
						anyClosed = true;
					}
					else
					{
						open.add(PolicyAsCode.quote(n, '"'));
					}
				}
				if (anyClosed)
				{
					part.add("REVOKE SELECT ON " + table + " FROM " + PolicyAsCode.quote(pRole, '"') + ";");
					if (!open.isEmpty())
					{
						part.add("GRANT SELECT (" + String.join(", ", open) + ") ON " + table + " TO " + PolicyAsCode.quote(pRole, '"') + ";");
					}
				}
			}
			if (!part.isEmpty())
			{
				out.add("-- " + PolicyAsCode.oneLine(qn));
				out.addAll(part);
			}
		}
		if ((pKinds.contains("TAGS") || pKinds.contains("ACCESS")) && (sf || db))
		{
			// tags and masking policies, for the tables of THIS push and the kinds asked: tags for TAGS, masking for ACCESS (which needs a role)
			for (final String line : PolicyAsCode.script(pDataset, pSource, pAsset, pRole, pKinds.contains("TAGS"), pKinds.contains("ACCESS") && pRole != null).split("\n"))
			{
				if (!line.trim().isEmpty())
				{
					out.add(line);
				}
			}
		}
		if (MetadataPushes.statements(out) == 0)
		{
			out.add("-- Nothing to write: no description, term or classification on these tables yet.");
		}
		return out;
	}

	/** "Legal name · term: Company · classification: Confidential", or null when the catalog knows nothing more than the name. */
	static String columnComment(final Adaptation pDataset, final Adaptation pColumn)
	{
		final String name = pColumn.getString(Column.NAME);
		if (name == null || name.contains("/") || name.contains("["))
		{
			return null;
		}
		final List<String> parts = new ArrayList<String>();
		final String business = pColumn.getString(Column.BUSINESS_NAME);
		final String desc = pColumn.getString(Column.DESCRIPTION);
		if (business != null && !business.trim().isEmpty() && !business.equalsIgnoreCase(name))
		{
			parts.add(MetadataPushes.text(business));
		}
		if (desc != null && !desc.trim().isEmpty())
		{
			parts.add(MetadataPushes.text(desc));
		}
		final String term = pColumn.getString(Column.GLOSSARY_TERM);
		if (term != null)
		{
			final Adaptation t = CatalogRecords.byKey(pDataset, CatalogPaths.GLOSSARY_TERM, term);
			parts.add(CatalogLocales.text("push.comment.term", MetadataPushes.text(t == null ? term : CatalogLocales.label(t, null))));
		}
		final String sens = pColumn.getString(Column.SENSITIVITY);
		if (sens != null)
		{
			parts.add(CatalogLocales.text("push.comment.classification", sens.charAt(0) + sens.substring(1).toLowerCase(Locale.ENGLISH)));
		}
		return parts.isEmpty() ? null : DQOperations.cut("[catalog] " + String.join(" · ", parts), 1000);
	}

	static String text(final String pText)
	{
		return DQOperations.cut(pText.replaceAll("\\s+", " ").trim(), 1000);
	}

	/** public.account → "public"."account". */
	static String pgName(final String pQualified)
	{
		final StringBuilder b = new StringBuilder();
		for (final String part : pQualified.split("\\."))
		{
			if (b.length() > 0)
			{
				b.append('.');
			}
			b.append(PolicyAsCode.quote(part, '"'));
		}
		return b.toString();
	}

	/** The longest SQL a push stores (the field takes more; a script nobody can read is not one a second person approves). */
	static final int SQL_MAX = 200000;

	/**
	 * Pure: the lines kept when the script exceeds {@code pMax} characters: whole lines only, then one comment line saying how many
	 * statements were left out. 2026-12-01: the text was cut in the middle of a statement and the count still said the full number.
	 */
	static List<String> whole(final List<String> pSql, final int pMax)
	{
		int length = 0;
		for (final String line : pSql)
		{
			length += line.length() + 1;
		}
		if (length <= pMax)
		{
			return pSql;
		}
		final List<String> kept = new ArrayList<String>();
		int used = 200; // room for the last line
		for (final String line : pSql)
		{
			if (used + line.length() + 1 > pMax)
			{
				break;
			}
			kept.add(line);
			used += line.length() + 1;
		}
		kept.add("-- CUT: " + (MetadataPushes.statements(pSql) - MetadataPushes.statements(kept)) + " more statement(s) do not fit in one push. Prepare the push table by table.");
		return kept;
	}

	static int statements(final List<String> pSql)
	{
		int n = 0;
		for (final String s : pSql)
		{
			if (!s.trim().isEmpty() && !s.trim().startsWith("--"))
			{
				n++;
			}
		}
		return n;
	}

	static List<Adaptation> assets(final Adaptation pDataset, final Adaptation pSource, final Adaptation pAsset)
	{
		final List<Adaptation> out = new ArrayList<Adaptation>();
		if (pAsset != null)
		{
			out.add(pAsset);
			return out;
		}
		final Request q = pDataset.getTable(CatalogPaths.ASSET).createRequest();
		q.setXPathFilter("./source='" + DQOperations.q(pSource.getOccurrencePrimaryKey().format()) + "' and ./status='ACTIVE'");
		final RequestResult r = q.execute();
		try
		{
			for (Adaptation a; (a = r.nextAdaptation()) != null;)
			{
				out.add(a);
			}
		}
		finally
		{
			r.close();
		}
		return out;
	}

	static List<Adaptation> columns(final Adaptation pDataset, final Adaptation pAsset)
	{
		final List<Adaptation> out = new ArrayList<Adaptation>();
		final Request q = pDataset.getTable(CatalogPaths.COLUMN).createRequest();
		q.setXPathFilter("./asset='" + DQOperations.q(pAsset.getOccurrencePrimaryKey().format()) + "'");
		final RequestResult r = q.execute();
		try
		{
			for (Adaptation c; (c = r.nextAdaptation()) != null;)
			{
				out.add(c);
			}
		}
		finally
		{
			r.close();
		}
		return out;
	}

	/** System property: the platform role an access restriction names; unset: pushes write comments only. */
	public static final String PROP_ROLE = "ebx.catalog.push.role";

	/** The configured role, or null. */
	public static String defaultRole()
	{
		final String r = System.getProperty(MetadataPushes.PROP_ROLE, "").trim();
		return r.isEmpty() ? null : r;
	}

	/**
	 * Pure: why {@code pUser} may not decide a push prepared by {@code pPreparedBy}, as the bundle key of the reason ({@code push.refusal.*}),
	 * or null when they may.
	 */
	static String refusal(final String pUser, final String pPreparedBy, final boolean pSteward)
	{
		return MetadataPushes.refusal(pUser, pPreparedBy, pSteward, null);
	}

	/**
	 * The same, for a push an automation rule prepared: {@code pRuleAuthors} are the logins of who created and who last changed that
	 * rule. 2026-12-01: a steward who writes a rule that prepares a push, then fires it, was approving their own SQL alone.
	 */
	static String refusal(final String pUser, final String pPreparedBy, final boolean pSteward, final java.util.Collection<String> pRuleAuthors)
	{
		final String own = MetadataPushes.refusalOwn(pUser, pPreparedBy, pSteward);
		if (own != null || pRuleAuthors == null)
		{
			return own;
		}
		for (final String author : pRuleAuthors)
		{
			if (author != null && pUser.equalsIgnoreCase(author.trim()))
			{
				return "push.refusal.ruleAuthor";
			}
		}
		return null;
	}

	private static String refusalOwn(final String pUser, final String pPreparedBy, final boolean pSteward)
	{
		if (pUser == null)
		{
			return "push.refusal.anonymous";
		}
		if (!pSteward)
		{
			return "push.refusal.notSteward";
		}
		if (pUser.equalsIgnoreCase(pPreparedBy == null ? "" : pPreparedBy.trim()))
		{
			return "push.refusal.own";
		}
		return null;
	}

	/** A text of the answers below, in the language of the person who acts (the session of the procedure); the deployment's when unknown. */
	private static String t(final ProcedureContext pContext, final String pKey, final Object... pArgs)
	{
		final com.orchestranetworks.service.Session session = pContext == null ? null : pContext.getSession();
		final Locale locale = session == null || session.getLocale() == null ? CatalogLocales.deployment() : session.getLocale();
		return com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, locale, pKey, pArgs);
	}

	/** Approves or rejects a push that waits for approval: by a steward other than the person who prepared it. */
	public static String decide(final ProcedureContext pContext, final Adaptation pPush, final boolean pApprove, final String pUser) throws OperationException
	{
		final String key = pPush.getOccurrencePrimaryKey().format();
		if (!"DRAFT".equals(pPush.getString(MetadataPush.STATUS)))
		{
			return MetadataPushes.t(pContext, "push.notWaiting", key);
		}
		final String refused = MetadataPushes.refusal(pUser, pPush.getString(MetadataPush.PREPARED_BY),
			CatalogRights.has(pContext.getSession(), CatalogRights.Right.STEWARD), MetadataPushes.ruleAuthors(pPush));
		if (refused != null)
		{
			return MetadataPushes.t(pContext, pApprove ? "push.notApproved" : "push.notRejected", key, MetadataPushes.t(pContext, refused));
		}
		ModuleWrites.privileged(pContext, new ModuleWrites.Body()
		{
			@Override
			public void run() throws OperationException
			{
				final ValueContextForUpdate u = pContext.getContext(pPush.getAdaptationName());
				u.setValue(pApprove ? "APPROVED" : "REJECTED", MetadataPush.STATUS);
				u.setValue(DQOperations.cut(pUser, 120), MetadataPush.APPROVED_BY);
				u.setValue(new Date(), MetadataPush.APPROVED_AT);
				pContext.doModifyContent(pPush, u);
			}
		});
		return MetadataPushes.t(pContext, pApprove ? "push.approved" : "push.rejected", key);
	}

	/** Who created and who last changed the automation rule that prepared this push; null for a push prepared by hand. */
	static java.util.List<String> ruleAuthors(final Adaptation pPush)
	{
		final String code = pPush.getString(MetadataPush.AUTOMATION_RULE);
		if (code == null || !DQOperations.hasTable(pPush.getContainer(), CatalogPaths.AUTOMATION_RULE))
		{
			return null;
		}
		final java.util.List<String> out = new ArrayList<String>();
		final Adaptation rule = CatalogRecords.byKey(pPush.getContainer(), CatalogPaths.AUTOMATION_RULE, code);
		if (rule != null)
		{
			if (rule.getCreator() != null)
			{
				out.add(rule.getCreator().getUserId());
			}
			// who last changed it by hand (AutomationRuleTrigger); EBX's "last user" is whoever last fired it
			if (rule.getSchemaNode().getNode(CatalogPaths.AutomationRule.EDITED_BY) != null && rule.getString(CatalogPaths.AutomationRule.EDITED_BY) != null)
			{
				out.add(rule.getString(CatalogPaths.AutomationRule.EDITED_BY));
			}
		}
		return out;
	}
}
