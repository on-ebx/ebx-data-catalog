package com.on.ebx.catalog.ebx.mcp;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 2026-11-03: a reference ontology (the model of accelerators/ontologies: ConceptScheme, Concept, Label, RelationType,
 * Relation) held in memory for one MCP call, so that a glossary term or an asset that names a concept by its IRI can be
 * explained (ancestors, synonyms, relations) and searched through (labels and narrower concepts). Pure: {@link OntologyLookup}
 * fills it from EBX; the tests fill it by hand.
 * <p>
 * The IRI of a concept is its scheme's namespace followed by its identifier ({@code https://example.org/onebx/demo#Car});
 * a concept's external IRI (skos:exactMatch to another vocabulary) resolves to it too.
 */
final class Ontology
{
	/** A concept, as the catalog needs it. */
	static final class Concept
	{
		final String id;
		final String scheme;
		final String kind;
		final String broader;
		final String labelEn;
		final String labelFr;
		final String definition;
		final String externalIri;
		final List<String> altLabels = new ArrayList<String>();
		final List<String> hiddenLabels = new ArrayList<String>();

		Concept(final String pId, final String pScheme, final String pKind, final String pBroader, final String pLabelEn, final String pLabelFr,
			final String pDefinition, final String pExternalIri)
		{
			this.id = pId;
			this.scheme = Ontology.blank(pScheme);
			this.kind = Ontology.blank(pKind);
			this.broader = Ontology.blank(pBroader);
			this.labelEn = Ontology.blank(pLabelEn);
			this.labelFr = Ontology.blank(pLabelFr);
			this.definition = Ontology.blank(pDefinition);
			this.externalIri = Ontology.blank(pExternalIri);
		}

		/** The preferred label in the caller's language, else the other one, else the identifier. */
		String label(final boolean pFrench)
		{
			final String first = pFrench ? this.labelFr : this.labelEn;
			final String second = pFrench ? this.labelEn : this.labelFr;
			return !first.isEmpty() ? first : !second.isEmpty() ? second : this.id;
		}

		/** Every name of the concept: both preferred labels, the synonyms, the misspellings, the identifier. */
		List<String> names()
		{
			final Set<String> out = new LinkedHashSet<String>();
			if (!this.labelEn.isEmpty()) out.add(this.labelEn);
			if (!this.labelFr.isEmpty()) out.add(this.labelFr);
			out.addAll(this.altLabels);
			out.addAll(this.hiddenLabels);
			out.add(this.id);
			return new ArrayList<String>(out);
		}
	}

	/** A relation type: its labels and whether it carries a value. */
	static final class RelationType
	{
		final String id;
		final String labelEn;
		final String labelFr;

		RelationType(final String pId, final String pLabelEn, final String pLabelFr)
		{
			this.id = pId;
			this.labelEn = Ontology.blank(pLabelEn);
			this.labelFr = Ontology.blank(pLabelFr);
		}

		String label(final boolean pFrench)
		{
			final String first = pFrench ? this.labelFr : this.labelEn;
			return !first.isEmpty() ? first : !this.labelEn.isEmpty() ? this.labelEn : this.id;
		}
	}

	/** One stated (or stored inferred) fact: subject, relation type, object concept or literal value. */
	static final class Relation
	{
		final String subject;
		final String type;
		final String object;
		final String literal;
		final String source;

		Relation(final String pSubject, final String pType, final String pObject, final String pLiteral, final String pSource)
		{
			this.subject = Ontology.blank(pSubject);
			this.type = Ontology.blank(pType);
			this.object = Ontology.blank(pObject);
			this.literal = Ontology.blank(pLiteral);
			this.source = Ontology.blank(pSource);
		}
	}

	/** How far {@link #ancestors} and {@link #descendants} walk: a reference vocabulary is a few levels deep. */
	static final int MAX_DEPTH = 50;

	final String location;
	final Map<String, String> namespaces = new LinkedHashMap<String, String>();
	final Map<String, Concept> concepts = new LinkedHashMap<String, Concept>();
	final Map<String, RelationType> types = new HashMap<String, RelationType>();
	final List<Relation> relations = new ArrayList<Relation>();
	final Map<String, List<String>> children = new HashMap<String, List<String>>();
	final Map<String, String> external = new HashMap<String, String>();
	/** True when one of the tables had more rows than were read. */
	boolean truncated;

	Ontology(final String pLocation)
	{
		this.location = pLocation;
	}

	static String blank(final String pValue)
	{
		return pValue == null ? "" : pValue.trim();
	}

	void scheme(final String pId, final String pNamespace)
	{
		if (pId != null && !Ontology.blank(pNamespace).isEmpty()) this.namespaces.put(pId, pNamespace.trim());
	}

	Concept concept(final Concept pConcept)
	{
		this.concepts.put(pConcept.id, pConcept);
		if (!pConcept.externalIri.isEmpty()) this.external.put(pConcept.externalIri, pConcept.id);
		if (!pConcept.broader.isEmpty())
		{
			List<String> list = this.children.get(pConcept.broader);
			if (list == null) this.children.put(pConcept.broader, list = new ArrayList<String>());
			list.add(pConcept.id);
		}
		return pConcept;
	}

