export interface TransitStyle {
  background: string;
  text: string;
  displayName: string;
}

const TFNSW_COLORS: Record<string, TransitStyle> = {
  // Sydney Metro
  M1: { background: "#168388", text: "#FFFFFF", displayName: "M1" },
  
  // Sydney Trains
  T1: { background: "#F99D1C", text: "#000000", displayName: "T1" },
  T2: { background: "#0098CD", text: "#FFFFFF", displayName: "T2" },
  T3: { background: "#F37021", text: "#FFFFFF", displayName: "T3" },
  T4: { background: "#005AA3", text: "#FFFFFF", displayName: "T4" },
  T5: { background: "#C4258F", text: "#FFFFFF", displayName: "T5" },
  T6: { background: "#7C3E21", text: "#FFFFFF", displayName: "T6" },
  T7: { background: "#6F818E", text: "#FFFFFF", displayName: "T7" },
  T8: { background: "#00954C", text: "#FFFFFF", displayName: "T8" },
  T9: { background: "#D11F2F", text: "#FFFFFF", displayName: "T9" },
  
  // Intercity Trains
  BMT: { background: "#F99D1C", text: "#000000", displayName: "BMT" },
  CCN: { background: "#D11F2F", text: "#FFFFFF", displayName: "CCN" },
  HUN: { background: "#833134", text: "#FFFFFF", displayName: "HUN" },
  SCO: { background: "#005AA3", text: "#FFFFFF", displayName: "SCO" },
  SHL: { background: "#00954C", text: "#FFFFFF", displayName: "SHL" },
  
  // Regional Trains and Coaches
  TRAINS: { background: "#F6891F", text: "#000000", displayName: "TRAINS" },
  COACHES: { background: "#732A82", text: "#FFFFFF", displayName: "COACHES" },
  
  // Sydney Ferries
  F1: { background: "#00774B", text: "#FFFFFF", displayName: "F1" },
  F2: { background: "#144734", text: "#FFFFFF", displayName: "F2" },
  F3: { background: "#648C3C", text: "#FFFFFF", displayName: "F3" },
  F4: { background: "#BFD730", text: "#000000", displayName: "F4" },
  F5: { background: "#286142", text: "#FFFFFF", displayName: "F5" },
  F6: { background: "#00AB51", text: "#000000", displayName: "F6" },
  F7: { background: "#00B189", text: "#000000", displayName: "F7" },
  F8: { background: "#55622B", text: "#FFFFFF", displayName: "F8" },
  F9: { background: "#65B32E", text: "#000000", displayName: "F9" },
  F10: { background: "#5AB031", text: "#FFFFFF", displayName: "F10" },
  
  // Newcastle Ferries
  STKN: { background: "#5AB031", text: "#FFFFFF", displayName: "STKN" },
  
  // Sydney Light Rail
  L1: { background: "#BE1622", text: "#FFFFFF", displayName: "L1" },
  L2: { background: "#DD1E25", text: "#FFFFFF", displayName: "L2" },
  L3: { background: "#781140", text: "#FFFFFF", displayName: "L3" },
  L4: { background: "#BB2043", text: "#FFFFFF", displayName: "L4" },
  NLR: { background: "#EE343F", text: "#FFFFFF", displayName: "NLR" }
};

const FALLBACK_STYLES = {
  BUS: { background: "#00B5EF", text: "#FFFFFF", displayName: "Bus" },
  NIGHT_BUS: { background: "#000000", text: "#FFFFFF", displayName: "NightBus" },
  FERRY: { background: "#58A618", text: "#FFFFFF", displayName: "Ferry" },
  LIGHT_RAIL: { background: "#E31937", text: "#FFFFFF", displayName: "Light Rail" },
  DEFAULT_TRAIN: { background: "#E8602F", text: "#FFFFFF", displayName: "Train" },
  UNKNOWN: { background: "#4B5563", text: "#FFFFFF", displayName: "Transit" } // Tailwind gray-600
};

/**
 * Resolves the precise UI styling and display name for a TfNSW route.
 * @param number The service number/id (e.g., "T1", "M1", "920", "N50").
 * @param productClass The numeric product class mapping to the mode of transport.
 * @param nameFallback An optional fallback name if the number is completely missing (e.g., "Intercity Train").
 */
export function getRouteStyle(number: string | undefined, productClass?: number, nameFallback?: string): TransitStyle {
  const normalizedNumber = number ? number.trim().toUpperCase() : "";
  const fallbackLabel = normalizedNumber || nameFallback || "Transit";

  // 1. Check exact match in official palette (T1, M1, etc.)
  if (normalizedNumber && TFNSW_COLORS[normalizedNumber]) {
    return TFNSW_COLORS[normalizedNumber];
  }

  // 2. Resolve Night Buses (usually start with N, e.g., N50, N81)
  if (normalizedNumber.startsWith("N") && !isNaN(parseInt(normalizedNumber.charAt(1)))) {
    return { ...FALLBACK_STYLES.NIGHT_BUS, displayName: normalizedNumber };
  }

  // 3. Fallbacks based on TfNSW Product Class codes
  // Class 1: Train, 2: Metro, 4: Light Rail, 5: Bus, 9: Ferry
  if (productClass !== undefined) {
    switch (productClass) {
      case 1:
        return { ...FALLBACK_STYLES.DEFAULT_TRAIN, displayName: fallbackLabel !== "Transit" ? fallbackLabel : "Train" };
      case 2:
        return { ...TFNSW_COLORS.M1, displayName: fallbackLabel !== "Transit" ? fallbackLabel : "Metro" };
      case 4:
        return { ...FALLBACK_STYLES.LIGHT_RAIL, displayName: fallbackLabel !== "Transit" ? fallbackLabel : "Light Rail" };
      case 5:
        return { ...FALLBACK_STYLES.BUS, displayName: fallbackLabel !== "Transit" ? fallbackLabel : "Bus" };
      case 9:
        return { ...FALLBACK_STYLES.FERRY, displayName: fallbackLabel !== "Transit" ? fallbackLabel : "Ferry" };
    }
  }

  // 4. Ultimate fallback if everything is missing
  return { ...FALLBACK_STYLES.UNKNOWN, displayName: fallbackLabel };
}
