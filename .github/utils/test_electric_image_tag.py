import unittest

from electric_image_tag import next_version, release_name


class ImageTagTest(unittest.TestCase):
    def test_release_uses_only_the_branch_name(self):
        self.assertEqual("new-func", release_name("release/new-func"))
        self.assertEqual("ors-10.2.0-electric-otel", release_name("release/ors-10.2.0-electric-otel"))
        self.assertEqual("Feature_2", release_name("release/Feature_2"))

    def test_releases_cannot_overwrite_versions_or_alias_invalid_names(self):
        for name in ("v10.2.3", "latest", "-invalid", "a/b", "x" * 129, ""):
            with self.subTest(name=name), self.assertRaises(ValueError):
                release_name("release/" + name)

    def test_first_patch_starts_from_the_engine_version(self):
        self.assertEqual("v10.2.1", next_version("10.2.0", ["10.2.0-electric.8", "v9.9.9"]))

    def test_patch_increases_numerically_and_ignores_other_tags(self):
        tags = ["v10.2.9", "v10.2.10", "v11.0.0-rc", "feature", "v10", "v9.99.99"]
        self.assertEqual("v10.2.11", next_version("10.2.0", tags))
