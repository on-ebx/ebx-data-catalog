package com.on.ebx.catalog.ebx;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.mcp.CatalogMcpTools;
import com.on.ebx.catalog.rest.ApprovalResource;
import com.on.ebx.catalog.rest.CatalogMcpEndpoint;
import com.on.ebx.catalog.rest.CatalogResource;
import com.orchestranetworks.rest.inject.SessionContext;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.SchemaExtensionsContext;
import com.orchestranetworks.schema.SchemaNode;
import com.orchestranetworks.service.AccessRule;
import com.orchestranetworks.service.AccessRuleForCreate;
import com.orchestranetworks.service.Profile;
import com.orchestranetworks.service.Role;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.ui.selection.RecordEntitySelection;
import com.orchestranetworks.userservice.declaration.ActivationContextOnRecord;
import com.orchestranetworks.userservice.declaration.ActivationContextOnTableView;
import com.orchestranetworks.userservice.declaration.UserServiceDeclaration;
import com.orchestranetworks.userservice.permission.ServicePermissionRule;
import com.orchestranetworks.userservice.permission.ServicePermissionRuleContext;
import com.orchestranetworks.userservice.permission.UserServicePermission;

/**
 * Audit D-09: the role model of the catalog. Nothing without a right; each right includes the narrower ones; the
 * administrator's table maps existing roles; every MCP tool, REST route, user service and form pane has a decided right
 * and enforces it before touching anything; a tool, route or service nobody classified is closed.
 */
public final class CatalogRightsTest
{
	private CatalogRightsTest()
	{
	}

	public static void main(final String[] pArgs) throws Exception
	{
		CatalogRights.use(CatalogRightsTest.table());
		CatalogRightsTest.resolution();
		CatalogRightsTest.tools();
		CatalogRightsTest.routes();
		CatalogRightsTest.services();
		CatalogRightsTest.settingsTables();
		CatalogRightsTest.vocabulary();
		System.out.println("PASS: catalog rights (closed by default, CONSUME < STEWARD < OWN < ADMINISTER, Access rights table, every MCP tool, REST route, "
			+ "user service and form pane decided and enforced first, unknown ones closed, settings tables guarded)");
	}

	// ------------------------------------------------------------------ who holds what

