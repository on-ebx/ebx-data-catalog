package com.on.ebx.catalog.ebx.ui;

import java.util.Locale;

/** The shared star: markup per state and language, escaping of the key, and what the client script sends. */
public final class FavoriteStarsTest
{
	public static void main(final String[] args)
	{
		final String off = FavoriteStars.button(Locale.ENGLISH, "ASSET", "12", false);
		check(off.contains("class=\"ftcx-fav\"") && off.contains("aria-pressed=\"false\"") && off.contains("&#9734;") && off.contains("title=\"Add to favorites\""), "off state");
		check(off.contains("data-type=\"ASSET\"") && off.contains("data-key=\"12\""), "type and key carried by the button");
		final String on = FavoriteStars.button(Locale.FRENCH, "DATA_PRODUCT", "CUST", true);
		check(on.contains("ftcx-fav on") && on.contains("aria-pressed=\"true\"") && on.contains("&#9733;") && on.contains("title=\"Retirer des favoris\""), "on state in French");
		check(on.contains("data-add=\"Ajouter aux favoris\""), "both texts kept for the client toggle");
		final String evil = FavoriteStars.button(Locale.ENGLISH, "ASSET", "\"><script>x</script>", false);
		check(!evil.contains("<script>") && evil.contains("&lt;script&gt;"), "key escaped");
		check(FavoriteStars.JS.contains("searchParams.set('type',b.dataset.type)") && FavoriteStars.JS.contains("searchParams.set('key',b.dataset.key)"), "client sends type and key");
		check(FavoriteStars.JS.contains("F.changed()") && FavoriteStars.JS.contains("card.dataset.fav"), "client refreshes filters and card state");
		check(FavoriteStars.errorText(Locale.ENGLISH, "LIMIT").contains("200"), "limit message carries the limit");
		check(FavoriteStars.errorText(Locale.FRENCH, "UNKNOWN_TARGET").contains("n'existe plus"), "apostrophe kept in messages without argument");
		System.out.println("PASS FavoriteStarsTest");
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition) throw new AssertionError(pMessage);
	}
}
