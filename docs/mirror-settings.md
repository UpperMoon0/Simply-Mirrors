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

## Optional rendering settings

The default draws the reflected world every frame at full resolution. These independent switches apply to the client. Start with one at a time. Set them to false or remove them to restore full-quality rendering.

```properties
cache=false
reproject=false
lod=false
hybrid=false
```

| Switch | When enabled |
| --- | --- |
| `cache` | A stationary camera can use the last GPU image for one more frame within the same game tick. Moving actors and lighting may appear less smooth. |
| `reproject` | A camera turn around a fixed eye can reuse the last image by mapping each ray back to the old view. Walking, changing the projection or turning into previously unseen glass forces a new draw. |
| `lod` | A mirror covering less than 10% of the screen can update every third frame, or every fourth below 2.5%, within the same tick. On Minecraft 1.16.5, 1.20.1 and 1.21.1 with shaders off, these small views also use half the width and height. Expect softer details. |
| `hybrid` | Try screen-space reflections with a fallback to the mirror view. This can increase memory use and cause artifacts near edges. |

These options apply to plain glass on a single visible plane without nested reflections. Adjacent tiles on the same plane can share a view. Keep these options off if you notice flickering or uneven motion.
