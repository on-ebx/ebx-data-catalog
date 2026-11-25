package com.on.ebx.catalog.ebx;

/** Regression for a name hint incorrectly raising a measured match rate past auto-apply threshold. */
public final class ClassificationScoreTest {
    public static void main(String[] args) {
        for (int score : new int[] {0, 50, 70, 79, 80, 100}) {
            Tagging.Candidate original = new Tagging.Candidate(null, "REGEX", score, "Observed match rate");
            Tagging.Candidate supported = Tagging.withNameEvidence(original, "column name matches");
            check(supported.confidence == score, "name evidence must not boost observed rate");
            check("REGEX".equals(supported.origin), "measurement origin preserved");
            check(supported.evidence.contains("does not change score"), "evidence explains semantics");
            check(original.evidence.equals("Observed match rate"), "original candidate immutable");
            check(Tagging.withNameEvidence(supported, "second hint").confidence == score,
                "repeated hints cannot accumulate confidence");
        }
        check(Tagging.withNameEvidence(new Tagging.Candidate(null,"REGEX",79,"79/100"),"name").confidence < 80,
            "supporting name cannot cross auto-apply threshold");
        System.out.println("PASS: classification name evidence cannot inflate measured regex confidence");
    }
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
