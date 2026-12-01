package com.on.ebx.catalog.ebx;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.CatalogPaths.DQRuleOccurrence;
import com.on.ebx.catalog.core.CatalogPaths.DQRuleTemplate;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.SchemaNode;
import com.orchestranetworks.schema.info.SchemaFacetBoundaryMaxInclusive;
import com.orchestranetworks.schema.info.SchemaFacetBoundaryMinInclusive;
import com.orchestranetworks.schema.info.SchemaFacetMaxLength;
import com.orchestranetworks.schema.info.SchemaFacetMinLength;
import com.orchestranetworks.schema.info.SchemaFacetPattern;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Data quality (2026-11-25): where rule occurrences come from without anyone typing them.
 *
 * <ul>
 * <li><b>Templates on glossary terms and classification tags</b> (rule automation): an approved template with automation on puts
 * one occurrence on every column that carries one of its terms or tags, now and whenever a column gets the term or the tag;
 * editing the template re-aligns the occurrences it created.</li>
 * <li><b>The EBX data model</b> (only EBX can do this): the constraints a table already enforces (mandatory field, length, pattern,
 * numeric bounds, enumeration) become enforced rules, checked on every record to find the data that predates them or got in with
 * a warning.</li>
 * </ul>
 * <b>A rule is switched off, never deleted, when what put it there no longer holds</b> (2026-12-01): the column lost the term or
 * the tag of the template, the model no longer has the constraint. The rule
 * keeps its runs, its score history and its tickets, and its message says why it is off. When the reason comes back (the column
 * gets the term again) a rule the catalog had switched off that way is switched on again; a rule a steward switched off is never
 * switched on by the catalog for that reason.
 * <p>
 * Every write runs with all privileges ({@link ModuleWrites}): it is the module's bookkeeping, not the person's.
 */
public final class DQAutomation
{
	private DQAutomation()
	{
	}

	// ------------------------------------------------------------------ roll-ups of a batch

	/** The columns and assets whose scores a batch of the module must roll up once it is done. */
	static final class Batch
	{
		final Set<String> columns = new LinkedHashSet<String>();
		final Set<String> assets = new LinkedHashSet<String>();
	}

	private static final ThreadLocal<Batch> BATCH = new ThreadLocal<Batch>();

	/**
	 * Recomputes the scores that depend on these columns and assets. Inside a batch of the module ({@link #batch}) the keys are only
	 * collected: the batch rolls up once at its end. 2026-12-01: a template with N rules whose criticality changed (or that was retired)
	 * rolled up once per rule, and each roll-up reloads every rule occurrence and every scorecard.
	 */
	public static void rollup(final ProcedureContext pContext, final Adaptation pDataset, final Collection<String> pColumns, final Collection<String> pAssets)
		throws OperationException
	{
		if (pColumns.isEmpty() && pAssets.isEmpty())
		{
			return;
		}
		final Batch batch = DQAutomation.BATCH.get();
		if (batch != null)
		{
			batch.columns.addAll(pColumns);
			batch.assets.addAll(pAssets);
			return;
		}
		ModuleWrites.privileged(pContext, new ModuleWrites.Body()
		{
			@Override
			public void run() throws OperationException
			{
				DQEngine.rollupMany(pContext, pDataset, pColumns, pAssets);
			}
		});
	}

	/** Opens a batch on this thread; null when one is already open (the outer one rolls up). */
	static Batch open()
	{
		if (DQAutomation.BATCH.get() != null)
		{
			return null;
		}
		final Batch batch = new Batch();
		DQAutomation.BATCH.set(batch);
		return batch;
	}

	static void close(final Batch pBatch)
	{
		if (pBatch != null)
		{
			DQAutomation.BATCH.remove();
		}
	}

	/** Runs {@code pBody}; the roll-ups asked meanwhile are done once, at the end, in the same procedure (none when the body fails). */
	static void batch(final ProcedureContext pContext, final Adaptation pDataset, final ModuleWrites.Body pBody) throws OperationException
	{
		final Batch batch = DQAutomation.open();
		try
		{
			pBody.run();
		}
		finally
		{
			DQAutomation.close(batch);
		}
		if (batch != null)
		{
			DQAutomation.rollup(pContext, pDataset, batch.columns, batch.assets);
		}
	}

	// ------------------------------------------------------------------ templates

	/** The fields of a template its occurrences follow: {template field, occurrence field}. */
	private static final Path[][] COPIED = { { DQRuleTemplate.DIMENSION, DQRuleOccurrence.DIMENSION }, { DQRuleTemplate.RULE_TYPE, DQRuleOccurrence.RULE_TYPE },
		{ DQRuleTemplate.EXPRESSION, DQRuleOccurrence.EXPRESSION }, { DQRuleTemplate.MIN_VALUE, DQRuleOccurrence.MIN_VALUE }, { DQRuleTemplate.MAX_VALUE, DQRuleOccurrence.MAX_VALUE },
		{ DQRuleTemplate.CRITICALITY, DQRuleOccurrence.CRITICALITY }, { DQRuleTemplate.TARGET, DQRuleOccurrence.TARGET }, { DQRuleTemplate.ACCEPTABLE, DQRuleOccurrence.ACCEPTABLE },
		{ DQRuleTemplate.FREQUENCY, DQRuleOccurrence.FREQUENCY }, { DQRuleTemplate.METHOD, DQRuleOccurrence.METHOD } };

