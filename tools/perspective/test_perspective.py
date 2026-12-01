"""Offline definition/resource checks. Never connects to an EBX instance."""
import contextlib
import copy
import io
import json
import pathlib
import unittest
import xml.etree.ElementTree as ET
import perspective

ROOT = pathlib.Path(__file__).resolve().parents[2]
DEFINITION = json.loads((ROOT / "tools/perspective/DataMarketplace.json").read_text())
IMAGES = ROOT / "ebx-data-catalog/src/main/webapp"


class PerspectiveDefinitionTest(unittest.TestCase):
    def test_home_and_preserved_groups(self):
        # 2026-12-01: Home and My favorites are the first entries of Marketplace. At the root, next to the sections, a 6.3.0 perspective
        # does not draw an action (seen on two instances): both entries existed and nobody could click them.
        groups = DEFINITION["items"]
        self.assertTrue(all(g["type"] == "section" for g in groups))
        home, favorites = groups[1]["children"][:2]
        self.assertEqual(favorites["labelEn"], "My favorites")
        self.assertTrue(favorites["serviceKey"].endswith("@MyFavorites"))
        self.assertEqual(home["labelEn"], "Home")
        self.assertTrue(home["serviceKey"].endswith("@CatalogHome"))
        self.assertEqual(dict((p["name"], p["value"]) for p in home["parameters"]),
                         dict(service="CatalogHome", branch="DataCatalog", instance="DataCatalog", xpath="/root/Asset"))
        self.assertEqual([g["labelEn"] for g in groups], ["Workflow", "Marketplace", "Catalog", "Quality and observability", "Data quality", "Governance", "Pipelines", "Settings"])
        self.assertEqual([len(g["children"]) for g in groups], [4, 8, 8, 3, 12, 5, 5, 6])
        self.assertEqual([n["labelEn"] for n in groups[1]["children"][2:5]], ["Data marketplace", "Search", "My dashboard"])
        self.assertTrue(groups[1]["children"][3]["serviceKey"].endswith("@CatalogSearch") and groups[1]["children"][4]["serviceKey"].endswith("@CatalogDashboard"))
        definitions = [n for n in groups[7]["children"] if n.get("xpath") == "/root/CustomAttributeDefinition"]
        self.assertEqual(len(definitions), 1)
        self.assertEqual(definitions[0]["labelEn"], "Custom attribute definitions")
        trust_settings = [n for n in groups[7]["children"] if n.get("xpath") == "/root/TrustSettings"]
        self.assertEqual(len(trust_settings), 1)
        self.assertEqual(trust_settings[0]["labelEn"], "Trust and data quality settings")
        policies = [n for n in groups[5]["children"] if n.get("xpath") == "/root/Policy"]
        self.assertEqual(len(policies), 1)
        self.assertEqual(policies[0]["labelEn"], "Policies (catalog only)")
        workflow = groups[0]["children"]
        self.assertEqual({dict((p["name"], p["value"]) for p in n["parameters"])["workflowView"] for n in workflow},
                         {"inbox", "launcher", "monitoringWorkItems", "completedWorkflows"})

    def test_resource_contracts_and_colors(self):
        colors = {"Home": "#475569", "Marketplace": "#0E7490", "Catalog": "#7E22CE",
                  "Governance": "#B45309", "Pipelines": "#4338CA"}
        signatures = set()
        for group in DEFINITION["items"]:
            for item in group.get("children", [group]):
                signature = perspective.signature(item)
                self.assertNotIn(signature, signatures)
                signatures.add(signature)
                if "iconCss" in item:
                    continue
                url = item["iconUrl"]
                self.assertTrue(url.startswith("/ebx-data-catalog/www/common/images/catalog/"))
                svg = ET.parse(IMAGES / url.removeprefix("/ebx-data-catalog/")).getroot()
                if "/navigation/" in url:
                    self.assertEqual(svg.attrib["viewBox"], "0 0 24 24")
                    self.assertIn(svg.attrib["stroke"], colors.values())
                    self.assertEqual(svg.attrib["stroke-width"], "1.8")
                    self.assertEqual((svg.attrib["width"],svg.attrib["height"]),("16","16"))
                self.assertFalse(any(e.tag.endswith(("script", "image", "foreignObject")) for e in svg.iter()))
                params = dict((p["name"], p["value"]) for p in item.get("parameters", []))
                if "workflowView" not in params:
                    self.assertIn(params.get("branch", item.get("dataspace")), ("DataCatalog","Connectors"))
                    self.assertIn(params.get("instance", item.get("dataset")), ("DataCatalog","Connectors"))

    def test_existing_icons_reported_without_mutation(self):
        wanted = DEFINITION["items"][1]["children"][0]
        live = dict(id=10, type="action", parent=None, order=0, labelEn="Home",
                    serviceKey=wanted["serviceKey"], params=[(p["name"], p["value"]) for p in wanted["parameters"]],
                    iconType="url", icon="/old.svg")
        rows = [live]
        original = copy.deepcopy(rows)
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            self.assertEqual(perspective.complete("fixture", [wanted], rows, None, True), 0)
        self.assertIn("explicit administration update required", output.getvalue())
        self.assertEqual(rows, original)


if __name__ == "__main__":
    unittest.main()
