package com.on.ebx.catalog.ebx.mcp;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** 2026-11-03: the reference ontology as the catalog reads it. Pure: IRIs, ancestors, narrower concepts, names, closure. */
public final class OntologyTest
{
	public static void main(final String[] pArgs)
	{
		final Ontology o = new Ontology("test");
		o.scheme("demo", "https://example.org/onebx/demo#");
		o.scheme("demoSub", "https://example.org/onebx/demo#sub/");
		o.concept(new Ontology.Concept("Product", "demo", "class", null, "Product", "Produit", "Something made to be sold.", null));
		o.concept(new Ontology.Concept("Vehicle", "demo", "class", "Product", "Vehicle", "Véhicule", null, null));
		o.concept(new Ontology.Concept("Car", "demo", "class", "Vehicle", "Car", "Voiture", null, "http://schema.org/Car"));
		o.concept(new Ontology.Concept("Truck", "demo", "class", "Vehicle", "Truck", "Camion", null, null));
		o.concept(new Ontology.Concept("ModelA", "demo", "individual", "Car", "Acme Model A", null, null, null));
		o.concept(new Ontology.Concept("Loop", "demo", "class", "Loop2", "Loop", null, null, null));
		o.concept(new Ontology.Concept("Loop2", "demo", "class", "Loop", "Loop two", null, null, null));
		o.concept(new Ontology.Concept("Car", "demoSub", "class", null, "Sub car", null, null, null));
		o.label("Car", "altLabel", "Automobile");
		o.label("Car", "hiddenLabel", "Automobil");
		o.label("Nobody", "altLabel", "ignored");
		o.types.put("powerKw", new Ontology.RelationType("powerKw", "power (kW)", "puissance (kW)"));
		o.relations.add(new Ontology.Relation("ModelA", "powerKw", null, "150", null));

		// the second "Car" replaced the first (same identifier): the test keeps one concept per identifier, as the table does
		o.concepts.remove("Car");
		o.children.get("Vehicle").remove("Car");
		final Ontology.Concept car = o.concept(new Ontology.Concept("Car", "demo", "class", "Vehicle", "Car", "Voiture", null, "http://schema.org/Car"));
		o.label("Car", "altLabel", "Automobile");
		o.label("Car", "hiddenLabel", "Automobil");

		check("IRI = namespace + identifier", o.iri(car).equals("https://example.org/onebx/demo#Car"));
		check("an IRI resolves", o.resolve("https://example.org/onebx/demo#Car") == car);
		check("the longest namespace wins, and the concept must be of that scheme", o.resolve("https://example.org/onebx/demo#sub/Car") == null);
		check("an external IRI resolves", o.resolve("http://schema.org/Car") == car);
		check("a bare identifier resolves", o.resolve(" Car ") == car);
		check("unknown or empty resolves to null", o.resolve("https://example.org/other#Car") == null && o.resolve("") == null && o.resolve(null) == null);
		check("labels per language", car.label(true).equals("Voiture") && car.label(false).equals("Car") && o.concepts.get("ModelA").label(true).equals("Acme Model A"));
		check("names: labels, synonyms, misspellings, id", car.names().equals(Arrays.asList("Car", "Voiture", "Automobile", "Automobil")));
		check("a label of an unknown concept is dropped", o.concepts.get("Nobody") == null);

		final List<Ontology.Concept> up = o.ancestors(o.concepts.get("ModelA"));
		check("ancestors, nearest first", ids(up).equals(Arrays.asList("Car", "Vehicle", "Product")));
		check("a circle stops the walk", ids(o.ancestors(o.concepts.get("Loop"))).equals(Arrays.asList("Loop2")));
		check("descendants, breadth first", ids(o.descendants(o.concepts.get("Vehicle"), 10)).equals(Arrays.asList("Truck", "Car", "ModelA")));
		check("descendants are bounded", o.descendants(o.concepts.get("Product"), 2).size() == 2);
		check("a circle below does not loop", o.descendants(o.concepts.get("Loop"), 10).size() == 1);

		check("the query names a concept by a synonym", ids(o.named(SearchMatcher.query("automobile"), 5)).contains("Car"));
		check("by its French label", ids(o.named(SearchMatcher.query("véhicule"), 5)).contains("Vehicle"));
		check("an unrelated word names nothing", o.named(SearchMatcher.query("invoice"), 5).isEmpty());

		final Map<String, Ontology.Concept> about = o.closure(Arrays.asList(o.concepts.get("Vehicle")), 200);
		check("closure: the concept and everything below, each mapped to the concept named", about.keySet().containsAll(Arrays.asList("Vehicle", "Car", "Truck", "ModelA"))
			&& about.get("Car").id.equals("Vehicle") && !about.containsKey("Product"));
		check("the IRIs a field may hold, external included", o.iris(Arrays.asList("Car", "Unknown")).equals(new java.util.LinkedHashSet<String>(
			Arrays.asList("https://example.org/onebx/demo#Car", "http://schema.org/Car"))));
		check("relations of a concept", o.relationsOf(o.concepts.get("ModelA")).size() == 1 && o.relationsOf(car).isEmpty());
		System.out.println("OntologyTest: OK");
	}

	static List<String> ids(final List<Ontology.Concept> pConcepts)
	{
		final java.util.ArrayList<String> out = new java.util.ArrayList<String>();
		for (final Ontology.Concept c : pConcepts) out.add(c.id);
		return out;
	}

	static void check(final String pWhat, final boolean pOk)
	{
		if (!pOk) throw new IllegalStateException("FAIL: " + pWhat);
	}
}