	/** Bundle keys of the messages a rule carries while the catalog keeps it switched off. */
	static final String OFF_NO_LONGER = "dq.rule.off.noLongerQualifies", OFF_MODEL = "dq.rule.off.notInModel";

	/** Applies an approved, automated template to the columns of its terms and tags and re-aligns the occurrences it created. Returns occurrences created. */
	public static int applyTemplate(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pTemplate) throws OperationException
	{
		return DQAutomation.applyTemplate(pContext, pDataset, pTemplate, true);
	}

	/**
	 * 2026-11-30: {@code pStatusChanged} false (a save that kept the template's status) re-aligns the definition of the
	 * rules it created but leaves their Enabled switch alone, so a rule a steward switched off stays off.
	 * <p>
	 * 2026-12-01: one pass, one roll-up. The rules of the template are read once (they also say which columns already carry one), a
	 * rule is written only when something of it changes, the columns are found by a filter on their term or tag instead of a read of
	 * the whole Column table, and the scores are rolled up once at the end ({@link #batch}). A rule whose column no longer carries a
	 * term or a tag of the template is switched off (see the class comment).
	 */
	public static int applyTemplate(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pTemplate, final boolean pStatusChanged)
		throws OperationException
	{
		final int[] created = new int[1];
		ModuleWrites.privileged(pContext, new ModuleWrites.Body()
		{
			@Override
			public void run() throws OperationException
			{
				DQAutomation.batch(pContext, pDataset, new ModuleWrites.Body()
				{
					@Override
					public void run() throws OperationException
					{
						created[0] = DQAutomation.align(pContext, pDataset, pTemplate, pStatusChanged);
					}
				});
			}
		});
		return created[0];
	}

	private static int align(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pTemplate, final boolean pStatusChanged) throws OperationException
	{
		final String code = pTemplate.getOccurrencePrimaryKey().format();
		final boolean active = DQAutomation.active(pTemplate);
		final boolean automated = active && Boolean.TRUE.equals(pTemplate.get(DQRuleTemplate.AUTOMATION));
		final List<String> terms = DQAutomation.strings(pTemplate.get(DQRuleTemplate.GLOSSARY_TERMS));
		final List<String> tags = DQAutomation.tagsOf(pTemplate);
		// the columns that already carry a rule of this template, whatever put it there
		final Set<String> placed = new HashSet<String>();
		for (final Adaptation o : DQEngine.occurrences(pDataset, "./template='" + DQAutomation.q(code) + "'"))
		{
			final String columnKey = o.getString(DQRuleOccurrence.COLUMN);
			if (columnKey != null)
			{
				placed.add(columnKey);
			}
			if (!"TEMPLATE".equals(o.getString(DQRuleOccurrence.ORIGIN)))
			{
				continue;
			}
			final Adaptation column = columnKey == null ? null : CatalogRecords.byKey(pDataset, CatalogPaths.COLUMN, columnKey);
			final ValueContextForUpdate u = pContext.getContext(o.getAdaptationName());
			boolean changed = DQAutomation.copy(pTemplate, o, u);
			final boolean enabled = Boolean.TRUE.equals(o.get(DQRuleOccurrence.ENABLED));
			final String state = DQAutomation.switchFor(enabled, DQAutomation.offByCatalog(o, DQAutomation.OFF_NO_LONGER), active, automated, pStatusChanged,
				column == null ? null : Boolean.valueOf(DQAutomation.qualifies(column, terms, tags)));
			if (state != null)
			{
				DQAutomation.setSwitch(u, "ON".equals(state), DQAutomation.OFF_NO_LONGER.equals(state) ? state : null, o);
				changed = true;
			}
			if (column != null && o.getString(DQRuleOccurrence.SECONDARY_COLUMN) == null)
			{
				final String secondary = DQAutomation.secondaryColumn(pDataset, pTemplate, column);
				if (secondary != null)
				{
					u.setValue(secondary, DQRuleOccurrence.SECONDARY_COLUMN);
					changed = true;
				}
			}
			if (changed)
			{
				pContext.doModifyContent(o, u);
			}
		}
		if (!automated)
		{
			return 0;
		}
		final Map<String, Adaptation> columns = new LinkedHashMap<String, Adaptation>();
		for (final String term : terms)
		{
			DQAutomation.columns(pDataset, "./glossaryTerm='" + DQAutomation.q(term) + "'", columns);
		}
		DQAutomation.columns(pDataset, DQAutomation.anyOf("./tags", tags), columns);
		int created = 0;
		for (final Map.Entry<String, Adaptation> column : columns.entrySet())
		{
			if (!placed.contains(column.getKey()))
			{
				DQAutomation.create(pContext, pDataset, pTemplate, column.getValue());
				created++;
			}
		}
		return created;
	}

