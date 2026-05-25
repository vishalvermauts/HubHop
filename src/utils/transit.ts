// ─────────────────────────────────────────────────────────────────────────────
// Transit Utility Functions – Sydney Timezone Aware
// ─────────────────────────────────────────────────────────────────────────────

import type { TripLeg, Transportation } from "@/types/tfnsw";

const SYDNEY_TZ = "Australia/Sydney";

// ── Time Formatting ───────────────────────────────────────────────────────────

/**
 * Parse an ISO 8601 datetime string into a Date object,
 * respecting embedded timezone offsets.
 */
export function parseTripDate(isoString: string | undefined): Date | null {
  if (!isoString) return null;
  const d = new Date(isoString);
  if (isNaN(d.getTime())) return null;
  return d;
}

/**
 * Format a Date to "HH:mm" in Sydney local time.
 */
export function formatSydneyTime(date: Date | null): string {
  if (!date) return "--:--";
  return new Intl.DateTimeFormat("en-AU", {
    timeZone: SYDNEY_TZ,
    hour: "numeric",
    minute: "2-digit",
    hour12: true,
  }).format(date).toLowerCase();
}

/**
 * Calculate duration in minutes between two ISO strings.
 * Always returns a positive number (absolute value) to prevent
 * negative durations on overnight/evening crossings.
 */
export function calcDurationMinutes(
  from: string | undefined,
  to: string | undefined
): number {
  const start = parseTripDate(from);
  const end = parseTripDate(to);
  if (!start || !end) return 0;
  return Math.abs(Math.round((end.getTime() - start.getTime()) / 60000));
}

/**
 * Return the best departure time string for a leg's origin.
 * Manually shifts the clock timeline dynamically if a raw delay field is provided.
 */
export function getLegDepartureTime(leg: TripLeg): string {
  const delaySecs = getLegDelaySeconds(leg);
  const plannedStr = leg.origin.departureTimePlanned;
  const planned = parseTripDate(plannedStr);

  // Display Departure Time = New Date(Planned Departure Timestamp + (delaySecs * 1000))
  // A negative delay means early departure, which correctly shifts the clock backwards.
  if (delaySecs !== 0 && planned) {
    return formatSydneyTime(new Date(planned.getTime() + delaySecs * 1000));
  }

  // Prioritise live telemetry estimate; fall back to static planned time.
  const t = leg.origin.departureTimeEstimated ?? plannedStr;
  return formatSydneyTime(parseTripDate(t));
}

/**
 * Return the best arrival time string for a leg's destination.
 * Manually shifts the clock timeline dynamically if a raw delay field is provided.
 */
export function getLegArrivalTime(leg: TripLeg): string {
  // Use destination delay if available, otherwise assume the same delay as departure
  const destDelay = leg.destination.delay ?? leg.destination.realtimeTrip?.delay;
  const delaySecs = destDelay !== undefined ? Math.max(0, destDelay) : getLegDelaySeconds(leg);
  
  const plannedStr = leg.destination.arrivalTimePlanned;
  const planned = parseTripDate(plannedStr);

  if (delaySecs !== 0 && planned) {
    return formatSydneyTime(new Date(planned.getTime() + delaySecs * 1000));
  }

  // Prioritise live telemetry estimate; fall back to static planned time.
  const t = leg.destination.arrivalTimeEstimated ?? plannedStr;
  return formatSydneyTime(parseTripDate(t));
}

/**
 * Get total journey departure time (first leg origin).
 */
export function getJourneyDepartureTime(legs: TripLeg[]): string {
  const first = legs[0];
  if (!first) return "--:--";
  return getLegDepartureTime(first);
}

/**
 * Get total journey arrival time (last leg destination).
 */
export function getJourneyArrivalTime(legs: TripLeg[]): string {
  const last = legs[legs.length - 1];
  if (!last) return "--:--";
  return getLegArrivalTime(last);
}

/**
 * Calculate total journey duration in minutes.
 */
