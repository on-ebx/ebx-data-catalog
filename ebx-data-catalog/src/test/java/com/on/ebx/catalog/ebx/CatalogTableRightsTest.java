package com.on.ebx.catalog.ebx;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.CatalogRights.Right;
import com.on.ebx.catalog.ebx.CatalogTableRights.Access;
import com.on.ebx.catalog.ebx.CatalogTableRights.Policy;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.AccessPermission;
import com.orchestranetworks.service.AccessRule;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.Profile;
import com.orchestranetworks.service.Role;
import com.orchestranetworks.service.Session;

/**
 * Audit D-09 (tables): every table of DataCatalog.xsd has a decided rule, and the decision table holds for each right:
 * hidden without a right, read only below the table's right, the steward fields of Asset, Column and Alert, creation of an
 * access request by a consumer, deletion of the scan tables by ADMINISTER only. What EBX does with the rules needs a
 * repository: see the live test plan in docs/OPERATIONS.md section 4.1. Argument: the path of DataCatalog.xsd.
 */
public final class CatalogTableRightsTest
{
	private CatalogTableRightsTest()
	{
	}

	public static void main(final String[] pArgs) throws Exception
	{
		final String xsd = new String(Files.readAllBytes(Paths.get(pArgs[0])), StandardCharsets.UTF_8);
		CatalogRights.use(new CatalogRights.Grants()
		{
			@Override
			public Map<Profile, Right> byProfile()
			{
				return new HashMap<Profile, Right>();
			}
		});
		CatalogTableRightsTest.everyTableDecided(xsd);
		CatalogTableRightsTest.decisions();
		CatalogTableRightsTest.rules();
		CatalogTableRightsTest.ownRows();
		CatalogTableRightsTest.cache();
		CatalogTableRightsTest.writers();
		CatalogTableRightsTest.printTable();
		System.out.println("PASS: catalog table rights (" + CatalogTableRights.policies().size() + " tables decided, hidden without a right, read only below it, steward fields, "
			+ "creation and deletion, the module's follow-up writes)");
	}

	// ------------------------------------------------------------------ the model

	/** Every table of the XSD has a policy, every policy names a table of the XSD, every steward field is a field of its table. */
	private static void everyTableDecided(final String pXsd)
	{
		final Map<String, String> tables = CatalogTableRightsTest.tables(pXsd);
		check(tables.size() >= 26, "the model has its tables: " + tables.keySet());
		final Set<String> decided = new LinkedHashSet<String>();
		for (final Path path : CatalogTableRights.policies().keySet())
		{
			decided.add(path.getLastStep().format());
		}
		check(decided.equals(tables.keySet()), "one decision per table of DataCatalog.xsd, none for a table it lacks: decided " + decided + ", model " + tables.keySet());
		for (final Policy policy : CatalogTableRights.policies().values())
		{
			check(policy.table.format().equals("/root/" + policy.table.getLastStep().format()), policy.table.format() + " is a table of /root");
			check(policy.reason != null && !policy.reason.trim().isEmpty(), policy.table.format() + " says why");
			final String body = tables.get(policy.table.getLastStep().format());
			for (final String field : policy.stewardFields)
			{
				check(body.contains("<xs:element name=\"" + field + "\""), policy.table.format() + " has the steward field " + field);
			}
		}
		// the delete guards are reachable: the triggers of Asset, LineageEdge, Column and Alert carry them
		check(tables.get("Asset").contains("trigger.AssetAuditTrigger") && tables.get("LineageEdge").contains("trigger.CustomAttributeValueTrigger")
			&& tables.get("Column").contains("trigger.ColumnTrigger") && tables.get("Alert").contains("trigger.AlertTrigger"), "Asset, LineageEdge, Column and Alert have their trigger");
		for (final Class<?> trigger : new Class<?>[] { com.on.ebx.catalog.ebx.trigger.CustomAttributeValueTrigger.class, com.on.ebx.catalog.ebx.trigger.ColumnTrigger.class,
			com.on.ebx.catalog.ebx.trigger.AssetAuditTrigger.class,
			com.on.ebx.catalog.ebx.trigger.AlertTrigger.class })
		{
			check(CatalogTableRightsTest.declares(trigger, "handleBeforeDelete"), trigger.getSimpleName() + " refuses a deletion below ADMINISTER");
		}
	}

