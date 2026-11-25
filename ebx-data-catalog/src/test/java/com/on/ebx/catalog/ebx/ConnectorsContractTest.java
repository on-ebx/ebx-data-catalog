package com.on.ebx.catalog.ebx;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.orchestranetworks.schema.Path;

/**
 * Audit D-18: the structures of ebx-connectors the catalog uses are named in ConnectorsContract only, checked feature by
 * feature. Offline. The contract of ebx-connectors itself is tested by ConnectorsContractClientTest.
 * <p>
 * Optional argument: the main sources folder, to check that no Connectors path is written anywhere else; and the
 * Connectors.xsd of an ebx-connectors checkout, to check every declared field against the real model.
 */
public final class ConnectorsContractTest
{
	public static void main(final String[] args) throws Exception
	{
		// a model that has everything: every feature usable
		final ConnectorsContract.Model full = (pTable, pField) -> true;
		for (final ConnectorsContract.Feature feature : ConnectorsContract.Feature.values())
		{
			check(ConnectorsContract.missing(full, feature).isEmpty(), feature + " usable on a full model");
			check(!ConnectorsContract.required(feature).isEmpty(), feature + " names what it needs");
		}
		// a model without the field childFilter: only FLOWS is off, and it says what is missing
		final ConnectorsContract.Model noChildFilter = (pTable, pField) -> !ConnectorsContract.Mapping.CHILD_FILTER.equals(pField);
		check(ConnectorsContract.missing(noChildFilter, ConnectorsContract.Feature.FLOWS).equals(java.util.Collections.singletonList("/root/Mapping/childFilter")),
			"a missing field: " + ConnectorsContract.missing(noChildFilter, ConnectorsContract.Feature.FLOWS));
		check(ConnectorsContract.missing(noChildFilter, ConnectorsContract.Feature.LANGUAGE_MODEL).isEmpty(), "the language model does not need it");
		// a model without the table Publication: the report is off, once, as a table
		final ConnectorsContract.Model noPublication = (pTable, pField) -> !ConnectorsContract.Publication.TABLE.equals(pTable);
		check(ConnectorsContract.missing(noPublication, ConnectorsContract.Feature.PUBLICATION_REPORT).equals(java.util.Collections.singletonList("/root/Publication")),
			"a missing table is reported once, not field by field");
		check(ConnectorsContract.missing(noPublication, ConnectorsContract.Feature.FLOWS).isEmpty(), "the flows do not need it");
		// the predicates built from the paths
		check("./connector".equals(ConnectorsContract.ConnectorProperty.CONNECTOR.format()) && "./key".equals(ConnectorsContract.ConnectorProperty.KEY.format()),
			"a relative path formats as written: " + ConnectorsContract.ConnectorProperty.CONNECTOR.format());
		check(CatalogFlows.MAPPING.equals(ConnectorsContract.Mapping.TABLE) && CatalogFlows.CONNECTOR.equals(ConnectorsContract.Connector.TABLE),
			"CatalogFlows uses the contract's tables");

		// wave 11: the language-model passes and the flows go through ebx-connectors' contract by default (ConnectorsContractClientTest)
		check(LlmBridge.via() == ConnectorsContractClient.Via.AUTO && CatalogFlows.via() == ConnectorsContractClient.Via.AUTO, "auto by default");

		if (args.length > 0)
		{
			ConnectorsContractTest.noPathElsewhere(args[0]);
		}
		if (args.length > 1 && Files.exists(Paths.get(args[1])))
		{
			ConnectorsContractTest.againstModel(new String(Files.readAllBytes(Paths.get(args[1])), StandardCharsets.UTF_8));
		}
		System.out.println("PASS: ConnectorsContractTest (features, missing tables and fields, paths in one class, auto routes by default"
			+ (args.length > 1 && Files.exists(Paths.get(args[1])) ? ", every field against Connectors.xsd" : "") + ")");
	}

	/** No source but the contract names a table of the Connectors model. */
	private static void noPathElsewhere(final String pSources) throws Exception
	{
		final Pattern table = Pattern.compile("\"/root/(Connector|ConnectorProperty|Mapping|MappingInput|MappingRule|Publication)\"");
		try (java.util.stream.Stream<java.nio.file.Path> files = Files.walk(Paths.get(pSources)))
		{
			for (final java.nio.file.Path file : (Iterable<java.nio.file.Path>) files.filter(f -> f.toString().endsWith(".java"))::iterator)
			{
				if (file.getFileName().toString().equals("ConnectorsContract.java"))
				{
					continue;
				}
				final Matcher m = table.matcher(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
				check(!m.find(), file.getFileName() + " names a Connectors table outside ConnectorsContract: " + (m.find(0) ? m.group() : ""));
			}
		}
	}

	/** Every table and field of every feature exists in the Connectors model given (an ebx-connectors checkout). */
	private static void againstModel(final String pXsd)
	{
		final Set<String> known = new HashSet<String>();
		final Matcher tables = Pattern.compile("<xs:element name=\"(\\w+)\"[^>]*>\\s*<xs:annotation>(?:(?!</xs:annotation>).)*?<osd:table>", Pattern.DOTALL).matcher(pXsd);
		while (tables.find())
		{
			known.add("/root/" + tables.group(1));
		}
		check(known.contains("/root/Mapping"), "tables read from the model: " + known);
		for (final ConnectorsContract.Feature feature : ConnectorsContract.Feature.values())
		{
			for (final Map.Entry<Path, Path[]> entry : ConnectorsContract.required(feature).entrySet())
			{
				check(known.contains(entry.getKey().format()), feature + ": table " + entry.getKey().format() + " not in Connectors.xsd");
				for (final Path field : entry.getValue())
				{
					check(pXsd.contains("<xs:element name=\"" + field.format().substring(2) + "\""), feature + ": field " + field.format() + " not in Connectors.xsd");
				}
			}
		}
		final List<String[]> demo = java.util.Arrays.asList(ConnectorsContract.DEMO_H2_CONNECTOR);
		for (final String[] value : demo)
		{
			check(pXsd.contains("<xs:element name=\"" + value[0].substring(2) + "\""), "demo connector field " + value[0] + " not in Connectors.xsd");
		}
	}

	private static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
