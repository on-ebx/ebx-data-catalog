package com.on.ebx.catalog.ebx;

import java.util.Collections;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.PrimaryKey;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.Profile;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.UserReference;
import com.orchestranetworks.workflow.CreationWorkItemSpec;

/**
 * Who answers for an asset or an access request, and where their task goes (lot 17). The same rules
 * serve the tag review and the access approval:
 * <ul>
 * <li><b>who</b>: tag review = steward of the asset, else its owner, else the domain's steward, else
 * the domain's owner; access approval = owner of the asset, else of the data product, else of the
 * domain. The first responsibility filled wins, whether or not that person has EBX access.</li>
 * <li><b>where</b>: a person whose EBX user exists gets the task allocated (the governance profile can
 * reallocate it); a person whose EBX role has members gets it offered to that role; a person without
 * usable EBX access — or nobody — is represented by the governance profile of {@code GovernanceSettings},
 * which decides on their behalf ({@code onBehalfOf} is recorded). For an access request, the governance
 * settings can instead send the owner a signed approval link ({@link ExternalApprovals}).</li>
 * </ul>
 */
public final class Stewardship
{
	private Stewardship()
	{
	}

	public static final String EBX_USER = "EBX_USER";
	public static final String EBX_ROLE = "EBX_ROLE";
	public static final String ON_BEHALF = "ON_BEHALF";
	public static final String EXTERNAL_LINK = "EXTERNAL_LINK";
	public static final String NO_APPROVER = "NO_APPROVER";

	/** System session of the module, for the anonymous approval page and the waiting workflow step (set at repository startup). */
	static volatile Session systemSession;

	public static void install(final Session pSession)
	{
		Stewardship.systemSession = pSession;
	}

	public static Session systemSession()
	{
		return Stewardship.systemSession;
	}

	// ------------------------------------------------------------------ settings

	public static final class Settings
	{
		public boolean fromRecord;
		public String fallbackProfile = "Badministrator";
		public boolean notifyExternal = true;
		public boolean externalLinks;
		public int linkValidityDays = 7;
		public String publicBaseUrl = "http://localhost:8080";
		public String linkSecret = "";

		public Profile fallback()
		{
			try
			{
				return Profile.parse(this.fallbackProfile == null || this.fallbackProfile.trim().isEmpty() ? "Badministrator" : this.fallbackProfile.trim());
			}
			catch (final RuntimeException ex)
			{
				return Profile.ADMINISTRATOR;
			}
		}
	}

	/** The record DEFAULT of GovernanceSettings, or the defaults (administrators, notifications on, no links). */
	public static Settings settings(final Adaptation pDataset)
	{
		final Settings settings = new Settings();
		if (pDataset == null || pDataset.getSchemaNode().getNode(CatalogPaths.GOVERNANCE_SETTINGS) == null)
		{
			return settings;
		}
		final Adaptation record = pDataset.getTable(CatalogPaths.GOVERNANCE_SETTINGS)
			.lookupAdaptationByPrimaryKey(PrimaryKey.parseString(CatalogPaths.GovernanceSettings.DEFAULT_CODE));
		if (record == null)
		{
			return settings;
		}
		settings.fromRecord = true;
		final String fallback = record.getString(CatalogPaths.GovernanceSettings.FALLBACK_PROFILE);
		if (fallback != null && !fallback.trim().isEmpty()) settings.fallbackProfile = fallback.trim();
		settings.notifyExternal = !Boolean.FALSE.equals(record.get(CatalogPaths.GovernanceSettings.NOTIFY_EXTERNAL));
		settings.externalLinks = Boolean.TRUE.equals(record.get(CatalogPaths.GovernanceSettings.EXTERNAL_APPROVAL_LINKS));
		final Object days = record.get(CatalogPaths.GovernanceSettings.LINK_VALIDITY_DAYS);
		if (days instanceof Number) settings.linkValidityDays = Math.max(1, Math.min(90, ((Number) days).intValue()));
		final String base = record.getString(CatalogPaths.GovernanceSettings.PUBLIC_BASE_URL);
		if (base != null && !base.trim().isEmpty()) settings.publicBaseUrl = base.trim().replaceAll("/+$", "");
		settings.linkSecret = Stewardship.decrypt(record.getString(CatalogPaths.GovernanceSettings.LINK_SECRET));
		return settings;
	}

