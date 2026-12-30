#!/usr/bin/env python3
"""Cities are configured in several services (each owns what it needs: service areas, currency, fees, fare cards,
dispatch loops). They must agree, or a ride could be quoted in one city and rejected or never dispatched in another.

Checks: the same city ids everywhere; identical bounding boxes (location, trip, pricing); the same currency (trip,
pricing); no overlapping service areas; ids that are valid Redis hash tags ([a-z]+, see DriverKeys / CityArea).
Exit code 0 = consistent. Needs PyYAML.
"""
import os, re, sys

import yaml

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def rd(service):
    with open(os.path.join(ROOT, "services", service, "src/main/resources/application.yml")) as f:
        return yaml.safe_load(f)["rd"]


def box(spec):
    return tuple(round(float(spec[k]), 6) for k in ("min-lat", "min-lng", "max-lat", "max-lng"))


location = {c["id"]: box(c) for c in rd("location-service")["location"]["cities"]}
trip = {c["id"]: c for c in rd("trip-service")["trips"]["cities"]}
pricing = {c["id"]: c for c in rd("pricing-service")["pricing"]["cities"]}
dispatch = set(rd("dispatch-service")["dispatch"]["cities"])

errors = []
ids = {"location-service": set(location), "trip-service": set(trip), "pricing-service": set(pricing),
       "dispatch-service": dispatch}
if len({frozenset(v) for v in ids.values()}) != 1:
    errors.append("city ids differ: " + ", ".join(f"{k}={sorted(v)}" for k, v in ids.items()))

for city in set(location) & set(trip) & set(pricing):
    boxes = {"location-service": location[city], "trip-service": box(trip[city]["bounds"]),
             "pricing-service": box(pricing[city]["bounds"])}
    if len(set(boxes.values())) != 1:
        errors.append(f"{city}: bounds differ: {boxes}")
    if trip[city]["currency"] != pricing[city]["currency"]:
        errors.append(f"{city}: currency differs: trip {trip[city]['currency']}, pricing {pricing[city]['currency']}")

for city in set().union(*ids.values()):
    if not re.fullmatch(r"[a-z]+", city):
        errors.append(f"{city}: ids must be [a-z]+ (they are Redis Cluster hash tags)")

areas = sorted(location.items())
for i, (a, (alat0, alng0, alat1, alng1)) in enumerate(areas):
    if not (alat0 < alat1 and alng0 < alng1):
        errors.append(f"{a}: empty bounding box")
    for b, (blat0, blng0, blat1, blng1) in areas[i + 1:]:
        if alat0 < blat1 and blat0 < alat1 and alng0 < blng1 and blng0 < alng1:
            errors.append(f"{a} and {b}: service areas overlap")

if errors:
    print("City configuration is inconsistent:")
    for e in errors:
        print("  -", e)
    sys.exit(1)
print(f"OK: {len(location)} cities ({', '.join(sorted(location))}) configured consistently in 4 services")
