/**
 * OPAL FARE CALCULATOR - Strictly Typed Formula
 * Based on official Transport NSW Open Data (July 2025)
 */

export type TransportMode = 'train' | 'metro' | 'bus' | 'ferry' | 'lightRail';
export type CardType = 'adult' | 'concession' | 'goldSenior';

export interface FareBand {
  band: number;
  range: string;
  peak: number;
  offPeak: number;
}

export interface FareTable {
  bands: FareBand[];
  intermodalDiscount: number;
}

export interface OpalFares {
  effectiveDate: string;
  train: { adult: FareTable; concession: FareTable };
  bus: { adult: FareTable; concession: FareTable };
  lightRail: { adult: FareTable; concession: FareTable };
  ferry: { adult: FareTable; concession: FareTable };
}

// OFFICIAL FARE DATA - Effective 1 July 2025
export const OPAL_FARES: OpalFares = {
  effectiveDate: "2025-07-01",
  train: {
    adult: {
      bands: [
        { band: 1, range: "0-10km", peak: 4.33, offPeak: 3.03 },
        { band: 2, range: "10-20km", peak: 5.38, offPeak: 3.76 },
        { band: 3, range: "20-35km", peak: 6.20, offPeak: 4.34 },
        { band: 4, range: "35-65km", peak: 8.28, offPeak: 5.79 },
        { band: 5, range: "65km+", peak: 10.66, offPeak: 7.46 }
      ],
      intermodalDiscount: 2.00
    },
    concession: {
      bands: [
        { band: 1, range: "0-10km", peak: 2.16, offPeak: 1.51 },
        { band: 2, range: "10-20km", peak: 2.69, offPeak: 1.88 },
        { band: 3, range: "20-35km", peak: 3.10, offPeak: 2.17 },
        { band: 4, range: "35-65km", peak: 4.14, offPeak: 2.89 },
        { band: 5, range: "65km+", peak: 5.33, offPeak: 3.73 }
      ],
      intermodalDiscount: 1.00
    }
  },
  bus: {
    adult: {
      bands: [
        { band: 1, range: "0-3km", peak: 3.30, offPeak: 2.31 },
        { band: 2, range: "3-8km", peak: 4.49, offPeak: 3.14 },
        { band: 3, range: "8km+", peak: 5.77, offPeak: 4.03 }
      ],
      intermodalDiscount: 2.00
    },
    concession: {
      bands: [
        { band: 1, range: "0-3km", peak: 1.65, offPeak: 1.15 },
        { band: 2, range: "3-8km", peak: 2.24, offPeak: 1.56 },
        { band: 3, range: "8km+", peak: 2.88, offPeak: 2.01 }
      ],
      intermodalDiscount: 1.00
    }
  },
  lightRail: {
    adult: {
      bands: [
        { band: 1, range: "0-3km", peak: 3.30, offPeak: 2.31 },
        { band: 2, range: "3-8km", peak: 4.49, offPeak: 3.14 },
        { band: 3, range: "8km+", peak: 5.77, offPeak: 4.03 }
      ],
      intermodalDiscount: 2.00
    },
    concession: {
      bands: [
        { band: 1, range: "0-3km", peak: 1.65, offPeak: 1.15 },
        { band: 2, range: "3-8km", peak: 2.24, offPeak: 1.56 },
        { band: 3, range: "8km+", peak: 2.88, offPeak: 2.01 }
      ],
      intermodalDiscount: 1.00
    }
  },
  ferry: {
    adult: {
      bands: [
        { band: 1, range: "0-9km", peak: 7.14, offPeak: 4.99 },
        { band: 2, range: "9km+", peak: 8.91, offPeak: 6.23 }
      ],
      intermodalDiscount: 2.00
    },
    concession: {
      bands: [
        { band: 1, range: "0-9km", peak: 3.57, offPeak: 2.49 },
        { band: 2, range: "9km+", peak: 4.45, offPeak: 3.11 }
      ],
      intermodalDiscount: 1.00
    }
  }
};

// DAILY CAPS (July 2025)
export const DAILY_CAPS = {
  adult: {
    mondayToThursday: 19.30,
    fridayToSunday: 9.65
  },
  concession: 9.65,
  goldSenior: 2.50
};

// WEEKLY CAPS (July 2025)
export const WEEKLY_CAPS = {
  adult: 50.00,
  concession: 25.00
};

