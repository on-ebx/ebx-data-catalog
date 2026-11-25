package com.on.ebx.catalog.core;

import com.orchestranetworks.schema.Path;

/** Paths of the {@code DataCatalog.xsd} model. Keep in step with data-catalog-module/build_xsd.py. */
public final class CatalogPaths
{
	private CatalogPaths()
	{
	}

	public static final String MODEL_PATH = "/WEB-INF/ebx/schemas/DataCatalog.xsd";
	/** The EBX module that packages DataCatalog.xsd (module.xml/name); the startup hook passes the real name. */
	public static final String MODULE_NAME = "ebx-data-catalog";
	/**
	 * Where the catalog lives: {@code -Debx.catalog.dataspace} / {@code -Debx.catalog.dataset}, default
	 * {@code DataCatalog}. Change them on an instance that already has a dataspace or dataset of that name
	 * for something else. ebx-connectors reads the same JVM properties to find the catalog.
	 */
	public static final String DATASPACE = CatalogPaths.key("ebx.catalog.dataspace");
	public static final String DATASET = CatalogPaths.key("ebx.catalog.dataset");

	/**
	 * What {@code GET /rest/v1/openlineage} announces to an emitter (ebx-connectors) that must tell this
	 * catalog from any other OpenLineage endpoint. Raise the version when a feature changes meaning; add a
	 * feature name when the catalog learns to take something new.
	 */
	public static final int CONTRACT_VERSION = 1;
	/**
	 * {@code naturalKeys} (audit D-07): Asset, Column, LineageEdge and Alert are keyed by strings ({@code source:qualifiedName},
	 * {@code assetKey.name}, {@code from>to}, {@code kind|subject|occurrence}), ProfileSnapshot by (column, profileDate) and
	 * TagSuggestion by (column, tag); there is no integer {@code id} on them any more.
	 */
	public static final String[] FEATURES = { "runEvents", "jobEvents", "sources", "naturalKeys" };

	private static String key(final String pProperty)
	{
		final String value = System.getProperty(pProperty);
		return value == null || value.trim().isEmpty() ? "DataCatalog" : value.trim();
	}

	public static final Path DOMAIN = Path.parse("/root/Domain");
	public static final Path TAG = Path.parse("/root/Tag");
	public static final Path POLICY = Path.parse("/root/Policy");
	public static final Path CUSTOM_ATTRIBUTE_DEFINITION = Path.parse("/root/CustomAttributeDefinition");
	public static final Path GLOSSARY_TERM = Path.parse("/root/GlossaryTerm");
	public static final Path SOURCE = Path.parse("/root/Source");
	public static final Path ASSET = Path.parse("/root/Asset");
	public static final Path COLUMN = Path.parse("/root/Column");
	public static final Path JOB = Path.parse("/root/Job");
	public static final Path RUN = Path.parse("/root/Run");
	public static final Path LINEAGE_EDGE = Path.parse("/root/LineageEdge");
	public static final Path PROFILE_SNAPSHOT = Path.parse("/root/ProfileSnapshot");
	public static final Path TAG_SUGGESTION = Path.parse("/root/TagSuggestion");
	public static final Path TERM_SUGGESTION = Path.parse("/root/TermSuggestion");
	public static final Path DATA_PRODUCT = Path.parse("/root/DataProduct");
	public static final Path ACCESS_REQUEST = Path.parse("/root/AccessRequest");
	public static final Path ALERT = Path.parse("/root/Alert");
	public static final Path COLUMN_SAMPLE = Path.parse("/root/ColumnSample");
	public static final Path TAGGING_SETTINGS = Path.parse("/root/TaggingSettings");
	public static final Path PERSON = Path.parse("/root/Person");
	public static final Path GOVERNANCE_SETTINGS = Path.parse("/root/GovernanceSettings");
	public static final Path PROCESS_WORKFLOW = Path.parse("/root/ProcessWorkflow");
	public static final Path FAVORITE = Path.parse("/root/Favorite");

