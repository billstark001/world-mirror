# World Mirror logo

The full mark shows one source world and thirteen reflections. The larger lower-right reflection is connected to the source by three light pixels. Both large worlds share the same grass, soil and stone geometry; their palettes distinguish the source and its reflection. The star diagram is a visual reference, not a limit on the number of mirror saves.

[`scripts/render-logo.mjs`](../scripts/render-logo.mjs) is the drawing source. It uses a 128 × 128 integer pixel grid, a fixed palette and deterministic cube textures. Node's standard library writes the PNG files directly; there is no external renderer or image generation service in the asset pipeline.

The full mark uses larger small reflections and a solid four-grid-pixel circular orbit. The orbit is rasterized from its radius rather than joining node centres with straight segments. Twelve small reflections are equally spaced over the remaining arc, leaving a 40° gap on either side of the larger reflection's angular slot. The larger reflection is offset outward to keep it separate from its neighbours.

The title button displays its 32 × 32 sprite at 16 × 16 logical pixels. This optical size omits the orbit and small reflections and enlarges the grass source and blue reflection, with stronger outlines and face boundaries. It is area-sampled directly from the drawing grid to 32 × 32, averaging premultiplied RGBA in linear light. This keeps partial edge coverage without blending transparent black into the visible colours. Sampling directly to the resource resolution preserves detail at higher GUI scales instead of enlarging a prefiltered 16 × 16 image.

Regenerate the checked-in resources with Node.js 22.17 or newer:

```sh
npm run logo
```

The command writes `icon.png` (768 × 768), `icon_small.png` (384 × 384), `icon.svg` and the existing `textures/gui/sprites/world_mirror.png` (32 × 32) under `src/main/resources/assets/worldmirror`. The PNG dimensions and resource paths retain their existing meanings, including the title-screen button sprite. Full-size PNGs use nearest-neighbor scaling; all PNGs have a transparent background. The SVG encodes the full mark's pixel grid, grouped into paths by color.

To render a review copy without replacing the game resources:

```sh
node scripts/render-logo.mjs build/branding
```

Edit the drawing source and regenerate all outputs together. Gradle consumes the committed resources and does not require Node.js for normal builds.