	private static void resolution()
	{
		final CatalogRights.Right[] all = CatalogRights.Right.values();
		check(Arrays.asList(all).equals(Arrays.asList(CatalogRights.Right.CONSUME, CatalogRights.Right.STEWARD, CatalogRights.Right.OWN, CatalogRights.Right.ADMINISTER)),
			"four rights, narrowest first");
		for (int i = 0; i < all.length; i++)
		{
			for (int j = 0; j < all.length; j++)
			{
				check(all[i].covers(all[j]) == (i >= j), all[i] + " covers " + all[j] + " only when it is wider or equal");
			}
			check(!all[i].covers(null), "no right covers an undecided need");
		}
		check(CatalogRights.Right.named("OWN") == CatalogRights.Right.OWN && CatalogRights.Right.named("own") == null && CatalogRights.Right.named(null) == null,
			"only the stored names are rights");

		check(CatalogRights.granted(null) == null && !CatalogRights.has(null, CatalogRights.Right.CONSUME), "no session, no right");
		check(CatalogRights.granted(session(false)) == null, "an authenticated user without a role gets nothing (deny by default)");
		check(CatalogRights.granted(session(false, Profile.EVERYONE)) == null, "'Everyone' grants nothing until a row says so");
		check(CatalogRights.granted(session(false, Role.forSpecificRole("SomeOtherRole"))) == null, "an unrelated role grants nothing");
		check(CatalogRights.granted(session(false, role(CatalogRights.DEFAULT_CONSUMER))) == CatalogRights.Right.CONSUME, "consumer");
		check(CatalogRights.granted(session(false, role(CatalogRights.DEFAULT_STEWARD))) == CatalogRights.Right.STEWARD, "steward");
		check(CatalogRights.granted(session(false, role(CatalogRights.DEFAULT_OWNER))) == CatalogRights.Right.OWN, "owner");
		check(CatalogRights.granted(session(false, role(CatalogRights.DEFAULT_ADMIN))) == CatalogRights.Right.ADMINISTER, "catalog administrator");
		check(CatalogRights.granted(session(false, Profile.ADMINISTRATOR)) == CatalogRights.Right.ADMINISTER, "the EBX administrator holds every right");
		check(CatalogRights.granted(session(true)) == CatalogRights.Right.ADMINISTER, "the system user (workflow, scheduler, startup) holds every right");
		check(CatalogRights.granted(session(false, role(CatalogRights.DEFAULT_CONSUMER), role(CatalogRights.DEFAULT_OWNER))) == CatalogRights.Right.OWN,
			"the widest default role wins");
		check(CatalogRights.granted(failing()) == null, "a directory that throws grants nothing");

		// the "Access rights" table: an administrator maps roles that already exist
		final Role stewards = Role.forSpecificRole("DataStewards");
		final Role analysts = Role.forSpecificRole("Analysts");
		CatalogRights.use(CatalogRightsTest.table(stewards, CatalogRights.Right.STEWARD, analysts, CatalogRights.Right.CONSUME));
		check(CatalogRights.granted(session(false, stewards)) == CatalogRights.Right.STEWARD, "a mapped role receives its right");
		check(CatalogRights.granted(session(false, analysts, stewards)) == CatalogRights.Right.STEWARD, "the widest row wins, whatever the order");
		check(CatalogRights.granted(session(false, role(CatalogRights.DEFAULT_OWNER), analysts)) == CatalogRights.Right.OWN, "a narrower row never lowers a default role");
		check(CatalogRights.granted(session(false, Role.forSpecificRole("Other"))) == null, "a role absent from the table still gets nothing");
		CatalogRights.use(CatalogRightsTest.table(Profile.EVERYONE, CatalogRights.Right.CONSUME));
		check(CatalogRights.granted(session(false, Profile.EVERYONE)) == CatalogRights.Right.CONSUME, "'Everyone' mapped to CONSUME restores the v1.1.0 reading for all");
		check(!CatalogRights.has(session(false, Profile.EVERYONE), CatalogRights.Right.STEWARD), "and nothing more");
		CatalogRights.use(CatalogRightsTest.table(stewards, null));
		check(CatalogRights.granted(session(false, stewards)) == null, "a row without a right gives nothing");
		CatalogRights.use(null);
		check(CatalogRights.granted(session(false, stewards)) == null && CatalogRights.granted(session(false, role(CatalogRights.DEFAULT_CONSUMER))) == CatalogRights.Right.CONSUME,
			"without a table the default roles still work and nobody else passes");
		CatalogRights.use(new CatalogRights.Grants()
		{
			@Override
			public Map<Profile, CatalogRights.Right> byProfile()
			{
				throw new IllegalStateException("table unavailable");
			}
		});
		check(CatalogRights.granted(session(false, stewards)) == null, "a table that cannot be read gives nothing");
		check(CatalogRights.granted(session(false, Profile.ADMINISTRATOR)) == CatalogRights.Right.ADMINISTER, "the administrator never depends on the table");
		CatalogRights.use(CatalogRightsTest.table());

		// role names: a JVM property renames a default role
		System.setProperty(CatalogRights.PROPERTY_STEWARD, " Governance ");
		check("Governance".equals(CatalogRights.stewardRole()), "the property renames the steward role, trimmed");
		check(CatalogRights.granted(session(false, role("Governance"))) == CatalogRights.Right.STEWARD, "the renamed role is the steward");
		check(CatalogRights.granted(session(false, role(CatalogRights.DEFAULT_STEWARD))) == null, "the replaced default name grants nothing");
		System.clearProperty(CatalogRights.PROPERTY_STEWARD);
		check(CatalogRights.DEFAULT_STEWARD.equals(CatalogRights.stewardRole()), "without the property the default name applies");

		// the refusal names the narrowest role that would have allowed the action
		for (final CatalogRights.Right right : all)
		{
			final String refusal = CatalogRights.refusal("the tool 'x'", right);
			check(refusal.contains(right.name()) && refusal.contains(CatalogRights.roleFor(right)) && refusal.contains("Access rights"), "refusal for " + right + ": " + refusal);
		}
		check(CatalogRights.refusal("x", CatalogRights.Right.CONSUME).contains(CatalogRights.DEFAULT_CONSUMER), "CONSUME names CatalogConsumer");
		check(CatalogRights.refusal("x", null).contains(CatalogRights.DEFAULT_ADMIN), "an undecided need is refused as ADMINISTER");
		check(CatalogRights.mayFileForOthers(session(false, role(CatalogRights.DEFAULT_ADMIN))) && !CatalogRights.mayFileForOthers(session(false, role(CatalogRights.DEFAULT_OWNER))),
			"filing an access request for someone else is a catalog administrator's action");
	}

