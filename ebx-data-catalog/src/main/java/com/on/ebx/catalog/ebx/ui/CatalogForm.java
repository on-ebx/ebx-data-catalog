package com.on.ebx.catalog.ebx.ui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.CatalogPaths.AccessRequest;
import com.on.ebx.catalog.core.CatalogPaths.Alert;
import com.on.ebx.catalog.core.CatalogPaths.Asset;
import com.on.ebx.catalog.core.CatalogPaths.Column;
import com.on.ebx.catalog.core.CatalogPaths.ColumnSample;
import com.on.ebx.catalog.ebx.RawValues;
import com.on.ebx.catalog.core.CatalogPaths.DataProduct;
import com.on.ebx.catalog.core.CatalogPaths.Domain;
import com.on.ebx.catalog.core.CatalogPaths.GlossaryTerm;
import com.on.ebx.catalog.core.CatalogPaths.Job;
import com.on.ebx.catalog.core.CatalogPaths.LineageEdge;
import com.on.ebx.catalog.core.CatalogPaths.OutputPort;
import com.on.ebx.catalog.core.CatalogPaths.ProductField;
import com.on.ebx.catalog.core.CatalogPaths.ProfileSnapshot;
import com.on.ebx.catalog.core.CatalogPaths.Run;
import com.on.ebx.catalog.core.CatalogPaths.DQRuleRun;
import com.on.ebx.catalog.core.CatalogPaths.Source;
import com.on.ebx.catalog.core.CatalogPaths.Tag;
import com.on.ebx.catalog.core.CatalogPaths.TagSuggestion;
import com.on.ebx.catalog.core.CatalogPaths.TermSuggestion;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.Request;
import com.onwbp.base.text.UserMessage;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.SchemaNode;
import com.orchestranetworks.service.AccessPermission;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.SessionPermissions;
import com.orchestranetworks.ui.form.UIForm;
import com.orchestranetworks.ui.form.UIFormBody;
import com.orchestranetworks.ui.form.UIFormContext;
import com.orchestranetworks.ui.form.UIFormPane;
import com.orchestranetworks.ui.form.UIFormPaneWithTabs;
import com.orchestranetworks.ui.form.UIFormPaneWriter;
import com.orchestranetworks.ui.form.widget.UITextBox;
import com.orchestranetworks.ui.form.widget.UIWidget;

/**
 * The record form of every table of the catalog (declared by {@code recordForm} on each table of
 * DataCatalog.xsd): a hero band (title, key, status chips, trust score), a strip of computed
 * counters, the native form rows grouped in themed panels (validation, permissions and the
 * standard Save / Revert life cycle are kept), then read-only tabs listing the related records
 * (columns, lineage, assets, flows, runs, requests, alerts...). The layout is chosen from the
 * table path; fields that no panel names are still shown, in a last "Other" panel, so a model
 * change never hides anything. A record nothing acts on (an alert, raised by the catalog and
 * dispatched by its workflow) shows its values as text instead of editors, so that a long title or
 * a message of several lines wraps instead of sitting truncated in an input. Remove the
 * {@code recordForm} declaration of a table to return to the generated form.
 */
public final class CatalogForm extends UIForm
{
	static final Path ID = Path.parse("./id");

	@Override
	public void defineBody(final UIFormBody pBody, final UIFormContext pContext)
	{
		final Locale locale = pContext.getLocale();
		final Layout layout = CatalogForm.layoutFor(pContext.getCurrentTable().getTablePath());
		final UIFormPaneWithTabs tabs = new UIFormPaneWithTabs();
		// rule of 2026-10-14: every pane is written under the reader's field layer (FieldScopedPane)
		tabs.addHomeTab(FieldScopedPane.of(new OverviewPane(layout)));
		for (final Tab tab : layout.tabs)
		{
			tabs.addTab(UserMessage.createInfo(Messages.get(CatalogForm.class, locale, "form.tab." + tab.key)), FieldScopedPane.of(tab.pane));
		}
		pBody.setContent(tabs);
	}

	// ------------------------------------------------------------------ layout model

	static final class Section
	{
		final String key;
		final Path[] paths;
		final boolean wide;
		boolean readOnly;
		/** Values read as text (labels, links, formatted dates) rather than through a disabled editor. */
		boolean asText;
		/** Not drawn while the record is being created (values the module writes itself, nobody types them). */
		boolean existingOnly;
		/** 2026-12-03: text fields drawn as one line instead of the text area EBX gives a long string. */
		final Set<String> oneLine = new HashSet<String>();

		Section(final String pKey, final boolean pWide, final Path... pPaths)
		{
			this.key = pKey;
			this.wide = pWide;
			this.paths = pPaths;
		}
	}

	static final class Tab
	{
		final String key;
		final UIFormPane pane;

		Tab(final String pKey, final UIFormPane pPane)
		{
			this.key = pKey;
			this.pane = pPane;
		}
	}

	static final class Stat
	{
		final String value;
		final String labelKey;
		final String cls;

		Stat(final String pValue, final String pLabelKey, final String pCls)
		{
			this.value = pValue;
			this.labelKey = pLabelKey;
			this.cls = pCls;
		}
	}

	static final class Layout
	{
		final String name;
		Path[] titles = new Path[0];
		Path[] subtitles = new Path[0];
		Path[] chips = new Path[0];
		Path score;
		/** A band written between the counters and the panels, when the record carries something to show. */
		UIFormPane evidence;
		final List<Section> sections = new ArrayList<Section>();
		final List<Tab> tabs = new ArrayList<Tab>();

		Layout(final String pName)
		{
			this.name = pName;
		}

		Layout title(final Path... pPaths)
		{
			this.titles = pPaths;
			return this;
		}

		Layout subtitle(final Path... pPaths)
		{
			this.subtitles = pPaths;
			return this;
		}

		Layout chips(final Path... pPaths)
		{
			this.chips = pPaths;
			return this;
		}

		Layout score(final Path pPath)
		{
			this.score = pPath;
			return this;
		}

		Layout evidence(final UIFormPane pPane)
		{
			this.evidence = pPane;
			return this;
		}

		Layout section(final String pKey, final Path... pPaths)
		{
			this.sections.add(new Section(pKey, false, pPaths));
			return this;
		}

		Layout wide(final String pKey, final Path... pPaths)
		{
			this.sections.add(new Section(pKey, true, pPaths));
			return this;
		}

		/** A panel whose fields are shown but never edited from the form (values maintained by the scans). */
		Layout readOnly(final String pKey, final Path... pPaths)
		{
			final Section section = new Section(pKey, false, pPaths);
			section.readOnly = true;
			this.sections.add(section);
			return this;
		}

		/**
		 * A panel read as text and never edited: enumeration labels, links to the linked records,
		 * formatted dates, each value beside its label.
		 */
		Layout facts(final String pKey, final Path... pPaths)
		{
			return this.text(pKey, false, pPaths);
		}

		/**
		 * {@link #facts} over the whole width, each value on its own lines under its label and line
		 * breaks kept: the long texts of a record (a title, a message).
		 */
		Layout prose(final String pKey, final Path... pPaths)
		{
			return this.text(pKey, true, pPaths);
		}

		/** The last section added is not drawn while the record is being created. */
		Layout existingOnly()
		{
			this.sections.get(this.sections.size() - 1).existingOnly = true;
			return this;
		}

		/** These text fields of the last section added are drawn on one line. */
		Layout oneLine(final Path... pPaths)
		{
			for (final Path p : pPaths)
			{
				this.sections.get(this.sections.size() - 1).oneLine.add(p.format());
			}
			return this;
		}

		Layout text(final String pKey, final boolean pWide, final Path... pPaths)
		{
			final Section section = new Section(pKey, pWide, pPaths);
			section.readOnly = true;
			section.asText = true;
			this.sections.add(section);
			return this;
		}

		Layout tab(final String pKey, final UIFormPane pPane)
		{
			this.tabs.add(new Tab(pKey, pPane));
			return this;
		}

		/**
		 * True when no panel of this layout is editable: the "Other" panel that catches a field added to
		 * the model later then stays read-only too, rather than being the one editable panel of the form.
		 */
		boolean readOnlyRecord()
		{
			if (this.sections.isEmpty()) return false;
			for (final Section section : this.sections)
			{
				if (!section.readOnly) return false;
			}
			return true;
		}
	}

	// ------------------------------------------------------------------ the layouts, one per table

	static final Path[] ASSET_COLUMNS = { Asset.QUALIFIED_NAME, Asset.KIND, Asset.BUSINESS_NAME, Asset.DOMAIN, Asset.OWNER, Asset.TRUST_SCORE, Asset.SENSITIVITY, Asset.STATUS, Asset.LAST_SEEN };
	static final Path[] COLUMN_COLUMNS = { Column.NAME, Column.ASSET, Column.DATA_TYPE, Column.GLOSSARY_TERM, Column.SENSITIVITY, Column.TAGS, Column.LAST_NULL_RATE, Column.DRIFT_FLAG };
	static final Path[] PRODUCT_COLUMNS = { DataProduct.NAME, DataProduct.CODE, DataProduct.DOMAIN, DataProduct.OWNER, DataProduct.TRUST_SCORE, DataProduct.STATUS };
	static final Path[] TERM_COLUMNS = { GlossaryTerm.LABEL, GlossaryTerm.CODE, GlossaryTerm.STATUS, Path.parse("./owner") };
	static final Path[] SUGGESTION_COLUMNS = { TagSuggestion.TAG, TagSuggestion.COLUMN, TagSuggestion.ORIGIN, TagSuggestion.CONFIDENCE, TagSuggestion.STATUS, TagSuggestion.SUGGESTED_AT, TagSuggestion.DECIDED_BY };
	static final Path[] REQUEST_COLUMNS = { AccessRequest.REQUESTER, AccessRequest.ASSET, AccessRequest.DATA_PRODUCT, AccessRequest.PURPOSE, AccessRequest.STATUS, AccessRequest.REQUESTED_AT, AccessRequest.REVOKE_AT, AccessRequest.DECIDED_BY };
	static final Path[] ALERT_COLUMNS = { Alert.TITLE, Alert.SEVERITY, Alert.KIND, Alert.ASSET, Alert.COLUMN, Alert.STATUS, Alert.CREATED_AT, Alert.SENT_AT };
	static final Path[] SNAPSHOT_COLUMNS = { ProfileSnapshot.PROFILE_DATE, ProfileSnapshot.ROW_COUNT, ProfileSnapshot.NULL_RATE, ProfileSnapshot.DISTINCT_COUNT, ProfileSnapshot.UNIQUE_RATE, ProfileSnapshot.MIN_VALUE, ProfileSnapshot.MAX_VALUE, ProfileSnapshot.MEAN_VALUE, ProfileSnapshot.DRIFT_FLAG, ProfileSnapshot.DRIFT_REASON };
	/** Audit D2-02: the history of a column as a CONSUME reader sees it, without the values of the source. */
	static final Path[] SNAPSHOT_COLUMNS_NO_VALUES = CatalogForm.without(CatalogForm.SNAPSHOT_COLUMNS);
	static final Path[] RUN_COLUMNS = { Run.EXTERNAL_RUN_ID, Run.STATUS, Run.STARTED_AT, Run.ENDED_AT, Run.PRODUCER, Run.MESSAGE };
	static final Path[] EDGE_COLUMNS = { LineageEdge.FROM_ASSET, LineageEdge.FROM_COLUMN, LineageEdge.TO_ASSET, LineageEdge.TO_COLUMN, LineageEdge.TRANSFORMATION_TYPE, LineageEdge.JOB, LineageEdge.ORIGIN, LineageEdge.ACTIVE, LineageEdge.LAST_SEEN };
	static final Path[] SAMPLE_COLUMNS = { ColumnSample.SAMPLED_AT, ColumnSample.SAMPLE_SIZE, ColumnSample.PROCESSED, ColumnSample.SUMMARY };
	static final Path[] DQ_RUN_COLUMNS = { DQRuleRun.RULE_LABEL, DQRuleRun.RULE_TYPE, DQRuleRun.STATUS, DQRuleRun.PASS_RATE, DQRuleRun.RECORDS_EVALUATED, DQRuleRun.RECORDS_FAILED, DQRuleRun.EXECUTED_AT };
	/** Round 2: the columns of a list of tickets. */
	/** Active metadata: lists of pushes, gate checks and automation firings. */
	static final Path[] PUSH_COLUMNS = { CatalogPaths.MetadataPush.TITLE, CatalogPaths.MetadataPush.STATUS, CatalogPaths.MetadataPush.ORIGIN,
		CatalogPaths.MetadataPush.STATEMENTS, CatalogPaths.MetadataPush.PREPARED_AT, CatalogPaths.MetadataPush.APPROVED_BY, CatalogPaths.MetadataPush.APPLIED_AT };
	/** 2026-12-03, planned structures: the rows of a change, and the changes of a source. */
	static final Path[] STRUCTURE_ITEM_COLUMNS = { CatalogPaths.StructureChangeItem.OPERATION, CatalogPaths.StructureChangeItem.SCHEMA_NAME, CatalogPaths.StructureChangeItem.TABLE_NAME,
		CatalogPaths.StructureChangeItem.COLUMN_NAME, CatalogPaths.StructureChangeItem.DATA_TYPE, CatalogPaths.StructureChangeItem.NULLABLE, CatalogPaths.StructureChangeItem.PRIMARY_KEY,
		CatalogPaths.StructureChangeItem.REFERENCED_TABLE, CatalogPaths.StructureChangeItem.SENSITIVITY };
	static final Path[] STRUCTURE_CHANGE_COLUMNS = { CatalogPaths.StructureChange.TITLE, CatalogPaths.StructureChange.STATUS, CatalogPaths.StructureChange.PREPARED_BY,
		CatalogPaths.StructureChange.PREPARED_AT, CatalogPaths.StructureChange.APPROVED_BY, CatalogPaths.StructureChange.DELIVERED_AT };
	static final Path[] GATE_CHECK_COLUMNS = { CatalogPaths.PipelineGateCheck.CHECKED_AT, CatalogPaths.PipelineGateCheck.VERDICT, CatalogPaths.PipelineGateCheck.MODE,
		CatalogPaths.PipelineGateCheck.JOB, CatalogPaths.PipelineGateCheck.CALLER, CatalogPaths.PipelineGateCheck.SCORE };
	static final Path[] AUTOMATION_RUN_COLUMNS = { CatalogPaths.AutomationRun.FIRED_AT, CatalogPaths.AutomationRun.EVENT, CatalogPaths.AutomationRun.SUBJECT,
		CatalogPaths.AutomationRun.OUTCOME, CatalogPaths.AutomationRun.ACTIONS };

