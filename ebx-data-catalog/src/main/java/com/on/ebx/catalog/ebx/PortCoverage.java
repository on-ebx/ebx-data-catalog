package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.on.ebx.catalog.core.CatalogPaths;
import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.Request;
import com.orchestranetworks.schema.Path;

/**
 * Whether an output port publishes exactly its data product. The product lists its tables as member
 * assets; the port lists Connectors root mappings, each publishing one table plus its sub-object
 * mappings (children) as columns of it. The two lists are declared separately and share no foreign
 * key, so this class compares them:
 * <ul>
 * <li>error: an EBX member asset that no mapping of the port publishes (the port would look on time
 * while publishing an incomplete product);</li>
 * <li>error: a mapping (root or child) publishing a table that is not a member asset (data leaving
 * the platform outside the product's owner, tags and sensitivity);</li>
 * <li>error: one table published twice, a mapping id that does not exist, that is inactive, or that
 * is a child (a sub-object is published with its root, never on its own);</li>
 * <li>warning: a child mapping with a {@code childFilter} (only part of the rows is published);</li>
 * <li>warning: a member asset that is not an EBX table (a port publishes EBX data only).</li>
 * </ul>
 * A root mapping whose input {@code crosswalk} is {@code true} (golden-record key table or
 * cross-reference table, resolved to the golden record by the {@code golden}/{@code mdmState}
 * Connectors transformations at publication time) republishes a table another mapping already
 * publishes: it is excluded from the "published twice" check in both directions, but it must still
 * publish a member asset, and it does not by itself cover one.
 * Like {@link CatalogFlows}, it reads the Connectors dataset as data and never calls ebx-connectors
 * code. {@link #compare} is the pure seam {@code PortCoverageTest} exercises.
 */
public final class PortCoverage
{
	private PortCoverage()
	{
	}

	static final Path PARENT = ConnectorsContract.Mapping.PARENT;

	/** A member asset of the product; {@code dataspace}/{@code dataset}/{@code tablePath} are null when it is not an EBX table. */
	static final class Member
	{
		final String label;
		final String dataspace;
		final String dataset;
		final String tablePath;

		Member(final String pLabel, final String pDataspace, final String pDataset, final String pTablePath)
		{
			this.label = pLabel;
			this.dataspace = pDataspace;
			this.dataset = pDataset;
			this.tablePath = PortCoverage.path(pTablePath);
		}

		boolean isEbxTable()
		{
			return this.dataset != null && this.tablePath != null;
		}
	}

	/** A table a mapping of the port publishes; an empty {@code dataspace} matches any dataspace, as in Connectors. */
	static final class Mapped
	{
		final String mappingId;
		final String dataspace;
		final String dataset;
		final String tablePath;
		final String childFilter;
		final boolean crosswalk;

		Mapped(final String pMappingId, final String pDataspace, final String pDataset, final String pTablePath, final String pChildFilter)
		{
			this(pMappingId, pDataspace, pDataset, pTablePath, pChildFilter, false);
		}

		/** {@code pCrosswalk}: this mapping's input {@code crosswalk} is {@code true} (a golden-record key/cross-reference table). */
		Mapped(final String pMappingId, final String pDataspace, final String pDataset, final String pTablePath, final String pChildFilter,
			final boolean pCrosswalk)
		{
			this.mappingId = pMappingId;
			this.dataspace = PortCoverage.blankToNull(pDataspace);
			this.dataset = PortCoverage.blankToNull(pDataset);
			this.tablePath = PortCoverage.path(pTablePath);
			this.childFilter = PortCoverage.blankToNull(pChildFilter);
			this.crosswalk = pCrosswalk;
		}

		String display()
		{
			return (this.dataspace == null ? "*" : this.dataspace) + "/" + this.dataset + this.tablePath;
		}

		boolean covers(final Member pMember)
		{
			return pMember.isEbxTable() && eq(this.dataset, pMember.dataset) && eq(this.tablePath, pMember.tablePath)
				&& (this.dataspace == null || this.dataspace.equals(pMember.dataspace));
		}
	}

	public static final class Result
	{
		public final List<String> errors;
		public final List<String> warnings;

		Result(final List<String> pErrors, final List<String> pWarnings)
		{
			this.errors = Collections.unmodifiableList(pErrors);
			this.warnings = Collections.unmodifiableList(pWarnings);
		}

		static Result none()
		{
			return new Result(new ArrayList<String>(), new ArrayList<String>());
		}

