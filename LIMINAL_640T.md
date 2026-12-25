# Liminal 640T: FilmForge reference sheet (unofficial)

Liminal 640T is AaronFilm's virtual stock. No manufacturer datasheet exists. These are FilmForge's own values, fitted to two AaronFilm renders (night and direct sun). They are not AaronFilm's figures.

- Type: tungsten-balanced colour negative, no remjet (strong halation)
- Nominal speed: 640
- Night: Auto EV. Sun in frame: EV compensation -2.1

## Parameters

```ts
  { id: "liminal", name: "Liminal 640T", descriptor: "Tungsten negative, no remjet", process: "negative", speed: 640,
    balance: [0.71, 1.74, 3.85], sensitivity: [[0.99, 0, 0.01], [0.05, 0.95, 0], [0.01, 0.272, 0.718]],
    headroom: 6.0, vignette: LENS,
    halation: 0.4, halationRoute: [1, 0.3, 0.12], rms: [20, 19, 26], cloud: 9, scatter: [11, 8, 6],
    curve: { ...NEG }, couplers: 0.38, adjacency: 0.12, print: { contrast: 1.03, knee: 0.3, black: 0.995 },
    saturation: 1.17, shadowTint: [0, -0.0004, 0.001], midTint: [-0.005, 0.084, -0.1],
    highlightTint: [-0.048, -0.233, -0.288], reciprocity: 0.9 },
// LENS = 1.47
```
