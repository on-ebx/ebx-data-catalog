package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.SchemaNode;
import com.orchestranetworks.service.AccessPermission;
import com.orchestranetworks.service.ActionPermission;
import com.orchestranetworks.service.LoggingCategory;
import com.orchestranetworks.service.ServiceKey;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.SessionPermissions;
import com.orchestranetworks.workflow.PublishedProcessKey;
import com.orchestranetworks.workflow.WorkflowEngine;

/**
 * The FIELD layer of the catalog's permissions (rule of 2026-10-14, explorer-designer/PERMISSIONS.md): what a screen shows,
 * facets, searches, sorts or derives from a field is dropped when EBX hides that field from the reader. Public Javadoc APIs
 * only: {@link SessionPermissions#getNodeAccessPermission(SchemaNode, Adaptation)} on the dataset (rules that do not depend on
 * the record) and on the record (record-dependent rules, which {@code Request.setSession} ignores by its own Javadoc).
 * <p>
 * One instance per request (never shared between users), installed for the duration of a screen's rendering or of one AJAX /
 * MCP call with {@link #open}; {@code FormHtml.value} consults the current one, so every value a screen reads through it
 * comes back null when hidden. Without a session (module tasks, triggers), nothing is hidden: those are not screens.
 * <p>
 * Cost: a dataset-level answer is computed once per (dataset, field) and request. A record-level answer costs one
 * permission evaluation per (record, field); it is spent on what the page DRAWS (the cards of one window), at most
 * {@link #RECORD_CHECKS} per request, and never while a server-side index is built ({@link #datasetOnly}): an index of
 * 100,000 assets times ten fields would be a million evaluations per reader and per rebuild. So record-dependent field rules
 * are exact on every card, every client-side search and every id posted back, and approximate (dataset level, the same
 * limit as EBX's own query engine per the Javadoc of {@code QueryPermissionException}) in the facet counts, the sort keys
 * and the server-side search of a catalog larger than one window. Fail closed: a permission that cannot be evaluated hides.
 * <p>
 * Cost, measured 2026-11-10 on the RC (asset explorer 8.3 s of server time, marketplace 2.1 s, every thread sample inside this
 * class): on a record of a request result, {@code Adaptation.getContainer()} re-reads the dataset from the blocks at EVERY
 * call, and this class called it twice per field of every card. So the dataset of a record is now read once per table and
 * request ({@link #container}), the per-record key is built without it, and on the catalog's OWN tables (those of
 * {@link CatalogTableRights#policies()} on the module's model) the record-level answer is exact without one evaluation per
 * field: their field rules ({@code AdministeredFieldRule}) depend on the session only, so they are already in the dataset-level
 * answer, and their record rules ({@code RecordRule} and the extras on top) answer for the record as a whole, so the record
 * level adds exactly "is the record readable" ({@link #readable}, one evaluation per record, memoised). Any other table keeps
 * the evaluation per (record, field).
 */
public final class FieldAccess
{
	/** Record-level evaluations one request may spend (the cards of a window and the candidates of a search fit easily). */
	public static final int RECORD_CHECKS = 50000;

	private static final ThreadLocal<FieldAccess> CURRENT = new ThreadLocal<FieldAccess>();
	private static volatile boolean warned;

	private final Session session;
	private final SessionPermissions permissions;
	private final Map<String, Boolean> datasetLevel = new HashMap<String, Boolean>();
	private final Map<String, Boolean> recordLevel = new HashMap<String, Boolean>();
	private final Map<String, Boolean> recordReadable = new HashMap<String, Boolean>();
	private final Map<String, Boolean> launch = new HashMap<String, Boolean>();
	/** The dataset of each table met (the table object of a record is shared per table), see the class comment. */
	private final Map<AdaptationTable, Adaptation> containers = new IdentityHashMap<AdaptationTable, Adaptation>();
	/** Whether each table met is one of the catalog's own, see the class comment. */
	private final Map<AdaptationTable, Boolean> ownTables = new IdentityHashMap<AdaptationTable, Boolean>();
	/** D3-08: a number per table object met in this request, in the order met: the part of a record key that tells two tables of the same path apart. */
	private final Ordinals tableNumbers = new Ordinals();
	private int budget;
	private int datasetOnly;
	/** D2-04: the per-build probe of record-dependent rules, live only inside the outermost {@link #datasetOnly}. */
	private FieldRuleProbe probe;
	/** True when a record-level rule could not be evaluated for lack of budget (the answer fell back to the dataset level). */
	private boolean approximate;

