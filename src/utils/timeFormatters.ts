/**
 * Computes a relative countdown string from the current system clock to the estimated departure.
 * Enforces patterns: "Departs now", "Departs in X min", "Departs in H hour M min".
 */
export function formatTimeRemaining(estimatedTimeIso: string | undefined): string {
  if (!estimatedTimeIso) return "";

  const targetTime = new Date(estimatedTimeIso).getTime();
  if (isNaN(targetTime)) return "";

  const now = new Date().getTime();
  const diffMs = targetTime - now;

  // If the train departed more than 60 seconds ago
  if (diffMs < -60000) {
    const minsAgo = Math.floor(Math.abs(diffMs) / 60000);
    if (minsAgo < 60) {
      return `Left ${minsAgo} min ago`;
    }
    const hoursAgo = Math.floor(minsAgo / 60);
    const remainingMinsAgo = minsAgo % 60;
    const hourString = hoursAgo === 1 ? "1 hour" : `${hoursAgo} hours`;
    
    if (remainingMinsAgo === 0) {
      return `Left ${hourString} ago`;
    }
    return `Left ${hourString} ${remainingMinsAgo} min ago`;
  }

  // If the train leaves in under 60 seconds (or just departed within the last 60 seconds)
  if (diffMs <= 60000) {
    return "Departs now";
  }

  const diffMins = Math.floor(diffMs / 60000);

  // Under 1 hour
  if (diffMins < 60) {
    return `Departs in ${diffMins} min`;
  }

  // 1 hour or more
  const hours = Math.floor(diffMins / 60);
  const remainingMins = diffMins % 60;

  const hourString = hours === 1 ? "1 hour" : `${hours} hours`;
  
  if (remainingMins === 0) {
    return `Departs in ${hourString}`;
  }

  return `Departs in ${hourString} ${remainingMins} min`;
}

/**
 * Helper to format absolute time strings (e.g., "HH:mm") if needed by the UI.
 */
export function formatAbsoluteTime(isoString: string | undefined): string {
  if (!isoString) return "--:--";
  const d = new Date(isoString);
  if (isNaN(d.getTime())) return "--:--";
  
  return d.toLocaleTimeString("en-AU", {
    hour: "2-digit",
    minute: "2-digit",
    hour12: false
  });
}
