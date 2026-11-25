package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.instance.ValueContext;
import com.orchestranetworks.instance.ValueContextForValidation;
import com.orchestranetworks.schema.ConstraintContext;
import com.orchestranetworks.schema.ConstraintEnumeration;
import com.orchestranetworks.service.Profile;
import com.orchestranetworks.service.Role;
import com.orchestranetworks.service.directory.DirectoryHandler;

/**
 * Audit D-09: value list of {@code AccessRight/profile}: the roles of the directory (and "Everyone"), so that an
 * administrator maps the rights of the catalog onto roles that already exist instead of creating new ones. The value
 * stored is the formatted profile ({@code Profile.format()}: {@code RDataStewards}, {@code Beveryone}).
 * <p>
 * The list comes from the directory the instance runs ({@code DirectoryHandler.getProfiles}). Its argument is obtained
 * from {@code ProfileListContextBridge}, a class of the directory package that the public Javadoc does not list (the
 * add-ons' own profile lists use it): it is called by reflection, and when it is missing the list falls back to
 * "Everyone" and the four default role names, so that the model always loads. What is accepted never depends on that
 * list: the check below only uses the documented API ({@code Profile.parse}, {@code DirectoryHandler.isSpecificRoleDefined}).
 * Same class as the one of ebx-connectors ({@code ConnectorsRoleEnumeration}).
 */
public final class CatalogRoleEnumeration implements ConstraintEnumeration<String>
{
	@Override
	public void setup(final ConstraintContext pContext)
	{
		// nothing to check in the model
	}

	@Override
	public List<String> getValues(final ValueContext pContext)
	{
		final List<Profile> roles = new ArrayList<Profile>();
		try
		{
			final DirectoryHandler directory = CatalogRoleEnumeration.directory(pContext);
			final Object listContext = Class.forName("com.orchestranetworks.service.directory.ProfileListContextBridge").getMethod("getForDefiningPermission")
				.invoke(null);
			final Class<?> contextType = Class.forName("com.orchestranetworks.service.directory.ProfileListContext");
			final Object profiles = DirectoryHandler.class.getMethod("getProfiles", contextType).invoke(directory, listContext);
			for (final Object one : (List<?>) profiles)
			{
				if (one instanceof Profile && CatalogRoleEnumeration.eligible((Profile) one))
				{
					roles.add((Profile) one);
				}
			}
		}
		catch (final Exception ex)
		{
			roles.clear();
			CatalogRoleEnumeration.warnOnce(ex);
		}
		catch (final LinkageError ex)
		{
			roles.clear();
			CatalogRoleEnumeration.warnOnce(ex);
		}
		return CatalogRoleEnumeration.values(roles);
	}

	private static final java.util.concurrent.atomic.AtomicBoolean WARNED = new java.util.concurrent.atomic.AtomicBoolean();

	/**
	 * Audit D2-13: accepted exception to "public Javadoc only" (see docs/OPERATIONS.md, known limits). When the reflection fails (an EBX
	 * version that renames or removes the class) the list falls back to the default role names, and this says so once in the kernel log
	 * instead of silently: the role of a right can still be typed as a profile and is validated by {@code isSpecificRoleDefined}.
	 */
	private static void warnOnce(final Throwable pCause)
	{
		if (CatalogRoleEnumeration.WARNED.compareAndSet(false, true))
		{
			com.orchestranetworks.service.LoggingCategory.getKernel().warn("[data-catalog] CAT-ROLES-LIST: the directory's role list could not be read (" + pCause
				+ "); the access-right profile list offers only Everyone and the default role names. Check this class on each EBX upgrade (docs/UPGRADE.md).");
		}
	}

	/** The formatted values offered: the roles listed (or the default names when none could be listed) and "Everyone", sorted. Pure. */
	static List<String> values(final List<Profile> pListed)
	{
		final List<Profile> roles = new ArrayList<Profile>(pListed == null ? Collections.<Profile> emptyList() : pListed);
		if (roles.isEmpty())
		{
			// the directory could not be listed on this EBX version: the default names stay selectable
			for (final String name : new String[] { CatalogRights.consumerRole(), CatalogRights.stewardRole(), CatalogRights.ownerRole(), CatalogRights.adminRole() })
			{
				try
				{
					roles.add(Profile.forSpecificRole(name));
				}
				catch (final IllegalArgumentException ex)
				{
					// a role name EBX refuses is simply not offered
				}
			}
		}
		if (!roles.contains(Profile.EVERYONE))
		{
			roles.add(Profile.EVERYONE);
		}
		Collections.sort(roles, new Comparator<Profile>()
		{
			@Override
			public int compare(final Profile pFirst, final Profile pSecond)
			{
				return pFirst.format().compareToIgnoreCase(pSecond.format());
			}
		});
		final List<String> values = new ArrayList<String>(roles.size());
		for (final Profile role : roles)
		{
			if (!values.contains(role.format()))
			{
				values.add(role.format());
			}
		}
		return values;
	}

	/** A specific role or "Everyone": the administrator always passes, and a right is never given to "owner", "read-only" or one user. */
	static boolean eligible(final Profile pProfile)
	{
		return pProfile != null && (pProfile.isSpecificRole() || pProfile.isBuiltInEveryone());
	}

	private static DirectoryHandler directory(final ValueContext pContext)
	{
		final Repository repository = pContext != null && pContext.getHome() != null ? pContext.getHome().getRepository() : Repository.getDefault();
		return DirectoryHandler.getInstance(repository);
	}

	@Override
	public String displayOccurrence(final String pValue, final ValueContext pContext, final Locale pLocale)
	{
		try
		{
			return CatalogRoleEnumeration.directory(pContext).displayProfile(Profile.parse(pValue), pLocale);
		}
		catch (final Exception ex)
		{
			return pValue;
		}
	}

	@Override
	public void checkOccurrence(final String pValue, final ValueContextForValidation pContext)
	{
		if (pValue == null)
		{
			return;
		}
		final Profile profile;
		try
		{
			profile = Profile.parse(pValue);
		}
		catch (final IllegalArgumentException ex)
		{
			pContext.addMessage(com.on.ebx.catalog.ebx.ui.Messages.getError(com.on.ebx.catalog.ebx.ui.Messages.class, "validation.role.invalid", pValue));
			return;
		}
		if (!CatalogRoleEnumeration.eligible(profile))
		{
			pContext.addMessage(com.on.ebx.catalog.ebx.ui.Messages.getError(com.on.ebx.catalog.ebx.ui.Messages.class, "validation.role.invalid", pValue));
			return;
		}
		if (profile.isSpecificRole() && !CatalogRoleEnumeration.directory(pContext).isSpecificRoleDefined((Role) profile))
		{
			pContext.addMessage(com.on.ebx.catalog.ebx.ui.Messages.getError(com.on.ebx.catalog.ebx.ui.Messages.class, "validation.role.unknown", profile.getLabel()));
		}
	}

	@Override
	public String toUserDocumentation(final Locale pLocale, final ValueContext pContext)
	{
		return pLocale != null && "fr".equals(pLocale.getLanguage())
			? "Un rôle de l'annuaire EBX, ou « Tout le monde »."
			: "A role of the EBX directory, or Everyone.";
	}
}
