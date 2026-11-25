package com.on.ebx.catalog.ebx;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.base.text.UserMessage;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.SchemaExtensionsContext;
import com.orchestranetworks.schema.SchemaNode;
import com.orchestranetworks.service.AccessPermission;
import com.orchestranetworks.service.AccessRule;
import com.orchestranetworks.service.AccessRuleForCreate;
import com.orchestranetworks.service.AccessRuleForCreateContext;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.Profile;
import com.orchestranetworks.service.Session;

/**
 * Audit D-09 (tables): the rights of the catalog ({@link CatalogRights}) applied to the tables of the DataCatalog dataset
 * themselves, so that the EBX screens and Data Services follow the same model as the module's own entry points. Every
 * table of the model has a decided {@link Policy}:
 * <ul>
 * <li>no catalog right: the rows are hidden;</li>
 * <li>a right below what the table asks: read only;</li>
 * <li>the right the table asks: read-write; on Asset, Column and Alert the fields that are not a steward's
 * ({@link Policy#stewardFields}) stay read only below {@link CatalogRights.Right#ADMINISTER};</li>
 * <li>creation asks its own right (an access request is created by a consumer, read only afterwards), closed field by
 * field; deletion follows the record, and on Asset, Column and Alert asks ADMINISTER (their triggers refuse it).</li>
 * </ul>
 * The system user and the EBX administrator always write, except where a rule of the module says otherwise for
 * everybody (favorites are written by the star, shipped process workflows are duplicated). The rules only restrict:
 * the EBX permissions of the dataspace and dataset still apply on top, and a procedure run with all privileges (the
 * installer, KeyMigration, the workflow steps, the module's own routes after their checks, the follow-up writes of the
 * triggers: {@link ModuleWrites}) is not concerned.
 * <p>
 * A session's right is looked up once per {@link #TTL_MILLIS} (kept on the session), because EBX asks a rule for every
 * record and every field it shows.
 */
public final class CatalogTableRights
{
	private CatalogTableRights()
	{
	}

	/** What a session gets on a table, a record or a field. */
	public enum Access
	{
		HIDDEN, READ, WRITE
	}

	/** The decision for one table. A null right means: the EBX administrator (and the system user) only. */
	public static final class Policy
	{
		public final Path table;
		/** Modify an existing record (and delete it, unless {@link #delete} says otherwise). */
		public final CatalogRights.Right write;
		/** Create a record. */
		public final CatalogRights.Right create;
		/** Delete a record. */
		public final CatalogRights.Right delete;
		/**
		 * When not empty, the record is written with {@link #write} but only these fields are: every other field asks
		 * {@link CatalogRights.Right#ADMINISTER} (field names of the table, first level).
		 */
		public final Set<String> stewardFields;
		/** Why, in a few words (the decision table of the docs and of the test). */
		public final String reason;