	static final Path[] DQ_ISSUE_COLUMNS = { CatalogPaths.DQIssue.TITLE, CatalogPaths.DQIssue.STATUS, CatalogPaths.DQIssue.PRIORITY, CatalogPaths.DQIssue.ASSIGNEE,
		CatalogPaths.DQIssue.DUE_DATE, CatalogPaths.DQIssue.LATEST_SCORE };

	/** Data quality: the columns of a list of rule occurrences. */
	static final Path[] DQ_OCCURRENCE_COLUMNS = { CatalogPaths.DQRuleOccurrence.NAME, CatalogPaths.DQRuleOccurrence.COLUMN, CatalogPaths.DQRuleOccurrence.DIMENSION,
		CatalogPaths.DQRuleOccurrence.SCORE, CatalogPaths.DQRuleOccurrence.STATUS, CatalogPaths.DQRuleOccurrence.FAILED_ROWS, CatalogPaths.DQRuleOccurrence.LAST_RUN_AT };
	static final Path[] FIELD_COLUMNS = { ProductField.TABLE_NAME, ProductField.NAME, ProductField.TYPE, ProductField.KEY, ProductField.GLOSSARY_TERM, ProductField.SOURCE_PATH, ProductField.POSITION };
	static final Path[] TERM_SUGGESTION_COLUMNS = { TermSuggestion.TERM, TermSuggestion.COLUMN, TermSuggestion.ORIGIN, TermSuggestion.CONFIDENCE, TermSuggestion.STATUS, TermSuggestion.SUGGESTED_AT, TermSuggestion.DECIDED_BY };

	static Path[] without(final Path[] pPaths)
	{
		final List<Path> kept = RawValues.visible(java.util.Arrays.asList(pPaths), null);
		return kept.toArray(new Path[kept.size()]);
	}

	/** Audit D2-02: one of two panes by the reader's right: the full one for STEWARD and above, the other for the rest. */
	static final class ByRight implements UIFormPane
	{
		final UIFormPane forSteward;
		final UIFormPane forOthers;

		ByRight(final UIFormPane pForSteward, final UIFormPane pForOthers)
		{
			this.forSteward = pForSteward;
			this.forOthers = pForOthers;
		}

		static UIFormPane choose(final RawValues.Reader pReader, final UIFormPane pForSteward, final UIFormPane pForOthers)
		{
			return pReader.mayReadValues() ? pForSteward : pForOthers;
		}

		@Override
		public void writePane(final UIFormPaneWriter pWriter, final UIFormContext pContext)
		{
			ByRight.choose(RawValues.readerOf(pContext.getSession()), this.forSteward, this.forOthers).writePane(pWriter, pContext);
		}

		@Override
		public boolean isPaddingEnabled()
		{
			return this.forSteward.isPaddingEnabled();
		}
	}

	static RelatedPane related(final String pKey, final Path pTable, final String pXPath, final Path... pColumns)
	{
		return new RelatedPane("form.rel." + pKey, "form.rel." + pKey + ".help", pTable, pXPath, null, pColumns);
	}

	/** Rows whose multi-valued field {@code pListPath} contains the key of the current record. */
	static RelatedPane.Matcher listContains(final Path pListPath)
	{
		return new RelatedPane.Matcher()
		{
			@Override
			public boolean accept(final Adaptation pCurrent, final Adaptation pCandidate)
			{
				final Object list = pCandidate.get(pListPath);
				return list instanceof List && ((List<?>) list).contains(pCurrent.getOccurrencePrimaryKey().format());
			}
		};
	}

	/** Rows whose key is listed in the multi-valued field {@code pListPath} of the current record. */
	static RelatedPane.Matcher listedIn(final Path pListPath)
	{
		return new RelatedPane.Matcher()
		{
			@Override
			public boolean accept(final Adaptation pCurrent, final Adaptation pCandidate)
			{
				final Object list = pCurrent.get(pListPath);
				return list instanceof List && ((List<?>) list).contains(pCandidate.getOccurrencePrimaryKey().format());
			}
		};
	}

	/** The prefill of a new row of a planned change, or null when its rows are locked (approved or delivered). */
	static String rowPrefill(final Adaptation pChange, final com.orchestranetworks.service.Session pReader, final boolean pNewTable)
	{
		final String status = pChange.getString(CatalogPaths.StructureChange.STATUS);
		if (status != null && !"DRAFT".equals(status) && !"REJECTED".equals(status)) return null;
		final String id = pChange.getOccurrencePrimaryKey().format();
		final java.util.List<com.on.ebx.catalog.core.PlannedStructures.Item> items = pNewTable ? null
			: com.on.ebx.catalog.ebx.StructureChanges.items(com.on.ebx.catalog.ebx.StructureChanges.rows(pChange.getContainer(), id, pReader));
		return com.on.ebx.catalog.core.PlannedStructures.rowPrefill(id, pNewTable, items);
	}