	/** Table name -> its XSD text (from its element to the next table). */
	static Map<String, String> tables(final String pXsd)
	{
		final Map<String, String> out = new LinkedHashMap<String, String>();
		final Matcher table = Pattern.compile("<osd:table>").matcher(pXsd);
		final List<int[]> found = new ArrayList<int[]>();
		while (table.find())
		{
			found.add(new int[] { table.start() });
		}
		for (int i = 0; i < found.size(); i++)
		{
			final int at = found.get(i)[0];
			final int element = pXsd.lastIndexOf("<xs:element name=\"", at);
			final String name = pXsd.substring(element + "<xs:element name=\"".length(), pXsd.indexOf('"', element + "<xs:element name=\"".length()));
			final int end = i + 1 < found.size() ? pXsd.lastIndexOf("<xs:element name=\"", found.get(i + 1)[0]) : pXsd.length();
			out.put(name, pXsd.substring(element, Math.max(end, element)));
		}
		return out;
	}

	// ------------------------------------------------------------------ the decision table

	private static final Right[] HOLDERS = { null, Right.CONSUME, Right.STEWARD, Right.OWN, Right.ADMINISTER };

	private static void decisions()
	{
		for (final Policy policy : CatalogTableRights.policies().values())
		{
			for (final Right held : HOLDERS)
			{
				final Access record = CatalogTableRights.decide(held, false, policy.write);
				if (held == null)
				{
					check(record == Access.HIDDEN, policy.table.format() + ": hidden without a right");
				}
				else
				{
					check(record != Access.HIDDEN, policy.table.format() + ": readable with " + held);
				}
				check(CatalogTableRights.decide(held, true, policy.write) == Access.WRITE && CatalogTableRights.decide(held, true, policy.create) == Access.WRITE,
					policy.table.format() + ": the EBX administrator and the system user always write");
			}
		}
		// the case found live on 2026-10-06: a consumer rewrote a domain label
		check(access(CatalogPaths.DOMAIN, Right.CONSUME) == Access.READ && access(CatalogPaths.DOMAIN, Right.OWN) == Access.READ
			&& access(CatalogPaths.DOMAIN, Right.ADMINISTER) == Access.WRITE, "Domain: read only below ADMINISTER");
		for (final Path table : new Path[] { CatalogPaths.TAG, CatalogPaths.PERSON, CatalogPaths.SOURCE, CatalogPaths.JOB, CatalogPaths.RUN,
			CatalogPaths.PROFILE_SNAPSHOT, CatalogPaths.COLUMN_SAMPLE, CatalogPaths.TAGGING_SETTINGS, CatalogPaths.GOVERNANCE_SETTINGS, CatalogPaths.POLICY,
			CatalogPaths.CUSTOM_ATTRIBUTE_DEFINITION, CatalogPaths.PROCESS_WORKFLOW, CatalogPaths.FAVORITE, CatalogPaths.BACKGROUND_TASK })
		{
			check(access(table, Right.OWN) == Access.READ && access(table, Right.ADMINISTER) == Access.WRITE, table.format() + ": ADMINISTER writes");
			check(create(table, Right.OWN) == Access.READ && create(table, Right.ADMINISTER) == Access.WRITE, table.format() + ": ADMINISTER creates");
		}
		for (final Path table : new Path[] { CatalogPaths.TAG_SUGGESTION, CatalogPaths.TERM_SUGGESTION, CatalogPaths.GLOSSARY_TERM })
		{
			check(access(table, Right.CONSUME) == Access.READ && access(table, Right.STEWARD) == Access.WRITE && create(table, Right.STEWARD) == Access.WRITE,
				table.format() + ": STEWARD writes and creates");
		}
		for (final Path table : new Path[] { CatalogPaths.DATA_PRODUCT, CatalogPaths.OUTPUT_PORT, CatalogPaths.PRODUCT_FIELD })
		{
			check(access(table, Right.STEWARD) == Access.READ && access(table, Right.OWN) == Access.WRITE && create(table, Right.OWN) == Access.WRITE,
				table.format() + ": OWN writes and creates");
		}
		// an access request: a consumer files it, then reads it
		check(create(CatalogPaths.ACCESS_REQUEST, Right.CONSUME) == Access.WRITE && access(CatalogPaths.ACCESS_REQUEST, Right.CONSUME) == Access.READ
			&& access(CatalogPaths.ACCESS_REQUEST, Right.OWN) == Access.READ && access(CatalogPaths.ACCESS_REQUEST, Right.ADMINISTER) == Access.WRITE,
			"AccessRequest: CONSUME creates, ADMINISTER modifies");
		check(CatalogTableRights.policy(CatalogPaths.ACCESS_REQUEST).lowest() == Right.CONSUME, "AccessRequest: a consumer's new-record form is writable");
		// Asset, Column, Alert: the steward fields
		final Policy asset = CatalogTableRights.policy(CatalogPaths.ASSET);
		check(CatalogTableRights.field(asset, "businessName", Right.STEWARD, false) == Access.WRITE && CatalogTableRights.field(asset, "tags", Right.STEWARD, false) == Access.WRITE
			&& CatalogTableRights.field(asset, "scanState", Right.STEWARD, false) == Access.WRITE, "a steward curates an asset");
		for (final String scanned : new String[] { "qualifiedName", "source", "owner", "steward", "domain", "readRecipe", "governanceHistory", "customAttributes",
			"tagReviewInstance", "rowCount", "lastRefreshedAt", "status" })
		{
			check(CatalogTableRights.field(asset, scanned, Right.STEWARD, false) == Access.READ && CatalogTableRights.field(asset, scanned, Right.OWN, false) == Access.READ
				&& CatalogTableRights.field(asset, scanned, Right.ADMINISTER, false) == Access.WRITE, "Asset." + scanned + " is written by ADMINISTER only");
		}
		check(CatalogTableRights.field(asset, "businessName", Right.CONSUME, false) == Access.READ && CatalogTableRights.field(asset, "businessName", null, false) == Access.HIDDEN,
			"a consumer reads a steward field, a session without a right does not see it");
		final Policy column = CatalogTableRights.policy(CatalogPaths.COLUMN);
		check(CatalogTableRights.field(column, "glossaryTerm", Right.STEWARD, false) == Access.WRITE && CatalogTableRights.field(column, "dataType", Right.STEWARD, false) == Access.READ
			&& CatalogTableRights.field(column, "lastNullRate", Right.ADMINISTER, false) == Access.WRITE, "a steward links a column to a term, a scan writes its type");
		final Policy alert = CatalogTableRights.policy(CatalogPaths.ALERT);
		check(CatalogTableRights.field(alert, "acknowledgedBy", Right.STEWARD, false) == Access.WRITE && CatalogTableRights.field(alert, "severity", Right.STEWARD, false) == Access.READ,
			"a steward acknowledges an alert, never rewrites it");
		check(CatalogTableRights.field(alert, "feedback", Right.STEWARD, false) == Access.WRITE, "a steward answers Expected or Real issue on an anomaly");
		// data quality round 2: a steward confirms or rejects a suggested lineage edge, the scans write everything else
		final Policy edge = CatalogTableRights.policy(CatalogPaths.LINEAGE_EDGE);
		check(CatalogTableRights.field(edge, "reviewStatus", Right.STEWARD, false) == Access.WRITE && CatalogTableRights.field(edge, "toColumn", Right.STEWARD, false) == Access.READ
			&& CatalogTableRights.field(edge, "active", Right.STEWARD, false) == Access.READ && CatalogTableRights.field(edge, "active", Right.ADMINISTER, false) == Access.WRITE,
			"a steward reviews a suggested edge, never redraws it");
		for (final Policy mixed : new Policy[] { asset, column, alert, edge })
		{
			check(mixed.create == Right.ADMINISTER && mixed.delete == Right.ADMINISTER && mixed.write == Right.STEWARD, mixed.table.format() + ": created and deleted by ADMINISTER");
		}
		int mixedCount = 0;
		for (final Policy policy : CatalogTableRights.policies().values())
		{
			mixedCount += policy.stewardFields.isEmpty() ? 0 : 1;
			if (policy.stewardFields.isEmpty())
			{
				check(policy.delete == policy.write, policy.table.format() + ": deleted by whoever modifies it");
			}
		}
		check(mixedCount == 4, "only Asset, Column, Alert and LineageEdge split their fields");
		// the EBX administrator alone for Access rights
		check(access(CatalogPaths.ACCESS_RIGHT, Right.ADMINISTER) == Access.READ && CatalogTableRights.decide(null, true, null) == Access.WRITE,
			"Access rights: a catalog administrator reads, the EBX administrator writes");
		check(CatalogTableRights.lower(null, Right.OWN) == Right.OWN && CatalogTableRights.lower(Right.STEWARD, Right.ADMINISTER) == Right.STEWARD
			&& CatalogTableRights.lower(null, null) == null, "the narrower right; nobody but the administrator is the widest");
	}

