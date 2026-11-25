package com.on.ebx.catalog.ebx.ui;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.orchestranetworks.ui.form.UIFormContext;
import com.orchestranetworks.ui.perspective.Perspective;
import com.orchestranetworks.ui.perspective.PerspectiveTheme;
import com.orchestranetworks.userservice.UserServiceRequest;

/**
 * Audit D-26 (theme): the colours of the perspective that displays a screen, as CSS custom properties.
 * <p>
 * Every stylesheet of the module reads its brand, header, button, table, focus and selection colours as
 * {@code var(--ebx-…, <the module's own colour>)}: a screen written without tokens (no perspective, no theme, a colour
 * the theme leaves empty) looks exactly as before. {@link #style} gives the {@code <style>:root{…}</style>} block a
 * screen writes once; {@link #declarations} the bare list, for a page that cannot inherit it (the lineage pages in an
 * iframe, the help page in a new tab), which applies it itself ({@code www/common/jscripts/catalog/ebx-theme.js}).
 * <p>
 * The values go into a style block: only {@code #rgb}, {@code #rrggbb}, {@code rgb(r,g,b)} and the CSS colour names
 * pass, anything else drops the token. Each background token that carries text gets a text token readable on it
 * (WCAG contrast at least 4.5: the theme's own text colour when it is, black or white otherwise). The surfaces
 * the screens write dark text on (selection, table header and rows) are emitted only when that text stays readable.
 * Token names are the same in the three modules (Data Catalog, Connectors, MDM Factory).
 */
public final class ThemeTokens
{
	public static final String MAIN = "--ebx-main";
	public static final String MAIN_TEXT = "--ebx-main-text";
	/** The main colour as text or a thin line on white: darkened (HSL lightness, same hue) until its contrast reaches 4.5. */
	public static final String MAIN_INK = "--ebx-main-ink";
	public static final String FOCUS = "--ebx-focus";
	public static final String HEADER = "--ebx-header";
	public static final String HEADER_TEXT = "--ebx-header-text";
	public static final String SECOND_HEADER = "--ebx-second-header";
	public static final String BUTTON = "--ebx-button";
	public static final String BUTTON_TEXT = "--ebx-button-text";
	public static final String TABLE_HEADER = "--ebx-table-header";
	public static final String TABLE_ODD = "--ebx-table-odd";
	public static final String TABLE_EVEN = "--ebx-table-even";
	public static final String TABLE_BORDER = "--ebx-table-border";
	public static final String SELECTION = "--ebx-selection";

	/** Every token, in the order they are written. */
	public static final String[] NAMES = { MAIN, MAIN_TEXT, MAIN_INK, FOCUS, HEADER, HEADER_TEXT, SECOND_HEADER, BUTTON, BUTTON_TEXT, TABLE_HEADER, TABLE_ODD, TABLE_EVEN,
		TABLE_BORDER, SELECTION };

	/** The darkest text the screens write on a light surface (record-form.css {@code #172033}). */
	static final String INK = "#172033";

	/** WCAG AA for normal text. */
	static final double READABLE = 4.5;

	private static final Pattern HEX = Pattern.compile("#?([0-9a-f]{3}|[0-9a-f]{6})");
	private static final Pattern RGB = Pattern.compile("rgb\\(\\s*(\\d{1,3})\\s*,\\s*(\\d{1,3})\\s*,\\s*(\\d{1,3})\\s*\\)");