	// ------------------------------------------------------------------ MCP tools

	private static void tools()
	{
		final Set<String> catalog = new LinkedHashSet<String>();
		for (final CatalogMcpTools.Tool tool : CatalogMcpTools.CATALOG)
		{
			catalog.add(tool.name);
			check(CatalogRights.tools().containsKey(tool.name), "the tool " + tool.name + " has a decided right");
			check(CatalogRights.tool(tool.name) == CatalogRights.Right.CONSUME, "every tool is a metadata read: CONSUME (" + tool.name + ")");
		}
		check(catalog.equals(CatalogRights.tools().keySet()), "no decision for a tool that does not exist: " + CatalogRights.tools().keySet());
		check(CatalogRights.tool("drop_everything") == CatalogRights.Right.ADMINISTER && CatalogRights.tool(null) == CatalogRights.Right.ADMINISTER,
			"an unknown tool is closed (ADMINISTER)");

		// each tool asks its right first, before the dataset is even looked up
		final ObjectMapper json = new ObjectMapper();
		for (final String name : catalog)
		{
			final ObjectNode refused = new CatalogMcpTools(session(false), null, null).invoke(name, json.createObjectNode());
			check(refused.path("error").asText().contains(CatalogRights.DEFAULT_CONSUMER), name + " refuses a user without a right: " + refused);
			final ObjectNode allowed = new CatalogMcpTools(session(false, role(CatalogRights.DEFAULT_CONSUMER)), null, null).invoke(name, json.createObjectNode());
			check(!allowed.path("error").asText().contains("Access denied"), name + " lets a consumer through: " + allowed);
		}
		final ObjectNode unknown = new CatalogMcpTools(session(false, role(CatalogRights.DEFAULT_OWNER)), null, null).invoke("drop_everything", json.createObjectNode());
		check(unknown.path("error").asText().contains("ADMINISTER"), "an unknown tool is refused to whoever is not a catalog administrator: " + unknown);
	}

	// ------------------------------------------------------------------ REST routes

	private static void routes() throws Exception
	{
		final Map<String, Method> declared = new LinkedHashMap<String, Method>();
		for (final Class<?> resource : new Class<?>[] { CatalogResource.class, ApprovalResource.class, CatalogMcpEndpoint.class })
		{
			declared.putAll(CatalogRightsTest.routesOf(resource));
		}
		check(declared.size() >= 20, "the routes were found by reflection: " + declared.keySet());
		for (final String route : declared.keySet())
		{
			final boolean decided = CatalogRights.routes().containsKey(route), open = CatalogRights.openRoutes().containsKey(route);
			check(decided != open, "the route " + route + " has exactly one decision (a right, or open with a reason)");
		}
		final Set<String> known = new HashSet<String>(CatalogRights.routes().keySet());
		known.addAll(CatalogRights.openRoutes().keySet());
		check(known.equals(declared.keySet()), "no decision for a route that does not exist: " + known + " vs " + declared.keySet());
		check(CatalogRights.route("POST /v1/not-a-route") == CatalogRights.Right.ADMINISTER, "an unknown route is closed (ADMINISTER)");
		check(CatalogRights.route("GET /v1/openlineage") == null && CatalogRights.route("GET /v1/approvals/{token}") == null, "open routes ask no right");

		// every route that asks a right refuses a caller without it with 403, before reading, installing or writing anything
		for (final Map.Entry<String, CatalogRights.Right> route : CatalogRights.routes().entrySet())
		{
			final Method method = declared.get(route.getKey());
			final CatalogRights.Right narrower = route.getValue().ordinal() == 0 ? null : CatalogRights.Right.values()[route.getValue().ordinal() - 1];
			final List<Session> refused = new ArrayList<Session>(Arrays.asList(session(false), session(false, Role.forSpecificRole("Other"))));
			if (narrower != null)
			{
				refused.add(session(false, role(CatalogRights.roleFor(narrower))));
			}
			for (final Session caller : refused)
			{
				final Object instance = method.getDeclaringClass().getConstructor(SessionContext.class).newInstance(context(caller));
				final jakarta.ws.rs.core.Response answer = (jakarta.ws.rs.core.Response) method.invoke(instance, CatalogRightsTest.arguments(method));
				check(answer.getStatus() == 403, route.getKey() + " answers 403 to a caller below " + route.getValue() + ", got " + answer.getStatus());
				check(String.valueOf(answer.getEntity()).contains(CatalogRights.roleFor(route.getValue())), route.getKey() + " names the role: " + answer.getEntity());
			}
		}
	}

