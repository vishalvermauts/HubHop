"use client";

import React from "react";
import { Clock, AlertTriangle, CheckCircle2 } from "lucide-react";

interface DelayPillProps {
  delaySecs: number;
  /** Pre-computed whole-minute delay from getLegDelayMinutes(). When provided,
   *  used directly to avoid double-rounding through sec→min conversion. */
  delayMins?: number;
  isRealtimeControlled?: boolean;
  realtimeStatus?: string[];
}

export function DelayPill({
  delaySecs,
  delayMins: delayMinsProp,
  isRealtimeControlled: _isRealtimeControlled,
  realtimeStatus: _realtimeStatus,
}: DelayPillProps) {
  // ── Resolve the canonical minute-level delay value ─────────────────────────
  // Prefer the pre-computed delayMins prop (from getLegDelayMinutes, which uses
  // Math.round so ≥30s maps to 1 min). Fall back to deriving from raw seconds
  // only when the prop is not supplied (e.g. direct usage outside ConnectionMatrix).
  const mins: number =
    delayMinsProp !== undefined
      ? delayMinsProp
      : Math.round(delaySecs / 60);

  // ── On Time gate ────────────────────────────────────────────────────────────
  // Single source of truth: delayMins === 0.
  // We do NOT check delaySecs here — a 45-second lag rounds to 1 min and must
  // show the amber pill, not silently fall through to 'On Time'.
  // We also do NOT gate on realtimeStatus === 'SCHEDULED' — that label can be
  // stale while the estimated timestamp has already slipped past planned.
  const isOnTime = mins === 0;

  if (isOnTime) {
    return (
      <span className="inline-flex items-center gap-1 rounded-full bg-emerald-950 border border-emerald-700 text-emerald-400 text-[10px] font-semibold px-2 py-0.5 tracking-wide">
        <CheckCircle2 size={10} />
        On Time
      </span>
    );
  }

  const isEarly = mins < 0;
  if (isEarly) {
    return (
      <span className="inline-flex items-center gap-1 rounded-full bg-blue-950 border border-blue-700 text-blue-400 text-[10px] font-semibold px-2 py-0.5 tracking-wide">
        <Clock size={10} />
        {Math.abs(mins)}m Early
      </span>
    );
  }

  const isSerious = mins >= 10;

  return (
    <span
      className={`inline-flex items-center gap-1 rounded-full border text-[10px] font-semibold px-2 py-0.5 tracking-wide ${
        isSerious
          ? "bg-red-950 border-red-700 text-red-400"
          : "bg-amber-950 border-amber-700 text-amber-400"
      }`}
    >
      {isSerious ? <AlertTriangle size={10} /> : <Clock size={10} />}
      {mins}m Delay
    </span>
  );
}