	/** Per-user shortcuts to a source or an asset (see {@code Favorites}). */
	public static final class Favorite
	{
		public static final Path USER_LOGIN = Path.parse("./userLogin");
		public static final Path TARGET_TYPE = Path.parse("./targetType");
		public static final Path TARGET_KEY = Path.parse("./targetKey");
		public static final Path CREATED_AT = Path.parse("./createdAt");
	}

	/** Wave 10: the background tasks of the module, kept across restarts (see {@code CatalogJobs}); written by the module only. */
	public static final Path BACKGROUND_TASK = Path.parse("/root/BackgroundTask");

	public static final class BackgroundTask
	{
		public static final Path ID = Path.parse("./id");
		public static final Path KIND = Path.parse("./kind");
		public static final Path STATE = Path.parse("./state");
		public static final Path TARGET = Path.parse("./target");
		public static final Path LAUNCHED_BY = Path.parse("./launchedBy");
		public static final Path CREATED_AT = Path.parse("./createdAt");
		public static final Path STARTED_AT = Path.parse("./startedAt");
		public static final Path FINISHED_AT = Path.parse("./finishedAt");
		public static final Path DONE = Path.parse("./done");
		public static final Path TOTAL = Path.parse("./total");
		public static final Path MESSAGE = Path.parse("./message");
	}

	/** Audit D-09: role of the directory -> right on the module's entry points (see {@code CatalogRights}); EBX administrators only. */
	public static final Path ACCESS_RIGHT = Path.parse("/root/AccessRight");

	public static final class AccessRight
	{
		public static final Path PROFILE = Path.parse("./profile");
		public static final Path RIGHT = Path.parse("./right");
		public static final Path COMMENT = Path.parse("./comment");
	}

	/** Lot 25: publishing a data product as a whole. */
	public static final Path OUTPUT_PORT = Path.parse("/root/OutputPort");
	public static final Path PRODUCT_FIELD = Path.parse("/root/ProductField");

	/** Lot 17: data owners, stewards and experts, with or without an EBX account. */
	public static final class Person
	{
		public static final Path CODE = Path.parse("./code");
		public static final Path DISPLAY_NAME = Path.parse("./displayName");
		public static final Path KIND = Path.parse("./kind");
		public static final Path EMAIL = Path.parse("./email");
		public static final Path ORGANISATION = Path.parse("./organisation");
		public static final Path EBX_PROFILE = Path.parse("./ebxProfile");
		public static final Path ACTIVE = Path.parse("./active");
		public static final Path NOTES = Path.parse("./notes");
	}

	public static final class GovernanceSettings
	{
		/** The one record the workflows read. */
		public static final String DEFAULT_CODE = "DEFAULT";
		public static final Path CODE = Path.parse("./code");
		public static final Path FALLBACK_PROFILE = Path.parse("./fallbackProfile");
		public static final Path NOTIFY_EXTERNAL = Path.parse("./notifyExternal");
		public static final Path EXTERNAL_APPROVAL_LINKS = Path.parse("./externalApprovalLinks");
		public static final Path LINK_VALIDITY_DAYS = Path.parse("./linkValidityDays");
		public static final Path PUBLIC_BASE_URL = Path.parse("./publicBaseUrl");
		public static final Path LINK_SECRET = Path.parse("./linkSecret");
	}

	public static final class TaggingSettings
	{
		/** The one record the tagging engine reads. */
		public static final String DEFAULT_CODE = "DEFAULT";
		public static final Path CODE = Path.parse("./code");
		public static final Path LLM_ENABLED = Path.parse("./llmEnabled");
		public static final Path LLM_CONNECTOR = Path.parse("./llmConnector");
		public static final Path SAMPLE_VALUES = Path.parse("./sampleValues");
		public static final Path MAX_VALUES = Path.parse("./maxValues");
		public static final Path BATCH_SIZE = Path.parse("./batchSize");
		public static final Path MIN_CONFIDENCE = Path.parse("./minConfidence");
	}