export function getJourneyDuration(legs: TripLeg[]): number {
  const first = legs[0];
  const last = legs[legs.length - 1];
  if (!first || !last) return 0;
  const from =
    first.origin.departureTimeEstimated || first.origin.departureTimePlanned;
  const to =
    last.destination.arrivalTimeEstimated || last.destination.arrivalTimePlanned;
  return calcDurationMinutes(from, to);
}

// ── Delay / Real-Time ─────────────────────────────────────────────────────────

/**
 * Compute the delay in seconds for a leg by directly extracting the integer
 * from the TfNSW payload object, adhering to official specification.
 *
 * Returns positive seconds if delayed, 0 if on time or running early.
 */
export function getLegDelaySeconds(leg: TripLeg): number {
  const originId = leg.origin?.id;
  
  // Find the exact stop in the sequence that matches our leg's origin
  let originStop = originId 
    ? leg.stopSequence?.find(s => s.id === originId)
    : undefined;
    
  if (!originStop && leg.origin?.parent?.id) {
    originStop = leg.stopSequence?.find(s => s.parent?.id === leg.origin?.parent?.id);
  }
  
  if (!originStop) {
    originStop = leg.stopSequence?.[0];
  }

  const stopSequenceDelay = originStop?.delay;
  const stopSequenceRealtimeDelay = originStop?.properties?.realtimeDelay ?? originStop?.properties?.delay;

  let delaySecs = 
    stopSequenceDelay ?? 
    stopSequenceRealtimeDelay ?? 
    leg.properties?.realtimeDelay ?? 
    leg.properties?.delay ??
    leg.transportation?.properties?.realtimeDelay ??
    leg.transportation?.properties?.delay ??
    leg.origin?.delay ?? 
    leg.origin?.realtimeTrip?.delay;

  if (delaySecs === undefined) {
    if (leg.origin?.departureTimeEstimated && leg.origin?.departureTimePlanned) {
      const est = new Date(leg.origin.departureTimeEstimated).getTime();
      const plan = new Date(leg.origin.departureTimePlanned).getTime();
      if (!isNaN(est) && !isNaN(plan)) {
        delaySecs = Math.round((est - plan) / 1000);
      }
    }
  }
  
  // Negative values denote the vehicle is expected to arrive or depart ahead of schedule.
  // We do NOT clamp this to 0.
  return (delaySecs as number) || 0;
}

/**
 * Convenience helper — returns delay rounded to whole minutes.
 * Use this for rendering '1m Delay', '8m Delay' etc.
 *
 * Rounding rule: Math.round — a 30-second delay maps to 1 min, a 29-second
 * delay maps to 0 min (on time). This matches the official TfNSW app's display
 * threshold and is intentional. Do NOT change to Math.floor — that would
 * suppress every delay under 60 seconds (e.g. a 45-second platform lag would
 * silently render as 'On Time').
 */
export function getLegDelayMinutes(leg: TripLeg): number {
  return Math.round(getLegDelaySeconds(leg) / 60);
}

/**
 * Determine whether a leg is running On Time.
 *
 * CRITICAL FIX: Do NOT short-circuit on realtimeStatus === 'SCHEDULED'.
 * TfNSW feeds can emit SCHEDULED while the estimated timestamp has already
 * slipped past the planned one — masking real micro-delays on the card.
 *
 * Ground truth: a leg is on time only when the hard timestamp delta is 0.
 * If no estimated time exists (no telemetry at all), we treat it as on time.
 */
export function isLegOnTime(leg: TripLeg): boolean {
  const statusStr = leg.properties?.realtimeStatus;
  const statusArr = leg.realtimeStatus?.[0];
  const isMonitored = 
    statusStr === "DELAYED" || statusStr === "MONITORED" ||
    statusArr === "DELAYED" || statusArr === "MONITORED";

  // No realtime data attached — not tracking, treat as on time.
  if (!isMonitored && !leg.isRealtimeControlled && !leg.origin.departureTimeEstimated) {
    return true;
  }
  // Use hard timestamp delta as the single source of truth.
  return getLegDelaySeconds(leg) === 0;
}

