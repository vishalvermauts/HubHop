"use client";

import React from "react";
import { ArrowRight, Clock, RefreshCw, AlertCircle } from "lucide-react";
import { LegBadge } from "@/components/LegBadge";
import { DelayPill } from "@/components/DelayPill";
import {
  getJourneyDepartureTime,
  getJourneyArrivalTime,
  getJourneyDuration,
  getLegDelaySeconds,
  getLegDelayMinutes,
  getTransitLegs,
} from "@/utils/transit";
import { formatTimeRemaining } from "@/utils/timeFormatters";
import { calculateOpalFare, TransportMode, PROTOTYPE_DISTANCE_MATRIX } from "@/utils/fareCalculator";
import type { Journey } from "@/types/tfnsw";

interface ConnectionMatrixProps {
  journeys: Journey[] | null;
  isLoading: boolean;
  error: string | null;
  isMockMode: boolean;
  lastUpdated: Date | null;
  countdown: number; // seconds until next refresh
}

function TransferChain({ journey }: { journey: Journey }) {
  const transitLegs = getTransitLegs(journey.legs);
  if (transitLegs.length === 0) return null;

  return (
    <div className="flex items-center flex-wrap gap-1.5 mt-2.5">
      {transitLegs.map((leg, idx) => (
        <React.Fragment key={idx}>
          <LegBadge transportation={leg.transportation} size="md" />
          {idx < transitLegs.length - 1 && (
            <>
              <span className="text-zinc-600 text-xs font-mono">→</span>
              <span className="text-[10px] text-zinc-500 px-1.5 py-0.5 rounded-md bg-zinc-800 border border-zinc-700">
                {leg.destination.name?.replace(" Station", "") ?? "Transfer"}
              </span>
              <span className="text-zinc-600 text-xs font-mono">→</span>
            </>
          )}
        </React.Fragment>
      ))}
    </div>
  );
}

