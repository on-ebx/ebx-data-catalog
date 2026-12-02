package com.on.ebx.catalog.ebx;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationHome;
import com.onwbp.adaptation.AdaptationName;
import com.onwbp.adaptation.AdaptationReference;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.base.text.UserMessage;
import com.onwbp.base.text.UserMessageLocalized;
import com.orchestranetworks.instance.HomeKey;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.SchemaNode;
import com.orchestranetworks.service.LoggingCategory;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ProcedureResult;
import com.orchestranetworks.service.Profile;
import com.orchestranetworks.service.ProgrammaticService;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Creates the {@code DataMarketplace} advanced perspective at start-up when no perspective of that key exists, from the definition
 * packaged with the module ({@code com/on/ebx/catalog/ebx/perspective/DataMarketplace.json}, a copy of
 * {@code tools/perspective/DataMarketplace.json}): menu, theme, Atlas icon, type and the entry opened first. A perspective that
 * exists is never read nor written: what an administrator changed, moved or removed stays. Deleting the perspective is how to get
 * the packaged one back, at the next start.
 *
 * <p>{@code -Debx.catalog.perspective}: {@code true} (default), {@code false} (nothing installed), {@code replace} (the existing
 * perspective is deleted and installed again at this start; the property must then be set back, or each start replaces it).
 *
 * <p>A perspective is a child dataset of ON EBX's {@code ebx-manager} dataset, its menu the rows of a table of that child: both are
 * written through the public procedure API, as the perspective-admin module does. An action placed at the root of a menu, next to
 * sections, is not drawn on 6.3.0: the definition is refused if it has one.
 */
public final class PerspectiveInstaller
{
	public static final String KEY = "DataMarketplace";
	static final String RESOURCE = "/com/on/ebx/catalog/ebx/perspective/DataMarketplace.json";
	static final String PROPERTY = "ebx.catalog.perspective";

	private static final HomeKey MANAGER_HOME = HomeKey.forBranchName("ebx-manager");
	private static final AdaptationName MANAGER_ROOT = AdaptationName.forName("ebx-manager");
	private static final Path MENU = Path.parse("/domain/menuItem");
	private static final Path ACTIVATED = Path.parse("/domain/properties/activated");
	private static final Path PERSPECTIVE_TYPE = Path.parse("/domain/properties/perspectiveType");
	private static final Path DEFAULT_SELECTION = Path.parse("/domain/properties/defaultSelection");
	private static final String CUSTOM_CSS = "/domain/customCSS/";
	private static final Path ID = Path.parse("id");
	private static final Path TYPE = Path.parse("type");
	private static final Path PARENT = Path.parse("parent");
	private static final Path ORDER = Path.parse("order");
	private static final Path TOP_SEPARATOR = Path.parse("hasTopSeparator");
	private static final Path ICON_TYPE = Path.parse("icon/type");
	private static final Path ICON_REFERENCE = Path.parse("icon/reference");
	private static final Path ACTION_TYPE = Path.parse("action/type");
	private static final Path SERVICE_KEY = Path.parse("action/serviceKey");
	private static final Path SERVICE_PARAMETERS = Path.parse("action/serviceParameters");
	private static final Path LABELS = Path.parse("label/localizedDocumentations");

	private PerspectiveInstaller()
	{
	}

	/** The perspective as the definition describes it. */
	public static final class Definition
	{
		public String key;
		public String labelEn;
		public String labelFr;
		public boolean activated = true;
		public String perspectiveType;
		/** English label of the action opened first; null for ON EBX's default. */
		public String defaultSelection;
		/** Fields of {@code /domain/customCSS} by name, values as text. */
		public final Map<String, String> theme = new LinkedHashMap<String, String>();
		public final List<Item> items = new ArrayList<Item>();

		/** Every entry, sections and actions, depth first. */
		public List<Item> all()
		{
			final List<Item> out = new ArrayList<Item>();
			Item.walk(this.items, out);
			return out;
		}
	}

