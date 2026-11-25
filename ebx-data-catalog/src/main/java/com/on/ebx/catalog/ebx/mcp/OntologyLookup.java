package com.on.ebx.catalog.ebx.mcp;

import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;

import com.onwbp.adaptation.Adaptation;
import com.onwbp.adaptation.AdaptationHome;
import com.onwbp.adaptation.AdaptationName;
import com.onwbp.adaptation.AdaptationTable;
import com.onwbp.adaptation.Request;
import com.onwbp.adaptation.RequestResult;
import com.orchestranetworks.instance.HomeKey;
import com.orchestranetworks.instance.Repository;
import com.orchestranetworks.schema.Path;
import com.orchestranetworks.schema.SchemaNode;
import com.orchestranetworks.service.Session;
import com.orchestranetworks.service.SessionPermissions;

/**
 * 2026-11-03: reads the reference ontology the catalog's terms and assets point to, when it is installed. Optional by
 * design: no dataspace, no dataset, a dataset of another shape or a table hidden from the caller all answer null, and the
 * catalog then works exactly as before. The two modules share no foreign key, only IRIs.
 * <p>
 * Where it is: {@code -Debx.catalog.ontology.dataspace} / {@code -Debx.catalog.ontology.dataset}, default
 * {@code AccelOntologies} / {@code ReferenceOntologies} (what accelerators/ontologies installs); {@code none} as the
 * dataspace turns the link off. Read under the caller's session; the result is kept per user until a table of the
 * ontology changes ({@link AdaptationTable#getLastModificationDate()}).
 */
final class OntologyLookup
{
	private OntologyLookup()
	{
	}

	static final String DATASPACE = OntologyLookup.property("ebx.catalog.ontology.dataspace", "AccelOntologies");
	static final String DATASET = OntologyLookup.property("ebx.catalog.ontology.dataset", "ReferenceOntologies");
	/** Rows read per table: a reference vocabulary stays far below; a larger one is read in part and says so. */
	static final int MAX_ROWS = 20000;

	static final Path SCHEMES = Path.parse("/root/ConceptScheme");
	static final Path CONCEPTS = Path.parse("/root/Concept");
	static final Path LABELS = Path.parse("/root/Label");
	static final Path TYPES = Path.parse("/root/RelationType");
	static final Path RELATIONS = Path.parse("/root/Relation");

	private static final Map<String, Ontology> CACHE = new LinkedHashMap<String, Ontology>(16, 0.75f, true)
	{
		private static final long serialVersionUID = 1L;

		@Override
		protected boolean removeEldestEntry(final Map.Entry<String, Ontology> pEldest)
		{
			return this.size() > 16;
		}
	};

	private static String property(final String pName, final String pDefault)
	{
		final String value = System.getProperty(pName);
		return value == null || value.trim().isEmpty() ? pDefault : value.trim();
	}

	/** The ontology as the caller may read it, or null when there is none to read. Never throws. */
	static Ontology read(final Repository pRepository, final Session pSession)
	{
		try
		{
			if ("none".equalsIgnoreCase(OntologyLookup.DATASPACE) || pRepository == null) return null;
			final AdaptationHome home = pRepository.lookupHome(HomeKey.forBranchName(OntologyLookup.DATASPACE));
			if (home == null || !home.isOpen()) return null;
			final Adaptation dataset = home.findAdaptationOrNull(AdaptationName.forName(OntologyLookup.DATASET));
			if (dataset == null || !OntologyLookup.shaped(dataset)) return null;
			final SessionPermissions permissions = pSession.getPermissions();
			if (permissions.getAdaptationAccessPermission(dataset).isHidden()) return null;
			for (final Path t : new Path[] { OntologyLookup.SCHEMES, OntologyLookup.CONCEPTS })
			{
				if (permissions.getNodeAccessPermission(dataset.getTable(t).getTableNode(), dataset).isHidden()) return null;
			}
			final StringBuilder key = new StringBuilder(pSession.getUserReference() == null ? "" : pSession.getUserReference().getUserId());
			for (final Path t : new Path[] { OntologyLookup.SCHEMES, OntologyLookup.CONCEPTS, OntologyLookup.LABELS, OntologyLookup.TYPES, OntologyLookup.RELATIONS })
			{
				final Date changed = dataset.getTable(t).getLastModificationDate();
				key.append('|').append(changed == null ? 0 : changed.getTime());
			}
			synchronized (OntologyLookup.CACHE)
			{
				final Ontology cached = OntologyLookup.CACHE.get(key.toString());
				if (cached != null) return cached;
			}
			final Ontology o = OntologyLookup.load(dataset, pSession);
			synchronized (OntologyLookup.CACHE)
			{
				OntologyLookup.CACHE.put(key.toString(), o);
			}
			return o;
		}
		catch (final RuntimeException ex)
		{
			return null; // an ontology that cannot be read is no ontology: the catalog answers without it
		}
	}

