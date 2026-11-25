package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationHome;
import com.onwbp.adaptation.AdaptationName;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.PrimaryKey;
import com.orchestranetworks.instance.HomeKey;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.LoggingCategory;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.Profile;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Role;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.UserReference;
import com.orchestranetworks.service.ValueContextForUpdate;
import com.orchestranetworks.service.directory.Directory;
import com.orchestranetworks.service.directory.DirectoryDefault;
import com.orchestranetworks.service.directory.DirectoryHandler;

/**
 * The {@code Person} table (lot 17): the data owners, stewards and technical experts the catalog
 * names, with or without an EBX account. Display helpers (name, contact), the EBX profile that acts
 * for a person, and the migration of the free-text responsibilities of earlier versions: every
 * distinct value becomes a Person whose code is that value, so the foreign keys resolve without
 * rewriting a single asset.
 */
public final class People
{
	private People()
	{
	}

	/** Table path, then the fields of that table that name a Person. */
	static final String[][] FIELDS = {
		{ "/root/Domain", "./owner", "./steward" },
		{ "/root/GlossaryTerm", "./owner" },
		{ "/root/Source", "./owner" },
		{ "/root/Asset", "./owner", "./steward", "./technicalExpert" },
		{ "/root/Job", "./owner" },
		{ "/root/DataProduct", "./owner", "./technicalExpert" },
	};

	static final String EMAIL_PATTERN = "[^@\\s]+@[^@\\s]+\\.[A-Za-z]{2,}";

	/** The DataCatalog dataset, or null. */
	public static Adaptation dataset(final Repository pRepository)
	{
		return CatalogInstaller.dataset(pRepository);
	}

	/** True when the loaded model has the Person table (false on a model older than lot 17). */
	public static boolean enabled(final Adaptation pDataset)
	{
		return pDataset != null && pDataset.getSchemaNode().getNode(CatalogPaths.PERSON) != null;
	}

	/** A field of a record, or null when the record's table does not define it (model not reloaded yet). */
	static String read(final Adaptation pRecord, final Path pPath)
	{
		if (pRecord == null || pRecord.getSchemaNode().getNode(pPath) == null) return null;
		final String value = pRecord.getString(pPath);
		return value == null || value.trim().isEmpty() ? null : value;
	}