	/** {@code METHOD /path} of every resource method, as JAX-RS composes them. */
	static Map<String, Method> routesOf(final Class<?> pResource)
	{
		final Map<String, Method> out = new LinkedHashMap<String, Method>();
		final jakarta.ws.rs.Path base = pResource.getAnnotation(jakarta.ws.rs.Path.class);
		for (final Method method : pResource.getDeclaredMethods())
		{
			String verb = null;
			for (final Class<? extends java.lang.annotation.Annotation> annotation : Arrays.<Class<? extends java.lang.annotation.Annotation>> asList(jakarta.ws.rs.GET.class,
				jakarta.ws.rs.POST.class, jakarta.ws.rs.PUT.class, jakarta.ws.rs.DELETE.class, jakarta.ws.rs.OPTIONS.class, jakarta.ws.rs.HEAD.class, jakarta.ws.rs.PATCH.class))
			{
				if (method.isAnnotationPresent(annotation))
				{
					verb = annotation.getSimpleName();
				}
			}
			if (verb == null)
			{
				continue;
			}
			final jakarta.ws.rs.Path sub = method.getAnnotation(jakarta.ws.rs.Path.class);
			String path = (base == null ? "" : base.value()) + (sub == null ? "" : "/" + sub.value());
			path = ("/" + path).replaceAll("/+", "/");
			if (path.length() > 1 && path.endsWith("/"))
			{
				path = path.substring(0, path.length() - 1);
			}
			out.put(verb + " " + path, method);
		}
		return out;
	}

	private static Object[] arguments(final Method pMethod)
	{
		final Class<?>[] types = pMethod.getParameterTypes();
		final Object[] out = new Object[types.length];
		for (int i = 0; i < types.length; i++)
		{
			out[i] = types[i] == boolean.class ? Boolean.FALSE : types[i] == int.class ? Integer.valueOf(0) : types[i] == String.class ? "1" : null;
		}
		return out;
	}

	// ------------------------------------------------------------------ user services and form panes