	void label(final String pConcept, final String pType, final String pText)
	{
		final Concept c = this.concepts.get(pConcept);
		if (c == null || Ontology.blank(pText).isEmpty()) return;
		(("hiddenLabel".equals(pType)) ? c.hiddenLabels : c.altLabels).add(pText.trim());
	}

	/** The IRI of a concept: its scheme's namespace and its identifier; the identifier alone when the scheme has none. */
	String iri(final Concept pConcept)
	{
		final String ns = this.namespaces.get(pConcept.scheme);
		return ns == null ? pConcept.id : ns + pConcept.id;
	}

	/**
	 * The concept an IRI names, or null: the longest scheme namespace that starts the IRI, the rest being the identifier;
	 * else a concept whose external IRI is exactly this one; else a concept whose identifier is the whole value.
	 */
	Concept resolve(final String pIri)
	{
		final String iri = Ontology.blank(pIri);
		if (iri.isEmpty()) return null;
		String bestScheme = null;
		for (final Map.Entry<String, String> e : this.namespaces.entrySet())
		{
			if (iri.startsWith(e.getValue()) && (bestScheme == null || e.getValue().length() > this.namespaces.get(bestScheme).length())) bestScheme = e.getKey();
		}
		if (bestScheme != null)
		{
			final Concept c = this.concepts.get(iri.substring(this.namespaces.get(bestScheme).length()));
			if (c != null && bestScheme.equals(c.scheme)) return c;
		}
		final String byExternal = this.external.get(iri);
		return byExternal != null ? this.concepts.get(byExternal) : this.concepts.get(iri);
	}

	/** The broader concepts of a concept, nearest first; a circle stops the walk. */
	List<Concept> ancestors(final Concept pConcept)
	{
		final List<Concept> out = new ArrayList<Concept>();
		final Set<String> seen = new LinkedHashSet<String>();
		seen.add(pConcept.id);
		Concept current = this.concepts.get(pConcept.broader);
		while (current != null && seen.add(current.id) && out.size() < Ontology.MAX_DEPTH)
		{
			out.add(current);
			current = this.concepts.get(current.broader);
		}
		return out;
	}

	/** The narrower concepts of a concept, every level, breadth first, at most {@code pMax}. */
	List<Concept> descendants(final Concept pConcept, final int pMax)
	{
		final List<Concept> out = new ArrayList<Concept>();
		final Set<String> seen = new LinkedHashSet<String>();
		seen.add(pConcept.id);
		List<String> level = Collections.singletonList(pConcept.id);
		for (int depth = 0; depth < Ontology.MAX_DEPTH && !level.isEmpty() && out.size() < pMax; depth++)
		{
			final List<String> next = new ArrayList<String>();
			for (final String id : level)
			{
				final List<String> kids = this.children.get(id);
				if (kids == null) continue;
				for (final String k : kids)
				{
					if (out.size() >= pMax) break;
					if (!seen.add(k)) continue;
					out.add(this.concepts.get(k));
					next.add(k);
				}
			}
			level = next;
		}
		return out;
	}

	/** The relations where the concept is the subject or the object. */
	List<Relation> relationsOf(final Concept pConcept)
	{
		final List<Relation> out = new ArrayList<Relation>();
		for (final Relation r : this.relations)
		{
			if (pConcept.id.equals(r.subject) || pConcept.id.equals(r.object)) out.add(r);
		}
		return out;
	}

	/** The concepts one of whose names the query names (score of {@link SearchMatcher#names} at least 0.8), best first. */
	List<Concept> named(final List<String> pQuery, final int pMax)
	{
		final List<Concept> out = new ArrayList<Concept>();
		final Map<Concept, Double> scores = new HashMap<Concept, Double>();
		for (final Concept c : this.concepts.values())
		{
			double best = 0;
			for (final String n : c.names()) best = Math.max(best, SearchMatcher.names(pQuery, SearchMatcher.words(n)));
			if (best >= 0.8)
			{
				scores.put(c, best);
				out.add(c);
			}
		}
		Collections.sort(out, (a, b) -> Double.compare(scores.get(b), scores.get(a)));
		return out.size() > pMax ? new ArrayList<Concept>(out.subList(0, pMax)) : out;
	}

	/**
	 * The given concepts and everything below them, by identifier, mapped to the concept the query named: a term or an asset
	 * whose concept is one of these is "about" what the query names (asking for vehicles finds the cars).
	 */
	Map<String, Concept> closure(final Collection<Concept> pConcepts, final int pMax)
	{
		final Map<String, Concept> out = new LinkedHashMap<String, Concept>();
		for (final Concept c : pConcepts)
		{
			if (!out.containsKey(c.id)) out.put(c.id, c);
			for (final Concept d : this.descendants(c, pMax))
			{
				if (out.size() >= pMax) break;
				if (!out.containsKey(d.id)) out.put(d.id, c);
			}
		}
		return out;
	}

	/** The IRIs a stored concept field may hold for these concepts: namespace + identifier, and the external IRI. */
	Set<String> iris(final Collection<String> pIds)
	{
		final Set<String> out = new LinkedHashSet<String>();
		for (final String id : pIds)
		{
			final Concept c = this.concepts.get(id);
			if (c == null) continue;
			out.add(this.iri(c));
			if (!c.externalIri.isEmpty()) out.add(c.externalIri);
		}
		return out;
	}
}
