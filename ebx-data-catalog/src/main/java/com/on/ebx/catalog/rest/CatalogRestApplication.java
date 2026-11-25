package com.on.ebx.catalog.rest;

import jakarta.ws.rs.ApplicationPath;

import com.orchestranetworks.rest.ApplicationConfigurator;
import com.orchestranetworks.rest.RESTApplicationAbstract;

/**
 * REST API of the data catalog module on the EBX REST Toolkit (EBX authentication: HTTP Basic,
 * token, SSO). Registered by {@code CatalogModuleRegistration.handleContextInitialized} through
 * {@code ModuleInitializedContext.registerRESTApplication}; mounted under the module
 * context: {@code /ebx-data-catalog/rest/v1/...}.
 */
@ApplicationPath("/rest")
public final class CatalogRestApplication extends RESTApplicationAbstract
{
	public CatalogRestApplication()
	{
		super(new java.util.function.Consumer<ApplicationConfigurator>()
		{
			@Override
			public void accept(final ApplicationConfigurator pConfigurator)
			{
				pConfigurator.register(CatalogResource.class);
				pConfigurator.register(ApprovalResource.class);
				pConfigurator.register(CatalogMcpEndpoint.class);
				pConfigurator.register(CsrfGuard.class);
			}
		});
	}
}
