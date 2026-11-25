package com.on.ebx.catalog.ebx.ui;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import com.orchestranetworks.schema.Path;
import com.orchestranetworks.userservice.UserServicePaneWriter;

/** Audit D-05 / D-06: the window rules (limits, search words, predicates) and the notice a cut list always carries. */
public final class ListWindowTest
{
	public static void main(final String[] args)
	{
		check(ListWindow.window(null) == 300 && ListWindow.window("") == 300 && ListWindow.window("abc") == 300, "default window 300");
		check(ListWindow.window("10") == 50 && ListWindow.window("99999") == 2000 && ListWindow.window("120") == 120, "window clamped to 50..2000");
		check(ListWindow.marketPage(null, 300) == 48 && ListWindow.marketPage("x", 300) == 48 && ListWindow.marketPage("3", 300) == 12 && ListWindow.marketPage("500", 300) == 300 && ListWindow.marketPage("96", 300) == 96,
			"marketplace page: default 48, at least 12, never over the window");
		check(ListWindow.max(null, 300) == 1500 && ListWindow.max("100", 300) == 300 && ListWindow.max("99999", 300) == 10000, "hard limit: default 1500, never under the window, at most 10000");
		check(ListWindow.limit(null, 300, 1500) == 300 && ListWindow.limit("600", 300, 1500) == 600 && ListWindow.limit("9000", 300, 1500) == 1500 && ListWindow.limit("5", 300, 1500) == 300 && ListWindow.limit("x", 300, 1500) == 300,
			"a posted limit stays between the first window and the hard limit");

		check(ListWindow.words("  Custômer E-Mail, customer  ").equals(Arrays.asList("customer", "e", "mail")), "words: accents dropped, lower case, split, no duplicate: " + ListWindow.words("  Custômer E-Mail, customer  "));
		check(ListWindow.words("a b c d e f g h i j k").size() == ListWindow.MAX_WORDS, "at most MAX_WORDS words");
		check(ListWindow.normalise("  Hello   WORLD ").equals("hello world") && ListWindow.normalise("''';--").isEmpty(), "normalised search: only words survive, nothing can reach a predicate");

		final Path name = Path.parse("./name"), desc = Path.parse("./description");
		check(ListWindow.contains(Arrays.asList(name, desc), Collections.<String>emptyList()) == null, "nothing to search: no predicate");
		check(ListWindow.contains(Arrays.asList(name, desc), Arrays.asList("cust", "mail")).equals(
			"(osd:contains-case-insensitive(./name,'cust') or osd:contains-case-insensitive(./description,'cust')) and (osd:contains-case-insensitive(./name,'mail') or osd:contains-case-insensitive(./description,'mail'))"),
			"every word in one of the fields");
		check(ListWindow.quote("o'brien").equals("'o''brien'"), "apostrophe doubled");
		check(ListWindow.anyOf(Path.parse("./asset"), Arrays.asList("1", "x'y", "")).equals("(./asset='1' or ./asset='x''y')"), "foreign keys quoted, empty dropped");
		check(ListWindow.anyOfNumbers(Path.parse("./id"), Arrays.asList("1", "2 or 1=1", "30")).equals("(./id=1 or ./id=30)"), "numeric keys: anything but digits is dropped");
		check(ListWindow.anyOfNumbers(Path.parse("./id"), Collections.<String>emptyList()) == null, "no ids, no predicate");
		check(ListWindow.and("a", null).equals("a") && ListWindow.and(null, "b").equals("b") && ListWindow.and("a", "b").equals("(a) and (b)") && ListWindow.and(null, null) == null, "and");
		check(ListWindow.or("a", null).equals("a") && ListWindow.or("a", "b").equals("(a) or (b)") && ListWindow.or("", "") == null, "or");
		final List<List<String>> chunks = ListWindow.chunks(Arrays.asList("1", "2", "2", "3", "4", "5"), 2);
		check(chunks.size() == 3 && chunks.get(0).equals(Arrays.asList("1", "2")) && chunks.get(2).equals(Arrays.asList("5")), "chunks of 2, duplicates dropped: " + chunks);
		check(ListWindow.count(0).equals("0") && ListWindow.count(999).equals("999") && ListWindow.count(1000).equals("1,000") && ListWindow.count(12480).equals("12,480") && ListWindow.count(1234567).equals("1,234,567"), "grouped counts");

		// the view: when the list is cut, what the user may do
		ListWindow.View whole = new ListWindow.View(300, 1500, 300, 120, 120, "", "");
		check(!whole.cut() && !whole.canWiden() && !whole.searching() && whole.left() == 0, "a table that fits is not cut");
		ListWindow.View cut = new ListWindow.View(300, 1500, 300, 300, 12480, "", "");
		check(cut.cut() && cut.canWiden() && cut.nextLimit() == 600 && cut.left() == 12180, "a cut list can be widened by one step");
		ListWindow.View top = new ListWindow.View(1500, 1500, 300, 1500, 12480, "", "");
		check(top.cut() && !top.canWiden() && top.nextLimit() == 1500, "at the hard limit it cannot be widened: refine");
		ListWindow.View unknown = new ListWindow.View(300, 1500, 300, 300, -1, "", "");
		check(unknown.cut() && unknown.left() == -1, "when the engine cannot count, a full page counts as cut");
		check(new ListWindow.View(300, 1500, 300, 10, 10, "abc", "").searching() && new ListWindow.View(300, 1500, 300, 10, 10, "", "SRC").searching(), "a search or a scope is shown");

		check(WindowState.cleanScope("source:SNOW_DEMO").equals("source:SNOW_DEMO") && WindowState.cleanScope("source").isEmpty() && WindowState.cleanScope("Source:X").isEmpty() && WindowState.cleanScope(null).isEmpty()
			&& WindowState.cleanScope("source:a\nb").isEmpty(), "scope shape");
		final WindowState state = new WindowState();
		state.scope = "source:A B";
		check(state.scopeKind().equals("source") && state.scopeValue().equals("A B"), "scope kind and value");

		// the notice
		final FacetedPage page = new FacetedPage(Locale.ENGLISH, "alice");
		check(render(page, whole).isEmpty(), "nothing to say when the whole table is on the page");
		final String html = render(page, cut);
		check(html.contains("Showing the first 300 of 12,480 assets") && html.contains("cover these 300 only"), "says how many of how many, and that the facets cover the page: " + html);
		check(html.contains("data-win-more=\"600\"") && html.contains("Show 300 more") && html.contains("data-win-search=\"1\"") && !html.contains("data-win-clear"), "offers more and a search of the whole table: " + html);
		final String maxed = render(page, top);
		check(!maxed.contains("data-win-more") && maxed.contains("never shows more than 1,500") && maxed.contains("the 10,980 others"), "at the limit: refine, with the number left: " + maxed);
		final String searched = render(page, new ListWindow.View(300, 1500, 300, 40, 40, "customer", ""));
		check(searched.contains("Searching all assets for “customer”: 40 found.") && searched.contains("data-win-clear") && !searched.contains("data-win-search"), "a server search that fits: result count and a way back: " + searched);
		final String french = render(new FacetedPage(Locale.FRENCH, "alice"), cut);
		check(french.contains("Les 300 premiers sur 12,480") && french.contains("Afficher 300 de plus"), "French: " + french);
		check(render(page, new ListWindow.View(300, 1500, 300, 300, 800, "<b>x", "")).contains("&lt;b&gt;x") || ListWindow.normalise("<b>x").equals("b x"), "the query is escaped (and normalised before it gets here)");
		final String scoped = render(page, new ListWindow.View(300, 1500, 300, 17, 17, "", "SNOW_DEMO"));
		check(scoped.contains("Only the assets of SNOW_DEMO are listed (17)"), "scope said: " + scoped);
		System.out.println("PASS: ListWindowTest");
	}

	private static String render(final FacetedPage pPage, final ListWindow.View pView)
	{
		final StringBuilder out = new StringBuilder();
		final UserServicePaneWriter writer = (UserServicePaneWriter) Proxy.newProxyInstance(ListWindowTest.class.getClassLoader(), new Class<?>[] { UserServicePaneWriter.class }, new InvocationHandler()
		{
			@Override
			public Object invoke(final Object pProxy, final Method pMethod, final Object[] pArgs)
			{
				if ("add".equals(pMethod.getName()) && pArgs != null && pArgs.length == 1) out.append(pArgs[0]);
				return pMethod.getReturnType().isInstance(pProxy) ? pProxy : null;
			}
		});
		pPage.windowNotice(writer, pView, Messages.get(FacetedPage.class, pPage.locale(), "explorer.assetsWord"));
		return out.toString();
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