	/** CSS Color 4 named colours, {@code transparent} and {@code currentcolor} excluded (no contrast can be computed). */
	private static final Map<String, String> NAMED = new HashMap<String, String>();
	static
	{
		final String table = "aliceblue:f0f8ff,antiquewhite:faebd7,aqua:00ffff,aquamarine:7fffd4,azure:f0ffff,beige:f5f5dc,bisque:ffe4c4,black:000000,"
			+ "blanchedalmond:ffebcd,blue:0000ff,blueviolet:8a2be2,brown:a52a2a,burlywood:deb887,cadetblue:5f9ea0,chartreuse:7fff00,chocolate:d2691e,"
			+ "coral:ff7f50,cornflowerblue:6495ed,cornsilk:fff8dc,crimson:dc143c,cyan:00ffff,darkblue:00008b,darkcyan:008b8b,darkgoldenrod:b8860b,"
			+ "darkgray:a9a9a9,darkgreen:006400,darkgrey:a9a9a9,darkkhaki:bdb76b,darkmagenta:8b008b,darkolivegreen:556b2f,darkorange:ff8c00,"
			+ "darkorchid:9932cc,darkred:8b0000,darksalmon:e9967a,darkseagreen:8fbc8f,darkslateblue:483d8b,darkslategray:2f4f4f,darkslategrey:2f4f4f,"
			+ "darkturquoise:00ced1,darkviolet:9400d3,deeppink:ff1493,deepskyblue:00bfff,dimgray:696969,dimgrey:696969,dodgerblue:1e90ff,"
			+ "firebrick:b22222,floralwhite:fffaf0,forestgreen:228b22,fuchsia:ff00ff,gainsboro:dcdcdc,ghostwhite:f8f8ff,gold:ffd700,goldenrod:daa520,"
			+ "gray:808080,green:008000,greenyellow:adff2f,grey:808080,honeydew:f0fff0,hotpink:ff69b4,indianred:cd5c5c,indigo:4b0082,ivory:fffff0,"
			+ "khaki:f0e68c,lavender:e6e6fa,lavenderblush:fff0f5,lawngreen:7cfc00,lemonchiffon:fffacd,lightblue:add8e6,lightcoral:f08080,"
			+ "lightcyan:e0ffff,lightgoldenrodyellow:fafad2,lightgray:d3d3d3,lightgreen:90ee90,lightgrey:d3d3d3,lightpink:ffb6c1,lightsalmon:ffa07a,"
			+ "lightseagreen:20b2aa,lightskyblue:87cefa,lightslategray:778899,lightslategrey:778899,lightsteelblue:b0c4de,lightyellow:ffffe0,lime:00ff00,"
			+ "limegreen:32cd32,linen:faf0e6,magenta:ff00ff,maroon:800000,mediumaquamarine:66cdaa,mediumblue:0000cd,mediumorchid:ba55d3,"
			+ "mediumpurple:9370db,mediumseagreen:3cb371,mediumslateblue:7b68ee,mediumspringgreen:00fa9a,mediumturquoise:48d1cc,mediumvioletred:c71585,"
			+ "midnightblue:191970,mintcream:f5fffa,mistyrose:ffe4e1,moccasin:ffe4b5,navajowhite:ffdead,navy:000080,oldlace:fdf5e6,olive:808000,"
			+ "olivedrab:6b8e23,orange:ffa500,orangered:ff4500,orchid:da70d6,palegoldenrod:eee8aa,palegreen:98fb98,paleturquoise:afeeee,"
			+ "palevioletred:db7093,papayawhip:ffefd5,peachpuff:ffdab9,peru:cd853f,pink:ffc0cb,plum:dda0dd,powderblue:b0e0e6,purple:800080,"
			+ "rebeccapurple:663399,red:ff0000,rosybrown:bc8f8f,royalblue:4169e1,saddlebrown:8b4513,salmon:fa8072,sandybrown:f4a460,seagreen:2e8b57,"
			+ "seashell:fff5ee,sienna:a0522d,silver:c0c0c0,skyblue:87ceeb,slateblue:6a5acd,slategray:708090,slategrey:708090,snow:fffafa,"
			+ "springgreen:00ff7f,steelblue:4682b4,tan:d2b48c,teal:008080,thistle:d8bfd8,tomato:ff6347,turquoise:40e0d0,violet:ee82ee,wheat:f5deb3,"
			+ "white:ffffff,whitesmoke:f5f5f5,yellow:ffff00,yellowgreen:9acd32";
		for (final String entry : table.split(","))
		{
			final int colon = entry.indexOf(':');
			ThemeTokens.NAMED.put(entry.substring(0, colon), entry.substring(colon + 1));
		}
	}

