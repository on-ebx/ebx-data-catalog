package com.on.ebx.catalog.ebx;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.base.text.UserMessage;
import com.orchestranetworks.schema.SchemaNode;
import com.orchestranetworks.service.AccessPermission;
import com.orchestranetworks.service.AccessRule;
import com.orchestranetworks.service.Profile;
import com.orchestranetworks.service.Session;

/**
 * Wave 10: a background task belongs to the user who launched it, as its job does ({@link CatalogJobs#find}): everybody
 * sees only their own rows, a catalog administrator (and the EBX administrator) sees all of them, and nobody edits them
 * by hand: the module writes them, with all privileges. Applied on top of {@link CatalogTableRights}, which hides the
 * table from a user without any catalog right.
 */
public final class BackgroundTaskAccessRule implements AccessRule
{
	static final UserMessage REASON = com.on.ebx.catalog.ebx.ui.Messages.getInfo(com.on.ebx.catalog.ebx.ui.Messages.class, "rule.backgroundTask");

	@Override
	public AccessPermission getPermission(final Adaptation pRecord, final Session pSession, final SchemaNode pNode)
	{
		if (pRecord == null || !pRecord.isTableOccurrence())
		{
			return AccessPermission.getReadOnly(BackgroundTaskAccessRule.REASON);
		}
		boolean wide;
		try
		{
			wide = pSession.isSystemUser() || pSession.isUserInRole(Profile.ADMINISTRATOR) || CatalogRights.has(pSession, CatalogRights.Right.ADMINISTER);
		}
		catch (final RuntimeException ex)
		{
			wide = false;
		}
		return BackgroundTaskAccessRule.visible(pRecord.getString(CatalogPaths.BackgroundTask.LAUNCHED_BY), CatalogRights.userOf(pSession), wide)
			? AccessPermission.getReadOnly(BackgroundTaskAccessRule.REASON) : AccessPermission.getHidden();
	}

	/** True when a task launched by {@code pOwner} is shown to {@code pUser}: their own, or anyone's to an administrator. Pure. */
	static boolean visible(final String pOwner, final String pUser, final boolean pAdministrator)
	{
		return pAdministrator || pOwner != null && pOwner.equals(pUser);
	}
}
