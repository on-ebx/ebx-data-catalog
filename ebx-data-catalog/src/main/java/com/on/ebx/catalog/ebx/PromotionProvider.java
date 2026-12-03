package com.on.ebx.catalog.ebx;

import java.lang.management.ManagementFactory;

import javax.management.MBeanServer;
import javax.management.ObjectName;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.core.PromotionJson;
import com.on.ebx.catalog.core.PromotionModel;
import com.orchestranetworks.service.LoggingCategory;
import com.orchestranetworks.service.Session;

/**
 * The catalog as a provider of the promotion between environments: ebx-connectors' screens "Export for another environment" and
 * "Import from another environment" ask it what it has ({@code inventory}), write the chosen items ({@code export}), check a file
 * without writing ({@code check}) and import it ({@code import}). What moves and what never does: {@link PromotionModel}; the
 * operations: {@link PromotionService}.
 * <p>
 * Transport: the platform MBean {@code com.on.ebx.promotion:type=Provider,module=ebx-data-catalog}, registered at repository
 * startup and unregistered when the module stops (a stale registration would pin a stopped class loader).
 * {@code -Debx.catalog.promotion=false} registers nothing. Every operation runs with the caller's session and asks the catalog
 * right {@link CatalogRights.Right#ADMINISTER} ({@code describe} excepted).
 */
public final class PromotionProvider implements PromotionProviderMBean
{
	/** JVM property: {@code false} keeps the provider unregistered (read at startup). */
	public static final String ENABLED_PROPERTY = "ebx.catalog.promotion";
	/** The catalog right every operation but describe asks. */
	public static final CatalogRights.Right RIGHT = CatalogRights.Right.ADMINISTER;

	/** Runs one operation; {@link PromotionService} in production, a fake in the offline tests. */
	interface Dispatcher
	{
		ObjectNode call(Session pSession, String pMethod, ObjectNode pParams) throws PromotionJson.Failure;
	}

	static final Dispatcher SERVICE = new Dispatcher()
	{
		@Override
		public ObjectNode call(final Session pSession, final String pMethod, final ObjectNode pParams) throws PromotionJson.Failure
		{
			// describe needs no repository, and a call without a session is refused before one is used
			return new PromotionService(pSession, pSession == null ? null : com.orchestranetworks.instance.Repository.getDefault()).call(pMethod, pParams);
		}
	};

	private final Dispatcher dispatcher;

	PromotionProvider(final Dispatcher pDispatcher)
	{
		this.dispatcher = pDispatcher;
	}

	public PromotionProvider()
	{
		this(PromotionProvider.SERVICE);
	}

	/** The ObjectName of the contract for this module. */
	public static String objectName()
	{
		return "com.on.ebx.promotion:type=Provider,module=" + CatalogPaths.MODULE_NAME;
	}

	@Override
	public String getModule()
	{
		return CatalogPaths.MODULE_NAME;
	}

	@Override
	public String getContractVersion()
	{
		return PromotionModel.CONTRACT;
	}

	@Override
	public String handle(final Object pSession, final String pRequest)
	{
		// the caller's thread carries the caller's class loader: this module's code runs with its own
		final Thread thread = Thread.currentThread();
		final ClassLoader previous = thread.getContextClassLoader();
		thread.setContextClassLoader(PromotionProvider.class.getClassLoader());
		try
		{
			return PromotionJson.write(this.respond(pSession, pRequest));
		}
		catch (final Throwable ex)
		{
			// never throws (contract): an error the answer carries
			return PromotionJson.write(PromotionJson.error(PromotionJson.INTERNAL, "The catalog could not answer: " + ex.getClass().getSimpleName()));
		}
		finally
		{
			thread.setContextClassLoader(previous);
		}
	}

	/** One request, answered; never throws. */
	ObjectNode respond(final Object pSession, final String pRequest)
	{
		String method = null;
		try
		{
			final PromotionJson.Request request = PromotionJson.request(pRequest);
			method = request.method;
			if (pSession != null && !(pSession instanceof Session))
			{
				throw new PromotionJson.Failure(PromotionJson.INVALID_REQUEST, "The first argument must be the caller's EBX Session.");
			}
			return PromotionJson.result(this.dispatcher.call((Session) pSession, request.method, request.params));
		}
		catch (final PromotionJson.Failure ex)
		{
			return PromotionJson.error(ex.type(), ex.getMessage());
		}
		catch (final RuntimeException ex)
		{
			PromotionProvider.logFailure(method, ex);
			return PromotionJson.error(PromotionJson.INTERNAL, "The catalog could not answer " + (method == null ? "the request" : method)
				+ " (" + ex.getClass().getSimpleName() + "); the kernel log has the details.");
		}
	}

	private static void logFailure(final String pMethod, final RuntimeException pFailure)
	{
		try
		{
			LoggingCategory.getKernel().error("[data-catalog] promotion " + pMethod + " failed: " + pFailure, pFailure);
		}
		catch (final RuntimeException | LinkageError ex)
		{
			// no kernel log (offline tests): the answer carries the failure
		}
	}

	/** True unless {@code -Debx.catalog.promotion=false}. */
	public static boolean enabled()
	{
		final String value = System.getProperty(PromotionProvider.ENABLED_PROPERTY);
		return value == null || !"false".equalsIgnoreCase(value.trim());
	}

	/** Registers the provider (replacing a stale registration of a previous load), unless switched off; says so in the log. */
	public static void register(final LoggingCategory pLog)
	{
		if (!PromotionProvider.enabled())
		{
			PromotionProvider.unregister();
			pLog.info("[data-catalog] promotion provider not registered (-D" + PromotionProvider.ENABLED_PROPERTY + "=false)");
			return;
		}
		try
		{
			final MBeanServer server = ManagementFactory.getPlatformMBeanServer();
			final ObjectName name = new ObjectName(PromotionProvider.objectName());
			if (server.isRegistered(name))
			{
				server.unregisterMBean(name);
			}
			server.registerMBean(new PromotionProvider(), name);
			pLog.info("[data-catalog] promotion provider registered: " + PromotionProvider.objectName() + " (contract " + PromotionModel.CONTRACT + ")");
		}
		catch (final Exception ex)
		{
			pLog.warn("[data-catalog] promotion provider not registered: " + ex);
		}
	}

	/** Unregisters the provider; never throws. */
	public static void unregister()
	{
		try
		{
			final MBeanServer server = ManagementFactory.getPlatformMBeanServer();
			final ObjectName name = new ObjectName(PromotionProvider.objectName());
			if (server.isRegistered(name))
			{
				server.unregisterMBean(name);
			}
		}
		catch (final Exception ex)
		{
			// shutting down: nothing to do
		}
	}
}