	/** One getter of the theme; a getter that throws counts as an empty colour. */
	interface Getter
	{
		String get(PerspectiveTheme pTheme);
	}

	private ThemeTokens()
	{
	}

	// ------------------------------------------------------------------ entry points

	/** The {@code <style>} block of a user service screen; empty when the perspective gives nothing usable. */
	public static String style(final UserServiceRequest pRequest)
	{
		return ThemeTokens.style(ThemeTokens.perspective(pRequest));
	}

	/** The {@code <style>} block of a record form pane; empty when the perspective gives nothing usable. */
	public static String style(final UIFormContext pContext)
	{
		return ThemeTokens.style(ThemeTokens.perspective(pContext));
	}

	/** The {@code <style>} block for a perspective (null: empty). */
	public static String style(final Perspective pPerspective)
	{
		final String declarations = ThemeTokens.declarations(pPerspective);
		return declarations.isEmpty() ? "" : "<style>:root{" + declarations + "}</style>";
	}

	/** {@code --ebx-main:#0f766e;--ebx-main-text:#ffffff;…} for a perspective (null: empty). */
	public static String declarations(final Perspective pPerspective)
	{
		return ThemeTokens.declarations(ThemeTokens.theme(pPerspective));
	}

	/** The declarations of a theme (null: empty). */
	public static String declarations(final PerspectiveTheme pTheme)
	{
		final StringBuilder sb = new StringBuilder();
		for (final Map.Entry<String, String> token : ThemeTokens.tokens(pTheme).entrySet())
		{
			sb.append(token.getKey()).append(':').append(token.getValue()).append(';');
		}
		return sb.toString();
	}

	/** The declarations, URL-encoded for a {@code theme} query parameter (empty when there are none). */
	public static String queryValue(final Perspective pPerspective)
	{
		final String declarations = ThemeTokens.declarations(pPerspective);
		try
		{
			return declarations.isEmpty() ? "" : URLEncoder.encode(declarations, "UTF-8");
		}
		catch (final UnsupportedEncodingException ex)
		{
			return "";
		}
	}

	/** The perspective of a user service request, or null (the request cannot tell). */
	public static Perspective perspective(final UserServiceRequest pRequest)
	{
		try
		{
			return pRequest == null ? null : pRequest.getCurrentPerspective();
		}
		catch (final RuntimeException ex)
		{
			return null;
		}
	}

	/** The perspective of a record form, or null (the form cannot tell). */
	public static Perspective perspective(final UIFormContext pContext)
	{
		try
		{
			return pContext == null ? null : pContext.getCurrentPerspective();
		}
		catch (final RuntimeException ex)
		{
			return null;
		}
	}

	static PerspectiveTheme theme(final Perspective pPerspective)
	{
		try
		{
			return pPerspective == null ? null : pPerspective.getTheme();
		}
		catch (final RuntimeException ex)
		{
			return null;
		}
	}

	// ------------------------------------------------------------------ the tokens

