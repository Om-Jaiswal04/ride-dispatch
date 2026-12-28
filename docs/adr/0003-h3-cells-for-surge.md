# ADR-0003: H3 hexagons (resolution 8) for surge and demand aggregation

- **Status:** Accepted
- **Date:** 2026-12-28
- **Phase:** 5

## Context
Surge compares demand with supply per area, so the city needs a grid. Cell shape matters: neighbour logic (spreading
surge so a short walk does not dodge it) and distance-from-centre should behave the same in every direction, and the
grid must be computable from a coordinate without a lookup service.

## Decision
- Uber's **H3** (`com.uber:h3` 4.6.0, the C library bundled through JNI), **resolution 8** (average hexagon about
  0.74 km², edge about 460 m): big enough to hold a few drivers, small enough to separate a stadium from the street
  next to it.
- pricing-service computes the pickup cell when quoting. The cell travels in the signed quote, is stored on the trip
  (`trips.pickup_h3`) and is published in `TripRequested.pickupCell`, so every consumer agrees on it without
  recomputing.
- Neighbours are `gridDisk(cell, 1)`: the cell plus its six adjacent hexagons, all equidistant.
- The live driver index stays on Redis GEO (ADR-0002). H3 is used for aggregation, not for nearest-driver search.

## Alternatives considered
| Option | Why not |
|---|---|
| Geohash | Rectangular cells with a fixed aspect ratio that changes with latitude. Neighbours differ in distance (edge vs corner) and prefix boundaries split nearby points |
| S2 | Excellent for coverings, but its quadrilateral cells have 8 neighbours at two distances, which makes spreading anisotropic |
| Admin areas / hand-drawn zones | Uneven sizes, need a geometry service, and drift from reality |

## Consequences
- **Positive:** uniform neighbour distance, a cheap pure function from coordinate to cell, and an industry-standard,
  explainable choice.
- **Negative:** a native library dependency (bundled for linux/macOS/windows on x64 and arm64). Hexagons do not nest
  exactly across resolutions, which is irrelevant at a single resolution.
