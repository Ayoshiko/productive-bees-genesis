"""Make missing CI inputs fail before ForgeGradle deobfuscates the dependency graph."""
import json
import unittest

if __package__:
    from .prepare_optional_compile_inputs import ROOT, check_compile_inputs
else:
    from prepare_optional_compile_inputs import ROOT, check_compile_inputs


class ForgeInputsTest(unittest.TestCase):
    def setUp(self):
        self.build = (ROOT / 'build.gradle').read_text('utf-8')
        self.inputs = json.loads((ROOT / 'tools/forge_optional_compile_inputs.json').read_text('utf-8'))

    def test_compile_only_inputs_are_pinned(self):
        check_compile_inputs(self.build, self.inputs)
        for entry in self.inputs:
            self.assertRegex(entry['sha256'], r'^[0-9a-f]{64}$')
            self.assertTrue(entry['url'].startswith('https://'))

    def test_missing_or_stale_pin_fails_even_if_local_libs_exist(self):
        for entry in self.inputs:
            with self.subTest(artifact=entry['artifact']):
                changed = [dict(item, version='wrong') if item is entry else item for item in self.inputs]
                with self.assertRaisesRegex(ValueError, 'Missing pinned compile coordinates'):
                    check_compile_inputs(self.build, changed)

    def test_duplicate_cannot_shadow_a_different_artifact(self):
        duplicate = dict(self.inputs[0], artifact='other')
        with self.assertRaisesRegex(ValueError, 'Duplicate'):
            check_compile_inputs(self.build, [*self.inputs, duplicate])

    def test_runtime_fixture_is_opt_in(self):
        check_compile_inputs("runtimeOnly fg.deobf('local:fixture:1')", [])
