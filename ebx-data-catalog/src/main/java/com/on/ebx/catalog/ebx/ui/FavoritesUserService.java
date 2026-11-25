package com.on.ebx.catalog.ebx.ui;

import java.util.List;
import java.util.Locale;

import com.on.ebx.catalog.core.CatalogPaths;
import com.on.ebx.catalog.ebx.Favorites;
import com.onwbp.adaptation.Adaptation;
import com.orchestranetworks.ui.ResourceType;
import com.orchestranetworks.ui.selection.TableViewEntitySelection;
import com.orchestranetworks.userservice.UserService;
import com.orchestranetworks.userservice.UserServiceAjaxContext;
import com.orchestranetworks.userservice.UserServiceAjaxRequest;
import com.orchestranetworks.userservice.UserServiceAjaxResponse;
import com.orchestranetworks.userservice.UserServiceDisplayConfigurator;
import com.orchestranetworks.userservice.UserServiceEventOutcome;
import com.orchestranetworks.userservice.UserServiceObjectContextBuilder;
import com.orchestranetworks.userservice.UserServicePane;
import com.orchestranetworks.userservice.UserServicePaneContext;
import com.orchestranetworks.userservice.UserServicePaneWriter;
import com.orchestranetworks.userservice.UserServiceProcessEventOutcomeContext;
import com.orchestranetworks.userservice.UserServiceSetupDisplayContext;
import com.orchestranetworks.userservice.UserServiceSetupObjectContext;
import com.orchestranetworks.userservice.UserServiceValidateContext;

/**
 * The user's own favorites, sources then assets, newest first. Each target is resolved with the user's rights
 * ({@link CatalogHomeData#favorites}); a favorite whose target is gone is removed on the way. The cross removes a
 * favorite through the same toggle as the explorers' star.
 */
public final class FavoritesUserService implements UserService<TableViewEntitySelection>
{
	private Adaptation dataset;

	private final UserServiceAjaxRequest removeRequest = new UserServiceAjaxRequest()
	{
		@Override
		public void processRequest(final UserServiceAjaxContext pContext, final UserServiceAjaxResponse pResponse)
		{
			final String type = pContext.getParameter("type");
			final String key = pContext.getParameter("key");
			final Favorites.Outcome outcome = Favorites.toggle(FavoritesUserService.this.dataset, pContext.getSession(), type, key);
			final Locale locale = pContext.getSession() == null ? Locale.ENGLISH : pContext.getSession().getLocale();
			pResponse.getWriter().add(Favorites.json(outcome, outcome.error == null ? null : FavoriteStars.errorText(locale, outcome.error)));
		}
	};

	@Override
	public void setupObjectContext(final UserServiceSetupObjectContext<TableViewEntitySelection> pContext, final UserServiceObjectContextBuilder pBuilder)
	{
		this.dataset = pContext.getEntitySelection().getDataset();
	}