	static Layout layoutFor(final Path pTable)
	{
		final String name = pTable.getLastStep().format().toLowerCase(Locale.ENGLISH);
		final Layout l = new Layout(name);
		if (pTable.equals(CatalogPaths.ASSET))
		{
			l.title(Asset.BUSINESS_NAME, Asset.QUALIFIED_NAME).subtitle(Asset.QUALIFIED_NAME).chips(Asset.KIND, Asset.STATUS, Asset.SENSITIVITY).score(Asset.TRUST_SCORE)
				.section("identity", Asset.SOURCE, Asset.KIND, Asset.SCHEMA_NAME, Asset.PHYSICAL_NAME, Asset.QUALIFIED_NAME, Asset.URL)
				.section("documentation", Asset.BUSINESS_NAME, Asset.DESCRIPTION, Asset.DOMAIN, Asset.CONCEPT)
				.section("people", Asset.OWNER, Asset.STEWARD, Asset.TECHNICAL_EXPERT)
				.section("service", Asset.REFRESH_FREQUENCY, Asset.SLA_DESCRIPTION, Asset.LAST_REFRESHED_AT)
				.section("health", Asset.TRUST_SCORE, Asset.SENSITIVITY, Asset.TAGS, Asset.STATUS)
				.section("pipelineGate", Asset.GATE_MODE, Asset.GATE_MIN_SCORE, Asset.GATE_VERDICT, Asset.GATE_CHECKED_AT)
				.section("technical", Asset.ROW_COUNT, Asset.QUERY_COUNT_30D, Asset.ASSET_KEY, Asset.FIRST_SEEN, Asset.LAST_SEEN)
                .readOnly("operational", Path.parse("./lastLoadAt"), Path.parse("./lastLoadRowsWritten"), Path.parse("./lastLoadEventAt"), Path.parse("./lastLoadStatus"), Path.parse("./lastLoadRun"))
                .readOnly("sourceGovernance", Path.parse("./sourceRetention"), Path.parse("./sourceRetentionStatus"), Path.parse("./sourceSensitivity"), Path.parse("./sourceSensitivityStatus"), Path.parse("./sourceMetadataObservedAt"), Path.parse("./sourceRetentionDetails"), Path.parse("./sourceSensitivityDetails"))
                .readOnly("sourceOrigin", Path.parse("./originProvider"), Path.parse("./originSiteName"), Path.parse("./originSiteId"), Path.parse("./originSiteUrl"), Path.parse("./originContainerName"), Path.parse("./originContainerId"), Path.parse("./originListId"), Path.parse("./originItemId"), Path.parse("./originContentTypeId"), Path.parse("./originContentTypeName"), Path.parse("./sourceMetadataStatus"), Path.parse("./sourceMetadataStructure"))
				.tab("columns", new AssetPanes.ColumnsPane()).tab("lineage", new AssetPanes.LineagePane())
                .tab("dataPreview",new DataPreviewPane())
                .tab("policies",new PolicyAssociationsPane())
                .tab("lineageJourney",new LineageJourneyPane())
				.tab("requests", CatalogForm.related("requests", CatalogPaths.ACCESS_REQUEST, "./asset={key}", CatalogForm.REQUEST_COLUMNS).sort(AccessRequest.REQUESTED_AT, true))
				.tab("alerts", CatalogForm.related("alerts", CatalogPaths.ALERT, "./asset={key}", CatalogForm.ALERT_COLUMNS).sort(Alert.CREATED_AT, true))
				.tab("dataQuality", new DataQualityPane())
				.tab("gateChecks", CatalogForm.related("gateChecks", CatalogPaths.PIPELINE_GATE_CHECK, "./asset={key}", CatalogForm.GATE_CHECK_COLUMNS)
					.sort(CatalogPaths.PipelineGateCheck.CHECKED_AT, true))
				.tab("pushes", CatalogForm.related("pushes", CatalogPaths.METADATA_PUSH, "./asset={key}", CatalogForm.PUSH_COLUMNS).sort(CatalogPaths.MetadataPush.PREPARED_AT, true));
		}
		else if (pTable.equals(CatalogPaths.SOURCE))
		{
			l.title(Source.LABEL).subtitle(Source.ID).chips(Source.PLATFORM, Source.ENVIRONMENT, Source.LAST_SCAN_STATUS, Source.ACTIVE)
				.section("identity", Source.ID, Source.LABEL, Source.DESCRIPTION, Source.PLATFORM, Source.ENVIRONMENT, Source.ACTIVE)
				.section("connection", Source.CONNECTOR, Source.SCHEMA_FILTER, Source.LINEAGE_NAMESPACE, Path.parse("./owner"))
				.section("access", Source.GRANT_SQL, Source.REVOKE_SQL)
				.readOnly("scan", Source.LAST_SCAN_AT, Source.LAST_SCAN_STATUS, Source.LAST_SCAN_MESSAGE)
				.tab("assets", CatalogForm.related("assets", CatalogPaths.ASSET, "./source={key}", CatalogForm.ASSET_COLUMNS).sort(Asset.QUALIFIED_NAME, false))
				.tab("model", new SourceModelPane())
				.tab("structureChanges", CatalogForm.related("structureChanges", CatalogPaths.STRUCTURE_CHANGE, "./source={key}", CatalogForm.STRUCTURE_CHANGE_COLUMNS)
					.sort(CatalogPaths.StructureChange.PREPARED_AT, true)
					// 2026-12-03: plan a change from the source, the source already filled
					.create("form.create.structureChange", com.on.ebx.catalog.ebx.CatalogRights.Right.STEWARD,
						(current, reader) -> "./source=" + FormHtml.quote(current.getOccurrencePrimaryKey().format())))
				.tab("flows", new SourcePanes.FlowsPane());
		}
		else if (pTable.equals(CatalogPaths.COLUMN))
		{
			l.title(Column.BUSINESS_NAME, Column.NAME).subtitle(Column.COLUMN_KEY).chips(Column.DATA_TYPE, Column.SENSITIVITY, Column.STATUS, Column.DRIFT_FLAG, Column.PRIMARY_KEY)
				.section("identity", Column.ASSET, Column.NAME, Column.POSITION, Column.DATA_TYPE, Column.NATIVE_TYPE, Column.NULLABLE, Column.PRIMARY_KEY, Column.REFERENCED_TABLE,
					Column.REFERENCED_COLUMN, Column.EXPRESSION)
				.section("documentation", Column.BUSINESS_NAME, Column.DESCRIPTION, Column.GLOSSARY_TERM)
				.section("classification", Column.SENSITIVITY, Column.TAGS)
                .tab("policies",new PolicyAssociationsPane())
				.readOnly("profile", Column.LAST_PROFILED_AT, Column.LAST_NULL_RATE, Column.LAST_DISTINCT_COUNT, Column.DRIFT_FLAG, Column.DRIFT_REASON)
				.readOnly("changes",Column.PREVIOUS_DATA_TYPE, Column.DATA_TYPE_CHANGED_AT, Column.STATUS, Column.GONE_SINCE, Column.COLUMN_KEY, Column.FIRST_SEEN, Column.LAST_SEEN)
				.tab("history", new ByRight(
					CatalogForm.related("history", CatalogPaths.PROFILE_SNAPSHOT, "./column={key}", CatalogForm.SNAPSHOT_COLUMNS).sort(ProfileSnapshot.PROFILE_DATE, true).header(new SparklinePane()),
					CatalogForm.related("history", CatalogPaths.PROFILE_SNAPSHOT, "./column={key}", CatalogForm.SNAPSHOT_COLUMNS_NO_VALUES).sort(ProfileSnapshot.PROFILE_DATE, true).header(new SparklinePane())))
				.tab("lineage", CatalogForm.related("edges", CatalogPaths.LINEAGE_EDGE, "./fromColumn={key} or ./toColumn={key}", CatalogForm.EDGE_COLUMNS).sort(LineageEdge.LAST_SEEN, true))
				.tab("suggestions", CatalogForm.related("suggestions", CatalogPaths.TAG_SUGGESTION, "./column={key}", CatalogForm.SUGGESTION_COLUMNS).sort(TagSuggestion.SUGGESTED_AT, true))
				.tab("termSuggestions", CatalogForm.related("termSuggestions", CatalogPaths.TERM_SUGGESTION, "./column={key}", CatalogForm.TERM_SUGGESTION_COLUMNS).sort(TermSuggestion.SUGGESTED_AT, true))
				.tab("alerts", CatalogForm.related("alerts", CatalogPaths.ALERT, "./column={key}", CatalogForm.ALERT_COLUMNS).sort(Alert.CREATED_AT, true))
				.tab("samples", CatalogForm.related("samples", CatalogPaths.COLUMN_SAMPLE, "./column={key}", CatalogForm.SAMPLE_COLUMNS).sort(ColumnSample.SAMPLED_AT, true))
				.tab("dataQuality", new DataQualityPane());
		}
		else if (pTable.equals(CatalogPaths.DOMAIN))
		{
			l.title(Domain.LABEL).subtitle(Domain.CODE)
				.section("identity", Domain.CODE, Domain.LABEL, Domain.DESCRIPTION).section("governance", Domain.OWNER, Domain.STEWARD, Domain.DISPLAY_ORDER)
				.tab("assets", CatalogForm.related("assets", CatalogPaths.ASSET, "./domain={key}", CatalogForm.ASSET_COLUMNS).sort(Asset.QUALIFIED_NAME, false))
				.tab("products", CatalogForm.related("products", CatalogPaths.DATA_PRODUCT, "./domain={key}", CatalogForm.PRODUCT_COLUMNS).sort(DataProduct.NAME, false))
				.tab("terms", CatalogForm.related("terms", CatalogPaths.GLOSSARY_TERM, "./domain={key}", CatalogForm.TERM_COLUMNS).sort(GlossaryTerm.LABEL, false))
				.tab("dataQuality", new DataQualityPane());
		}
		else if (pTable.equals(Path.parse("/root/CustomAttributeDefinition")))
		{
			l.title(Path.parse("./key")).chips(Path.parse("./valueType"), Path.parse("./sensitivity"), Path.parse("./active"))
				.section("attributeIdentity", Path.parse("./key"), Path.parse("./description"), Path.parse("./owner"))
				.section("attributeValidation", Path.parse("./valueType"), Path.parse("./entityTypes"), Path.parse("./allowedValues"))
				.section("attributeGovernance", Path.parse("./sensitivity"), Path.parse("./active"));
		}
		else if (pTable.equals(Path.parse("/root/Policy")))
		{
			l.title(Path.parse("./id")).subtitle(Path.parse("./version")).chips(Path.parse("./type"), Path.parse("./status"))
				.section("identity", Path.parse("./id"), Path.parse("./version"), Path.parse("./type"), Path.parse("./description"))
				.section("governance", Path.parse("./owner"), Path.parse("./status"), Path.parse("./effectiveFrom"), Path.parse("./effectiveTo"), Path.parse("./authoritativeReference"));
		}
		else if (pTable.equals(CatalogPaths.TAG))
		{
			l.title(Tag.LABEL).subtitle(Tag.CODE).chips(Tag.FAMILY, Tag.SENSITIVITY, Tag.AUTO_APPLY, Tag.ACTIVE)
				.section("identity", Tag.CODE, Tag.LABEL, Tag.FAMILY, Tag.SENSITIVITY, Tag.DESCRIPTION)
				.section("detection", Tag.DETECTION_PATTERN, Tag.DETECTION_THRESHOLD, Tag.DICTIONARY_CONFIG, Tag.NAME_HINTS, Tag.DATA_TYPES, Tag.PEOPLE_ONLY, Tag.AUTO_APPLY, Tag.ACTIVE)
                .tab("policies",new PolicyAssociationsPane())
				.tab("taggedColumns", new RelatedPane("form.rel.taggedColumns", "form.rel.taggedColumns.help", CatalogPaths.COLUMN, null, CatalogForm.listContains(Column.TAGS), CatalogForm.COLUMN_COLUMNS).sort(Column.NAME, false))
				.tab("taggedAssets", new RelatedPane("form.rel.taggedAssets", "form.rel.taggedAssets.help", CatalogPaths.ASSET, null, CatalogForm.listContains(Asset.TAGS), CatalogForm.ASSET_COLUMNS).sort(Asset.QUALIFIED_NAME, false))
				.tab("suggestions", CatalogForm.related("suggestions", CatalogPaths.TAG_SUGGESTION, "./tag={key}", CatalogForm.SUGGESTION_COLUMNS).sort(TagSuggestion.SUGGESTED_AT, true));
		}
		else if (pTable.equals(CatalogPaths.GLOSSARY_TERM))
		{
			l.title(GlossaryTerm.LABEL).subtitle(GlossaryTerm.CODE).chips(GlossaryTerm.STATUS)
				.section("definition", GlossaryTerm.CODE, GlossaryTerm.LABEL, GlossaryTerm.DEFINITION, GlossaryTerm.SYNONYMS, GlossaryTerm.CONCEPT)
				.section("governance", GlossaryTerm.DOMAIN, Path.parse("./owner"), GlossaryTerm.STATUS, Path.parse("./relatedTerms"))
				.section("classification", GlossaryTerm.TAGS)
				.tab("columns", CatalogForm.related("linkedColumns", CatalogPaths.COLUMN, "./glossaryTerm={key}", CatalogForm.COLUMN_COLUMNS).sort(Column.NAME, false))
				.tab("termSuggestions", CatalogForm.related("termSuggestions", CatalogPaths.TERM_SUGGESTION, "./term={key}", CatalogForm.TERM_SUGGESTION_COLUMNS).sort(TermSuggestion.SUGGESTED_AT, true))
				.tab("dataQuality", new DataQualityPane());
		}
		else if (pTable.equals(CatalogPaths.JOB))
		{
			l.title(Job.NAME).subtitle(Job.NAMESPACE).chips(Job.ORCHESTRATOR, Job.LAST_RUN_STATUS)
				.section("identity", Job.NAMESPACE, Job.NAME, Job.ORCHESTRATOR, Path.parse("./description"), Path.parse("./sourceCodeLocation"), Path.parse("./owner"))
				.section("runs", Job.LAST_RUN_AT, Job.LAST_RUN_STATUS)
				.tab("runs", CatalogForm.related("runs", CatalogPaths.RUN, "./job={key}", CatalogForm.RUN_COLUMNS).sort(Run.STARTED_AT, true))
				.tab("edges", CatalogForm.related("edges", CatalogPaths.LINEAGE_EDGE, "./job={key}", CatalogForm.EDGE_COLUMNS).sort(LineageEdge.LAST_SEEN, true));
		}
		else if (pTable.equals(CatalogPaths.RUN))
		{
			l.title(Run.EXTERNAL_RUN_ID).subtitle(Run.JOB).chips(Run.STATUS)
				.section("identity", Run.JOB, Run.EXTERNAL_RUN_ID, Run.PRODUCER).section("execution", Run.STATUS, Run.STARTED_AT, Run.ENDED_AT, Run.MESSAGE)
				.tab("edges", CatalogForm.related("edges", CatalogPaths.LINEAGE_EDGE, "./run={key}", CatalogForm.EDGE_COLUMNS).sort(LineageEdge.LAST_SEEN, true));
		}
		else if (pTable.equals(CatalogPaths.LINEAGE_EDGE))
		{
			l.title(LineageEdge.EDGE_KEY).chips(LineageEdge.TRANSFORMATION_TYPE, LineageEdge.ORIGIN, LineageEdge.ACTIVE)
				.section("endpoints", LineageEdge.FROM_ASSET, LineageEdge.FROM_COLUMN, LineageEdge.TO_ASSET, LineageEdge.TO_COLUMN)
				.section("transformation", LineageEdge.TRANSFORMATION_TYPE, LineageEdge.TRANSFORMATION, LineageEdge.JOB, LineageEdge.RUN, LineageEdge.CONFIDENCE)
				.section("tracking", LineageEdge.ORIGIN, LineageEdge.ACTIVE, LineageEdge.EDGE_KEY, LineageEdge.FIRST_SEEN, LineageEdge.LAST_SEEN);
		}
		else if (pTable.equals(CatalogPaths.PROFILE_SNAPSHOT))
		{
			l.title(ProfileSnapshot.COLUMN_KEY).subtitle(ProfileSnapshot.PROFILE_DATE).chips(ProfileSnapshot.DRIFT_FLAG)
				.section("identity", ProfileSnapshot.COLUMN, ProfileSnapshot.ASSET, ProfileSnapshot.COLUMN_KEY, ProfileSnapshot.PROFILE_DATE, ProfileSnapshot.PROFILED_AT, ProfileSnapshot.RUN_ID)
				.section("volumes", ProfileSnapshot.ROW_COUNT, ProfileSnapshot.NULL_COUNT, ProfileSnapshot.NULL_RATE, ProfileSnapshot.DISTINCT_COUNT, ProfileSnapshot.UNIQUE_RATE)
				.section("statistics", ProfileSnapshot.MIN_VALUE, ProfileSnapshot.MAX_VALUE, ProfileSnapshot.MEAN_VALUE, ProfileSnapshot.STD_DEV, ProfileSnapshot.MIN_LENGTH, ProfileSnapshot.MAX_LENGTH, ProfileSnapshot.AVG_LENGTH)
				.section("drift", ProfileSnapshot.DRIFT_FLAG, ProfileSnapshot.DRIFT_SCORE, ProfileSnapshot.DRIFT_REASON);
		}
		else if (pTable.equals(CatalogPaths.TAG_SUGGESTION))
		{
			l.title(TagSuggestion.TAG).subtitle(TagSuggestion.COLUMN).chips(TagSuggestion.STATUS, TagSuggestion.ORIGIN)
				.section("suggestion", TagSuggestion.COLUMN, TagSuggestion.TAG, TagSuggestion.ORIGIN, TagSuggestion.CONFIDENCE, TagSuggestion.SUGGESTED_AT)
				.section("decision", TagSuggestion.STATUS, TagSuggestion.DECIDED_BY, TagSuggestion.ON_BEHALF_OF, TagSuggestion.DECIDED_AT, TagSuggestion.DECISION_COMMENT).wide("evidence", TagSuggestion.EVIDENCE);
		}
		else if (pTable.equals(CatalogPaths.TERM_SUGGESTION))
		{
			l.title(TermSuggestion.TERM).subtitle(TermSuggestion.COLUMN).chips(TermSuggestion.STATUS, TermSuggestion.ORIGIN)
				.section("suggestion", TermSuggestion.COLUMN, TermSuggestion.TERM, TermSuggestion.ORIGIN, TermSuggestion.CONFIDENCE, TermSuggestion.SUGGESTED_AT)
				.section("decision", TermSuggestion.STATUS, TermSuggestion.DECIDED_BY, TermSuggestion.DECIDED_AT, TermSuggestion.DECISION_COMMENT).wide("evidence", TermSuggestion.EVIDENCE);
		}
		else if (pTable.equals(CatalogPaths.ALERT))
		{
			// nothing is decided on an alert: the catalog raises it and the dispatch workflow updates it, so
			// every panel is read-only. The title (255 characters) and the message (4000, line breaks kept)
			// take the whole width as text; the rest reads as label / value pairs.
			l.title(Alert.TITLE).subtitle(Alert.ASSET).chips(Alert.SEVERITY, Alert.KIND, Alert.STATUS)
				.evidence(new AlertEvidencePane())
				.prose("what", Alert.TITLE, Alert.MESSAGE)
				.facts("subject", Alert.KIND, Alert.SEVERITY, Alert.ASSET, Alert.COLUMN)
				.facts("dispatch", Alert.RECIPIENTS, Alert.STATUS, Alert.CREATED_AT, Alert.SENT_AT, Alert.WORKFLOW_INSTANCE)
				.facts("acknowledgement", Alert.ACKNOWLEDGED_BY, Alert.ACKNOWLEDGED_AT);
			// round 2: the one thing a steward answers on an alert: is this volume or freshness anomaly expected?
			l.facts("anomalyAnswer", Alert.FEEDBACK, Alert.DQ_ISSUE);
		}
		else if (pTable.equals(CatalogPaths.COLUMN_SAMPLE))
		{
			l.title(ColumnSample.COLUMN_KEY).subtitle(ColumnSample.SAMPLED_AT).chips(ColumnSample.PROCESSED)
				.section("identity", ColumnSample.COLUMN, ColumnSample.ASSET, ColumnSample.COLUMN_KEY, ColumnSample.SAMPLED_AT, ColumnSample.SAMPLE_SIZE, ColumnSample.PROCESSED)
				.wide("content", ColumnSample.VALUES, ColumnSample.SUMMARY);
		}
		else if (pTable.equals(CatalogPaths.DATA_PRODUCT))
		{
			l.title(DataProduct.NAME).subtitle(DataProduct.CODE).chips(DataProduct.STATUS).score(DataProduct.TRUST_SCORE)
				.section("identity", DataProduct.CODE, DataProduct.NAME, DataProduct.DESCRIPTION, DataProduct.DOMAIN, DataProduct.URL)
				.section("people", DataProduct.OWNER, DataProduct.TECHNICAL_EXPERT, DataProduct.REFRESH_FREQUENCY, DataProduct.SLA_DESCRIPTION, DataProduct.LAST_REFRESHED_AT)
				.section("health", DataProduct.TRUST_SCORE, DataProduct.TAGS, DataProduct.STATUS).section("members", DataProduct.ASSETS)
				// 2026-10-01: how to use the product (questions, limits, checked or not) and its ODCS contracts
				.section("usage", DataProduct.USAGE_QUESTIONS, DataProduct.USAGE_LIMITATIONS, DataProduct.USAGE_STATUS).evidence(new UsagePane())
				.tab("members", new RelatedPane("form.rel.members", "form.rel.members.help", CatalogPaths.ASSET, null, CatalogForm.listedIn(DataProduct.ASSETS), CatalogForm.ASSET_COLUMNS).sort(Asset.QUALIFIED_NAME, false))
				.tab("requests", CatalogForm.related("requests", CatalogPaths.ACCESS_REQUEST, "./dataProduct={key}", CatalogForm.REQUEST_COLUMNS).sort(AccessRequest.REQUESTED_AT, true))
				// lot 25: the channels that publish this product as a whole (Publish / Simulate per row)
				.tab("outputPorts", new OutputPortsPane.ProductPorts())
				.tab("dataQuality", new DataQualityPane());
		}
		else if (pTable.equals(CatalogPaths.OUTPUT_PORT))
		{
			// lot 25: the contract a channel publishes, its target, its last run, and the buttons that launch it
			l.title(OutputPort.CODE).subtitle(OutputPort.DATA_PRODUCT).chips(OutputPort.KIND, OutputPort.STATUS, OutputPort.FRESHNESS)
				.evidence(new OutputPortsPane.PortActions())
				.section("productContract", OutputPort.CODE, OutputPort.NAME, OutputPort.DESCRIPTION, OutputPort.DATA_PRODUCT, OutputPort.KIND, OutputPort.CONTRACT_VERSION,
					OutputPort.FORMAT, OutputPort.SCHEMA_URL)
				// lot 26: autoPublish/slaLaunchedAt sit next to maxLagMinutes, the field they act on
				.section("target", OutputPort.TARGET_SOURCE, OutputPort.TARGET_SCHEMA, OutputPort.CONNECTORS_MAPPINGS, OutputPort.AUTHORITATIVE, OutputPort.MAX_LAG_MINUTES,
					OutputPort.MAX_RECORDS, OutputPort.AUTO_PUBLISH, OutputPort.SLA_LAUNCHED_AT, OutputPort.ACCESS_MODE, OutputPort.STATUS)
				.section("lastPublication", OutputPort.LAST_RUN_ID, OutputPort.LAST_PUBLISHED_AT, OutputPort.LAST_STATUS, OutputPort.LAST_MESSAGE, OutputPort.ROWS_PUBLISHED,
					OutputPort.TABLES, OutputPort.FRESHNESS, OutputPort.LAST_LAUNCHED_BY, OutputPort.LAST_LAUNCHED_AT, OutputPort.LAST_CHANGED_BY, OutputPort.LAST_CHANGED_AT)
				.tab("portFields", CatalogForm.related("portFields", CatalogPaths.PRODUCT_FIELD, "./outputPort={key}", CatalogForm.FIELD_COLUMNS).sort(ProductField.POSITION, false));
		}
		else if (pTable.equals(CatalogPaths.ACCESS_REQUEST))
		{
			l.title(AccessRequest.REQUESTER).subtitle(AccessRequest.ASSET, AccessRequest.DATA_PRODUCT).chips(AccessRequest.STATUS, AccessRequest.PURPOSE)
				.section("request", AccessRequest.REQUESTER, AccessRequest.REQUESTED_BY, AccessRequest.DB_USER, AccessRequest.ASSET, AccessRequest.DATA_PRODUCT, AccessRequest.PURPOSE, AccessRequest.DURATION_DAYS, AccessRequest.REQUESTED_AT)
				.wide("reason", AccessRequest.REASON)
				.section("decision", AccessRequest.STATUS, AccessRequest.DECIDED_BY, AccessRequest.ON_BEHALF_OF, AccessRequest.DECIDED_AT, AccessRequest.DECISION_COMMENT)
				.section("routing", AccessRequest.APPROVER, AccessRequest.APPROVAL_ROUTE, AccessRequest.EXTERNAL_LINK_EXPIRES_AT, AccessRequest.EXTERNAL_RESUME_ID)
				.section("access", AccessRequest.GRANTED_AT, AccessRequest.REVOKE_AT, AccessRequest.REVOCATION_LAUNCHED_AT, AccessRequest.REVOKED_AT, AccessRequest.GRANT_RUN_ID, AccessRequest.WORKFLOW_INSTANCE);
		}
		else if (pTable.equals(CatalogPaths.PERSON))
		{
			// lot 17: who a person answers for, and whether EBX can reach them
			l.title(CatalogPaths.Person.DISPLAY_NAME).subtitle(CatalogPaths.Person.CODE).chips(CatalogPaths.Person.KIND, CatalogPaths.Person.ACTIVE)
				.section("identity", CatalogPaths.Person.CODE, CatalogPaths.Person.DISPLAY_NAME, CatalogPaths.Person.KIND, CatalogPaths.Person.ORGANISATION, CatalogPaths.Person.EMAIL, CatalogPaths.Person.ACTIVE)
				.section("ebxAccess", CatalogPaths.Person.EBX_PROFILE).wide("documentation", CatalogPaths.Person.NOTES)
				.tab("ownedAssets", CatalogForm.related("ownedAssets", CatalogPaths.ASSET, "./owner={key}", CatalogForm.ASSET_COLUMNS).sort(Asset.QUALIFIED_NAME, false))
				.tab("stewardedAssets", CatalogForm.related("stewardedAssets", CatalogPaths.ASSET, "./steward={key}", CatalogForm.ASSET_COLUMNS).sort(Asset.QUALIFIED_NAME, false))
				.tab("expertAssets", CatalogForm.related("expertAssets", CatalogPaths.ASSET, "./technicalExpert={key}", CatalogForm.ASSET_COLUMNS).sort(Asset.QUALIFIED_NAME, false))
				.tab("ownedProducts", CatalogForm.related("ownedProducts", CatalogPaths.DATA_PRODUCT, "./owner={key} or ./technicalExpert={key}", CatalogForm.PRODUCT_COLUMNS).sort(DataProduct.NAME, false))
				.tab("approvals", CatalogForm.related("approvals", CatalogPaths.ACCESS_REQUEST, "./approver={key}", CatalogForm.REQUEST_COLUMNS).sort(AccessRequest.REQUESTED_AT, true));
		}
		else if (pTable.equals(CatalogPaths.GOVERNANCE_SETTINGS))
		{
			l.title(CatalogPaths.GovernanceSettings.CODE)
				.section("standIn", CatalogPaths.GovernanceSettings.FALLBACK_PROFILE, CatalogPaths.GovernanceSettings.NOTIFY_EXTERNAL)
				.section("approvalLinks", CatalogPaths.GovernanceSettings.EXTERNAL_APPROVAL_LINKS, CatalogPaths.GovernanceSettings.LINK_VALIDITY_DAYS,
					CatalogPaths.GovernanceSettings.PUBLIC_BASE_URL, CatalogPaths.GovernanceSettings.LINK_SECRET);
		}
		else if (pTable.equals(CatalogPaths.PROCESS_WORKFLOW))
		{
			// lot 23: the publication a process runs, for which scope, and whether it fits the catalog
			l.title(CatalogPaths.ProcessWorkflow.PUBLICATION).subtitle(CatalogPaths.ProcessWorkflow.PROCESS).chips(CatalogPaths.ProcessWorkflow.SHIPPED, CatalogPaths.ProcessWorkflow.ACTIVE)
				.section("workflow", CatalogPaths.ProcessWorkflow.PROCESS, CatalogPaths.ProcessWorkflow.PUBLICATION, CatalogPaths.ProcessWorkflow.ACTIVE)
				.section("scope", CatalogPaths.ProcessWorkflow.DOMAIN, CatalogPaths.ProcessWorkflow.SOURCE)
				.readOnly("contract", CatalogPaths.ProcessWorkflow.CONTRACT_CHECK, CatalogPaths.ProcessWorkflow.SHIPPED).wide("documentation", CatalogPaths.ProcessWorkflow.NOTES);
		}
		else if (pTable.equals(CatalogPaths.DQ_RULE_TEMPLATE))
		{
			// data quality (2026-11-25): a business rule, applied to the columns of its glossary terms
			l.title(CatalogPaths.DQRuleTemplate.NAME, CatalogPaths.DQRuleTemplate.CODE).subtitle(CatalogPaths.DQRuleTemplate.CODE)
				.chips(CatalogPaths.DQRuleTemplate.STATUS, CatalogPaths.DQRuleTemplate.DIMENSION, CatalogPaths.DQRuleTemplate.CRITICALITY)
				.section("rule", CatalogPaths.DQRuleTemplate.CODE, CatalogPaths.DQRuleTemplate.NAME, CatalogPaths.DQRuleTemplate.DIMENSION, CatalogPaths.DQRuleTemplate.RULE_TYPE,
					CatalogPaths.DQRuleTemplate.EXPRESSION, CatalogPaths.DQRuleTemplate.MIN_VALUE, CatalogPaths.DQRuleTemplate.MAX_VALUE)
				.section("dqScope", CatalogPaths.DQRuleTemplate.GLOSSARY_TERMS, CatalogPaths.DQRuleTemplate.SECONDARY_TERM, CatalogPaths.DQRuleTemplate.TAGS,
					CatalogPaths.DQRuleTemplate.AUTOMATION, CatalogPaths.DQRuleTemplate.POLICY, CatalogPaths.DQRuleTemplate.OWNER, CatalogPaths.DQRuleTemplate.FOLLOWERS)
				.section("dqTargets", CatalogPaths.DQRuleTemplate.CRITICALITY, CatalogPaths.DQRuleTemplate.TARGET, CatalogPaths.DQRuleTemplate.ACCEPTABLE,
					CatalogPaths.DQRuleTemplate.FREQUENCY, CatalogPaths.DQRuleTemplate.METHOD, CatalogPaths.DQRuleTemplate.STATUS)
				.wide("documentation", CatalogPaths.DQRuleTemplate.DESCRIPTION, CatalogPaths.DQRuleTemplate.PARSED_FROM)
				.tab("dqOccurrences", CatalogForm.related("dqOccurrences", CatalogPaths.DQ_RULE_OCCURRENCE, "./template={key}", CatalogForm.DQ_OCCURRENCE_COLUMNS)
					.sort(CatalogPaths.DQRuleOccurrence.SCORE, false));
		}
		else if (pTable.equals(CatalogPaths.DQ_RULE_OCCURRENCE))
		{
			// data quality: a rule on one column with its latest score (rule occurrence)
			l.title(CatalogPaths.DQRuleOccurrence.NAME).subtitle(CatalogPaths.DQRuleOccurrence.COLUMN)
				.chips(CatalogPaths.DQRuleOccurrence.STATUS, CatalogPaths.DQRuleOccurrence.DIMENSION, CatalogPaths.DQRuleOccurrence.METHOD)
				.tab("dqScore", new RuleScorePane())
				.section("dqLatest", CatalogPaths.DQRuleOccurrence.SCORE, CatalogPaths.DQRuleOccurrence.STATUS, CatalogPaths.DQRuleOccurrence.FAILED_ROWS,
					CatalogPaths.DQRuleOccurrence.TOTAL_ROWS, CatalogPaths.DQRuleOccurrence.PREVIOUS_SCORE, CatalogPaths.DQRuleOccurrence.LAST_RUN_AT)
				.section("rule", CatalogPaths.DQRuleOccurrence.NAME, CatalogPaths.DQRuleOccurrence.COLUMN, CatalogPaths.DQRuleOccurrence.ASSET, CatalogPaths.DQRuleOccurrence.SECONDARY_COLUMN,
					CatalogPaths.DQRuleOccurrence.TEMPLATE, CatalogPaths.DQRuleOccurrence.DIMENSION, CatalogPaths.DQRuleOccurrence.RULE_TYPE,
					CatalogPaths.DQRuleOccurrence.EXPRESSION, CatalogPaths.DQRuleOccurrence.MIN_VALUE, CatalogPaths.DQRuleOccurrence.MAX_VALUE)
				.section("dqTargets", CatalogPaths.DQRuleOccurrence.CRITICALITY, CatalogPaths.DQRuleOccurrence.TARGET, CatalogPaths.DQRuleOccurrence.ACCEPTABLE,
					CatalogPaths.DQRuleOccurrence.FREQUENCY, CatalogPaths.DQRuleOccurrence.METHOD, CatalogPaths.DQRuleOccurrence.ENABLED, CatalogPaths.DQRuleOccurrence.ORIGIN)
				.section("externalGovernance", CatalogPaths.DQRuleOccurrence.EXTERNAL_PROVIDER, CatalogPaths.DQRuleOccurrence.TECHNICAL_REFERENCE)
				.section("dqFollow", CatalogPaths.DQRuleOccurrence.FOLLOWERS, CatalogPaths.DQRuleOccurrence.EXCEPTION_FILE)
				.wide("dqMessage", CatalogPaths.DQRuleOccurrence.MESSAGE)
				.tab("dqIssues", CatalogForm.related("dqIssues", CatalogPaths.DQ_ISSUE, "./occurrence={key}", CatalogForm.DQ_ISSUE_COLUMNS).sort(CatalogPaths.DQIssue.OPENED_AT, true))
				.tab("dqRuns", CatalogForm.related("dqRuns", CatalogPaths.DQ_RULE_RUN, "./occurrence={key}", CatalogForm.DQ_RUN_COLUMNS).sort(DQRuleRun.EXECUTED_AT, true));
		}
		else if (pTable.equals(CatalogPaths.DQ_ISSUE))
		{
			// round 2: a remediation ticket (data quality failure ticket)
			l.title(CatalogPaths.DQIssue.TITLE).subtitle(CatalogPaths.DQIssue.OCCURRENCE).chips(CatalogPaths.DQIssue.STATUS, CatalogPaths.DQIssue.PRIORITY, CatalogPaths.DQIssue.ORIGIN)
				.section("dqIssueWork", CatalogPaths.DQIssue.TITLE, CatalogPaths.DQIssue.STATUS, CatalogPaths.DQIssue.PRIORITY, CatalogPaths.DQIssue.ASSIGNEE, CatalogPaths.DQIssue.DUE_DATE)
				.section("dqIssueSubject", CatalogPaths.DQIssue.OCCURRENCE, CatalogPaths.DQIssue.ASSET, CatalogPaths.DQIssue.COLUMN, CatalogPaths.DQIssue.SCORE_AT_OPEN,
					CatalogPaths.DQIssue.FAILED_AT_OPEN, CatalogPaths.DQIssue.LATEST_SCORE)
				.section("dqIssueHistory", CatalogPaths.DQIssue.ORIGIN, CatalogPaths.DQIssue.OPENED_BY, CatalogPaths.DQIssue.OPENED_AT, CatalogPaths.DQIssue.RESOLVED_AT)
				.wide("dqIssueText", CatalogPaths.DQIssue.DESCRIPTION, CatalogPaths.DQIssue.RESOLUTION);
		}
		else if (pTable.equals(CatalogPaths.DQ_SCORECARD))
		{
			l.title(CatalogPaths.DQScorecard.NAME, CatalogPaths.DQScorecard.CODE).subtitle(CatalogPaths.DQScorecard.CODE).chips(CatalogPaths.DQScorecard.DQ_STATUS)
				.tab("dataQuality", new DataQualityPane())
				.section("identity", CatalogPaths.DQScorecard.CODE, CatalogPaths.DQScorecard.NAME, CatalogPaths.DQScorecard.OWNER)
				.section("dqScope", CatalogPaths.DQScorecard.ASSETS, CatalogPaths.DQScorecard.GLOSSARY_TERMS, CatalogPaths.DQScorecard.RULES)
				.wide("documentation", CatalogPaths.DQScorecard.DESCRIPTION);
		}
		else if (pTable.equals(CatalogPaths.ASSET_VOLUME_SNAPSHOT))
		{
			l.title(CatalogPaths.AssetVolumeSnapshot.ASSET).subtitle(CatalogPaths.AssetVolumeSnapshot.DAY).chips(CatalogPaths.AssetVolumeSnapshot.ORIGIN, CatalogPaths.AssetVolumeSnapshot.ANOMALY)
				.section("identity", CatalogPaths.AssetVolumeSnapshot.ASSET, CatalogPaths.AssetVolumeSnapshot.DAY, CatalogPaths.AssetVolumeSnapshot.ROW_COUNT,
					CatalogPaths.AssetVolumeSnapshot.LAST_UPDATED_AT, CatalogPaths.AssetVolumeSnapshot.ORIGIN, CatalogPaths.AssetVolumeSnapshot.ANOMALY);
		}
		else if (pTable.equals(CatalogPaths.METADATA_PUSH))
		{
			// active metadata: catalog metadata written back to a platform, after a steward's approval
			final Path[] m = { CatalogPaths.MetadataPush.TITLE, CatalogPaths.MetadataPush.SOURCE };
			l.title(m).subtitle(CatalogPaths.MetadataPush.SOURCE).chips(CatalogPaths.MetadataPush.STATUS, CatalogPaths.MetadataPush.ORIGIN)
				.section("pushWhat", CatalogPaths.MetadataPush.TITLE, CatalogPaths.MetadataPush.SOURCE, CatalogPaths.MetadataPush.ASSET, CatalogPaths.MetadataPush.KINDS,
					CatalogPaths.MetadataPush.ROLE, CatalogPaths.MetadataPush.STATEMENTS)
				.section("pushApproval", CatalogPaths.MetadataPush.STATUS, CatalogPaths.MetadataPush.ORIGIN, CatalogPaths.MetadataPush.AUTOMATION_RULE,
					CatalogPaths.MetadataPush.PREPARED_BY, CatalogPaths.MetadataPush.PREPARED_AT, CatalogPaths.MetadataPush.APPROVED_BY, CatalogPaths.MetadataPush.APPROVED_AT,
					CatalogPaths.MetadataPush.APPLIED_AT)
				.wide("pushSql", CatalogPaths.MetadataPush.SQL_TEXT, CatalogPaths.MetadataPush.RESULT);
		}
		else if (pTable.equals(CatalogPaths.STRUCTURE_CHANGE))
		{
			// 2026-12-03, planned structures: tables and columns designed in the catalog, approved by a second steward, delivered as DDL
			l.title(CatalogPaths.StructureChange.TITLE).subtitle(CatalogPaths.StructureChange.SOURCE).chips(CatalogPaths.StructureChange.STATUS)
				.section("structureWhat", CatalogPaths.StructureChange.TITLE, CatalogPaths.StructureChange.SOURCE).oneLine(CatalogPaths.StructureChange.TITLE)
				// status and who did what are written by the module (Approve, Reject, Mark as delivered): read, never typed
				.facts("structureApproval", CatalogPaths.StructureChange.STATUS, CatalogPaths.StructureChange.PREPARED_BY, CatalogPaths.StructureChange.PREPARED_AT,
					CatalogPaths.StructureChange.APPROVED_BY, CatalogPaths.StructureChange.APPROVED_AT, CatalogPaths.StructureChange.DELIVERED_BY,
					CatalogPaths.StructureChange.DELIVERED_AT).existingOnly()
				.wide("structureReason", CatalogPaths.StructureChange.REASON)
				.tab("structureItems", CatalogForm.related("structureItems", CatalogPaths.STRUCTURE_CHANGE_ITEM, "./change={key}", CatalogForm.STRUCTURE_ITEM_COLUMNS)
					.sort(CatalogPaths.StructureChangeItem.TABLE_NAME, false)
					// 2026-12-03: add a table or a column from the change itself, change (and its one table) already filled;
					// not offered once the change is approved or delivered (its rows are locked)
					.create("form.create.structureTable", com.on.ebx.catalog.ebx.CatalogRights.Right.STEWARD, (current, reader) -> CatalogForm.rowPrefill(current, reader, true))
					.create("form.create.structureColumn", com.on.ebx.catalog.ebx.CatalogRights.Right.STEWARD, (current, reader) -> CatalogForm.rowPrefill(current, reader, false)))
				.tab("structureArtifacts", new StructureArtifactsPane());
		}
		else if (pTable.equals(CatalogPaths.STRUCTURE_CHANGE_ITEM))
		{
			l.title(CatalogPaths.StructureChangeItem.COLUMN_NAME, CatalogPaths.StructureChangeItem.TABLE_NAME).subtitle(CatalogPaths.StructureChangeItem.TABLE_NAME)
				.chips(CatalogPaths.StructureChangeItem.OPERATION, CatalogPaths.StructureChangeItem.DATA_TYPE, CatalogPaths.StructureChangeItem.SENSITIVITY)
				.section("structureWhere", CatalogPaths.StructureChangeItem.CHANGE, CatalogPaths.StructureChangeItem.OPERATION, CatalogPaths.StructureChangeItem.SCHEMA_NAME,
					CatalogPaths.StructureChangeItem.TABLE_NAME, CatalogPaths.StructureChangeItem.COLUMN_NAME, CatalogPaths.StructureChangeItem.POSITION)
				.oneLine(CatalogPaths.StructureChangeItem.SCHEMA_NAME, CatalogPaths.StructureChangeItem.TABLE_NAME, CatalogPaths.StructureChangeItem.COLUMN_NAME)
				.section("structureType", CatalogPaths.StructureChangeItem.DATA_TYPE, CatalogPaths.StructureChangeItem.LENGTH, CatalogPaths.StructureChangeItem.PRECISION,
					CatalogPaths.StructureChangeItem.SCALE, CatalogPaths.StructureChangeItem.NATIVE_TYPE, CatalogPaths.StructureChangeItem.NULLABLE, CatalogPaths.StructureChangeItem.PRIMARY_KEY)
				.oneLine(CatalogPaths.StructureChangeItem.NATIVE_TYPE)
				.section("structureReference", CatalogPaths.StructureChangeItem.REFERENCED_TABLE, CatalogPaths.StructureChangeItem.REFERENCED_COLUMN)
				.oneLine(CatalogPaths.StructureChangeItem.REFERENCED_TABLE, CatalogPaths.StructureChangeItem.REFERENCED_COLUMN)
				.section("documentation", CatalogPaths.StructureChangeItem.BUSINESS_NAME, CatalogPaths.StructureChangeItem.GLOSSARY_TERM, CatalogPaths.StructureChangeItem.SENSITIVITY,
					CatalogPaths.StructureChangeItem.OWNER)
				.oneLine(CatalogPaths.StructureChangeItem.BUSINESS_NAME)
				.wide("structureDescription", CatalogPaths.StructureChangeItem.DESCRIPTION);
		}
		else if (pTable.equals(CatalogPaths.PIPELINE_GATE_CHECK))
		{
			l.title(CatalogPaths.PipelineGateCheck.ASSET).subtitle(CatalogPaths.PipelineGateCheck.CHECKED_AT).chips(CatalogPaths.PipelineGateCheck.VERDICT, CatalogPaths.PipelineGateCheck.MODE)
				.section("identity", CatalogPaths.PipelineGateCheck.ASSET, CatalogPaths.PipelineGateCheck.JOB, CatalogPaths.PipelineGateCheck.CALLER,
					CatalogPaths.PipelineGateCheck.CHECKED_AT, CatalogPaths.PipelineGateCheck.VERDICT, CatalogPaths.PipelineGateCheck.MODE, CatalogPaths.PipelineGateCheck.SCORE)
				.wide("gateReasons", CatalogPaths.PipelineGateCheck.REASONS);
		}
		else if (pTable.equals(CatalogPaths.AUTOMATION_RULE))
		{
			l.title(CatalogPaths.AutomationRule.NAME, CatalogPaths.AutomationRule.CODE).subtitle(CatalogPaths.AutomationRule.CODE).chips(CatalogPaths.AutomationRule.EVENT,
				CatalogPaths.AutomationRule.ACTIVE)
				.section("autoWhen", CatalogPaths.AutomationRule.CODE, CatalogPaths.AutomationRule.NAME, CatalogPaths.AutomationRule.ACTIVE, CatalogPaths.AutomationRule.EVENT,
					CatalogPaths.AutomationRule.OWNER)
				.section("autoIf", CatalogPaths.AutomationRule.IF_SENSITIVITY, CatalogPaths.AutomationRule.IF_GLOSSARY_TERMS, CatalogPaths.AutomationRule.IF_DOMAIN,
					CatalogPaths.AutomationRule.IF_MIN_CRITICALITY)
				.section("autoThen", CatalogPaths.AutomationRule.NOTIFY, CatalogPaths.AutomationRule.NOTIFY_OWNERS, CatalogPaths.AutomationRule.OPEN_TICKET,
					CatalogPaths.AutomationRule.SET_GATE, CatalogPaths.AutomationRule.PREPARE_PUSH, CatalogPaths.AutomationRule.PUSH_ROLE)
				.section("autoStats", CatalogPaths.AutomationRule.FIRE_COUNT, CatalogPaths.AutomationRule.LAST_FIRED_AT)
				.wide("documentation", CatalogPaths.AutomationRule.DESCRIPTION)
				.tab("autoRuns", CatalogForm.related("autoRuns", CatalogPaths.AUTOMATION_RUN, "./rule={key}", CatalogForm.AUTOMATION_RUN_COLUMNS)
					.sort(CatalogPaths.AutomationRun.FIRED_AT, true));
		}
		else if (pTable.equals(CatalogPaths.AUTOMATION_RUN))
		{
			l.title(CatalogPaths.AutomationRun.RULE).subtitle(CatalogPaths.AutomationRun.FIRED_AT).chips(CatalogPaths.AutomationRun.EVENT, CatalogPaths.AutomationRun.OUTCOME)
				.section("identity", CatalogPaths.AutomationRun.RULE, CatalogPaths.AutomationRun.EVENT, CatalogPaths.AutomationRun.FIRED_AT, CatalogPaths.AutomationRun.ASSET,
					CatalogPaths.AutomationRun.COLUMN, CatalogPaths.AutomationRun.SUBJECT, CatalogPaths.AutomationRun.OUTCOME)
				.wide("autoActions", CatalogPaths.AutomationRun.ACTIONS);
		}
		else if (pTable.equals(CatalogPaths.DQ_DIMENSION))
		{
			l.title(CatalogPaths.DQDimension.LABEL, CatalogPaths.DQDimension.CODE).subtitle(CatalogPaths.DQDimension.CODE)
				.section("identity", CatalogPaths.DQDimension.CODE, CatalogPaths.DQDimension.LABEL, CatalogPaths.DQDimension.POSITION)
				.wide("documentation", CatalogPaths.DQDimension.DESCRIPTION)
				.tab("dqOccurrences", CatalogForm.related("dqOccurrences", CatalogPaths.DQ_RULE_OCCURRENCE, "./dimension={key}", CatalogForm.DQ_OCCURRENCE_COLUMNS)
					.sort(CatalogPaths.DQRuleOccurrence.SCORE, false));
		}
		else if (pTable.equals(CatalogPaths.DQ_RULE_RUN))
		{
			l.title(DQRuleRun.RULE_LABEL).subtitle(DQRuleRun.ASSET).chips(DQRuleRun.RULE_TYPE, DQRuleRun.SCORE_STATUS, DQRuleRun.METHOD)
				.section("identity", DQRuleRun.RULE_LABEL, DQRuleRun.OCCURRENCE, DQRuleRun.RULE_TYPE, DQRuleRun.DIMENSION, DQRuleRun.ASSET, DQRuleRun.COLUMN)
				.section("execution", DQRuleRun.EXECUTED_AT, DQRuleRun.METHOD, DQRuleRun.SCORE, DQRuleRun.SCORE_STATUS, DQRuleRun.STATUS, DQRuleRun.RECORDS_EVALUATED, DQRuleRun.RECORDS_FAILED, DQRuleRun.PASS_RATE)
				// the raw keys of the failing records are not printed here; the Data quality tab lists the records the reader may open
				.wide("samples", DQRuleRun.EXECUTION_MESSAGE, DQRuleRun.TRIGGERED_ALERT)
				.tab("runDetails", new DQRunPane());
		}
		return l;
	}

