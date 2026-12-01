import unittest
from prepare_key_migration import remap
from audit_migration_inventory import values


class KeyMigrationTest(unittest.TestCase):
    def test_rest_list_envelopes(self):
        self.assertEqual(values({"content": {"assets": {"content": [{"content": "5", "label": "x"}]}}}),
                         {"assets": ["5"]})

    def test_scalar(self):
        self.assertEqual(remap(4, {"4": "source:table"}), "source:table")

    def test_list_preserves_order(self):
        self.assertEqual(remap([2, 1], {"1": "a", "2": "b"}), ["b", "a"])

    def test_null(self):
        self.assertIsNone(remap(None, {}))

    def test_missing_reference_stops(self):
        with self.assertRaises(ValueError):
            remap(100, {"1": "a"})

    def test_mixed_list_cannot_silently_drop(self):
        with self.assertRaises(ValueError):
            remap([1, 100], {"1": "a"})


if __name__ == "__main__":
    unittest.main()
