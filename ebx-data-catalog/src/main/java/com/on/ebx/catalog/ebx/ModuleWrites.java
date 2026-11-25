package com.on.ebx.catalog.ebx;

import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ProcedureContext;

/**
 * Audit D-09 (tables): the writes the module derives from a write that EBX already allowed. A table trigger runs in the
 * transaction of the session that fired it, and since the rights of the catalog apply to the tables themselves
 * ({@link CatalogTableRights}), a steward who accepts a tag suggestion may not write the scan fields of the column the
 * trigger updates, a consumer who files an access request may not write the workflow instance the trigger records on
 * it. Such follow-up writes are the module's bookkeeping, not the person's: they run with all privileges for their
 * duration, and the procedure gets its previous setting back afterwards.
 */
public final class ModuleWrites
{
	private ModuleWrites()
	{
	}

	/** The body of a derived write. */
	public interface Body
	{
		void run() throws OperationException;
	}

	/** Runs {@code pBody} with all privileges on {@code pContext}, then restores the previous setting. */
	public static void privileged(final ProcedureContext pContext, final Body pBody) throws OperationException
	{
		if (pContext == null)
		{
			pBody.run();
			return;
		}
		final boolean before = pContext.isAllPrivileges();
		pContext.setAllPrivileges(true);
		try
		{
			pBody.run();
		}
		finally
		{
			pContext.setAllPrivileges(before);
		}
	}
}