	static String decrypt(final String pValue)
	{
		if (pValue == null || pValue.trim().isEmpty())
		{
			return "";
		}
		try
		{
			return com.orchestranetworks.security.PasswordTypeEncryption.decrypt(pValue);
		}
		catch (final Throwable ex)
		{
			return pValue; // written in clear (an import): use it as is
		}
	}

	// ------------------------------------------------------------------ resolution

	/** The person answering for a subject, and the EBX profile that can act for them (null when none). */
	public static final class Responsible
	{
		public final String code;
		public final Adaptation person;
		/** owner or steward */
		public final String responsibility;
		/** asset, product or domain */
		public final String level;
		public final Profile profile;
		public final String name;

		Responsible(final String pCode, final Adaptation pPerson, final String pResponsibility, final String pLevel, final Profile pProfile, final String pName)
		{
			this.code = pCode;
			this.person = pPerson;
			this.responsibility = pResponsibility;
			this.level = pLevel;
			this.profile = pProfile;
			this.name = pName;
		}

		public String route()
		{
			if (this.code == null) return Stewardship.NO_APPROVER;
			if (this.profile == null) return Stewardship.ON_BEHALF;
			return this.profile.isUserReference() ? Stewardship.EBX_USER : Stewardship.EBX_ROLE;
		}

		public String email()
		{
			final String email = this.person == null ? null : People.read(this.person, CatalogPaths.Person.EMAIL);
			return email == null ? "" : email.trim();
		}
	}

	static Responsible none()
	{
		return new Responsible(null, null, null, null, null, "");
	}

	static Responsible of(final Repository pRepository, final Adaptation pDataset, final String pCode, final String pResponsibility, final String pLevel)
	{
		final Adaptation person = People.find(pDataset, pCode);
		return new Responsible(pCode, person, pResponsibility, pLevel, People.profile(pRepository, person), People.nameOf(person, pCode));
	}

