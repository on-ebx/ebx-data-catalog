package com.on.ebx.catalog.ebx;

import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.on.ebx.catalog.core.CatalogPaths;
import com.orchestranetworks.schema.Path;

/**
 * Audit D-20: who launched a publication of an output port and who last changed what it publishes. The two
 * stamps are written by the module ({@link OutputPorts#launchPublication} for the launch, {@code OutputPortTrigger}
 * for the definition) and put back when somebody edits them by hand, so a person cannot sign for another. The pure
 * decisions live here so they are tested without a repository.
 * <p>
 * EBX history is the other half of the trail (it keeps every value, not only the last change): it is a table
 * setting of the data model that this module does not turn on; see {@code docs/OPERATIONS.md}.
 */
public final class OutputPortAudit
{
	private OutputPortAudit()
	{
	}

	/** What a port publishes and how: a change to one of these is a change of the contract. The run results and the stamps are not. */
	static final List<Path> DEFINITION = Arrays.asList(CatalogPaths.OutputPort.CODE, CatalogPaths.OutputPort.DATA_PRODUCT, CatalogPaths.OutputPort.KIND,
		CatalogPaths.OutputPort.CONTRACT_VERSION, CatalogPaths.OutputPort.TARGET_SOURCE, CatalogPaths.OutputPort.TARGET_SCHEMA,
		CatalogPaths.OutputPort.CONNECTORS_MAPPINGS, CatalogPaths.OutputPort.MAX_RECORDS, CatalogPaths.OutputPort.AUTHORITATIVE, CatalogPaths.OutputPort.FORMAT,
		CatalogPaths.OutputPort.SCHEMA_URL, CatalogPaths.OutputPort.MAX_LAG_MINUTES, CatalogPaths.OutputPort.AUTO_PUBLISH, CatalogPaths.OutputPort.ACCESS_MODE,
		CatalogPaths.OutputPort.STATUS);

	/** Set while the module itself writes the launch stamp, so the trigger lets that write through (and only that one). */
	private static final ThreadLocal<Boolean> STAMPING = new ThreadLocal<Boolean>();

	static void stamping(final boolean pOn)
	{
		if (pOn) OutputPortAudit.STAMPING.set(Boolean.TRUE);
		else OutputPortAudit.STAMPING.remove();
	}

	public static boolean stamping()
	{
		return Boolean.TRUE.equals(OutputPortAudit.STAMPING.get());
	}

	/** The fields whose change counts as a change of the definition, for the trigger that asks EBX which of them changed. */
	public static List<Path> definitionPaths()
	{
		return OutputPortAudit.DEFINITION;
	}

	/** True when at least one of the changed field paths belongs to the definition of the port. Pure. */
	public static boolean definitionChanged(final Collection<String> pChangedPaths)
	{
		final Set<String> changed = new HashSet<String>(pChangedPaths);
		for (final Path path : OutputPortAudit.DEFINITION)
		{
			if (changed.contains(path.format())) return true;
		}
		return false;
	}

	/** What the stamp says: the user id, or {@code system} for the system user (SLA task, module startup, workflow). Pure. */
	public static String actor(final boolean pSystemUser, final String pUserId)
	{
		if (pSystemUser || pUserId == null || pUserId.trim().isEmpty()) return "system";
		final String id = pUserId.trim();
		return id.length() > 120 ? id.substring(0, 120) : id;
	}
}