function JourneyCard({
  journey,
  index,
}: {
  journey: Journey;
  index: number;
}) {
  const depTime = getJourneyDepartureTime(journey.legs);
  const arrTime = getJourneyArrivalTime(journey.legs);
  const duration = getJourneyDuration(journey.legs);
  const transitLegs = getTransitLegs(journey.legs);
  const hasTransfer = (journey.interchanges ?? 0) > 0 || transitLegs.length > 1;

  const firstLeg = journey.legs[0];
  const lastLeg = journey.legs[journey.legs.length - 1];

  const rawDepartureIso = firstLeg?.origin.departureTimeEstimated || firstLeg?.origin.departureTimePlanned || "";
  const relativeDepartsIn = formatTimeRemaining(rawDepartureIso);

  const originNameClean = firstLeg?.origin.name?.replace(/,.*$/, "").trim() || "Unknown";
  const destNameClean = lastLeg?.destination.name?.replace(/,.*$/, "").trim() || "Unknown";
  
  // Calculate total explicit track distance from the API backend (in meters)
  let totalDistanceMeters = 0;
  journey.legs.forEach(leg => {
    totalDistanceMeters += leg.distance || 0;
  });
  const distanceKm = totalDistanceMeters > 0 ? totalDistanceMeters / 1000 : 15.0;
  
  const tapOnTime = rawDepartureIso && !isNaN(new Date(rawDepartureIso).getTime()) 
    ? new Date(rawDepartureIso) 
    : new Date();

  // Determine mode based on first leg
  let resolvedMode: TransportMode = 'train';
  const productClass = firstLeg?.transportation?.product?.class;
  const lineName = firstLeg?.transportation?.name || "";

  if (productClass === 2) resolvedMode = 'metro';
  else if (productClass === 4) resolvedMode = 'lightRail';
  else if (productClass === 5) resolvedMode = 'bus';
  else if (productClass === 9) resolvedMode = 'ferry';

  const adultFare = calculateOpalFare({
    mode: resolvedMode,
    distanceKm,
    origin: originNameClean,
    destination: destNameClean,
    cardType: 'adult',
    tapOnTime,
    lineName
  });

  const concFare = calculateOpalFare({
    mode: resolvedMode,
    distanceKm,
    origin: originNameClean,
    destination: destNameClean,
    cardType: 'concession',
    tapOnTime,
    lineName
  });

  return (
    <div
      className="group relative rounded-2xl border border-zinc-800 bg-zinc-900/50
        hover:border-zinc-600 hover:bg-zinc-900/80
        transition-all duration-200 p-4 overflow-hidden cursor-default"
      style={{ animationDelay: `${index * 60}ms` }}
    >
      {/* Left accent bar */}
      <div
        className="absolute left-0 top-0 bottom-0 w-0.5 bg-gradient-to-b from-blue-500 via-indigo-500 to-transparent
          opacity-0 group-hover:opacity-100 transition-opacity duration-300"
      />

      {/* Journey number indicator */}
      <div className="absolute top-3 right-3 text-[10px] text-zinc-700 font-mono">
        #{index + 1}
      </div>

      {/* Time row */}
      <div className="flex items-center justify-between w-full">
        <div className="text-2xl font-bold text-zinc-100 tabular-nums tracking-tight">
          {depTime}
        </div>
        
        {/* Centered Divider with Departs In */}
        <div className="flex flex-col items-center justify-center flex-1 px-6 mt-1">
          {relativeDepartsIn && (
            <span suppressHydrationWarning className="text-[10px] font-bold text-blue-400 tracking-wider mb-1.5 uppercase">
              {relativeDepartsIn}
            </span>
          )}
          <div className="flex items-center gap-2 text-zinc-600 w-full opacity-60">
            <div className="h-px flex-1 bg-zinc-700" />
            <ArrowRight size={14} className="flex-shrink-0" />
            <div className="h-px flex-1 bg-zinc-700" />
          </div>
        </div>

        <div className="text-2xl font-bold text-zinc-100 tabular-nums tracking-tight">
          {arrTime}
        </div>

        <div className="ml-6 flex flex-col items-end gap-1 text-zinc-400">
          <div className="flex items-center gap-1.5 bg-zinc-800 border border-zinc-700 rounded-lg px-2.5 py-1.5">
            <Clock size={12} className="text-zinc-500" />
            <span className="text-xs font-semibold tabular-nums">{duration} min</span>
          </div>
        </div>
      </div>

      {/* Opal Fare Row */}
      {adultFare && (
        <div className="flex items-center gap-2 mt-2">
          <span className="text-[10px] font-medium px-1.5 py-0.5 rounded-md border border-zinc-700 bg-zinc-800 text-zinc-300">
            ${adultFare.totalFare.toFixed(2)} Adult
          </span>
          <span className="text-[10px] font-medium px-1.5 py-0.5 rounded-md border border-zinc-700/50 bg-zinc-800/50 text-zinc-400">
            ${concFare.totalFare.toFixed(2)} Conc
          </span>
          {!adultFare.details.peakPeriod && (
            <span className="text-[9px] font-bold text-green-400 uppercase tracking-widest ml-1">
              30% Off Peak
            </span>
          )}
        </div>
      )}

      {/* Transfer chain */}
      <TransferChain journey={journey} />

      {/* Delay pills row */}
      {transitLegs.length > 0 && (
        <div className="flex flex-wrap gap-1.5 mt-2.5">
          {transitLegs.map((leg, idx) => {
            // Use hard timestamp delta as delay source — never masked by SCHEDULED status.
            const delaySecs = getLegDelaySeconds(leg);
            const delayMins = getLegDelayMinutes(leg);
            return (
              <div key={idx} className="flex items-center gap-1.5">
                {transitLegs.length > 1 && (
                  <span className="text-[10px] text-zinc-600">
                    {leg.transportation?.number || `Leg ${idx + 1}`}:
                  </span>
                )}
                <DelayPill
                  delaySecs={delaySecs}
                  delayMins={delayMins}
                  isRealtimeControlled={leg.isRealtimeControlled}
                  realtimeStatus={leg.realtimeStatus}
                />
              </div>
            );
          })}
        </div>
      )}

      {/* Transfer note */}
      {hasTransfer && transitLegs.length > 1 && (
        <p className="mt-2 text-[10px] text-zinc-600">
          {journey.interchanges ?? transitLegs.length - 1} interchange
          {(journey.interchanges ?? transitLegs.length - 1) !== 1 ? "s" : ""} required
        </p>
      )}
    </div>
  );
}

