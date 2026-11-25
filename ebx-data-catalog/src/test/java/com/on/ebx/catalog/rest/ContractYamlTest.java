package com.on.ebx.catalog.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Audit X3-08: GET /v1/ports/{id}/contract writes YAML with Jackson's YAMLMapper over SnakeYAML. SnakeYAML went from 1.33 to 2.3 and Jackson from
 * 2.14.2 to 2.18.12 in 1.4.1: the text of a representative contract (every shape the contract builder emits: strings with quotes, a colon and
 * accents, a multi-line text folded over two lines, booleans, integers, a double, a null, nested arrays of objects, an empty object and an empty
 * array) must be byte for byte what 1.4.0 wrote. The expected text below was produced by the 1.4.0 jars (Jackson 2.14.2, SnakeYAML 1.33) and
 * compared with the output of the 1.4.1 jars: identical.
 */
public final class ContractYamlTest
{
	static final String EXPECTED = "---\n"
		+ "apiVersion: \"v3.0.2\"\n"
		+ "kind: \"DataContract\"\n"
		+ "id: \"customer-360\"\n"
		+ "name: \"Customer 360: golden records\"\n"
		+ "version: \"1\"\n"
		+ "status: \"proposed\"\n"
		+ "domain: \"Sales & Marketing\"\n"
		+ "dataProduct: \"CUSTOMER_360\"\n"
		+ "description:\n"
		+ "  purpose: \"Everything we know about a customer: it's \\\"golden\\\", 100% merged.\"\n"
		+ "  usage: \"Questions this product answers:\\n- Who is the customer?\\n- Where do they\\\n"
		+ "    \\ live?\"\n"
		+ "  limitations: \"\"\n"
		+ "tags:\n"
		+ "- \"pii\"\n"
		+ "- \"true\"\n"
		+ "- \"123\"\n"
		+ "- \"été\"\n"
		+ "team:\n"
		+ "- username: \"Ada Lovelace\"\n"
		+ "  role: \"owner\"\n"
		+ "servers:\n"
		+ "- server: \"on-ebx\"\n"
		+ "  type: \"custom\"\n"
		+ "  description: \"Read in place in ON EBX (the golden records), through its UI, REST\\\n"
		+ "    \\ or MCP.\"\n"
		+ "schema:\n"
		+ "- name: \"Customer\"\n"
		+ "  physicalType: \"table\"\n"
		+ "  properties:\n"
		+ "  - name: \"email\"\n"
		+ "    logicalType: \"string\"\n"
		+ "    required: true\n"
		+ "    primaryKey: false\n"
		+ "    classification: \"restricted\"\n"
		+ "    tags:\n"
		+ "    - \"EMAIL\"\n"
		+ "  - name: \"balance\"\n"
		+ "    logicalType: \"number\"\n"
		+ "    precision: 12\n"
		+ "    description: null\n"
		+ "customProperties:\n"
		+ "- property: \"freshnessHours\"\n"
		+ "  value: 24.0\n"
		+ "- property: \"regions\"\n"
		+ "  value:\n"
		+ "  - \"EU\"\n"
		+ "  - \"US\"\n"
		+ "slaProperties: {}\n"
		+ "support: []\n";

	public static void main(final String[] pArgs) throws Exception
	{
		final ObjectMapper mapper = new ObjectMapper();
		final ObjectNode c = mapper.createObjectNode();
		c.put("apiVersion", "v3.0.2");
		c.put("kind", "DataContract");
		c.put("id", "customer-360");
		c.put("name", "Customer 360: golden records");
		c.put("version", "1");
		c.put("status", "proposed");
		c.put("domain", "Sales & Marketing");
		c.put("dataProduct", "CUSTOMER_360");
		final ObjectNode d = c.putObject("description");
		d.put("purpose", "Everything we know about a customer: it's \"golden\", 100% merged.");
		d.put("usage", "Questions this product answers:\n- Who is the customer?\n- Where do they live?");
		d.put("limitations", "");
		final ArrayNode t = c.putArray("tags");
		t.add("pii");
		t.add("true");
		t.add("123");
		t.add("été");
		final ObjectNode member = c.putArray("team").addObject();
		member.put("username", "Ada Lovelace");
		member.put("role", "owner");
		final ObjectNode server = c.putArray("servers").addObject();
		server.put("server", "on-ebx");
		server.put("type", "custom");
		server.put("description", "Read in place in ON EBX (the golden records), through its UI, REST or MCP.");
		final ObjectNode table = c.putArray("schema").addObject();
		table.put("name", "Customer");
		table.put("physicalType", "table");
		final ArrayNode props = table.putArray("properties");
		final ObjectNode email = props.addObject();
		email.put("name", "email");
		email.put("logicalType", "string");
		email.put("required", true);
		email.put("primaryKey", false);
		email.put("classification", "restricted");
		email.putArray("tags").add("EMAIL");
		final ObjectNode balance = props.addObject();
		balance.put("name", "balance");
		balance.put("logicalType", "number");
		balance.put("precision", 12);
		balance.putNull("description");
		final ArrayNode custom = c.putArray("customProperties");
		final ObjectNode fresh = custom.addObject();
		fresh.put("property", "freshnessHours");
		fresh.put("value", 24.0);
		final ObjectNode regions = custom.addObject();
		regions.put("property", "regions");
		regions.putArray("value").add("EU").add("US");
		c.putObject("slaProperties");
		c.putArray("support");

		final String yaml = CatalogResource.yaml(c);
		check(yaml.startsWith("---\napiVersion: \"v3.0.2\"\nkind: \"DataContract\"\nid: \"customer-360\"\n"), "the text starts as 1.4.0's did: --- / apiVersion / kind / id");
		check(EXPECTED.equals(yaml), "the YAML is byte for byte the 1.4.0 text. Got:\n" + yaml);
		// and it reads back (by SnakeYAML 2.x) to the same document, so the quoting is the YAML a consumer of the contract understands
		final JsonNode back = new com.fasterxml.jackson.dataformat.yaml.YAMLMapper().readTree(yaml);
		check(back.equals(c), "the YAML reads back to the same document");
		System.out.println("PASS: the YAML data contract is unchanged by Jackson 2.18.12 / SnakeYAML 2.3 (byte for byte the 1.4.0 text)");
	}

	static void check(final boolean pOk, final String pMessage)
	{
		if (!pOk) throw new AssertionError(pMessage);
	}
}
