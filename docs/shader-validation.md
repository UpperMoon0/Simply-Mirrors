# Shader troubleshooting

Simply Mirrors supports optional Iris/Oculus shaders while preserving the reflected world's geometry, entities, camera state, and clipping. Shader loaders, terrain renderers, and shader packs are client-side options; they are not bundled with the production mod.

## Checking a rendering issue

Reproduce the problem with the [default client settings](mirror-settings.md) and then with the shader pack turned off. If the issue only appears between facing mirrors, compare the same scene with `depth=0`. Include your Minecraft version, loader, shader loader and pack, camera position, and whether the problem occurs while moving. Remove personal details from logs before sharing them.

## Sable on Minecraft 1.21.1

Sable 2.0.7 and its bundled Veil library reject the older Sodium 0.6.13 in the standard development setup. For a separate Sable profile, use Sodium 0.8.14 with Iris 1.8.14 beta 1 for the same loader. Use Fabric Loader 0.18.4 or newer on Fabric, or NeoForge 21.1.262 or newer on NeoForge. Keep only one version of each mod in the profile.

To isolate a visual problem, try a stationary mirror first, then assemble it into a structure. Check the same view as the structure turns. If only the assembled mirror fails, include the Sable version and whether the problem also occurs with shaders off.