// ── Line Badge Mapping ────────────────────────────────────────────────────────

export interface LineBadgeStyle {
  label: string;
  bg: string;      // Tailwind bg class
  text: string;    // Tailwind text class
  border: string;  // Tailwind border class
}

/**
 * Return an exact HEX color for a given TfNSW line to be used in live map markers.
 */
export function getLineHexColor(transport: Transportation | undefined): string {
  if (!transport) return "#71717a"; // zinc-500

  const productClass = transport.product?.class;
  const name = (transport.disassembledName || transport.name || transport.number || "").toUpperCase();

  // ── Ferry ──
  if (productClass === 9 || name.includes("FERRY") || name.startsWith("F")) return "#047857"; // emerald-700
  // ── Light Rail ──
  if (productClass === 4 || name.includes("LIGHT RAIL") || name.startsWith("L")) return "#b91c1c"; // red-700
  // ── Bus ──
  if (productClass === 5 || productClass === 6 || name.includes("BUS")) return "#1e40af"; // blue-800
  // ── Metro ──
  if (productClass === 2 || name.startsWith("M")) return "#7e22ce"; // purple-700

  // ── Sydney Trains ──
  if (productClass === 1) {
    if (name.includes("T1")) return "#eab308"; // yellow-500
    if (name.includes("T2")) return "#0ea5e9"; // sky-500
    if (name.includes("T3")) return "#d97706"; // amber-600
    if (name.includes("T4")) return "#0284c7"; // sky-600
    if (name.includes("T5")) return "#7c3aed"; // violet-600
    if (name.includes("T6")) return "#dc2626"; // red-600
    if (name.includes("T7")) return "#0d9488"; // teal-600
    if (name.includes("T8")) return "#db2777"; // pink-600
    if (name.includes("T9")) return "#1d4ed8"; // blue-700
    return "#52525b"; // zinc-600
  }

  return "#52525b"; // zinc-600
}

/**
 * Map TfNSW transportation product/number to Sydney train line badge styles.
 * Reference: Transport for NSW line colours.
 */