	private FieldAccess(final Session pSession)
	{
		this(pSession, FieldAccess.RECORD_CHECKS);
	}

	private FieldAccess(final Session pSession, final int pBudget)
	{
		this.session = pSession;
		this.budget = Math.max(0, pBudget);
		SessionPermissions p = null;
		try
		{
			if (pSession != null) p = pSession.getPermissions();
		}
		catch (final RuntimeException ignored)
		{
			p = null;
		}
		this.permissions = p;
	}

	/** A new instance for this session (not installed). */
	public static FieldAccess of(final Session pSession)
	{
		return new FieldAccess(pSession);
	}

	/**
	 * A new instance whose record-level evaluations are capped at {@code pRecordChecks} instead of {@link #RECORD_CHECKS}: the
	 * per-record pass of the explorers' exact counts (IndexCache.recordMasks), which asks one evaluation per (record, field).
	 */
	public static FieldAccess of(final Session pSession, final int pRecordChecks)
	{
		return new FieldAccess(pSession, pRecordChecks);
	}

	/** The instance installed on this thread for {@code pSession}, else a new one (not installed). */
	public static FieldAccess forSession(final Session pSession)
	{
		final FieldAccess current = FieldAccess.CURRENT.get();
		return current != null && current.session == pSession ? current : new FieldAccess(pSession);
	}

	/** The instance installed on this thread, null outside a screen. */
	public static FieldAccess current()
	{
		return FieldAccess.CURRENT.get();
	}

	/** What {@link #open} returns: closing it puts back what was installed before. */
	public static final class Scope implements AutoCloseable
	{
		private final FieldAccess previous;
		public final FieldAccess access;

		Scope(final FieldAccess pPrevious, final FieldAccess pAccess)
		{
			this.previous = pPrevious;
			this.access = pAccess;
		}

		@Override
		public void close()
		{
			if (this.previous == null) FieldAccess.CURRENT.remove();
			else FieldAccess.CURRENT.set(this.previous);
		}
	}

	/** Installs the field layer of {@code pSession} on this thread until the returned scope is closed (reuses the installed one for the same session). */
	public static Scope open(final Session pSession)
	{
		final FieldAccess previous = FieldAccess.CURRENT.get();
		final FieldAccess access = previous != null && previous.session == pSession ? previous : new FieldAccess(pSession);
		FieldAccess.CURRENT.set(access);
		return new Scope(previous, access);
	}

	public Session session()
	{
		return this.session;
	}

	/** False without a session: nothing is hidden. */
	public boolean active()
	{
		return this.session != null;
	}

	public boolean approximate()
	{
		return this.approximate;
	}

	/** Runs {@code pWork} with the record-dependent rules answered at the dataset level (index builds; see the class comment). */
	public <T> T datasetOnly(final Supplier<T> pWork)
	{
		if (this.datasetOnly++ == 0) this.probe = new FieldRuleProbe(FieldRuleProbe.configuredSample());
		try
		{
			return pWork.get();
		}
		finally
		{
			if (--this.datasetOnly == 0) this.probe = null;
		}
	}

	// ------------------------------------------------------------------ dataset level

	/** Whether the field {@code pField} (relative to a record of {@code pTable}) is hidden in the whole dataset; a field the model lacks is hidden. */
	public boolean hidden(final Adaptation pDataset, final Path pTable, final Path pField)
	{
		if (!this.active()) return false;
		if (pDataset == null) return true;
		final SchemaNode table = pDataset.getSchemaNode().getNode(pTable);
		final SchemaNode node = table == null ? null : table.getTableOccurrenceRootNode().getNode(pField);
		return node == null || this.hiddenNode(node, pDataset);
	}

	/** Whether the table itself is hidden in the dataset. */
	public boolean tableHidden(final Adaptation pDataset, final Path pTable)
	{
		if (!this.active()) return false;
		if (pDataset == null) return true;
		final SchemaNode table = pDataset.getSchemaNode().getNode(pTable);
		return table == null || this.hiddenNode(table, pDataset);
	}

	/** True when any of the fields is hidden in the dataset (a flag or a figure that reads them disappears). */
	public boolean anyHidden(final Adaptation pDataset, final Path pTable, final Path... pFields)
	{
		for (final Path field : pFields)
			if (this.hidden(pDataset, pTable, field)) return true;
		return false;
	}

