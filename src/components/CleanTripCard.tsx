"use client";

import React, { useState, useEffect } from "react";
import { Train, Clock, ArrowRight, ArrowUpRight, Bell, ChevronDown } from "lucide-react";
import { motion, AnimatePresence } from "framer-motion";
import dynamic from "next/dynamic";
import { formatTimeRemaining, formatAbsoluteTime } from "@/utils/timeFormatters";
import {
  getTransitLegs,
  getJourneyDepartureTime,
  getJourneyArrivalTime,
  getJourneyDuration,
  getLegDelayMinutes,
  getLegDelaySeconds,
  getTransferStopName,
  getLineBadgeStyle,
} from "@/utils/transit";
import { calculateOpalFare, TransportMode } from "@/utils/fareCalculator";
import { DelayPill } from "./DelayPill";
import { LegBadge } from "./LegBadge";
import type { Journey, TripLeg } from "@/types/tfnsw";

// Import map component safely for Next.js SSR
const TripMap = dynamic(() => import("./TripMap"), { ssr: false });

export function OccupancyBadge({ status }: { status: number | string | undefined }) {
  if (status === undefined || status === null) return null;

  let text = "Occupancy Unknown";
  let bgClass = "bg-zinc-800";
  let textClass = "text-zinc-400";
  let borderClass = "border-zinc-700";

  const s = Number(status);
  if (s === 0 || s === 1 || s === 2) {
    text = "Seats Available";
    bgClass = "bg-green-950/40";
    textClass = "text-green-400";
    borderClass = "border-green-800/40";
  } else if (s === 3) {
    text = "Moderately Full";
    bgClass = "bg-amber-950/40";
    textClass = "text-amber-400";
    borderClass = "border-amber-800/40";
  } else if (s === 4 || s === 5 || s === 6) {
    text = "Standing Only";
    bgClass = "bg-red-950/40";
    textClass = "text-red-400";
    borderClass = "border-red-800/40";
  } else {
    return null;
  }

  return (
    <div className={`flex items-center px-2 py-0.5 rounded-md border ${bgClass} ${borderClass}`}>
      <span className={`text-[9px] font-bold uppercase tracking-wider ${textClass}`}>
        {text}
      </span>
    </div>
  );
}

export function TransferChain({ journey }: { journey: Journey }) {
  const transitLegs = getTransitLegs(journey.legs);
  if (transitLegs.length === 0) return null;

  return (
    <div className="flex items-center gap-1.5 flex-wrap mt-2">
      {transitLegs.map((leg, idx) => {
        const isLast = idx === transitLegs.length - 1;
        const transferName = !isLast ? getTransferStopName(leg, transitLegs[idx + 1]) : null;
        return (
          <React.Fragment key={idx}>
            <LegBadge transportation={leg.transportation} />
            {!isLast && transferName && (
              <>
                <ArrowRight size={10} className="text-zinc-600 flex-shrink-0 mx-0.5" />
                <span className="text-[10px] text-zinc-500 max-w-[80px] truncate" title={transferName}>
                  {transferName}
                </span>
                <ArrowRight size={10} className="text-zinc-600 flex-shrink-0 mx-0.5" />
              </>
            )}
            {!isLast && !transferName && (
              <ArrowRight size={10} className="text-zinc-600 flex-shrink-0 mx-0.5" />
            )}
          </React.Fragment>
        );
      })}
    </div>
  );
}

// ─────────────────────────────────────────────────────────────────────────────

interface CleanTripCardProps {
  journey: Journey;
  index: number;
}

