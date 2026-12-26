"""The CPU experiment is an oracle for visibility errors, never an FPS gate."""
import unittest
from reflection_lab import Hit, compare, experiment, project, scene, trace, hierarchy


class ReflectionResearchTests(unittest.TestCase):
    def test_macrocell_corner_tie_matches_unit_grid(self):
        grid=scene(1)
        origin=(.75,0.,0.)
        a,_=trace(origin,8,10,grid)
        b,_=trace(origin,8,10,grid,hierarchy(grid))
        self.assertEqual(a,b)
        self.assertEqual(a.axis,1)

    def test_reject_stale_changed_and_dynamic_content(self):
        stone=Hit((0.,0.,4.),(0,0,4),2,"stone")
        new=Hit(stone.point,stone.cell,stone.axis,"new")
        stale={(40,24):stone}
        self.assertEqual(compare({(40,24):new},[("old",stale)]),{"rejected":1,"repair":1})
        for material in ("actor","glass"):
            self.assertFalse(project({0:Hit(stone.point,stone.cell,stone.axis,material)},(0.,0.,0.)))

    def test_nearest_depth_wins_and_behind_eye_is_invalid(self):
        def sample(z):
            return Hit((0.,0.,z),(0,0,z),2,"wall")
        for depths in ((2,5,-1),(-1,5,2)):
            self.assertEqual(project({z:sample(z) for z in depths},(0.,0.,0.)),{(40,24):sample(2)})

    def test_combination_preserves_exact_repair_and_reduces_misses(self):
        for case in experiment().values():
            self.assertLess(case["hierarchyVisits"],case["denseVisits"])
            modes=case["modes"]
            self.assertEqual(len(modes),7)
            costs=case["freshSamples"]
            self.assertEqual(costs["half+history+screen"],
                             case["pixels"]//4 + modes["half+history+screen"]["repair"])
            self.assertGreater(costs["half+history+screen"],costs["history+screen"])
            combo=modes["half+history+screen"]
            self.assertGreater(combo["repair"],0)
            self.assertLess(combo["repair"],modes["history"]["repair"])
            for result in modes.values():
                self.assertEqual(case["pixels"],sum(n for k,n in result.items() if k!="rejected"))
