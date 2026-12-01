package com.on.ebx.catalog.ebx;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.base.text.UserMessage;
import com.orchestranetworks.schema.SchemaNode;
import com.orchestranetworks.service.AccessPermission;
import com.orchestranetworks.service.AccessRule;
import com.orchestranetworks.service.Session;

/**
 * 2026-12-01: the rows a person made, or that are about what a person did, are that person's, in the EBX screens and Data Services
 * too. The search page and the dashboard already showed each user their own saved searches and widgets, but the tables themselves
 * were readable by every holder of a catalog right, and so was the log of who opened which asset, which the usage page reserves to
 * stewards.
 * <ul>
 * <li>{@link CatalogTableRights.Rows#OWN_OR_SHARED} (SavedSearch): the rows whose owner is the reader, and the shared ones;</li>
 * <li>{@link CatalogTableRights.Rows#OWN} (DashboardWidget): the rows whose owner is the reader;</li>
 * <li>{@link CatalogTableRights.Rows#OWN_BELOW_STEWARD} (AssetView): every row for STEWARD and above, their own views for the
 * others.</li>
 * </ul>
 * A catalog administrator, the EBX administrator and the system user see every row. Nobody edits these rows by hand: the module
 * writes them, with all privileges, after its own checks (as for favorites and background tasks). Applied on top of
 * {@link CatalogTableRights}, which hides the table from a user without any catalog right; which table follows which rule is said
 * there ({@link CatalogTableRights.Policy#rows}).
 */
public final class OwnRowsAccessRule implements AccessRule
{
	static final UserMessage REASON = com.on.ebx.catalog.ebx.ui.Messages.getInfo(com.on.ebx.catalog.ebx.ui.Messages.class, "rule.ownRows");

	private final CatalogTableRights.Policy policy;

	public OwnRowsAccessRule(final CatalogTableRights.Policy pPolicy)
	{
		this.policy = pPolicy;
	}

	@Override
	public AccessPermission getPermission(final Adaptation pRecord, final Session pSession, final SchemaNode pNode)
	{
		if (pRecord == null || !pRecord.isTableOccurrence())
		{
			return AccessPermission.getReadOnly(OwnRowsAccessRule.REASON);
		}
		// the session's right, looked up once per few seconds and kept on the session: EBX asks this rule for every record it shows.
		// A session that cannot answer holds nothing and sees its own rows at most.
		final CatalogTableRights.Held held = CatalogTableRights.held(pSession);
		final CatalogRights.Right granted = held == null ? null : held.right;
		final boolean administrator = held != null && held.ebxAdministrator;
		final String login = Favorites.login(pSession);
		final boolean visible;
		if (CatalogPaths.ASSET_VIEW.equals(this.policy.table))
		{
			visible = OwnRowsAccessRule.visible(this.policy.rows, OwnRowsAccessRule.viewer(pRecord.getString(CatalogPaths.AssetView.SESSION_REF)), false, login, granted, administrator);
		}
		else
		{
			// SavedSearch and DashboardWidget name their owner in ./owner; only a saved search can be shared
			final boolean shared = CatalogPaths.SAVED_SEARCH.equals(this.policy.table) && Boolean.TRUE.equals(pRecord.get(CatalogPaths.SavedSearch.SHARED));
			visible = OwnRowsAccessRule.visible(this.policy.rows, pRecord.getString(CatalogPaths.SavedSearch.OWNER), shared, login, granted, administrator);
		}
		return visible ? AccessPermission.getReadOnly(OwnRowsAccessRule.REASON) : AccessPermission.getHidden();
	}

	/** Pure: the login of a page view, written by the module as {@code <login>|<day>}; null when the row names nobody. */
	static String viewer(final String pSessionRef)
	{
		if (pSessionRef == null)
		{
			return null;
		}
		final int bar = pSessionRef.lastIndexOf('|');
		final String login = bar < 0 ? pSessionRef : pSessionRef.substring(0, bar);
		return login.isEmpty() ? null : login;
	}

	/**
	 * Pure: whether a row is shown to a reader.
	 *
	 * @param pRows what the table's policy says of its rows
	 * @param pOwner the login the row belongs to, null when it names nobody (then only those who see every row see it)
	 * @param pShared the row is shared with everyone (saved searches)
	 * @param pLogin the reader
	 * @param pGranted the reader's catalog right, null for none
	 * @param pAdministrator the reader is the EBX administrator or the system user
	 */
	static boolean visible(final CatalogTableRights.Rows pRows, final String pOwner, final boolean pShared, final String pLogin, final CatalogRights.Right pGranted,
		final boolean pAdministrator)
	{
		if (pRows == null || pRows == CatalogTableRights.Rows.ALL || pAdministrator || pGranted == CatalogRights.Right.ADMINISTER)
		{
			return true;
		}
		if (pRows == CatalogTableRights.Rows.OWN_BELOW_STEWARD && pGranted != null && pGranted.covers(CatalogRights.Right.STEWARD))
		{
			return true;
		}
		if (pRows == CatalogTableRights.Rows.OWN_OR_SHARED && pShared)
		{
			return true;
		}
		return pOwner != null && pLogin != null && pOwner.equals(pLogin);
	}
}
