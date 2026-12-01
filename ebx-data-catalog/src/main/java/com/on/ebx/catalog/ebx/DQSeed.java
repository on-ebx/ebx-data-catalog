package com.on.ebx.catalog.ebx;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.CatalogPaths.DQDimension;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.PrimaryKey;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ValueContextForUpdate;

/** Data quality (2026-11-25): the dimensions seeded at startup (missing rows only; an edited row is never touched). */
public final class DQSeed
{
	/** code, label, description: the seven dimensions of the DAMA framework. */
	static final String[][] DIMENSIONS = {
		{ "COMPLETENESS", "Completeness", "Every record has a value where one is required." },
		{ "VALIDITY", "Validity", "Values are within the allowed range, list or business condition." },
		{ "UNIQUENESS", "Uniqueness", "A value that identifies something appears once." },
		{ "CONFORMITY", "Conformity", "Values follow the expected format, length and pattern." },
		{ "CONSISTENCY", "Consistency", "Values agree with reference data and with the other fields of the record." },
		{ "ACCURACY", "Accuracy", "Values match the real world or an authoritative source." },
		{ "TIMELINESS", "Timeliness", "Data is recent enough for its use." } };

	private DQSeed()
	{
	}

	/** The label a dimension is shipped with, or null for a dimension the administrator added. */
	public static String shippedLabel(final String pCode)
	{
		for (final String[] d : DQSeed.DIMENSIONS)
		{
			if (d[0].equals(pCode))
			{
				return d[1];
			}
		}
		return null;
	}

	/** Creates the missing dimensions; returns how many. */
	/**
	 * 2026-12-01: the settings row of data quality, with every switch OFF, when the table has none. Nothing created it: on a new catalog as
	 * on an upgraded one an administrator had to know that the row must be called {@code DEFAULT}. Returns 1 when created. A row an
	 * administrator deleted comes back, with everything off: it never switches anything on.
	 */
	public static int trustSettings(final ProcedureContext pContext, final Adaptation pDataset) throws OperationException
	{
		if (pDataset.getSchemaNode().getNode(CatalogPaths.TRUST_SETTINGS) == null)
		{
			return 0;
		}
		final AdaptationTable table = pDataset.getTable(CatalogPaths.TRUST_SETTINGS);
		if (table.lookupAdaptationByPrimaryKey(PrimaryKey.parseString("DEFAULT")) != null)
		{
			return 0;
		}
		final ValueContextForUpdate row = pContext.getContextForNewOccurrence(table);
		row.setValue("DEFAULT", CatalogPaths.TrustSettings.CODE);
		row.setValue(Boolean.FALSE, CatalogPaths.TrustSettings.DQ_AUTO_TICKETS);
		row.setValue(Boolean.FALSE, CatalogPaths.TrustSettings.DQ_ALERTS);
		row.setValue(Boolean.FALSE, CatalogPaths.TrustSettings.OBS_ENABLED);
		pContext.doCreateOccurrence(row, table);
		return 1;
	}

