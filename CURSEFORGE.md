# Simply Mirrors

Build a full-length mirror, a mirrored hallway or a ceiling that reflects the room below. Simply Mirrors adds a frameless block with live reflections on **all six sides**, including the top and bottom. You can see your character, other players, mobs and the surrounding world.

## Crafting and building

Surround **one iron ingot with eight glass blocks** in a crafting table to make one mirror. In Creative, find it in the **Simply Mirrors** tab.

Place the block in any direction. Adjacent mirrors join into a continuous surface. Leave the edges bare or build a frame from your favorite blocks.

## Installation

Choose the file that matches your Minecraft version and mod loader. For multiplayer, install Simply Mirrors on the server and on each player's client.

- **Fabric** also requires [Fabric API](https://www.curseforge.com/minecraft/mc-mods/fabric-api).
- **Forge and NeoForge** need only their matching loader.
- **Shaders are optional.** Install a compatible Iris or Oculus setup and a shader pack on your client. See the [compatibility table](https://github.com/UpperMoon0/Simply-Mirrors/blob/main/docs/development.md#development-client) for combinations with Complementary Reimagined.

## Performance tips

Mirrors render within 32 blocks and show loaded terrain and entities. Up to six visible mirror planes can render at once. A large, flat mirror shares one view across its blocks. If your frame rate drops, try reducing the number of separate mirror planes visible at once. Mirrors cannot reflect each other recursively.

## Feedback and credits

When [reporting a problem](https://github.com/UpperMoon0/Simply-Mirrors/issues), include your Minecraft version, loader, shader setup and latest log.

Inspired by the mirrors in **Immersive Portals CE**. Simply Mirrors runs independently of Immersive Portals and Architectury API.

[Source code](https://github.com/UpperMoon0/Simply-Mirrors) · [MIT license](https://github.com/UpperMoon0/Simply-Mirrors/blob/main/LICENSE)
