"use client";

import React from "react";
import { getRouteStyle } from "@/utils/transitStyles";
import type { Transportation } from "@/types/tfnsw";

interface LegBadgeProps {
  transportation: Transportation | undefined;
  size?: "sm" | "md";
}

export function LegBadge({ transportation, size = "md" }: LegBadgeProps) {
  const routeStyle = getRouteStyle(
    transportation?.disassembledName || transportation?.number, 
    transportation?.product?.class,
    transportation?.name
  );
  const sizeClass =
    size === "sm"
      ? "text-[10px] px-1.5 py-0.5"
      : "text-xs px-2 py-0.5 font-semibold";

  return (
    <span
      className={`inline-flex items-center rounded-md border border-zinc-700/50 ${sizeClass} tracking-wide font-bold shadow-sm`}
      style={{ backgroundColor: routeStyle.background, color: routeStyle.text }}
      title={transportation?.name || routeStyle.displayName}
    >
      {routeStyle.displayName}
    </span>
  );
}
