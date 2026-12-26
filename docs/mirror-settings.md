# Mirror settings

Create `config/simplymirrors.properties` in your Minecraft instance. Save it while playing. The client checks for changes about once a second when mirrors are nearby. Deleting the file restores the defaults.

```properties
planes=6
depth=2
extraPasses=4
finish=plain
occlusion=false
```

| Option | What it changes |
| --- | --- |
| `planes` | Direct views per frame, from 0 to 12. Zero turns off reflections. Tiles on the same plane share a view. |
| `depth` | Extra reflections along one path, from 0 to 4. Zero keeps only the first reflection. |
| `extraPasses` | Total extra world renders shared by all mirrors in the frame, from 0 to 12. A value of zero disables recursion. |
| `finish` | Set a tile outline and an optional rim. |
| `occlusion` | Experimental. Set to `true` to check the current view's depth before drawing a reflected world. The client draws normally if the result is late. |

For a hallway of facing mirrors, try `depth=3` and `extraPasses=3`. For a slower computer, try `planes=3` and `depth=1`. Very small nested reflections, distant views and views that exceed the memory limit stop at the block texture. A wide wall of adjacent mirrors usually costs less than many separately angled mirrors.

## Tile finishes

```properties
finish=plain
tile.12.64.-5=arch 0.08 c09753
tile.13.64.-5=oval 0.05 77bbcc
tile.14.64.-5=off
```

The three numbers after `tile` are block X, Y and Z. Use `plain`, `oval`, `arch`, `diamond`, `octagon` or `off`. The optional rim width is a fraction of the tile width from 0 to 0.45. The last value is a six-digit RGB color without a leading hash.

A finish applies to all six faces of one block. Uncovered corners show the mirror block underneath. These are local visual choices. Other players keep their own settings, and block collision and drops stay the same. Coordinate overrides currently apply at those coordinates in every world and dimension in this instance.