	/** The fields of the list the reader may see in the dataset, order kept (a search or a filter never names the others). */
	public List<Path> visible(final Adaptation pDataset, final Path pTable, final Collection<Path> pFields)
	{
		final List<Path> out = new ArrayList<Path>();
		for (final Path field : pFields)
			if (!this.hidden(pDataset, pTable, field)) out.add(field);
		return out;
	}

	private boolean hiddenNode(final SchemaNode pNode, final Adaptation pDataset)
	{
		final String key = FieldAccess.datasetKey(pDataset) + "|" + pNode.getPathInSchema().format();
		final Boolean known = this.datasetLevel.get(key);
		if (known != null) return known.booleanValue();
		final boolean hidden = this.evaluate(pNode, pDataset);
		this.datasetLevel.put(key, Boolean.valueOf(hidden));
		return hidden;
	}

	private boolean evaluate(final SchemaNode pNode, final Adaptation pDatasetOrRecord)
	{
		if (this.permissions == null) return true;
		try
		{
			final AccessPermission permission = this.permissions.getNodeAccessPermission(pNode, pDatasetOrRecord);
			return permission == null || permission.isHidden();
		}
		catch (final RuntimeException failure)
		{
			if (!FieldAccess.warned)
			{
				FieldAccess.warned = true;
				LoggingCategory.getKernel().warn("[data-catalog] a field permission could not be evaluated, the field is hidden (fail closed): " + failure);
			}
			return true;
		}
	}

	static String datasetKey(final Adaptation pDataset)
	{
		return pDataset.getHome().getKey().format() + "/" + pDataset.getAdaptationName().getStringName();
	}

	// ------------------------------------------------------------------ record level

	/** Whether the field is hidden on this record: hidden in the dataset, or by a record-dependent rule (see the class comment for the bound). */
	public boolean hidden(final Adaptation pRecord, final Path pField)
	{
		if (!this.active() || pRecord == null) return false;
		final SchemaNode node = pRecord.getSchemaNode().getNode(pField);
		if (node == null) return false; // the caller reads nothing there anyway
		if (!pRecord.isTableOccurrence()) return this.hiddenNode(node, pRecord);
		if (this.hiddenNode(node, this.container(pRecord))) return true;
		if (this.datasetOnly > 0) return false;
		if (this.ownTable(pRecord)) return !this.readable(pRecord);
		final String key = this.recordKey(node, pRecord);
		final Boolean known = this.recordLevel.get(key);
		if (known != null) return known.booleanValue();
		if (this.budget <= 0)
		{
			this.approximate = true;
			return false;
		}
		this.budget--;
		final boolean hidden = this.evaluate(node, pRecord);
		this.recordLevel.put(key, Boolean.valueOf(hidden));
		return hidden;
	}

	/**
	 * The record-level answer for a field of a table record, always exact (no budget, not answered at the dataset level during an
	 * index build): what admits a row on a screen (MarketplaceAuthorization). Outside an index build the answer is kept, so the
	 * {@link #hidden(Adaptation, Path)} of the same card reuses it instead of asking EBX a second time (2026-10-23: each field of a
	 * marketplace card was evaluated twice). During a build nothing is kept: a large catalog would fill the request's map.
	 */
	public boolean hiddenOnRecord(final SchemaNode pNode, final Adaptation pRecord)
	{
		if (this.datasetOnly > 0 && this.probe != null && pRecord.isTableOccurrence())
		{
			// D2-04: during a build, hidden in the dataset = hidden; else EBX is asked for every record only where the probe has found a
			// record-dependent rule (see FieldRuleProbe for the bound)
			if (this.hiddenNode(pNode, this.container(pRecord))) return true;
			return this.probe.hidden(pRecord.getContainerTable().getTablePath().format() + "|" + pNode.getPathInSchema().format(), new FieldRuleProbe.Evaluator()
			{
				@Override
				public boolean hidden()
				{
					return FieldAccess.this.evaluate(pNode, pRecord);
				}
			});
		}
		if (this.datasetOnly > 0 || !pRecord.isTableOccurrence()) return this.evaluate(pNode, pRecord);
		if (this.hiddenNode(pNode, this.container(pRecord))) return true;
		if (this.ownTable(pRecord)) return !this.readable(pRecord);
		final String key = this.recordKey(pNode, pRecord);
		final Boolean known = this.recordLevel.get(key);
		if (known != null) return known.booleanValue();
		final boolean hidden = this.evaluate(pNode, pRecord);
		this.recordLevel.put(key, Boolean.valueOf(hidden));
		return hidden;
	}