	static Adaptation lookup(final Adaptation pDataset, final Path pTable, final String pKey)
	{
		return pKey == null ? null : pDataset.getTable(pTable).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(pKey));
	}

	/** Tag review: asset steward, asset owner, domain steward, domain owner. */
	public static Responsible forTagReview(final Repository pRepository, final Adaptation pDataset, final Adaptation pAsset)
	{
		if (pAsset == null)
		{
			return Stewardship.none();
		}
		final Adaptation domain = Stewardship.lookup(pDataset, CatalogPaths.DOMAIN, People.read(pAsset, CatalogPaths.Asset.DOMAIN));
		final Object[][] candidates = {
			{ People.read(pAsset, CatalogPaths.Asset.STEWARD), "steward", "asset" },
			{ People.read(pAsset, CatalogPaths.Asset.OWNER), "owner", "asset" },
			{ People.read(domain, CatalogPaths.Domain.STEWARD), "steward", "domain" },
			{ People.read(domain, CatalogPaths.Domain.OWNER), "owner", "domain" } };
		return Stewardship.first(pRepository, pDataset, candidates);
	}

	/** Access approval: owner of the asset, else of the data product, else of the domain of either. */
	public static Responsible forAccessRequest(final Repository pRepository, final Adaptation pDataset, final Adaptation pRequest)
	{
		if (pRequest == null)
		{
			return Stewardship.none();
		}
		final Adaptation asset = Stewardship.lookup(pDataset, CatalogPaths.ASSET, pRequest.getString(CatalogPaths.AccessRequest.ASSET));
		final Adaptation product = Stewardship.lookup(pDataset, CatalogPaths.DATA_PRODUCT, pRequest.getString(CatalogPaths.AccessRequest.DATA_PRODUCT));
		String domainKey = People.read(asset, CatalogPaths.Asset.DOMAIN);
		if (domainKey == null) domainKey = People.read(product, CatalogPaths.DataProduct.DOMAIN);
		final Adaptation domain = Stewardship.lookup(pDataset, CatalogPaths.DOMAIN, domainKey);
		final Object[][] candidates = {
			{ People.read(asset, CatalogPaths.Asset.OWNER), "owner", "asset" },
			{ People.read(product, CatalogPaths.DataProduct.OWNER), "owner", "product" },
			{ People.read(domain, CatalogPaths.Domain.OWNER), "owner", "domain" } };
		return Stewardship.first(pRepository, pDataset, candidates);
	}

	static Responsible first(final Repository pRepository, final Adaptation pDataset, final Object[][] pCandidates)
	{
		for (final Object[] candidate : pCandidates)
		{
			if (candidate[0] != null)
			{
				return Stewardship.of(pRepository, pDataset, (String) candidate[0], (String) candidate[1], (String) candidate[2]);
			}
		}
		return Stewardship.none();
	}

	// ------------------------------------------------------------------ routing

	/** The work item for a responsible person: allocated to their user, offered to their role, or offered to the governance profile. */
	public static CreationWorkItemSpec workItem(final Responsible pResponsible, final Settings pSettings)
	{
		final Profile fallback = pSettings.fallback();
		if (pResponsible.profile != null && pResponsible.profile.isUserReference())
		{
			return CreationWorkItemSpec.forAllocationWithPossibleReallocation((UserReference) pResponsible.profile, Collections.singletonList(fallback));
		}
		if (pResponsible.profile != null)
		{
			return CreationWorkItemSpec.forOfferring(pResponsible.profile);
		}
		return CreationWorkItemSpec.forOfferring(fallback);
	}

	/** Appended to a work item label so the governance team sees whom it stands in for. */
	/** Audit D-23: the key of the suffix (null for none) and its argument, for a label resolved per locale. */
	public static String labelSuffixKey(final Responsible pResponsible)
	{
		final String route = pResponsible.route();
		return Stewardship.ON_BEHALF.equals(route) ? "workflow.onBehalf" : Stewardship.NO_APPROVER.equals(route) ? "workflow.nobody" : null;
	}

	public static String labelSuffix(final Responsible pResponsible)
	{
		final String route = pResponsible.route();
		if (Stewardship.ON_BEHALF.equals(route)) return " (on behalf of " + pResponsible.name + ", no EBX access)";
		if (Stewardship.NO_APPROVER.equals(route)) return " (nobody responsible)";
		return "";
	}

	/**
	 * The person the decision is recorded for, when the deciding user does not act for the responsible
	 * person (governance profile, administrator); null when the responsible decided themselves or nobody is
	 * responsible. A decision made through the approval link carries the person's code as decider.
	 */
	public static String onBehalfOf(final Repository pRepository, final Responsible pResponsible, final String pDeciderUserId)
	{
		if (pResponsible == null || pResponsible.person == null || pDeciderUserId == null || pDeciderUserId.trim().isEmpty())
		{
			return null;
		}
		if (pResponsible.code.equals(pDeciderUserId))
		{
			return null;
		}
		try
		{
			if (People.actsFor(pRepository, pResponsible.person, Profile.forUser(pDeciderUserId.trim())))
			{
				return null;
			}
		}
		catch (final RuntimeException ex)
		{
			// not a user id: recorded on behalf
		}
		return pResponsible.code;
	}

	/**
	 * An alert of kind ACCESS to the responsible person's e-mail, through the alert channel; false when they have no e-mail.
	 * {@code pOccurrence} names the event (audit D-07): the request, the person and the route, so that the same routing
	 * replayed is one alert.
	 */
	public static boolean notifyByAlert(final ProcedureContext pContext, final Adaptation pDataset, final Responsible pResponsible, final Adaptation pAsset,
		final String pOccurrence, final String pTitle, final String pMessage) throws OperationException
	{
		final String email = pResponsible.email();
		if (email.isEmpty())
		{
			return false;
		}
		CatalogAlerts.create(pContext, pDataset, "ACCESS", "INFO", pAsset, null, pOccurrence, pTitle, pMessage, email);
		return true;
	}

	/** Plain-text summary of an access request for the approver. */
	public static String describeRequest(final Adaptation pDataset, final Adaptation pRequest)
	{
		final StringBuilder sb = new StringBuilder();
		sb.append(AccessRequests.label(pRequest));
		final Adaptation product = Stewardship.lookup(pDataset, CatalogPaths.DATA_PRODUCT, pRequest.getString(CatalogPaths.AccessRequest.DATA_PRODUCT));
		if (product != null) sb.append(" (data product ").append(product.getString(CatalogPaths.DataProduct.NAME)).append(')');
		final String purpose = pRequest.getString(CatalogPaths.AccessRequest.PURPOSE);
		final Object days = pRequest.get(CatalogPaths.AccessRequest.DURATION_DAYS);
		sb.append("\nPurpose: ").append(purpose == null ? "-" : purpose).append(", for ").append(days == null ? "90" : String.valueOf(days)).append(" days");
		final String reason = pRequest.getString(CatalogPaths.AccessRequest.REASON);
		if (reason != null && !reason.trim().isEmpty()) sb.append("\nReason: ").append(reason.trim());
		return sb.toString();
	}
}
