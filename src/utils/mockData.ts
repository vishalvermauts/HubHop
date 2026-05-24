// ─────────────────────────────────────────────────────────────────────────────
// Mock Data – High-Fidelity TfNSW rapidJSON Structures
// Used when TFNSW_API_KEY is absent or a placeholder.
// ─────────────────────────────────────────────────────────────────────────────

import type { StopFinderResponse, TripResponse } from "@/types/tfnsw";

// ── Current time helpers (Sydney) ─────────────────────────────────────────────

/**
 * Return an ISO 8601 string representing the current Sydney wall-clock time
 * offset by `offsetMinutes` minutes into the future.
 *
 * WHY NOT toLocaleString() + new Date()?
 * toLocaleString("en-AU") produces a locale-formatted string like
 * "24/05/2026, 8:26:16 pm" on Windows — that format is NOT a valid Date
 * constructor input and reliably returns NaN on V8/Windows environments.
 *
 * We use Intl.DateTimeFormat.formatToParts() instead, which returns a
 * structured array of named numeric parts (year, month, day, hour, minute,
 * second) that we can safely reassemble into a valid ISO string without any
 * fragile string-parsing.
 */
function futureISO(offsetMinutes: number): string {
  const future = new Date(Date.now() + offsetMinutes * 60_000);

  // Extract Sydney wall-clock components via formatToParts — always numeric,
  // always unambiguous, works identically on Windows, Linux, and macOS.
  const parts = new Intl.DateTimeFormat("en-AU", {
    timeZone: "Australia/Sydney",
    year:   "numeric",
    month:  "2-digit",
    day:    "2-digit",
    hour:   "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hour12: false,
  }).formatToParts(future);

  const get = (type: string) =>
    parts.find((p) => p.type === type)?.value ?? "00";

  // hour12:false can yield "24" for midnight on some runtimes — clamp it.
  const hh = get("hour") === "24" ? "00" : get("hour");

  // Determine Sydney UTC offset (+10:00 or +11:00 for DST) by comparing the
  // UTC epoch to a synthetic UTC representation of the Sydney wall-clock time.
  // This avoids any locale-string parsing entirely.
  const sydneyWallMs = Date.UTC(
    Number(get("year")),
    Number(get("month")) - 1,
    Number(get("day")),
    Number(hh),
    Number(get("minute")),
    Number(get("second")),
  );
  const offsetTotalMins = Math.round((sydneyWallMs - future.getTime()) / 60_000);
  const sign       = offsetTotalMins >= 0 ? "+" : "-";
  const absHours   = String(Math.floor(Math.abs(offsetTotalMins) / 60)).padStart(2, "0");
  const absMins    = String(Math.abs(offsetTotalMins) % 60).padStart(2, "0");

  return `${get("year")}-${get("month")}-${get("day")}T${hh}:${get("minute")}:${get("second")}${sign}${absHours}:${absMins}`;
}

// ── Mock Stop Finder ──────────────────────────────────────────────────────────

export const MOCK_STOPS: Record<string, StopFinderResponse> = {
  default: {
    locations: [
      {
        id: "10101100",
        name: "Central Station",
        disassembledName: "Central Station",
        type: "stop",
        productClasses: [1, 2, 4, 5],
      },
      {
        id: "10102041",
        name: "Newtown Station",
        disassembledName: "Newtown Station",
        type: "stop",
        productClasses: [1],
      },
      {
        id: "10102110",
        name: "Lidcombe Station",
        disassembledName: "Lidcombe Station",
        type: "stop",
        productClasses: [1],
      },
      {
        id: "10102118",
        name: "Sefton Station",
        disassembledName: "Sefton Station",
        type: "stop",
        productClasses: [1],
      },
      {
        id: "10101331",
        name: "Town Hall Station",
        disassembledName: "Town Hall Station",
        type: "stop",
        productClasses: [1, 2],
      },
      {
        id: "10101811",
        name: "Strathfield Station",
        disassembledName: "Strathfield Station",
        type: "stop",
        productClasses: [1],
      },
      {
        id: "10101360",
        name: "Wynyard Station",
        disassembledName: "Wynyard Station",
        type: "stop",
        productClasses: [1, 2],
      },
    ],
  },
};