	public static final class ColumnSample
	{
		public static final Path ID = Path.parse("./id");
		public static final Path COLUMN_KEY = Path.parse("./columnKey");
		public static final Path COLUMN = Path.parse("./column");
		public static final Path ASSET = Path.parse("./asset");
		public static final Path SAMPLED_AT = Path.parse("./sampledAt");
		public static final Path SAMPLE_SIZE = Path.parse("./sampleSize");
		public static final Path VALUES = Path.parse("./values");
		public static final Path PROCESSED = Path.parse("./processed");
		public static final Path SUMMARY = Path.parse("./summary");
	}

	public static final class GlossaryTerm
	{
		public static final Path CODE = Path.parse("./code");
		public static final Path LABEL = Path.parse("./label");
		public static final Path DEFINITION = Path.parse("./definition");
		public static final Path SYNONYMS = Path.parse("./synonyms");
		public static final Path DOMAIN = Path.parse("./domain");
		public static final Path STATUS = Path.parse("./status");
		/** 2026-09-30: the tags every column linked to the term gets. */
		public static final Path TAGS = Path.parse("./tags");
		/** 2026-11-03: IRI of the ontology concept the term means (OntologyLookup reads it when the ontology is installed). */
		public static final Path CONCEPT = Path.parse("./concept");
	}

	/** 2026-09-30: a glossary term proposed for a column, decided by a person. */
	public static final class TermSuggestion
	{
		public static final Path ID = Path.parse("./id");
		public static final Path COLUMN = Path.parse("./column");
		public static final Path TERM = Path.parse("./term");
		public static final Path ORIGIN = Path.parse("./origin");
		public static final Path CONFIDENCE = Path.parse("./confidence");
		public static final Path EVIDENCE = Path.parse("./evidence");
		public static final Path STATUS = Path.parse("./status");
		public static final Path SUGGESTED_AT = Path.parse("./suggestedAt");
		public static final Path DECIDED_BY = Path.parse("./decidedBy");
		public static final Path DECIDED_AT = Path.parse("./decidedAt");
		public static final Path DECISION_COMMENT = Path.parse("./decisionComment");
	}

	public static final class Alert
	{
		/** Primary key (audit D-07): kind|subject|occurrence, built by {@link CatalogKeys#alertKey}. */
		public static final Path ALERT_KEY = Path.parse("./alertKey");
		public static final Path KIND = Path.parse("./kind");
		public static final Path SEVERITY = Path.parse("./severity");
		public static final Path ASSET = Path.parse("./asset");
		public static final Path COLUMN = Path.parse("./column");
		/** Lot 26: set on a {@code SLA} alert, which names a port rather than an asset. */
		public static final Path OUTPUT_PORT = Path.parse("./outputPort");
		public static final Path TITLE = Path.parse("./title");
		public static final Path MESSAGE = Path.parse("./message");
		/** L7c: title and message rendered as plain text, what the dispatch mapping sends. */
		public static final Path TITLE_TEXT = Path.parse("./titleText");
		public static final Path MESSAGE_TEXT = Path.parse("./messageText");
		public static final Path RECIPIENTS = Path.parse("./recipients");
		public static final Path STATUS = Path.parse("./status");
		public static final Path CREATED_AT = Path.parse("./createdAt");
		public static final Path SENT_AT = Path.parse("./sentAt");
		public static final Path ACKNOWLEDGED_BY = Path.parse("./acknowledgedBy");
		public static final Path ACKNOWLEDGED_AT = Path.parse("./acknowledgedAt");
		public static final Path WORKFLOW_INSTANCE = Path.parse("./workflowInstance");
	}

	public static final class Domain
	{
		public static final Path CODE = Path.parse("./code");
		public static final Path LABEL = Path.parse("./label");
		public static final Path DESCRIPTION = Path.parse("./description");
		public static final Path OWNER = Path.parse("./owner");
		public static final Path STEWARD = Path.parse("./steward");
		public static final Path DISPLAY_ORDER = Path.parse("./displayOrder");
	}

