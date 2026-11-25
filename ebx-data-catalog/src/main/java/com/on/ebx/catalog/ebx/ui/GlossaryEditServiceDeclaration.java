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
 * Record-scoped native entry point for a glossary edit request.  It is deliberately declared as
 * a workflow user task as well as a toolbar action: a published EBX edit workflow can use this
 * service directly, instead of a hand-built URL or a second custom form.
 */
public final class GlossaryEditServiceDeclaration implements UserServiceDeclaration.OnRecord
{
	public static final String SERVICE_NAME = "GlossaryEdit";
	public static final ServiceKey SERVICE_KEY = ServiceKey.forName(SERVICE_NAME);

	@Override
	public UserService<RecordEntitySelection> createUserService()
	{
		return new GlossaryEditUserService();
	}

	@Override
	public void declareWebComponent(final WebComponentDeclarationContext pContext)
	{
		pContext.setAvailableAsToolbarAction(true);
		pContext.setAvailableAsWorkflowUserTask(true, true);
	}

	@Override
	public void defineActivation(final ActivationContextOnRecord pContext)
	{
		// audit D-09: neither shown to nor runnable by a session without the right (CatalogRights)
		pContext.setPermissionRule(com.on.ebx.catalog.ebx.CatalogRights.rule(SERVICE_NAME));
		pContext.includeSchemaNodesMatching(CatalogPaths.GLOSSARY_TERM);
	}

	@Override
	public void defineProperties(final UserServicePropertiesDefinitionContext pContext)
	{
		pContext.setGroup(com.on.ebx.catalog.ebx.CatalogModuleRegistration.SERVICE_GROUP);
		// wave 10 (D-23 leftover): the label of the Actions menu in the user's language
		pContext.setLabel(Messages.getInfo(GlossaryEditServiceDeclaration.class, "glossaryEdit.service.label"));
		pContext.setDescription(Messages.getInfo(GlossaryEditServiceDeclaration.class, "glossaryEdit.service.description"));
	}

	@Override
	public ServiceKey getServiceKey()
	{
		return SERVICE_KEY;
	}
}