	private static void services() throws Exception
	{
		final List<UserServiceDeclaration<?, ?>> registered = new ArrayList<UserServiceDeclaration<?, ?>>();
		final Map<Path, Object> occurrenceRules = new LinkedHashMap<Path, Object>();
		final Map<Path, Object> createRules = new LinkedHashMap<Path, Object>();
		new CatalogSchemaExtensions().defineExtensions(CatalogRightsTest.extensions(registered, occurrenceRules, createRules));
		final Set<String> names = new LinkedHashSet<String>();
		for (final UserServiceDeclaration<?, ?> declaration : registered)
		{
			final String name = declaration.getServiceKey().getServiceName();
			names.add(name);
			check(CatalogRights.services().containsKey(name), "the service " + name + " has a decided right");
			final ServicePermissionRule<?>[] rule = new ServicePermissionRule<?>[1];
			CatalogRightsTest.defineActivation(declaration, rule);
			check(rule[0] != null, "the service " + name + " declares a permission rule (neither shown nor runnable without the right)");
			final CatalogRights.Right needed = CatalogRights.service(name);
			for (final CatalogRights.Right held : CatalogRights.Right.values())
			{
				check(CatalogRightsTest.permits(rule[0], session(false, role(CatalogRights.roleFor(held)))) == held.covers(needed),
					name + " (" + needed + ") for a holder of " + held);
			}
			check(!CatalogRightsTest.permits(rule[0], session(false)), name + " is closed to a user without a right");
			check(CatalogRightsTest.permits(rule[0], session(false, Profile.ADMINISTRATOR)), name + " is open to the EBX administrator");
		}
		check(names.equals(CatalogRights.services().keySet()), "no decision for a service that is not registered: " + names + " vs " + CatalogRights.services().keySet());
		check(CatalogRights.service("NotAService") == CatalogRights.Right.ADMINISTER, "an unknown service is closed");

		check(CatalogRights.panes().keySet().equals(new LinkedHashSet<String>(Arrays.asList(CatalogRights.PANE_LINEAGE_JOURNEY, CatalogRights.PANE_POLICIES,
			CatalogRights.PANE_USAGE_DRAFT, CatalogRights.PANE_PORT_ACTIONS, CatalogRights.PANE_DATA_PREVIEW, CatalogRights.PANE_DATA_PREVIEW_SOURCE,
			CatalogRights.PANE_SOURCE_MODEL, CatalogRights.PANE_STRUCTURE_ARTIFACTS))), "every right-gated pane is decided");
		check(CatalogRights.pane(CatalogRights.PANE_LINEAGE_JOURNEY) == CatalogRights.Right.CONSUME && CatalogRights.pane(CatalogRights.PANE_POLICIES) == CatalogRights.Right.STEWARD
			&& CatalogRights.pane(CatalogRights.PANE_USAGE_DRAFT) == CatalogRights.Right.OWN && CatalogRights.pane(CatalogRights.PANE_PORT_ACTIONS) == CatalogRights.Right.OWN
			// 2026-12-03: the preview tab is every reader's (a table of this repository is read with the reader's own EBX permissions);
			// reading rows at a source through its connection stays an administrator's
			&& CatalogRights.pane(CatalogRights.PANE_DATA_PREVIEW) == CatalogRights.Right.CONSUME
			&& CatalogRights.pane(CatalogRights.PANE_DATA_PREVIEW_SOURCE) == CatalogRights.Right.ADMINISTER
			&& CatalogRights.pane(CatalogRights.PANE_SOURCE_MODEL) == CatalogRights.Right.CONSUME && CatalogRights.pane("x") == CatalogRights.Right.ADMINISTER,
			"pane rights: lineage CONSUME, policies STEWARD, usage draft and port actions OWN, data preview CONSUME, rows read at a source ADMINISTER, source model CONSUME");
		boolean refused = false;
		try
		{
			BulkGovernance.requireAdmin(session(false, role(CatalogRights.DEFAULT_OWNER)));
		}
		catch (final IllegalArgumentException expected)
		{
			refused = expected.getMessage().contains(CatalogRights.DEFAULT_ADMIN);
		}
		check(refused, "bulk governance refuses an owner and names CatalogAdmin");
		BulkGovernance.requireAdmin(session(false, role(CatalogRights.DEFAULT_ADMIN)));

		// audit D-09 (tables): every table of the model is guarded (CatalogTableRights): a record rule, creation closed field by field
		for (final Path table : CatalogTableRights.policies().keySet())
		{
			check(occurrenceRules.get(table) instanceof CatalogTableRights.RecordRule, table.format() + " carries the catalog rule on its records");
			check(createRules.get(table.add(Path.parse("first"))) instanceof CatalogTableRights.CreateRule
				&& createRules.get(table.add(Path.parse("second"))) instanceof CatalogTableRights.CreateRule, table.format() + " closes the creation of each field");
			check(!createRules.containsKey(table.add(Path.parse("computed"))) && !createRules.containsKey(table.add(Path.parse("link"))),
				table.format() + ": no creation rule on a computed value or an association");
		}
		check(occurrenceRules.keySet().equals(CatalogTableRights.policies().keySet()), "one record rule per decided table, nothing else: " + occurrenceRules.keySet());
		check(((CatalogTableRights.RecordRule) occurrenceRules.get(CatalogPaths.FAVORITE)).extra instanceof FavoriteAccessRule
			&& ((CatalogTableRights.RecordRule) occurrenceRules.get(CatalogPaths.ALERT)).extra instanceof AlertAccessRule
			&& ((CatalogTableRights.RecordRule) occurrenceRules.get(CatalogPaths.PROCESS_WORKFLOW)).extra instanceof ProcessWorkflowAccessRule,
			"the rules the module had on favorites, alerts and process workflows still apply on top");
		check(occurrenceRules.get(CatalogPaths.FAVORITE) != null && occurrenceRules.get(CatalogPaths.ALERT) != null && occurrenceRules.get(CatalogPaths.PROCESS_WORKFLOW) != null,
			"the earlier record rules stay in place");
	}