	private static Access access(final Path pTable, final Right pHeld)
	{
		return CatalogTableRights.decide(pHeld, false, CatalogTableRights.policy(pTable).write);
	}

	private static Access create(final Path pTable, final Right pHeld)
	{
		return CatalogTableRights.decide(pHeld, false, CatalogTableRights.policy(pTable).create);
	}

	// ------------------------------------------------------------------ the rules with sessions

	private static void rules()
	{
		final CatalogTableRights.RecordRule domain = new CatalogTableRights.RecordRule(CatalogTableRights.policy(CatalogPaths.DOMAIN), null);
		// a record of the platform cannot be faked offline (Adaptation is sealed): the record answer is base(true, ...), the
		// dataset answer (columns, new record) base(false, ...) or getPermission(null, ...)
		final Adaptation row = null;
		check(domain.base(true, session(false, Role.forSpecificRole(CatalogRights.DEFAULT_CONSUMER))).isReadOnly(), "a consumer reads a domain");
		check(domain.base(true, session(false)).isHidden() && domain.getPermission(row, session(false), null).isHidden(), "a user without a right does not see it");
		check(domain.base(true, session(false, Role.forSpecificRole(CatalogRights.DEFAULT_ADMIN))).isReadWrite(), "a catalog administrator writes it");
		check(domain.base(true, session(false, Profile.ADMINISTRATOR)).isReadWrite() && domain.base(true, session(true)).isReadWrite(),
			"the EBX administrator and the system user write it");
		final CatalogTableRights.RecordRule requests = new CatalogTableRights.RecordRule(CatalogTableRights.policy(CatalogPaths.ACCESS_REQUEST), null);
		final Session consumer = session(false, Role.forSpecificRole(CatalogRights.DEFAULT_CONSUMER));
		check(requests.base(true, consumer).isReadOnly() && requests.getPermission(null, consumer, null).isReadWrite(),
			"a consumer's request is read only once filed; the new-record form is writable");
		check(new CatalogTableRights.CreateRule(CatalogTableRights.policy(CatalogPaths.ACCESS_REQUEST)).getPermission(null).isReadOnly(),
			"a creation without a context writes nothing");
		// the module's earlier rule applies on top, never under
		final AccessRule hide = new AccessRule()
		{
			@Override
			public AccessPermission getPermission(final Adaptation pRecord, final Session pSession, final com.orchestranetworks.schema.SchemaNode pNode)
			{
				return AccessPermission.getHidden();
			}
		};
		final CatalogTableRights.RecordRule favorites = new CatalogTableRights.RecordRule(CatalogTableRights.policy(CatalogPaths.FAVORITE), hide);
		check(favorites.getPermission(row, session(false, Profile.ADMINISTRATOR), null).isHidden(), "the module's own rule still narrows (another user's favorite)");
		final AccessRule broken = new AccessRule()
		{
			@Override
			public AccessPermission getPermission(final Adaptation pRecord, final Session pSession, final com.orchestranetworks.schema.SchemaNode pNode)
			{
				throw new IllegalStateException("cannot tell");
			}
		};
		check(new CatalogTableRights.RecordRule(CatalogTableRights.policy(CatalogPaths.ALERT), broken).getPermission(row, consumer, null).isHidden(),
			"a module rule that cannot answer hides the record");
		check(new CatalogTableRights.AdministeredFieldRule().getPermission(row, session(false, Role.forSpecificRole(CatalogRights.DEFAULT_STEWARD)), null).isReadOnly()
			&& new CatalogTableRights.AdministeredFieldRule().getPermission(row, session(false, Role.forSpecificRole(CatalogRights.DEFAULT_ADMIN)), null).isReadWrite(),
			"a scan field: read only for a steward, written by ADMINISTER");
		// deletion of a scan record
		boolean refused = false;
		try
		{
			CatalogTableRights.refuseDelete(session(false, Role.forSpecificRole(CatalogRights.DEFAULT_STEWARD)), CatalogPaths.COLUMN);
		}
		catch (final OperationException expected)
		{
			refused = true;
		}
		check(refused, "a steward does not delete a column");
		try
		{
			CatalogTableRights.refuseDelete(session(false, Role.forSpecificRole(CatalogRights.DEFAULT_ADMIN)), CatalogPaths.COLUMN);
			CatalogTableRights.refuseDelete(session(true), CatalogPaths.ASSET);
			CatalogTableRights.refuseDelete(session(false, Role.forSpecificRole(CatalogRights.DEFAULT_STEWARD)), CatalogPaths.TAG_SUGGESTION);
		}
		catch (final OperationException unexpected)
		{
			throw new AssertionError("ADMINISTER and the system user delete a scan record, a steward his suggestions: " + unexpected.getMessage());
		}
	}