// STATION ACCESS FEES (Airport)
export const STATION_ACCESS_FEES = {
  adult: 17.92,
  concession: 16.03
};

// CBD stations that trigger +3.21km increment
export const CBD_STATIONS = [
  "Central",
  "Wynyard", 
  "Kings Cross",
  "Barangaroo"
];

/**
 * Get distance band for a given mode and distance
 */
export function getDistanceBand(mode: TransportMode, distanceKm: number): number {
  const boundaries: Record<TransportMode, number[]> = {
    train: [10, 20, 35, 65],
    metro: [10, 20, 35, 65],
    bus: [3, 8],
    ferry: [9],
    lightRail: [3, 8]
  };
  
  const limits = boundaries[mode];
  if (!limits) throw new Error(`Unknown transport mode: ${mode}`);
  
  for (let i = 0; i < limits.length; i++) {
    if (distanceKm <= limits[i]) {
      return i + 1;
    }
  }
  return limits.length + 1;
}

/**
 * Determines if a given date falls within the Sydney Trains peak window.
 * Peak: Mon-Thu 06:30-10:00 and 15:00-19:00 (06:00-10:00 for Intercity)
 */
function checkIsOffPeak(date: Date, lineName: string = ""): boolean {
  if (isNaN(date.getTime())) return true;
  
  const day = date.getDay(); // 0 = Sunday, 1 = Monday, 5 = Friday
  if (day === 0 || day === 5 || day === 6) return true; // Weekends and Fridays are always Off-Peak in Sydney
  
  const hours = date.getHours();
  const minutes = date.getMinutes();
  const timeNum = hours + minutes / 60;
  
  const upperLineName = lineName.toUpperCase();
  const isIntercity = ["BMT", "CCN", "SCO", "HUN"].some(line => upperLineName.includes(line));
  const morningPeakStart = isIntercity ? 6.0 : 6.5;

  const isMorningPeak = timeNum >= morningPeakStart && timeNum < 10.0;
  const isAfternoonPeak = timeNum >= 15.0 && timeNum < 19.0;
  
  return !(isMorningPeak || isAfternoonPeak);
}

export interface FareRequest {
  mode: TransportMode;
  distanceKm: number;
  origin: string;
  destination: string;
  tapOnTime: Date;
  cardType?: CardType;
  lineName?: string;
  isPublicHoliday?: boolean;
  isAirportJourney?: boolean;
  transfer?: {
    isIntermodal: boolean;
    withinTimeWindow: boolean;
  } | null;
  accumulatedDailyFare?: number;
  accumulatedWeeklyFare?: number;
}

export interface OpalFareResult {
  baseFare: number;
  chargeableFare: number;
  stationAccessFee: number;
  totalFare: number;
  details: {
    mode: TransportMode;
    origin: string;
    destination: string;
    rawDistance: number;
    adjustedDistance: number;
    cbdIncrementApplied: boolean;
    distanceBand: number;
    peakPeriod: boolean;
    cardType: CardType;
    intermodalDiscount: number;
    dailyCap: number;
    weeklyCap: number;
    dailyCapApplied: boolean;
    weeklyCapApplied: boolean;
  };
}

/**
 * Calculate Opal fare for a single journey
 */