	public static final class Tag
	{
		public static final Path CODE = Path.parse("./code");
		public static final Path LABEL = Path.parse("./label");
		public static final Path FAMILY = Path.parse("./family");
		public static final Path SENSITIVITY = Path.parse("./sensitivity");
		public static final Path DESCRIPTION = Path.parse("./description");
		public static final Path DETECTION_PATTERN = Path.parse("./detectionPattern");
		public static final Path DETECTION_THRESHOLD = Path.parse("./detectionThreshold");
		public static final Path DICTIONARY_CONFIG = Path.parse("./dictionaryConfig");
		public static final Path NAME_HINTS = Path.parse("./nameHints");
		public static final Path DATA_TYPES = Path.parse("./dataTypes");
		public static final Path PEOPLE_ONLY = Path.parse("./peopleOnly");
		public static final Path AUTO_APPLY = Path.parse("./autoApply");
		public static final Path ACTIVE = Path.parse("./active");
	}

	public static final class Source
	{
		public static final Path ID = Path.parse("./id");
		public static final Path LABEL = Path.parse("./label");
		public static final Path PLATFORM = Path.parse("./platform");
		public static final Path ENVIRONMENT = Path.parse("./environment");
		public static final Path CONNECTOR = Path.parse("./connector");
		public static final Path SCHEMA_FILTER = Path.parse("./schemaFilter");
		public static final Path LINEAGE_NAMESPACE = Path.parse("./lineageNamespace");
		public static final Path DESCRIPTION = Path.parse("./description");
		public static final Path GRANT_SQL = Path.parse("./grantSql");
		public static final Path REVOKE_SQL = Path.parse("./revokeSql");
		public static final Path LAST_SCAN_AT = Path.parse("./lastScanAt");
		public static final Path LAST_SCAN_STATUS = Path.parse("./lastScanStatus");
		public static final Path LAST_SCAN_MESSAGE = Path.parse("./lastScanMessage");
		public static final Path ACTIVE = Path.parse("./active");
	}

	/** Primary key (audit D-07): {@link Asset#ASSET_KEY}. */
	public static final class Asset
	{
		public static final Path SOURCE = Path.parse("./source");
		/** 2026-11-03: IRI of the ontology class whose instances the asset holds. */
		public static final Path CONCEPT = Path.parse("./concept");
		public static final Path KIND = Path.parse("./kind");
		public static final Path SCHEMA_NAME = Path.parse("./schemaName");
		public static final Path PHYSICAL_NAME = Path.parse("./physicalName");
		public static final Path QUALIFIED_NAME = Path.parse("./qualifiedName");
		public static final Path ASSET_KEY = Path.parse("./assetKey");
		public static final Path BUSINESS_NAME = Path.parse("./businessName");
		public static final Path DESCRIPTION = Path.parse("./description");
		public static final Path DOMAIN = Path.parse("./domain");
		public static final Path OWNER = Path.parse("./owner");
		public static final Path STEWARD = Path.parse("./steward");
		public static final Path TECHNICAL_EXPERT = Path.parse("./technicalExpert");
		public static final Path REFRESH_FREQUENCY = Path.parse("./refreshFrequency");
		public static final Path SLA_DESCRIPTION = Path.parse("./slaDescription");
		public static final Path LAST_REFRESHED_AT = Path.parse("./lastRefreshedAt");
		public static final Path ROW_COUNT = Path.parse("./rowCount");
		public static final Path QUERY_COUNT_30D = Path.parse("./queryCount30d");
		public static final Path TRUST_SCORE = Path.parse("./trustScore");
		public static final Path SENSITIVITY = Path.parse("./sensitivity");
		public static final Path TAGS = Path.parse("./tags");
		public static final Path STATUS = Path.parse("./status");
		public static final Path URL = Path.parse("./url");
		public static final Path TAG_REVIEW_INSTANCE = Path.parse("./tagReviewInstance");
		public static final Path TAG_REVIEW_OPENED_AT = Path.parse("./tagReviewOpenedAt");
		/** (2026-10-17) true when the last scan re-read ALL the columns of the asset. */
		public static final Path COLUMNS_COMPLETE = Path.parse("./columnsComplete");
		/** (2026-10-17) the time of the scan that wrote the asset's columns. */
		public static final Path COLUMNS_SCANNED_AT = Path.parse("./columnsScannedAt");
		public static final Path FIRST_SEEN = Path.parse("./firstSeen");
		public static final Path LAST_SEEN = Path.parse("./lastSeen");
	}