/**
 * Return mock stop finder results filtered by query string.
 */
export function getMockStopFinder(query: string): StopFinderResponse {
  const q = query.toLowerCase().trim();
  const all = MOCK_STOPS.default.locations || [];
  const filtered = all.filter(
    (loc) =>
      loc.name.toLowerCase().includes(q) ||
      (loc.disassembledName || "").toLowerCase().includes(q)
  );
  return { locations: filtered.length > 0 ? filtered : all.slice(0, 4) };
}

// ── Mock Trip Planner ─────────────────────────────────────────────────────────

/**
 * Build a mock TripResponse for Sefton → Central via Lidcombe (T2/T3 transfer).
 * Generates fresh timestamps relative to "now" so data always looks current.
 */
export function getMockTrip(
  originId: string,
  destinationId: string
): TripResponse {
  const originName = getStopName(originId);
  const destName = getStopName(destinationId);

  // Generate 5 journeys staggered 15 min apart
  const journeys = Array.from({ length: 5 }, (_, i) => {
    const baseOffset = i * 15;
    const dep1 = futureISO(baseOffset);
    const arr1 = futureISO(baseOffset + 8);
    const dep2 = futureISO(baseOffset + 10);
    const arr2 = futureISO(baseOffset + 27);

    // Simulate a small delay on every 3rd journey
    const hasDelay = i % 3 === 2;
    const depEstimated1 = hasDelay ? futureISO(baseOffset + 8) : dep1;

    return {
      rating: i,
      interchanges: 1,
      legs: [
        // Leg 1 – T3 Bankstown Line to Lidcombe
        {
          duration: 480, // 8 min in seconds
          isRealtimeControlled: true,
          realtimeStatus: hasDelay ? ["REALTIME"] : ["SCHEDULED"],
          origin: {
            id: originId,
            name: originName,
            type: "stop",
            departureTimePlanned: dep1,
            departureTimeEstimated: depEstimated1,
          },
          destination: {
            id: "10102110",
            name: "Lidcombe Station",
            type: "stop",
            arrivalTimePlanned: arr1,
            arrivalTimeEstimated: arr1,
          },
          transportation: {
            id: "nswtr:T3",
            name: "T3 Bankstown Line",
            disassembledName: "T3",
            number: "T3",
            description: "T3 Bankstown Line",
            product: { id: 3, class: 1, name: "Train" },
            operator: { id: "sydtrains", name: "Sydney Trains" },
            destination: { name: "Liverpool" },
          },
        },
        // Leg 2 – T2 Inner West to Central
        {
          duration: 1020, // 17 min
          isRealtimeControlled: true,
          realtimeStatus: ["SCHEDULED"],
          origin: {
            id: "10102110",
            name: "Lidcombe Station",
            type: "stop",
            departureTimePlanned: dep2,
            departureTimeEstimated: dep2,
          },
          destination: {
            id: destinationId,
            name: destName,
            type: "stop",
            arrivalTimePlanned: arr2,
            arrivalTimeEstimated: arr2,
          },
          transportation: {
            id: "nswtr:T2",
            name: "T2 Inner West & Leppington Line",
            disassembledName: "T2",
            number: "T2",
            description: "T2 Inner West & Leppington Line",
            product: { id: 2, class: 1, name: "Train" },
            operator: { id: "sydtrains", name: "Sydney Trains" },
            destination: { name: "City Circle" },
          },
        },
      ],
    };
  });

  return { journeys };
}

function getStopName(id: string): string {
  const all = MOCK_STOPS.default.locations || [];
  const found = all.find((l) => l.id === id);
  return found?.name || `Stop ${id}`;
}