	// ------------------------------------------------------------------ the rows that belong to one person

	/** 2026-12-01: saved searches, dashboard widgets and page views are their owner's, in the EBX screens and Data Services too. */
	private static void ownRows()
	{
		check(CatalogTableRights.policy(CatalogPaths.SAVED_SEARCH).rows == CatalogTableRights.Rows.OWN_OR_SHARED
			&& CatalogTableRights.policy(CatalogPaths.DASHBOARD_WIDGET).rows == CatalogTableRights.Rows.OWN
			&& CatalogTableRights.policy(CatalogPaths.ASSET_VIEW).rows == CatalogTableRights.Rows.OWN_BELOW_STEWARD, "the three tables whose rows belong to one person say so");
		int owned = 0;
		for (final Policy policy : CatalogTableRights.policies().values())
		{
			owned += policy.rows == CatalogTableRights.Rows.ALL ? 0 : 1;
			final AccessRule extra = CatalogTableRights.extra(policy, null);
			check(policy.rows == CatalogTableRights.Rows.ALL ? extra == null : extra instanceof OwnRowsAccessRule, policy.table.format() + ": the owner rule is registered with the table's policy, and only then");
		}
		check(owned == 3, "and only those three: " + owned);
		final AccessRule earlier = new FavoriteAccessRule();
		final Map<Path, AccessRule> extras = new HashMap<Path, AccessRule>();
		extras.put(CatalogPaths.FAVORITE, earlier);
		check(CatalogTableRights.extra(CatalogTableRights.policy(CatalogPaths.FAVORITE), extras) == earlier, "a table that already had its rule keeps it");
		// a saved search: its owner, and everybody when it is shared
		final CatalogTableRights.Rows shared = CatalogTableRights.Rows.OWN_OR_SHARED, own = CatalogTableRights.Rows.OWN, views = CatalogTableRights.Rows.OWN_BELOW_STEWARD;
		check(OwnRowsAccessRule.visible(shared, "ana", false, "ana", Right.CONSUME, false), "a consumer sees her own saved search");
		check(!OwnRowsAccessRule.visible(shared, "ana", false, "bob", Right.CONSUME, false) && !OwnRowsAccessRule.visible(shared, "ana", false, "bob", Right.STEWARD, false)
			&& !OwnRowsAccessRule.visible(shared, "ana", false, "bob", Right.OWN, false), "nobody below ADMINISTER sees another user's private search");
		check(OwnRowsAccessRule.visible(shared, "ana", true, "bob", Right.CONSUME, false), "a shared search is everybody's to read");
		check(OwnRowsAccessRule.visible(shared, "ana", false, "bob", Right.ADMINISTER, false) && OwnRowsAccessRule.visible(shared, "ana", false, "admin", null, true),
			"a catalog administrator and the EBX administrator see every row");
		// a widget: its owner only; "shared" means nothing there
		check(OwnRowsAccessRule.visible(own, "ana", false, "ana", Right.CONSUME, false) && !OwnRowsAccessRule.visible(own, "ana", true, "bob", Right.OWN, false), "a widget is its owner's");
		// a page view: STEWARD and above see all (the usage page), the others their own
		check(OwnRowsAccessRule.visible(views, "ana", false, "bob", Right.STEWARD, false) && OwnRowsAccessRule.visible(views, "ana", false, "bob", Right.OWN, false),
			"a steward reads every page view");
		check(OwnRowsAccessRule.visible(views, "ana", false, "ana", Right.CONSUME, false) && !OwnRowsAccessRule.visible(views, "ana", false, "bob", Right.CONSUME, false),
			"a consumer reads her own page views only");
		check(!OwnRowsAccessRule.visible(views, null, false, "bob", Right.CONSUME, false) && !OwnRowsAccessRule.visible(own, "ana", false, null, Right.CONSUME, false)
			&& !OwnRowsAccessRule.visible(own, null, false, null, null, false), "a row that names nobody, or a reader without a login: not shown");
		check(OwnRowsAccessRule.visible(CatalogTableRights.Rows.ALL, "ana", false, "bob", Right.CONSUME, false), "a table whose rows are everybody's");
		check("ana".equals(OwnRowsAccessRule.viewer("ana|2026-12-01")) && "a|b".equals(OwnRowsAccessRule.viewer("a|b|2026-12-01")) && OwnRowsAccessRule.viewer(null) == null
			&& OwnRowsAccessRule.viewer("|2026-12-01") == null, "the login of a page view");
		// the columns and a new record: the rule only decides for a record
		final Session consumer = session(false, Role.forSpecificRole(CatalogRights.DEFAULT_CONSUMER));
		check(new OwnRowsAccessRule(CatalogTableRights.policy(CatalogPaths.SAVED_SEARCH)).getPermission(null, consumer, null).isReadOnly(), "nobody edits these rows by hand");
	}

