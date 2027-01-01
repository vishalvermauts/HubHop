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
 * Computes Easter Sunday (month 1-12, day 1-31) for a Gregorian year.
 */
function getEasterSunday(year: number): { month: number; day: number } {
  const a = year % 19;
  const b = Math.floor(year / 100);
  const c = year % 100;
  const d = Math.floor(b / 4);
  const e = b % 4;
  const f = Math.floor((b + 8) / 25);
  const g = Math.floor((b - f + 1) / 3);
  const h = (19 * a + b - d - g + 15) % 30;
  const i = Math.floor(c / 4);
  const k = c % 4;
  const l = (32 + 2 * e + 2 * i - h - k) % 7;
  const m = Math.floor((a + 11 * h + 22 * l) / 451);
  const month = Math.floor((h + l - 7 * m + 114) / 31);
  const day = ((h + l - 7 * m + 114) % 31) + 1;
  return { month, day };
}

function formatYmd(year: number, month: number, day: number): string {
  return `${year}-${String(month).padStart(2, '0')}-${String(day).padStart(2, '0')}`;
}

function nthWeekdayOfMonth(year: number, month: number, weekday: number, nth: number): number {
  const firstDow = new Date(year, month - 1, 1).getDay();
  const offset = (weekday - firstDow + 7) % 7;
  return 1 + offset + (nth - 1) * 7;
}

/**
 * Determines whether a wall-clock date is a NSW statewide public holiday.
 * Uses local wall-clock getters (getFullYear, getMonth, getDate) to match checkIsOffPeak.
 */
export function isNswPublicHoliday(date: Date): boolean {
  if (isNaN(date.getTime())) return false;
  const year = date.getFullYear();
  const month = date.getMonth() + 1;
  const day = date.getDate();
  const ymd = formatYmd(year, month, day);

  const holidays = new Set<string>();
  const addDate = (d: Date) => {
    holidays.add(formatYmd(d.getFullYear(), d.getMonth() + 1, d.getDate()));
  };
  const addWithWeekendSubstitute = (m: number, d: number) => {
    const base = new Date(year, m - 1, d);
    addDate(base);
    const dow = base.getDay();
    if (dow === 6) {
      addDate(new Date(year, m - 1, d + 2));
    } else if (dow === 0) {
      addDate(new Date(year, m - 1, d + 1));
    }
  };

  // New Year's Day (Jan 1 + additional Mon if weekend)
  addWithWeekendSubstitute(1, 1);
  // Australia Day (Jan 26 + substitute Mon if weekend)
  addWithWeekendSubstitute(1, 26);

  // Easter: Good Friday (-2), Easter Saturday (-1), Easter Sunday (0), Easter Monday (+1)
  const easter = getEasterSunday(year);
  for (const offset of [-2, -1, 0, 1]) {
    addDate(new Date(year, easter.month - 1, easter.day + offset));
  }

  // Anzac Day (Apr 25)
  holidays.add(formatYmd(year, 4, 25));

  // King's Birthday (2nd Monday in June)
  holidays.add(formatYmd(year, 6, nthWeekdayOfMonth(year, 6, 1, 2)));

  // Labour Day (1st Monday in October)
  holidays.add(formatYmd(year, 10, nthWeekdayOfMonth(year, 10, 1, 1)));

  // Christmas Day (Dec 25) & Boxing Day (Dec 26) with NSW substitute/additional weekdays
  const dec25 = new Date(year, 11, 25);
  const dec26 = new Date(year, 11, 26);
  addDate(dec25);
  addDate(dec26);
  if (dec25.getDay() === 6) {
    // Dec 25 Sat -> Mon Dec 27 (Christmas additional) & Dec 26 Sun -> Tue Dec 28 (Boxing Day additional)
    addDate(new Date(year, 11, 27));
    addDate(new Date(year, 11, 28));
  } else if (dec25.getDay() === 0) {
    // Dec 25 Sun -> Mon Dec 26 is Boxing Day, Tue Dec 27 is additional Christmas Day holiday
    addDate(new Date(year, 11, 27));
  } else if (dec26.getDay() === 6) {
    // Dec 25 Fri, Dec 26 Sat -> Mon Dec 28 is additional Boxing Day holiday
    addDate(new Date(year, 11, 28));
  }

  return holidays.has(ymd);
}

const INTERCITY_LINE_TOKENS = [
  "BMT",
  "CCN",
  "SCO",
  "HUN",
  "SHL",
  "BLUE MOUNTAINS",
  "CENTRAL COAST",
  "SOUTH COAST",
  "HUNTER",
  "SOUTHERN HIGHLANDS",
];

/**
 * Determines if a given date falls within the Sydney Trains peak window.
 * Peak: Mon-Thu 06:30-10:00 and 15:00-19:00 (06:00-10:00 for Intercity).
 * Weekends, Fridays, and NSW public holidays are Off-Peak all day.
 */
function checkIsOffPeak(date: Date, lineName: string = "", isPublicHoliday: boolean = false): boolean {
  if (isNaN(date.getTime())) return true;
  if (isPublicHoliday) return true;

  const day = date.getDay(); // 0 = Sunday, 1 = Monday, 5 = Friday
  if (day === 0 || day === 5 || day === 6) return true; // Weekends and Fridays are always Off-Peak in Sydney

  const hours = date.getHours();
  const minutes = date.getMinutes();
  const timeNum = hours + minutes / 60;

  const upperLineName = lineName.toUpperCase();
  const isIntercity = INTERCITY_LINE_TOKENS.some(token => upperLineName.includes(token));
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
    isPublicHoliday,
    isAirportJourney = false,
    transfer = null,
    accumulatedDailyFare = 0,
    accumulatedWeeklyFare = 0
  } = params;
  
  const effectivePublicHoliday = isPublicHoliday ?? isNswPublicHoliday(tapOnTime);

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
  const isOffPeak = checkIsOffPeak(tapOnTime, lineName, effectivePublicHoliday);
  const peakPeriod = !isOffPeak;
  
  // Step 4: Lookup base fare
  const modeKey: keyof Pick<OpalFares, 'train' | 'bus' | 'lightRail' | 'ferry'> =
    mode === 'metro' ? 'train' : mode;
  const cardKey: 'adult' | 'concession' = cardType === 'goldSenior' ? 'concession' : cardType;
  
  const fareTable = OPAL_FARES[modeKey][cardKey];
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
