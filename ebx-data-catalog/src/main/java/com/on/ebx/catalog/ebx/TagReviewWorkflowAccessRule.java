package com.on.ebx.catalog.ebx;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.base.text.UserMessage;
import com.orchestranetworks.schema.SchemaNode;
import com.orchestranetworks.service.AccessPermission;
import com.orchestranetworks.service.AccessRule;
import com.orchestranetworks.service.Session;

/** Protects the default tag-review mapping, independent of environment-specific row IDs. */
public final class TagReviewWorkflowAccessRule implements AccessRule
{
    @Override
    public AccessPermission getPermission(Adaptation row, Session session, SchemaNode node)
    {
        if (row != null && row.isTableOccurrence()
            && isProtected(row.getString(CatalogPaths.ProcessWorkflow.PROCESS),
                row.getString(CatalogPaths.ProcessWorkflow.PUBLICATION),
                row.getString(CatalogPaths.ProcessWorkflow.DOMAIN),
                row.getString(CatalogPaths.ProcessWorkflow.SOURCE)))
        {
            return AccessPermission.getReadOnly(UserMessage.createInfo(
                "The default CatalogTagReview workflow mapping is read-only."));
        }
        return AccessPermission.getReadWrite();
    }

    static boolean isProtected(String process, String publication, String domain, String source)
    {
        return "TAG_REVIEW".equals(process) && "CatalogTagReview".equals(publication)
            && (domain == null || domain.trim().isEmpty())
            && (source == null || source.trim().isEmpty());
    }
}