	// ------------------------------------------------------------------ the session cache

	private static void cache()
	{
		final Map<String, Object> attributes = new HashMap<String, Object>();
		final int[] lookups = new int[1];
		final Session session = CatalogTableRightsTest.session(false, attributes, lookups, Role.forSpecificRole(CatalogRights.DEFAULT_STEWARD));
		final CatalogTableRights.Held first = CatalogTableRights.held(session);
		final int afterFirst = lookups[0];
		final CatalogTableRights.Held second = CatalogTableRights.held(session);
		check(first.right == Right.STEWARD && second.right == Right.STEWARD && lookups[0] == afterFirst, "the right is looked up once, then read from the session");
		check(attributes.get(CatalogTableRights.ATTRIBUTE) instanceof String, "kept as a string (no class of the module on a session)");
		final long now = System.currentTimeMillis();
		check(CatalogTableRights.parse("STEWARD|false|" + now, now).right == Right.STEWARD && CatalogTableRights.parse("-|true|" + now, now).ebxAdministrator,
			"a fresh value is read back");
		check(CatalogTableRights.parse("STEWARD|false|" + (now - CatalogTableRights.TTL_MILLIS), now) == null, "a stale value is looked up again");
		check(CatalogTableRights.parse("ROOT|false|" + now, now) == null && CatalogTableRights.parse("x", now) == null && CatalogTableRights.parse(Integer.valueOf(3), now) == null
			&& CatalogTableRights.parse("STEWARD|false|" + (now + 60000L), now) == null, "garbage or a future stamp is not trusted");
	}