	private static void defineActivation(final UserServiceDeclaration<?, ?> pDeclaration, final ServicePermissionRule<?>[] pRule) throws Exception
	{
		final Object context = Proxy.newProxyInstance(CatalogRightsTest.class.getClassLoader(), new Class<?>[] { ActivationContextOnTableView.class, ActivationContextOnRecord.class },
			new InvocationHandler()
			{
				@Override
				public Object invoke(final Object pProxy, final Method pMethod, final Object[] pArguments)
				{
					if ("setPermissionRule".equals(pMethod.getName()))
					{
						pRule[0] = (ServicePermissionRule<?>) pArguments[0];
					}
					return CatalogRightsTest.nothing(pMethod);
				}
			});
		for (final Method method : pDeclaration.getClass().getMethods())
		{
			if ("defineActivation".equals(method.getName()) && method.getParameterTypes().length == 1 && method.getParameterTypes()[0].isInstance(context))
			{
				method.invoke(pDeclaration, context);
				return;
			}
		}
		throw new AssertionError("no defineActivation on " + pDeclaration.getClass());
	}

	@SuppressWarnings({ "unchecked", "rawtypes" })
	private static boolean permits(final ServicePermissionRule pRule, final Session pSession)
	{
		final Object record = Proxy.newProxyInstance(CatalogRightsTest.class.getClassLoader(), new Class<?>[] { RecordEntitySelection.class }, new InvocationHandler()
		{
			@Override
			public Object invoke(final Object pProxy, final Method pMethod, final Object[] pArguments)
			{
				return CatalogRightsTest.nothing(pMethod);
			}
		});
		final ServicePermissionRuleContext context = (ServicePermissionRuleContext) Proxy.newProxyInstance(CatalogRightsTest.class.getClassLoader(),
			new Class<?>[] { ServicePermissionRuleContext.class }, new InvocationHandler()
			{
				@Override
				public Object invoke(final Object pProxy, final Method pMethod, final Object[] pArguments)
				{
					if ("getSession".equals(pMethod.getName())) return pSession;
					if ("getEntitySelection".equals(pMethod.getName())) return record;
					return CatalogRightsTest.nothing(pMethod);
				}
			});
		final UserServicePermission permission = pRule.getPermission(context);
		return permission != null && permission.isEnabled();
	}

	// ------------------------------------------------------------------ settings tables and role list

	private static void settingsTables()
	{
		final CatalogTableRights.Policy rights = CatalogTableRights.policy(CatalogPaths.ACCESS_RIGHT);
		check(rights.write == null && rights.create == null && rights.delete == null, "Access rights: the EBX administrator alone");
		check(CatalogTableRights.decide(CatalogRights.Right.ADMINISTER, true, null) == CatalogTableRights.Access.WRITE,
			"the system user and the EBX administrator write the Access rights table");
		check(CatalogTableRights.decide(CatalogRights.Right.ADMINISTER, false, null) == CatalogTableRights.Access.READ,
			"a catalog administrator does not give rights (EBX administrator only)");
		for (final Path table : new Path[] { CatalogPaths.TAGGING_SETTINGS, CatalogPaths.GOVERNANCE_SETTINGS, CatalogPaths.POLICY, CatalogPaths.CUSTOM_ATTRIBUTE_DEFINITION })
		{
			final CatalogTableRights.Policy settings = CatalogTableRights.policy(table);
			check(settings.write == CatalogRights.Right.ADMINISTER && settings.create == CatalogRights.Right.ADMINISTER, table.format() + ": the settings ask ADMINISTER");
			check(CatalogTableRights.decide(CatalogRights.Right.ADMINISTER, false, settings.write) == CatalogTableRights.Access.WRITE, "a catalog administrator writes the settings");
			check(CatalogTableRights.decide(CatalogRights.Right.OWN, false, settings.write) == CatalogTableRights.Access.READ, "an owner reads them");
		}
		final CatalogTableRights.Held none = CatalogTableRights.held(failing());
		check(CatalogTableRights.held(null) == null && none != null && none.right == null && !none.ebxAdministrator, "no session or a broken one holds nothing");
		check(new CatalogTableRights.RecordRule(rights, null).getPermission(null, null, null).isReadOnly(), "without a session: read only, never written");
	}