	/** Primary key (audit D-07): {@link Column#COLUMN_KEY}. */
	public static final class Column
	{
		public static final Path ASSET = Path.parse("./asset");
		public static final Path NAME = Path.parse("./name");
		public static final Path COLUMN_KEY = Path.parse("./columnKey");
		public static final Path POSITION = Path.parse("./position");
		public static final Path DATA_TYPE = Path.parse("./dataType");
		public static final Path NATIVE_TYPE = Path.parse("./nativeType");
		public static final Path EXPRESSION = Path.parse("./expression");
		public static final Path PREVIOUS_DATA_TYPE = Path.parse("./previousDataType");
		public static final Path DATA_TYPE_CHANGED_AT = Path.parse("./dataTypeChangedAt");
		public static final Path NULLABLE = Path.parse("./nullable");
		public static final Path PRIMARY_KEY = Path.parse("./primaryKey");
		public static final Path BUSINESS_NAME = Path.parse("./businessName");
		public static final Path DESCRIPTION = Path.parse("./description");
		public static final Path GLOSSARY_TERM = Path.parse("./glossaryTerm");
		public static final Path SENSITIVITY = Path.parse("./sensitivity");
		public static final Path TAGS = Path.parse("./tags");
		public static final Path LAST_PROFILED_AT = Path.parse("./lastProfiledAt");
		public static final Path LAST_NULL_RATE = Path.parse("./lastNullRate");
		public static final Path LAST_DISTINCT_COUNT = Path.parse("./lastDistinctCount");
		public static final Path DRIFT_FLAG = Path.parse("./driftFlag");
		public static final Path DRIFT_REASON = Path.parse("./driftReason");
		public static final Path STATUS = Path.parse("./status");
		/** (2026-10-17) set when a complete scan of the asset no longer returned the column; empty = present. */
		public static final Path GONE_SINCE = Path.parse("./goneSince");
		public static final Path FIRST_SEEN = Path.parse("./firstSeen");
		public static final Path LAST_SEEN = Path.parse("./lastSeen");
	}

	public static final class Job
	{
		public static final Path ID = Path.parse("./id");
		public static final Path NAMESPACE = Path.parse("./namespace");
		public static final Path NAME = Path.parse("./name");
		public static final Path ORCHESTRATOR = Path.parse("./orchestrator");
		public static final Path ASSET = Path.parse("./asset");
		public static final Path LAST_RUN_AT = Path.parse("./lastRunAt");
		public static final Path LAST_RUN_STATUS = Path.parse("./lastRunStatus");
		/** Lot 25: "mapping:&lt;id&gt;" or "publication:&lt;product&gt;", from the run facet ebx_connectors. */
		public static final Path EXTERNAL_ID = Path.parse("./externalId");
	}

	public static final class Run
	{
		public static final Path ID = Path.parse("./id");
		public static final Path JOB = Path.parse("./job");
		public static final Path EXTERNAL_RUN_ID = Path.parse("./externalRunId");
		public static final Path STARTED_AT = Path.parse("./startedAt");
		public static final Path ENDED_AT = Path.parse("./endedAt");
		public static final Path STATUS = Path.parse("./status");
		public static final Path PRODUCER = Path.parse("./producer");
		public static final Path MESSAGE = Path.parse("./message");
	}

