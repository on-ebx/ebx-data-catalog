package com.on.ebx.catalog.ebx;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.orchestranetworks.service.Procedure;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * The guided creation of a data product: what the wizard page ({@code ProductWizardUserService}) collects, the
 * checks it goes through, and the one transaction that writes it.
 * <ul>
 * <li>{@link Draft} is everything the five steps collect, as posted by the page.</li>
 * <li>{@link #problems} is pure: the same rules the page applies while typing, replayed on the server against the
 * reference data, since nothing the browser sends is trusted.</li>
 * <li>{@link #create} writes the product with the rights of the session, then its channels: the {@code NATIVE} port as
 * soon as a member asset lives in EBX (otherwise seeded only at the next start, see
 * {@link OutputPorts#ensureNativePorts}), and the port the user proposed towards a platform, if any.</li>
 * </ul>
 */
public final class ProductWizard
{
	public static final int STEP_IDENTITY = 1;
	public static final int STEP_ASSETS = 2;
	public static final int STEP_OWNERSHIP = 3;
	public static final int STEP_CHANNELS = 4;
	public static final int STEP_REVIEW = 5;

	public static final int CODE_MAX = 60;
	public static final List<String> REFRESH = Arrays.asList("REALTIME", "HOURLY", "DAILY", "WEEKLY", "MONTHLY", "ON_DEMAND", "UNKNOWN");
	/** A code the wizard accepts: what {@link #suggestCode} produces. The standard form stays free. */
	static final String CODE_PATTERN = "[A-Z][A-Z0-9_]{1,59}";

	private ProductWizard()
	{
	}

	/** What the wizard collects. Every text is trimmed, never null; lists never hold an empty value. */
	public static final class Draft
	{
		public String name = "";
		public String code = "";
		public String description = "";
		public String domain = "";
		public String url = "";
		public List<String> assets = new ArrayList<String>();
		public String owner = "";
		public String technicalExpert = "";
		public String refreshFrequency = "UNKNOWN";
		public String sla = "";
		public List<String> tags = new ArrayList<String>();
		public String status = "DRAFT";
		/** A port proposed towards a platform (kind TABLE, status PROPOSED). */
		public boolean port;
		public String portSource = "";
		public String portSchema = "";
		public String portLag = "";

		/** True when nothing identifies a product yet: switching to the standard form loses nothing. */
		public boolean isBlank()
		{
			return this.name.isEmpty() && this.code.isEmpty() && this.description.isEmpty() && this.assets.isEmpty();
		}
	}

	/** The keys that exist, for the checks: the browser may send anything. */
	public static final class Reference
	{
		public Set<String> productCodes = new HashSet<String>();
		public Set<String> domains = new HashSet<String>();
		public Set<String> people = new HashSet<String>();
		public Set<String> assets = new HashSet<String>();
		public Set<String> tags = new HashSet<String>();
		public Set<String> sources = new HashSet<String>();
	}

	/** One refusal: the step to reopen, the field to mark, the message key ({@code wizard.error.*}). */
	public static final class Problem
	{
		public final int step;
		public final String field;
		public final String key;

		Problem(final int pStep, final String pField, final String pKey)
		{
			this.step = pStep;
			this.field = pField;
			this.key = pKey;
		}

		@Override
		public String toString()
		{
			return this.step + ":" + this.field + ":" + this.key;
		}
	}

	/** {@code "Company 360°"} gives {@code COMPANY_360}: upper case, accents folded, anything else an underscore. */
	public static String suggestCode(final String pName)
	{
		if (pName == null) return "";
		final String folded = Normalizer.normalize(pName, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
		String code = folded.toUpperCase(Locale.ENGLISH).replaceAll("[^A-Z0-9]+", "_").replaceAll("^_+|_+$", "");
		if (!code.isEmpty() && !Character.isLetter(code.charAt(0))) code = "P_" + code;
		if (code.length() > ProductWizard.CODE_MAX) code = code.substring(0, ProductWizard.CODE_MAX).replaceAll("_+$", "");
		return code;
	}

	/** {@code "1, 2,,2"} gives {@code [1, 2]}: trimmed, no empty value, no duplicate, order kept. */
	public static List<String> list(final String pCsv)
	{
		final Set<String> values = new LinkedHashSet<String>();
		if (pCsv != null)
		{
			for (final String part : pCsv.split(","))
			{
				if (!part.trim().isEmpty()) values.add(part.trim());
			}
		}
		return new ArrayList<String>(values);
	}

	/**
	 * A posted list of asset keys (audit D-07): each one URL-encoded by the page, since a key ({@code source:qualifiedName})
	 * can hold the commas the list is cut on and the spaces {@link #list} trims. No blank, no duplicate, order kept.
	 */
	public static List<String> keyList(final String pCsv)
	{
		final Set<String> values = new LinkedHashSet<String>();
		if (pCsv != null)
		{
			for (final String part : pCsv.split(","))
			{
				if (part.trim().isEmpty()) continue;
				try
				{
					values.add(java.net.URLDecoder.decode(part.trim(), "UTF-8"));
				}
				catch (final java.io.UnsupportedEncodingException | IllegalArgumentException ex)
				{
					values.add(part.trim());
				}
			}
		}
		return new ArrayList<String>(values);
	}

	/** The list {@link #keyList} reads back: each key URL-encoded, joined with commas. */
	public static String keyCsv(final List<String> pKeys)
	{
		final StringBuilder sb = new StringBuilder();
		for (final String key : pKeys)
		{
			try
			{
				sb.append(sb.length() == 0 ? "" : ",").append(java.net.URLEncoder.encode(key, "UTF-8"));
			}
			catch (final java.io.UnsupportedEncodingException ex)
			{
				throw new IllegalStateException(ex);
			}
		}
		return sb.toString();
	}

	/** What a published product must carry: it shows in the marketplace as it is. */
	public static boolean publishable(final Draft pDraft)
	{
		return !pDraft.description.isEmpty() && !pDraft.owner.isEmpty() && !pDraft.assets.isEmpty();
	}

	/** Every reason the draft cannot be created, in the order of the steps; empty when it can. */
	public static List<Problem> problems(final Draft pDraft, final Reference pReference)
	{
		final List<Problem> out = new ArrayList<Problem>();
		if (pDraft.name.isEmpty()) out.add(new Problem(ProductWizard.STEP_IDENTITY, "name", "wizard.error.nameRequired"));
		else if (pDraft.name.length() > 255) out.add(new Problem(ProductWizard.STEP_IDENTITY, "name", "wizard.error.nameLong"));
		if (pDraft.code.isEmpty()) out.add(new Problem(ProductWizard.STEP_IDENTITY, "code", "wizard.error.codeRequired"));
		else if (!pDraft.code.matches(ProductWizard.CODE_PATTERN)) out.add(new Problem(ProductWizard.STEP_IDENTITY, "code", "wizard.error.codeInvalid"));
		else if (pReference.productCodes.contains(pDraft.code)) out.add(new Problem(ProductWizard.STEP_IDENTITY, "code", "wizard.error.codeTaken"));
		if (pDraft.description.length() > 4000) out.add(new Problem(ProductWizard.STEP_IDENTITY, "description", "wizard.error.descriptionLong"));
		if (!pDraft.domain.isEmpty() && !pReference.domains.contains(pDraft.domain)) out.add(new Problem(ProductWizard.STEP_IDENTITY, "domain", "wizard.error.unknownDomain"));
		if (pDraft.url.length() > 1000 || (!pDraft.url.isEmpty() && !pDraft.url.matches("(?i)https?://\\S+")))
		{
			out.add(new Problem(ProductWizard.STEP_IDENTITY, "url", "wizard.error.url"));
		}
		if (!pReference.assets.containsAll(pDraft.assets)) out.add(new Problem(ProductWizard.STEP_ASSETS, "assets", "wizard.error.unknownAsset"));
		if (!pDraft.owner.isEmpty() && !pReference.people.contains(pDraft.owner)) out.add(new Problem(ProductWizard.STEP_OWNERSHIP, "owner", "wizard.error.unknownPerson"));
		if (!pDraft.technicalExpert.isEmpty() && !pReference.people.contains(pDraft.technicalExpert))
		{
			out.add(new Problem(ProductWizard.STEP_OWNERSHIP, "technicalExpert", "wizard.error.unknownPerson"));
		}
		if (!ProductWizard.REFRESH.contains(pDraft.refreshFrequency)) out.add(new Problem(ProductWizard.STEP_OWNERSHIP, "refreshFrequency", "wizard.error.refresh"));
		if (pDraft.sla.length() > 500) out.add(new Problem(ProductWizard.STEP_OWNERSHIP, "sla", "wizard.error.slaLong"));
		if (!pReference.tags.containsAll(pDraft.tags)) out.add(new Problem(ProductWizard.STEP_OWNERSHIP, "tags", "wizard.error.unknownTag"));
		if (pDraft.port)
		{
			if (pDraft.portSource.isEmpty()) out.add(new Problem(ProductWizard.STEP_CHANNELS, "portSource", "wizard.error.portSourceRequired"));
			else if (!pReference.sources.contains(pDraft.portSource)) out.add(new Problem(ProductWizard.STEP_CHANNELS, "portSource", "wizard.error.unknownSource"));
			if (pDraft.portSchema.length() > 255) out.add(new Problem(ProductWizard.STEP_CHANNELS, "portSchema", "wizard.error.portSchemaLong"));
			if (!pDraft.portLag.isEmpty() && ProductWizard.lag(pDraft.portLag) == null) out.add(new Problem(ProductWizard.STEP_CHANNELS, "portLag", "wizard.error.portLag"));
		}
		if ("PUBLISHED".equals(pDraft.status))
		{
			if (!ProductWizard.publishable(pDraft)) out.add(new Problem(ProductWizard.STEP_REVIEW, "status", "wizard.error.notPublishable"));
		}
		else if (!"DRAFT".equals(pDraft.status)) out.add(new Problem(ProductWizard.STEP_REVIEW, "status", "wizard.error.status"));
		return out;
	}

	/** Minutes as a positive integer, or null. */
	static Integer lag(final String pValue)
	{
		try
		{
			final int minutes = Integer.parseInt(pValue.trim());
			return minutes > 0 ? Integer.valueOf(minutes) : null;
		}
		catch (final RuntimeException ex)
		{
			return null;
		}
	}

	/** {@code COMPANY_360.SNOWFLAKE}: the product code, a dot, the target platform (else the source id). */
	public static String portCode(final String pProductCode, final String pPlatform, final String pSourceId)
	{
		final String raw = pPlatform == null || pPlatform.trim().isEmpty() ? pSourceId : pPlatform;
		final String suffix = (raw == null ? "" : raw).toUpperCase(Locale.ENGLISH).replaceAll("[^A-Z0-9]+", "_").replaceAll("^_+|_+$", "");
		return pProductCode + "." + (suffix.isEmpty() ? "PORT" : suffix);
	}

	/** What {@link #create} answers: the created product, or why nothing was written. */
	public static final class Result
	{
		public Adaptation product;
		public int ports;
		public String error;
	}

	/** One transaction: the product, its NATIVE port when a member asset lives in EBX, the proposed port. All or nothing. */
	public static Result create(final Adaptation pDataset, final Session pSession, final Draft pDraft)
	{
		final Result out = new Result();
		final ProcedureResult result = ProgrammaticService.createForSession(pSession, pDataset.getHome()).execute(new Procedure()
		{
			@Override
			public void execute(final ProcedureContext pContext) throws Exception
			{
				final AdaptationTable products = pDataset.getTable(CatalogPaths.DATA_PRODUCT);
				final ValueContextForUpdate row = pContext.getContextForNewOccurrence(products);
				row.setValue(pDraft.code, CatalogPaths.DataProduct.CODE);
				row.setValue(pDraft.name, CatalogPaths.DataProduct.NAME);
				row.setValue(ProductWizard.orNull(pDraft.description), CatalogPaths.DataProduct.DESCRIPTION);
				row.setValue(ProductWizard.orNull(pDraft.domain), CatalogPaths.DataProduct.DOMAIN);
				row.setValue(ProductWizard.orNull(pDraft.url), CatalogPaths.DataProduct.URL);
				row.setValue(new ArrayList<String>(pDraft.assets), CatalogPaths.DataProduct.ASSETS);
				row.setValue(ProductWizard.orNull(pDraft.owner), CatalogPaths.DataProduct.OWNER);
				row.setValue(ProductWizard.orNull(pDraft.technicalExpert), CatalogPaths.DataProduct.TECHNICAL_EXPERT);
				row.setValue(pDraft.refreshFrequency, CatalogPaths.DataProduct.REFRESH_FREQUENCY);
				row.setValue(ProductWizard.orNull(pDraft.sla), CatalogPaths.DataProduct.SLA_DESCRIPTION);
				row.setValue(new ArrayList<String>(pDraft.tags), CatalogPaths.DataProduct.TAGS);
				row.setValue(pDraft.status, CatalogPaths.DataProduct.STATUS);
				// the product itself is created with the rights of the user: no right to create, no product
				out.product = pContext.doCreateOccurrence(row, products);
				if (pDataset.getSchemaNode().getNode(CatalogPaths.OUTPUT_PORT) == null) return;
				final AdaptationTable ports = pDataset.getTable(CatalogPaths.OUTPUT_PORT);
				final AdaptationTable sources = pDataset.getTable(CatalogPaths.SOURCE);
				// its channels follow from it: same privileges as the seed at startup
				pContext.setAllPrivileges(true);
				if (OutputPorts.hasEbxMember(pDraft.assets, pDataset.getTable(CatalogPaths.ASSET), sources))
				{
					OutputPorts.createNativePort(pContext, ports, out.product);
					out.ports++;
				}
				if (pDraft.port)
				{
					final Adaptation target = OutputPorts.byId(sources, pDraft.portSource);
					final ValueContextForUpdate port = pContext.getContextForNewOccurrence(ports);
					port.setValue(ProductWizard.portCode(pDraft.code, target == null ? null : target.getString(CatalogPaths.Source.PLATFORM), pDraft.portSource), CatalogPaths.OutputPort.CODE);
					port.setValue(out.product.getOccurrencePrimaryKey().format(), CatalogPaths.OutputPort.DATA_PRODUCT);
					port.setValue("TABLE", CatalogPaths.OutputPort.KIND);
					port.setValue("1", CatalogPaths.OutputPort.CONTRACT_VERSION);
					port.setValue(pDraft.portSource, CatalogPaths.OutputPort.TARGET_SOURCE);
					port.setValue(ProductWizard.orNull(pDraft.portSchema), CatalogPaths.OutputPort.TARGET_SCHEMA);
					port.setValue(pDraft.portLag.isEmpty() ? null : ProductWizard.lag(pDraft.portLag), CatalogPaths.OutputPort.MAX_LAG_MINUTES);
					port.setValue(Boolean.FALSE, CatalogPaths.OutputPort.AUTHORITATIVE);
					port.setValue("PROPOSED", CatalogPaths.OutputPort.STATUS);
					port.setValue("ON_REQUEST", CatalogPaths.OutputPort.ACCESS_MODE);
					pContext.doCreateOccurrence(port, ports);
					out.ports++;
				}
				pContext.setAllPrivileges(false);
			}
		});
		if (result.hasFailed())
		{
			out.product = null;
			out.ports = 0;
			out.error = result.getExceptionFullMessage(pSession == null ? Locale.ENGLISH : pSession.getLocale());
		}
		return out;
	}

	static String orNull(final String pValue)
	{
		return pValue == null || pValue.isEmpty() ? null : pValue;
	}

	/** The primary keys of a table, for {@link Reference}. */
	public static Set<String> keys(final Adaptation pDataset, final com.orchestranetworks.schema.Path pTable)
	{
		return ProductWizard.keys(pDataset, pTable, null);
	}

	/** The keys of a table the session may read (rule of 2026-10-14: a value the form names is accepted only when the user may see it); all keys without a session. */
	public static Set<String> keys(final Adaptation pDataset, final com.orchestranetworks.schema.Path pTable, final Session pSession)
	{
		final Set<String> out = new HashSet<String>();
		if (pDataset.getSchemaNode().getNode(pTable) == null) return out;
		final com.onwbp.adaptation.Request request = pDataset.getTable(pTable).createRequest();
		if (pSession != null) request.setSession(pSession);
		for (final Adaptation row : OutputPorts.rows(request)) out.add(row.getOccurrencePrimaryKey().format());
		return out;
	}
}