	/** One entry of the menu: a section with its children, or an action. */
	public static final class Item
	{
		public boolean section;
		public String labelEn;
		public String labelFr;
		public String iconUrl;
		public String iconCss;
		public boolean topSeparator;
		/** A generic action: its service key and parameters as given. */
		public String serviceKey;
		public final List<String[]> parameters = new ArrayList<String[]>();
		/** A table opened in ON EBX's own view: dataspace, dataset, table path. */
		public String dataspace;
		public String dataset;
		public String xpath;
		public final List<Item> children = new ArrayList<Item>();

		static void walk(final List<Item> pItems, final List<Item> pOut)
		{
			for (final Item item : pItems)
			{
				pOut.add(item);
				Item.walk(item.children, pOut);
			}
		}
	}

	/** Reads the definition packaged with the module. */
	public static Definition packaged() throws Exception
	{
		final InputStream in = PerspectiveInstaller.class.getResourceAsStream(PerspectiveInstaller.RESOURCE);
		if (in == null)
		{
			throw new IllegalStateException(PerspectiveInstaller.RESOURCE + " is not in the module");
		}
		try
		{
			return PerspectiveInstaller.parse(new ObjectMapper().readTree(in));
		}
		finally
		{
			in.close();
		}
	}

	/** Reads a definition and checks it: every action routed, no action at the root, the entry opened first found. */
	public static Definition parse(final JsonNode pRoot)
	{
		final Definition definition = new Definition();
		definition.key = PerspectiveInstaller.text(pRoot, "key");
		definition.labelEn = PerspectiveInstaller.text(pRoot, "labelEn");
		definition.labelFr = PerspectiveInstaller.text(pRoot, "labelFr");
		definition.activated = !pRoot.has("activated") || pRoot.get("activated").asBoolean();
		definition.perspectiveType = PerspectiveInstaller.text(pRoot, "perspectiveType");
		definition.defaultSelection = PerspectiveInstaller.text(pRoot, "defaultSelection");
		final JsonNode theme = pRoot.path("theme");
		for (final Iterator<Map.Entry<String, JsonNode>> it = theme.fields(); it.hasNext();)
		{
			final Map.Entry<String, JsonNode> field = it.next();
			if (!field.getValue().isNull())
			{
				definition.theme.put(field.getKey(), field.getValue().asText());
			}
		}
		for (final JsonNode node : pRoot.path("items"))
		{
			final Item item = PerspectiveInstaller.item(node);
			if (!item.section)
			{
				throw new IllegalArgumentException("action \"" + item.labelEn + "\" is at the root of the menu, where ON EBX does not draw it: put it in a section");
			}
			definition.items.add(item);
		}
		if (definition.key == null || definition.items.isEmpty())
		{
			throw new IllegalArgumentException("a perspective needs a key and at least one section");
		}
		if (definition.defaultSelection != null && PerspectiveInstaller.find(definition, definition.defaultSelection) == null)
		{
			throw new IllegalArgumentException("defaultSelection \"" + definition.defaultSelection + "\" is not the English label of an action");
		}
		return definition;
	}

	/** The action whose English label is given, or null. */
	public static Item find(final Definition pDefinition, final String pLabelEn)
	{
		for (final Item item : pDefinition.all())
		{
			if (!item.section && pLabelEn.equals(item.labelEn))
			{
				return item;
			}
		}
		return null;
	}

