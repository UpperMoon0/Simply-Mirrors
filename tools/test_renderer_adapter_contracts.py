"""Checks per-target glue which shared Java tests alone cannot exercise."""
import re
import unittest
from pathlib import Path

ROOT=Path(__file__).resolve().parents[1]
VERSIONS=("1.16.5","1.20.1","1.21.1","26.1.2")


class RendererAdapterContractTests(unittest.TestCase):
    def test_sable_world_camera_also_applies_to_sleepers_at_fixed_mirrors(self):
        client=ROOT/"common-1.21.1/src/main/java/com/nstut/simplymirrors/client"
        camera=(client/"MirrorCamera.java").read_text()
        # Sable can supply a pose without a vehicle or a moving mirror.
        self.assertRegex(camera,r"if\(!SableMirrors.present\(\)\)\s*\{\s*setRotation\(pass.yaw,pass.pitch\);\s*return;\s*\}")
        self.assertNotIn("isPassenger()",camera)
        self.assertIn("new ReflectedBasis(pass,main.getLookVector(),main.getUpVector())",camera)

    def test_sable_water_mask_uses_reflected_camera_without_shaders(self):
        client=ROOT/"common-1.21.1/src/main/java/com/nstut/simplymirrors/client"
        source=(client/"MirrorRenderer.java").read_text()
        scope=source.split("Object previousCamera=ShaderReflection.camera;",1)[1]
        body,cleanup=scope.split("} finally {",1)
        self.assertIn("try {",body)
        self.assertLess(body.index("if(!shaders && SableMirrors.present())ShaderReflection.camera=virtual;"),
                        body.index("renderLevel(delta,false,virtual,"))
        self.assertTrue(cleanup.strip().startswith("ShaderReflection.camera=previousCamera;"))

    def test_ysm_detection_and_camera_scope(self):
        client=ROOT/"common-1.20.1/src/main/java/com/nstut/simplymirrors/client"
        source=(client/"MirrorRenderer.java").read_text()
        # Forge loads mods as separate modules. Class.getResource searches just our own.
        self.assertIn('getClassLoader().getResource("yes_steve_model.mixins.json")',source)
        self.assertIn("modelCamera!=null && ShaderReflection.camera==modelCamera",source)
        self.assertRegex(source,r"finally\s*\{\s*modelCamera=null;\s*ShaderReflection.camera=oldCamera;")
        self.assertIn("MirrorRenderer.reflectedModelView()", (client/"mixin/YsmPerspectiveMixin.java").read_text())

    def test_all_adapters_apply_limit_after_visibility(self):
        for version in VERSIONS:
            with self.subTest(version=version):
                source=(ROOT/f"common-{version}/src/main/java/com/nstut/simplymirrors/client/MirrorRenderer.java").read_text()
                finder=source.split("private static List<MirrorSurface> find(",1)[1].split("public static void release()",1)[0]
                self.assertNotRegex(finder,r"\.subList\s*\(")
                self.assertNotRegex(finder,r"(?:out|surfaces)\.size\(\)\s*>\s*(?:1536|16384)")
                if version=="1.21.1":
                    self.assertIn("candidates=SableMirrors.collect(mc.level,eye,cached)",source)
                    self.assertIn("PLAN.build(candidates,",source)
                    self.assertIn("SableMirrors.reset()",source)
                else:
                    self.assertIn("PLAN.build(cached,",source)
                self.assertIn("PLAN.reset()",source)
                self.assertIn("pass.history(priorFrame)",source)
                self.assertIn("targets[depth-1]",source)
        plan=(ROOT/"common/src/main/java/com/nstut/simplymirrors/math/ReflectionPlan.java").read_text()
        limit=plan.index("++count>=MirrorFaceSelector.MAX_VISIBLE_FACES")
        for check in ("!s.frontFacing(", "!bounds(from,s,", "!exposed.test(s)"):
            self.assertLess(plan.index(check),limit)

    def test_all_adapters_reset_temporal_history_on_release(self):
        for version in VERSIONS:
            with self.subTest(version=version):
                source=(ROOT/f"common-{version}/src/main/java/com/nstut/simplymirrors/client/MirrorRenderer.java").read_text()
                release=source.split("public static void release()",1)[1]
                self.assertIn("TEMPORAL.reset()",release)
                self.assertIn("release();lastLevel=mc.level",source)
                self.assertIn("TEMPORAL.advance(",source)


if __name__=="__main__":
    unittest.main()