export function CleanTripCard({ journey, index }: CleanTripCardProps) {
  const [isExpanded, setIsExpanded] = useState(false);
  const [isAnimationComplete, setIsAnimationComplete] = useState(false);
  const [alert2Stations, setAlert2Stations] = useState(false);
  const [alertArrival, setAlertArrival] = useState(false);
  
  const transitLegs = getTransitLegs(journey.legs);
  const hasTransfer = transitLegs.length > 1;

  const firstLeg = journey.legs[0];
  const lastLeg = journey.legs[journey.legs.length - 1];

  const depTime = getJourneyDepartureTime(journey.legs);
  const arrTime = getJourneyArrivalTime(journey.legs);
  const duration = getJourneyDuration(journey.legs);

  const rawDepartureIso = firstLeg?.origin.departureTimeEstimated || firstLeg?.origin.departureTimePlanned || "";
  const relativeDepartsIn = formatTimeRemaining(rawDepartureIso);

  const originNameClean = firstLeg?.origin.name?.replace(/,.*$/, "").trim() || "Unknown";
  const destNameClean = lastLeg?.destination.name?.replace(/,.*$/, "").trim() || "Unknown";

  let totalDistanceMeters = 0;
  journey.legs.forEach(leg => {
    totalDistanceMeters += leg.distance || 0;
  });
  const distanceKm = totalDistanceMeters > 0 ? totalDistanceMeters / 1000 : 15.0;

  const tapOnTime = rawDepartureIso && !isNaN(new Date(rawDepartureIso).getTime()) 
    ? new Date(rawDepartureIso) 
    : new Date();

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

  const primaryLeg = transitLegs[0];
  const totalDistance = transitLegs.reduce((sum, leg) => sum + (leg.distance || 0), 0);

  // STAGE 5: Notification Hooks
  // Flatten Stop Sequence Timeline across all transit legs for the full timeline map
  const fullStopSequence = transitLegs.flatMap(leg => leg.stopSequence || []);

  // STAGE 5: Notification Hooks
  useEffect(() => {
    if (!primaryLeg || !primaryLeg.liveVehicleLocation || fullStopSequence.length === 0) return;
    
    // Distance calculation to determine closest station
    const lat = primaryLeg.liveVehicleLocation.latitude;
    const lon = primaryLeg.liveVehicleLocation.longitude;
    
    // Find closest stop index based on euclidean distance approximation
    let closestIndex = 0;
    let minDistance = Infinity;
    
    fullStopSequence.forEach((stop, i) => {
      if (stop.coord) {
        const dist = Math.sqrt(Math.pow(stop.coord[0] - lat, 2) + Math.pow(stop.coord[1] - lon, 2));
        if (dist < minDistance) {
          minDistance = dist;
          closestIndex = i;
        }
      }
    });

    const target2Stations = Math.max(0, fullStopSequence.length - 3);
    const targetArrival = fullStopSequence.length - 1;

    if (alert2Stations && closestIndex >= target2Stations && closestIndex < targetArrival) {
      window.alert(`🔔 Alert: Your train is 2 stations away from the destination!`);
      setAlert2Stations(false); // Turn off after firing
    }
    
    if (alertArrival && closestIndex >= targetArrival) {
      window.alert(`🏁 Notify: Your train has arrived at the destination!`);
      setAlertArrival(false);
    }
  }, [primaryLeg?.liveVehicleLocation, fullStopSequence, alert2Stations, alertArrival]);


  return (
    <div className="rounded-2xl border border-zinc-800 bg-zinc-900/40 overflow-hidden hover:bg-zinc-900/60 transition-colors">
      
      {/* Clickable Header Card */}
      <div 
        className="p-4 cursor-pointer flex flex-col"
        onClick={() => {
          if (isExpanded) {
            setIsAnimationComplete(false);
          }
          setIsExpanded(!isExpanded);
        }}
      >
        <div className="flex items-center justify-between">
          <div className="text-2xl font-bold text-zinc-100 tabular-nums tracking-tight">
            {depTime}
          </div>

          <div className="flex-1 px-6 flex flex-col items-center">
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

          <div className="text-2xl font-bold text-zinc-100 tabular-nums tracking-tight flex items-center gap-2">
            {arrTime}
            <ChevronDown size={18} className={`text-zinc-500 transition-transform duration-300 ${isExpanded ? 'rotate-180' : ''}`} />
          </div>
        </div>

        {/* Info Row: Duration & Fares */}
        <div className="flex items-center justify-between mt-3">
          <div className="flex items-center gap-1.5">
            <div className="flex items-center gap-1 bg-zinc-800 border border-zinc-700 rounded-lg px-2 py-1">
              <Clock size={10} className="text-zinc-500" />
              <span className="text-[10px] font-semibold tabular-nums text-zinc-400">{duration} min</span>
            </div>
          </div>
          
          <div className="flex flex-col items-end gap-1 text-zinc-400">
            {adultFare && (
              <div className="flex items-center gap-2">
                <span className="text-[10px] font-medium px-1.5 py-0.5 rounded-md border border-zinc-700 bg-zinc-800 text-zinc-300">
                  ${adultFare.totalFare.toFixed(2)} Adult
                </span>
                {!adultFare.details.peakPeriod && (
                  <span className="text-[9px] font-bold text-green-400 uppercase tracking-widest ml-1">
                    30% Off Peak
                  </span>
                )}
              </div>
            )}
          </div>
        </div>

        <TransferChain journey={journey} />

        {/* Delay & Occupancy Badges */}
        {transitLegs.length > 0 && (
          <div className="flex flex-wrap gap-1.5 mt-2.5">
            {transitLegs.map((leg, idx) => {
              const delaySecs = getLegDelaySeconds(leg);
              const delayMins = getLegDelayMinutes(leg);
              return (
                <div key={idx} className="flex items-center gap-1.5">
                  <DelayPill
                    delaySecs={delaySecs}
                    delayMins={delayMins}
                    isRealtimeControlled={leg.isRealtimeControlled}
                    realtimeStatus={leg.realtimeStatus}
                  />
                  <OccupancyBadge status={leg.occupancyStatus} />
                </div>
              );
            })}
          </div>
        )}
      </div>

      {/* Expandable Drawer */}
      <AnimatePresence>
        {isExpanded && (
          <motion.div
            initial={{ height: 0, opacity: 0 }}
            animate={{ height: "auto", opacity: 1 }}
            exit={{ height: 0, opacity: 0 }}
            transition={{ duration: 0.3, ease: "easeInOut" }}
            onAnimationComplete={() => {
              if (isExpanded) setIsAnimationComplete(true);
            }}
            className="border-t border-zinc-800/50"
          >
            <div className="p-4 bg-zinc-950/30 grid grid-cols-1 lg:grid-cols-2 gap-4">
              
              {/* Left Panel: Stop Timeline & Alert Toggles */}
              <div className="space-y-4">
                <div className="bg-zinc-900/50 border border-zinc-800/60 rounded-xl p-3 flex flex-col gap-2">
                  <div className="text-[10px] font-bold text-zinc-500 uppercase tracking-wider flex items-center gap-1.5">
                    <Bell size={12} />
                    Notification Hooks
                  </div>
                  <label className="flex items-center justify-between text-xs text-zinc-300 cursor-pointer">
                    <span>🔔 Alert me 2 stations ahead</span>
                    <input 
                      type="checkbox" 
                      className="accent-blue-500"
                      checked={alert2Stations}
                      onChange={(e) => setAlert2Stations(e.target.checked)}
                    />
                  </label>
                  <label className="flex items-center justify-between text-xs text-zinc-300 cursor-pointer">
                    <span>🏁 Notify on arrival</span>
                    <input 
                      type="checkbox" 
                      className="accent-emerald-500"
                      checked={alertArrival}
                      onChange={(e) => setAlertArrival(e.target.checked)}
                    />
                  </label>
                </div>

                <div className="pl-2 relative">
                  <div className="absolute left-[11px] top-2 bottom-2 w-0.5 bg-zinc-800" />
                  <div className="space-y-3 relative z-10">
                    {fullStopSequence.map((stop, idx) => (
                      <div key={idx} className="flex items-start gap-3">
                        <div className={`w-2 h-2 mt-1 rounded-full border-2 ${idx === 0 || idx === fullStopSequence.length - 1 ? 'border-blue-500 bg-zinc-900' : 'border-zinc-500 bg-zinc-800'}`} />
                        <div className="flex-1 flex justify-between items-center -mt-0.5">
                          <div>
                            <p className={`text-xs ${idx === 0 || idx === fullStopSequence.length - 1 ? 'font-semibold text-zinc-200' : 'text-zinc-400'}`}>
                              {stop.name?.replace(/,.*$/, "")}
                            </p>
                            {typeof stop.properties?.platformName === 'string' && (
                              <p className="text-[10px] text-zinc-600">{stop.properties.platformName}</p>
                            )}
                          </div>
                          <div className="text-right">
                            <p className="text-xs text-zinc-500 tabular-nums">
                              {formatAbsoluteTime(stop.departureTimePlanned || stop.arrivalTimePlanned)}
                            </p>
                          </div>
                        </div>
                      </div>
                    ))}
                  </div>
                </div>
              </div>

              {/* Right Panel: Leaflet Map */}
              <div className="h-[300px] lg:h-full min-h-[300px]">
                {isExpanded && isAnimationComplete && (
                  <div className="w-full h-full rounded-lg overflow-hidden border border-zinc-800">
                    <TripMap legs={transitLegs} />
                  </div>
                )}
              </div>

            </div>
          </motion.div>
        )}
      </AnimatePresence>
    </div>
  );
}
