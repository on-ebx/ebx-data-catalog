package com.on.ebx.catalog.ebx;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.service.Profile;

/**
 * Audit D-09: the rights an administrator gave in the table {@code AccessRight} ("Access rights") of the catalog
 * dataset, as {@link CatalogRights} reads them: role of the directory -> right. The table is small and is asked on
 * every call, every menu and every form pane, so its content is kept for {@link #TTL_MILLIS}: a change applies within
 * that delay, without a restart.
 * <p>
 * Anything that prevents the read (dataset not installed yet, a model loaded before the table existed, a row that
 * cannot be understood) gives no right: the EBX administrator and the default roles still pass, nobody else does.
 */
final class AccessRightTable implements CatalogRights.Grants
{
	static final long TTL_MILLIS = 5000L;
	private volatile Map<Profile, CatalogRights.Right> cached = Collections.<Profile, CatalogRights.Right> emptyMap();
	private volatile long readAt;

	@Override
	public Map<Profile, CatalogRights.Right> byProfile()
	{
		final long now = System.currentTimeMillis();
		if (this.readAt != 0L && now - this.readAt < AccessRightTable.TTL_MILLIS)
		{
			return this.cached;
		}
		Map<Profile, CatalogRights.Right> read;
		try
		{
			read = AccessRightTable.read(CatalogInstaller.dataset(Repository.getDefault()));
		}
		catch (final RuntimeException ex)
		{
			read = Collections.<Profile, CatalogRights.Right> emptyMap();
		}
		catch (final LinkageError ex)
		{
			read = Collections.<Profile, CatalogRights.Right> emptyMap();
		}
		this.cached = read;
		this.readAt = now;
		return read;
	}

	/** The rows of the table (read with no session: this is the module asking its own configuration, never shown to anybody). */
	static Map<Profile, CatalogRights.Right> read(final Adaptation pDataset)
	{
		if (pDataset == null || pDataset.getSchemaNode().getNode(CatalogPaths.ACCESS_RIGHT) == null)
		{
			return Collections.<Profile, CatalogRights.Right> emptyMap();
		}
		final AdaptationTable table = pDataset.getTable(CatalogPaths.ACCESS_RIGHT);
		final Map<Profile, CatalogRights.Right> rights = new LinkedHashMap<Profile, CatalogRights.Right>();
		final RequestResult rows = table.createRequestResult(null);
		try
		{
			for (Adaptation row = rows.nextAdaptation(); row != null; row = rows.nextAdaptation())
			{
				final Profile profile = AccessRightTable.profile(row.getString(CatalogPaths.AccessRight.PROFILE));
				final CatalogRights.Right right = CatalogRights.Right.named(row.getString(CatalogPaths.AccessRight.RIGHT));
				if (profile != null && right != null)
				{
					rights.put(profile, right);
				}
			}
		}
		finally
		{
			rows.close();
		}
		return Collections.unmodifiableMap(rights);
	}

	/** The profile a row names when it may receive a right (a role or "Everyone"), null otherwise. */
	static Profile profile(final String pFormatted)
	{
		if (pFormatted == null || pFormatted.trim().isEmpty())
		{
			return null;
		}
		try
		{
			final Profile profile = Profile.parse(pFormatted.trim());
			return CatalogRoleEnumeration.eligible(profile) ? profile : null;
		}
		catch (final IllegalArgumentException ex)
		{
			return null;
		}
	}
}
