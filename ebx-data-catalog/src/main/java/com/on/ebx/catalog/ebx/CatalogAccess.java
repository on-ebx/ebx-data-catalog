package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.List;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.AccessPermission;
import com.orchestranetworks.service.ActionPermission;
import com.orchestranetworks.service.Profile;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.SessionPermissions;

/**
 * Who may use the entry points of the catalog that act with all privileges (the REST ingestion routes,
 * the installer). Such a procedure skips every permission of EBX, so the caller is checked first, against
 * EBX's own permissions: an administrator opens ingestion to a technical account by granting it, in the
 * dataset's permissions, the right to create records in the tables concerned. Nothing is configured here.
 */
public final class CatalogAccess
{
	private CatalogAccess()
	{
	}

	/** The tables an OpenLineage import creates rows in. */
	public static final Path[] LINEAGE_TABLES = { CatalogPaths.SOURCE, CatalogPaths.ASSET, CatalogPaths.COLUMN, CatalogPaths.JOB, CatalogPaths.RUN,
		CatalogPaths.LINEAGE_EDGE };

	/** The table the opening of the tag reviews writes (the review instance of each asset). */
	public static final Path[] TAG_REVIEW_TABLES = { CatalogPaths.ASSET };

	/** The system user (module startup, workflow steps, scheduled tasks) or a member of the built-in administrator role. */
	public static boolean isPrivileged(final Session pSession)
	{
		return pSession != null && (pSession.isSystemUser() || pSession.isUserInRole(Profile.ADMINISTRATOR));
	}

	/**
	 * Why {@code pSession} may not run {@code pRoute}, which writes {@code pTables} with all privileges; null when
	 * it may. Allowed: the system user, an administrator, and a user to whom EBX grants the creation of records in
	 * every one of these tables.
	 */
	public static String writeRefusal(final Session pSession, final Adaptation pDataset, final String pRoute, final Path... pTables)
	{
		if (pSession == null)
		{
			return CatalogAccess.refusal(pRoute, null, false, null);
		}
		if (CatalogAccess.isPrivileged(pSession))
		{
			return null;
		}
		final String user = pSession.getUserReference() == null ? null : pSession.getUserReference().getUserId();
		if (pDataset == null)
		{
			return CatalogAccess.refusal(pRoute, user, false, null);
		}
		final List<String> missing = new ArrayList<String>();
		for (final Path table : pTables)
		{
			if (!CatalogAccess.mayCreate(pSession, pDataset, table))
			{
				missing.add(table.getLastStep().format());
			}
		}
		return CatalogAccess.refusal(pRoute, user, true, missing);
	}

	/**
	 * The wording of a refusal, null when nothing is missing. Pure.
	 *
	 * @param pMissing the tables in which the user may not create records; ignored when the dataset is absent
	 */
	static String refusal(final String pRoute, final String pUser, final boolean pDatasetPresent, final List<String> pMissing)
	{
		if (pUser == null || pUser.trim().isEmpty())
		{
			return "This session is not authenticated: " + pRoute + " needs an EBX user.";
		}
		final String who = "User '" + pUser.trim() + "'";
		if (!pDatasetPresent)
		{
			return who + " may not use " + pRoute + ": the catalog dataset " + CatalogPaths.DATASPACE + "/" + CatalogPaths.DATASET
				+ " is not installed yet, and only an administrator's call (or a restart) installs it.";
		}
		if (pMissing == null || pMissing.isEmpty())
		{
			return null;
		}
		final StringBuilder tables = new StringBuilder();
		for (final String table : pMissing)
		{
			tables.append(tables.length() == 0 ? "" : ", ").append(table);
		}
		return who + " may not use " + pRoute + ": it writes the catalog with all privileges, so it needs the administrator role, or the permission to create records in "
			+ (pMissing.size() == 1 ? "table " : "tables ") + tables + " of dataset " + CatalogPaths.DATASPACE + "/" + CatalogPaths.DATASET
			+ " (missing here; an administrator grants it in the dataset's permissions).";
	}

	/** True when EBX lets the session create a record in the table: dataspace and dataset writable, table creation enabled. */
	static boolean mayCreate(final Session pSession, final Adaptation pDataset, final Path pTable)
	{
		try
		{
			if (pDataset.getSchemaNode().getNode(pTable) == null)
			{
				return false;
			}
			final SessionPermissions permissions = pSession.getPermissions();
			final AdaptationTable table = pDataset.getTable(pTable);
			if (!CatalogAccess.writable(permissions.getHomeAccessPermission(pDataset.getHome()))
				|| !CatalogAccess.writable(permissions.getAdaptationAccessPermission(pDataset))
				|| !CatalogAccess.writable(permissions.getNodeAccessPermission(table.getTableNode(), pDataset)))
			{
				return false;
			}
			final ActionPermission create = permissions.getTableActionPermissionToCreateRootOccurrence(table);
			return create != null && create.isEnabled();
		}
		catch (final RuntimeException denied)
		{
			return false;
		}
	}

	/** True for a privileged session, or one for which neither the dataspace nor the dataset is hidden by EBX permissions. */
	public static boolean canReadDataset(final Session pSession, final Adaptation pDataset)
	{
		if (pSession == null || pDataset == null)
		{
			return false;
		}
		if (CatalogAccess.isPrivileged(pSession))
		{
			return true;
		}
		try
		{
			final SessionPermissions permissions = pSession.getPermissions();
			return CatalogAccess.visible(permissions.getHomeAccessPermission(pDataset.getHome())) && CatalogAccess.visible(permissions.getAdaptationAccessPermission(pDataset));
		}
		catch (final RuntimeException denied)
		{
			return false;
		}
	}

	/**
	 * True when the session reads the record: its dataspace, dataset, table and the record itself are not
	 * hidden from it. Field-level rules are not looked at; a caller that returns field values checks them.
	 */
	public static boolean canRead(final Session pSession, final Adaptation pRecord)
	{
		if (pSession == null || pRecord == null)
		{
			return false;
		}
		try
		{
			final SessionPermissions permissions = pSession.getPermissions();
			final Adaptation dataset = pRecord.getContainer();
			return CatalogAccess.visible(permissions.getHomeAccessPermission(pRecord.getHome()))
				&& CatalogAccess.visible(permissions.getAdaptationAccessPermission(dataset))
				&& CatalogAccess.visible(permissions.getNodeAccessPermission(pRecord.getContainerTable().getTableNode(), dataset))
				&& CatalogAccess.visible(permissions.getNodeAccessPermission(pRecord.getSchemaNode(), pRecord));
		}
		catch (final RuntimeException denied)
		{
			return false;
		}
	}

	private static boolean visible(final AccessPermission pPermission)
	{
		return pPermission != null && !pPermission.isHidden();
	}

	private static boolean writable(final AccessPermission pPermission)
	{
		return pPermission != null && pPermission.isReadWrite();
	}
}
