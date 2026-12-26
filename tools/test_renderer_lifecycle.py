"""Renderer wiring contracts for the version-specific Minecraft entry points."""
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CLIENT = Path('src/main/java/com/nstut/simplymirrors/client')


def source(version, name='MirrorRenderer'):
    path = ROOT / ('common-' + version) / CLIENT / (name + '.java')
    return ''.join(path.read_text(encoding='utf8').split())


class RendererLifecycleTests(unittest.TestCase):
    def test_main_state_restoration_survives_shader_and_scissor_cleanup_errors(self):
        for version in ('1.16.5', '1.20.1', '1.21.1', '26.1.2'):
            with self.subTest(version=version):
                renderer = source(version)
                cleanup = ('try{try{if(shaders)ShaderReflection.end();}'
                           'finally{if(clipped!=null)clipped.close();}}finally{')
                self.assertIn(cleanup, renderer)
                restore = renderer.split(cleanup, 1)[1].split('}', 1)[0]
                self.assertIn('glFrontFace(oldFront);', restore)
                self.assertIn('redirect=null;', restore)
                if version == '26.1.2':
                    self.assertIn('mv.popMatrix();', restore)
                    self.assertEqual(renderer.count('ShaderReflection.end();'), 1)
                else:
                    self.assertIn('RenderSystem.depthMask(oldDepthMask);', restore)
                    self.assertIn('mc.smartCull=oldSmartCull;', restore)

    def test_only_a_profiled_frame_can_allocate_shader_quad_queries(self):
        quad = source('client', 'ShaderQuadGpuProfiler')
        self.assertLess(quad.index('!MirrorGpuProfiler.recording()'), quad.index('glGenQueries()'))
        self.assertIn('try{MirrorGpuProfiler.begin();', source('1.20.1'))

    def test_iris_sampler_cleanup_depends_on_an_active_redirect(self):
        shader = source('client', 'ShaderReflection')
        self.assertIn('booleanredirected=GlHistoryTextureRedirect.active();'
                      'try{if(renderTargets!=null)renderTargets.close();}'
                      'finally{if(redirected)clearIrisSamplers();}', shader)

    def test_main_camera_bypasses_transaction_cache_across_shader_reloads(self):
        shader = source('client', 'ShaderReflection')
        self.assertIn('if(cameraUniforms==null)returnglGetUniformLocation(program,name);'
                      'returnUNIFORM_LOCATIONS.get(program,name,LOCATION_LOOKUP);', shader)

    def test_second_coverage_calculation_is_opt_in(self):
        renderer = source('1.20.1')
        self.assertLess(renderer.index('cropAllowed?'), renderer.index('MirrorCoverage.scissor('))
