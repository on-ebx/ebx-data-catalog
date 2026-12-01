package com.on.ebx.catalog.ebx.trigger;

import java.util.Date;

import com.on.ebx.catalog.core.CatalogPaths.MetadataPush;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.trigger.BeforeCreateOccurrenceContext;
import com.orchestranetworks.schema.trigger.BeforeModifyOccurrenceContext;
import com.orchestranetworks.schema.trigger.TableTrigger;
import com.orchestranetworks.schema.trigger.TriggerSetupContext;
import com.orchestranetworks.service.OperationException;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Active metadata (2026-11-27), declared on {@code /root/MetadataPush}. 2026-11-30: a push is always created as a
 * draft prepared by whoever creates it (a user cannot create one approved, or name someone else as its author); its status,
 * approval and outcome change only through the module's Approve and Reject actions, which refuse the person who prepared it;
 * and SQL changed by hand makes the editor its author and sends it back to approval, so what is approved is always someone
 * else's work. 2026-12-01: the module's own writes are recognised with {@code ModuleWrites.active()}; the first version asked the
 * trigger context's {@code isAllPrivileges()}, which is always false here, so nobody could approve or reject a push (seen on an instance).
 */
public final class MetadataPushTrigger extends TableTrigger
{
	private static final Path[] WORKFLOW_FIELDS = { MetadataPush.STATUS, MetadataPush.APPROVED_BY, MetadataPush.APPROVED_AT, MetadataPush.APPLIED_AT,
		MetadataPush.RESULT, MetadataPush.PREPARED_BY, MetadataPush.PREPARED_AT };

	/** What a second person approves: changing any of it by hand sends the push back and makes the editor its author (2026-12-01: the SQL only). */
	private static final Path[] CONTENT_FIELDS = { MetadataPush.SQL_TEXT, MetadataPush.TITLE, MetadataPush.SOURCE, MetadataPush.ASSET, MetadataPush.KINDS, MetadataPush.ROLE };

	static int statements(final String pSql)
	{
		int n = 0;
		for (final String line : pSql.split("\n"))
		{
			if (!line.trim().isEmpty() && !line.trim().startsWith("--"))
			{
				n++;
			}
		}
		return n;
	}

	private String enabled = "true";

	public String getEnabled()
	{
		return this.enabled;
	}

	public void setEnabled(final String pEnabled)
	{
		this.enabled = pEnabled;
	}

	@Override
	public void setup(final TriggerSetupContext pContext)
	{
		// nothing to check
	}

	@Override
	public void handleBeforeCreate(final BeforeCreateOccurrenceContext pContext) throws OperationException
	{
		if (!"true".equalsIgnoreCase(this.enabled))
		{
			return;
		}
		final ValueContextForUpdate v = pContext.getOccurrenceContextForUpdate();
		v.setValue("DRAFT", MetadataPush.STATUS);
		v.setValue(null, MetadataPush.APPROVED_BY);
		v.setValue(null, MetadataPush.APPROVED_AT);
		v.setValue(null, MetadataPush.APPLIED_AT);
		v.setValue(null, MetadataPush.RESULT);
		v.setValue(new Date(), MetadataPush.PREPARED_AT);
		final String user = MetadataPushTrigger.user(pContext.getSession());
		// the module (an automation rule) names its own author; a person is always the author of what they create
		if (!com.on.ebx.catalog.ebx.ModuleWrites.active() || v.getValue(MetadataPush.PREPARED_BY) == null)
		{
			v.setValue(user, MetadataPush.PREPARED_BY);
		}
	}

	@Override
	public void handleBeforeModify(final BeforeModifyOccurrenceContext pContext) throws OperationException
	{
		if (!"true".equalsIgnoreCase(this.enabled))
		{
			return;
		}
		if (!com.on.ebx.catalog.ebx.ModuleWrites.active())
		{
			for (final Path p : MetadataPushTrigger.WORKFLOW_FIELDS)
			{
				if (pContext.getChanges().getChange(p) != null)
				{
					throw OperationException.createError(com.on.ebx.catalog.ebx.ui.Messages.getError(com.on.ebx.catalog.ebx.ui.Messages.class, "refusal.metadataPush.workflow"));
				}
			}
		}
		boolean content = false;
		for (final Path p : MetadataPushTrigger.CONTENT_FIELDS)
		{
			content |= pContext.getChanges().getChange(p) != null;
		}
		if (!content || com.on.ebx.catalog.ebx.ModuleWrites.active())
		{
			return;
		}
		final ValueContextForUpdate v = pContext.getOccurrenceContextForUpdate();
		final Object sql = v.getValue(MetadataPush.SQL_TEXT);
		v.setValue(Integer.valueOf(MetadataPushTrigger.statements(sql == null ? "" : String.valueOf(sql))), MetadataPush.STATEMENTS);
		v.setValue("DRAFT", MetadataPush.STATUS);
		v.setValue(null, MetadataPush.APPROVED_BY);
		v.setValue(null, MetadataPush.APPROVED_AT);
		if (!com.on.ebx.catalog.ebx.ModuleWrites.active())
		{
			v.setValue(MetadataPushTrigger.user(pContext.getSession()), MetadataPush.PREPARED_BY);
			v.setValue(new Date(), MetadataPush.PREPARED_AT);
		}
	}

	private static String user(final com.orchestranetworks.service.Session pSession)
	{
		return pSession == null || pSession.getUserReference() == null ? null : pSession.getUserReference().getUserId();
	}
}