	// ------------------------------------------------------------------ counters of the hero strip

	/**
	 * A figure of the hero strip, -1 when the reader may not have it (the table or a field the filter reads is hidden).
	 * Audit D-09: under the reader's session; second pass of 2026-10-14: exact for record-dependent field rules too (a row
	 * whose filtered field is hidden on it does not count), up to {@link ExplorerReads#EXACT_COUNT_MAX} rows.
	 */
	static int count(final Session pSession, final Adaptation pDataset, final Path pTable, final String pXPath)
	{
		if (pDataset.getSchemaNode().getNode(pTable) == null) return -1;
		final long counted = ExplorerReads.exactCount(pDataset.getTable(pTable), pXPath, pSession);
		return counted < 0 ? -1 : (int) Math.min(Integer.MAX_VALUE, counted);
	}

	/** The text of a count: a dash when the reader may not have it. */
	static String n(final int pCount)
	{
		return pCount < 0 ? "\u2014" : String.valueOf(pCount);
	}

	/** Assets read to describe a source on its form (schemas, domains, columns); a source with more shows its figures followed by +. */
	static final int SOURCE_SAMPLE = 200;

	static String big(final Object pValue)
	{
		if (pValue instanceof Number)
		{
			final long n = ((Number) pValue).longValue();
			return n >= 1000000 ? String.format(Locale.ENGLISH, "%.1fM", n / 1000000d) : n >= 10000 ? String.format(Locale.ENGLISH, "%.1fk", n / 1000d) : String.valueOf(n);
		}
		return "—";
	}