	// ------------------------------------------------------------------ the writers kept working

	private static void writers() throws Exception
	{
		// the follow-up writes of a trigger run with all privileges, and the procedure gets its setting back
		final boolean[] privileges = { false };
		final ProcedureContext context = (ProcedureContext) Proxy.newProxyInstance(CatalogTableRightsTest.class.getClassLoader(), new Class<?>[] { ProcedureContext.class },
			new InvocationHandler()
			{
				@Override
				public Object invoke(final Object pProxy, final Method pMethod, final Object[] pArguments)
				{
					if ("isAllPrivileges".equals(pMethod.getName())) return Boolean.valueOf(privileges[0]);
					if ("setAllPrivileges".equals(pMethod.getName())) privileges[0] = ((Boolean) pArguments[0]).booleanValue();
					return CatalogRightsTest.nothing(pMethod);
				}
			});
		final boolean[] during = new boolean[1];
		ModuleWrites.privileged(context, () -> during[0] = privileges[0]);
		check(during[0] && !privileges[0], "with all privileges during the follow-up write, restored after");
		privileges[0] = true;
		try
		{
			ModuleWrites.privileged(context, () -> {
				throw OperationException.createError("refused");
			});
		}
		catch (final OperationException expected)
		{
			// the failure goes on
		}
		check(privileges[0], "restored after a failure too (a procedure that already had all privileges keeps them)");
		for (final Class<?> trigger : new Class<?>[] { com.on.ebx.catalog.ebx.trigger.ColumnTrigger.class, com.on.ebx.catalog.ebx.trigger.AlertTrigger.class,
			com.on.ebx.catalog.ebx.trigger.AccessRequestTrigger.class, com.on.ebx.catalog.ebx.trigger.ColumnSampleTrigger.class, com.on.ebx.catalog.ebx.trigger.JobTrigger.class,
			com.on.ebx.catalog.ebx.trigger.GlossaryTermTrigger.class, com.on.ebx.catalog.ebx.trigger.TagSuggestionTrigger.class,
			com.on.ebx.catalog.ebx.trigger.ProfileSnapshotTrigger.class, com.on.ebx.catalog.ebx.trigger.TermSuggestionTrigger.class })
		{
			check(CatalogTableRightsTest.declares(trigger, "afterCreate") || CatalogTableRightsTest.declares(trigger, "afterModify"),
				trigger.getSimpleName() + " runs its follow-up writes through ModuleWrites");
		}
		// a consumer files a pending request, nothing more
		check(AccessRequests.creationProblem(null, null, false) == null && AccessRequests.creationProblem("PENDING", null, false) == null,
			"a consumer files a pending request");
		check(AccessRequests.creationProblem("GRANTED", null, false) != null && AccessRequests.creationProblem("APPROVED", null, false) != null,
			"a consumer does not file a granted request");
		check(AccessRequests.creationProblem("PENDING", "./grantedAt", false) != null, "nor one carrying its decision");
		check(AccessRequests.creationProblem("GRANTED", "./grantedAt", true) == null, "a catalog administrator may import a decided request");
		check(Arrays.asList(AccessRequests.DECISION_FIELDS).contains(CatalogPaths.AccessRequest.WORKFLOW_INSTANCE)
			&& !Arrays.asList(AccessRequests.DECISION_FIELDS).contains(CatalogPaths.AccessRequest.REASON), "the decision fields, not the request's own");
		// a reviewer without STEWARD decides only the suggestions of the asset under review
		final Map<String, String> assetOf = new HashMap<String, String>();
		assetOf.put("c1|PII", "src:A");
		assetOf.put("c2|PII", "src:B");
		final List<String> kept = TagReviews.keepOfAsset(Arrays.asList("c1|PII", " c2|PII", "unknown", "", null), "src:A", new java.util.function.Function<String, String>()
		{
			@Override
			public String apply(final String pId)
			{
				return assetOf.get(pId);
			}
		});
		check(kept.equals(Arrays.asList("c1|PII")), "only this asset's suggestions: " + kept);
		check(TagReviews.keepOfAsset(Arrays.asList("c1|PII"), null, null).isEmpty(), "no asset, nothing decided");
		check(!TagReviews.writesAsReviewer(null, session(false)) && !TagReviews.writesAsReviewer(null, null), "no asset or no session, no elevation");
	}