	/** Primary key (audit D-07): {@link LineageEdge#EDGE_KEY}. */
	public static final class LineageEdge
	{
		public static final Path EDGE_KEY = Path.parse("./edgeKey");
		public static final Path FROM_ASSET = Path.parse("./fromAsset");
		public static final Path FROM_COLUMN = Path.parse("./fromColumn");
		public static final Path TO_ASSET = Path.parse("./toAsset");
		public static final Path TO_COLUMN = Path.parse("./toColumn");
		public static final Path JOB = Path.parse("./job");
		public static final Path RUN = Path.parse("./run");
		public static final Path TRANSFORMATION_TYPE = Path.parse("./transformationType");
		public static final Path TRANSFORMATION = Path.parse("./transformation");
		public static final Path ORIGIN = Path.parse("./origin");
		public static final Path CONFIDENCE = Path.parse("./confidence");
		public static final Path ACTIVE = Path.parse("./active");
		public static final Path FIRST_SEEN = Path.parse("./firstSeen");
		public static final Path LAST_SEEN = Path.parse("./lastSeen");
	}

	/** Primary key (audit D-07): {@link ProfileSnapshot#COLUMN}, {@link ProfileSnapshot#PROFILE_DATE}. */
	public static final class ProfileSnapshot
	{
		public static final Path COLUMN = Path.parse("./column");
		public static final Path ASSET = Path.parse("./asset");
		public static final Path COLUMN_KEY = Path.parse("./columnKey");
		public static final Path PROFILED_AT = Path.parse("./profiledAt");
		public static final Path PROFILE_DATE = Path.parse("./profileDate");
		public static final Path ROW_COUNT = Path.parse("./rowCount");
		public static final Path NULL_COUNT = Path.parse("./nullCount");
		public static final Path NULL_RATE = Path.parse("./nullRate");
		public static final Path DISTINCT_COUNT = Path.parse("./distinctCount");
		public static final Path UNIQUE_RATE = Path.parse("./uniqueRate");
		public static final Path MIN_VALUE = Path.parse("./minValue");
		public static final Path MAX_VALUE = Path.parse("./maxValue");
		public static final Path MEAN_VALUE = Path.parse("./meanValue");
		public static final Path STD_DEV = Path.parse("./stdDev");
		public static final Path MIN_LENGTH = Path.parse("./minLength");
		public static final Path MAX_LENGTH = Path.parse("./maxLength");
		public static final Path AVG_LENGTH = Path.parse("./avgLength");
		public static final Path METHOD = Path.parse("./method");
		public static final Path SAMPLE_SIZE = Path.parse("./sampleSize");
		public static final Path DRIFT_FLAG = Path.parse("./driftFlag");
		public static final Path DRIFT_SCORE = Path.parse("./driftScore");
		public static final Path DRIFT_REASON = Path.parse("./driftReason");
		public static final Path RUN_ID = Path.parse("./runId");
	}

	/** Primary key (audit D-07): {@link TagSuggestion#COLUMN}, {@link TagSuggestion#TAG}. */
	public static final class TagSuggestion
	{
		public static final Path COLUMN = Path.parse("./column");
		public static final Path TAG = Path.parse("./tag");
		public static final Path ORIGIN = Path.parse("./origin");
		public static final Path CONFIDENCE = Path.parse("./confidence");
		public static final Path EVIDENCE = Path.parse("./evidence");
		public static final Path STATUS = Path.parse("./status");
		public static final Path SUGGESTED_AT = Path.parse("./suggestedAt");
		public static final Path DECIDED_BY = Path.parse("./decidedBy");
		public static final Path ON_BEHALF_OF = Path.parse("./onBehalfOf");
		public static final Path DECIDED_AT = Path.parse("./decidedAt");
		public static final Path DECISION_COMMENT = Path.parse("./decisionComment");
	}