function SkeletonCard() {
  return (
    <div className="rounded-2xl border border-zinc-800 bg-zinc-900/40 p-4 animate-pulse">
      <div className="flex items-center gap-3 mb-3">
        <div className="h-7 w-16 rounded-lg bg-zinc-800" />
        <div className="h-2 flex-1 rounded bg-zinc-800" />
        <div className="h-7 w-16 rounded-lg bg-zinc-800" />
        <div className="h-8 w-20 rounded-lg bg-zinc-800 ml-auto" />
      </div>
      <div className="flex gap-2">
        <div className="h-6 w-10 rounded-md bg-zinc-800" />
        <div className="h-6 w-8 rounded-md bg-zinc-800" />
        <div className="h-6 w-10 rounded-md bg-zinc-800" />
      </div>
    </div>
  );
}

export function ConnectionMatrix({
  journeys,
  isLoading,
  error,
  isMockMode,
  lastUpdated,
  countdown,
}: ConnectionMatrixProps) {
  const hasJourneys = journeys && journeys.length > 0;

  return (
    <div className="space-y-4">
      {/* Header */}
      <div className="flex items-center justify-between">
        <h2 className="text-sm font-semibold text-zinc-300 tracking-widest uppercase">
          Upcoming Connections
        </h2>
        <div className="flex items-center gap-3">
          {isMockMode && (
            <span className="text-[10px] font-semibold text-amber-400 bg-amber-950 border border-amber-800 rounded-full px-2.5 py-0.5 tracking-wider">
              DEMO MODE
            </span>
          )}
          {lastUpdated && (
            <div className="flex items-center gap-1.5 text-[10px] text-zinc-600">
              <RefreshCw
                size={10}
                className={isLoading ? "animate-spin text-blue-500" : ""}
              />
              <span>
                {isLoading
                  ? "Refreshing…"
                  : `Next in ${countdown}s`}
              </span>
            </div>
          )}
        </div>
      </div>

      {/* Error state */}
      {error && !isLoading && (
        <div className="rounded-2xl border border-red-900 bg-red-950/30 p-4 flex items-start gap-3">
          <AlertCircle size={16} className="text-red-500 flex-shrink-0 mt-0.5" />
          <p className="text-sm text-red-300">{error}</p>
        </div>
      )}

      {/* Loading skeletons */}
      {isLoading && !hasJourneys && (
        <div className="space-y-3">
          {[0, 1, 2].map((i) => (
            <SkeletonCard key={i} />
          ))}
        </div>
      )}

      {/* Empty prompt */}
      {!isLoading && !hasJourneys && !error && (
        <div className="rounded-2xl border border-dashed border-zinc-800 bg-zinc-900/20 p-10 text-center">
          <div className="text-3xl mb-3">🚂</div>
          <p className="text-sm text-zinc-500">
            Search for a route above to see upcoming connections.
          </p>
        </div>
      )}

      {/* Journey cards */}
      {hasJourneys && (
        <div className="space-y-3">
          {journeys!.slice(0, 5).map((journey, idx) => {
            // ── Stable React key ────────────────────────────────────────────
            // Goal: same journey slot keeps the same key across 15s poll
            // cycles so React reuses the DOM node (no flicker). But the key
            // must also be unique across the 5 concurrent journey cards.
            //
            // Previous bug: ?? idx only fires for null/undefined. A NaN-
            // contaminated timestamp string is truthy, so all 5 cards got the
            // same broken key ("NaN-NaN-...|NaN-NaN-...").
            //
            // Fix: explicitly validate each timestamp with a Date parse before
            // using it, then always suffix with the index for uniqueness.
            const firstLeg = journey.legs[0];
            const lastLeg  = journey.legs[journey.legs.length - 1];

            const depRaw = firstLeg?.origin.departureTimePlanned;
            const arrRaw = lastLeg?.destination.arrivalTimePlanned;

            const depValid = depRaw && !isNaN(new Date(depRaw).getTime());
            const arrValid = arrRaw && !isNaN(new Date(arrRaw).getTime());

            // Include idx suffix so keys are always unique across the list,
            // even if two journeys share the same planned departure time.
            const stableKey = `${depValid ? depRaw : "t-unknown"}-${arrValid ? arrRaw : "t-unknown"}-${idx}`;

            return (
              <JourneyCard key={stableKey} journey={journey} index={idx} />
            );
          })}
        </div>
      )}
    </div>
  );
}