	/**
	 * Pure: what to do with the Enabled switch of a rule a template placed. Returns null (leave it), {@code "ON"}, {@code "OFF"} or
	 * {@link #OFF_NO_LONGER} (off, with that message).
	 *
	 * @param pEnabled the switch now
	 * @param pOffByCatalog the rule is off and carries the catalog's "no longer qualifies" message
	 * @param pActive the template is approved
	 * @param pAutomated the template is approved and automated
	 * @param pStatusChanged the save changed the template's status
	 * @param pQualifies whether the rule's column carries a term or a tag of the template; null when the column is not known
	 */
	static String switchFor(final boolean pEnabled, final boolean pOffByCatalog, final boolean pActive, final boolean pAutomated, final boolean pStatusChanged,
		final Boolean pQualifies)
	{
		if (pAutomated && Boolean.FALSE.equals(pQualifies))
		{
			// the column lost the term or the tag: off, whatever the template's status says
			return pEnabled ? DQAutomation.OFF_NO_LONGER : null;
		}
		if (pStatusChanged)
		{
			// a template approved, retired or sent back to draft takes its rules with it
			return pActive == pEnabled ? null : pActive ? "ON" : "OFF";
		}
		// the column carries the term again: only a rule the catalog had switched off for that reason comes back
		return pActive && !pEnabled && pOffByCatalog && Boolean.TRUE.equals(pQualifies) ? "ON" : null;
	}

	/** Writes the switch; {@code pOffKey} is the bundle key of why the catalog switches the rule off (null: no message of the catalog). */
	private static void setSwitch(final ValueContextForUpdate pTarget, final boolean pOn, final String pOffKey, final Adaptation pCurrent)
	{
		pTarget.setValue(Boolean.valueOf(pOn), DQRuleOccurrence.ENABLED);
		if (pOffKey != null)
		{
			pTarget.setValue(CatalogLocales.text(pOffKey), DQRuleOccurrence.MESSAGE);
		}
		else if (pOn && pCurrent != null && DQAutomation.offByCatalog(pCurrent, null))
		{
			pTarget.setValue(null, DQRuleOccurrence.MESSAGE);
		}
	}

	/**
	 * Whether the rule is off and its message is one the catalog writes when it switches a rule off ({@code pKey}, or any of the three
	 * when null), in any language of the bundles: the message is stored in the deployment's language, which may have changed since.
	 */
	static boolean offByCatalog(final Adaptation pOccurrence, final String pKey)
	{
		return !Boolean.TRUE.equals(pOccurrence.get(DQRuleOccurrence.ENABLED)) && DQAutomation.isOffMessage(pOccurrence.getString(DQRuleOccurrence.MESSAGE), pKey);
	}