		/** The errors as one sentence list, or null when there is none. */
		public String problem()
		{
			if (this.errors.isEmpty())
			{
				return null;
			}
			final StringBuilder out = new StringBuilder();
			for (final String e : this.errors)
			{
				out.append(out.length() > 0 ? " " : "").append(e);
			}
			return out.toString();
		}
	}

	// ------------------------------------------------------------------ pure comparison

	static Result compare(final List<Member> pMembers, final List<Mapped> pMapped, final List<String> pMappingErrors)
	{
		final List<String> errors = new ArrayList<String>(pMappingErrors);
		final List<String> warnings = new ArrayList<String>();
		for (final Member member : pMembers)
		{
			if (!member.isEbxTable())
			{
				warnings.add("Asset " + member.label + " is not an EBX table: this port does not publish it.");
				continue;
			}
			boolean covered = false;
			for (final Mapped m : pMapped)
			{
				covered |= !m.crosswalk && m.covers(member); // a crosswalk mapping does not by itself cover a member asset
			}
			if (!covered)
			{
				errors.add("Asset " + member.label + " belongs to the product but no mapping of this port publishes it.");
			}
		}
		final Map<String, String> seen = new LinkedHashMap<String, String>(); // table -> first mapping publishing it
		for (final Mapped m : pMapped)
		{
			final String key = m.display();
			if (!m.crosswalk) // excluded from the duplicate check in both directions, but still checked below
			{
				final String first = seen.get(key);
				if (first != null)
				{
					errors.add(key + " is published twice (mappings " + first + " and " + m.mappingId + ").");
					continue;
				}
				seen.put(key, m.mappingId);
			}
			boolean member = false;
			for (final Member candidate : pMembers)
			{
				member |= m.covers(candidate);
			}
			if (!member)
			{
				errors.add("Mapping " + m.mappingId + " publishes " + key + ", which is not an asset of the product.");
			}
			if (m.childFilter != null)
			{
				warnings.add("Mapping " + m.mappingId + " publishes only the rows of " + key + " matching " + m.childFilter + ".");
			}
		}
		return new Result(errors, warnings);
	}

	// ------------------------------------------------------------------ reading the repository

	/**
	 * The coverage of a port. Nothing to report for a NATIVE port, a port without mappings (see
	 * {@link OutputPorts#problem(String, String, String)}), or when ebx-connectors is not installed.
	 */
	public static Result of(final Adaptation pPort)
	{
		if (pPort == null || "NATIVE".equals(pPort.getString(CatalogPaths.OutputPort.KIND)))
		{
			return Result.none();
		}
		final String csv = pPort.getString(CatalogPaths.OutputPort.CONNECTORS_MAPPINGS);
		if (csv == null || csv.trim().isEmpty())
		{
			return Result.none();
		}
		final Adaptation connectors = CatalogFlows.connectorsDataset(pPort.getHome().getRepository());
		if (connectors == null)
		{
			return Result.none();
		}
		final AdaptationTable mappings = connectors.getTable(CatalogFlows.MAPPING);
		final AdaptationTable mappingInputs = connectors.getTable(CatalogFlows.MAPPING_INPUT);
		final List<Mapped> mapped = new ArrayList<Mapped>();
		final List<String> mappingErrors = new ArrayList<String>();
		final Set<String> visited = new HashSet<String>();
		for (final String raw : csv.split(","))
		{
			final String id = raw.trim();
			if (id.isEmpty())
			{
				continue;
			}
			final Adaptation row = OutputPorts.byId(mappings, id);
			if (row == null)
			{
				mappingErrors.add("Mapping " + id + " does not exist in Connectors.");
			}
			else if (PortCoverage.blankToNull(row.getString(PortCoverage.PARENT)) != null)
			{
				mappingErrors.add("Mapping " + id + " is a sub-object mapping: list its root mapping " + row.getString(PortCoverage.PARENT).trim() + " instead.");
			}
			else if (Boolean.FALSE.equals(row.get(ConnectorsContract.Mapping.ACTIVE)))
			{
				mappingErrors.add("Mapping " + id + " is not active.");
			}
			else
			{
				PortCoverage.collect(mappings, mappingInputs, row, false, null, null, mapped, visited);
			}
		}
		return PortCoverage.compare(PortCoverage.members(pPort), mapped, mappingErrors);
	}