	public static int dimensions(final ProcedureContext pContext, final Adaptation pDataset) throws OperationException
	{
		if (pDataset.getSchemaNode().getNode(CatalogPaths.DQ_DIMENSION) == null)
		{
			return 0;
		}
		final AdaptationTable table = pDataset.getTable(CatalogPaths.DQ_DIMENSION);
		int created = 0;
		for (int i = 0; i < DIMENSIONS.length; i++)
		{
			if (table.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(DIMENSIONS[i][0])) != null)
			{
				continue;
			}
			final ValueContextForUpdate row = pContext.getContextForNewOccurrence(table);
			row.setValue(DIMENSIONS[i][0], DQDimension.CODE);
			row.setValue(DIMENSIONS[i][1], DQDimension.LABEL);
			row.setValue(DIMENSIONS[i][2], DQDimension.DESCRIPTION);
			row.setValue(Integer.valueOf(i + 1), DQDimension.POSITION);
			pContext.doCreateOccurrence(row, table);
			created++;
		}
		return created;
	}

	/** System property: create the two example automation rules (inactive) at the next start; unset or false: never created. */
	public static final String SEED_AUTOMATION = "ebx.catalog.seedAutomationExamples";
	/** System property: the database role the example push restricts; unset: the example prepares comments only, no access change. */
	public static final String PUSH_ROLE = MetadataPushes.PROP_ROLE;
	/** System property: run the one-time closing of alerts about access requests decided since; unset or false: not run. */
	public static final String CLOSE_DECIDED_ACCESS_ALERTS = "ebx.catalog.migrate.closeDecidedAccessAlerts";

	/**
	 * Active metadata (2026-11-27): two example automation rules. 2026-11-30: created only when an administrator asks for
	 * them with {@code -Debx.catalog.seedAutomationExamples=true}, always INACTIVE, and never re-created once a rule with that code was
	 * deleted while the property is unset; the push example names no role unless {@code -Debx.catalog.push.role} is set.
	 * "Confidential column to its platform": a column classified Confidential or Restricted prepares a push of its table's comments
	 * and column access to the platform, and tells the asset's owner and steward. "Critical rule blocks pipelines": a high or critical
	 * quality rule falling below acceptable sets the asset's pipeline gate to Block and tells its owner and steward.
	 */
	public static int automationRules(final ProcedureContext pContext, final Adaptation pDataset) throws OperationException
	{
		if (!DQOperations.hasTable(pDataset, CatalogPaths.AUTOMATION_RULE) || !Boolean.getBoolean(DQSeed.SEED_AUTOMATION))
		{
			return 0;
		}
		final String role = System.getProperty(DQSeed.PUSH_ROLE, "").trim();
		final AdaptationTable rules = pDataset.getTable(CatalogPaths.AUTOMATION_RULE);
		int made = 0;
		if (CatalogRecords.byKey(pDataset, CatalogPaths.AUTOMATION_RULE, "CONFIDENTIAL_TO_PLATFORM") == null)
		{
			final ValueContextForUpdate r = pContext.getContextForNewOccurrence(rules);
			r.setValue("CONFIDENTIAL_TO_PLATFORM", CatalogPaths.AutomationRule.CODE);
			r.setValue("Confidential column: restrict it on its platform", CatalogPaths.AutomationRule.NAME);
			r.setValue(Boolean.FALSE, CatalogPaths.AutomationRule.ACTIVE);
			r.setValue("COLUMN_CLASSIFIED", CatalogPaths.AutomationRule.EVENT);
			r.setValue(java.util.Arrays.asList("CONFIDENTIAL", "RESTRICTED"), CatalogPaths.AutomationRule.IF_SENSITIVITY);
			r.setValue(Boolean.TRUE, CatalogPaths.AutomationRule.NOTIFY_OWNERS);
			if (role.isEmpty())
			{
				r.setValue(java.util.Arrays.asList("DESCRIPTIONS"), CatalogPaths.AutomationRule.PREPARE_PUSH);
				r.setValue("When a steward classifies a column Confidential or Restricted, the catalog prepares a push to the platform: the column's comment "
					+ "carries its classification. Name a role in Push for role and add Access to restrict it too. The push waits for approval.", CatalogPaths.AutomationRule.DESCRIPTION);
			}
			else
			{
				r.setValue(java.util.Arrays.asList("DESCRIPTIONS", "ACCESS"), CatalogPaths.AutomationRule.PREPARE_PUSH);
				r.setValue(role, CatalogPaths.AutomationRule.PUSH_ROLE);
				r.setValue("When a steward classifies a column Confidential or Restricted, the catalog prepares a push to the platform: the column's comment "
					+ "carries its classification, and the role " + role + " loses read access to it. The push waits for approval.", CatalogPaths.AutomationRule.DESCRIPTION);
			}
			pContext.doCreateOccurrence(r, rules);
			made++;
		}
		if (CatalogRecords.byKey(pDataset, CatalogPaths.AUTOMATION_RULE, "CRITICAL_RULE_BLOCKS") == null)
		{
			final ValueContextForUpdate r = pContext.getContextForNewOccurrence(rules);
			r.setValue("CRITICAL_RULE_BLOCKS", CatalogPaths.AutomationRule.CODE);
			r.setValue("Critical rule fails: block the pipelines", CatalogPaths.AutomationRule.NAME);
			r.setValue(Boolean.FALSE, CatalogPaths.AutomationRule.ACTIVE);
			r.setValue("DQ_RULE_BAD", CatalogPaths.AutomationRule.EVENT);
			r.setValue("HIGH", CatalogPaths.AutomationRule.IF_MIN_CRITICALITY);
			r.setValue(Boolean.TRUE, CatalogPaths.AutomationRule.NOTIFY_OWNERS);
			r.setValue("BLOCK", CatalogPaths.AutomationRule.SET_GATE);
			r.setValue("When a high or critical quality rule falls below acceptable, the pipelines that ask the catalog before reading the table are stopped until "
				+ "the rule recovers or a steward reopens the gate.", CatalogPaths.AutomationRule.DESCRIPTION);
			pContext.doCreateOccurrence(r, rules);
			made++;
		}
		return made;
	}

	/**
	 * Alerts asking for the decision of an access request that has since been decided are closed. Idempotent. 2026-11-30 (review of #18):
	 * a one-time migration, run only when {@code -Debx.catalog.migrate.closeDecidedAccessAlerts=true}.
	 */
	public static int closeDecidedAccessAlerts(final ProcedureContext pContext, final Adaptation pDataset) throws OperationException
	{
		if (!Boolean.getBoolean(DQSeed.CLOSE_DECIDED_ACCESS_ALERTS))
		{
			return 0;
		}
		final com.onwbp.adaptation.Request q = pDataset.getTable(CatalogPaths.ALERT).createRequest();
		q.setXPathFilter("./kind='ACCESS' and ./status!='ACKNOWLEDGED'");
		final java.util.List<Adaptation> alerts = new java.util.ArrayList<Adaptation>();
		final com.onwbp.adaptation.RequestResult r = q.execute();
		try
		{
			for (Adaptation a; (a = r.nextAdaptation()) != null;)
			{
				alerts.add(a);
			}
		}
		finally
		{
			r.close();
		}
		int n = 0;
		for (final Adaptation a : alerts)
		{
			// the alert key is ACCESS|subject|request <id>|<responsible>|<route> (Stewardship.notifyByAlert, audit D-07)
			final java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\|request (\\d+)\\|").matcher(String.valueOf(a.getString(CatalogPaths.Alert.ALERT_KEY)));
			if (!m.find())
			{
				continue;
			}
			final Adaptation request = CatalogRecords.byKey(pDataset, CatalogPaths.ACCESS_REQUEST, m.group(1));
			final String status = request == null ? null : request.getString(CatalogPaths.AccessRequest.STATUS);
			if (status == null || "PENDING".equals(status))
			{
				continue;
			}
			final com.orchestranetworks.service.ValueContextForUpdate u = pContext.getContext(a.getAdaptationName());
			u.setValue("ACKNOWLEDGED", CatalogPaths.Alert.STATUS);
			u.setValue("decision: " + status, CatalogPaths.Alert.ACKNOWLEDGED_BY);
			u.setValue(new java.util.Date(), CatalogPaths.Alert.ACKNOWLEDGED_AT);
			pContext.doModifyContent(a, u);
			n++;
		}
		return n;
	}
}
