package com.on.ebx.catalog.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.on.ebx.catalog.core.ModelRelations.Col;
import com.on.ebx.catalog.core.ModelRelations.Kind;
import com.on.ebx.catalog.core.ModelRelations.Relation;
import com.on.ebx.catalog.core.ModelRelations.Table;

/** The relations of a source's model: what the scan kept of the source's own declarations, and what column names suggest. */
public final class ModelRelationsTest
{
	public static void main(final String[] pArgs)
	{
		// an EBX foreign key, as the scan writes it in the native type
		check("ds/Companies/root/Country".equals(ModelRelations.ebxTarget("foreignKey -> /root/Country", "ds/Companies/root/Company")), "same dataset");
		check("ds/Geo/root/Country".equals(ModelRelations.ebxTarget("foreignKey -> Geo/root/Country", "ds/Companies/root/Company")), "another dataset of the dataspace");
		check("Ref/Geo/root/Country".equals(ModelRelations.ebxTarget("foreignKey -> Ref/Geo/root/Country", "ds/Companies/root/Company")), "another dataspace");
		check("ds/Companies/root/ref/Title".equals(ModelRelations.ebxTarget("list<foreignKey -> /root/ref/Title>, computed", "ds/Companies/root/Company")), "a list, a nested table");
		check(ModelRelations.ebxTarget("string", "ds/Companies/root/Company") == null && ModelRelations.ebxTarget(null, "x") == null
			&& ModelRelations.ebxTarget("foreignKey -> /root/Country", "SALES.ORDERS") == null, "not a foreign key, or not an EBX table");

		// a Salesforce reference
		check(Arrays.asList("Account", "Contact").equals(ModelRelations.salesforceTargets("reference(18)", "Related to → Account, Contact")), "the targets after the arrow");
		check(ModelRelations.salesforceTargets("string(80)", "x → Account").isEmpty() && ModelRelations.salesforceTargets("reference", "no arrow").isEmpty(), "only references with targets");

		// declared relations, to a table whose columns were not read too
		final Table company = new Table("S:ds/Companies/root/Company", "", "/root/Company", "ds/Companies/root/Company", Arrays.asList(new Col("id", "INTEGER", "int", null, true),
			new Col("country", "STRING", "foreignKey -> /root/Country", null, false), new Col("parent", "STRING", "foreignKey -> /root/Company", null, false),
			new Col("title", "STRING", "foreignKey -> Other/root/Title", null, false)));
		final Table country = new Table("S:ds/Companies/root/Country", "", "/root/Country", "ds/Companies/root/Country", Arrays.asList(new Col("code", "STRING", "string", null, true)));
		final Table title = new Table("S:ds/Other/root/Title", "", "/root/Title", "ds/Other/root/Title", null);
		List<Relation> found = ModelRelations.of(Arrays.asList(company, country, title), true);
		check(found.size() == 3, "three declared relations: " + found.size());
		check(has(found, company.key, "country", country.key, "code", Kind.DECLARED), "to the key of the target");
		check(has(found, company.key, "parent", company.key, "id", Kind.DECLARED), "to itself");
		check(has(found, company.key, "title", title.key, null, Kind.DECLARED), "to a table whose columns were not read: no target column");

		// deduced relations
		final Table customer = new Table("customer", "SALES", "CUSTOMER", "SALES.CUSTOMER", Arrays.asList(new Col("CUSTOMER_ID", "INTEGER", "INTEGER", null, true), new Col("NAME", "STRING", null, null, false)));
		final Table orders = new Table("orders", "SALES", "ORDERS", "SALES.ORDERS", Arrays.asList(new Col("ORDER_ID", "INTEGER", "BIGINT", null, true),
			new Col("CUSTOMER_ID", "INTEGER", "INTEGER", null, false), new Col("STATUS", "STRING", null, null, false)));
		final Table line = new Table("line", "SALES", "ORDER_LINE", "SALES.ORDER_LINE", Arrays.asList(new Col("ORDER_ID", "INTEGER", "BIGINT", null, true), new Col("LINE_NO", "INTEGER", null, null, true),
			new Col("PRODUCT_ID", "INTEGER", null, null, false)));
		final Table product = new Table("product", "PRODUCT", "PRODUCT", "PRODUCT.PRODUCT", Arrays.asList(new Col("PRODUCT_ID", "INTEGER", null, null, true)));
		final Table ltv = new Table("ltv", "SALES", "CUSTOMER_LTV", "SALES.CUSTOMER_LTV", Arrays.asList(new Col("CUSTOMER_ID", "STRING", null, null, false)));
		found = ModelRelations.of(Arrays.asList(customer, orders, line, product, ltv), true);
		check(has(found, "orders", "CUSTOMER_ID", "customer", "CUSTOMER_ID", Kind.NAMED), "a column named like the key of one other table");
		check(has(found, "line", "ORDER_ID", "orders", "ORDER_ID", Kind.NAMED), "a column of a composite key points to the table whose whole key it is");
		check(has(found, "line", "PRODUCT_ID", "product", "PRODUCT_ID", Kind.NAMED), "across schemas when only one table fits");
		check(!hasFrom(found, "ltv", "CUSTOMER_ID"), "a column of another type is not linked");
		check(!hasFrom(found, "customer", "CUSTOMER_ID") && !hasFrom(found, "orders", "ORDER_ID"), "a table's own single key points nowhere");
		check(found.size() == 3, "nothing else: " + found.size());
		check(ModelRelations.of(Arrays.asList(customer, orders, line, product, ltv), false).isEmpty(), "none when deduction is off");

		// "<table>id" and generic names
		final Table account = new Table("account", "", "accounts", "accounts", Arrays.asList(new Col("id", "INTEGER", null, null, true)));
		final Table contact = new Table("contact", "", "contact", "contact", Arrays.asList(new Col("id", "INTEGER", null, null, true), new Col("account_id", "INTEGER", null, null, false),
			new Col("code", "STRING", null, null, false)));
		found = ModelRelations.of(Arrays.asList(account, contact), true);
		check(found.size() == 1 && has(found, "contact", "account_id", "account", "id", Kind.NAMED), "account_id points to the table accounts, and a column named id or code to nothing: " + found.size());

		// two candidates: none, unless one is in the column's schema
		final Table a = new Table("a", "X", "REGION", "X.REGION", Arrays.asList(new Col("REGION_ID", "INTEGER", null, null, true)));
		final Table b = new Table("b", "Y", "REGION", "Y.REGION", Arrays.asList(new Col("REGION_ID", "INTEGER", null, null, true)));
		final Table cx = new Table("cx", "X", "SHOP", "X.SHOP", Arrays.asList(new Col("SHOP_ID", "INTEGER", null, null, true), new Col("REGION_ID", "INTEGER", null, null, false)));
		final Table cz = new Table("cz", "Z", "DEPOT", "Z.DEPOT", Arrays.asList(new Col("DEPOT_ID", "INTEGER", null, null, true), new Col("REGION_ID", "INTEGER", null, null, false)));
		found = ModelRelations.of(Arrays.asList(a, b, cx, cz), true);
		check(has(found, "cx", "REGION_ID", "a", "REGION_ID", Kind.NAMED) && !hasFrom(found, "cz", "REGION_ID"), "the same schema wins; two candidates elsewhere: no relation");

		// a declared relation is never doubled by a deduced one
		final Table decl = new Table("S:ds/D/root/Order", "", "/root/Order", "ds/D/root/Order", Arrays.asList(new Col("id", "INTEGER", null, null, true),
			new Col("customerid", "STRING", "foreignKey -> /root/Customer", null, false)));
		final Table declTarget = new Table("S:ds/D/root/Customer", "", "/root/Customer", "ds/D/root/Customer", Arrays.asList(new Col("customerid", "STRING", null, null, true)));
		found = ModelRelations.of(new ArrayList<Table>(Arrays.asList(decl, declTarget)), true);
		check(found.size() == 1 && found.get(0).kind == Kind.DECLARED, "declared wins");

		// what the scan wrote (referencedTable / referencedColumn) is the declaration: it wins over the names
		final Table buyer = new Table("b", "SALES", "CUSTOMER", "SALES.CUSTOMER", Arrays.asList(new Col("CUSTOMER_ID", "INTEGER", null, null, true)));
		final Table ref = new Table("r", "REF", "COUNTRY", "REF.COUNTRY", Arrays.asList(new Col("ISO2", "STRING", null, null, true)));
		final Table line2 = new Table("l", "SALES", "ORDER_LINE", "SALES.ORDER_LINE", Arrays.asList(new Col("ORDER_ID", "INTEGER", null, null, true), new Col("LINE_NO", "INTEGER", null, null, true)));
		final Table order2 = new Table("o", "SALES", "ORDERS", "SALES.ORDERS", Arrays.asList(new Col("ORDER_ID", "INTEGER", null, null, true),
			new Col("BUYER", "INTEGER", "INTEGER", null, false, "SALES.CUSTOMER", "CUSTOMER_ID"), new Col("SHIP_TO", "STRING", null, null, false, "REF.COUNTRY", null),
			new Col("CUSTOMER_ID", "INTEGER", null, null, false, "ARCHIVE.CUSTOMER_2019", "ID"), new Col("NOTE", "STRING", null, null, false, "  ", null)));
		final Table shipment = new Table("s", "SALES", "SHIPMENT", "SALES.SHIPMENT", Arrays.asList(new Col("SHIPMENT_ID", "INTEGER", null, null, true),
			new Col("ORDER_ID", "INTEGER", null, null, false, "SALES.ORDER_LINE", "ORDER_ID"), new Col("LINE_NO", "INTEGER", null, null, false, "SALES.ORDER_LINE", "LINE_NO")));
		found = ModelRelations.of(Arrays.asList(buyer, ref, line2, order2, shipment), true);
		check(has(found, "o", "BUYER", "b", "CUSTOMER_ID", Kind.DECLARED), "a declared foreign key whose name says nothing");
		check(has(found, "o", "SHIP_TO", "r", "ISO2", Kind.DECLARED), "no column given: the key of the target");
		check(!hasFrom(found, "o", "CUSTOMER_ID"), "declared to a table the catalog does not hold: nothing drawn, and nothing deduced on top of a declaration");
		check(has(found, "s", "ORDER_ID", "l", "ORDER_ID", Kind.DECLARED) && has(found, "s", "LINE_NO", "l", "LINE_NO", Kind.DECLARED), "a two-column foreign key: each column to its own");
		check(has(found, "l", "ORDER_ID", "o", "ORDER_ID", Kind.NAMED), "a column nothing is declared on is still read by its name");
		check(found.size() == 5, "nothing else (a blank declaration is none): " + found.size());
		// several targets (a Salesforce field that points to several objects): one relation each, to the key of each
		final Table who = new Table("t", "", "Task", "Task", Arrays.asList(new Col("Id", "STRING", "id", null, true), new Col("WhoId", "STRING", "reference(18)", "Name \u2192 Contact, Lead", false, "Contact, Lead", "Id")));
		final Table contact2 = new Table("c", "", "Contact", "Contact", Arrays.asList(new Col("Id", "STRING", "id", null, true)));
		final Table lead = new Table("d", "", "Lead", "Lead", null);
		found = ModelRelations.of(Arrays.asList(who, contact2, lead), true);
		check(found.size() == 2 && has(found, "t", "WhoId", "c", "Id", Kind.DECLARED) && has(found, "t", "WhoId", "d", null, Kind.DECLARED), "several targets, once each (not doubled by the description): " + found.size());

		check("ds/Companies".equals(ModelRelations.group(null, "ds/Companies/root/Company")) && "SALES".equals(ModelRelations.group("SALES", "SALES.ORDERS"))
			&& "".equals(ModelRelations.group("", "Account")), "the group of a table: its schema, or dataspace/dataset of an EBX table");
		System.out.println("PASS: model relations (EBX foreign keys, Salesforce references, deduction by key name and table name, ambiguity, groups)");
	}

	private static boolean has(final List<Relation> pRelations, final String pFrom, final String pColumn, final String pTo, final String pToColumn, final Kind pKind)
	{
		for (final Relation r : pRelations)
		{
			if (r.from.equals(pFrom) && r.fromColumn.equals(pColumn) && r.to.equals(pTo) && (pToColumn == null ? r.toColumn == null : pToColumn.equals(r.toColumn)) && r.kind == pKind)
			{
				return true;
			}
		}
		return false;
	}

	private static boolean hasFrom(final List<Relation> pRelations, final String pFrom, final String pColumn)
	{
		for (final Relation r : pRelations)
		{
			if (r.from.equals(pFrom) && r.fromColumn.equals(pColumn))
			{
				return true;
			}
		}
		return false;
	}

	private static void check(final boolean pOk, final String pWhy)
	{
		if (!pOk)
		{
			throw new AssertionError(pWhy);
		}
	}
}