	/** The dataset is one of accelerators/ontologies: the tables and the fields read here exist. */
	static boolean shaped(final Adaptation pDataset)
	{
		final SchemaNode root = pDataset.getSchemaNode();
		final String[] needed = { "/root/ConceptScheme/namespace", "/root/Concept/broader", "/root/Concept/prefLabelEn", "/root/Concept/scheme",
			"/root/Label/concept", "/root/Label/text", "/root/RelationType/labelEn", "/root/Relation/subject", "/root/Relation/relationType",
			"/root/Relation/object", "/root/Relation/literalValue" };
		for (final String p : needed)
		{
			if (root.getNode(Path.parse(p)) == null) return false;
		}
		return true;
	}

	static Ontology load(final Adaptation pDataset, final Session pSession)
	{
		final Ontology o = new Ontology(OntologyLookup.DATASPACE + "/" + OntologyLookup.DATASET);
		final Reader r = new Reader(pDataset, pSession, o);
		r.each(OntologyLookup.SCHEMES, row -> o.scheme(r.text(row, "./id"), r.text(row, "./namespace")));
		r.each(OntologyLookup.CONCEPTS, row -> o.concept(new Ontology.Concept(r.text(row, "./id"), r.text(row, "./scheme"), r.text(row, "./kind"),
			r.text(row, "./broader"), r.text(row, "./prefLabelEn"), r.text(row, "./prefLabelFr"), r.text(row, "./definition"), r.text(row, "./externalIri"))));
		r.each(OntologyLookup.LABELS, row -> o.label(r.text(row, "./concept"), r.text(row, "./labelType"), r.text(row, "./text")));
		r.each(OntologyLookup.TYPES, row -> o.types.put(r.text(row, "./id"), new Ontology.RelationType(r.text(row, "./id"), r.text(row, "./labelEn"), r.text(row, "./labelFr"))));
		r.each(OntologyLookup.RELATIONS, row -> o.relations.add(new Ontology.Relation(r.text(row, "./subject"), r.text(row, "./relationType"),
			r.text(row, "./object"), r.text(row, "./literalValue"), r.text(row, "./source"))));
		return o;
	}

	/** Reads one table under the caller's rights; a hidden table or field reads as empty. */
	private static final class Reader
	{
		interface Row
		{
			void accept(Adaptation pRow);
		}

		final Adaptation dataset;
		final Session session;
		final SessionPermissions permissions;
		final Ontology ontology;

		Reader(final Adaptation pDataset, final Session pSession, final Ontology pOntology)
		{
			this.dataset = pDataset;
			this.session = pSession;
			this.permissions = pSession.getPermissions();
			this.ontology = pOntology;
		}

		void each(final Path pTable, final Row pRow)
		{
			final AdaptationTable table = this.dataset.getTable(pTable);
			if (table == null || this.permissions.getNodeAccessPermission(table.getTableNode(), this.dataset).isHidden()) return;
			final Request request = table.createRequest();
			request.setSession(this.session);
			final RequestResult result = request.execute();
			try
			{
				int n = 0;
				for (Adaptation row; (row = result.nextAdaptation()) != null;)
				{
					if (++n > OntologyLookup.MAX_ROWS)
					{
						this.ontology.truncated = true;
						break;
					}
					pRow.accept(row);
				}
			}
			finally
			{
				result.close();
			}
		}

		String text(final Adaptation pRow, final String pField)
		{
			final Path path = Path.parse(pField);
			final SchemaNode node = pRow.getSchemaNode().getNode(path);
			if (node == null || this.permissions.getNodeAccessPermission(node, pRow).isHidden()) return "";
			final Object v = pRow.get(path);
			return v == null ? "" : String.valueOf(v);
		}
	}
}
