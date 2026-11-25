package com.on.ebx.catalog.ebx.ui;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Locale;

import com.orchestranetworks.ui.UIComponentWriter;
import com.orchestranetworks.userservice.UserServicePaneWriter;

/**
 * Browser storage is keyed by the EBX user: the helper the screens inline, the user id carried into scripts and attributes,
 * the scripts the server builds (none touches sessionStorage / localStorage directly), and the cross-module key.
 */
public final class BrowserStorageTest
{
	public static void main(final String[] args)
	{
		// the user id as a JavaScript literal: cannot leave the string, nor the script block
		check(BrowserStorage.literal("alice").equals("'alice'"), "plain id");
		check(BrowserStorage.literal(null).equals("''") && BrowserStorage.literal("").equals("''"), "no id: an empty literal, never null");
		final String hostile = BrowserStorage.literal("a'b\\c\"d</script><!--\n ");
		check(!hostile.contains("</script>") && !hostile.contains("<") && !hostile.contains("\n") && !hostile.contains(" ") && hostile.startsWith("'a\\'b\\\\c"), "escaped: " + hostile);
		check(BrowserStorage.store("alice").equals("ftdcStore('alice')"), "the store expression");
		check(BrowserStorage.attribute("alice").equals(" data-user=\"alice\"") && BrowserStorage.attribute("a\"b").equals(" data-user=\"a&quot;b\""), "attribute, escaped");
		check(BrowserStorage.userId(null).isEmpty(), "no session, no user");

		// the helper text, and what opening a screen adds
		final String helper = BrowserStorage.script();
		check(helper.contains("g.ftdcStore = store") && helper.contains("encodeURIComponent") && helper.contains("function purge"), "the helper is the packaged user-storage.js");
		for (final String prefix : new String[] { FormHtml.ORIGIN_KEY, CatalogExplorerUserService.FILTER_KEY, FormHtml.SERVICE_RETURN_KEY, "ftcxView", "ftcxMoreOpen", "ftcxRail", "ftg" })
		{
			check(helper.contains("'" + prefix + "'"), "prefix " + prefix + " is in the registry that is purged at opening");
		}

		// the scripts the server builds carry the user and never touch the browser's storage directly
		final String links = FormHtml.perspectiveLinks("alice");
		check(links.contains("ftdcStore('alice')") && links.contains("S.set('session','ftServiceReturn','',") && !links.contains("sessionStorage") && !links.contains("localStorage"), "service return link: " + links);
		final String page = new FacetedPage(Locale.ENGLISH, "alice").script(".ftcx", "q", "sort");
		check(page.contains("var S=ftdcStore('alice');") && page.contains("S.set('local','ftcxMoreOpen'") && page.contains("S.get('local','ftcxRail')"), "rail and filter preferences are the user's");
		check(!page.contains("localStorage") && !page.contains("sessionStorage"), "no raw storage in the faceted page script");
		check(new FacetedPage(Locale.ENGLISH, "bob").script(".ftcx", "q", "sort").contains("ftdcStore('bob')"), "another user, another store");
		check(new FacetedPage(Locale.ENGLISH, null).script(".ftcx", "q", "sort").contains("ftdcStore('')"), "no user: an empty id, not the string null");
		// the record form's Close handoff and the explorer's scripts, as the screens emit them
		final String ctx = scripts(UIComponentWriter.class, w -> FormHtml.contextualReturn((UIComponentWriter) w, null, "/root/Asset|1", "/root/Asset|new"));
		check(ctx.contains("var S=ftdcStore('')") && ctx.contains("S.get('session',key)") && ctx.contains("S.set('session',key,'',state)") && ctx.contains("S.remove('session',key)")
			&& !ctx.contains("sessionStorage") && !ctx.contains("localStorage"), "the way back to the explorer reads and writes the user's key only: " + ctx);
		final CatalogExplorerUserService explorer = new CatalogExplorerUserService("assets");
		final String explorerScripts = scripts(UserServicePaneWriter.class, w -> {
			explorer.script((UserServicePaneWriter) w, "source");
			explorer.productScripts((UserServicePaneWriter) w);
		});
		check(explorerScripts.startsWith(helper), "the explorer opens with the helper");
		check(explorerScripts.contains("S.set('local','ftcxView'") && explorerScripts.contains("S.take('session','ftcxFilter')") && explorerScripts.contains("S.set('session','ftcxFilter'")
			&& explorerScripts.contains("S.set('session','ftdcOrigin'") && explorerScripts.contains(".set('session','ftdcOrigin','',{id:a.dataset.originNew"), "view, filter hand-over (taken once) and origin go through the store");
		check(!explorerScripts.replace(helper, "").contains("sessionStorage") && !explorerScripts.replace(helper, "").contains("localStorage"), "no raw storage in the explorer's own scripts");
		System.out.println("PASS: BrowserStorageTest");
	}

	/** What a screen adds with {@code addJS_cr}, in order. */
	private static String scripts(final Class<?> pWriter, final java.util.function.Consumer<Object> pScreen)
	{
		final StringBuilder out = new StringBuilder();
		final Object writer = Proxy.newProxyInstance(BrowserStorageTest.class.getClassLoader(), new Class<?>[] { pWriter }, new InvocationHandler()
		{
			@Override
			public Object invoke(final Object pProxy, final Method pMethod, final Object[] pArgs)
			{
				if ("addJS_cr".equals(pMethod.getName())) out.append(pArgs[0]).append('\n');
				return pProxy;
			}
		});
		pScreen.accept(writer);
		return out.toString();
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition) throw new AssertionError(pMessage);
	}
}