	/** The mapping's table, then its active children's, recursively; a child without dataspace or dataset takes its parent's. */
	private static void collect(final AdaptationTable pMappings, final AdaptationTable pMappingInputs, final Adaptation pRow, final boolean pChild,
		final String pParentDataspace, final String pParentDataset, final List<Mapped> pOut, final Set<String> pVisited)
	{
		final String id = String.valueOf(pRow.get(ConnectorsContract.Mapping.ID));
		if (!pVisited.add(id))
		{
			return;
		}
		final String dataspace = PortCoverage.orElse(pRow.getString(ConnectorsContract.Mapping.DATASPACE), pParentDataspace);
		final String dataset = PortCoverage.orElse(pRow.getString(ConnectorsContract.Mapping.DATASET), pParentDataset);
		pOut.add(new Mapped(id, dataspace, dataset, pRow.getString(ConnectorsContract.Mapping.TABLE_PATH),
			pChild ? pRow.getString(ConnectorsContract.Mapping.CHILD_FILTER) : null, PortCoverage.crosswalk(pMappingInputs, id)));
		final Request request = pMappings.createRequest();
		request.setXPathFilter("./parent=" + OutputPorts.q(id));
		for (final Adaptation child : OutputPorts.rows(request))
		{
			if (!Boolean.FALSE.equals(child.get(ConnectorsContract.Mapping.ACTIVE)))
			{
				PortCoverage.collect(pMappings, pMappingInputs, child, true, dataspace, dataset, pOut, pVisited);
			}
		}
	}

	/** Whether the mapping's own {@code crosswalk} input ({@code MappingInput}, primary key {@code <mappingId>|crosswalk}) is {@code true}, trimmed and case-insensitive. */
	private static boolean crosswalk(final AdaptationTable pMappingInputs, final String pMappingId)
	{
		final Adaptation input = OutputPorts.byId(pMappingInputs, pMappingId + "|crosswalk");
		final String value = input == null ? null : input.getString(ConnectorsContract.MappingInput.EXPRESSION);
		return value != null && "true".equalsIgnoreCase(value.trim());
	}

	/** The member assets of the port's product; an asset of an EBX source is located by schemaName {@code <dataspace>/<dataset>} and physicalName {@code <tablePath>}. */
	private static List<Member> members(final Adaptation pPort)
	{
		final List<Member> out = new ArrayList<Member>();
		final Adaptation dataset = pPort.getContainer();
		final String productId = pPort.getString(CatalogPaths.OutputPort.DATA_PRODUCT);
		final Adaptation product = productId == null ? null : OutputPorts.byId(dataset.getTable(CatalogPaths.DATA_PRODUCT), productId);
		final Object ids = product == null ? null : product.get(CatalogPaths.DataProduct.ASSETS);
		if (!(ids instanceof List))
		{
			return out;
		}
		final AdaptationTable assets = dataset.getTable(CatalogPaths.ASSET);
		final AdaptationTable sources = dataset.getTable(CatalogPaths.SOURCE);
		for (final Object id : (List<?>) ids)
		{
			final Adaptation asset = OutputPorts.byId(assets, String.valueOf(id));
			if (asset == null)
			{
				continue;
			}
			final String label = PortCoverage.orElse(asset.getString(CatalogPaths.Asset.QUALIFIED_NAME), String.valueOf(id));
			final String sourceId = asset.getString(CatalogPaths.Asset.SOURCE);
			final Adaptation source = sourceId == null ? null : OutputPorts.byId(sources, sourceId);
			final String schema = asset.getString(CatalogPaths.Asset.SCHEMA_NAME);
			final int slash = schema == null ? -1 : schema.indexOf('/');
			if (source == null || !"EBX".equals(source.getString(CatalogPaths.Source.PLATFORM)) || slash <= 0)
			{
				out.add(new Member(label, null, null, null));
				continue;
			}
			out.add(new Member(label, schema.substring(0, slash), schema.substring(slash + 1), asset.getString(CatalogPaths.Asset.PHYSICAL_NAME)));
		}
		return out;
	}

	// ------------------------------------------------------------------ helpers

	static String path(final String pPath)
	{
		final String p = PortCoverage.blankToNull(pPath);
		return p == null ? null : p.startsWith("/") ? p : "/" + p;
	}

	static String blankToNull(final String pValue)
	{
		return pValue == null || pValue.trim().isEmpty() ? null : pValue.trim();
	}

	private static String orElse(final String pValue, final String pDefault)
	{
		final String v = PortCoverage.blankToNull(pValue);
		return v == null ? PortCoverage.blankToNull(pDefault) : v;
	}

	private static boolean eq(final String pA, final String pB)
	{
		return pA == null ? pB == null : pA.equals(pB);
	}
}