	/** Token name to sanitized value, in {@link #NAMES} order; a token is absent when its colour is missing or refused. */
	static Map<String, String> tokens(final PerspectiveTheme pTheme)
	{
		final Map<String, String> out = new LinkedHashMap<String, String>();
		if (pTheme == null)
		{
			return out;
		}
		ThemeTokens.withText(out, MAIN, MAIN_TEXT, ThemeTokens.read(pTheme, PerspectiveTheme::getMainColor), ThemeTokens.read(pTheme, PerspectiveTheme::getMainTextIconColor));
		if (out.containsKey(MAIN))
		{
			out.put(MAIN_INK, ThemeTokens.ink(out.get(MAIN)));
		}
		ThemeTokens.put(out, FOCUS, ThemeTokens.read(pTheme, PerspectiveTheme::getFocusColor));
		ThemeTokens.withText(out, HEADER, HEADER_TEXT, ThemeTokens.read(pTheme, PerspectiveTheme::getHeaderColor), ThemeTokens.read(pTheme, PerspectiveTheme::getHeaderTextColor));
		ThemeTokens.put(out, SECOND_HEADER, ThemeTokens.read(pTheme, PerspectiveTheme::getSecondHeaderColor));
		ThemeTokens.withText(out, BUTTON, BUTTON_TEXT, ThemeTokens.read(pTheme, PerspectiveTheme::getButtonsHighlightColor),
			ThemeTokens.read(pTheme, PerspectiveTheme::getButtonsHighlightTextColor));
		ThemeTokens.light(out, TABLE_HEADER, ThemeTokens.read(pTheme, PerspectiveTheme::getTableHeaderBackgroundColor));
		ThemeTokens.light(out, TABLE_ODD, ThemeTokens.read(pTheme, PerspectiveTheme::getTableOddBackgroundColor));
		ThemeTokens.light(out, TABLE_EVEN, ThemeTokens.read(pTheme, PerspectiveTheme::getTableEvenBackgroundColor));
		final String border = ThemeTokens.sanitize(ThemeTokens.read(pTheme, PerspectiveTheme::getTableBodyInnerHorizontalBordersColor));
		ThemeTokens.put(out, TABLE_BORDER, border != null ? border : ThemeTokens.read(pTheme, PerspectiveTheme::getTableBodyOuterBorderColor));
		ThemeTokens.light(out, SELECTION, ThemeTokens.read(pTheme, PerspectiveTheme::getPerspectiveNavigationPaneSelectionColor));
		return out;
	}

	private static String read(final PerspectiveTheme pTheme, final Getter pGetter)
	{
		try
		{
			return pGetter.get(pTheme);
		}
		catch (final RuntimeException ex)
		{
			return null;
		}
	}

	private static void put(final Map<String, String> pOut, final String pName, final String pRaw)
	{
		final String value = ThemeTokens.sanitize(pRaw);
		if (value != null)
		{
			pOut.put(pName, value);
		}
	}

	/** A surface the screens write dark text on: kept only when {@link #INK} stays readable on it. */
	private static void light(final Map<String, String> pOut, final String pName, final String pRaw)
	{
		final String value = ThemeTokens.sanitize(pRaw);
		if (value != null && ThemeTokens.contrast(value, ThemeTokens.INK) >= ThemeTokens.READABLE)
		{
			pOut.put(pName, value);
		}
	}

	/** A background and the text written on it: the theme's text when readable, else black or white. */
	private static void withText(final Map<String, String> pOut, final String pName, final String pTextName, final String pRaw, final String pRawText)
	{
		final String background = ThemeTokens.sanitize(pRaw);
		if (background == null)
		{
			return;
		}
		pOut.put(pName, background);
		pOut.put(pTextName, ThemeTokens.readableText(background, ThemeTokens.sanitize(pRawText)));
	}

	/** {@code pPreferred} when its contrast on {@code pBackground} reaches 4.5, else whichever of black and white is higher. */
	static String readableText(final String pBackground, final String pPreferred)
	{
		if (pPreferred != null && ThemeTokens.contrast(pBackground, pPreferred) >= ThemeTokens.READABLE)
		{
			return pPreferred;
		}
		return ThemeTokens.contrast(pBackground, "#ffffff") >= ThemeTokens.contrast(pBackground, "#000000") ? "#ffffff" : "#000000";
	}