export function getLineBadgeStyle(transport: Transportation | undefined): LineBadgeStyle {
  if (!transport) {
    return { label: "Walk", bg: "bg-zinc-700", text: "text-zinc-200", border: "border-zinc-500" };
  }

  const productClass = transport.product?.class;
  const name = (transport.disassembledName || transport.name || transport.number || "").toUpperCase();
  const desc = (transport.description || "").toUpperCase();

  // ── Walking / Footpath ──
  if (productClass === 100 || name.includes("WALK") || desc.includes("WALK")) {
    return { label: "Walk", bg: "bg-zinc-700", text: "text-zinc-300", border: "border-zinc-500" };
  }

  // ── Ferry ──
  if (productClass === 9 || name.includes("FERRY") || name.startsWith("F")) {
    return { label: name || "Ferry", bg: "bg-emerald-700", text: "text-emerald-100", border: "border-emerald-500" };
  }

  // ── Light Rail ──
  if (productClass === 4 || name.includes("LIGHT RAIL") || name.startsWith("L")) {
    return { label: name || "Light Rail", bg: "bg-red-700", text: "text-red-100", border: "border-red-500" };
  }

  // ── Bus ──
  if (productClass === 5 || productClass === 6 || name.includes("BUS")) {
    return { label: name || "Bus", bg: "bg-blue-800", text: "text-blue-100", border: "border-blue-500" };
  }

  // ── Metro ──
  if (productClass === 2 || name.startsWith("M")) {
    return { label: name || "Metro", bg: "bg-purple-700", text: "text-purple-100", border: "border-purple-400" };
  }

  // ── Sydney Trains (product class 1 = heavy rail) ──
  if (productClass === 1) {
    // T1 – Western/North Shore/Blue Mountains/Central Coast/Newcastle/Hunter – YELLOW
    if (name.includes("T1")) {
      return { label: "T1", bg: "bg-yellow-500", text: "text-yellow-950", border: "border-yellow-400" };
    }
    // T2 – Inner West & Leppington – LIGHT BLUE / GREEN
    if (name.includes("T2")) {
      return { label: "T2", bg: "bg-sky-500", text: "text-sky-950", border: "border-sky-400" };
    }
    // T3 – Bankstown – ORANGE/TAN
    if (name.includes("T3")) {
      return { label: "T3", bg: "bg-amber-600", text: "text-amber-50", border: "border-amber-400" };
    }
    // T4 – Eastern Suburbs & Illawarra – YELLOW-GREEN
    if (name.includes("T4")) {
      return { label: "T4", bg: "bg-lime-600", text: "text-lime-50", border: "border-lime-400" };
    }
    // T5 – Cumberland – PURPLE/LILAC
    if (name.includes("T5")) {
      return { label: "T5", bg: "bg-violet-600", text: "text-violet-50", border: "border-violet-400" };
    }
    // T6 – Carlingford – RED
    if (name.includes("T6")) {
      return { label: "T6", bg: "bg-red-600", text: "text-red-50", border: "border-red-400" };
    }
    // T7 – Olympic Park – TEAL
    if (name.includes("T7")) {
      return { label: "T7", bg: "bg-teal-600", text: "text-teal-50", border: "border-teal-400" };
    }
    // T8 – Airport & South – PINK/MAGENTA
    if (name.includes("T8")) {
      return { label: "T8", bg: "bg-pink-600", text: "text-pink-50", border: "border-pink-400" };
    }
    // T9 – Northern – NAVY
    if (name.includes("T9")) {
      return { label: "T9", bg: "bg-blue-700", text: "text-blue-50", border: "border-blue-500" };
    }
    // Generic train
    const label = transport.number || name || "Train";
    return { label, bg: "bg-zinc-600", text: "text-zinc-100", border: "border-zinc-400" };
  }

  // ── Fallback ──
  const label = transport.number || transport.disassembledName || transport.name || "?";
  return { label, bg: "bg-zinc-700", text: "text-zinc-200", border: "border-zinc-500" };
}

// ── Transfer / Interchange ────────────────────────────────────────────────────

/**
 * Extract the interchange stop name from between two transit legs.
 * Returns null if no transfer is needed (direct leg).
 */
export function getTransferStopName(
  legA: TripLeg,
  legB: TripLeg
): string | null {
  // Check if the destination of leg A matches origin of leg B by id or name
  const stopA = legA.destination;
  const stopB = legB.origin;
  const transferName = stopA.name || stopB.name || null;
  // Only meaningful if both legs are transit (not walking connections)
  const aIsTransit = legA.transportation?.product?.class !== 100;
  const bIsTransit = legB.transportation?.product?.class !== 100;
  if (aIsTransit && bIsTransit) {
    return transferName;
  }
  return null;
}

// ── Filtering ────────────────────────────────────────────────────────────────

/**
 * Filter legs to only transit legs (non-walking and non-ghost).
 */
export function getTransitLegs(legs: TripLeg[]): TripLeg[] {
  return legs.filter((leg) => {
    if (!leg.transportation) return false;
    
    // Explicit walking filters (100 = Walk, 99 = Footpath/Interchange)
    const productClass = leg.transportation.product?.class;
    if (productClass === 100 || productClass === 99) return false;
    
    const transportName = (leg.transportation.name || "").toLowerCase();
    const productName = (leg.transportation.product?.name || "").toLowerCase();
    if (transportName.includes("walk") || productName.includes("footpath") || productName.includes("walk")) {
      return false;
    }

    // Prune API ghost/transfer legs that have zero identifiers
    const hasProductClass = leg.transportation.product?.class !== undefined;
    const hasNameOrNumber = Boolean(
      leg.transportation.name || 
      leg.transportation.number || 
      leg.transportation.disassembledName
    );
    
    if (!hasProductClass && !hasNameOrNumber) {
      return false;
    }

    return true;
  });
}