	public static final class DataProduct
	{
		public static final Path CODE = Path.parse("./code");
		public static final Path NAME = Path.parse("./name");
		public static final Path DESCRIPTION = Path.parse("./description");
		public static final Path DOMAIN = Path.parse("./domain");
		public static final Path OWNER = Path.parse("./owner");
		public static final Path TECHNICAL_EXPERT = Path.parse("./technicalExpert");
		public static final Path ASSETS = Path.parse("./assets");
		public static final Path REFRESH_FREQUENCY = Path.parse("./refreshFrequency");
		public static final Path SLA_DESCRIPTION = Path.parse("./slaDescription");
		public static final Path LAST_REFRESHED_AT = Path.parse("./lastRefreshedAt");
		public static final Path TRUST_SCORE = Path.parse("./trustScore");
		public static final Path TAGS = Path.parse("./tags");
		public static final Path STATUS = Path.parse("./status");
		public static final Path URL = Path.parse("./url");
		/** Lot 25: the publication channels of this product. */
		public static final Path OUTPUT_PORTS = Path.parse("./outputPorts");
		/** 2026-10-01: how to use the product. */
		public static final Path USAGE_QUESTIONS = Path.parse("./usageQuestions");
		public static final Path USAGE_LIMITATIONS = Path.parse("./usageLimitations");
		public static final Path USAGE_STATUS = Path.parse("./usageStatus");
	}

	public static final class AccessRequest
	{
		public static final Path ID = Path.parse("./id");
		public static final Path REQUESTER = Path.parse("./requester");
		public static final Path DB_USER = Path.parse("./dbUser");
		public static final Path ASSET = Path.parse("./asset");
		public static final Path DATA_PRODUCT = Path.parse("./dataProduct");
		public static final Path PURPOSE = Path.parse("./purpose");
		public static final Path REASON = Path.parse("./reason");
		public static final Path DURATION_DAYS = Path.parse("./durationDays");
		public static final Path REQUESTED_AT = Path.parse("./requestedAt");
		public static final Path STATUS = Path.parse("./status");
		public static final Path DECIDED_BY = Path.parse("./decidedBy");
		public static final Path DECIDED_AT = Path.parse("./decidedAt");
		public static final Path DECISION_COMMENT = Path.parse("./decisionComment");
		public static final Path APPROVER = Path.parse("./approver");
		public static final Path APPROVAL_ROUTE = Path.parse("./approvalRoute");
		public static final Path ON_BEHALF_OF = Path.parse("./onBehalfOf");
		public static final Path EXTERNAL_LINK_EXPIRES_AT = Path.parse("./externalLinkExpiresAt");
		public static final Path EXTERNAL_RESUME_ID = Path.parse("./externalResumeId");
		public static final Path GRANTED_AT = Path.parse("./grantedAt");
		public static final Path REVOKE_AT = Path.parse("./revokeAt");
		public static final Path REVOKED_AT = Path.parse("./revokedAt");
		public static final Path GRANT_RUN_ID = Path.parse("./grantRunId");
		public static final Path WORKFLOW_INSTANCE = Path.parse("./workflowInstance");
		/** Lot 25: the channel access is requested on; its target platform then decides the grant. */
		public static final Path OUTPUT_PORT = Path.parse("./outputPort");
		/** When the expiry task launched the revocation workflow; a request still GRANTED is relaunched only after the retry delay. */
		public static final Path REVOCATION_LAUNCHED_AT = Path.parse("./revocationLaunchedAt");
		/** Who filed the request when it is not the requester (an administrator, on their behalf). */
		public static final Path REQUESTED_BY = Path.parse("./requestedBy");
	}

	/** Lot 23: the workflow publication a process runs, for a scope. */
	public static final class ProcessWorkflow
	{
		public static final Path ID = Path.parse("./id");
		public static final Path PROCESS = Path.parse("./process");
		public static final Path DOMAIN = Path.parse("./domain");
		public static final Path SOURCE = Path.parse("./source");
		public static final Path PUBLICATION = Path.parse("./publication");
		public static final Path ACTIVE = Path.parse("./active");
		public static final Path SHIPPED = Path.parse("./shipped");
		public static final Path CONTRACT_CHECK = Path.parse("./contractCheck");
		public static final Path NOTES = Path.parse("./notes");
	}

