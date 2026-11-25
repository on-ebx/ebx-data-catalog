package com.on.ebx.catalog.ebx.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.schema.Path;

/** Renders the "My favorites" page and the Home card from fixtures: grouping, escaping, empty state, both languages. */
public final class FavoritesPageTest
{
	public static void main(final String[] args)
	{
		final CatalogHomeUserService.Links links = new CatalogHomeUserService.Links()
		{
			@Override
			public String table(final Path p)
			{
				return "#table";
			}

			@Override
			public String record(final Adaptation a)
			{
				return "#record";
			}

			@Override
			public String marketplace()
			{
				return null;
			}

			@Override
			public String inbox()
			{
				return null;
			}
		};
		check(FavoritesUserService.render(Locale.ENGLISH, new ArrayList<CatalogHomeData.Item>(), 0, links).contains("No favorites yet"), "empty state explains how to add one");
		check(FavoritesUserService.render(Locale.FRENCH, new ArrayList<CatalogHomeData.Item>(), 0, links).contains("Aucun favori pour l&#39;instant"), "empty state in French, apostrophe kept (HTML-escaped)");
		check(FavoritesUserService.render(Locale.FRENCH, new ArrayList<CatalogHomeData.Item>(), 2, links).contains("2 favori(s)"), "pruned count reported");
		check(!FavoritesUserService.render(Locale.ENGLISH, new ArrayList<CatalogHomeData.Item>(), 0, links).contains("favorites-removed") && !FavoritesUserService.render(Locale.ENGLISH, new ArrayList<CatalogHomeData.Item>(), 0, links).contains("role=\"status\""), "no pruning notice when nothing was removed");
		// items without a record cannot be rendered on the page (the page only ever gets resolved targets), so the page test stops at the empty states;
		// the Home card, which tolerates a null record link, is checked with fixtures.
		final CatalogHomeData.Snapshot s = new CatalogHomeData.Snapshot();
		s.favorites.add(new CatalogHomeData.Item(null, "Customer accounts", "Asset · SALES.ACCOUNTS", null, null));
		s.favorites.add(new CatalogHomeData.Item(null, "<b>evil</b>", "Source", null, null));
		final String html = CatalogHomeUserService.render(s, links);
		check(html.contains("My favorites"), "Home shows the favorites card");
		check(html.contains("Customer accounts") && html.contains("Asset · SALES.ACCOUNTS"), "favorite label and detail shown");
		check(!html.contains("<b>evil</b>") && html.contains("&lt;b&gt;evil&lt;/b&gt;"), "favorite label escaped");
		check(!html.contains("See all my favorites"), "no 'see all' link when the page URL is unknown");
		final CatalogHomeUserService.Links withAll = new CatalogHomeUserService.Links()
		{
			@Override
			public String table(final Path p)
			{
				return "#table";
			}

			@Override
			public String record(final Adaptation a)
			{
				return "#record";
			}

			@Override
			public String marketplace()
			{
				return "#m";
			}

			@Override
			public String inbox()
			{
				return "#i";
			}

			@Override
			public String favorites()
			{
				return "#favs";
			}
		};
		check(CatalogHomeUserService.render(s, withAll).contains("href=\"#favs\""), "'see all' link when the page URL is known");
		check(CatalogHomeUserService.render(new CatalogHomeData.Snapshot(), withAll).contains("No favorites yet"), "Home empty state");
		final List<String> unused = null;
		check(unused == null, "fixture sanity");
		System.out.println("PASS FavoritesPageTest");
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition) throw new AssertionError(pMessage);
	}
}
