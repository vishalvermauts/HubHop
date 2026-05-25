"use client";

import React from "react";
import { ArrowRight, Clock, RefreshCw, AlertCircle } from "lucide-react";
import { LegBadge } from "@/components/LegBadge";
import { DelayPill } from "@/components/DelayPill";
import {
  getJourneyDepartureTime,
  getJourneyArrivalTime,
} from "@/utils/transit";
import { CleanTripCard } from "./CleanTripCard";
import type { Journey } from "@/types/tfnsw";

interface ConnectionMatrixProps {
  journeys: Journey[] | null;
  isLoading: boolean;
  error: string | null;
  isMockMode: boolean;
  lastUpdated: Date | null;
  countdown: number; // seconds until next refresh
  onLoadEarlier?: () => void;
  onLoadLater?: () => void;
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
  onLoadEarlier,
  onLoadLater,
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
          {onLoadEarlier && (
            <button 
              onClick={onLoadEarlier} 
              disabled={isLoading}
              className="w-full py-2.5 mb-2 bg-zinc-900 border border-zinc-800 rounded-xl text-xs font-semibold text-zinc-400 hover:text-white hover:border-zinc-600 transition-colors disabled:opacity-50 disabled:cursor-not-allowed"
            >
              Load Earlier Connections (-1 Hour)
            </button>
          )}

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
              <CleanTripCard key={stableKey} journey={journey} index={idx} />
            );
          })}

          {onLoadLater && (
            <button 
              onClick={onLoadLater} 
              disabled={isLoading}
              className="w-full py-2.5 mt-2 bg-zinc-900 border border-zinc-800 rounded-xl text-xs font-semibold text-zinc-400 hover:text-white hover:border-zinc-600 transition-colors disabled:opacity-50 disabled:cursor-not-allowed"
            >
              Load Later Connections (+1 Hour)
            </button>
          )}
        </div>
      )}
    </div>
  );
}