	// ------------------------------------------------------------------ the decision table, printed for the docs

	private static void printTable()
	{
		final StringBuilder out = new StringBuilder("table | none | CONSUME | STEWARD | OWN | ADMINISTER | create | delete\n");
		for (final Policy policy : CatalogTableRights.policies().values())
		{
			out.append(policy.table.getLastStep().format());
			for (final Right held : HOLDERS)
			{
				out.append(" | ").append(CatalogTableRights.decide(held, false, policy.write));
			}
			out.append(" | ").append(policy.create == null ? "EBX admin" : policy.create).append(" | ").append(policy.delete == null ? "EBX admin" : policy.delete);
			if (!policy.stewardFields.isEmpty())
			{
				out.append(" (STEWARD writes ").append(policy.stewardFields).append(", the rest ADMINISTER)");
			}
			out.append('\n');
		}
		System.out.print(out);
	}

	// ------------------------------------------------------------------ doubles

	private static boolean declares(final Class<?> pClass, final String pMethod)
	{
		for (final Method method : pClass.getDeclaredMethods())
		{
			if (method.getName().equals(pMethod)) return true;
		}
		return false;
	}

	static Session session(final boolean pSystem, final Profile... pRoles)
	{
		return CatalogTableRightsTest.session(pSystem, null, new int[1], pRoles);
	}

