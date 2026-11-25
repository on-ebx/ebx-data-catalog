package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.schema.SchemaNode;
import com.orchestranetworks.service.AccessPermission;
import com.orchestranetworks.service.AccessRule;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.UserReference;
import com.orchestranetworks.service.directory.Directory;
import com.orchestranetworks.service.directory.DirectoryHandler;

/**
 * Audit D-11: an alert of kind {@code ACCESS} announces an access request to the person who decides it, and its
 * text describes the request (who asks, for what, why). It is shown to administrators, to the system user (the
 * dispatch workflow and the alert flow read it), to the governance profile of {@code GovernanceSettings}, which
 * decides on the owner's behalf, and to the person it is addressed to ({@code recipients} is their e-mail): the
 * session user is that person when the e-mail is the user's own, or the Person row holding it names the user
 * (or a role the user belongs to) as its EBX profile. Alerts of every other kind are not restricted here.
 * Fails closed: if the check cannot be made the alert stays hidden.
 */
public final class AlertAccessRule implements AccessRule
{
	static final String KIND = "ACCESS";

	@Override
	public AccessPermission getPermission(final Adaptation pRecord, final Session pSession, final SchemaNode pNode)
	{
		if (pRecord == null || !pRecord.isTableOccurrence() || !AlertAccessRule.KIND.equals(pRecord.getString(CatalogPaths.Alert.KIND)))
		{
			return AccessPermission.getReadWrite();
		}
		final boolean privileged = pSession.isSystemUser() || CatalogAccess.isPrivileged(pSession);
		if (privileged)
		{
			return AccessPermission.getReadWrite();
		}
		boolean governance = false;
		boolean addressee = false;
		try
		{
			final Repository repository = pRecord.getHome().getRepository();
			final Adaptation dataset = pRecord.getContainer();
			final UserReference user = pSession.getUserReference();
			final DirectoryHandler directory = DirectoryHandler.getInstance(repository);
			governance = user != null && directory.isProfileIncluded(user, Stewardship.settings(dataset).fallback());
			final String recipients = pRecord.getString(CatalogPaths.Alert.RECIPIENTS);
			if (!governance && user != null && recipients != null)
			{
				addressee = AlertAccessRule.addressed(recipients, AlertAccessRule.identities(directory, user))
					|| AlertAccessRule.personActs(repository, dataset, recipients, user);
			}
		}
		catch (final RuntimeException ex)
		{
			return AccessPermission.getHidden();
		}
		return AlertAccessRule.visible(AlertAccessRule.KIND, false, governance, addressee) ? AccessPermission.getReadWrite() : AccessPermission.getHidden();
	}

	/** Whether a session sees an alert of this kind. Pure. */
	static boolean visible(final String pKind, final boolean pPrivileged, final boolean pGovernance, final boolean pAddressee)
	{
		return !AlertAccessRule.KIND.equals(pKind) || pPrivileged || pGovernance || pAddressee;
	}

	/** True when one of the comma-separated recipients is one of the identities of the session user (login or e-mail, case-insensitive). Pure. */
	static boolean addressed(final String pRecipients, final Collection<String> pIdentities)
	{
		if (pRecipients == null || pIdentities == null || pIdentities.isEmpty())
		{
			return false;
		}
		final Set<String> mine = new HashSet<String>();
		for (final String identity : pIdentities)
		{
			if (identity != null && !identity.trim().isEmpty()) mine.add(identity.trim().toLowerCase(Locale.ENGLISH));
		}
		for (final String recipient : pRecipients.split(","))
		{
			if (!recipient.trim().isEmpty() && mine.contains(recipient.trim().toLowerCase(Locale.ENGLISH))) return true;
		}
		return false;
	}

	/** Login and directory e-mail of the user. */
	static List<String> identities(final DirectoryHandler pDirectory, final UserReference pUser)
	{
		final List<String> out = new ArrayList<String>();
		out.add(pUser.getUserId());
		try
		{
			final Directory directory = pDirectory.getDirectoryImplementation();
			if (directory instanceof com.orchestranetworks.service.directory.DirectoryDefault)
			{
				out.add(((com.orchestranetworks.service.directory.DirectoryDefault) directory).getUserEmail(pUser));
			}
		}
		catch (final RuntimeException ex)
		{
			// the login alone then
		}
		return out;
	}

	/** True when a Person holding one of the recipient e-mails is the user, or has the user in its EBX role. */
	static boolean personActs(final Repository pRepository, final Adaptation pDataset, final String pRecipients, final UserReference pUser)
	{
		if (!People.enabled(pDataset))
		{
			return false;
		}
		final AdaptationTable people = pDataset.getTable(CatalogPaths.PERSON);
		for (final String recipient : pRecipients.split(","))
		{
			if (recipient.trim().isEmpty()) continue;
			final com.onwbp.adaptation.Request request = people.createRequest();
			request.setXPathFilter("./email=" + Favorites.quote(recipient.trim()));
			for (final Adaptation person : Tagging.rows(request))
			{
				if (People.actsFor(pRepository, person, pUser)) return true;
			}
		}
		return false;
	}
}
