package com.on.ebx.catalog.ebx;

import java.util.Arrays;
import java.util.List;

/** The rules of the data product wizard, without EBX: the proposed code, the posted lists, every refusal and its step. */
public final class ProductWizardTest
{
	public static void main(final String[] args)
	{
		check("COMPANY_360".equals(ProductWizard.suggestCode("Company 360°")), "name to code: capitals, underscores, trailing sign dropped");
		check("REFERENTIEL_CLIENTS_EUROPEENS".equals(ProductWizard.suggestCode("Référentiel clients européens")), "accents folded");
		check("P_360_VIEW".equals(ProductWizard.suggestCode("360 view")), "a code never starts with a digit");
		check(ProductWizard.suggestCode("  ").isEmpty() && ProductWizard.suggestCode(null).isEmpty(), "nothing to propose from an empty name");
		final String longCode = ProductWizard.suggestCode("A very long data product name that goes on and on, far beyond what a code should ever hold");
		check(longCode.length() <= ProductWizard.CODE_MAX && !longCode.endsWith("_") && longCode.matches(ProductWizard.CODE_PATTERN), "long name cut at 60, still a valid code");
		check(ProductWizard.suggestCode("Sales / EMEA -- orders").matches(ProductWizard.CODE_PATTERN), "what is proposed always passes the code rule");

		check(Arrays.asList("1", "2").equals(ProductWizard.list(" 1, 2,,2 ")), "posted list: trimmed, no blank, no duplicate, order kept");
		check(ProductWizard.list(null).isEmpty() && ProductWizard.list("").isEmpty(), "empty posted list");

		final ProductWizard.Reference ref = new ProductWizard.Reference();
		ref.productCodes.add("COMPANY_360");
		ref.domains.add("SALES");
		ref.people.add("alice");
		ref.assets.addAll(Arrays.asList("31", "33"));
		ref.tags.add("PERSONAL_DATA");
		ref.sources.add("SNOW_DEMO");

		final ProductWizard.Draft minimal = new ProductWizard.Draft();
		minimal.name = "Orders";
		minimal.code = "ORDERS";
		check(ProductWizard.problems(minimal, ref).isEmpty(), "a name and a free code are enough for a draft");

		final ProductWizard.Draft empty = new ProductWizard.Draft();
		check(keys(ProductWizard.problems(empty, ref)).equals("1:name:wizard.error.nameRequired 1:code:wizard.error.codeRequired"), "empty draft: name and code, both on step 1");

		final ProductWizard.Draft taken = draft("Company", "COMPANY_360");
		check(keys(ProductWizard.problems(taken, ref)).equals("1:code:wizard.error.codeTaken"), "a code already used is refused");
		check(keys(ProductWizard.problems(draft("x", "company"), ref)).equals("1:code:wizard.error.codeInvalid"), "lower case code refused");
		check(keys(ProductWizard.problems(draft("x", "A"), ref)).equals("1:code:wizard.error.codeInvalid"), "one-letter code refused");

		final ProductWizard.Draft forged = draft("Orders", "ORDERS");
		forged.domain = "NOPE";
		forged.url = "javascript:alert(1)";
		forged.assets = Arrays.asList("31", "999");
		forged.owner = "mallory";
		forged.refreshFrequency = "SOMETIMES";
		forged.tags = Arrays.asList("NOPE");
		forged.status = "LIVE";
		check(keys(ProductWizard.problems(forged, ref)).equals("1:domain:wizard.error.unknownDomain 1:url:wizard.error.url 2:assets:wizard.error.unknownAsset 3:owner:wizard.error.unknownPerson "
			+ "3:refreshFrequency:wizard.error.refresh 3:tags:wizard.error.unknownTag 5:status:wizard.error.status"), "forged values refused, in the order of the steps");

		final ProductWizard.Draft published = draft("Orders", "ORDERS");
		published.status = "PUBLISHED";
		check(keys(ProductWizard.problems(published, ref)).equals("5:status:wizard.error.notPublishable"), "published needs a description, an owner and an asset");
		published.description = "Every order line.";
		published.owner = "alice";
		published.assets = Arrays.asList("31");
		check(ProductWizard.problems(published, ref).isEmpty() && ProductWizard.publishable(published), "complete product can be published at creation");

		final ProductWizard.Draft port = draft("Orders", "ORDERS");
		port.port = true;
		check(keys(ProductWizard.problems(port, ref)).equals("4:portSource:wizard.error.portSourceRequired"), "a proposed port needs its platform");
		port.portSource = "SNOW_DEMO";
		port.portLag = "0";
		check(keys(ProductWizard.problems(port, ref)).equals("4:portLag:wizard.error.portLag"), "lag must be above zero");
		port.portLag = "90";
		check(ProductWizard.problems(port, ref).isEmpty(), "proposed port accepted");
		port.port = false;
		port.portSource = "NOPE";
		check(ProductWizard.problems(port, ref).isEmpty(), "port fields ignored when the port is not proposed");

		check("COMPANY_360.SNOWFLAKE".equals(ProductWizard.portCode("COMPANY_360", "Snowflake", "SNOW_DEMO")), "port code from the platform");
		check("ORDERS.SNOW_DEMO".equals(ProductWizard.portCode("ORDERS", "", "snow-demo")), "port code from the source id when the platform is empty");
		check(new ProductWizard.Draft().isBlank() && !minimal.isBlank(), "blank draft detected");
		System.out.println("PASS: ProductWizardTest");
	}

	static ProductWizard.Draft draft(final String pName, final String pCode)
	{
		final ProductWizard.Draft d = new ProductWizard.Draft();
		d.name = pName;
		d.code = pCode;
		return d;
	}

	static String keys(final List<ProductWizard.Problem> pProblems)
	{
		final StringBuilder sb = new StringBuilder();
		for (final ProductWizard.Problem p : pProblems) sb.append(sb.length() == 0 ? "" : " ").append(p);
		return sb.toString();
	}

	static void check(final boolean pCondition, final String pWhat)
	{
		if (!pCondition) throw new AssertionError(pWhat);
	}
}