	/**
	 * {@code pColour} readable as text on white: unchanged when its contrast already reaches 4.5, else its HSL
	 * lightness lowered (hue and saturation kept) until it does, as {@code #rrggbb}.
	 */
	static String ink(final String pColour)
	{
		if (ThemeTokens.contrast(pColour, "#ffffff") >= ThemeTokens.READABLE)
		{
			return pColour;
		}
		final int[] c = ThemeTokens.rgb(pColour);
		final double r = c[0] / 255.0, g = c[1] / 255.0, b = c[2] / 255.0;
		final double max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b));
		double l = (max + min) / 2;
		final double d = max - min;
		final double s = d == 0 ? 0 : d / (1 - Math.abs(2 * l - 1));
		double h = 0;
		if (d != 0)
		{
			h = max == r ? ((g - b) / d) % 6 : max == g ? (b - r) / d + 2 : (r - g) / d + 4;
			h = (h * 60 + 360) % 360;
		}
		String out = "#000000";
		for (; l >= 0; l -= 0.005)
		{
			out = ThemeTokens.hsl(h, s, Math.max(0, l));
			if (ThemeTokens.contrast(out, "#ffffff") >= ThemeTokens.READABLE)
			{
				return out;
			}
		}
		return "#000000";
	}

	private static String hsl(final double pH, final double pS, final double pL)
	{
		final double c = (1 - Math.abs(2 * pL - 1)) * pS;
		final double x = c * (1 - Math.abs((pH / 60) % 2 - 1));
		final double m = pL - c / 2;
		final double[] rgb = pH < 60 ? new double[] { c, x, 0 } : pH < 120 ? new double[] { x, c, 0 } : pH < 180 ? new double[] { 0, c, x }
			: pH < 240 ? new double[] { 0, x, c } : pH < 300 ? new double[] { x, 0, c } : new double[] { c, 0, x };
		final StringBuilder sb = new StringBuilder("#");
		for (final double v : rgb)
		{
			final int n = (int) Math.round(Math.max(0, Math.min(1, v + m)) * 255);
			sb.append(n < 16 ? "0" : "").append(Integer.toHexString(n));
		}
		return sb.toString();
	}

	// ------------------------------------------------------------------ colours

	/**
	 * A colour that may go into a style block, normalized ({@code #rgb}, {@code #rrggbb} in lower case, {@code rgb(r,g,b)},
	 * a lower-case CSS name), or null. A bare {@code rrggbb} gets its {@code #}.
	 */
	static String sanitize(final String pRaw)
	{
		if (pRaw == null)
		{
			return null;
		}
		final String value = pRaw.trim().toLowerCase(Locale.ROOT);
		if (value.isEmpty() || value.length() > 40)
		{
			return null;
		}
		final Matcher hex = ThemeTokens.HEX.matcher(value);
		if (hex.matches())
		{
			return "#" + hex.group(1);
		}
		final Matcher rgb = ThemeTokens.RGB.matcher(value);
		if (rgb.matches())
		{
			final int r = Integer.parseInt(rgb.group(1));
			final int g = Integer.parseInt(rgb.group(2));
			final int b = Integer.parseInt(rgb.group(3));
			return r > 255 || g > 255 || b > 255 ? null : "rgb(" + r + "," + g + "," + b + ")";
		}
		return ThemeTokens.NAMED.containsKey(value) ? value : null;
	}

	/** Red, green, blue (0-255) of a sanitized colour. */
	static int[] rgb(final String pColour)
	{
		final String value = ThemeTokens.sanitize(pColour);
		if (value == null)
		{
			throw new IllegalArgumentException("not a colour: " + pColour);
		}
		if (value.startsWith("rgb("))
		{
			final Matcher m = ThemeTokens.RGB.matcher(value);
			m.matches();
			return new int[] { Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)) };
		}
		String hex = value.startsWith("#") ? value.substring(1) : ThemeTokens.NAMED.get(value);
		if (hex.length() == 3)
		{
			hex = new String(new char[] { hex.charAt(0), hex.charAt(0), hex.charAt(1), hex.charAt(1), hex.charAt(2), hex.charAt(2) });
		}
		return new int[] { Integer.parseInt(hex.substring(0, 2), 16), Integer.parseInt(hex.substring(2, 4), 16), Integer.parseInt(hex.substring(4, 6), 16) };
	}

	/** WCAG 2 relative luminance. */
	static double luminance(final String pColour)
	{
		final int[] c = ThemeTokens.rgb(pColour);
		return 0.2126 * ThemeTokens.channel(c[0]) + 0.7152 * ThemeTokens.channel(c[1]) + 0.0722 * ThemeTokens.channel(c[2]);
	}

	private static double channel(final int pValue)
	{
		final double s = pValue / 255.0;
		return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
	}

	/** WCAG 2 contrast ratio, 1 to 21. */
	static double contrast(final String pA, final String pB)
	{
		final double a = ThemeTokens.luminance(pA);
		final double b = ThemeTokens.luminance(pB);
		return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
	}
}
