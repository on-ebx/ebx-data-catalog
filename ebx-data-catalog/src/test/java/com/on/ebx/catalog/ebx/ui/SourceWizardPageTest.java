package com.on.ebx.catalog.ebx.ui;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Locale;

import com.on.ebx.catalog.ebx.SourceWizard;

/**
 * Renders the source wizard (2026-12-01) from fixtures: the four steps, the connection cards (scannable first, the others
 * hidden until asked, the one already used flagged), escaping, both languages, a refusal that reopens the right step with
 * the entry kept, the page shown after the creation. With a file path as argument, also writes a standalone preview of the
 * page (stylesheets and script inlined) to try the script in a browser; {@code -Dpreview.locale=fr} for French,
 * {@code -Dpreview.done=true} for the page after the creation.
 */
public final class SourceWizardPageTest
{
	public static void main(final String[] args) throws Exception
	{
		final String html = SourceWizardPage.render(fixture(Locale.ENGLISH));
		for (int step = 1; step <= 4; step++) check(html.contains("<section class=\"ftpw-panel\" data-step=\"" + step + "\""), "step " + step + " is in the page");
		check(html.contains("id=\"ftsw\" data-step=\"1\" data-ids=\"DEMO_H2,EBX_TEST\""), "opens on step 1, existing ids handed to the script");
		check(html.contains("name=\"ftswConnector\" value=\"SnowDemo\"") && html.contains("data-platform=\"SNOWFLAKE\"") && html.contains("data-flows=\"scan,profile,sample,usage,lineage\""),
			"a connection card carries what the next steps propose");
		check(html.contains("data-grant=\"true\"") && html.contains("data-family=\"bi\""), "access and scope family per card");
		check(html.contains("Already the connection of DEMO_H2"), "a connection already catalogued is flagged");
		check(html.contains("data-id=\"Gleif\"") && html.contains("data-scannable=\"false\"") && html.matches("(?s).*data-id=\"Gleif\"[^>]* hidden>.*") && html.contains("Also show the 1 connection(s)"),
			"a connection the catalog cannot scan is hidden until asked");
		check(html.contains("acme.snowflakecomputing.com") && !html.contains("secret"), "the host is shown, never the credentials");
		check(!html.contains("<b><img") && html.contains("&lt;img src=x onerror=alert(1)&gt;"), "connection label escaped");
		check(html.contains("id=\"ftswNone\"") && html.contains("Known from lineage only"), "a source without connection can be chosen");
		check(html.contains("id=\"ftswFile\"") && html.contains("Filled from an OpenLineage file") && html.contains("id=\"ftswOlInput\" accept=\".json,.ndjson,.jsonl")
			&& html.contains("name=\"ftswOlFile\" id=\"ftswOlFile\" value=\"\"") && html.contains("id=\"ftswOlNamespaces\" hidden") && html.contains("&quot;ol.summary&quot;:"),
			"a source filled from an OpenLineage file can be chosen, its texts handed to the script");
		check(html.contains("id=\"ftswFlowsHint\"") && html.contains("&quot;ol.reviewLead&quot;:&quot;Creating the source creates no flow")
			&& html.contains("&quot;reviewLeadNone&quot;:"), "the review's lead and hint have their texts for a source without connection");
		check(html.contains("id=\"ftswNewConnection\" target=\"_blank\"") && html.contains("Connectors/root/Connector?service=ConnectorCatalog&amp;serviceMode=TABLE_VIEW"),
			"a missing connection is created in the Connectors module, in another tab");
		check(html.contains("id=\"ftswReload\""), "the list can be read again");
		check(html.contains("<option value=\"SNOWFLAKE\" data-family=\"sql\">Snowflake</option>") && html.contains("value=\"PROD\" checked"), "platforms listed, production by default");
		check(html.contains("data-family=\"ebx\">Dataspaces to inventory") && html.contains("data-family=\"bi\">Workspaces to inventory"), "the scope label follows the platform");
		check(html.contains("placeholder=\"GRANT SELECT ON ${asset} TO ${user}\""), "access statements offered with their placeholders");
		check(!html.contains("role=\"alert\""), "no refusal on first display");
		check(html.contains("&quot;idFree&quot;:&quot;This identifier is free.&quot;"), "script texts handed over as JSON");
		check(html.contains("data-standard=\"/ebx-ui/ui/advanced/data/BDataCatalog/DataCatalog/root/Source?service=@creation\""), "the standard form is one click away");
		check(html.contains(" data-user=\"alice\"") && html.contains("data-origin=\"/root/Source|new\""), "origin and user for the way back");

		final String french = SourceWizardPage.render(fixture(Locale.FRENCH));
		check(french.contains("Nouvelle source") && french.contains("Utiliser le formulaire standard") && french.contains("Schémas à inventorier") && french.contains("Déjà la connexion de DEMO_H2"),
			"French page");
		check(french.contains("Rien n’est enregistré"), "French apostrophes kept");

		// no connection at all, no Connectors module
		final SourceWizardPage.Model bare = fixture(Locale.ENGLISH);
		bare.connections.clear();
		bare.connectorsAvailable = false;
		bare.connectionCatalogURI = "";
		final String nothing = SourceWizardPage.render(bare);
		check(nothing.contains("The Connectors module is not available") && nothing.contains("No connection yet") && !nothing.contains("ftswSearch") && !nothing.contains("ftswNewConnection"),
			"without connections: says so, offers no search");

		// refused by the server: back on the first step concerned, entry kept, fields marked
		final SourceWizardPage.Model refused = fixture(Locale.ENGLISH);
		refused.draft.connector = "SnowDemo";
		refused.draft.id = "DEMO_H2";
		refused.draft.label = "Snow \"demo\"";
		refused.draft.platform = "SNOWFLAKE";
		refused.draft.description = "All <the> tables";
		refused.draft.grantSql = "GRANT SELECT ON ${asset} TO ${user}";
		final SourceWizard.Reference ref = new SourceWizard.Reference();
		ref.sourceIds.addAll(Arrays.asList("DEMO_H2"));
		ref.connectors.add("SnowDemo");
		refused.problems = SourceWizard.problems(refused.draft, ref);
		final String again = SourceWizardPage.render(refused);
		check(again.contains("id=\"ftsw\" data-step=\"2\""), "reopens on the first step refused");
		check(again.contains("role=\"alert\"") && again.contains("A source already has this identifier.") && again.contains("A grant statement needs its revoke statement."), "every refusal listed");
		check(again.contains("value=\"Snow &quot;demo&quot;\"") && again.contains(">All &lt;the&gt; tables</textarea>") && again.contains("value=\"SnowDemo\" checked"), "entry kept and escaped");
		check(again.contains("class=\"ftpw-field ftpw-bad\" data-field=\"id\"") && again.contains("class=\"ftpw-field ftpw-bad\" data-field=\"revokeSql\"") && again.contains("<details class=\"ftsw-access\" id=\"ftswAccess\" open>"),
			"refused fields marked, access section open");

		final SourceWizardPage.Model failed = fixture(Locale.ENGLISH);
		failed.failure = "No right to create <Source>";
		check(SourceWizardPage.render(failed).contains("data-step=\"4\"") && SourceWizardPage.render(failed).contains("EBX refused the creation: No right to create &lt;Source&gt;"), "EBX's refusal shown on the last step");

		// after the creation
		final SourceWizardPage.Done done = done(Locale.ENGLISH);
		final String page = SourceWizardPage.created(done);
		check(!page.contains("ftswImport"), "no import block without a file");
		final SourceWizardPage.Done fromFile = done(Locale.ENGLISH);
		fromFile.olFile = true;
		fromFile.noConnection = true;
		fromFile.namespace = "snowflake://acme/<A>";
		fromFile.importURI = "/ebx-data-catalog/rest/v1/openlineage";
		final String filled = SourceWizardPage.created(fromFile);
		check(filled.contains("id=\"ftswImport\" data-uri=\"/ebx-data-catalog/rest/v1/openlineage\" data-source=\"SNOW_DEMO\" data-namespace=\"snowflake://acme/&lt;A&gt;\"")
			&& filled.contains("namespace snowflake://acme/&lt;A&gt; in the file") && filled.contains("id=\"ftswImportPickInput\"") && filled.contains("&quot;ol.imported&quot;:"),
			"page after a file source: the import block, its namespace escaped, its texts");
		final SourceWizardPage.Done fromFileFr = done(Locale.FRENCH);
		fromFileFr.olFile = true;
		fromFileFr.namespace = "s3://b";
		fromFileFr.importURI = "/x";
		check(SourceWizardPage.created(fromFileFr).contains("Import du fichier OpenLineage") && SourceWizardPage.created(fromFileFr).contains("l’espace de noms s3://b du fichier"), "the import block in French");
		check(page.contains("Source “Snowflake &lt;demo&gt;” created") && page.contains("SNOW_DEMO is in the catalog with 3 flow(s)") && page.contains("id=\"ftswScan\""), "page after the creation");
		check(page.contains("<li class=\"ok\">Catalog scan: SNOW_DEMO</li>") && page.contains("data-record-origin=\"/root/Source|SNOW_DEMO\""), "flows listed, way back to the explorer");
		final SourceWizardPage.Done refusedFlows = done(Locale.FRENCH);
		refusedFlows.flows.clear();
		refusedFlows.scanURI = "";
		refusedFlows.flowProblem = "Droit Connectors MANAGE manquant";
		final String noFlow = SourceWizardPage.created(refusedFlows);
		check(noFlow.contains("aucun flux n’a été créé") && noFlow.contains("Droit Connectors MANAGE manquant") && !noFlow.contains("ftswScan") && noFlow.contains("ftmk-btn ftmk-btn-primary\" id=\"ftswOpen\""),
			"no flow: says why, Open becomes the first action");
		final java.util.List<String> labels = new java.util.ArrayList<String>(Arrays.asList("Catalog sample: X", "Catalog access grant: X", "Catalog scan: X", "Other flow", "Catalog profile: X"));
		SourceWizardUserService.order(labels);
		check(labels.equals(Arrays.asList("Catalog scan: X", "Catalog profile: X", "Catalog sample: X", "Catalog access grant: X", "Other flow")), "flows listed in the order they run: " + labels);
		// the page script carries the same table (source-wizard.js platformOfNamespace)
		final String script = SourceWizardUserService.script();
		for (final String scheme : new String[] { "snowflake", "databricks", "bigquery", "postgres", "oracle", "sqlserver", "mssql", "azuresql", "mysql", "mariadb", "'h2'", "'kafka'", "'ebx'",
			"'s3'", "'s3a'", "'gs'", "'abfss'", "'wasbs'", "'hdfs'", "'file'" })
		{
			check(script.contains(scheme), "the page script maps the scheme " + scheme);
		}

		check(SourceWizardUserService.script().contains("storeOf(root)") && SourceWizardUserService.script().contains("ftswReloadSubmit"), "the wizard script is packaged");

		if (args.length > 0)
		{
			final String resources = args.length > 1 ? args[1] : ".";
			final boolean showDone = Boolean.getBoolean("preview.done");
			final Locale locale = "fr".equals(System.getProperty("preview.locale")) ? Locale.FRENCH : Locale.ENGLISH;
			final String body = showDone ? SourceWizardPage.created(done(locale)) : SourceWizardPage.render(fixture(locale));
			final String preview = "<!doctype html><html><head><meta charset=\"utf-8\"><title>Source wizard preview</title><style>body{margin:0;background:#f6f7f9}"
				+ new String(Files.readAllBytes(Paths.get(resources, "webapp/www/common/stylesheets/catalog/marketplace.css")), StandardCharsets.UTF_8)
				+ new String(Files.readAllBytes(Paths.get(resources, "webapp/www/common/stylesheets/catalog/product-wizard.css")), StandardCharsets.UTF_8)
				+ new String(Files.readAllBytes(Paths.get(resources, "webapp/www/common/stylesheets/catalog/source-wizard.css")), StandardCharsets.UTF_8)
				+ "</style></head><body><form onsubmit=\"return false\">" + body
				+ "<button type=\"button\" id=\"ftswSubmit\" onclick=\"var f=document.forms[0];document.title='POSTED '+['ftswConnector','ftswNoConnection','ftswId','ftswLabel','ftswPlatform','ftswSchemaFilter'].map(function(n){var e=f.elements[n];return n+'='+(e?e.value:'');}).join(' ')\">submit</button>"
				+ "<button type=\"button\" id=\"ftswReloadSubmit\" onclick=\"document.title='RELOAD'\">reload</button>"
				+ "</form><script>" + SourceWizardUserService.script() + "</script></body></html>";
			Files.write(Paths.get(args[0]), preview.getBytes(StandardCharsets.UTF_8));
		}
		System.out.println("PASS: SourceWizardPageTest");
	}

