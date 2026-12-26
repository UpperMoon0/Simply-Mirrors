# Mirror settings

Create `config/simplymirrors.properties` in your Minecraft instance. Save it while playing. The client checks for changes about once a second when mirrors are nearby. Use one setting per line and save as plain text. You only need to include the settings you want to change. Deleting the file restores all defaults.

Use `true` or `false` for switches. A bad switch value, an invalid tile coordinate or an out-of-range number leaves the previous settings active. Look for a warning about `simplymirrors.properties` in `logs/latest.log`, correct the value and save the file again.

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

The two limits work together. With `depth=2`, a mirror can show another mirror and one more reflection inside it. With `extraPasses=4`, all visible mirrors share four additional views. A mirror can reach this shared limit before reaching its depth setting.

For a hallway of facing mirrors, try `depth=3` and `extraPasses=3`. For a slower computer, try `planes=3` and `depth=1`. Very small nested reflections, distant views and views that exceed the memory limit stop at the block texture. A wide wall of adjacent mirrors usually costs less than many separately angled mirrors.

## Tile finishes

```properties
finish=plain
tile.12.64.-5=arch 0.08 c09753
tile.13.64.-5=oval 0.05 77bbcc
tile.14.64.-5=off
```

The three numbers after `tile` are block X, Y and Z. Use whole numbers without leading zeros. For example, `tile.12.64.-5` targets the block at X 12, Y 64, Z âˆ’5. A tile setting replaces the entire default finish for that block. Use `plain`, `oval`, `arch`, `diamond`, `octagon` or `off`. The optional rim width is a fraction of the tile width from 0 to 0.45. The last value is a six-digit RGB color without a leading hash. Specify a nonzero rim width before the color to make it visible. The default rim color is `c0a472`. Use `off` to show the block texture without a reflection.

On Sable structures, use the block coordinates in the structure’s plot. Moving or rotating the structure keeps those coordinates fixed. A setting for the block’s original world position may stop applying when you assemble the structure.

A finish applies to all six faces of one block. Uncovered corners show the mirror block underneath. These are local visual choices. Other players keep their own settings, and block collision and drops stay the same. Coordinate overrides currently apply at those coordinates in every world and dimension in this instance.

## Optional rendering settings

The defaults below keep full resolution and reuse eligible reflections while the camera is still. Removing a setting restores its default. To redraw every frame, set all four switches to false.

```properties
cache=true
reproject=false
lod=true
hybrid=false
```

| Switch | When enabled |
| --- | --- |
| `cache` | A stationary camera can use the last GPU image for one more frame within the same game tick. Moving actors and lighting may appear less smooth. |
| `reproject` | Turning in place can reuse the previous image. Walking, view bobbing and changing your field of view can force a fresh draw. |
| `lod` | A mirror covering less than 10% of the screen can update every third frame, or every fourth below 2.5%, within the same tick. Resolution stays native. Fast motion may look less smooth. |
| `hybrid` | Try screen-space reflections with a fallback to the mirror view. This can increase memory use and cause artifacts near edges. |

These options apply to plain glass on a single visible plane without nested reflections. Adjacent tiles on the same plane can share a view. A shaped or framed tile on the visible plane prevents reuse. Overrides elsewhere are fine. Set both `cache=false` and `lod=false` if you notice uneven motion with the default settings. Either option can reuse an image independently.