	/** A session that answers who it is and, when {@code pAttributes} is given, keeps attributes; counts the role lookups. */
	static Session session(final boolean pSystem, final Map<String, Object> pAttributes, final int[] pLookups, final Profile... pRoles)
	{
		final Set<Profile> roles = new LinkedHashSet<Profile>(Arrays.asList(pRoles));
		return (Session) Proxy.newProxyInstance(CatalogTableRightsTest.class.getClassLoader(), new Class<?>[] { Session.class }, new InvocationHandler()
		{
			@Override
			public Object invoke(final Object pProxy, final Method pMethod, final Object[] pArguments)
			{
				final String name = pMethod.getName();
				if ("isSystemUser".equals(name)) return Boolean.valueOf(pSystem);
				if ("isUserInRole".equals(name))
				{
					pLookups[0]++;
					return Boolean.valueOf(roles.contains(pArguments[0]));
				}
				if ("getUserReference".equals(name)) return com.orchestranetworks.service.UserReference.forUser("tester");
				if ("getAttribute".equals(name) && pAttributes != null && pArguments.length == 1) return pAttributes.get(pArguments[0]);
				if ("setAttribute".equals(name) && pAttributes != null)
				{
					pAttributes.put((String) pArguments[0], pArguments[1]);
					return null;
				}
				return CatalogRightsTest.nothing(pMethod);
			}
		});
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition) throw new AssertionError(pMessage);
	}
}