	private static void vocabulary()
	{
		final List<String> fallback = CatalogRoleEnumeration.values(new ArrayList<Profile>());
		check(fallback.equals(Arrays.asList(Profile.EVERYONE.format(), "R" + CatalogRights.DEFAULT_ADMIN, "R" + CatalogRights.DEFAULT_CONSUMER, "R" + CatalogRights.DEFAULT_OWNER,
			"R" + CatalogRights.DEFAULT_STEWARD)), "without a directory listing, Everyone and the four default roles are offered: " + fallback);
		final List<String> listed = CatalogRoleEnumeration.values(Arrays.<Profile> asList(Role.forSpecificRole("Zeta"), Role.forSpecificRole("alpha")));
		check(listed.equals(Arrays.asList(Profile.EVERYONE.format(), "Ralpha", "RZeta")), "the directory's roles plus Everyone, sorted: " + listed);
		check(CatalogRoleEnumeration.eligible(Role.forSpecificRole("X")) && CatalogRoleEnumeration.eligible(Profile.EVERYONE) && !CatalogRoleEnumeration.eligible(Profile.ADMINISTRATOR)
			&& !CatalogRoleEnumeration.eligible(Profile.OWNER) && !CatalogRoleEnumeration.eligible(Profile.READ_ONLY) && !CatalogRoleEnumeration.eligible(Profile.forUser("alice"))
			&& !CatalogRoleEnumeration.eligible(null), "only a directory role or Everyone receives a right");
		check(Role.forSpecificRole("DataStewards").equals(AccessRightTable.profile(" RDataStewards ")) && Profile.EVERYONE.equals(AccessRightTable.profile("Beveryone")),
			"a stored row is read back as its profile");
		check(AccessRightTable.profile("Badministrator") == null && AccessRightTable.profile("Ualice") == null && AccessRightTable.profile("not a profile") == null
			&& AccessRightTable.profile(null) == null, "a row naming a user, the administrator or garbage gives nothing");
	}

	// ------------------------------------------------------------------ doubles

	private static Role role(final String pName)
	{
		return Role.forSpecificRole(pName);
	}

	/** A session that answers who it is: system user or not, the roles it holds, a login. */
	static Session session(final boolean pSystem, final Profile... pRoles)
	{
		final Set<Profile> roles = new HashSet<Profile>(Arrays.asList(pRoles));
		return (Session) Proxy.newProxyInstance(CatalogRightsTest.class.getClassLoader(), new Class<?>[] { Session.class }, new InvocationHandler()
		{
			@Override
			public Object invoke(final Object pProxy, final Method pMethod, final Object[] pArguments)
			{
				if ("isSystemUser".equals(pMethod.getName())) return Boolean.valueOf(pSystem);
				if ("isUserInRole".equals(pMethod.getName())) return Boolean.valueOf(roles.contains(pArguments[0]));
				if ("getUserReference".equals(pMethod.getName())) return com.orchestranetworks.service.UserReference.forUser("tester");
				if ("getLocale".equals(pMethod.getName())) return java.util.Locale.ENGLISH;
				return CatalogRightsTest.nothing(pMethod);
			}
		});
	}

	private static Session failing()
	{
		return (Session) Proxy.newProxyInstance(CatalogRightsTest.class.getClassLoader(), new Class<?>[] { Session.class }, new InvocationHandler()
		{
			@Override
			public Object invoke(final Object pProxy, final Method pMethod, final Object[] pArguments)
			{
				throw new IllegalStateException("directory unavailable");
			}
		});
	}

	private static SessionContext context(final Session pSession)
	{
		return (SessionContext) Proxy.newProxyInstance(CatalogRightsTest.class.getClassLoader(), new Class<?>[] { SessionContext.class }, new InvocationHandler()
		{
			@Override
			public Object invoke(final Object pProxy, final Method pMethod, final Object[] pArguments)
			{
				if ("getSession".equals(pMethod.getName()) || "getSessionOrNull".equals(pMethod.getName())) return pSession;
				if ("getLocale".equals(pMethod.getName())) return java.util.Locale.ENGLISH;
				if ("isAuthenticated".equals(pMethod.getName())) return Boolean.TRUE;
				return CatalogRightsTest.nothing(pMethod);
			}
		});
	}

