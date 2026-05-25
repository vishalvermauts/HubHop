export interface FareResult {
  adult: string;
  concession: string;
  isOffPeak: boolean;
}

// Basic distance matrix (km) between key corridor stations
const DISTANCE_MATRIX: Record<string, Record<string, number>> = {
  "Central Station": {
    "Strathfield Station": 11.8,
    "Lidcombe Station": 16.6,
    "Auburn Station": 18.6,
    "Sefton Station": 22.6,
  },
  "Strathfield Station": {
    "Central Station": 11.8,
    "Lidcombe Station": 4.8,
    "Auburn Station": 6.8,
    "Sefton Station": 11.2,
  },
  "Lidcombe Station": {
    "Central Station": 16.6,
    "Strathfield Station": 4.8,
    "Auburn Station": 2.0,
    "Sefton Station": 6.0,
  },
  "Auburn Station": {
    "Central Station": 18.6,
    "Strathfield Station": 6.8,
    "Lidcombe Station": 2.0,
    "Sefton Station": 8.0,
  },
  "Sefton Station": {
    "Central Station": 22.6,
    "Strathfield Station": 11.2,
    "Lidcombe Station": 6.0,
    "Auburn Station": 8.0,
  }
};

/**
 * Gets the standard Peak adult fare based on distance bands.
 */
function getPeakAdultFare(distanceKm: number): number {
  if (distanceKm <= 10) return 4.33;
  if (distanceKm <= 20) return 5.38;
  if (distanceKm <= 35) return 6.20;
  if (distanceKm <= 65) return 8.28;
  return 10.66;
}

/**
 * Determines if a given departure time falls within the Sydney Trains peak window.
 * Peak: Mon-Thu 06:30-10:00 and 15:00-19:00
 */
function checkIsOffPeak(departureIso: string): boolean {
  if (!departureIso) return true;
  
  const date = new Date(departureIso);
  if (isNaN(date.getTime())) return true;

  const day = date.getDay(); // 0 = Sunday, 1 = Monday, 5 = Friday
  
  // Friday (5), Saturday (6), Sunday (0) are always off-peak in Sydney
  if (day === 0 || day === 5 || day === 6) return true;

  const hours = date.getHours();
  const minutes = date.getMinutes();
  const timeNum = hours + minutes / 60;

  const isMorningPeak = timeNum >= 6.5 && timeNum < 10.0;
  const isAfternoonPeak = timeNum >= 15.0 && timeNum < 19.0;

  return !(isMorningPeak || isAfternoonPeak);
}

/**
 * Calculates the Opal fare based on the origin, destination, and time of departure.
 */
export function calculateOpalFare(originName: string | undefined, destName: string | undefined, departureIso: string): FareResult | null {
  if (!originName || !destName) return null;

  // Sanitize full platform strings down to base station names (e.g., "Auburn Station, Platform 1, Auburn" -> "Auburn Station")
  const cleanOrigin = originName.replace(/,.*$/, "").trim();
  const cleanDest = destName.replace(/,.*$/, "").trim();
  
  // Try to resolve distance, fallback to 15km (Band 2) if stations aren't mapped in the prototype matrix
  const distance = DISTANCE_MATRIX[cleanOrigin]?.[cleanDest] || 15.0;

  let adultFare = getPeakAdultFare(distance);
  const isOffPeak = checkIsOffPeak(departureIso);

  // Apply official 30% off-peak discount
  if (isOffPeak) {
    adultFare = adultFare * 0.7;
  }

  // Concession is strictly 50% of the calculated adult fare
  const concessionFare = adultFare * 0.5;

  return {
    adult: `$${adultFare.toFixed(2)} Adult`,
    concession: `$${concessionFare.toFixed(2)} Conc`,
    isOffPeak
  };
}