	/** Pure: whether {@code pMessage} is the text of {@code pKey} (or of any "switched off" key when null) in one of the bundles' languages. */
	static boolean isOffMessage(final String pMessage, final String pKey)
	{
		if (pMessage == null || pMessage.trim().isEmpty())
		{
			return false;
		}
		for (final String key : pKey == null ? new String[] { DQAutomation.OFF_NO_LONGER, DQAutomation.OFF_MODEL } : new String[] { pKey })
		{
			for (final Locale locale : new Locale[] { Locale.ENGLISH, Locale.FRENCH })
			{
				if (pMessage.trim().equals(com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, locale, key).trim()))
				{
					return true;
				}
			}
		}
		return false;
	}

	/** Pure-ish: whether a column carries one of the terms or one of the tags. */
	static boolean qualifies(final Adaptation pColumn, final List<String> pTerms, final List<String> pTags)
	{
		return DQAutomation.qualifies(pColumn.getString(CatalogPaths.Column.GLOSSARY_TERM), DQAutomation.strings(pColumn.get(CatalogPaths.Column.TAGS)), pTerms, pTags);
	}

	/** Pure: a column with this term and these tags is in the scope of a template with those terms and tags. */
	static boolean qualifies(final String pColumnTerm, final List<String> pColumnTags, final List<String> pTerms, final List<String> pTags)
	{
		if (pColumnTerm != null && pTerms.contains(pColumnTerm))
		{
			return true;
		}
		for (final String tag : pColumnTags)
		{
			if (pTags.contains(tag))
			{
				return true;
			}
		}
		return false;
	}

	/**
	 * A column was created, or its glossary term or its tags changed: the automated templates of the term and of the tags apply to it,
	 * and the rule of a template whose term and tags it no longer carries is switched off (see the class comment). Returns the rules
	 * created. 2026-12-01: called on a change of tags too (the rules "by classification" only arrived with a new column or a change of
	 * term, although a tag normally arrives later, when its suggestion is accepted).
	 *
	 * @param pNew the column was just created: it has no rule yet, nothing to switch off
	 */
	public static int columnClassified(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pColumn, final boolean pNew) throws OperationException
	{
		// the record as it is now: the trigger that calls this may hold it as it was before another write of the same transaction
		final String key = pColumn.getOccurrencePrimaryKey().format();
		final Adaptation fresh = pNew ? pColumn : CatalogRecords.byKey(pDataset, CatalogPaths.COLUMN, key);
		final Adaptation column = fresh == null ? pColumn : fresh;
		final String term = column.getString(CatalogPaths.Column.GLOSSARY_TERM);
		final List<String> columnTags = DQAutomation.strings(column.get(CatalogPaths.Column.TAGS));
		// the rules templates placed on this column, by template; and every template that has a rule here, whatever put it there
		final Map<String, Adaptation> mine = new LinkedHashMap<String, Adaptation>();
		final Set<String> placed = new HashSet<String>();
		if (!pNew)
		{
			for (final Adaptation o : DQEngine.occurrences(pDataset, "./column='" + DQAutomation.q(key) + "' and osd:is-not-null(./template)"))
			{
				placed.add(o.getString(DQRuleOccurrence.TEMPLATE));
				if ("TEMPLATE".equals(o.getString(DQRuleOccurrence.ORIGIN)))
				{
					mine.put(o.getString(DQRuleOccurrence.TEMPLATE), o);
				}
			}
		}
		if (term == null && columnTags.isEmpty() && mine.isEmpty())
		{
			return 0;
		}
		final int[] created = new int[1];
		ModuleWrites.privileged(pContext, new ModuleWrites.Body()
		{
			@Override
			public void run() throws OperationException
			{
				DQAutomation.batch(pContext, pDataset, new ModuleWrites.Body()
				{
					@Override
					public void run() throws OperationException
					{
						// the approved, automated templates: the others place and remove nothing
						final Request q = pDataset.getTable(CatalogPaths.DQ_RULE_TEMPLATE).createRequest();
						q.setXPathFilter("./status='APPROVED' and ./automation=true");
						final RequestResult rows = q.execute();
						try
						{
							for (Adaptation t; (t = rows.nextAdaptation()) != null;)
							{
								final String code = t.getOccurrencePrimaryKey().format();
								final boolean qualifies = DQAutomation.qualifies(term, columnTags, DQAutomation.strings(t.get(DQRuleTemplate.GLOSSARY_TERMS)), DQAutomation.tagsOf(t));
								final Adaptation rule = mine.get(code);
								if (qualifies && !placed.contains(code))
								{
									DQAutomation.create(pContext, pDataset, t, column);
									created[0]++;
								}
								else if (rule != null)
								{
									final boolean enabled = Boolean.TRUE.equals(rule.get(DQRuleOccurrence.ENABLED));
									final String state = DQAutomation.switchFor(enabled, DQAutomation.offByCatalog(rule, DQAutomation.OFF_NO_LONGER), true, true, false, Boolean.valueOf(qualifies));
									if (state != null)
									{
										final ValueContextForUpdate u = pContext.getContext(rule.getAdaptationName());
										DQAutomation.setSwitch(u, "ON".equals(state), DQAutomation.OFF_NO_LONGER.equals(state) ? state : null, rule);
										pContext.doModifyContent(rule, u);
									}
								}
							}
						}
						finally
						{
							rows.close();
						}
					}
				});
			}
		});
		return created[0];
	}

	private static boolean active(final Adaptation pTemplate)
	{
		return "APPROVED".equals(pTemplate.getString(DQRuleTemplate.STATUS));
	}

	/** Creates the occurrence of {@code pTemplate} on {@code pColumn}; the caller checked there is none. */
	private static void create(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pTemplate, final Adaptation pColumn) throws OperationException
	{
		final AdaptationTable table = pDataset.getTable(CatalogPaths.DQ_RULE_OCCURRENCE);
		final ValueContextForUpdate row = pContext.getContextForNewOccurrence(table);
		// the template's own name (a steward typed it) and the column's: no text of the module in it
		row.setValue(DQAutomation.cut(pTemplate.getString(DQRuleTemplate.NAME) + " (" + pColumn.getString(CatalogPaths.Column.NAME) + ")", 255), DQRuleOccurrence.NAME);
		row.setValue(pColumn.getOccurrencePrimaryKey().format(), DQRuleOccurrence.COLUMN);
		row.setValue(pColumn.getString(CatalogPaths.Column.ASSET), DQRuleOccurrence.ASSET);
		row.setValue(pTemplate.getOccurrencePrimaryKey().format(), DQRuleOccurrence.TEMPLATE);
		row.setValue("TEMPLATE", DQRuleOccurrence.ORIGIN);
		row.setValue(Boolean.TRUE, DQRuleOccurrence.ENABLED);
		row.setValue("NOT_RUN", DQRuleOccurrence.STATUS);
		DQAutomation.copy(pTemplate, null, row);
		row.setValue(DQAutomation.secondaryColumn(pDataset, pTemplate, pColumn), DQRuleOccurrence.SECONDARY_COLUMN);
		pContext.doCreateOccurrence(row, table);
	}

	/** Round 2: for a two-column template, the column of the same asset carrying its second glossary term. */
	static String secondaryColumn(final Adaptation pDataset, final Adaptation pTemplate, final Adaptation pColumn)
	{
		if (pTemplate.getSchemaNode().getNode(DQRuleTemplate.SECONDARY_TERM) == null)
		{
			return null;
		}
		final String term = pTemplate.getString(DQRuleTemplate.SECONDARY_TERM);
		final String asset = pColumn.getString(CatalogPaths.Column.ASSET);
		if (term == null || asset == null)
		{
			return null;
		}
		final Request q = pDataset.getTable(CatalogPaths.COLUMN).createRequest();
		q.setXPathFilter("./glossaryTerm='" + DQAutomation.q(term) + "' and ./asset='" + DQAutomation.q(asset) + "'");
		final RequestResult rows = q.execute();
		try
		{
			for (Adaptation r; (r = rows.nextAdaptation()) != null;)
			{
				if (!r.getOccurrencePrimaryKey().equals(pColumn.getOccurrencePrimaryKey()))
				{
					return r.getOccurrencePrimaryKey().format();
				}
			}
		}
		finally
		{
			rows.close();
		}
		return null;
	}

	static List<String> tagsOf(final Adaptation pTemplate)
	{
		return pTemplate.getSchemaNode().getNode(DQRuleTemplate.TAGS) == null ? new ArrayList<String>() : DQAutomation.strings(pTemplate.get(DQRuleTemplate.TAGS));
	}

	static List<String> strings(final Object pList)
	{
		final List<String> out = new ArrayList<String>();
		if (pList instanceof List)
		{
			for (final Object o : (List<?>) pList)
			{
				if (o != null)
				{
					out.add(String.valueOf(o));
				}
			}
		}
		return out;
	}

	/**
	 * Pure: {@code ./tags='A' or ./tags='B'}, null for no value. On a multi-valued field, {@code ./tags='A'} reads "one of the tags is A"
	 * (the form the MCP search and the trust score already use), so the columns of a tag are found by the request, not by reading the
	 * whole Column table.
	 */
	static String anyOf(final String pField, final List<String> pValues)
	{
		final StringBuilder b = new StringBuilder();
		for (final String value : pValues)
		{
			b.append(b.length() == 0 ? "" : " or ").append(pField).append("='").append(DQAutomation.q(value)).append('\'');
		}
		return b.length() == 0 ? null : b.toString();
	}

	/** Adds the columns matching the filter to {@code pInto}, by key (nothing for a null filter). */
	private static void columns(final Adaptation pDataset, final String pFilter, final Map<String, Adaptation> pInto)
	{
		if (pFilter == null)
		{
			return;
		}
		final Request q = pDataset.getTable(CatalogPaths.COLUMN).createRequest();
		q.setXPathFilter(pFilter);
		final RequestResult rows = q.execute();
		try
		{
			for (Adaptation r; (r = rows.nextAdaptation()) != null;)
			{
				pInto.put(r.getOccurrencePrimaryKey().format(), r);
			}
		}
		finally
		{
			rows.close();
		}
	}

	/**
	 * Copies the rule definition of a template into an occurrence; with {@code pCurrent} (the occurrence as it is) only what differs is
	 * written. Returns whether anything was written.
	 */
	private static boolean copy(final Adaptation pTemplate, final Adaptation pCurrent, final ValueContextForUpdate pTarget)
	{
		boolean changed = false;
		for (final Path[] pair : DQAutomation.COPIED)
		{
			final Object value = pTemplate.get(pair[0]);
			if (pCurrent == null || !Objects.equals(pCurrent.get(pair[1]), value))
			{
				pTarget.setValue(value, pair[1]);
				changed = true;
			}
		}
		return changed;
	}

	/** Places an expression and a threshold in the occurrence fields its rule type reads. */
	static void parameters(final String pType, final String pExpression, final String pThreshold, final ValueContextForUpdate pRow)
	{
		if ("RANGE_CHECK".equals(pType))
		{
			final String[] mm = DQAutomation.range(pExpression != null ? pExpression : pThreshold);
			pRow.setValue(mm[0], DQRuleOccurrence.MIN_VALUE);
			pRow.setValue(mm[1], DQRuleOccurrence.MAX_VALUE);
		}
		else if ("STRING_MAX_LENGTH".equals(pType))
		{
			pRow.setValue(DQAutomation.firstNumber(pThreshold != null ? pThreshold : pExpression), DQRuleOccurrence.MAX_VALUE);
		}
		else
		{
			pRow.setValue(pExpression, DQRuleOccurrence.EXPRESSION);
		}
	}

	private static final String NUMBER = "-?[0-9]+(?:\\.[0-9]+)?";
	/** "1,000" or "12,345,678.5": groups of three after a first group that does not start with 0. */
	private static final Pattern THOUSANDS = Pattern.compile("(?<![0-9,])(?<![0-9]\\.)([1-9][0-9]{0,2}(?:,[0-9]{3})+)(?![0-9,])");
	/** A text that is two numbers and a comma or a semicolon, nothing else: "0,130", "[0; 130]", "(1, 2)". */
	private static final Pattern PAIR = Pattern.compile("^[\\[(]?\\s*(" + DQAutomation.NUMBER + ")\\s*[,;]\\s*(" + DQAutomation.NUMBER + ")\\s*[\\])]?$");
	private static final Pattern BOUND = Pattern.compile("(?<![A-Za-z0-9_])(?<![0-9]\\.)" + DQAutomation.NUMBER + "(?![A-Za-z_])"); // a digit inside a name (amount2) is not a bound
	/** "not less than", "no fewer than", "pas moins de": the negation of an upper-bound word is a lower bound. */
	private static final Pattern NOT_UPPER = Pattern.compile("(?s).*(\\bnot?\\s+(less|fewer|below|under|lower)\\b|\\bpas\\s+moins\\b|\\bpas\\s+inf[eé]rieur).*");
	private static final Pattern NOT_LOWER = Pattern.compile("(?s).*(\\bnot?\\s+(more|greater|above|over|higher)\\b|\\bpas\\s+plus\\b|\\bpas\\s+sup[eé]rieur).*");
	private static final Pattern UPPER = Pattern.compile("(?s).*(<|≤|\\bmax|\\bat most\\b|\\bup to\\b|\\bbelow\\b|\\bunder\\b|\\bless than\\b|\\bau plus\\b|\\binf[eé]rieur).*");

	/**
	 * Pure: {min, max} read from "10 to 20", "10-20", "between -5 and 5", "1,000..2,000", ">= 0", "at most 100" or "max 100"; {null, null}
	 * when the text holds no number. 2026-11-30: a hyphen between two numbers separates them (it is not the sign of the
	 * second), thousands separators are dropped, and a single bound goes to the side its words or operator say.
	 * <p>
	 * 2026-12-01, commas: a comma is a thousands separator only in a number written that way ("1,000", "12,345,678": a first group that
	 * does not start with 0, then groups of three); a text that is just two numbers and a comma is two bounds ("0,130" is 0 to 130, where
	 * it had become the single number 0130); any other comma between two digits is a decimal comma ("0,5 to 1,5" is 0.5 to 1.5). What
	 * stays ambiguous by nature: "10,200" alone reads as ten thousand two hundred. And "not less than 5" is a minimum ("not more than 5"
	 * a maximum): the negation is read before the word it negates.
	 */
	static String[] range(final String pText)
	{
		if (pText == null)
		{
			return new String[] { null, null };
		}
		final String raw = pText.trim();
		final Matcher pair = DQAutomation.PAIR.matcher(raw);
		if (pair.matches() && !DQAutomation.THOUSANDS.matcher(raw).find())
		{
			return new String[] { pair.group(1), pair.group(2) };
		}
		// thousands separators out, then decimal commas as points
		final StringBuffer grouped = new StringBuffer();
		final Matcher thousands = DQAutomation.THOUSANDS.matcher(raw);
		while (thousands.find())
		{
			thousands.appendReplacement(grouped, thousands.group(1).replace(",", ""));
		}
		thousands.appendTail(grouped);
		final String t = grouped.toString().replaceAll("(?<=[0-9]),(?=[0-9])", ".");
		final Matcher m = DQAutomation.BOUND.matcher(t);
		final List<String> numbers = new ArrayList<String>();
		while (m.find() && numbers.size() < 2)
		{
			String n = m.group();
			// "10-20" and "10 - 20": the hyphen after a number separates the bounds
			int i = m.start() - 1;
			while (i >= 0 && t.charAt(i) == ' ')
			{
				i--;
			}
			if (n.startsWith("-") && i >= 0 && Character.isDigit(t.charAt(i)))
			{
				n = n.substring(1);
			}
			numbers.add(n);
		}
		if (numbers.size() == 1)
		{
			final String lower = t.toLowerCase(Locale.ENGLISH);
			final boolean upper = DQAutomation.NOT_UPPER.matcher(lower).matches() ? false : DQAutomation.NOT_LOWER.matcher(lower).matches() || DQAutomation.UPPER.matcher(lower).matches();
			return upper ? new String[] { null, numbers.get(0) } : new String[] { numbers.get(0), null };
		}
		return new String[] { numbers.size() > 0 ? numbers.get(0) : null, numbers.size() > 1 ? numbers.get(1) : null };
	}

	private static String firstNumber(final String pText)
	{
		final String[] r = DQAutomation.range(pText);
		return r[0] != null ? r[0] : r[1];
	}

	// ------------------------------------------------------------------ EBX data model constraints

	/** One constraint read from an EBX schema node. */
	public static final class Enforced
	{
		public final String type;
		public final String expression;
		public final String min;
		public final String max;
		/** Bundle key of the rule's name, and its argument (null for none). */
		final String labelKey;
		final Object labelArgument;

		Enforced(final String pType, final String pExpression, final String pMin, final String pMax, final String pLabelKey, final Object pLabelArgument)
		{
			this.type = pType;
			this.expression = pExpression;
			this.min = pMin;
			this.max = pMax;
			this.labelKey = pLabelKey;
			this.labelArgument = pLabelArgument;
		}

		/** The name of the rule, without its column: stored, so written in the deployment's language. */
		public String label()
		{
			return this.labelArgument == null ? CatalogLocales.text(this.labelKey) : CatalogLocales.text(this.labelKey, this.labelArgument);
		}
	}

	/**
	 * Pure: a bound of the model as the text a range rule compares with, or null when the rule cannot use it. A range rule compares
	 * numbers: the bound of a date field is a {@code java.util.Date}, whose {@code toString()} ("Thu Nov 12 00:00:00 CET 2026") made a
	 * rule that could only be in error (2026-12-01).
	 */
	static String bound(final Object pBound)
	{
		if (!(pBound instanceof Number))
		{
			return null;
		}
		try
		{
			return new BigDecimal(pBound.toString()).toPlainString();
		}
		catch (final NumberFormatException notFinite)
		{
			return null;
		}
	}

	/**
	 * The constraints an EBX field node enforces, as quality rules. 2026-12-01: nothing for the key itself. A primary key is unique and
	 * filled by construction in EBX, so "Primary key is unique" and "Mandatory" on a key field could never fail, and as HIGH rules they
	 * pulled the asset's score up. The other constraints of a key field (length, pattern, bounds, list) are still imported.
	 *
	 * @param pKeyField the field is (part of) the primary key of its table
	 */
	static List<Enforced> enforced(final SchemaNode pNode, final boolean pKeyField)
	{
		final List<Enforced> out = new ArrayList<Enforced>();
		if (pNode == null || !pNode.isTerminalValue() || pNode.isTerminalValueComputed())
		{
			return out;
		}
		if (!pKeyField && (pNode.getMinOccurs() >= 1 || pNode.getFacetOnMandatoryField() != null))
		{
			out.add(new Enforced("NOT_NULL", null, null, null, "dq.model.mandatory", null));
		}
		final SchemaFacetMaxLength maxLen = pNode.getFacetMaxLength();
		if (maxLen != null)
		{
			out.add(new Enforced("STRING_MAX_LENGTH", null, null, String.valueOf(maxLen.getValue()), "dq.model.maxLength", String.valueOf(maxLen.getValue())));
		}
		final SchemaFacetMinLength minLen = pNode.getFacetMinLength();
		if (minLen != null && minLen.getValue() > 0)
		{
			out.add(new Enforced("STRING_MIN_LENGTH", null, String.valueOf(minLen.getValue()), null, "dq.model.minLength", String.valueOf(minLen.getValue())));
		}
		final SchemaFacetPattern pattern = pNode.getFacetPattern();
		if (pattern != null && pattern.getPatternString() != null)
		{
			out.add(new Enforced("FORMAT_REGEX", pattern.getPatternString(), null, null, "dq.model.pattern", null));
		}
		final SchemaFacetBoundaryMinInclusive lo = pNode.getFacetMinBoundaryInclusive();
		final SchemaFacetBoundaryMaxInclusive hi = pNode.getFacetMaxBoundaryInclusive();
		final String min = lo == null ? null : DQAutomation.bound(lo.getBound());
		final String max = hi == null ? null : DQAutomation.bound(hi.getBound());
		if (min != null || max != null)
		{
			out.add(new Enforced("RANGE_CHECK", null, min, max, "dq.model.bounds", null));
		}
		if (pNode.getFacetEnumeration() != null && pNode.getFacetOnTableReference() == null)
		{
			try
			{
				final List<Object> values = pNode.getEnumerationList(null);
				if (values != null && !values.isEmpty() && values.size() <= 200)
				{
					final StringBuilder b = new StringBuilder();
					for (final Object v : values)
					{
						b.append(b.length() == 0 ? "" : "|").append(v);
					}
					out.add(new Enforced("ENUM_WHITELIST", b.toString(), null, null, "dq.model.enumeration", String.valueOf(values.size())));
				}
			}
			catch (final RuntimeException dynamic)
			{
				// a programmatic enumeration needs a record context: nothing to import
			}
		}
		return out;
	}

	/**
	 * Imports the constraints of the EBX table behind {@code pAsset} (this instance only) as enforced rules on its columns.
	 * Idempotent: a constraint already imported for a column is updated, never duplicated. Returns the rules created.
	 * 2026-12-01: the rules already imported for the asset are read once (it was one request per column and constraint), and a rule
	 * imported earlier whose constraint is not one the model gives any more (the key rules of an earlier import included) is switched
	 * off, not deleted.
	 */
	public static int importModelConstraints(final ProcedureContext pContext, final Adaptation pDataset, final Adaptation pAsset) throws OperationException
	{
		final int[] created = new int[1];
		final String assetKey = pAsset.getOccurrencePrimaryKey().format();
		final Map<String, Adaptation> columns = new LinkedHashMap<String, Adaptation>();
		DQAutomation.columns(pDataset, "./asset='" + DQAutomation.q(assetKey) + "'", columns);
		ModuleWrites.privileged(pContext, new ModuleWrites.Body()
		{
			@Override
			public void run() throws OperationException
			{
				DQAutomation.batch(pContext, pDataset, new ModuleWrites.Body()
				{
					@Override
					public void run() throws OperationException
					{
						created[0] = DQAutomation.importInto(pContext, pDataset, assetKey, columns);
					}
				});
			}
		});
		return created[0];
	}

	private static int importInto(final ProcedureContext pContext, final Adaptation pDataset, final String pAssetKey, final Map<String, Adaptation> pColumns) throws OperationException
	{
		// the rules already imported from the model for this asset: column key, then rule type
		final Map<String, Map<String, Adaptation>> imported = new HashMap<String, Map<String, Adaptation>>();
		for (final Adaptation o : DQEngine.occurrences(pDataset, "./asset='" + DQAutomation.q(pAssetKey) + "' and ./origin='EBX_MODEL'"))
		{
			final String column = o.getString(DQRuleOccurrence.COLUMN);
			Map<String, Adaptation> byType = imported.get(column);
			if (byType == null)
			{
				byType = new LinkedHashMap<String, Adaptation>();
				imported.put(column, byType);
			}
			if (!byType.containsKey(o.getString(DQRuleOccurrence.RULE_TYPE)))
			{
				byType.put(o.getString(DQRuleOccurrence.RULE_TYPE), o);
			}
		}
		final AdaptationTable table = pDataset.getTable(CatalogPaths.DQ_RULE_OCCURRENCE);
		int created = 0;
		for (final Map.Entry<String, Adaptation> entry : pColumns.entrySet())
		{
			final Adaptation column = entry.getValue();
			final DQEngine.LocalField local = DQEngine.local(pDataset, column);
			if (local == null)
			{
				continue;
			}
			final SchemaNode node = local.table.getTableOccurrenceRootNode().getNode(local.field);
			final Map<String, Adaptation> existing = imported.containsKey(entry.getKey()) ? imported.get(entry.getKey()) : new HashMap<String, Adaptation>();
			final Set<String> given = new HashSet<String>();
			for (final Enforced e : DQAutomation.enforced(node, DQAutomation.isKeyField(local, node)))
			{
				given.add(e.type);
				final Adaptation rule = existing.get(e.type);
				final String name = DQAutomation.cut(CatalogLocales.text("dq.rule.name.onColumn", e.label(), column.getString(CatalogPaths.Column.NAME)), 255);
				if (rule == null)
				{
					final ValueContextForUpdate row = pContext.getContextForNewOccurrence(table);
					row.setValue(name, DQRuleOccurrence.NAME);
					row.setValue(e.type, DQRuleOccurrence.RULE_TYPE);
					row.setValue(e.expression, DQRuleOccurrence.EXPRESSION);
					row.setValue(e.min, DQRuleOccurrence.MIN_VALUE);
					row.setValue(e.max, DQRuleOccurrence.MAX_VALUE);
					row.setValue(entry.getKey(), DQRuleOccurrence.COLUMN);
					row.setValue(pAssetKey, DQRuleOccurrence.ASSET);
					row.setValue(DQEvaluation.defaultDimension(e.type), DQRuleOccurrence.DIMENSION);
					row.setValue("EBX_MODEL", DQRuleOccurrence.ORIGIN);
					row.setValue("EBX_EXACT", DQRuleOccurrence.METHOD);
					row.setValue("DAILY", DQRuleOccurrence.FREQUENCY);
					// a mandatory field matters; lengths, patterns, bounds and lists are already enforced at input, so they weigh little
					row.setValue("NOT_NULL".equals(e.type) ? "HIGH" : "LOW", DQRuleOccurrence.CRITICALITY);
					row.setValue(Integer.valueOf(100), DQRuleOccurrence.TARGET);
					row.setValue(Integer.valueOf(95), DQRuleOccurrence.ACCEPTABLE);
					row.setValue(Boolean.TRUE, DQRuleOccurrence.ENABLED);
					row.setValue("NOT_RUN", DQRuleOccurrence.STATUS);
					pContext.doCreateOccurrence(row, table);
					created++;
					continue;
				}
				final ValueContextForUpdate row = pContext.getContext(rule.getAdaptationName());
				boolean changed = false;
				final Object[][] values = { { DQRuleOccurrence.NAME, name }, { DQRuleOccurrence.EXPRESSION, e.expression }, { DQRuleOccurrence.MIN_VALUE, e.min },
					{ DQRuleOccurrence.MAX_VALUE, e.max } };
				for (final Object[] value : values)
				{
					if (!Objects.equals(rule.get((Path) value[0]), value[1]))
					{
						row.setValue(value[1], (Path) value[0]);
						changed = true;
					}
				}
				if (DQAutomation.offByCatalog(rule, DQAutomation.OFF_MODEL))
				{
					// the model has the constraint again
					DQAutomation.setSwitch(row, true, null, rule);
					changed = true;
				}
				if (changed)
				{
					pContext.doModifyContent(rule, row);
				}
			}
			for (final Map.Entry<String, Adaptation> old : existing.entrySet())
			{
				if (!given.contains(old.getKey()) && Boolean.TRUE.equals(old.getValue().get(DQRuleOccurrence.ENABLED)))
				{
					final ValueContextForUpdate row = pContext.getContext(old.getValue().getAdaptationName());
					DQAutomation.setSwitch(row, false, DQAutomation.OFF_MODEL, old.getValue());
					pContext.doModifyContent(old.getValue(), row);
				}
			}
		}
		return created;
	}

	/** Whether the field is the primary key of its table, or one of its fields. */
	private static boolean isKeyField(final DQEngine.LocalField pLocal, final SchemaNode pNode)
	{
		final Path[] pk = pLocal.table.getPrimaryKeySpec();
		if (pk == null || pNode == null)
		{
			return false;
		}
		for (final Path key : pk)
		{
			if (DQAutomation.bare(key).equals(DQAutomation.bare(pLocal.field)))
			{
				return true;
			}
		}
		return false;
	}

	/** "/a/b", "./a/b" and "a/b" are the same field of the record. */
	static String bare(final Path pPath)
	{
		String f = pPath.format();
		while (f.startsWith(".") || f.startsWith("/"))
		{
			f = f.substring(1);
		}
		return f;
	}

	// ------------------------------------------------------------------ helpers

	/**
	 * The name the catalog gives a rule nobody named: the label of its type, and its column. Stored with the rule, so written in the
	 * deployment's language, from the bundles ({@code dq.ruleType.<TYPE>}); it was the type's code ("NOT_NULL (email)"), or the word
	 * "Rule".
	 */
	public static String ruleName(final String pType, final String pColumnName)
	{
		return DQAutomation.ruleName(CatalogLocales.deployment(), pType, pColumnName);
	}

	/** {@link #ruleName(String, String)} in a given language (pure, tested). */
	static String ruleName(final Locale pLocale, final String pType, final String pColumnName)
	{
		String label = pType == null ? DQAutomation.t(pLocale, "dq.rule.name.generic") : DQAutomation.t(pLocale, "dq.ruleType." + pType);
		if (pType != null && label.equals("dq.ruleType." + pType))
		{
			label = pType; // a type the bundles do not name yet: its code, rather than a key
		}
		return DQAutomation.cut(pColumnName == null ? label : DQAutomation.t(pLocale, "dq.rule.name.onColumn", label, pColumnName), 255);
	}

	private static String t(final Locale pLocale, final String pKey, final Object... pArgs)
	{
		return com.on.ebx.catalog.ebx.ui.Messages.get(com.on.ebx.catalog.ebx.ui.Messages.class, pLocale, pKey, pArgs);
	}

	static String q(final String pValue)
	{
		return pValue == null ? "" : pValue.replace("'", "''");
	}

	private static String cut(final String pText, final int pMax)
	{
		return pText == null || pText.length() <= pMax ? pText : pText.substring(0, pMax);
	}
}