	private static Item item(final JsonNode pNode)
	{
		final Item item = new Item();
		final String type = PerspectiveInstaller.text(pNode, "type");
		item.section = "section".equals(type) || "group".equals(type);
		item.labelEn = PerspectiveInstaller.text(pNode, "labelEn");
		item.labelFr = PerspectiveInstaller.text(pNode, "labelFr");
		item.iconUrl = PerspectiveInstaller.text(pNode, "iconUrl");
		item.iconCss = PerspectiveInstaller.text(pNode, "iconCss");
		item.topSeparator = pNode.path("hasTopSeparator").asBoolean(false);
		if (item.section)
		{
			if (item.labelEn == null)
			{
				throw new IllegalArgumentException("a section has no label");
			}
			for (final JsonNode child : pNode.path("children"))
			{
				item.children.add(PerspectiveInstaller.item(child));
			}
			return item;
		}
		if (!"action".equals(type))
		{
			throw new IllegalArgumentException("menu entry of unknown type \"" + type + "\"");
		}
		item.serviceKey = PerspectiveInstaller.text(pNode, "serviceKey");
		for (final JsonNode parameter : pNode.path("parameters"))
		{
			item.parameters.add(new String[] { PerspectiveInstaller.text(parameter, "name"), PerspectiveInstaller.text(parameter, "value") });
		}
		item.dataspace = PerspectiveInstaller.text(pNode, "dataspace");
		item.dataset = PerspectiveInstaller.text(pNode, "dataset");
		item.xpath = PerspectiveInstaller.text(pNode, "xpath");
		if (item.serviceKey == null && (item.dataspace == null || item.dataset == null || item.xpath == null))
		{
			throw new IllegalArgumentException("action \"" + item.labelEn + "\" has neither a service key nor a table (dataspace, dataset, xpath)");
		}
		if (item.serviceKey != null && item.labelEn == null)
		{
			throw new IllegalArgumentException("action with service " + item.serviceKey + " has no label");
		}
		return item;
	}

	private static String text(final JsonNode pNode, final String pField)
	{
		final JsonNode value = pNode.get(pField);
		return value == null || value.isNull() ? null : value.asText();
	}

