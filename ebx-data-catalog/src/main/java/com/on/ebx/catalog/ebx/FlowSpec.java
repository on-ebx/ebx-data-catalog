package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.PrimaryKey;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.service.ProcedureContext;
import com.orchestranetworks.service.ValueContextForUpdate;

/**
 * Audit D-18 (wave 11): one flow the catalog declares in ebx-connectors (a root mapping, its inputs, its rules and its
 * sub-object mappings), written once and sent either way: as the typed document of the contract's {@code flows.put}
 * ({@link #document}), or, with an older ebx-connectors, as the mapping rows the catalog wrote before ({@link #write}).
 * Both ways give the same mapping: same label, fields, inputs (in order), rules (positions 10, 20...) and children.
 */
final class FlowSpec
{
	final String label;
	final String operation;
	final String direction;
	final String description;
	final Path table;
	/** feed of a root mapping ({@code itemsPath} + {@code keyPredicate}, created with {@code createIfMissing}) */
	String itemsPath;
	String keyPredicate;
	Boolean createIfMissing;
	/** sub-object mapping: the collection read from the parent's document, the link field and the key fields */
	String collectionPath;
	String parentLinkField;
	String childKeyFields;
	final Map<String, String> inputs = new LinkedHashMap<String, String>();
	/** {source path, target path, transformation, policy}; empty strings for none */
	final List<String[]> rules = new ArrayList<String[]>();
	final List<FlowSpec> children = new ArrayList<FlowSpec>();

	FlowSpec(final String pLabel, final String pOperation, final String pDirection, final String pDescription, final Path pTable)
	{
		this.label = pLabel;
		this.operation = pOperation;
		this.direction = pDirection;
		this.description = pDescription;
		this.table = pTable;
	}

	static FlowSpec inbound(final String pLabel, final String pOperation, final String pDescription, final Path pTable)
	{
		return new FlowSpec(pLabel, pOperation, "INBOUND", pDescription, pTable);
	}

	static FlowSpec outbound(final String pLabel, final String pOperation, final String pDescription, final Path pTable)
	{
		return new FlowSpec(pLabel, pOperation, "OUTBOUND", pDescription, pTable);
	}

	/** A feed: one record per item of {@code pItemsPath}, found by {@code pKeyPredicate}, created when missing. */
	FlowSpec feed(final String pItemsPath, final String pKeyPredicate)
	{
		this.itemsPath = pItemsPath;
		this.keyPredicate = pKeyPredicate;
		this.createIfMissing = Boolean.TRUE;
		return this;
	}

	FlowSpec createIfMissing(final boolean pCreate)
	{
		this.createIfMissing = Boolean.valueOf(pCreate);
		return this;
	}

	FlowSpec input(final String pName, final String pExpression)
	{
		this.inputs.put(pName, pExpression);
		return this;
	}

	FlowSpec rules(final String[][] pRules)
	{
		for (final String[] rule : pRules)
		{
			this.rules.add(rule);
		}
		return this;
	}

	/** Adds a sub-object mapping (same connector, operation and direction as this one). */
	FlowSpec child(final FlowSpec pChild, final String pCollectionPath, final String pParentLinkField, final String pChildKeyFields)
	{
		pChild.collectionPath = pCollectionPath;
		pChild.parentLinkField = pParentLinkField;
		pChild.childKeyFields = pChildKeyFields;
		this.children.add(pChild);
		return this;
	}

	/** Number of mappings this flow is made of (itself and its children). */
	int mappings()
	{
		int n = 1;
		for (final FlowSpec child : this.children)
		{
			n += child.mappings();
		}
		return n;
	}

	/**
	 * The flow document of the contract's {@code flows.put} for this flow on that connector. Pure. The root carries no
	 * label (the key is the label); a child carries its own, by which Connectors matches it under its parent.
	 */
	ObjectNode document(final String pConnector)
	{
		return this.document(pConnector, true);
	}

