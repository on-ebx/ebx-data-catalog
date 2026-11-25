package com.on.ebx.catalog.ebx;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Whether an output port's mappings publish exactly its product's member tables: the pure
 * {@link PortCoverage#compare}, on the shape of the COMPANY_360 demo (mapping 213 on Companies with
 * five sub-object mappings, six member assets).
 */
public final class PortCoverageTest
{
	public static void main(final String[] args) throws Exception
	{
		final List<PortCoverage.Member> product = new ArrayList<PortCoverage.Member>();
		for (final String table : new String[] { "Companies", "CompanyIdentifier", "CompanyAddress", "Contact", "BankAccount", "CompanyRelationship" })
		{
			product.add(PortCoverageTest.member(table));
		}
		final List<PortCoverage.Mapped> mapping213 = new ArrayList<PortCoverage.Mapped>(Arrays.asList(
			new PortCoverage.Mapped("213", "Companies", "Companies", "/root/Companies", null),
			new PortCoverage.Mapped("214", "Companies", "Companies", "/root/CompanyIdentifier", null),
			new PortCoverage.Mapped("215", "Companies", "Companies", "/root/CompanyAddress", null),
			new PortCoverage.Mapped("216", "Companies", "Companies", "/root/Contact", "./active=true"),
			new PortCoverage.Mapped("217", "Companies", "Companies", "/root/BankAccount", null),
			new PortCoverage.Mapped("218", "Companies", "Companies", "/root/CompanyRelationship", null)));
		final List<String> none = Collections.<String> emptyList();

		// the demo: a table and its sub-objects both listed as assets is the expected shape, not a duplicate
		PortCoverage.Result r = PortCoverage.compare(product, mapping213, none);
		check(r.errors.isEmpty(), "the demo port covers its product exactly: " + r.errors);
		check(r.problem() == null, "no error, no problem");
		check(r.warnings.size() == 1 && r.warnings.get(0).contains("216") && r.warnings.get(0).contains("./active=true"), "the filtered child is a warning: " + r.warnings);

		// a member asset no mapping publishes
		final List<PortCoverage.Member> withExtra = new ArrayList<PortCoverage.Member>(product);
		withExtra.add(PortCoverageTest.member("Invoice"));
		r = PortCoverage.compare(withExtra, mapping213, none);
		check(r.errors.size() == 1 && r.errors.get(0).contains("Companies/Companies/root/Invoice") && r.errors.get(0).contains("no mapping"), "uncovered member: " + r.errors);

		// a sub-object mapping publishing a table that is not an asset of the product
		final List<PortCoverage.Member> withoutBank = new ArrayList<PortCoverage.Member>(product);
		withoutBank.remove(4);
		r = PortCoverage.compare(withoutBank, mapping213, none);
		check(r.errors.size() == 1 && r.errors.get(0).startsWith("Mapping 217 publishes Companies/Companies/root/BankAccount"), "table outside the product: " + r.errors);

		// the same table reached twice (a second root on a child's table)
		final List<PortCoverage.Mapped> twice = new ArrayList<PortCoverage.Mapped>(mapping213);
		twice.add(new PortCoverage.Mapped("300", "Companies", "Companies", "/root/Contact", null));
		r = PortCoverage.compare(product, twice, none);
		check(r.errors.size() == 1 && r.errors.get(0).contains("published twice (mappings 216 and 300)"), "duplicate table: " + r.errors);

		// an empty dataspace on a mapping matches any dataspace, as in Connectors; a path without its leading slash is the same path
		r = PortCoverage.compare(Collections.singletonList(PortCoverageTest.member("Companies")),
			Collections.singletonList(new PortCoverage.Mapped("1", "", "Companies", "root/Companies", null)), none);
		check(r.errors.isEmpty(), "empty dataspace matches: " + r.errors);
		// but another dataspace does not
		r = PortCoverage.compare(Collections.singletonList(PortCoverageTest.member("Companies")),
			Collections.singletonList(new PortCoverage.Mapped("1", "CompaniesStaging", "Companies", "/root/Companies", null)), none);
		check(r.errors.size() == 2, "other dataspace: member uncovered and mapping outside the product: " + r.errors);

		// a member that is not an EBX table is only a warning: a port publishes EBX data
		final List<PortCoverage.Member> withDashboard = new ArrayList<PortCoverage.Member>(product);
		withDashboard.add(new PortCoverage.Member("Power BI/Company 360 report", null, null, null));
		r = PortCoverage.compare(withDashboard, mapping213, none);
		check(r.errors.isEmpty() && r.warnings.size() == 2 && r.warnings.get(0).contains("not an EBX table"), "non-EBX member: " + r.warnings);

		// mapping errors found while reading (unknown id, child listed, inactive) come first and block
		r = PortCoverage.compare(product, mapping213, Collections.singletonList("Mapping 214 is a sub-object mapping: list its root mapping 213 instead."));
		check(r.errors.size() == 1 && r.problem().startsWith("Mapping 214 is a sub-object mapping"), "reading errors are errors: " + r.errors);

		// a crosswalk mapping (Part A, golden-record key table) republishing an already-covered table is not a duplicate
		final List<PortCoverage.Mapped> withCrosswalk = new ArrayList<PortCoverage.Mapped>(mapping213);
		withCrosswalk.add(new PortCoverage.Mapped("219", "Companies", "Companies", "/root/Companies", null, true));
		r = PortCoverage.compare(product, withCrosswalk, none);
		check(r.errors.isEmpty(), "a crosswalk mapping on an already-published table is not a duplicate: " + r.errors);

		// two crosswalk mappings on the same table are not a duplicate either (excluded in both directions)
		final List<PortCoverage.Mapped> twoCrosswalks = new ArrayList<PortCoverage.Mapped>(mapping213);
		twoCrosswalks.add(new PortCoverage.Mapped("219", "Companies", "Companies", "/root/Companies", null, true));
		twoCrosswalks.add(new PortCoverage.Mapped("220", "Companies", "Companies", "/root/Companies", null, true));
		r = PortCoverage.compare(product, twoCrosswalks, none);
		check(r.errors.isEmpty(), "two crosswalk mappings on the same table are not a duplicate: " + r.errors);

		// a crosswalk mapping does not by itself cover a member asset: the ordinary mapping must still be there
		final List<PortCoverage.Member> companiesOnly = Collections.singletonList(PortCoverageTest.member("Companies"));
		final List<PortCoverage.Mapped> crosswalkOnly = Collections
			.singletonList(new PortCoverage.Mapped("219", "Companies", "Companies", "/root/Companies", null, true));
		r = PortCoverage.compare(companiesOnly, crosswalkOnly, none);
		check(r.errors.size() == 1 && r.errors.get(0).contains("no mapping of this port publishes it"),
			"a crosswalk-only mapping does not cover its table: " + r.errors);

		// a crosswalk mapping must still publish a table that is an asset of the product
		final List<PortCoverage.Mapped> crosswalkOutside = new ArrayList<PortCoverage.Mapped>(mapping213);
		crosswalkOutside.add(new PortCoverage.Mapped("219", "Companies", "Companies", "/root/Invoice", null, true));
		r = PortCoverage.compare(product, crosswalkOutside, none);
		check(r.errors.size() == 1 && r.errors.get(0).startsWith("Mapping 219 publishes Companies/Companies/root/Invoice")
			&& r.errors.get(0).contains("not an asset of the product"), "a crosswalk mapping still needs to publish a product asset: " + r.errors);

		System.out.println("PASS: output port coverage of the product (members vs mappings)");
	}

	static PortCoverage.Member member(final String pTable)
	{
		return new PortCoverage.Member("Companies/Companies/root/" + pTable, "Companies", "Companies", "/root/" + pTable);
	}

	static void check(final boolean pCondition, final String pMessage)
	{
		if (!pCondition)
		{
			throw new AssertionError(pMessage);
		}
	}
}
