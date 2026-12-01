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
 * <p>
 * 2026-12-01: a "before" trigger cannot see the mode of the procedure that fired it ({@code BeforeModifyOccurrenceContext} has no
 * procedure context, and its own {@code isAllPrivileges()} only says whether the TRIGGER asked to write the record regardless of
 * permissions: always false unless the trigger called {@code setAllPrivileges()}). A trigger that must tell the module's own write
 * from a person's asks {@link #active()}: true on the thread that is inside {@link #privileged}. Seen on an instance: with
 * {@code isAllPrivileges()} the push trigger refused the module's own Approve.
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
			ModuleWrites.enter();
			try
			{
				pBody.run();
			}
			finally
			{
				ModuleWrites.leave();
			}
			return;
		}
		final boolean before = pContext.isAllPrivileges();
		pContext.setAllPrivileges(true);
		ModuleWrites.enter();
		try
		{
			pBody.run();
		}
		finally
		{
			ModuleWrites.leave();
			pContext.setAllPrivileges(before);
		}
	}

	private static final ThreadLocal<int[]> DEPTH = new ThreadLocal<int[]>();

	/** True while the current thread runs a write of the module ({@link #privileged}); what a "before" trigger asks. */
	public static boolean active()
	{
		final int[] depth = ModuleWrites.DEPTH.get();
		return depth != null && depth[0] > 0;
	}

	private static void enter()
	{
		int[] depth = ModuleWrites.DEPTH.get();
		if (depth == null)
		{
			depth = new int[1];
			ModuleWrites.DEPTH.set(depth);
		}
		depth[0]++;
	}

	private static void leave()
	{
		final int[] depth = ModuleWrites.DEPTH.get();
		if (depth != null && --depth[0] <= 0)
		{
			ModuleWrites.DEPTH.remove();
		}
	}
}