	private ObjectNode document(final String pConnector, final boolean pRoot)
	{
		final ObjectNode out = ConnectorsContractClient.MAPPER.createObjectNode();
		if (!pRoot)
		{
			out.put("label", this.label);
		}
		out.put("connector", pConnector);
		out.put("operation", this.operation);
		out.put("direction", this.direction);
		out.put("description", this.description);
		out.put("dataspace", CatalogPaths.DATASPACE);
		out.put("dataset", CatalogPaths.DATASET);
		out.put("tablePath", this.table.format());
		out.put("active", true);
		if (!pRoot)
		{
			out.put("collectionPath", this.collectionPath);
			out.put("parentLinkField", this.parentLinkField);
			out.put("childKeyFields", this.childKeyFields);
			out.put("deleteMissing", false);
		}
		else if (this.itemsPath != null)
		{
			out.put("itemsPath", this.itemsPath);
			out.put("keyPredicate", this.keyPredicate);
		}
		if (pRoot && this.createIfMissing != null)
		{
			out.put("createIfMissing", this.createIfMissing.booleanValue());
		}
		final ObjectNode inputs = out.putObject("inputs");
		for (final Map.Entry<String, String> input : this.inputs.entrySet())
		{
			if (input.getValue() == null || input.getValue().isEmpty())
			{
				inputs.putNull(input.getKey());
			}
			else
			{
				inputs.put(input.getKey(), input.getValue());
			}
		}
		final ArrayNode rules = out.putArray("rules");
		int position = 10;
		for (final String[] rule : this.rules)
		{
			final ObjectNode r = rules.addObject();
			r.put("position", position);
			if (!rule[0].isEmpty())
			{
				r.put("sourcePath", rule[0]);
			}
			r.put("targetPath", rule[1]);
			if (!rule[2].isEmpty())
			{
				r.put("transformation", rule[2]);
			}
			r.put("policy", rule[3]);
			r.put("active", true);
			position += 10;
		}
		final ArrayNode children = out.putArray("children");
		for (final FlowSpec child : this.children)
		{
			children.add(child.document(pConnector, false));
		}
		return out;
	}

	/** The fallback for an older ebx-connectors: writes this flow as mapping rows, in the current procedure; returns the root's id. */
	int write(final ProcedureContext pContext, final Adaptation pConnectors, final String pConnector) throws Exception
	{
		return this.write(pContext, pConnectors, pConnector, null);
	}

	private int write(final ProcedureContext pContext, final Adaptation pConnectors, final String pConnector, final Integer pParent) throws Exception
	{
		final int id = pParent != null
			? CatalogFlows.mapping(pContext, pConnectors, pConnector, this.operation, this.label, this.description, this.table, pParent, this.collectionPath,
				this.parentLinkField, this.childKeyFields, null, null, this.direction)
			: CatalogFlows.mapping(pContext, pConnectors, pConnector, this.operation, this.label, this.description, this.table, null, null, null, null,
				this.itemsPath, this.keyPredicate, this.direction);
		if (pParent == null && Boolean.FALSE.equals(this.createIfMissing))
		{
			// never create a record from this feed (CatalogFlows.mapping wrote true with the feed)
			final Adaptation row = pConnectors.getTable(CatalogFlows.MAPPING).lookupAdaptationByPrimaryKey(PrimaryKey.parseString(String.valueOf(id)));
			final ValueContextForUpdate noCreate = pContext.getContext(row.getAdaptationName());
			noCreate.setValueFromXsString("false", ConnectorsContract.Mapping.CREATE_IF_MISSING);
			pContext.doModifyContent(row, noCreate);
		}
		for (final Map.Entry<String, String> input : this.inputs.entrySet())
		{
			CatalogFlows.input(pContext, pConnectors, id, input.getKey(), input.getValue());
		}
		if (!this.rules.isEmpty())
		{
			CatalogFlows.rules(pContext, pConnectors, id, this.rules.toArray(new String[this.rules.size()][]));
		}
		for (final FlowSpec child : this.children)
		{
			child.write(pContext, pConnectors, pConnector, Integer.valueOf(id));
		}
		return id;
	}
}