export function calculateOpalFare(params: FareRequest): OpalFareResult {
  const {
    mode,
    distanceKm,
    origin,
    destination,
    cardType = 'adult',
    tapOnTime,
    lineName = '',
    isPublicHoliday = false,
    isAirportJourney = false,
    transfer = null,
    accumulatedDailyFare = 0,
    accumulatedWeeklyFare = 0
  } = params;
  
  // Step 1: Apply CBD increment for train/metro
  let adjustedDistance = distanceKm;
  let cbdIncrementApplied = false;
  
  if (mode === 'train' || mode === 'metro') {
    const isCBD = CBD_STATIONS.some(stn => origin.includes(stn) || destination.includes(stn));
    if (isCBD) {
      adjustedDistance += 3.21;
      cbdIncrementApplied = true;
    }
  }
  
  // Step 2: Determine distance band
  const band = getDistanceBand(mode, adjustedDistance);
  
  // Step 3: Determine if Off-Peak
  const isOffPeak = checkIsOffPeak(tapOnTime, lineName);
  const peakPeriod = !isOffPeak;
  
  // Step 4: Lookup base fare
  const modeKey = mode === 'metro' ? 'train' : mode;
  const cardKey = cardType === 'goldSenior' ? 'concession' : cardType;
  
  // @ts-ignore - the keys are valid based on the logic above
  const fareTable = OPAL_FARES[modeKey][cardKey] as FareTable;
  const bandData = fareTable.bands[band - 1];
  let baseFare = peakPeriod ? bandData.peak : bandData.offPeak;
  
  // Step 5: Apply intermodal transfer discount (if applicable)
  let intermodalDiscount = 0;
  if (transfer && transfer.isIntermodal && transfer.withinTimeWindow) {
    intermodalDiscount = fareTable.intermodalDiscount;
    baseFare = Math.max(0, baseFare - intermodalDiscount);
  }
  
  // Step 6: Apply daily cap (excludes SAF)
  const dayOfWeek = tapOnTime.getDay();
  let dailyCap: number;
  
  if (cardType === 'goldSenior') {
    dailyCap = DAILY_CAPS.goldSenior;
  } else if (cardType === 'concession') {
    dailyCap = DAILY_CAPS.concession;
  } else {
    // Adult: different caps Mon-Thu vs Fri-Sun
    dailyCap = (dayOfWeek >= 1 && dayOfWeek <= 4) 
      ? DAILY_CAPS.adult.mondayToThursday 
      : DAILY_CAPS.adult.fridayToSunday;
  }
  
  const chargeableFare = Math.min(
    baseFare,
    Math.max(0, dailyCap - accumulatedDailyFare)
  );
  
  // Step 7: Add Station Access Fee (if airport journey)
  let stationAccessFee = 0;
  if (isAirportJourney) {
    stationAccessFee = cardType === 'adult' 
      ? STATION_ACCESS_FEES.adult 
      : STATION_ACCESS_FEES.concession;
  }
  
  // Step 8: Apply weekly cap (includes base fare, excludes SAF)
  const weeklyCap = cardType === 'adult' ? WEEKLY_CAPS.adult : WEEKLY_CAPS.concession;
  const remainingWeeklyCap = Math.max(0, weeklyCap - accumulatedWeeklyFare);
  const finalChargeableFare = Math.min(chargeableFare, remainingWeeklyCap);
  
  // Total fare charged to customer
  const totalFare = finalChargeableFare + stationAccessFee;
  
  return {
    baseFare: baseFare,
    chargeableFare: finalChargeableFare,
    stationAccessFee: stationAccessFee,
    totalFare: Math.round(totalFare * 100) / 100,
    details: {
      mode,
      origin,
      destination,
      rawDistance: distanceKm,
      adjustedDistance,
      cbdIncrementApplied,
      distanceBand: band,
      peakPeriod,
      cardType,
      intermodalDiscount,
      dailyCap,
      weeklyCap,
      dailyCapApplied: chargeableFare < baseFare,
      weeklyCapApplied: finalChargeableFare < chargeableFare
    }
  };
}

export const PROTOTYPE_DISTANCE_MATRIX: Record<string, Record<string, number>> = {
  "Central Station": {
    "Redfern Station": 1.3,
    "Strathfield Station": 11.8,
    "Lidcombe Station": 16.6,
    "Auburn Station": 18.6,
    "Sefton Station": 22.6,
  },
  "Redfern Station": {
    "Central Station": 1.3,
    "Strathfield Station": 10.5,
    "Lidcombe Station": 15.3,
    "Auburn Station": 17.3,
    "Sefton Station": 21.3,
  },
  "Strathfield Station": {
    "Central Station": 11.8,
    "Redfern Station": 10.5,
    "Lidcombe Station": 4.8,
    "Auburn Station": 6.8,
    "Sefton Station": 11.2,
  },
  "Lidcombe Station": {
    "Central Station": 16.6,
    "Redfern Station": 15.3,
    "Strathfield Station": 4.8,
    "Auburn Station": 2.0,
    "Sefton Station": 6.0,
  },
  "Auburn Station": {
    "Central Station": 18.6,
    "Redfern Station": 17.3,
    "Strathfield Station": 6.8,
    "Lidcombe Station": 2.0,
    "Sefton Station": 8.0,
  },
  "Sefton Station": {
    "Central Station": 22.6,
    "Redfern Station": 21.3,
    "Strathfield Station": 11.2,
    "Lidcombe Station": 6.0,
    "Auburn Station": 8.0,
  }
};
