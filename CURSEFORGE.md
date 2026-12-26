# Simply Mirrors

Build a full-length mirror, a mirrored hallway or a ceiling that reflects the room below. Simply Mirrors adds a frameless block with live reflections on **all six sides**, including the top and bottom. You can see your character, other players, mobs and the surrounding world.

![A wall mirror reflects a player holding a sunflower, hanging lanterns and cherry trees](https://raw.githubusercontent.com/UpperMoon0/Simply-Mirrors/main/docs/images/garden-mirror.jpg)

*Captured with Complementary Reimagined. Shaders are optional.*

## Crafting and building

Surround **one iron ingot with eight glass blocks** in a crafting table to make one mirror. In Creative, find it in the **Simply Mirrors** tab.

Place the block in any direction. Adjacent mirrors join into a continuous surface. Leave the edges bare or build a frame from your favorite blocks.

## Installation

Choose the file that matches your Minecraft version and mod loader. For multiplayer, install Simply Mirrors on the server and on each player's client.

- **Fabric** also requires [Fabric API](https://www.curseforge.com/minecraft/mc-mods/fabric-api).
- **Forge and NeoForge** need only their matching loader.
- **Shaders are optional.** Install a compatible Iris or Oculus setup and a shader pack on your client. See the [compatibility table](https://github.com/UpperMoon0/Simply-Mirrors/blob/main/docs/development.md#development-client) for combinations with Complementary Reimagined.

## Performance tips

Mirrors render within 32 blocks and show loaded terrain and entities. By default, up to six visible mirror planes can render at once. A large, flat mirror shares one view across its blocks. If your frame rate drops, try reducing the number of separate mirror planes visible at once. Facing mirrors reflect each other. By default, a reflection can contain two more reflections. Each extra view costs rendering time.

## Moving mirrors

On Minecraft 1.21.1, mirrors placed on a Sable structure follow it as it moves and rotates. Sable is optional. If you use shaders, choose Sodium and Iris builds compatible with your Sable version. See the [shader guide](https://github.com/UpperMoon0/Simply-Mirrors/blob/main/docs/shader-validation.md) for details.

## Customizing mirrors

Use the [client settings](https://github.com/UpperMoon0/Simply-Mirrors/blob/main/docs/mirror-settings.md) to adjust reflection depth, limit how many views render each frame, or give individual tiles a colored rim and an oval, arched, diamond or octagonal outline. The block keeps its full shape for placement and collision. These settings affect only your client.

When the camera is still, a single plain mirror wall can reuse its reflection within the same game tick. Small mirrors can reuse it for longer. To refresh every frame with the default setup, set `cache=false` and `lod=false` on separate lines in `config/simplymirrors.properties`.

If facing mirrors slow down the game, set `depth=0` in `config/simplymirrors.properties` to keep the first reflection only. Delete the file to restore all defaults.

## Feedback and credits

When [reporting a problem](https://github.com/UpperMoon0/Simply-Mirrors/issues), include your Minecraft version, loader, shader setup and latest log.

Inspired by the mirrors in **Immersive Portals CE**. Simply Mirrors runs independently of Immersive Portals and Architectury API.

[Source code](https://github.com/UpperMoon0/Simply-Mirrors) · [MIT license](https://github.com/UpperMoon0/Simply-Mirrors/blob/main/LICENSE)