	public static Adaptation find(final Adaptation pDataset, final String pCode)
	{
		if (!People.enabled(pDataset) || pCode == null || pCode.trim().isEmpty())
		{
			return null;
		}
		return pDataset.getTable(CatalogPaths.PERSON).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pCode));
	}

	/** Display name of a person code: the Person's name, else the code itself; "" for no code. */
	public static String name(final Adaptation pDataset, final String pCode)
	{
		return People.nameOf(People.visible(People.find(pDataset, pCode), CatalogPaths.Person.DISPLAY_NAME), pCode);
	}

	/**
	 * Second pass of 2026-10-14: inside a screen ({@link FieldAccess#current} installed), a person the reader may not read, or
	 * whose field is hidden on their record, is named by code only; outside a screen (workflow beans, mails) the record itself.
	 */
	static Adaptation visible(final Adaptation pPerson, final Path pField)
	{
		final FieldAccess access = FieldAccess.current();
		if (pPerson == null || access == null || !access.active()) return pPerson;
		return access.readable(pPerson) && !access.hidden(pPerson, pField) ? pPerson : null;
	}

	static String nameOf(final Adaptation pPerson, final String pCode)
	{
		final String name = pPerson == null ? null : People.read(pPerson, CatalogPaths.Person.DISPLAY_NAME);
		return name != null ? name : pCode == null ? "" : pCode;
	}

	/** Where to reach a person code: the Person's e-mail, else the code itself. */
	public static String contact(final Adaptation pDataset, final String pCode)
	{
		return People.contactOf(People.visible(People.find(pDataset, pCode), CatalogPaths.Person.EMAIL), pCode);
	}

	static String contactOf(final Adaptation pPerson, final String pCode)
	{
		final String email = pPerson == null ? null : People.read(pPerson, CatalogPaths.Person.EMAIL);
		return email != null ? email : pCode == null ? "" : pCode;
	}

	/** Every Person of the dataset read once, for pages that display many responsibilities. */
	public static final class Cache
	{
		final Map<String, Adaptation> people = new HashMap<String, Adaptation>();

		public Cache(final Adaptation pDataset)
		{
			this(pDataset, null);
		}

		/**
		 * The people the reader may read (rule of 2026-10-14): the Person table read under their session, so that a screen never
		 * names someone EBX hides from them; a person whose name field is hidden on its record is shown by code.
		 */
		public Cache(final Adaptation pDataset, final com.orchestranetworks.service.Session pSession)
		{
			this.reader = pSession == null ? null : FieldAccess.of(pSession);
			if (People.enabled(pDataset))
			{
				final com.onwbp.adaptation.Request request = pDataset.getTable(CatalogPaths.PERSON).createRequest();
				if (pSession != null) request.setSession(pSession);
				try
				{
					for (final Adaptation p : Tagging.rows(request))
					{
						this.people.put(p.getString(CatalogPaths.Person.CODE), p);
					}
				}
				catch (final com.orchestranetworks.permissions.QueryPermissionException denied)
				{
					this.people.clear();
				}
			}
		}

		private final FieldAccess reader;

		public Adaptation get(final String pCode)
		{
			return pCode == null ? null : this.people.get(pCode);
		}

		public synchronized String name(final String pCode)
		{
			final Adaptation person = this.get(pCode);
			return People.nameOf(this.reader != null && this.reader.hidden(person, CatalogPaths.Person.DISPLAY_NAME) ? null : person, pCode);
		}

		public synchronized String contact(final String pCode)
		{
			final Adaptation person = this.get(pCode);
			return People.contactOf(this.reader != null && this.reader.hidden(person, CatalogPaths.Person.EMAIL) ? null : person, pCode);
		}
	}

	/**
	 * The EBX profile that acts for a person, only when it can actually receive work: an existing user,
	 * a role that exists and has members (a task offered to an empty role goes to ERROR silently), or the
	 * built-in administrator. Null for an inactive person, no profile, or a profile gone from the directory.
	 */
	public static Profile profile(final Repository pRepository, final Adaptation pPerson)
	{
		if (pPerson == null || Boolean.FALSE.equals(pPerson.get(CatalogPaths.Person.ACTIVE)))
		{
			return null;
		}
		final String value = People.read(pPerson, CatalogPaths.Person.EBX_PROFILE);
		if (value == null)
		{
			return null;
		}
		try
		{
			final Profile profile = Profile.parse(value.trim());
			final DirectoryHandler directory = DirectoryHandler.getInstance(pRepository);
			if (profile.isUserReference())
			{
				return directory.isUserDefined((UserReference) profile) ? profile : null;
			}
			if (profile.isSpecificRole())
			{
				return directory.isSpecificRoleDefined((Role) profile) && directory.hasUsersInRole((Role) profile) ? profile : null;
			}
			return profile.isBuiltInAdministrator() ? profile : null;
		}
		catch (final RuntimeException ex)
		{
			return null;
		}
	}

	/** True when this EBX user acts for the person: it is the person's user, or a member of the person's role. */
	public static boolean actsFor(final Repository pRepository, final Adaptation pPerson, final UserReference pUser)
	{
		if (pPerson == null || pUser == null)
		{
			return false;
		}
		final Profile profile = People.profile(pRepository, pPerson);
		if (profile == null)
		{
			return false;
		}
		if (profile.isUserReference())
		{
			return profile.equals(pUser);
		}
		try
		{
			return DirectoryHandler.getInstance(pRepository).isUserInRole(pUser, (Role) profile);
		}
		catch (final RuntimeException ex)
		{
			return false;
		}
	}

	// ------------------------------------------------------------------ migration of the free-text responsibilities

	/**
	 * Creates a Person for every value of a responsibility field that has none: code = the value, name
	 * derived from it, e-mail when it is one, kind TEAM for a mailbox without a dot in its local part
	 * (crm-team@…), and the EBX user whose login or e-mail matches, if any. Idempotent; never updates an
	 * existing Person. Returns the number created.
	 */
	public static int migrate(final Session pSession, final Adaptation pDataset, final LoggingCategory pLog)
	{
		if (!People.enabled(pDataset))
		{
			return 0;
		}
		final Set<String> codes = new LinkedHashSet<String>();
		for (final String[] spec : People.FIELDS)
		{
			final Path tablePath = Path.parse(spec[0]);
			if (pDataset.getSchemaNode().getNode(tablePath) == null) continue;
			final AdaptationTable table = pDataset.getTable(tablePath);
			final List<Path> fields = new ArrayList<Path>();
			for (int i = 1; i < spec.length; i++)
			{
				final Path field = Path.parse(spec[i]);
				if (table.getTableOccurrenceRootNode().getNode(field) != null) fields.add(field);
			}
			if (fields.isEmpty()) continue;
			for (final Adaptation row : Tagging.rows(table.createRequest()))
			{
				for (final Path field : fields)
				{
					final String value = row.getString(field);
					if (value != null && !value.trim().isEmpty()) codes.add(value);
				}
			}
		}
		final AdaptationTable people = pDataset.getTable(CatalogPaths.PERSON);
		final List<String> missing = new ArrayList<String>();
		for (final String code : codes)
		{
			if (people.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(code)) == null) missing.add(code);
		}
		if (missing.isEmpty())
		{
			return 0;
		}
		final Map<String, String> directory = People.directoryIndex(pDataset.getHome().getRepository());
		final int[] created = new int[1];
		final ProcedureResult result = ProgrammaticService.createForSession(pSession, pDataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				pContext.setAllPrivileges(true);
				for (final String code : missing)
				{
					final ValueContextForUpdate row = pContext.getContextForNewOccurrence(people);
					row.setValue(code, CatalogPaths.Person.CODE);
					row.setValue(People.displayName(code), CatalogPaths.Person.DISPLAY_NAME);
					row.setValue(People.isTeam(code) ? "TEAM" : "PERSON", CatalogPaths.Person.KIND);
					row.setValue(code.trim().matches(People.EMAIL_PATTERN) ? code.trim() : null, CatalogPaths.Person.EMAIL);
					row.setValue(People.matchProfile(directory, code), CatalogPaths.Person.EBX_PROFILE);
					row.setValue(Boolean.TRUE, CatalogPaths.Person.ACTIVE);
					row.setValue("Created from the free-text responsibility \"" + code + "\" (lot 17 migration).", CatalogPaths.Person.NOTES);
					pContext.doCreateOccurrence(row, people);
					created[0]++;
				}
			}
		});
		if (result.hasFailed())
		{
			pLog.error("[data-catalog] people migration failed: " + result.getExceptionFullMessage(Locale.ENGLISH));
			return 0;
		}
		pLog.info("[data-catalog] people: " + created[0] + " person(s) created from the free-text owners, stewards and experts");
		return created[0];
	}

	static String localPart(final String pCode)
	{
		final String value = pCode.trim();
		final int at = value.indexOf('@');
		return at > 0 ? value.substring(0, at) : value;
	}

	/** "marie.martin@corp.example" → "Marie Martin", "crm-team@corp.example" → "Crm Team". */
	static String displayName(final String pCode)
	{
		final StringBuilder sb = new StringBuilder();
		for (final String part : People.localPart(pCode).split("[._\\-\\s]+"))
		{
			if (part.isEmpty()) continue;
			sb.append(sb.length() > 0 ? " " : "").append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
		}
		final String name = sb.length() == 0 ? pCode.trim() : sb.toString();
		return name.length() > 120 ? name.substring(0, 120) : name;
	}

	static boolean isTeam(final String pCode)
	{
		return !People.localPart(pCode).contains(".");
	}

	/** Lower-cased login and e-mail of every EBX user → its profile ({@code U<login>}). */
	static Map<String, String> directoryIndex(final Repository pRepository)
	{
		final Map<String, String> index = new HashMap<String, String>();
		try
		{
			final Directory directory = DirectoryHandler.getInstance(pRepository).getDirectoryImplementation();
			if (!(directory instanceof DirectoryDefault)) return index;
			final DirectoryDefault users = (DirectoryDefault) directory;
			for (final UserReference user : users.getAllUserReferences())
			{
				index.put(user.getUserId().toLowerCase(Locale.ENGLISH), user.format());
				final String email = users.getUserEmail(user);
				if (email != null && !email.trim().isEmpty()) index.put(email.trim().toLowerCase(Locale.ENGLISH), user.format());
			}
		}
		catch (final RuntimeException ex)
		{
			// no match: the person starts without EBX access, an administrator sets it
		}
		return index;
	}

	static String matchProfile(final Map<String, String> pIndex, final String pCode)
	{
		final String full = pIndex.get(pCode.trim().toLowerCase(Locale.ENGLISH));
		return full != null ? full : pCode.contains("@") ? null : pIndex.get(People.localPart(pCode).toLowerCase(Locale.ENGLISH));
	}
}