	static List<Stat> stats(final Layout pLayout, final Adaptation pRecord, final Session pSession)
	{
		final List<Stat> out = new ArrayList<Stat>();
		final Adaptation dataset = pRecord.getContainer();
		final String key = FormHtml.quote(pRecord.getOccurrencePrimaryKey().format());
		if ("asset".equals(pLayout.name))
		{
			final int drift = CatalogForm.count(pSession, dataset, CatalogPaths.COLUMN, "./asset=" + key + " and ./driftFlag=true");
			final int open = CatalogForm.count(pSession, dataset, CatalogPaths.ACCESS_REQUEST, "./asset=" + key + " and ./status='PENDING'");
			final int alerts = CatalogForm.count(pSession, dataset, CatalogPaths.ALERT, "./asset=" + key + " and (./status='NEW' or ./status='DISPATCHED' or ./status='SENT')");
			out.add(new Stat(CatalogForm.n(CatalogForm.count(pSession, dataset, CatalogPaths.COLUMN, "./asset=" + key)), "columns", ""));
			out.add(new Stat(CatalogForm.big(FormHtml.value(pRecord, Asset.ROW_COUNT)), "rows", ""));
			out.add(new Stat(CatalogForm.big(FormHtml.value(pRecord, Asset.QUERY_COUNT_30D)), "reads", ""));
			out.add(new Stat(CatalogForm.n(CatalogForm.count(pSession, dataset, CatalogPaths.LINEAGE_EDGE, "./toAsset=" + key + " and ./active=true")), "upstream", ""));
			out.add(new Stat(CatalogForm.n(CatalogForm.count(pSession, dataset, CatalogPaths.LINEAGE_EDGE, "./fromAsset=" + key + " and ./active=true")), "downstream", ""));
			out.add(new Stat(CatalogForm.n(drift), "drift", drift > 0 ? "ftdc-bad" : ""));
			out.add(new Stat(CatalogForm.n(open), "openRequests", open > 0 ? "ftdc-warn" : ""));
			out.add(new Stat(CatalogForm.n(alerts), "openAlerts", alerts > 0 ? "ftdc-warn" : ""));
		}
		else if ("source".equals(pLayout.name))
		{
			final ExplorerReads.Page sample = ExplorerReads.page(dataset.getTable(CatalogPaths.ASSET), "./source=" + key, null, CatalogForm.SOURCE_SAMPLE, pSession);
			final Set<String> domains = new HashSet<String>();
			final Set<String> schemas = new HashSet<String>();
			final List<String> ids = new ArrayList<String>();
			final com.on.ebx.catalog.ebx.FieldAccess access = com.on.ebx.catalog.ebx.FieldAccess.forSession(pSession);
			final List<Path> bySource = CatalogForm.paths(Asset.SOURCE);
			for (final Adaptation a : sample.rows)
			{
				if (!ExplorerReads.conditionVisible(access, a, bySource)) continue; // its source is hidden from the reader on that asset
				if (FormHtml.value(a, Asset.DOMAIN) != null) domains.add(String.valueOf(FormHtml.value(a, Asset.DOMAIN)));
				if (FormHtml.value(a, Asset.SCHEMA_NAME) != null) schemas.add(String.valueOf(FormHtml.value(a, Asset.SCHEMA_NAME)));
				ids.add(a.getOccurrencePrimaryKey().format());
			}
			long columns = 0;
			for (final List<String> chunk : ListWindow.chunks(ids, ListWindow.CHUNK)) columns += Math.max(0, ExplorerReads.exactCount(dataset.getTable(CatalogPaths.COLUMN), ListWindow.anyOf(Column.ASSET, chunk), pSession));
			final String more = sample.total > sample.rows.size() ? "+" : "";
			final int flows = SourcePanes.flows(pRecord.getHome().getRepository(), pRecord, pSession).size();
			out.add(new Stat(CatalogForm.n(CatalogForm.count(pSession, dataset, CatalogPaths.ASSET, "./source=" + key)), "assets", ""));
			out.add(new Stat(schemas.size() + more, "schemas", ""));
			out.add(new Stat(columns + more, "columns", ""));
			out.add(new Stat(domains.size() + more, "domains", ""));
			out.add(new Stat(String.valueOf(flows), "flows", flows == 0 && !FormHtml.text(pRecord, Source.CONNECTOR).trim().isEmpty() ? "ftdc-warn" : ""));
		}
		else if ("column".equals(pLayout.name))
		{
			final int pending = CatalogForm.count(pSession, dataset, CatalogPaths.TAG_SUGGESTION, "./column=" + key + " and ./status='PENDING'");
			final Object nullRate = FormHtml.value(pRecord, Column.LAST_NULL_RATE);
			out.add(new Stat(CatalogForm.n(CatalogForm.count(pSession, dataset, CatalogPaths.PROFILE_SNAPSHOT, "./column=" + key)), "snapshots", ""));
			out.add(new Stat(nullRate instanceof Number ? FormHtml.pct(((Number) nullRate).doubleValue()) : "—", "nullRate", ""));
			out.add(new Stat(CatalogForm.big(FormHtml.value(pRecord, Column.LAST_DISTINCT_COUNT)), "distinct", ""));
			out.add(new Stat(CatalogForm.n(CatalogForm.count(pSession, dataset, CatalogPaths.LINEAGE_EDGE, "(./fromColumn=" + key + " or ./toColumn=" + key + ") and ./active=true")), "edges", ""));
			out.add(new Stat(CatalogForm.n(pending), "pending", pending > 0 ? "ftdc-warn" : ""));
		}
		else if ("domain".equals(pLayout.name))
		{
			out.add(new Stat(CatalogForm.n(CatalogForm.count(pSession, dataset, CatalogPaths.ASSET, "./domain=" + key)), "assets", ""));
			out.add(new Stat(CatalogForm.n(CatalogForm.count(pSession, dataset, CatalogPaths.DATA_PRODUCT, "./domain=" + key)), "products", ""));
			out.add(new Stat(CatalogForm.n(CatalogForm.count(pSession, dataset, CatalogPaths.GLOSSARY_TERM, "./domain=" + key)), "terms", ""));
		}
		else if ("dataproduct".equals(pLayout.name))
		{
			final Object members = FormHtml.value(pRecord, DataProduct.ASSETS);
			final int open = CatalogForm.count(pSession, dataset, CatalogPaths.ACCESS_REQUEST, "./dataProduct=" + key + " and ./status='PENDING'");
			// second pass of 2026-10-14: the members the reader may read, not the length of the list
			final List<String> memberKeys = new ArrayList<String>();
			if (members instanceof List) for (final Object m : (List<?>) members) if (m != null) memberKeys.add(String.valueOf(m));
			out.add(new Stat(String.valueOf(ExplorerReads.byKey(dataset.getTable(CatalogPaths.ASSET), Asset.ASSET_KEY, memberKeys, pSession).size()), "assets", ""));
			out.add(new Stat(CatalogForm.n(CatalogForm.count(pSession, dataset, CatalogPaths.ACCESS_REQUEST, "./dataProduct=" + key)), "requests", ""));
			out.add(new Stat(CatalogForm.n(open), "openRequests", open > 0 ? "ftdc-warn" : ""));
		}
		else if ("job".equals(pLayout.name))
		{
			final int failed = CatalogForm.count(pSession, dataset, CatalogPaths.RUN, "./job=" + key + " and ./status='FAIL'");
			out.add(new Stat(CatalogForm.n(CatalogForm.count(pSession, dataset, CatalogPaths.RUN, "./job=" + key)), "runs", ""));
			out.add(new Stat(CatalogForm.n(failed), "failedRuns", failed > 0 ? "ftdc-bad" : ""));
			out.add(new Stat(CatalogForm.n(CatalogForm.count(pSession, dataset, CatalogPaths.LINEAGE_EDGE, "./job=" + key)), "edges", ""));
		}
		else if ("tag".equals(pLayout.name))
		{
			final int pending = CatalogForm.count(pSession, dataset, CatalogPaths.TAG_SUGGESTION, "./tag=" + key + " and ./status='PENDING'");
			final int columns = CatalogForm.count(pSession, dataset, CatalogPaths.COLUMN, "./tags=" + key);
			out.add(new Stat(CatalogForm.n(columns), "taggedColumns", ""));
			out.add(new Stat(CatalogForm.n(pending), "pending", pending > 0 ? "ftdc-warn" : ""));
		}
		else if ("glossaryterm".equals(pLayout.name))
		{
			out.add(new Stat(CatalogForm.n(CatalogForm.count(pSession, dataset, CatalogPaths.COLUMN, "./glossaryTerm=" + key)), "linkedColumns", ""));
			final int pendingTerms = CatalogForm.count(pSession, dataset, CatalogPaths.TERM_SUGGESTION, "./term=" + key + " and ./status='PENDING'");
			out.add(new Stat(CatalogForm.n(pendingTerms), "pendingTerms", pendingTerms > 0 ? "ftdc-warn" : ""));
		}
		else if ("person".equals(pLayout.name))
		{
			final int pending = CatalogForm.count(pSession, dataset, CatalogPaths.ACCESS_REQUEST, "./approver=" + key + " and ./status='PENDING'");
			final com.orchestranetworks.service.Profile profile = com.on.ebx.catalog.ebx.People.profile(pRecord.getHome().getRepository(), pRecord);
			out.add(new Stat(CatalogForm.n(CatalogForm.count(pSession, dataset, CatalogPaths.ASSET, "./owner=" + key)), "ownedAssets", ""));
			out.add(new Stat(CatalogForm.n(CatalogForm.count(pSession, dataset, CatalogPaths.ASSET, "./steward=" + key)), "stewardedAssets", ""));
			out.add(new Stat(CatalogForm.n(pending), "pendingApprovals", pending > 0 ? "ftdc-warn" : ""));
			// the profile that receives the tasks, or a dash: the governance profile stands in
			out.add(new Stat(profile == null ? "—" : profile.format(), "ebxAccess", profile == null ? "ftdc-warn" : ""));
		}
		return out;
	}