	/**
	 * Numbers objects by identity, from 1, in the order they are first met. Audit D3-08: the key of an answer used {@code System.identityHashCode},
	 * which is not unique (two table objects of the same path, the dataset's and its copy in a child dataspace, could share an answer in theory).
	 */
	static final class Ordinals
	{
		private final Map<Object, Integer> numbers = new IdentityHashMap<Object, Integer>();

		int of(final Object pObject)
		{
			Integer n = this.numbers.get(pObject);
			if (n == null)
			{
				n = Integer.valueOf(this.numbers.size() + 1);
				this.numbers.put(pObject, n);
			}
			return n.intValue();
		}
	}

	/** The key of a (record, field) answer, built without {@code getContainer()} (the table object identifies the dataset and the table). */
	private String recordKey(final SchemaNode pNode, final Adaptation pRecord)
	{
		return this.recordKey(pRecord) + "|" + pNode.getPathInSchema().format();
	}

	private String recordKey(final Adaptation pRecord)
	{
		final AdaptationTable table = pRecord.getContainerTable();
		return this.tableNumbers.of(table) + "|" + table.getTablePath().format() + "|" + pRecord.getOccurrencePrimaryKey().format();
	}

	/** The dataset of a record, read once per table and request (see the class comment); the record itself when it is not a table occurrence. */
	private Adaptation container(final Adaptation pRecord)
	{
		if (!pRecord.isTableOccurrence()) return pRecord;
		final AdaptationTable table = pRecord.getContainerTable();
		Adaptation dataset = this.containers.get(table);
		if (dataset == null)
		{
			dataset = pRecord.getContainer();
			this.containers.put(table, dataset);
		}
		return dataset;
	}

	/** Whether the record's table is one of the catalog's own (see the class comment), decided once per table and request. */
	private boolean ownTable(final Adaptation pRecord)
	{
		final AdaptationTable table = pRecord.getContainerTable();
		final Boolean known = this.ownTables.get(table);
		if (known != null) return known.booleanValue();
		boolean own;
		try
		{
			own = CatalogTableRights.policies().containsKey(table.getTablePath()) && CatalogInstaller.belongsTo(this.container(pRecord), com.on.ebx.catalog.core.CatalogPaths.MODULE_NAME);
		}
		catch (final RuntimeException unknown)
		{
			own = false;
		}
		this.ownTables.put(table, Boolean.valueOf(own));
		return own;
	}

	/** Whether the record itself may be read (record access rules); a record that cannot be checked is not readable. */
	public boolean readable(final Adaptation pRecord)
	{
		if (pRecord == null) return false;
		if (!this.active()) return true;
		if (this.permissions == null) return false;
		final String key = pRecord.isTableOccurrence() ? this.recordKey(pRecord) : null;
		if (key != null)
		{
			final Boolean known = this.recordReadable.get(key);
			if (known != null) return known.booleanValue();
		}
		boolean readable;
		try
		{
			final AccessPermission permission = this.permissions.getAdaptationAccessPermission(pRecord);
			readable = permission != null && !permission.isHidden();
		}
		catch (final RuntimeException failure)
		{
			readable = false;
		}
		if (key != null) this.recordReadable.put(key, Boolean.valueOf(readable));
		return readable;
	}

	/** The value of a field of a record, null when the reader may not see it. */
	public Object value(final Adaptation pRecord, final Path pField)
	{
		if (pRecord == null || pRecord.getSchemaNode().getNode(pField) == null) return null;
		return this.hidden(pRecord, pField) ? null : pRecord.get(pField);
	}

	/** The fields of a record the reader may see, among those given (record level). */
	public List<Path> visible(final Adaptation pRecord, final Collection<Path> pFields)
	{
		final List<Path> out = new ArrayList<Path>();
		for (final Path field : pFields)
			if (!this.hidden(pRecord, field)) out.add(field);
		return out;
	}

	// ------------------------------------------------------------------ fingerprint (caches of the explorers)

	/**
	 * A short text naming every field and table of the dataset hidden from the reader at the dataset level: part of the key of
	 * a per-reader index, so that a field rule changed for the reader rebuilds it (a rule change touches no table date).
	 */
	public String fingerprint(final Adaptation pDataset)
	{
		if (!this.active() || pDataset == null) return "";
		final StringBuilder hidden = new StringBuilder();
		this.walk(pDataset, pDataset.getSchemaNode(), hidden, 0);
		return Integer.toHexString(hidden.toString().hashCode()) + ":" + hidden.length();
	}

