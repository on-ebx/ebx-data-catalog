"""Offline schema regression gate; does not start EBX or modify the schema."""
import pathlib
import unittest
import xml.etree.ElementTree as ET

import build_xsd

ROOT = pathlib.Path(__file__).resolve().parents[1]
SCHEMA = ROOT / 'ebx-data-catalog/src/main/webapp/WEB-INF/ebx/schemas/DataCatalog.xsd'
NS = {'x': 'http://www.w3.org/2001/XMLSchema'}


class SchemaGenerationTest(unittest.TestCase):
    def test_integrated_feature_families_coexist(self):
        tables = {table.name: {field.name for field in table.fields} for table in build_xsd.TABLES}
        for name in ['DQRuleRun', 'TrustSettings', 'OutputPort', 'ProductField']:
            self.assertIn(name, tables)
        # 2026-12-01: tables no screen or engine used were taken out before any release carried them
        for name in ['AIModel', 'AIModelVersion', 'BusinessProcess', 'ReverseTagSyncAudit', 'TrustScore', 'AssetQuestion', 'AssetComment',
                     'AssetRating', 'DQRuleSuggestion']:
            self.assertNotIn(name, tables)
        self.assertIn('outputPort', tables['AccessRequest'])
        self.assertTrue({'autoPublish', 'slaLaunchedAt', 'freshness', 'fields'} <= tables['OutputPort'])

    def test_checked_in_schema_matches_generator(self):
        self.assertEqual(SCHEMA.read_text(encoding='utf-8'), build_xsd.render())

    def test_ebx_supported_numeric_types(self):
        root = ET.fromstring(build_xsd.render())
        for node in root.iter():
            self.assertNotEqual(node.get('type'), 'xs:long')
            self.assertNotEqual(node.get('base'), 'xs:long')
        for table, field in [('Asset', 'lastLoadRowsWritten'), ('Run', 'durationMs')]:
            node = root.find("x:element/x:complexType/x:sequence/x:element[@name='%s']/x:complexType/x:sequence/x:element[@name='%s']" % (table, field), NS)
            self.assertIsNotNone(node)
            self.assertEqual(node.get('type'), 'xs:decimal')

    def test_all_draft_fields_preserved_once_in_order(self):
        expected_counts = {'Tag': 1, 'GlossaryTerm': 8, 'Asset': 32,
                           'Column': 9, 'Run': 3, 'LineageEdge': 3}
        self.assertEqual({k: len(v) for k, v in build_xsd.GOVERNANCE_FIELDS.items()}, expected_counts)
        for table in build_xsd.TABLES:
            names = [field.name for field in table.fields]
            self.assertEqual(len(names), len(set(names)), table.name)
            additions = [field.name for field in build_xsd.GOVERNANCE_FIELDS.get(table.name, [])]
            self.assertEqual(names[:len(additions)], additions)

    def test_natural_primary_keys(self):
        """Audit D-07: the six tables scans and lineage write are keyed by what identifies their rows, never by an id."""
        expected = {'Asset': ['assetKey'], 'Column': ['columnKey'], 'LineageEdge': ['edgeKey'], 'ProfileSnapshot': ['column', 'profileDate'],
                    'TagSuggestion': ['column', 'tag'], 'Alert': ['alertKey']}
        tables = {t.name: t for t in build_xsd.TABLES}
        for name, pk in expected.items():
            table = tables[name]
            self.assertEqual(table.pk, pk, name)
            fields = {f.name: f for f in table.fields}
            self.assertNotIn('id', fields, name + ' keeps no integer id')
            for key in pk:
                self.assertEqual(fields[key].min, 1, name + '/' + key + ' is mandatory')
                self.assertNotEqual(fields[key].type, 'text', name + '/' + key + ' is an xs:string (the Connectors primary-key fast path)')
        root = ET.fromstring(build_xsd.render())
        for name, pk in expected.items():
            keys = root.find("x:element/x:complexType/x:sequence/x:element[@name='%s']/x:annotation/x:appinfo" % name, NS)
            self.assertIsNotNone(keys, name)
            text = ET.tostring(keys, encoding='unicode')
            self.assertIn('<primaryKeys>%s </primaryKeys>' % ' '.join('/' + k for k in pk), text)


if __name__ == '__main__':
    unittest.main()
