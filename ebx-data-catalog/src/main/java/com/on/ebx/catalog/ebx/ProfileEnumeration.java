package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.instance.ValueContext;
import com.orchestranetworks.instance.ValueContextForValidation;
import com.orchestranetworks.schema.ConstraintContext;
import com.orchestranetworks.schema.ConstraintEnumeration;
import com.orchestranetworks.service.Profile;
import com.orchestranetworks.service.Role;
import com.orchestranetworks.service.UserReference;
import com.orchestranetworks.service.directory.Directory;
import com.orchestranetworks.service.directory.DirectoryDefault;
import com.orchestranetworks.service.directory.DirectoryHandler;

/**
 * Values of {@code Person.ebxProfile} and {@code GovernanceSettings.fallbackProfile} (lot 17): the
 * built-in administrator, the specific roles and the users of the EBX directory, in their profile form
 * ({@code Badministrator}, {@code R<role>}, {@code U<login>}). Never blocks a save: a user removed from
 * the directory later only shows as a validation error, and the workflows then fall back to the
 * governance profile.
 */
public final class ProfileEnumeration implements ConstraintEnumeration<String>
{
	@Override
	public void setup(final ConstraintContext pContext)
	{
		pContext.setBlocksCommitToNever();
	}

	@Override
	public List<String> getValues(final ValueContext pContext)
	{
		return ProfileEnumeration.profiles(pContext.getHome().getRepository());
	}

	/** Built-in administrator, then the roles, then the users; only the built-in one when the directory cannot list its content. */
	static List<String> profiles(final Repository pRepository)
	{
		final List<String> out = new ArrayList<String>();
		out.add(Profile.ADMINISTRATOR.format());
		try
		{
			final Directory directory = DirectoryHandler.getInstance(pRepository).getDirectoryImplementation();
			if (directory instanceof DirectoryDefault)
			{
				for (final Role role : ((DirectoryDefault) directory).getAllSpecificRoles())
				{
					out.add(role.format());
				}
				for (final UserReference user : ((DirectoryDefault) directory).getAllUserReferences())
				{
					out.add(user.format());
				}
			}
		}
		catch (final RuntimeException ex)
		{
			// a custom directory that cannot enumerate: the value is still checked by isProfileDefined
		}
		return out;
	}

	@Override
	public String displayOccurrence(final String pValue, final ValueContext pContext, final Locale pLocale)
	{
		if (pValue == null)
		{
			return null;
		}
		final boolean french = pLocale != null && "fr".equals(pLocale.getLanguage());
		try
		{
			final Profile profile = Profile.parse(pValue);
			final DirectoryHandler directory = DirectoryHandler.getInstance(pContext.getHome().getRepository());
			final String name = directory.displayProfile(profile, pLocale);
			if (profile.isSpecificRole())
			{
				final int members = directory.getUsersInRole((Role) profile).size();
				return (french ? "Rôle " : "Role ") + name + " (" + members + (french ? (members > 1 ? " membres)" : " membre)") : (members == 1 ? " member)" : " members)"));
			}
			return name;
		}
		catch (final RuntimeException ex)
		{
			return pValue;
		}
	}

	@Override
	public void checkOccurrence(final String pValue, final ValueContextForValidation pContext)
	{
		if (pValue == null || pValue.trim().isEmpty())
		{
			return;
		}
		final Profile profile;
		try
		{
			profile = Profile.parse(pValue.trim());
		}
		catch (final IllegalArgumentException ex)
		{
			pContext.addMessage(com.on.ebx.catalog.ebx.ui.Messages.getError(com.on.ebx.catalog.ebx.ui.Messages.class, "validation.profile.invalid", pValue));
			return;
		}
		final DirectoryHandler directory = DirectoryHandler.getInstance(pContext.getHome().getRepository());
		if (!directory.isProfileDefined(profile))
		{
			pContext.addMessage(com.on.ebx.catalog.ebx.ui.Messages.getError(com.on.ebx.catalog.ebx.ui.Messages.class, "validation.profile.undefined", pValue));
		}
		else if (profile.isSpecificRole() && !directory.hasUsersInRole((Role) profile))
		{
			// a task offered to an empty role goes to ERROR with no message but in workflow.log: say it here
			pContext.addMessage(com.on.ebx.catalog.ebx.ui.Messages.getError(com.on.ebx.catalog.ebx.ui.Messages.class, "validation.profile.emptyRole", pValue));
		}
	}

	@Override
	public String toUserDocumentation(final Locale pLocale, final ValueContext pContext)
	{
		return pLocale != null && "fr".equals(pLocale.getLanguage())
			? "Un utilisateur ou un rôle de l'annuaire EBX."
			: "A user or a role of the EBX directory.";
	}
}