	/** At start-up: installs the perspective when it is missing (or replaces it when asked). Never throws. */
	public static void install(final Repository pRepository, final Session pSession, final LoggingCategory pLog)
	{
		final String mode = System.getProperty(PerspectiveInstaller.PROPERTY, "true").trim();
		if ("false".equalsIgnoreCase(mode))
		{
			pLog.info("[data-catalog] perspective " + PerspectiveInstaller.KEY + " not installed: -D" + PerspectiveInstaller.PROPERTY + "=false");
			return;
		}
		final boolean replace = "replace".equalsIgnoreCase(mode);
		try
		{
			final AdaptationHome home = pRepository.lookupHome(PerspectiveInstaller.MANAGER_HOME);
			final Adaptation parent = home == null ? null : home.findAdaptationOrNull(PerspectiveInstaller.MANAGER_ROOT);
			if (parent == null)
			{
				pLog.warn("[data-catalog] perspective " + PerspectiveInstaller.KEY + " not installed: ON EBX's ebx-manager dataset is not available");
				return;
			}
			final Adaptation existing = home.findAdaptationOrNull(AdaptationName.forName(PerspectiveInstaller.KEY));
			if (existing != null && !replace)
			{
				pLog.info("[data-catalog] perspective " + PerspectiveInstaller.KEY + " already there, left as it is (delete it to get the packaged one back at"
					+ " the next start)");
				return;
			}
			final Definition definition = PerspectiveInstaller.packaged();
			if (existing != null)
			{
				// in a transaction of its own: a perspective deleted and created again in one transaction comes out unreadable, even for
				// an administrator
				final ProcedureResult deleted = ProgrammaticService.createForSession(pSession, home).execute(pContext -> {
					pContext.setAllPrivileges(true);
					pContext.doDelete(existing.getAdaptationName(), false);
				});
				if (deleted.hasFailed())
				{
					pLog.error("[data-catalog] perspective " + PerspectiveInstaller.KEY + " not replaced: " + deleted.getExceptionFullMessage(Locale.ENGLISH));
					return;
				}
			}
			final int[] counts = { 0, 0 };
			final List<String> skipped = new ArrayList<String>();
			final ProcedureResult result = ProgrammaticService.createForSession(pSession, home).execute(pContext -> {
				pContext.setAllPrivileges(true);
				final Adaptation child = pContext.doCreateChild(parent.getAdaptationName(), AdaptationReference.forPersistentName(definition.key),
					Profile.ADMINISTRATOR);
				pContext.setInstanceLabel(child, PerspectiveInstaller.name(definition));
				final AdaptationTable menu = child.getTable(PerspectiveInstaller.MENU);
				final Map<Item, String> ids = new LinkedHashMap<Item, String>();
				counts[0] = PerspectiveInstaller.create(pContext, menu, definition.items, null, ids);
				final ValueContextForUpdate properties = pContext.getContext(child.getAdaptationName());
				properties.setValue(Boolean.valueOf(definition.activated), PerspectiveInstaller.ACTIVATED);
				final SchemaNode root = child.getSchemaNode();
				if (definition.perspectiveType != null)
				{
					PerspectiveInstaller.setText(properties, root, PerspectiveInstaller.PERSPECTIVE_TYPE, definition.perspectiveType, skipped);
				}
				if (definition.defaultSelection != null)
				{
					properties.setValue(ids.get(PerspectiveInstaller.find(definition, definition.defaultSelection)), PerspectiveInstaller.DEFAULT_SELECTION);
				}
				for (final Map.Entry<String, String> entry : definition.theme.entrySet())
				{
					if (PerspectiveInstaller.setText(properties, root, Path.parse(PerspectiveInstaller.CUSTOM_CSS + entry.getKey()), entry.getValue(), skipped))
					{
						counts[1]++;
					}
				}
				pContext.doModifyContent(child, properties);
			});
			if (result.hasFailed())
			{
				pLog.error("[data-catalog] perspective " + PerspectiveInstaller.KEY + " not installed: " + result.getExceptionFullMessage(Locale.ENGLISH));
				return;
			}
			pLog.info("[data-catalog] perspective " + PerspectiveInstaller.KEY + (existing != null ? " replaced (" : " installed (") + counts[0]
				+ " menu items, " + counts[1] + " theme settings)" + (replace ? "; set -D" + PerspectiveInstaller.PROPERTY
					+ " back to true, or each start replaces it" : ""));
			if (!skipped.isEmpty())
			{
				pLog.warn("[data-catalog] perspective " + PerspectiveInstaller.KEY + ": settings this ON EBX version does not have, left out: " + skipped);
			}
		}
		catch (final Exception ex)
		{
			pLog.error("[data-catalog] perspective " + PerspectiveInstaller.KEY + " not installed: " + ex);
		}
	}

	/** Writes a text into a field of the perspective's dataset, converted to the field's type. @return false when the field does not exist */
	private static boolean setText(final ValueContextForUpdate pProperties, final SchemaNode pRoot, final Path pPath, final String pText,
		final List<String> pSkipped)
	{
		final SchemaNode node = pRoot.getNode(pPath);
		if (node == null)
		{
			pSkipped.add(pPath.format());
			return false;
		}
		pProperties.setValue(node.parseXsString(pText), pPath);
		return true;
	}

