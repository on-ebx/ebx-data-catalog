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
 * A favorite belongs to one user: everybody sees only their own rows, an administrator sees all of them, and
 * nobody edits them by hand (the star of the explorers writes them, with all privileges).
 */
public final class FavoriteAccessRule implements AccessRule
{
	static final UserMessage REASON = com.on.ebx.catalog.ebx.ui.Messages.getInfo(com.on.ebx.catalog.ebx.ui.Messages.class, "rule.favorite");

	@Override
	public AccessPermission getPermission(final Adaptation pRecord, final Session pSession, final SchemaNode pNode)
	{
		if (pRecord == null || !pRecord.isTableOccurrence()) return AccessPermission.getReadOnly(REASON);
		if (pSession.isUserInRole(Profile.ADMINISTRATOR)) return AccessPermission.getReadOnly(REASON);
		final String login = Favorites.login(pSession);
		return login != null && login.equals(pRecord.getString(CatalogPaths.Favorite.USER_LOGIN)) ? AccessPermission.getReadOnly(REASON) : AccessPermission.getHidden();
	}
}