	/**
	 * The schema extension context of the catalog model, recording what it registers: every table exists and holds two
	 * plain fields ("first", "second"), a computed one and an association.
	 */
	private static SchemaExtensionsContext extensions(final List<UserServiceDeclaration<?, ?>> pRegistered, final Map<Path, Object> pOccurrenceRules,
		final Map<Path, Object> pCreateRules)
	{
		final SchemaNode root = CatalogRightsTest.node(Path.parse("/root"), "root");
		return (SchemaExtensionsContext) Proxy.newProxyInstance(CatalogRightsTest.class.getClassLoader(), new Class<?>[] { SchemaExtensionsContext.class }, new InvocationHandler()
		{
			@Override
			public Object invoke(final Object pProxy, final Method pMethod, final Object[] pArguments)
			{
				if ("registerUserService".equals(pMethod.getName())) pRegistered.add((UserServiceDeclaration<?, ?>) pArguments[0]);
				if ("setAccessRuleOnOccurrence".equals(pMethod.getName())) pOccurrenceRules.put((Path) pArguments[0], (AccessRule) pArguments[1]);
				if ("setAccessRuleForCreateOnNode".equals(pMethod.getName())) pCreateRules.put((Path) pArguments[0], (AccessRuleForCreate) pArguments[1]);
				if ("getSchemaNode".equals(pMethod.getName())) return root;
				return CatalogRightsTest.nothing(pMethod);
			}
		});
	}

	private static SchemaNode node(final Path pPath, final String pKind)
	{
		return (SchemaNode) Proxy.newProxyInstance(CatalogRightsTest.class.getClassLoader(), new Class<?>[] { SchemaNode.class }, new InvocationHandler()
		{
			@Override
			public Object invoke(final Object pProxy, final Method pMethod, final Object[] pArguments)
			{
				final String name = pMethod.getName();
				if ("getPathInSchema".equals(name)) return pPath;
				if ("getNode".equals(name) && "root".equals(pKind) && pArguments.length == 1 && pArguments[0] instanceof Path)
					return CatalogRightsTest.node((Path) pArguments[0], "table");
				if ("getTableOccurrenceRootNode".equals(name)) return CatalogRightsTest.node(pPath, "record");
				if ("getNodeChildren".equals(name) && pArguments == null && "record".equals(pKind))
					return new SchemaNode[] { CatalogRightsTest.node(pPath.add(Path.parse("first")), "field"), CatalogRightsTest.node(pPath.add(Path.parse("second")), "field"),
						CatalogRightsTest.node(pPath.add(Path.parse("computed")), "computed"), CatalogRightsTest.node(pPath.add(Path.parse("link")), "association") };
				if ("isTerminalValue".equals(name)) return Boolean.valueOf("field".equals(pKind) || "computed".equals(pKind));
				if ("isValueFunction".equals(name)) return Boolean.valueOf("computed".equals(pKind));
				if ("isAssociationNode".equals(name)) return Boolean.valueOf("association".equals(pKind));
				if ("isTableNode".equals(name)) return Boolean.valueOf("table".equals(pKind));
				if ("isComplex".equals(name)) return Boolean.valueOf(!"field".equals(pKind) && !"computed".equals(pKind));
				return CatalogRightsTest.nothing(pMethod);
			}
		});
	}

	static Object nothing(final Method pMethod)
	{
		final Class<?> type = pMethod.getReturnType();
		if (type == boolean.class) return Boolean.FALSE;
		if (type == int.class) return Integer.valueOf(0);
		if (type == long.class) return Long.valueOf(0L);
		return null;
	}

	/** The rows of the "Access rights" table: profile, right, profile, right... */
	private static CatalogRights.Grants table(final Object... pRows)
	{
		final Map<Profile, CatalogRights.Right> rows = new LinkedHashMap<Profile, CatalogRights.Right>();
		for (int i = 0; i + 1 < pRows.length; i += 2)
		{
			rows.put((Profile) pRows[i], (CatalogRights.Right) pRows[i + 1]);
		}
		return new CatalogRights.Grants()
		{
			@Override
			public Map<Profile, CatalogRights.Right> byProfile()
			{
				return rows;
			}
		};
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition) throw new AssertionError(pMessage);
	}
}
