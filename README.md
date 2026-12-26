# Simply Mirrors

<img src="common-assets/src/main/resources/assets/simply_mirrors/icon.png" width="128" alt="Simply Mirrors icon">

Simply Mirrors adds a frameless mirror block to Minecraft. All six faces reflect the world around them, including players, mobs and nearby buildings. Place blocks side by side for a wall mirror, tile a floor or hang a reflective ceiling. You can build a frame from any blocks you like.

![A wall mirror reflects a player holding a sunflower, hanging lanterns and cherry trees](docs/images/garden-mirror.jpg)

*Captured with Complementary Reimagined. Shaders are optional.*

## Getting started

1. Download the [file matching your Minecraft version and loader](https://github.com/UpperMoon0/Simply-Mirrors/releases). Install it in the `mods` folder on the client and, for multiplayer, on the server. Fabric also requires [Fabric API](https://www.curseforge.com/minecraft/mc-mods/fabric-api). Forge and NeoForge need only the matching loader.
2. Surround one iron ingot with eight glass blocks in a crafting table, or take a mirror from the **Simply Mirrors** creative tab.
3. Place the block in any direction. Adjacent mirrors form a continuous surface.

## Reflections and performance

Mirrors show loaded terrain and entities within view. By default, the renderer draws up to six visible mirror planes within 32 blocks of the camera. A flat wall of mirrors shares one reflection. If performance drops, try keeping fewer differently angled or offset mirrors in view. Facing mirrors reflect each other. By default, a reflection can contain two more reflections. Each extra view costs rendering time.

Shader packs are optional. For shader reflections, install a compatible Iris or Oculus setup and a shader pack on the client. See the [compatibility table](docs/development.md#development-client) and [shader guide](docs/shader-validation.md) for supported combinations and limitations.

## Moving mirrors

On Minecraft 1.21.1, mirrors placed on a Sable structure follow it as it moves and rotates. Sable is optional. If you use shaders, choose Sodium and Iris builds compatible with your Sable version. See the [shader guide](docs/shader-validation.md) for details.

## Customizing mirrors

Use the [client settings](docs/mirror-settings.md) to adjust reflection depth, limit how many views render each frame, or give individual tiles a colored rim and an oval, arched, diamond or octagonal outline. The block keeps its full shape for placement and collision. These settings affect only your client.

When the camera is still, a single plain mirror wall can reuse its reflection within the same game tick. Small mirrors can reuse it for longer. To refresh every frame with the default setup, set `cache=false` and `lod=false` on separate lines in `config/simplymirrors.properties`.

If facing mirrors slow down the game, set `depth=0` in `config/simplymirrors.properties` to keep the first reflection only. Delete the file to restore all defaults.

## Project links

- [Supported builds](docs/development.md#target-matrix) · [Building locally](docs/development.md)
- [CurseForge description](CURSEFORGE.md) · [Changelog](changelog/) · [Report a problem](https://github.com/UpperMoon0/Simply-Mirrors/issues)

Inspired by the mirrors in Immersive Portals CE. Simply Mirrors runs independently of Immersive Portals and Architectury API.

## License

Simply Mirrors is licensed under [MIT](LICENSE), copyright 2026 NsTut. See [NOTICE](NOTICE). Part of the Simply series alongside [Simply Speakers](https://github.com/UpperMoon0/Simply-Speakers) and [Simply Screens](https://github.com/UpperMoon0/Simply-Screens).