	static Request filtered(final Adaptation pDataset, final Path pTable, final String pXPath, final Session pSession)
	{
		final Request request = ExplorerReads.of(pDataset.getTable(pTable), pSession);
		request.setXPathFilter(pXPath);
		return request;
	}

	// ------------------------------------------------------------------ hero title

	static String title(final Layout pLayout, final Adaptation pRecord, final Locale pLocale)
	{
		if ("lineageedge".equals(pLayout.name))
		{
			return FormHtml.stripTags(FormHtml.display(pRecord, LineageEdge.FROM_ASSET, pLocale)) + CatalogForm.dot(FormHtml.text(pRecord, LineageEdge.FROM_COLUMN), pRecord, LineageEdge.FROM_COLUMN, pLocale)
				+ " → " + FormHtml.stripTags(FormHtml.display(pRecord, LineageEdge.TO_ASSET, pLocale)) + CatalogForm.dot(FormHtml.text(pRecord, LineageEdge.TO_COLUMN), pRecord, LineageEdge.TO_COLUMN, pLocale);
		}
		for (final Path p : pLayout.titles)
		{
			final String v = FormHtml.stripTags(FormHtml.display(pRecord, p, pLocale));
			if (!v.trim().isEmpty()) return v;
		}
		return FormHtml.label(pRecord, pLocale);
	}

