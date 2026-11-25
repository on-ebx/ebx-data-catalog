package com.on.ebx.catalog.ebx.ui;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

import com.orchestranetworks.ui.perspective.Perspective;
import com.orchestranetworks.ui.perspective.PerspectiveTheme;

/** Audit D-26 (theme): the perspective's colours as CSS tokens - sanitizing, readable text, missing theme. */
public final class ThemeTokensTest
{
	public static void main(final String[] args)
	{
		names();
		sanitizing();
		contrast();
		missing();
		ink();
		tokens();
		hostile();
		System.out.println("PASS ThemeTokensTest");
	}

	/** The names the three modules share. */
	private static void names()
	{
		check(String.join(",", ThemeTokens.NAMES).equals("--ebx-main,--ebx-main-text,--ebx-main-ink,--ebx-focus,--ebx-header,--ebx-header-text,--ebx-second-header,--ebx-button,"
			+ "--ebx-button-text,--ebx-table-header,--ebx-table-odd,--ebx-table-even,--ebx-table-border,--ebx-selection"), "token names");
	}

	private static void sanitizing()
	{
		check("#abc".equals(ThemeTokens.sanitize("#ABC")), "short hex, lower case");
		check("#0f766e".equals(ThemeTokens.sanitize("  #0F766E ")), "hex trimmed");
		check("#0f766e".equals(ThemeTokens.sanitize("0f766e")), "bare hex gets its #");
		check("rgb(1,2,3)".equals(ThemeTokens.sanitize("rgb( 1 , 2 ,3 )")), "rgb normalized");
		check("rebeccapurple".equals(ThemeTokens.sanitize("RebeccaPurple")), "named colour");
		for (final String bad : new String[] { null, "", "   ", "transparent", "currentColor", "#12345", "#1234567", "#ggg", "rgb(300,0,0)", "rgba(0,0,0,.5)",
			"hsl(10,10%,10%)", "red;}body{display:none", "url(javascript:x)", "expression(alert(1))", "var(--x)", "red</style><script>", "notacolour" })
		{
			check(ThemeTokens.sanitize(bad) == null, "refused: " + bad);
		}
	}

	private static void contrast()
	{
		check(Math.abs(ThemeTokens.contrast("#fff", "#000") - 21) < 0.001, "white on black is 21");
		check(Math.abs(ThemeTokens.contrast("white", "#ffffff") - 1) < 0.001, "named equals hex");
		check(ThemeTokens.contrast("#767676", "#ffffff") >= 4.5 && ThemeTokens.contrast("#777777", "#ffffff") < 4.5, "the 4.5 boundary on white");
		check("#ffffff".equals(ThemeTokens.readableText("#0f766e", "#99f6e4")), "unreadable theme text replaced by white on a dark colour");
		check("#000000".equals(ThemeTokens.readableText("#fde68a", "#ffffff")), "unreadable theme text replaced by black on a light colour");
		check("#f0fdfa".equals(ThemeTokens.readableText("#0f766e", "#f0fdfa")), "readable theme text kept");
		check("#000000".equals(ThemeTokens.readableText("#777777", null)), "no theme text: the better of black and white");
		for (final String bg : new String[] { "#777777", "#808080", "#ff0000", "#00ff00", "#0000ff", "#7f7f7f", "#ffd700" })
		{
			check(ThemeTokens.contrast(bg, ThemeTokens.readableText(bg, null)) >= 4.5, "computed text readable on " + bg);
		}
	}

	/** The main colour as text on white: darkened until readable, hue kept; a dark colour unchanged. */
	private static void ink()
	{
		for (final String light : new String[] { "#FFEB3B", "#00AAFF", "yellow", "rgb(0,255,255)", "#ffffff" })
		{
			final String ink = ThemeTokens.ink(ThemeTokens.sanitize(light));
			check(ThemeTokens.contrast(ink, "#ffffff") >= 4.5, "ink readable on white for " + light + ": " + ink);
			check(ThemeTokens.contrast(ink, "#ffffff") < 5.2 || "#ffffff".equals(light), "ink darkened no further than needed for " + light + ": " + ink);
		}
		final int[] yellow = ThemeTokens.rgb(ThemeTokens.ink("#ffeb3b"));
		check(yellow[0] >= yellow[1] && yellow[1] > yellow[2], "yellow stays a yellow hue: " + ThemeTokens.ink("#ffeb3b"));
		final int[] cyan = ThemeTokens.rgb(ThemeTokens.ink("#00aaff"));
		check(cyan[0] == 0 && cyan[2] > cyan[1] && cyan[1] > 0, "light cyan stays the same blue: " + ThemeTokens.ink("#00aaff"));
		check("#1e3a8a".equals(ThemeTokens.ink("#1e3a8a")), "dark navy unchanged");
		check("navy".equals(ThemeTokens.ink("navy")), "a readable name unchanged");
		final Map<String, String> colours = new HashMap<String, String>();
		colours.put("getMainColor", "#00AAFF");
		final String declarations = ThemeTokens.declarations(theme(colours));
		check(declarations.startsWith("--ebx-main:#00aaff;--ebx-main-text:#000000;--ebx-main-ink:#") && !declarations.contains("--ebx-main-ink:#00aaff"), "ink emitted with main: " + declarations);
		colours.clear();
		colours.put("getFocusColor", "#2563eb");
		check(!ThemeTokens.declarations(theme(colours)).contains("--ebx-main-ink"), "no ink without main");
	}

