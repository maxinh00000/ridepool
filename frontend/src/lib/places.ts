// Common pickup and drop points around the pilot campus (IIIT Bangalore, Electronic City).
// Per-tenant places will come from the backend later; for now a curated list keeps posting a
// trip to two taps, and "Use my location" covers everything else.

export type Place = { id: string; label: string; lat: number; lng: number };

export const PLACES: Place[] = [
  { id: "campus", label: "IIIT-B main gate", lat: 12.8448, lng: 77.663 },
  { id: "ecity-ph1", label: "Electronic City Phase 1", lat: 12.8452, lng: 77.6602 },
  { id: "airport", label: "Kempegowda Airport (T1)", lat: 13.1989, lng: 77.7068 },
  { id: "airport-t2", label: "Kempegowda Airport (T2)", lat: 13.2, lng: 77.71 },
  { id: "majestic", label: "Majestic / KSR Railway Station", lat: 12.9767, lng: 77.5713 },
  { id: "yesvantpur", label: "Yesvantpur Junction", lat: 13.0237, lng: 77.5503 },
  { id: "smvt", label: "SMVT Baiyappanahalli", lat: 12.9907, lng: 77.6525 },
  { id: "silk-board", label: "Silk Board", lat: 12.9177, lng: 77.6238 },
  { id: "koramangala", label: "Koramangala (Forum)", lat: 12.9346, lng: 77.6113 },
  { id: "mg-road", label: "MG Road", lat: 12.9756, lng: 77.6066 },
];

export function placeById(id: string): Place | undefined {
  return PLACES.find((p) => p.id === id);
}