	private static int create(final ProcedureContext pContext, final AdaptationTable pMenu, final List<Item> pItems, final String pParent,
		final Map<Item, String> pIds) throws Exception
	{
		int count = 0;
		int order = 1000;
		for (final Item item : pItems)
		{
			final ValueContextForUpdate row = pContext.getContextForNewOccurrence(pMenu);
			row.setValue(item.section ? "section" : "action", PerspectiveInstaller.TYPE);
			if (pParent != null)
			{
				row.setValue(pParent, PerspectiveInstaller.PARENT);
			}
			row.setValue(Integer.valueOf(order), PerspectiveInstaller.ORDER);
			row.setValue(Boolean.valueOf(item.topSeparator), PerspectiveInstaller.TOP_SEPARATOR);
			if (item.iconCss != null && item.iconCss.trim().length() > 0)
			{
				row.setValue("css", PerspectiveInstaller.ICON_TYPE);
				row.setValue(item.iconCss, PerspectiveInstaller.ICON_REFERENCE);
			}
			else if (item.iconUrl != null)
			{
				row.setValue("url", PerspectiveInstaller.ICON_TYPE);
				row.setValue(item.iconUrl, PerspectiveInstaller.ICON_REFERENCE);
			}
			if (item.labelEn != null || item.labelFr != null)
			{
				final SchemaNode labels = row.getNode(PerspectiveInstaller.LABELS);
				final List<Object> texts = new ArrayList<Object>();
				// the locale of a label is a java.util.Locale, not a text
				texts.add(PerspectiveInstaller.pair(labels, "locale", Locale.forLanguageTag("en-US"), "label", item.labelEn));
				texts.add(PerspectiveInstaller.pair(labels, "locale", Locale.forLanguageTag("fr-FR"), "label", item.labelFr == null ? item.labelEn : item.labelFr));
				row.setValue(texts, PerspectiveInstaller.LABELS);
			}
			if (!item.section)
			{
				row.setValue("S", PerspectiveInstaller.ACTION_TYPE);
				final SchemaNode parameters = row.getNode(PerspectiveInstaller.SERVICE_PARAMETERS);
				final List<Object> values = new ArrayList<Object>();
				if (item.serviceKey != null)
				{
					row.setValue(item.serviceKey, PerspectiveInstaller.SERVICE_KEY);
					for (final String[] parameter : item.parameters)
					{
						values.add(PerspectiveInstaller.pair(parameters, "name", parameter[0], "value", parameter[1]));
					}
				}
				else
				{
					// a table in ON EBX's own view: the built-in "Access data" service; without a label EBX shows the table's
					row.setValue("ebx-root-1.0@default", PerspectiveInstaller.SERVICE_KEY);
					values.add(PerspectiveInstaller.pair(parameters, "name", "service", "value", "@default"));
					values.add(PerspectiveInstaller.pair(parameters, "name", "branch", "value", item.dataspace));
					values.add(PerspectiveInstaller.pair(parameters, "name", "instance", "value", item.dataset));
					values.add(PerspectiveInstaller.pair(parameters, "name", "xpath", "value", item.xpath));
				}
				row.setValue(values, PerspectiveInstaller.SERVICE_PARAMETERS);
			}
			final String id = String.valueOf(pContext.doCreateOccurrence(row, pMenu).get(PerspectiveInstaller.ID));
			pIds.put(item, id);
			count += 1 + PerspectiveInstaller.create(pContext, pMenu, item.children, id, pIds);
			order += 1000;
		}
		return count;
	}

	/** One occurrence of a repeated group of two fields. */
	private static Object pair(final SchemaNode pGroup, final String pFirst, final Object pFirstValue, final String pSecond, final Object pSecondValue)
	{
		final Object occurrence = pGroup.createNewOccurrence();
		pGroup.getNode(Path.parse(pFirst)).executeWrite(pFirstValue, occurrence);
		if (pSecondValue != null)
		{
			pGroup.getNode(Path.parse(pSecond)).executeWrite(pSecondValue, occurrence);
		}
		return occurrence;
	}

	/** The perspective's name in each language of the definition: the English one by default, the French one for French. */
	static UserMessage name(final Definition pDefinition)
	{
		final String en = pDefinition.labelEn == null ? pDefinition.key : pDefinition.labelEn;
		final UserMessageLocalized name = new UserMessageLocalized();
		name.setMessage(en);
		name.setMessage(Locale.forLanguageTag("en-US"), en);
		name.setMessage(Locale.forLanguageTag("fr-FR"), pDefinition.labelFr == null ? en : pDefinition.labelFr);
		return name;
	}
}