		Policy(final Path pTable, final CatalogRights.Right pWrite, final CatalogRights.Right pCreate, final CatalogRights.Right pDelete, final String[] pStewardFields,
			final String pReason)
		{
			this.table = pTable;
			this.write = pWrite;
			this.create = pCreate;
			this.delete = pDelete;
			this.stewardFields = Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(pStewardFields)));
			this.reason = pReason;
		}

		/** The narrowest right that writes something in the table (the answer for its columns and for a new record). */
		CatalogRights.Right lowest()
		{
			return CatalogTableRights.lower(this.write, this.create);
		}
	}

	private static final String[] NONE = {};
	/**
	 * The fields of an asset a steward curates (the deduced-scan confirmation of the MDM Factory included); the others come
	 * from the scans and the module. Custom attribute values are not among them: CustomAttributeValueTrigger already asks
	 * ADMINISTER for them.
	 */
	static final String[] ASSET_STEWARD_FIELDS = { "businessName", "description", "sensitivity", "tags", "scanState", "scanConfirmedBy", "scanConfirmedAt" };
	/** The fields of a column a steward curates. */
	static final String[] COLUMN_STEWARD_FIELDS = { "businessName", "description", "glossaryTerm", "sensitivity", "tags" };
	/** The acknowledgement of an alert. */
	static final String[] ALERT_STEWARD_FIELDS = { "status", "acknowledgedBy", "acknowledgedAt" };

	private static final Map<Path, Policy> POLICIES;
	static
	{
		final CatalogRights.Right consume = CatalogRights.Right.CONSUME, steward = CatalogRights.Right.STEWARD, own = CatalogRights.Right.OWN,
			admin = CatalogRights.Right.ADMINISTER;
		final Map<Path, Policy> map = new LinkedHashMap<Path, Policy>();
		CatalogTableRights.put(map, CatalogPaths.DOMAIN, admin, admin, admin, NONE, "governance structure: owner and steward of a domain decide access requests");
		CatalogTableRights.put(map, CatalogPaths.TAG, admin, admin, admin, NONE, "tag catalogue: detection patterns, sensitivity, policy bindings");
		CatalogTableRights.put(map, CatalogPaths.TAGGING_SETTINGS, admin, admin, admin, NONE, "settings (wave 6)");
		CatalogTableRights.put(map, CatalogPaths.PERSON, admin, admin, admin, NONE, "people and the EBX profile that acts for them (who approves what)");
		CatalogTableRights.put(map, CatalogPaths.GOVERNANCE_SETTINGS, admin, admin, admin, NONE, "settings (wave 6)");
		CatalogTableRights.put(map, CatalogPaths.FAVORITE, admin, admin, admin, NONE, "written by the star with all privileges; each user sees their own rows (FavoriteAccessRule)");
		CatalogTableRights.put(map, CatalogPaths.PROCESS_WORKFLOW, admin, admin, admin, NONE, "which workflow runs a process; shipped rows read only for all (ProcessWorkflowAccessRule)");
		CatalogTableRights.put(map, CatalogPaths.GLOSSARY_TERM, steward, steward, steward, NONE, "glossary: stewards draft and link terms");
		CatalogTableRights.put(map, CatalogPaths.SOURCE, admin, admin, admin, NONE, "connections, scan filters, grant and revoke SQL");
		CatalogTableRights.put(map, CatalogPaths.ASSET, steward, admin, admin, ASSET_STEWARD_FIELDS, "scan results; a steward curates names, descriptions, sensitivity, tags");
		CatalogTableRights.put(map, CatalogPaths.COLUMN, steward, admin, admin, COLUMN_STEWARD_FIELDS, "scan results; a steward curates names, descriptions, term, sensitivity, tags");
		CatalogTableRights.put(map, CatalogPaths.JOB, admin, admin, admin, NONE, "scan and OpenLineage results");
		CatalogTableRights.put(map, CatalogPaths.RUN, admin, admin, admin, NONE, "scan and OpenLineage results");
		CatalogTableRights.put(map, CatalogPaths.LINEAGE_EDGE, admin, admin, admin, NONE, "scan and OpenLineage results");
		CatalogTableRights.put(map, CatalogPaths.PROFILE_SNAPSHOT, admin, admin, admin, NONE, "profiling results");
		CatalogTableRights.put(map, CatalogPaths.ALERT, steward, admin, admin, ALERT_STEWARD_FIELDS, "raised by the module; a steward acknowledges; access alerts stay with their decider (AlertAccessRule)");
		CatalogTableRights.put(map, CatalogPaths.TAG_SUGGESTION, steward, steward, steward, NONE, "the steward's review");
		CatalogTableRights.put(map, CatalogPaths.TERM_SUGGESTION, steward, steward, steward, NONE, "the steward's review");
		CatalogTableRights.put(map, CatalogPaths.COLUMN_SAMPLE, admin, admin, admin, NONE, "sample results");
		CatalogTableRights.put(map, CatalogPaths.DATA_PRODUCT, own, own, own, NONE, "data products");
		CatalogTableRights.put(map, CatalogPaths.ACCESS_REQUEST, admin, consume, admin, NONE, "a consumer files a request (for themselves, AccessRequestTrigger); the workflow decides it");
		CatalogTableRights.put(map, CatalogPaths.CUSTOM_ATTRIBUTE_DEFINITION, admin, admin, admin, NONE, "settings (wave 6)");
		CatalogTableRights.put(map, CatalogPaths.POLICY, admin, admin, admin, NONE, "settings (wave 6)");
		CatalogTableRights.put(map, CatalogPaths.OUTPUT_PORT, own, own, own, NONE, "the channels of a data product");
		CatalogTableRights.put(map, CatalogPaths.PRODUCT_FIELD, own, own, own, NONE, "the published fields of a data product");
		CatalogTableRights.put(map, CatalogPaths.ACCESS_RIGHT, null, null, null, NONE, "who uses the catalog: the EBX administrator alone (wave 6)");
		CatalogTableRights.put(map, CatalogPaths.BACKGROUND_TASK, admin, admin, admin, NONE,
			"background tasks: written by the module only; each user reads their own, ADMINISTER all (BackgroundTaskAccessRule)");
		POLICIES = Collections.unmodifiableMap(map);
	}

	private static void put(final Map<Path, Policy> pMap, final Path pTable, final CatalogRights.Right pWrite, final CatalogRights.Right pCreate,
		final CatalogRights.Right pDelete, final String[] pStewardFields, final String pReason)
	{
		pMap.put(pTable, new Policy(pTable, pWrite, pCreate, pDelete, pStewardFields, pReason));
	}

	/** Every table of the model and its decision. */
	public static Map<Path, Policy> policies()
	{
		return CatalogTableRights.POLICIES;
	}

	/** The decision for a table, null for a table nobody decided (the test refuses that). */
	public static Policy policy(final Path pTable)
	{
		return pTable == null ? null : CatalogTableRights.POLICIES.get(pTable);
	}

	// ------------------------------------------------------------------ pure decisions

	/** The narrower of two rights; null (EBX administrator only) is wider than any right. Pure. */
	static CatalogRights.Right lower(final CatalogRights.Right pA, final CatalogRights.Right pB)
	{
		if (pA == null) return pB;
		if (pB == null) return pA;
		return pA.ordinal() <= pB.ordinal() ? pA : pB;
	}

	/**
	 * What a session that holds {@code pGranted} (null: no catalog right) gets where {@code pNeeded} is asked (null: the
	 * EBX administrator only). Pure.
	 */
	public static Access decide(final CatalogRights.Right pGranted, final boolean pEbxAdministrator, final CatalogRights.Right pNeeded)
	{
		if (pEbxAdministrator)
		{
			return Access.WRITE;
		}
		if (pGranted == null)
		{
			return Access.HIDDEN;
		}
		return pNeeded != null && pGranted.covers(pNeeded) ? Access.WRITE : Access.READ;
	}

	/** What a holder gets on a field of a table: the record's answer, narrowed to ADMINISTER outside the steward fields. Pure. */
	public static Access field(final Policy pPolicy, final String pField, final CatalogRights.Right pGranted, final boolean pEbxAdministrator)
	{
		final Access record = CatalogTableRights.decide(pGranted, pEbxAdministrator, pPolicy.write);
		if (pPolicy.stewardFields.isEmpty() || pPolicy.stewardFields.contains(pField) || record != Access.WRITE)
		{
			return record;
		}
		return CatalogTableRights.decide(pGranted, pEbxAdministrator, CatalogRights.Right.ADMINISTER);
	}

	// ------------------------------------------------------------------ the session

	/** Session attribute holding {@code <right or ->|<ebx admin>|<millis>}: a string, so that a reload of the module leaves no class behind. */
	static final String ATTRIBUTE = "ebx-data-catalog.tableRights";
	static final long TTL_MILLIS = 5000L;

	/** The right of a session and whether it is the EBX administrator or the system user, as the rules see them. */
	static final class Held
	{
		final CatalogRights.Right right;
		final boolean ebxAdministrator;

		Held(final CatalogRights.Right pRight, final boolean pEbxAdministrator)
		{
			this.right = pRight;
			this.ebxAdministrator = pEbxAdministrator;
		}

		Access access(final CatalogRights.Right pNeeded)
		{
			return CatalogTableRights.decide(this.right, this.ebxAdministrator, pNeeded);
		}
	}

	/** Null for no session (EBX evaluating a rule outside any user's request). Never throws: a session that cannot answer holds nothing. */
	static Held held(final Session pSession)
	{
		if (pSession == null)
		{
			return null;
		}
		final long now = System.currentTimeMillis();
		try
		{
			final Held cached = CatalogTableRights.parse(pSession.getAttribute(CatalogTableRights.ATTRIBUTE), now);
			if (cached != null)
			{
				return cached;
			}
		}
		catch (final RuntimeException ex)
		{
			// a session that keeps no attribute: computed every time
		}
		boolean administrator;
		try
		{
			administrator = pSession.isSystemUser() || pSession.isUserInRole(Profile.ADMINISTRATOR);
		}
		catch (final RuntimeException ex)
		{
			administrator = false;
		}
		final Held held = new Held(CatalogRights.granted(pSession), administrator);
		try
		{
			pSession.setAttribute(CatalogTableRights.ATTRIBUTE, CatalogTableRights.format(held, now));
		}
		catch (final RuntimeException ex)
		{
			// not kept: computed again next time
		}
		return held;
	}

	static String format(final Held pHeld, final long pNow)
	{
		return (pHeld.right == null ? "-" : pHeld.right.name()) + "|" + pHeld.ebxAdministrator + "|" + pNow;
	}

	/** The cached value when it is still fresh, null otherwise. Pure. */
	static Held parse(final Object pValue, final long pNow)
	{
		if (!(pValue instanceof String))
		{
			return null;
		}
		final String[] parts = ((String) pValue).split("\\|");
		if (parts.length != 3)
		{
			return null;
		}
		try
		{
			final long at = Long.parseLong(parts[2]);
			if (pNow < at || pNow - at >= CatalogTableRights.TTL_MILLIS)
			{
				return null;
			}
			final CatalogRights.Right right = "-".equals(parts[0]) ? null : CatalogRights.Right.named(parts[0]);
			if (right == null && !"-".equals(parts[0]))
			{
				return null;
			}
			return new Held(right, Boolean.parseBoolean(parts[1]));
		}
		catch (final NumberFormatException ex)
		{
			return null;
		}
	}

	static AccessPermission permission(final Access pAccess, final CatalogRights.Right pNeeded)
	{
		if (pAccess == Access.WRITE)
		{
			return AccessPermission.getReadWrite();
		}
		if (pAccess == Access.HIDDEN)
		{
			return AccessPermission.getHidden();
		}
		return AccessPermission.getReadOnly(CatalogTableRights.readOnlyReason(pNeeded));
	}

	static UserMessage readOnlyReason(final CatalogRights.Right pNeeded)
	{
		// wave 10 (D-23 leftover): shown by EBX next to a read-only field, in the reader's language
		return pNeeded == null ? com.on.ebx.catalog.ebx.ui.Messages.getInfo(com.on.ebx.catalog.ebx.ui.Messages.class, "rule.table.adminOnly")
			: com.on.ebx.catalog.ebx.ui.Messages.getInfo(com.on.ebx.catalog.ebx.ui.Messages.class, "rule.table.needs", pNeeded.name(), CatalogRights.roleFor(pNeeded));
	}

	// ------------------------------------------------------------------ the rules

	/** On the records of a table (and, for the dataset context, on its columns and on a new record). */
	static final class RecordRule implements AccessRule
	{
		final Policy policy;
		/** A rule of the module that already guarded the table (favorites, process workflows, access alerts), applied on top. */
		final AccessRule extra;

		RecordRule(final Policy pPolicy, final AccessRule pExtra)
		{
			this.policy = pPolicy;
			this.extra = pExtra;
		}

		@Override
		public AccessPermission getPermission(final Adaptation pRecord, final Session pSession, final SchemaNode pNode)
		{
			AccessPermission permission = this.base(pRecord != null && pRecord.isTableOccurrence(), pSession);
			if (this.extra != null && !permission.isHidden())
			{
				try
				{
					permission = permission.min(this.extra.getPermission(pRecord, pSession, pNode));
				}
				catch (final RuntimeException ex)
				{
					return AccessPermission.getHidden();
				}
			}
			return permission;
		}

		/** The table's own answer: for an existing record ({@code pRecord}), or for the columns and a new record. */
		AccessPermission base(final boolean pRecord, final Session pSession)
		{
			final CatalogRights.Right needed = pRecord ? this.policy.write : this.policy.lowest();
			final Held held = CatalogTableRights.held(pSession);
			return held == null ? AccessPermission.getReadOnly(CatalogTableRights.readOnlyReason(needed)) : CatalogTableRights.permission(held.access(needed), needed);
		}
	}

	/** On a field of Asset, Column or Alert that is not a steward's: ADMINISTER writes it. */
	static final class AdministeredFieldRule implements AccessRule
	{
		@Override
		public AccessPermission getPermission(final Adaptation pRecord, final Session pSession, final SchemaNode pNode)
		{
			final Held held = CatalogTableRights.held(pSession);
			return held == null ? AccessPermission.getReadOnly(CatalogTableRights.readOnlyReason(CatalogRights.Right.ADMINISTER))
				: CatalogTableRights.permission(held.access(CatalogRights.Right.ADMINISTER), CatalogRights.Right.ADMINISTER);
		}
	}

	/** On each field of a new record: the table's creation right. */
	static final class CreateRule implements AccessRuleForCreate
	{
		final Policy policy;

		CreateRule(final Policy pPolicy)
		{
			this.policy = pPolicy;
		}

		@Override
		public AccessPermission getPermission(final AccessRuleForCreateContext pContext)
		{
			final Held held = CatalogTableRights.held(pContext == null ? null : pContext.getSession());
			return held == null ? AccessPermission.getReadOnly(CatalogTableRights.readOnlyReason(this.policy.create))
				: CatalogTableRights.permission(held.access(this.policy.create), this.policy.create);
		}
	}

	/**
	 * Registers the rules of every decided table present in the model: the record rule (with the module's earlier rule
	 * of the table on top), a creation rule on each field, and the ADMINISTER rule on the non-steward fields of the
	 * tables that have steward fields. A rule set on the table node itself would put the model in error, and one on a
	 * group is ignored: only terminal fields are given one.
	 */
	static void register(final SchemaExtensionsContext pContext, final Map<Path, AccessRule> pExtras)
	{
		final AdministeredFieldRule administered = new AdministeredFieldRule();
		for (final Policy policy : CatalogTableRights.POLICIES.values())
		{
			final SchemaNode table = pContext.getSchemaNode().getNode(policy.table);
			if (table == null)
			{
				continue;
			}
			pContext.setAccessRuleOnOccurrence(policy.table, new RecordRule(policy, pExtras == null ? null : pExtras.get(policy.table)));
			CatalogTableRights.fields(pContext, table.getTableOccurrenceRootNode(), policy, new CreateRule(policy), administered, true);
		}
	}

	private static void fields(final SchemaExtensionsContext pContext, final SchemaNode pNode, final Policy pPolicy, final CreateRule pCreate,
		final AdministeredFieldRule pAdministered, final boolean pFirstLevel)
	{
		final SchemaNode[] children = pNode.getNodeChildren();
		if (children == null)
		{
			return;
		}
		for (final SchemaNode child : children)
		{
			if (child.isAssociationNode() || child.isValueFunction())
			{
				continue;
			}
			if (child.isTerminalValue())
			{
				pContext.setAccessRuleForCreateOnNode(child.getPathInSchema(), pCreate);
				if (!pPolicy.stewardFields.isEmpty() && !(pFirstLevel && pPolicy.stewardFields.contains(child.getPathInSchema().getLastStep().format())))
				{
					pContext.setAccessRuleOnNode(child.getPathInSchema(), pAdministered);
				}
			}
			else if (child.isComplex() && !child.isTableNode())
			{
				CatalogTableRights.fields(pContext, child, pPolicy, pCreate, pAdministered, false);
			}
		}
	}

	// ------------------------------------------------------------------ deletion

	/**
	 * Refuses the deletion of a record of {@code pTable} by a session that may not delete there (the triggers of Asset,
	 * Column, LineageEdge and Alert call it: a steward modifies some fields of those records, he never deletes them).
	 */
	public static void refuseDelete(final Session pSession, final Path pTable) throws OperationException
	{
		final Policy policy = CatalogTableRights.policy(pTable);
		if (policy == null || pSession == null)
		{
			return;
		}
		final Held held = CatalogTableRights.held(pSession);
		if (held != null && held.access(policy.delete) != Access.WRITE)
		{
			throw OperationException.createError(policy.delete == null ? com.on.ebx.catalog.ebx.ui.Messages.getError(com.on.ebx.catalog.ebx.ui.Messages.class, "rule.delete.adminOnly", pTable.format())
				: com.on.ebx.catalog.ebx.ui.Messages.getError(com.on.ebx.catalog.ebx.ui.Messages.class, "rule.delete.needs", pTable.format(), policy.delete.name(), CatalogRights.roleFor(policy.delete)));
		}
	}
}