	private static void missing()
	{
		check(ThemeTokens.style((Perspective) null).isEmpty(), "no perspective, no style");
		check(ThemeTokens.declarations((PerspectiveTheme) null).isEmpty(), "no theme, no declarations");
		check(ThemeTokens.style(perspective(null)).isEmpty(), "a perspective without theme gives nothing");
		check(ThemeTokens.style(perspective(theme(new HashMap<String, String>()))).isEmpty(), "a theme with no colour gives nothing");
		check(ThemeTokens.queryValue(null).isEmpty(), "no help-link parameter without theme");
		final Perspective broken = (Perspective) Proxy.newProxyInstance(ThemeTokensTest.class.getClassLoader(), new Class<?>[] { Perspective.class },
			(p, m, a) -> { throw new IllegalStateException("not ready"); });
		check(ThemeTokens.style(broken).isEmpty(), "a perspective that throws gives nothing");
	}

	private static void tokens()
	{
		final Map<String, String> colours = new HashMap<String, String>();
		colours.put("getMainColor", "#0F766E");
		colours.put("getMainTextIconColor", "#99f6e4"); // too pale on the main colour: replaced
		colours.put("getFocusColor", "orange");
		colours.put("getHeaderColor", "#1e293b");
		colours.put("getHeaderTextColor", "#f8fafc");
		colours.put("getSecondHeaderColor", "rgb(241,245,249)");
		colours.put("getButtonsHighlightColor", "#fde68a");
		colours.put("getButtonsHighlightTextColor", "#ffffff"); // white on pale yellow: replaced by black
		colours.put("getTableHeaderBackgroundColor", "#f1f5f9");
		colours.put("getTableOddBackgroundColor", "#ffffff");
		colours.put("getTableEvenBackgroundColor", "#334155"); // dark row: the screens write dark text on it, dropped
		colours.put("getTableBodyInnerHorizontalBordersColor", "transparent"); // refused: the outer border is used
		colours.put("getTableBodyOuterBorderColor", "#cbd5e1");
		colours.put("getPerspectiveNavigationPaneSelectionColor", "#ccfbf1");
		final String declarations = ThemeTokens.declarations(theme(colours));
		check(declarations.equals("--ebx-main:#0f766e;--ebx-main-text:#ffffff;--ebx-main-ink:#0f766e;--ebx-focus:orange;--ebx-header:#1e293b;--ebx-header-text:#f8fafc;"
			+ "--ebx-second-header:rgb(241,245,249);--ebx-button:#fde68a;--ebx-button-text:#000000;--ebx-table-header:#f1f5f9;--ebx-table-odd:#ffffff;"
			+ "--ebx-table-border:#cbd5e1;--ebx-selection:#ccfbf1;"), "declarations: " + declarations);
		final String style = ThemeTokens.style(perspective(theme(colours)));
		check(style.equals("<style>:root{" + declarations + "}</style>"), "style block");
		check(ThemeTokens.queryValue(perspective(theme(colours))).startsWith("--ebx-main%3A%230f766e%3B"), "help-link parameter URL-encoded");

		final Map<String, String> partial = new HashMap<String, String>();
		partial.put("getButtonsHighlightTextColor", "#000000"); // text without its background: nothing
		partial.put("getFocusColor", "#2563eb");
		check(ThemeTokens.declarations(theme(partial)).equals("--ebx-focus:#2563eb;"), "only what the theme gives");
	}

	/** Values that would break out of the style block never reach it; a getter that throws drops its token only. */
	private static void hostile()
	{
		final Map<String, String> colours = new HashMap<String, String>();
		colours.put("getMainColor", "red}</style><script>alert(1)</script>");
		colours.put("getHeaderColor", "#123456;background:url(//evil)");
		colours.put("getFocusColor", "THROW");
		colours.put("getSelection", "#fff");
		colours.put("getPerspectiveNavigationPaneSelectionColor", "#fafafa");
		final String style = ThemeTokens.style(perspective(theme(colours)));
		check(style.equals("<style>:root{--ebx-selection:#fafafa;}</style>"), "hostile values dropped: " + style);
	}

	// ------------------------------------------------------------------ doubles

	private static PerspectiveTheme theme(final Map<String, String> pColours)
	{
		final InvocationHandler handler = (proxy, method, args) -> {
			final String value = pColours.get(method.getName());
			if ("THROW".equals(value))
			{
				throw new IllegalStateException("theme not loaded");
			}
			if (method.getReturnType() == int.class)
			{
				return Integer.valueOf(0);
			}
			return method.getReturnType() == String.class ? value : null;
		};
		return (PerspectiveTheme) Proxy.newProxyInstance(ThemeTokensTest.class.getClassLoader(), new Class<?>[] { PerspectiveTheme.class }, handler);
	}

	private static Perspective perspective(final PerspectiveTheme pTheme)
	{
		return (Perspective) Proxy.newProxyInstance(ThemeTokensTest.class.getClassLoader(), new Class<?>[] { Perspective.class },
			(proxy, method, args) -> "getTheme".equals(method.getName()) ? pTheme : null);
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition) throw new AssertionError(pMessage);
	}
}
