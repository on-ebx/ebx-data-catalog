package com.on.ebx.catalog.ebx;

/**
 * The management interface of the catalog's promotion provider (contract {@code ebx-promotion.provider} 1.0.0, ebx-connectors'
 * {@code docs/PROMOTION.md}). JDK types only: the screens of ebx-connectors call it by reflection from another web application,
 * without sharing a class.
 */
public interface PromotionProviderMBean
{
	/** The module name, as in the ObjectName and in module.xml. */
	String getModule();

	/** {@code 1.0.0}. */
	String getContractVersion();

	/**
	 * One request {@code {"method", "params"}} as JSON text, run with the rights of {@code pSession} (a
	 * {@code com.orchestranetworks.service.Session}); answers {@code {"result"}} or {@code {"error":{type,message}}}. Never throws.
	 */
	String handle(Object pSession, String pRequest);
}
