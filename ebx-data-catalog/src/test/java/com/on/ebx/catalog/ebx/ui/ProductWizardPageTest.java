package com.on.ebx.catalog.ebx.ui;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Locale;

import com.on.ebx.catalog.ebx.ProductWizard;

/**
 * Renders the data product wizard from fixtures: the five steps, escaping, both languages, a refusal that reopens the
 * right step with the entry kept, the page shown after the creation. With a file path as argument, also writes a
 * standalone preview of the page (stylesheets and script inlined) to try the script in a browser; {@code -Dpreview.locale=fr}
 * for French, {@code -Dpreview.refused=true} for the page as it comes back from a refusal.
 */
public final class ProductWizardPageTest
{
	public static void main(final String[] args) throws Exception
	{
		final ProductWizardPage.Model model = fixture(Locale.ENGLISH);
		final String html = ProductWizardPage.render(model);
		for (int step = 1; step <= 5; step++) check(html.contains("<section class=\"ftpw-panel\" data-step=\"" + step + "\""), "step " + step + " is in the page");
		check(html.contains("data-step=\"1\" data-codes=\"COMPANY_360,ORDERS\""), "opens on step 1, existing codes handed to the script");
		check(html.contains("id=\"ftpwStandard\"") && html.contains("data-standard=\"/ebx-ui/ui/advanced/data/BDataCatalog/DataCatalog/root/DataProduct?service=@creation\""), "the standard form is one click away");
		check(html.contains("name=\"ftpwName\"") && html.contains("name=\"ftpwCode\"") && html.contains("name=\"ftpwAssets\"") && html.contains("name=\"ftpwTags\"") && html.contains("name=\"ftpwAfter\""), "posted fields present");
		check(!html.contains("<script>alert(1)</script>") && html.contains("&lt;script&gt;alert(1)&lt;/script&gt;"), "asset name escaped");
		check(html.contains("data-owner=\"alice\"") && html.contains(">Sales</option>"), "a domain carries its owner for the proposal");
		check(html.contains("data-platform=\"EBX\"") && html.contains("ftmk-trust-high") && html.contains("ftmk-trust-low"), "assets carry platform and trust band");
		check(html.contains("<option value=\"SNOW_DEMO\" data-platform=\"SNOWFLAKE\">Snowflake demo</option>"), "target platforms listed");
		check(html.contains("data-tag=\"PERSONAL_DATA\"") && html.contains("<span>Privacy</span>"), "tags grouped by family");
		check(!html.contains("role=\"alert\""), "no refusal on first display");
		check(html.contains("&quot;codeFree&quot;:&quot;This code is free.&quot;"), "script texts handed over as JSON");

		final String french = ProductWizardPage.render(fixture(Locale.FRENCH));
		check(french.contains("Nouveau produit de données") && french.contains("Utiliser le formulaire standard") && french.contains("Actifs membres"), "French page");
		check(french.contains("Rien n’est encore enregistré"), "French apostrophes kept");

		// refused by the server: back on the first step concerned, entry kept, fields marked
		final ProductWizardPage.Model refused = fixture(Locale.ENGLISH);
		refused.draft.name = "Orders \"2026\"";
		refused.draft.code = "ORDERS";
		refused.draft.description = "Every <order> line";
		refused.draft.assets = Arrays.asList("31");
		refused.draft.tags = Arrays.asList("PERSONAL_DATA");
		refused.draft.refreshFrequency = "DAILY";
		refused.draft.port = true;
		final ProductWizard.Reference ref = new ProductWizard.Reference();
		ref.productCodes.add("ORDERS");
		ref.assets.add("31");
		ref.tags.add("PERSONAL_DATA");
		refused.problems = ProductWizard.problems(refused.draft, ref);
		final String again = ProductWizardPage.render(refused);
		check(again.contains("id=\"ftpw\" data-step=\"1\""), "reopens on the first step refused");
		check(again.contains("role=\"alert\"") && again.contains("Another data product already uses this code.") && again.contains("Choose the target platform of the proposed port"), "every refusal listed");
		check(again.contains("value=\"Orders &quot;2026&quot;\"") && again.contains(">Every &lt;order&gt; line</textarea>"), "entry kept and escaped");
		check(again.contains("value=\"31\" checked") && again.contains("class=\"ftpw-tag on\" data-tag=\"PERSONAL_DATA\"") && again.contains("value=\"DAILY\" checked") && again.contains("id=\"ftpwPort\" value=\"1\" checked"), "choices kept");
		check(again.contains("class=\"ftpw-field ftpw-bad\" data-field=\"code\"") && again.contains("class=\"ftpw-field ftpw-bad\" data-field=\"portSource\""), "refused fields marked");

		final ProductWizardPage.Model failed = fixture(Locale.ENGLISH);
		failed.failure = "No right to create <DataProduct>";
		final String failure = ProductWizardPage.render(failed);
		check(failure.contains("data-step=\"5\"") && failure.contains("EBX refused the creation: No right to create &lt;DataProduct&gt;"), "EBX's own refusal shown on the last step, escaped");

		final ProductWizardPage.Model noPorts = fixture(Locale.ENGLISH);
		noPorts.portsAvailable = false;
		check(!ProductWizardPage.render(noPorts).contains("name=\"ftpwPort\""), "no port offered when the model has no OutputPort table");

		final String done = ProductWizardPage.created(Locale.ENGLISH, "Orders <b>", "ORDERS", 2, "#record", "#explorer", "#again", false, "alice");
		check(done.contains("“Orders &lt;b&gt;” is created") && done.contains("with 2 output port(s)") && done.contains("data-record-origin=\"/root/DataProduct|ORDERS\"") && done.contains("data-open-now=\"false\""), "page after the creation");
		check(ProductWizardPage.created(Locale.FRENCH, "Commandes", "ORDERS", 0, "#r", "#e", "#a", true, "alice").contains("« Commandes » est créé"), "page after the creation, French, no port");

		// the browser storage of the wizard is keyed by the EBX user: the server writes the id on the container, escaped
		final String owner = ProductWizardPage.render(fixture(Locale.ENGLISH));
		check(owner.contains(" data-user=\"alice\"") && owner.contains("data-origin-key=\"ftdcOrigin\""), "the wizard container carries the user (data-user) next to the key prefix");
		check(done.contains(" data-user=\"alice\""), "the page after the creation carries the user too");
		final ProductWizardPage.Model hostile = fixture(Locale.ENGLISH);
		hostile.user = "a\"><script>x</script>";
		check(!ProductWizardPage.render(hostile).contains("<script>x") && ProductWizardPage.render(hostile).contains("data-user=\"a&quot;&gt;&lt;script&gt;"), "the user id is escaped in the attribute");
		check(ProductWizardUserService.script().contains("g.ftdcStore = store") && ProductWizardUserService.script().contains("storeOf(root)"), "the wizard script carries the storage helper it uses");

		if (args.length > 0)
		{
			final String resources = args.length > 1 ? args[1] : ".";
			final String page = "<!doctype html><html><head><meta charset=\"utf-8\"><title>Data product wizard preview</title><style>body{margin:0;background:#f6f7f9}"
				+ new String(Files.readAllBytes(Paths.get(resources, "webapp/www/common/stylesheets/catalog/marketplace.css")), StandardCharsets.UTF_8)
				+ new String(Files.readAllBytes(Paths.get(resources, "webapp/www/common/stylesheets/catalog/product-wizard.css")), StandardCharsets.UTF_8)
				+ "</style></head><body><form onsubmit=\"return false\">" + ProductWizardPage.render(Boolean.getBoolean("preview.refused") ? refused : fixture("fr".equals(System.getProperty("preview.locale")) ? Locale.FRENCH : Locale.ENGLISH))
				+ "<button type=\"button\" id=\"ftpwSubmit\" onclick=\"document.title='POSTED after='+document.getElementById('ftpwAfter').value+' assets='+document.getElementById('ftpwAssets').value+' tags='+document.getElementById('ftpwTags').value\">submit</button>"
				+ "</form><script>" + ProductWizardUserService.script() + "</script></body></html>";
			Files.write(Paths.get(args[0]), page.getBytes(StandardCharsets.UTF_8));
		}
		System.out.println("PASS: ProductWizardPageTest");
	}