	@Override
	public void setupDisplay(final UserServiceSetupDisplayContext<TableViewEntitySelection> pContext, final UserServiceDisplayConfigurator pConfigurator)
	{
		final Locale locale = pContext.getSession().getLocale();
		pConfigurator.setTitle(Messages.get(FavoritesUserService.class, locale, "favorites.label"));
		pConfigurator.setContent(new UserServicePane()
		{
			@Override
			public void writePane(final UserServicePaneContext pPaneContext, final UserServicePaneWriter pWriter)
			{
				pWriter.add(ThemeTokens.style(pPaneContext)); // audit D-26: the colours of the perspective that displays the screen
				final int removed = Favorites.pruneDangling(FavoritesUserService.this.dataset, pPaneContext.getSession());
				final List<CatalogHomeData.Item> items = CatalogHomeData.favorites(FavoritesUserService.this.dataset, pPaneContext.getSession(), 0);
				pWriter.add("<link rel=\"stylesheet\" href=\"" + CatalogHomeUserService.escape(pWriter.getURLForResource(ResourceType.STYLESHEET, "catalog/home.css")) + "?v=4\"/>");
				pWriter.add("<span id=\"ftfavEndpoint\" hidden data-url=\"" + CatalogHomeUserService.escape(pWriter.getURLForAjaxRequest(FavoritesUserService.this.removeRequest)) + "\"></span>");
				pWriter.add(FavoritesUserService.render(locale, items, removed, new CatalogHomeUserService.Links()
				{
					@Override
					public String table(final com.orchestranetworks.schema.Path pPath)
					{
						return CatalogHomeUserService.tableUrl(pPaneContext.getCurrentPerspective(), FavoritesUserService.this.dataset, pPath);
					}

					@Override
					public String record(final Adaptation pRecord)
					{
						return CatalogHomeUserService.recordUrl(pPaneContext.getCurrentPerspective(), pRecord);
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
				}));
				pWriter.addJS_cr(REMOVE_JS);
			}
		});
	}

	/** Three lists, sources, assets then data products; the "detail" of an item starts with its kind ("Source", "Asset", "Data product") (see {@link CatalogHomeData#favorites}). */
	static String render(final Locale pLocale, final List<CatalogHomeData.Item> pItems, final int pRemoved, final CatalogHomeUserService.Links pLinks)
	{
		final StringBuilder h = new StringBuilder("<main class=\"ft-home ft-favs\" aria-label=\"").append(CatalogHomeUserService.escape(Messages.get(FavoritesUserService.class, pLocale, "favorites.label"))).append("\">");
		h.append("<header class=\"ft-home-hero\"><div><h1>").append("<span class=\"ft-home-star\" aria-hidden=\"true\">&#9733;</span>").append(CatalogHomeUserService.escape(Messages.get(FavoritesUserService.class, pLocale, "favorites.label"))).append("</h1><p>")
			.append(CatalogHomeUserService.escape(Messages.get(FavoritesUserService.class, pLocale, "favorites.description"))).append("</p></div></header>");
		if (pRemoved > 0) h.append("<p class=\"ft-home-muted\" role=\"status\">").append(CatalogHomeUserService.escape(Messages.get(FavoritesUserService.class, pLocale, "favorites.removed", Integer.valueOf(pRemoved)))).append("</p>");
		if (pItems.isEmpty())
		{
			h.append("<p class=\"ft-home-empty\">").append(CatalogHomeUserService.escape(Messages.get(FavoritesUserService.class, pLocale, "favorites.empty"))).append("</p>");
		}
		final String[] types = { Favorites.SOURCE, Favorites.ASSET, Favorites.DATA_PRODUCT };
		final String[] kinds = { "Source", "Asset", "Data product" };
		final String[] titles = { "favorites.sources", "favorites.assets", "favorites.products" };
		for (int t = 0; t < types.length; t++)
		{
			final StringBuilder list = new StringBuilder();
			int count = 0;
			for (final CatalogHomeData.Item item : pItems)
			{
				if (!item.detail.startsWith(kinds[t])) continue;
				count++;
				final String key = item.record.getOccurrencePrimaryKey().format();
				list.append("<li data-fav-type=\"").append(types[t]).append("\" data-fav-key=\"").append(CatalogHomeUserService.escape(key)).append("\">")
					.append(CatalogHomeUserService.anchor(pLinks.record(item.record), item.label, "ft-home-item-title")).append("<p>").append(CatalogHomeUserService.escape(item.detail))
					.append("</p><button type=\"button\" class=\"ft-favs-remove\" title=\"").append(CatalogHomeUserService.escape(Messages.get(FavoritesUserService.class, pLocale, "favorite.remove"))).append("\" aria-label=\"")
					.append(CatalogHomeUserService.escape(Messages.get(FavoritesUserService.class, pLocale, "favorite.remove"))).append("\">&#9733;</button></li>");
			}
			if (count == 0) continue;
			h.append("<section class=\"ft-home-card ft-home-favorites\"><h2>").append(CatalogHomeUserService.escape(Messages.get(FavoritesUserService.class, pLocale, titles[t])))
				.append("</h2><ul class=\"ft-home-items\">").append(list).append("</ul></section>");
		}
		return h.append("</main>").toString();
	}

	static final String REMOVE_JS = "(function(){var ep=document.getElementById('ftfavEndpoint');if(!ep)return;document.querySelectorAll('.ft-favs-remove').forEach(function(b){b.addEventListener('click',function(){"
		+ "var li=b.closest('li');if(b.disabled)return;b.disabled=true;var u=new URL(ep.dataset.url,window.top.location.href);u.searchParams.set('type',li.dataset.favType);u.searchParams.set('key',li.dataset.favKey);"
		+ "var h=new EBX_AJAXResponseHandler();h.handleAjaxResponseSuccess=function(t){var d;try{d=JSON.parse(t);}catch(x){b.disabled=false;return;}"
		+ "if(d.error){b.disabled=false;window.alert(d.error);return;}if(d.favorite){b.disabled=false;return;}var sec=li.closest('section');li.remove();if(sec&&!sec.querySelector('li'))sec.remove();};"
		+ "h.handleAjaxResponseFailed=function(){b.disabled=false;};h.sendRequest(u.href);});});})();";

	@Override
	public void validate(final UserServiceValidateContext<TableViewEntitySelection> pContext)
	{
	}

	@Override
	public UserServiceEventOutcome processEventOutcome(final UserServiceProcessEventOutcomeContext<TableViewEntitySelection> pContext, final UserServiceEventOutcome pOutcome)
	{
		return pOutcome;
	}
}
