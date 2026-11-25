package com.on.ebx.catalog.ebx.ui;

import java.util.Locale;

/** The About page: copy line, guide order by locale, missing version stamp, the links open a new tab and carry the version. */
public final class AboutPageTest
{
	public static void main(final String[] pArgs)
	{
		final AboutUserService.Info stamped = new AboutUserService.Info("1.1.0-24-g995cc10", "995cc10abc", "2026-10-06T08:05:00Z", "6.3.0 (build 12)");
		check("ON EBX Data Catalog 1.1.0-24-g995cc10 (995cc10abc, built 2026-10-06 08:05 UTC)".equals(AboutUserService.copyLine(stamped)), "copy line: " + AboutUserService.copyLine(stamped));
		final AboutUserService.Info bare = new AboutUserService.Info("unknown", "unknown", "unknown", null);
		check("ON EBX Data Catalog unknown".equals(AboutUserService.copyLine(bare)), "copy line without stamp: " + AboutUserService.copyLine(bare));
		check("ON EBX Data Catalog 1.0 (abc1234)".equals(AboutUserService.copyLine(new AboutUserService.Info("1.0", "abc1234", "unknown", null))), "copy line without date");
		check("ON EBX Data Catalog 1.0 (built not-a-date)".equals(AboutUserService.copyLine(new AboutUserService.Info("1.0", "unknown", "not-a-date", null))), "copy line with a malformed date does not fail");

		check(AboutUserService.guideOrder(Locale.FRENCH)[0] == Locale.FRENCH && AboutUserService.guideOrder(Locale.FRANCE)[0] == Locale.FRENCH, "French session: French guide first");
		check(AboutUserService.guideOrder(Locale.ENGLISH)[0] == Locale.ENGLISH && AboutUserService.guideOrder(Locale.GERMAN)[0] == Locale.ENGLISH && AboutUserService.guideOrder(null)[0] == Locale.ENGLISH,
			"other sessions: English guide first");

		final String en = AboutUserService.render(stamped, Locale.ENGLISH, "");
		check(en.contains("<h1>ON EBX Data Catalog</h1>") && en.contains("<dl class=\"ft-about-dl\">") && en.contains("<dt>Version</dt><dd>1.1.0-24-g995cc10</dd>"), "headings and definition list: " + en);
		check(en.contains("<dt>ON EBX</dt><dd>6.3.0 (build 12)</dd>") && en.contains("Oct 6, 2026") && en.contains("UTC"), "EBX version and built-on date in the locale: " + en);
		check(en.indexOf("user-guide.html") < en.indexOf("guide-utilisateur.html"), "English first");
		check(en.contains("version=1.1.0-24-g995cc10"), "the links carry the version");
		check(en.split("target=\"_blank\" rel=\"noopener\"", -1).length - 1 == 2, "both guides open in a new tab");
		check(en.contains("id=\"ftAboutCopy\"") && en.contains("data-copy=\"ON EBX Data Catalog 1.1.0-24-g995cc10 (995cc10abc, built 2026-10-06 08:05 UTC)\""), "copy button holds the line");
		check(!en.contains("ft-about-note"), "no stamp warning on a stamped build");
		final String fr = AboutUserService.render(stamped, Locale.FRENCH, "--ebx-main:%230f766e;");
		check(fr.indexOf("guide-utilisateur.html") < fr.indexOf("user-guide.html") && fr.contains("<dt>Compilée le</dt>") && fr.contains("theme="), "French page: French guide first, French labels, theme kept: " + fr);

		final String none = AboutUserService.render(bare, Locale.ENGLISH, "");
		check(none.contains("<dt>Version</dt><dd>unknown</dd>") && none.contains("ft-about-note") && !none.contains("<dt>ON EBX</dt>") && !none.contains("version="),
			"a build without stamp: unknown, one line of explanation, no ON EBX line, no version in the links: " + none);
		check(AboutUserService.render(new AboutUserService.Info("<b>x</b>", "unknown", "unknown", "<i>"), Locale.ENGLISH, "").indexOf("<b>") < 0, "values are escaped");
		// audit D3-02 (1.4.2): a version from a modified tree is said in clear, in both languages; a clean one says nothing of the kind
		final AboutUserService.Info dirty = new AboutUserService.Info("1.4.1-dirty", "ffbf98b123", "2026-11-12T08:05:00Z", null);
		check(AboutUserService.render(dirty, Locale.ENGLISH, "").contains("uncommitted changes"), "English page names the modified tree");
		check(AboutUserService.render(dirty, Locale.FRENCH, "").contains("modifications non valid"), "French page names the modified tree");
		check(!en.contains("uncommitted changes") && !fr.contains("modifications non valid"), "a clean build says nothing about a modified tree");
		System.out.println("PASS: About page (copy line, guide order, unstamped build, escaping)");
	}

	private static void check(final boolean pOk, final String pLabel)
	{
		if (!pOk) throw new AssertionError("FAILED: " + pLabel);
	}
}