	static ProductWizardPage.Model fixture(final Locale pLocale)
	{
		final ProductWizardPage.Model model = new ProductWizardPage.Model();
		model.locale = pLocale;
		model.user = "alice";
		model.standardURI = "/ebx-ui/ui/advanced/data/BDataCatalog/DataCatalog/root/DataProduct?service=@creation";
		model.explorerURI = "/ebx-ui/ui/custom/DataMarketplace/action/904";
		model.productCodes.addAll(Arrays.asList("ORDERS", "COMPANY_360"));
		model.domains.add(new ProductWizardPage.Option("SALES", "Sales", "alice"));
		model.domains.add(new ProductWizardPage.Option("FINANCE", "Finance", ""));
		model.people.add(new ProductWizardPage.Option("alice", "Alice Martin", ""));
		model.people.add(new ProductWizardPage.Option("bob", "Bob Durand", ""));
		model.tags.add(new ProductWizardPage.Option("PERSONAL_DATA", "Personal data", "Privacy"));
		model.tags.add(new ProductWizardPage.Option("GOLDEN", "Golden record", "Quality"));
		model.tags.add(new ProductWizardPage.Option("MISC", "Misc", ""));
		model.platforms.add(new ProductWizardPage.Option("SNOW_DEMO", "Snowflake demo", "SNOWFLAKE"));
		model.assets.add(asset("31", "Company", "Companies/Companies/root/Company", "TABLE", "SALES", "EBX_SELF", "This EBX instance", "EBX", 82));
		model.assets.add(asset("33", "Contact", "Companies/Companies/root/Contact", "TABLE", "SALES", "EBX_SELF", "This EBX instance", "EBX", 64));
		model.assets.add(asset("40", "<script>alert(1)</script>", "TPCH_SF1.ORDERS", "TABLE", "FINANCE", "SNOW_DEMO", "Snowflake demo", "SNOWFLAKE", 35));
		model.assets.add(asset("41", "", "TPCH_SF1.LINEITEM", "VIEW", "", "SNOW_DEMO", "Snowflake demo", "SNOWFLAKE", 51));
		return model;
	}

	static ProductWizardPage.AssetRow asset(final String pId, final String pName, final String pQualifiedName, final String pKind, final String pDomain, final String pSource, final String pSourceLabel,
		final String pPlatform, final int pTrust)
	{
		final ProductWizardPage.AssetRow row = new ProductWizardPage.AssetRow();
		row.id = pId;
		row.name = pName;
		row.qualifiedName = pQualifiedName;
		row.kind = pKind;
		row.domain = pDomain;
		row.source = pSource;
		row.sourceLabel = pSourceLabel;
		row.platform = pPlatform;
		row.trust = pTrust;
		return row;
	}

	static void check(final boolean pCondition, final String pWhat)
	{
		if (!pCondition) throw new AssertionError(pWhat);
	}
}
