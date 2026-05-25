"use client";

import React, { useState, useEffect, useRef, useCallback } from "react";
import { Train, Wifi, WifiOff, RefreshCw } from "lucide-react";
import { RoutePlanner } from "@/components/RoutePlanner";
import { SavedRoutes } from "@/components/SavedRoutes";
import { ConnectionMatrix } from "@/components/ConnectionMatrix";
import type { Journey, StopOption, TripResponse } from "@/types/tfnsw";

const POLL_INTERVAL = 15; // seconds

export default function HomePage() {
  const [origin, setOrigin] = useState<StopOption | null>(null);
  const [destination, setDestination] = useState<StopOption | null>(null);

  const [journeys, setJourneys] = useState<Journey[] | null>(null);
  const [isLoading, setIsLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [isMockMode, setIsMockMode] = useState(false);
  const [lastUpdated, setLastUpdated] = useState<Date | null>(null);
  const [countdown, setCountdown] = useState(POLL_INTERVAL);
  const [isOnline, setIsOnline] = useState(true);
  const [timeOffset, setTimeOffset] = useState<number>(0);

  const pollRef = useRef<ReturnType<typeof setInterval> | null>(null);
  const countdownRef = useRef<ReturnType<typeof setInterval> | null>(null);
  const activeQueryRef = useRef<{ originId: string; destinationId: string; offset: number } | null>(null);

  // ── Online / Offline detection ──────────────────────────────────────────
  useEffect(() => {
    const onOnline = () => setIsOnline(true);
    const onOffline = () => setIsOnline(false);
    window.addEventListener("online", onOnline);
    window.addEventListener("offline", onOffline);
    return () => {
      window.removeEventListener("online", onOnline);
      window.removeEventListener("offline", onOffline);
    };
  }, []);

  // ── Fetch trips ──────────────────────────────────────────────────────────
  const fetchTrips = useCallback(
    async (
      originId: string,
      destinationId: string,
      offset: number,
      showLoader = true,
      forceRefresh = false,
    ) => {
      if (showLoader) setIsLoading(true);
      setError(null);
      try {
        const url = `/api/trip?originId=${encodeURIComponent(originId)}&destinationId=${encodeURIComponent(destinationId)}&timeOffset=${offset}`;
        const res = await fetch(url, {
          // forceRefresh bypasses every layer of the Next.js data cache —
          // the browser cache, the fetch cache, and any CDN edge cache —
          // ensuring the server makes a fresh call to TfNSW immediately.
          cache: forceRefresh ? "no-store" : "default",
        });
        if (!res.ok) throw new Error("API returned status " + res.status);
        const mode = res.headers.get("X-HubHop-Mode");
        setIsMockMode(mode === "mock" || mode === "mock-fallback");
        const data: TripResponse = await res.json();
        setJourneys(data.journeys ?? []);
        setLastUpdated(new Date());
      } catch (err) {
        console.error("Trip fetch error:", err);
        setError("Failed to fetch trip data. Retrying on next cycle.");
      } finally {
        setIsLoading(false);
      }
    },
    []
  );

  // ── Start polling cycle ──────────────────────────────────────────────────
  const startPolling = useCallback(
    (originId: string, destinationId: string, offset = 0) => {
      // Clear existing intervals
      if (pollRef.current) clearInterval(pollRef.current);
      if (countdownRef.current) clearInterval(countdownRef.current);

      activeQueryRef.current = { originId, destinationId, offset };
      setTimeOffset(offset);

      // Immediate first fetch
      fetchTrips(originId, destinationId, offset, true);

      // Reset & start countdown
      setCountdown(POLL_INTERVAL);
      countdownRef.current = setInterval(() => {
        setCountdown((prev) => {
          if (prev <= 1) return POLL_INTERVAL;
          return prev - 1;
        });
      }, 1000);

      // 15-second poll
      pollRef.current = setInterval(() => {
        const q = activeQueryRef.current;
        if (q) fetchTrips(q.originId, q.destinationId, q.offset, false, false);
        setCountdown(POLL_INTERVAL);
      }, POLL_INTERVAL * 1000);
    },
    [fetchTrips]
  );

  // ── Manual refresh ───────────────────────────────────────────────────────
  // Bypasses the 15-second window completely. Uses cache: 'no-store' to force
  // a fresh server-side fetch to TfNSW without hitting any cached layer.
  // Also resets the countdown so the next automatic poll is a full 15s away.
  const handleManualRefresh = useCallback(() => {
    const q = activeQueryRef.current;
    if (!q || isLoading) return;

    // Reset the countdown interval so the auto-poll restarts from 15s
    if (countdownRef.current) clearInterval(countdownRef.current);
    if (pollRef.current) clearInterval(pollRef.current);
    setCountdown(POLL_INTERVAL);

    // Force an uncached fetch immediately
    fetchTrips(q.originId, q.destinationId, q.offset, true, true);

    // Restart the regular polling cycle
    countdownRef.current = setInterval(() => {
      setCountdown((prev) => (prev <= 1 ? POLL_INTERVAL : prev - 1));
    }, 1000);
    pollRef.current = setInterval(() => {
      const active = activeQueryRef.current;
      if (active) fetchTrips(active.originId, active.destinationId, active.offset, false, false);
      setCountdown(POLL_INTERVAL);
    }, POLL_INTERVAL * 1000);
  }, [fetchTrips, isLoading]);

  const stopPolling = useCallback(() => {
    if (pollRef.current) clearInterval(pollRef.current);
    if (countdownRef.current) clearInterval(countdownRef.current);
    pollRef.current = null;
    countdownRef.current = null;
    activeQueryRef.current = null;
  }, []);

  // Cleanup on unmount
  useEffect(() => () => stopPolling(), [stopPolling]);

  // ── Handlers ─────────────────────────────────────────────────────────────
  const handleSearch = useCallback(() => {
    if (!origin || !destination) return;
    startPolling(origin.id, destination.id, 0);
  }, [origin, destination, startPolling]);

  const handleSavedRouteSelect = useCallback(
    (savedOrigin: StopOption, savedDest: StopOption) => {
      setOrigin(savedOrigin);
      setDestination(savedDest);
      startPolling(savedOrigin.id, savedDest.id, 0);
    },
    [startPolling]
  );

  const handleLoadEarlier = useCallback(() => {
    if (!origin || !destination) return;
    startPolling(origin.id, destination.id, timeOffset - 60);
  }, [origin, destination, timeOffset, startPolling]);

  const handleLoadLater = useCallback(() => {
    if (!origin || !destination) return;
    startPolling(origin.id, destination.id, timeOffset + 60);
  }, [origin, destination, timeOffset, startPolling]);

  const handleOriginChange = (stop: StopOption | null) => {
    setOrigin(stop);
    if (!stop) stopPolling();
  };

  const handleDestinationChange = (stop: StopOption | null) => {
    setDestination(stop);
    if (!stop) stopPolling();
  };

  // Countdown progress percentage for the bar
  const progressPct = ((POLL_INTERVAL - countdown) / POLL_INTERVAL) * 100;

  return (
    <div className="min-h-screen bg-zinc-950 relative overflow-hidden">
      {/* ── Background mesh gradient ───────────────────────────────────── */}
      <div
        className="pointer-events-none fixed inset-0 z-0"
        aria-hidden="true"
      >
        <div className="absolute -top-40 -left-40 w-96 h-96 rounded-full bg-blue-600/10 blur-[100px]" />
        <div className="absolute top-1/3 -right-40 w-80 h-80 rounded-full bg-indigo-600/8 blur-[120px]" />
        <div className="absolute bottom-0 left-1/3 w-72 h-72 rounded-full bg-violet-700/6 blur-[100px]" />
      </div>

      {/* ── Navigation bar ────────────────────────────────────────────── */}
      <header className="relative z-10 border-b border-zinc-800/80 backdrop-blur-sm bg-zinc-950/70 sticky top-0">
        {/* Refresh countdown progress bar */}
        {lastUpdated && (
          <div
            className="absolute bottom-0 left-0 h-0.5 bg-gradient-to-r from-blue-500 to-indigo-500 transition-none"
            style={{ width: `${progressPct}%` }}
            aria-hidden="true"
          />
        )}
        <div className="max-w-6xl mx-auto px-4 sm:px-6 py-3 flex items-center justify-between">
          <div className="flex items-center gap-3">
            <div className="w-8 h-8 rounded-xl bg-gradient-to-br from-blue-500 to-indigo-600 flex items-center justify-center shadow-lg shadow-blue-900/40">
              <Train size={15} className="text-white" />
            </div>
            <div>
              <h1 className="text-base font-bold tracking-tight gradient-text">
                HubHop
              </h1>
              <p className="text-[10px] text-zinc-600 -mt-0.5">Sydney Transit Planner</p>
            </div>
          </div>

          <div className="flex items-center gap-3">
            {/* Online / offline indicator */}
            <div
              className={`flex items-center gap-1.5 text-[10px] font-medium px-2.5 py-1 rounded-full border transition-colors ${
                isOnline
                  ? "text-emerald-400 bg-emerald-950/50 border-emerald-900"
                  : "text-red-400 bg-red-950/50 border-red-900"
              }`}
            >
              {isOnline ? <Wifi size={10} /> : <WifiOff size={10} />}
              {isOnline ? "Live" : "Offline"}
            </div>

            {/* Manual refresh button — visible only when a route is active */}
            {lastUpdated && (
              <button
                onClick={handleManualRefresh}
                disabled={isLoading || !activeQueryRef.current}
                title="Force refresh — bypasses 15s cache window"
                aria-label="Force refresh trip data"
                id="manual-refresh-button"
                className="flex items-center gap-1.5 text-[10px] font-medium
                  px-2.5 py-1 rounded-full border transition-all duration-150
                  border-zinc-700 bg-zinc-900 text-zinc-400
                  hover:border-blue-500 hover:text-blue-400 hover:bg-blue-950/30
                  active:scale-90 disabled:opacity-30 disabled:cursor-not-allowed"
              >
                <RefreshCw
                  size={10}
                  className={isLoading ? "animate-spin" : ""}
                />
                Refresh
              </button>
            )}

            {/* Current Sydney time */}
            <SydneyTime />
          </div>
        </div>
      </header>

      {/* ── Main content ──────────────────────────────────────────────── */}
      <main className="relative z-10 max-w-6xl mx-auto px-4 sm:px-6 py-8">
        <div className="grid grid-cols-1 lg:grid-cols-[340px_1fr] gap-6">
          {/* Left sidebar */}
          <aside className="space-y-4">
            <RoutePlanner
              origin={origin}
              destination={destination}
              onOriginChange={handleOriginChange}
              onDestinationChange={handleDestinationChange}
              onSearch={handleSearch}
              isLoading={isLoading}
            />
            <SavedRoutes
              onSelectRoute={handleSavedRouteSelect}
              currentOrigin={origin}
              currentDestination={destination}
            />

            {/* Stats / info panel */}
            {lastUpdated && (
              <div className="rounded-2xl border border-zinc-800 bg-zinc-900/40 p-4 space-y-2 animate-fade-in">
                <p className="text-[10px] font-semibold text-zinc-500 uppercase tracking-widest">
                  Session Info
                </p>
                <div className="space-y-1.5">
                  <InfoRow label="Last updated">
                    {lastUpdated.toLocaleTimeString("en-AU", {
                      timeZone: "Australia/Sydney",
                      hour: "2-digit",
                      minute: "2-digit",
                      second: "2-digit",
                      hour12: false,
                    })}
                  </InfoRow>
                  <InfoRow label="Data source">
                    {isMockMode ? "Demo / Mock" : "TfNSW Live"}
                  </InfoRow>
                  <InfoRow label="Poll interval">15 seconds</InfoRow>
                  <InfoRow label="Next refresh">{countdown}s</InfoRow>
                </div>
              </div>
            )}
          </aside>

          {/* Right: Connection Matrix */}
          <section>
            <ConnectionMatrix
              journeys={journeys}
              isLoading={isLoading}
              error={error}
              isMockMode={isMockMode}
              lastUpdated={lastUpdated}
              countdown={countdown}
              onLoadEarlier={handleLoadEarlier}
              onLoadLater={handleLoadLater}
            />
          </section>
        </div>
      </main>

      {/* ── Footer ────────────────────────────────────────────────────── */}
      <footer className="relative z-10 border-t border-zinc-800/50 mt-16 py-6">
        <div className="max-w-6xl mx-auto px-4 sm:px-6 flex flex-col sm:flex-row items-center justify-between gap-2">
          <p className="text-xs text-zinc-700">
            HubHop — Powered by{" "}
            <span className="text-zinc-500">Transport for NSW Trip Planner API</span>
          </p>
          <p className="text-xs text-zinc-700">
            Times displayed in{" "}
            <span className="text-zinc-500">Australia/Sydney</span> timezone
          </p>
        </div>
      </footer>
    </div>
  );
}

// ── Sydney Clock ──────────────────────────────────────────────────────────────

function SydneyTime() {
  const [time, setTime] = useState("");

  useEffect(() => {
    const update = () => {
      setTime(
        new Intl.DateTimeFormat("en-AU", {
          timeZone: "Australia/Sydney",
          hour: "2-digit",
          minute: "2-digit",
          second: "2-digit",
          hour12: false,
        }).format(new Date())
      );
    };
    update();
    const t = setInterval(update, 1000);
    return () => clearInterval(t);
  }, []);

  return (
    <div className="text-xs font-mono text-zinc-400 bg-zinc-900 border border-zinc-800 rounded-lg px-2.5 py-1 tabular-nums min-w-[70px] text-center">
      {time || "--:--:--"}
    </div>
  );
}

// ── Info Row helper ───────────────────────────────────────────────────────────

function InfoRow({ label, children }: { label: string; children: React.ReactNode }) {
  return (
    <div className="flex items-center justify-between">
      <span className="text-[10px] text-zinc-600">{label}</span>
      <span className="text-[10px] text-zinc-400 font-medium">{children}</span>
    </div>
  );
}