	/** Lot 25: a channel publishing a whole data product against a versioned contract. */
	public static final class OutputPort
	{
		public static final Path ID = Path.parse("./id");
		public static final Path CODE = Path.parse("./code");
		public static final Path NAME = Path.parse("./name");
		public static final Path DESCRIPTION = Path.parse("./description");
		public static final Path DATA_PRODUCT = Path.parse("./dataProduct");
		public static final Path KIND = Path.parse("./kind");
		public static final Path CONTRACT_VERSION = Path.parse("./contractVersion");
		public static final Path TARGET_SOURCE = Path.parse("./targetSource");
		public static final Path TARGET_SCHEMA = Path.parse("./targetSchema");
		public static final Path CONNECTORS_MAPPINGS = Path.parse("./connectorsMappings");
		public static final Path AUTHORITATIVE = Path.parse("./authoritative");
		public static final Path FORMAT = Path.parse("./format");
		public static final Path SCHEMA_URL = Path.parse("./schemaUrl");
		public static final Path MAX_LAG_MINUTES = Path.parse("./maxLagMinutes");
		/** Audit D-19: rows per table a publication sends at most; empty = the module default. */
		public static final Path MAX_RECORDS = Path.parse("./maxRecords");
		/** Lot 26: the SLA task republishes this port when its lag approaches the maximum. */
		public static final Path AUTO_PUBLISH = Path.parse("./autoPublish");
		/** Lot 26: written by the SLA task only, when it last launched a publication for this port. */
		public static final Path SLA_LAUNCHED_AT = Path.parse("./slaLaunchedAt");
		public static final Path ACCESS_MODE = Path.parse("./accessMode");
		public static final Path STATUS = Path.parse("./status");
		public static final Path LAST_RUN_ID = Path.parse("./lastRunId");
		public static final Path LAST_PUBLISHED_AT = Path.parse("./lastPublishedAt");
		public static final Path LAST_STATUS = Path.parse("./lastStatus");
		public static final Path LAST_MESSAGE = Path.parse("./lastMessage");
		public static final Path ROWS_PUBLISHED = Path.parse("./rowsPublished");
		public static final Path TABLES = Path.parse("./tables");
		public static final Path FRESHNESS = Path.parse("./freshness");
		/** Audit D-20: written by the module only. */
		public static final Path LAST_LAUNCHED_BY = Path.parse("./lastLaunchedBy");
		public static final Path LAST_LAUNCHED_AT = Path.parse("./lastLaunchedAt");
		public static final Path LAST_CHANGED_BY = Path.parse("./lastChangedBy");
		public static final Path LAST_CHANGED_AT = Path.parse("./lastChangedAt");
		public static final Path FIELDS = Path.parse("./fields");
	}

	/** Lot 25: one exposed column of a port's contract, snapshotted from its last successful publication. */
	public static final class ProductField
	{
		public static final Path ID = Path.parse("./id");
		public static final Path OUTPUT_PORT = Path.parse("./outputPort");
		public static final Path CONTRACT_VERSION = Path.parse("./contractVersion");
		public static final Path TABLE_NAME = Path.parse("./tableName");
		public static final Path NAME = Path.parse("./name");
		public static final Path BUSINESS_NAME = Path.parse("./businessName");
		public static final Path TYPE = Path.parse("./type");
		public static final Path KIND = Path.parse("./kind");
		public static final Path KEY = Path.parse("./key");
		public static final Path SOURCE_PATH = Path.parse("./sourcePath");
		public static final Path SOURCE_TABLE = Path.parse("./sourceTable");
		public static final Path SOURCE_COLUMN = Path.parse("./sourceColumn");
		/** 2026-09-30: follows the source column's term unless a person chose another one. */
		public static final Path GLOSSARY_TERM = Path.parse("./glossaryTerm");
		public static final Path DESCRIPTION = Path.parse("./description");
		public static final Path POSITION = Path.parse("./position");
	}
}
