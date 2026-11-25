package com.on.ebx.catalog.ebx;

public final class TagReviewWorkflowAccessRuleTest
{
    public static void main(String[] args)
    {
        check(TagReviewWorkflowAccessRule.isProtected("TAG_REVIEW", "CatalogTagReview", null, null));
        check(!TagReviewWorkflowAccessRule.isProtected("ACCESS_REQUEST", "CatalogTagReview", null, null));
        check(!TagReviewWorkflowAccessRule.isProtected("TAG_REVIEW", "CustomReview", null, null));
        check(!TagReviewWorkflowAccessRule.isProtected("TAG_REVIEW", "CatalogTagReview", "Customer", null));
        check(!TagReviewWorkflowAccessRule.isProtected("TAG_REVIEW", "CatalogTagReview", null, "Salesforce"));
        System.out.println("PASS: only the default CatalogTagReview mapping is protected");
    }

    private static void check(boolean result)
    {
        if (!result) throw new AssertionError("Unexpected workflow protection scope");
    }
}
