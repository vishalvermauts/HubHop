"use client";

import React from "react";
import { getLineBadgeStyle } from "@/utils/transit";
import type { Transportation } from "@/types/tfnsw";

interface LegBadgeProps {
  transportation: Transportation | undefined;
  size?: "sm" | "md";
}

export function LegBadge({ transportation, size = "md" }: LegBadgeProps) {
  const style = getLineBadgeStyle(transportation);
  const sizeClass =
    size === "sm"
      ? "text-[10px] px-1.5 py-0.5"
      : "text-xs px-2 py-0.5 font-semibold";

  return (
    <span
      className={`inline-flex items-center rounded-md border ${style.bg} ${style.text} ${style.border} ${sizeClass} tracking-wide font-bold shadow-sm`}
      title={transportation?.name || style.label}
    >
      {style.label}
    </span>
  );
}