	private void walk(final Adaptation pDataset, final SchemaNode pNode, final StringBuilder pHidden, final int pDepth)
	{
		if (pNode == null || pDepth > 12) return;
		for (final SchemaNode child : pNode.getNodeChildren())
		{
			if (child.isTableNode())
			{
				if (this.hiddenNode(child, pDataset))
				{
					pHidden.append(child.getPathInSchema().format()).append(';');
					continue;
				}
				this.walk(pDataset, child.getTableOccurrenceRootNode(), pHidden, pDepth + 1);
			}
			else if (child.isTerminalValue())
			{
				if (this.hiddenNode(child, pDataset)) pHidden.append(child.getPathInSchema().format()).append(';');
			}
			else if (child.isComplex())
			{
				this.walk(pDataset, child, pHidden, pDepth + 1);
			}
		}
	}

	// ------------------------------------------------------------------ actions

	/** Whether the reader may create a record in the table: the table must be visible AND creation allowed (Javadoc of getTableActionPermissionToCreateRootOccurrence). */
	public boolean mayCreate(final AdaptationTable pTable)
	{
		if (!this.active()) return true;
		if (pTable == null || this.permissions == null) return false;
		try
		{
			if (this.hiddenNode(pTable.getTableNode(), pTable.getContainerAdaptation())) return false;
			final ActionPermission create = this.permissions.getTableActionPermissionToCreateRootOccurrence(pTable);
			return create != null && create.isEnabled();
		}
		catch (final RuntimeException failure)
		{
			return false;
		}
	}

	/** Whether the reader may run a service on a table (EBX's service permissions, the same as its menus). */
	public boolean mayRun(final ServiceKey pService, final AdaptationTable pTable)
	{
		if (!this.active()) return true;
		if (pService == null || pTable == null || this.permissions == null) return false;
		try
		{
			if (this.hiddenNode(pTable.getTableNode(), pTable.getContainerAdaptation())) return false;
			final ActionPermission run = this.permissions.getTableActionPermissionForService(pService, pTable);
			return run != null && run.isEnabled();
		}
		catch (final RuntimeException failure)
		{
			return false;
		}
	}

	/**
	 * Whether the reader may run a service on a RECORD (a record service such as the tag review): EBX's service permission on the
	 * record's node, the one its record menus apply ({@link SessionPermissions#getNodeActionPermissionForService}), and the record
	 * itself must be readable.
	 */
	public boolean mayRunOn(final ServiceKey pService, final Adaptation pRecord)
	{
		if (!this.active()) return true;
		if (pService == null || pRecord == null || this.permissions == null || !this.readable(pRecord)) return false;
		try
		{
			final ActionPermission run = this.permissions.getNodeActionPermissionForService(pService, pRecord.getSchemaNode(), pRecord);
			return run != null && run.isEnabled();
		}
		catch (final RuntimeException failure)
		{
			return false;
		}
	}

	/** The records of the list the reader may read (record access rules), order kept; every record without a session. */
	public List<Adaptation> readableOnly(final Collection<Adaptation> pRecords)
	{
		final List<Adaptation> out = new ArrayList<Adaptation>();
		if (pRecords == null) return out;
		for (final Adaptation r : pRecords)
			if (r != null && this.readable(r)) out.add(r);
		return out;
	}

	/** Whether the reader may launch the workflow publication ({@link WorkflowEngine#isUserAuthorizedToLaunch}), memoised per request. */
	public boolean mayLaunch(final com.orchestranetworks.instance.Repository pRepository, final String pPublication)
	{
		if (!this.active()) return true;
		if (pRepository == null || pPublication == null || pPublication.trim().isEmpty()) return false;
		final Boolean known = this.launch.get(pPublication);
		if (known != null) return known.booleanValue();
		boolean may;
		try
		{
			may = WorkflowEngine.getFromRepository(pRepository, this.session).isUserAuthorizedToLaunch(PublishedProcessKey.forName(pPublication));
		}
		catch (final RuntimeException failure)
		{
			may = false;
		}
		this.launch.put(pPublication, Boolean.valueOf(may));
		return may;
	}

	/** For tests and logs: the answers computed so far at the dataset level. */
	Map<String, Boolean> datasetAnswers()
	{
		return new LinkedHashMap<String, Boolean>(this.datasetLevel);
	}
}