	static String dot(final String pColumnId, final Adaptation pRecord, final Path pPath, final Locale pLocale)
	{
		if (pColumnId.isEmpty()) return "";
		final Adaptation column = FormHtml.linked(pRecord, pPath);
		return "." + (column == null ? pColumnId : FormHtml.text(column, Column.NAME));
	}

	static String subtitle(final Layout pLayout, final Adaptation pRecord, final Locale pLocale)
	{
		final StringBuilder sb = new StringBuilder();
		for (final Path p : pLayout.subtitles)
		{
			final String v = FormHtml.display(pRecord, p, pLocale);
			if (v.trim().isEmpty()) continue;
			if (sb.length() > 0) sb.append(" · ");
			sb.append(v);
		}
		return sb.toString();
	}

	// ------------------------------------------------------------------ overview pane

	static final class OverviewPane implements UIFormPane
	{
		final Layout layout;

		OverviewPane(final Layout pLayout)
		{
			this.layout = pLayout;
		}

		@Override
		public void writePane(final UIFormPaneWriter pWriter, final UIFormContext pContext)
		{
			FormHtml.head(pWriter, pContext);
			final Locale locale = pContext.getLocale();
			final Adaptation record = pContext.getCurrentRecord();
			final boolean existing = record != null && !pContext.isCreatingRecord();
			if (!existing && pContext.getCurrentTable() != null)
			{
				FormHtml.contextualReturn(pWriter, pContext.getSession(), pContext.getCurrentTable().getTablePath().format() + FormHtml.NEW_ORIGIN, null);
			}
			if (existing)
			{
				FormHtml.contextualReturn(pWriter, pContext.getSession(), record);
				// 2026-11-26: opening an asset is a page view (one per person, asset and day), read by usage analytics
				if (CatalogPaths.ASSET.equals(pContext.getCurrentTable().getTablePath()))
				{
					com.on.ebx.catalog.ebx.UsageEvents.recordView(record, pContext.getSession());
				}
				final Object idValue = FormHtml.value(record, CatalogForm.ID);
				pWriter.add("<div class=\"ftdc-hero ftdc-hero-").add(this.layout.name).add("\"><div class=\"ftdc-hero-main\"><span class=\"ftdc-kind\">")
					.add(FormHtml.esc(pContext.getCurrentTable().getTableNode().getLabel(locale))).add(idValue instanceof Number ? " #" + idValue : "").add("</span><h2>")
					.add(FormHtml.esc(CatalogForm.title(this.layout, record, locale))).add("</h2>");
				final String subtitle = CatalogForm.subtitle(this.layout, record, locale);
				if (!subtitle.isEmpty()) pWriter.add("<div class=\"ftdc-sub\">").add(subtitle).add("</div>");
				pWriter.add("<div class=\"ftdc-hero-chips\">");
				for (final Path chip : this.layout.chips) pWriter.add(CatalogForm.chip(record, chip, locale));
				pWriter.add("</div></div><div class=\"ftdc-hero-right\">");
				if (this.layout.score != null && FormHtml.value(record, this.layout.score) instanceof Number)
				{
					pWriter.add(FormHtml.trustBadge(((Number) FormHtml.value(record, this.layout.score)).intValue(), Messages.get(CatalogForm.class, locale, "form.trust")));
				}
				final String url = FormHtml.text(record, Path.parse("./url"));
				if (!url.isEmpty() && (url.startsWith("http://") || url.startsWith("https://")))
				{
					pWriter.add("<a class=\"ftdc-btn ftdc-btn-light\" target=\"_blank\" rel=\"noopener\" href=\"").add(FormHtml.esc(url)).add("\">").add(FormHtml.esc(Messages.get(CatalogForm.class, locale, "form.openInTool"))).add(" &#8599;</a>");
				}
				pWriter.add("</div></div>");
				final List<Stat> stats = CatalogForm.stats(this.layout, record, pContext.getSession());
				if (!stats.isEmpty())
				{
					pWriter.add("<div class=\"ftdc-stats\">");
					for (final Stat s : stats)
					{
						pWriter.add("<div class=\"").add(s.cls).add("\"><b>").add(FormHtml.esc(s.value)).add("</b><span>").add(FormHtml.esc(Messages.get(CatalogForm.class, locale, "form.stat." + s.labelKey))).add("</span></div>");
					}
					pWriter.add("</div>");
				}
				if (this.layout.evidence != null)
				{
					this.layout.evidence.writePane(pWriter, pContext);
				}
			}
			if (pContext.getCurrentTable().getTablePath().equals(CatalogPaths.PROCESS_WORKFLOW))
			{
				CatalogForm.processAbout(pWriter, existing ? record : null, locale);
			}
			if (existing && this.layout.readOnlyRecord())
			{
				// the form keeps its Save button: say once that it has nothing to save here. A layout with no
				// sentence of its own writes none (a missing key answers the key itself).
				final String key = "form.readOnly." + this.layout.name;
				final String note = Messages.get(CatalogForm.class, locale, key);
				if (!note.equals(key)) pWriter.add("<p class=\"ftdc-ro-note\">").add(FormHtml.esc(note)).add("</p>");
			}
			// the panels: native form rows, grouped
			final SchemaNode root = pContext.getCurrentTable().getTableOccurrenceRootNode();
			final Set<String> covered = new HashSet<String>();
			final SessionPermissions permissions = CatalogForm.permissions(pContext);
			final RawValues.Reader rawReader = RawValues.readerOf(pContext.getSession());
			pWriter.add("<div class=\"ftdc-grid\">");
			for (final Section section : this.layout.sections)
			{
				final List<Path> present = new ArrayList<Path>();
				for (final Path p : section.paths)
				{
					final SchemaNode node = root.getNode(p);
					if (node == null || node.isAssociationNode()) continue;
					covered.add(p.format());
					// audit D2-02: values of the source are drawn for STEWARD and above only (covered, so "Other" does not catch them)
					if (RawValues.isRawValue(p) && !rawReader.mayReadValues()) continue;
					present.add(p);
				}
				if (present.isEmpty() || section.existingOnly && !existing) continue;
				final String title = Messages.get(CatalogForm.class, locale, "form.section." + section.key);
				// a record being created is typed in through the editors, whatever the layout asks for
				if (section.asText && existing && permissions != null)
				{
					CatalogForm.textPanel(pWriter, record, permissions, title, present, section.wide, locale);
					continue;
				}
				CatalogForm.panel(pWriter, pContext, title, present, section.wide, section.readOnly && existing, section.oneLine);
			}
			// whatever the layout did not name (a model change never hides a field)
			final List<Path> rest = new ArrayList<Path>();
			for (final SchemaNode child : root.getNodeChildren())
			{
				final Path p = Path.SELF.add(child.getPathInAdaptation().getLastStep());
				if (child.isAssociationNode() || covered.contains(p.format())) continue;
				if (RawValues.isRawValue(p) && !rawReader.mayReadValues()) continue;
				if (p.equals(CatalogForm.ID) && (record == null ? !this.layout.name.equals("source") : FormHtml.value(record, CatalogForm.ID) instanceof Number)) continue;
				rest.add(p);
			}
			if (!rest.isEmpty())
			{
				CatalogForm.panel(pWriter, pContext, Messages.get(CatalogForm.class, locale, "form.section.other"), rest, true, existing && this.layout.readOnlyRecord());
			}
			pWriter.add("</div>");
		}
	}