	static SourceWizardPage.Model fixture(final Locale pLocale)
	{
		final SourceWizardPage.Model model = new SourceWizardPage.Model();
		model.locale = pLocale;
		model.user = "alice";
		model.standardURI = "/ebx-ui/ui/advanced/data/BDataCatalog/DataCatalog/root/Source?service=@creation";
		model.explorerURI = "/ebx-ui/ui/custom/DataMarketplace/action/905";
		model.connectionCatalogURI = "/ebx-ui/ui/advanced/data/BConnectors/Connectors/root/Connector?service=ConnectorCatalog&serviceMode=TABLE_VIEW";
		model.sourceIds.addAll(Arrays.asList("DEMO_H2", "EBX_TEST"));
		model.people.add(new ProductWizardPage.Option("alice", "Alice Martin", ""));
		model.people.add(new ProductWizardPage.Option("bob", "Bob Durand", ""));
		model.connections.add(connection("SnowDemo", "Snowflake demo", "snowflake", "https://acme.snowflakecomputing.com", true));
		final SourceWizard.Connection h2 = connection("CatalogDemoH2", "Catalog demo (H2)", "h2", "", true);
		h2.sources.add("DEMO_H2");
		model.connections.add(h2);
		model.connections.add(connection("PowerBI", "Power BI tenant", "powerbi", "https://api.powerbi.com/v1.0/myorg", false));
		model.connections.add(connection("Xss", "<img src=x onerror=alert(1)>", "postgresql", "postgres://user:secret@db.local:5432/dwh", true));
		model.connections.add(connection("Gleif", "GLEIF", "rest", "https://api.gleif.org/api/v1", true));
		return model;
	}

	static SourceWizard.Connection connection(final String pId, final String pLabel, final String pType, final String pBaseUrl, final boolean pActive)
	{
		final SourceWizard.Connection c = new SourceWizard.Connection();
		c.id = pId;
		c.label = pLabel;
		c.type = pType;
		c.host = SourceWizard.host(pBaseUrl);
		c.active = pActive;
		return c;
	}

	static SourceWizardPage.Done done(final Locale pLocale)
	{
		final SourceWizardPage.Done done = new SourceWizardPage.Done();
		done.locale = pLocale;
		done.user = "alice";
		done.id = "SNOW_DEMO";
		done.label = "Snowflake <demo>";
		done.flows.addAll(Arrays.asList("Catalog profile: SNOW_DEMO", "Catalog sample: SNOW_DEMO", "Catalog scan: SNOW_DEMO"));
		done.recordURI = "#record";
		done.explorerURI = "#explorer";
		done.againURI = "#again";
		done.scanURI = "#scan";
		return done;
	}

	static void check(final boolean pCondition, final String pWhat)
	{
		if (!pCondition) throw new AssertionError(pWhat);
	}
}
