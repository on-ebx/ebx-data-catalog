package com.on.ebx.catalog.ebx.ui;

import com.on.ebx.catalog.core.CatalogPaths;
import com.orchestranetworks.service.ServiceKey;
import com.orchestranetworks.ui.selection.RecordEntitySelection;
import com.orchestranetworks.userservice.UserService;
import com.orchestranetworks.userservice.declaration.ActivationContextOnRecord;
import com.orchestranetworks.userservice.declaration.UserServiceDeclaration;
import com.orchestranetworks.userservice.declaration.UserServicePropertiesDefinitionContext;
import com.orchestranetworks.userservice.declaration.WebComponentDeclarationContext;

/**
 * The tag review of an asset: the suggestions of its columns waiting for a decision, the tags in
 * place and the rejected ones, decided in bulk. Registered by the data model on the Asset record;
 * the Columns tab of the asset links to it, and the {@code CatalogTagReview} workflow sends the
 * reviewer there.
 */
public final class TagReviewServiceDeclaration implements UserServiceDeclaration.OnRecord
{
	public static final String SERVICE_NAME = "TagReview";
	public static final ServiceKey SERVICE_KEY = ServiceKey.forName(SERVICE_NAME);

	@Override
	public UserService<RecordEntitySelection> createUserService()
	{
		return new TagReviewUserService();
	}

	@Override
	public void declareWebComponent(final WebComponentDeclarationContext pContext)
	{
		pContext.setAvailableAsToolbarAction(true);
		// the CatalogTagReview user task opens the review itself: no navigation out of the work item
		// auto-complete: the service completes the interaction itself once nothing is pending (TagReviewUserService.completeInteraction)
		pContext.setAvailableAsWorkflowUserTask(true, true);
	}

	@Override
	public void defineActivation(final ActivationContextOnRecord pContext)
	{
		pContext.includeSchemaNodesMatching(CatalogPaths.ASSET);
		// audit D-09: a steward, or whoever receives this asset's review (its reviewer, the governance profile), who may hold no catalog role
		pContext.setPermissionRule(new com.orchestranetworks.userservice.permission.ServicePermissionRule<RecordEntitySelection>()
		{
			@Override
			public com.orchestranetworks.userservice.permission.UserServicePermission getPermission(
				final com.orchestranetworks.userservice.permission.ServicePermissionRuleContext<RecordEntitySelection> pRule)
			{
				final com.orchestranetworks.userservice.permission.UserServicePermission byRight = com.on.ebx.catalog.ebx.CatalogRights.permission(pRule.getSession(),
					com.on.ebx.catalog.ebx.CatalogRights.service(SERVICE_NAME), SERVICE_NAME);
				if (byRight.isEnabled())
				{
					return byRight;
				}
				final com.onwbp.adaptation.Adaptation asset = pRule.getEntitySelection() == null ? null : pRule.getEntitySelection().getRecord();
				return asset != null && com.on.ebx.catalog.ebx.TagReviews.canAskModel(asset, pRule.getSession()) ? com.orchestranetworks.userservice.permission.UserServicePermission.getEnabled()
					: byRight;
			}
		});
	}

	@Override
	public void defineProperties(final UserServicePropertiesDefinitionContext pContext)
	{
		pContext.setGroup(com.on.ebx.catalog.ebx.CatalogModuleRegistration.SERVICE_GROUP);
		pContext.setLabel(Messages.getInfo(TagReviewServiceDeclaration.class, "review.label"));
		pContext.setDescription(Messages.getInfo(TagReviewServiceDeclaration.class, "review.description"));
	}

	@Override
	public ServiceKey getServiceKey()
	{
		return SERVICE_KEY;
	}
}