	static void panel(final UIFormPaneWriter pWriter, final UIFormContext pContext, final String pTitle, final List<Path> pPaths, final boolean pWide)
	{
		CatalogForm.panel(pWriter, pContext, pTitle, pPaths, pWide, false);
	}

	static void panel(final UIFormPaneWriter pWriter, final UIFormContext pContext, final String pTitle, final List<Path> pPaths, final boolean pWide, final boolean pReadOnly)
	{
		CatalogForm.panel(pWriter, pContext, pTitle, pPaths, pWide, pReadOnly, java.util.Collections.<String> emptySet());
	}

	static void panel(final UIFormPaneWriter pWriter, final UIFormContext pContext, final String pTitle, final List<Path> pPaths, final boolean pWide, final boolean pReadOnly,
		final Set<String> pOneLine)
	{
		pWriter.add("<section class=\"ftdc-panel ftdc-native").add(pWide ? " ftdc-span" : "").add("\"><header><h3>").add(FormHtml.esc(pTitle)).add("</h3></header>");
		pWriter.startTableFormRow();
		for (final Path p : pPaths)
		{
			if (!pReadOnly && pOneLine.contains(p.format()))
			{
				// newBestMatching gives a long string a widget that is not a UITextBox: ask for the text box itself
				final UITextBox widget = pWriter.newTextBox(p);
				widget.setMultiLine(false);
				pWriter.addFormRow(pWriter.newFormRow(p), widget);
				continue;
			}
			if (!pReadOnly)
			{
				pWriter.addFormRow(p);
				continue;
			}
			// a disabled editor displays the value and submits nothing, so a save cannot overwrite it
			final UIWidget widget = pWriter.newBestMatching(p);
			widget.setEditorDisabled(true);
			pWriter.addFormRow(pWriter.newFormRow(p), widget);
		}
		pWriter.endTableFormRow();
		pWriter.add("</section>");
	}

	/**
	 * A panel nothing edits: every value read through the schema (enumeration label, link to the linked
	 * record, formatted date, check mark for a boolean) and written as text, not as a disabled editor —
	 * a title of 255 characters and a message of 4000 wrap instead of being cut by an input, and the
	 * line breaks of the message survive. {@code pStacked} puts each value under its label, over the
	 * whole width; otherwise labels and values sit in two columns. An empty value reads as a dash.
	 */
	static void textPanel(final UIFormPaneWriter pWriter, final Adaptation pRecord, final SessionPermissions pPermissions, final String pTitle, final List<Path> pPaths,
		final boolean pStacked, final Locale pLocale)
	{
		// a native form row applies the user's read rights on its own; written as text, the field is
		// filtered here instead — a field hidden from this user is not written at all, nor is a panel
		// where nothing is left to show
		final List<Path> visible = new ArrayList<Path>();
		for (final Path p : pPaths)
		{
			final SchemaNode node = pRecord.getSchemaNode().getNode(p);
			if (node != null && !CatalogForm.hidden(pPermissions, node, pRecord)) visible.add(p);
		}
		if (visible.isEmpty()) return;
		pWriter.add("<section class=\"ftdc-panel ftdc-ro").add(pStacked ? " ftdc-span ftdc-ro-stack" : "").add("\"><header><h3>").add(FormHtml.esc(pTitle)).add("</h3></header><dl>");
		for (final Path p : visible)
		{
			final String value = FormHtml.display(pRecord, p, pLocale);
			pWriter.add("<dt>").add(FormHtml.esc(pRecord.getSchemaNode().getNode(p).getLabel(pLocale))).add("</dt>");
			if (value.trim().isEmpty()) pWriter.add("<dd class=\"ftdc-ro-empty\">&#8212;</dd>");
			else pWriter.add("<dd>").add(value).add("</dd>");
		}
		pWriter.add("</dl></section>");
	}

	/** The permissions of the session, or null when they cannot be read (the native rows then apply them). */
	/**
	 * A chip of the hero. 2026-12-01: the dimension of a quality rule or of a rule template is named as the Data quality tab names it
	 * ({@link DataQualityPane#dimensionOf}: the bundles for a shipped dimension, in the reader's language), not by the stored label of the
	 * dimension record, which is the English one it was shipped with.
	 */
	static String chip(final Adaptation pRecord, final Path pPath, final Locale pLocale)
	{
		if (pRecord != null && CatalogPaths.DQRuleOccurrence.DIMENSION.equals(pPath) && CatalogForm.hasDimension(pRecord.getContainerTable().getTablePath()))
		{
			final String code = FormHtml.str(pRecord, pPath);
			if (code == null) return "";
			DQText.set(pLocale);
			try
			{
				return FormHtml.chip("ftdc-v-dimension-" + code.toLowerCase(Locale.ENGLISH).replaceAll("[^a-z0-9]", "_"), DataQualityPane.dimensionOf(pRecord, null));
			}
			finally
			{
				DQText.clear();
			}
		}
		return FormHtml.enumChip(pRecord, pPath, pLocale);
	}

	/** The tables whose {@code dimension} field points to a data quality dimension. */
	static boolean hasDimension(final Path pTable)
	{
		return CatalogPaths.DQ_RULE_OCCURRENCE.equals(pTable) || CatalogPaths.DQ_RULE_TEMPLATE.equals(pTable);
	}

	static SessionPermissions permissions(final UIFormContext pContext)
	{
		try
		{
			final Session session = pContext.getSession();
			return session == null ? null : session.getPermissions();
		}
		catch (final RuntimeException ex)
		{
			return null;
		}
	}

	/** True when this user may not read the field — and when the answer cannot be obtained (fail closed). */
	static boolean hidden(final SessionPermissions pPermissions, final SchemaNode pNode, final Adaptation pRecord)
	{
		try
		{
			final AccessPermission permission = pPermissions.getNodeAccessPermission(pNode, pRecord);
			return permission == null || permission.isHidden();
		}
		catch (final RuntimeException ex)
		{
			return true;
		}
	}

	/**
	 * Lot 24, on a process workflow row: when the process runs, what the shipped workflow does and what a
	 * replacement must do, then how this row behaves (shipped and read-only, or the administrator's own).
	 */
	static void processAbout(final UIFormPaneWriter pWriter, final Adaptation pRecord, final Locale pLocale)
	{
		final String process = pRecord == null ? null : FormHtml.str(pRecord, CatalogPaths.ProcessWorkflow.PROCESS);
		final boolean shipped = pRecord != null && Boolean.TRUE.equals(FormHtml.value(pRecord, CatalogPaths.ProcessWorkflow.SHIPPED));
		pWriter.add("<section class=\"ftdc-about").add(shipped ? " ftdc-about-shipped" : "").add("\"><h3>")
			.add(FormHtml.esc(Messages.get(CatalogForm.class, pLocale, "process.about.title"))).add("</h3>");
		if (process != null)
		{
			pWriter.add("<dl>");
			for (final String part : new String[] { "when", "shipped", "replacement" })
			{
				pWriter.add("<dt>").add(FormHtml.esc(Messages.get(CatalogForm.class, pLocale, "process.about." + part))).add("</dt><dd>")
					.add(FormHtml.esc(Messages.get(CatalogForm.class, pLocale, "process." + process + "." + part))).add("</dd>");
			}
			pWriter.add("</dl>");
		}
		final String note = process == null ? "process.about.newRow" : shipped ? "process.about.shippedRow" : "process.about.customRow";
		pWriter.add("<p class=\"ftdc-about-note\">").add(FormHtml.esc(Messages.get(CatalogForm.class, pLocale, note))).add("</p></section>");
	}

	/** Null-rate sparkline of the last 30 profiles, above the history table of a column. */
	static final class SparklinePane implements UIFormPane
	{
		@Override
		public void writePane(final UIFormPaneWriter pWriter, final UIFormContext pContext)
		{
			pWriter.add(ThemeTokens.style(pContext)); // audit D-26: the colours of the perspective that displays the screen
			final Adaptation column = pContext.getCurrentRecord();
			if (column == null) return;
			final String svg = FormHtml.sparkline(FormHtml.history(column.getContainer(), column.getOccurrencePrimaryKey().format(), 30, pContext.getSession()), pContext.getLocale());
			if (!svg.isEmpty()) pWriter.add("<div class=\"ftdc-spark-box\">").add(svg).add("</div>");
		}
	}

	static List<Path> paths(final Path... pPaths)
	{
		return Arrays.asList(pPaths);
	}
}
