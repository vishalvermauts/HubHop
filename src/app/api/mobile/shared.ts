import GtfsRealtimeBindings from "gtfs-realtime-bindings";
import { calculateOpalFare } from "../../../utils/fareCalculator";

export type TransitMode = "train" | "metro" | "bus" | "lightRail" | "ferry";
export type Stop = { id: string; name: string; lat?: number; lon?: number };
export type Call = {
  stop: Stop;
  time?: string;
  line?: string;
  platform?: string;
  arrivalPlatform?: string;
  departurePlatform?: string;
  isTransfer?: boolean;
  transferToLine?: string;
};
export type MobileJourney = {
  id: string; line: string; destination: string; mode: TransitMode;
  calls: Call[]; platform?: string; status: string; departure?: string;
  expected?: string; serviceDate?: string; source?: "sydneytrains" | "buses";
  arrival?: string; durationMinutes?: number;
  fare?: number;
  isPeak?: boolean;
  legs?: Array<{
    mode: TransitMode | "walk" | "other";
    line: string;
    from?: string;
    to?: string;
    departure?: string;
    arrival?: string;
    platform?: string;
    arrivalPlatform?: string;
  }>;
};
export type OccupancyStatus =
  | "empty"
  | "many_seats"
  | "few_seats"
  | "standing_only"
  | "crushed"
  | "full";
export type OccupancySummary = "quiet" | "moderate" | "busy" | "full";
export type MobileVehicle = {
  id: string; tripId: string; mode: "train" | "bus"; lat: number; lon: number;
  observedAt?: number; stopId?: string; stopSequence?: number;
  currentStatus?: string; serviceDate?: string; source?: "sydneytrains" | "buses";
  occupancyStatus?: OccupancyStatus;
  occupancy?: OccupancySummary;
  routeId?: string;
  route?: string;
  label?: string;
};
export type ServiceAlert = {
  id: string;
  title: string;
  subtitle?: string;
  content?: string;
  severity: "high" | "medium" | "low" | "info";
  lines: string[];
  updated?: string;
};

const API = "https://api.transport.nsw.gov.au";
const feeds = ["sydneytrains", "buses"] as const;
type FeedName = (typeof feeds)[number];
type CacheEntry = { value: unknown; expires: number };
const vehicleCache = new Map<string, CacheEntry>();
const pending = new Map<string, Promise<unknown>>();
let alertsCache: { value: ServiceAlert[]; expires: number } | null = null;

const LIVE_WINDOW_MS = 3 * 60 * 60 * 1000;
const PAST_DEPARTURE_GRACE_MS = 2 * 60 * 1000;
const STALE_VEHICLE_MS = 30 * 60 * 1000;
const STALE_ALERT_MS = 180 * 24 * 60 * 60 * 1000;
const MAX_ALERTS = 50;

const TRAIN_ROUTE_PREFIXES: Record<string, string> = {
  WST: "T1",
  NSN: "T1",
  IWL: "T2",
  BNK: "T3",
  ESI: "T4",
  CMB: "T5",
  OLP: "T7",
  APS: "T8",
  NTH: "T9",
  BMT: "BMT",
  CCN: "CCN",
  SCO: "SCO",
  HUN: "HUN",
  SHL: "SHL",
};

const PRIORITY_ALERT_LINE_RE = /^(?:T[1-9]|M1|L[1-4]|F(?:[1-9]|10)|BMT|CCN|SCO)$/i;
const SEVERITY_RANK: Record<ServiceAlert["severity"], number> = {
  high: 0,
  medium: 1,
  low: 2,
  info: 3,
};

const OCCUPANCY_MAP: Record<number, { status: OccupancyStatus; summary: OccupancySummary }> = {
  0: { status: "empty", summary: "quiet" },
  1: { status: "many_seats", summary: "quiet" },
  2: { status: "few_seats", summary: "moderate" },
  3: { status: "standing_only", summary: "busy" },
  4: { status: "crushed", summary: "busy" },
  5: { status: "full", summary: "full" },
  6: { status: "full", summary: "full" },
};

export function apiKey(): string | null {
  const key = process.env.TFNSW_API_KEY?.trim();
  if (!key || /^(YOUR_|PLACEHOLDER$|undefined$|your_actual_tfnsw_open_data_token$)/i.test(key)) return null;
  return key;
}

export function errorResponse(code: string, message: string, status: number) {
  return Response.json({ error: { code, message } }, { status, headers: { "Cache-Control": "no-store" } });
}

async function upstream(url: URL, timeoutMs = 6000): Promise<Response> {
  const key = apiKey();
  if (!key) throw new Error("missing_api_key");
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    return await fetch(url, { headers: { Authorization: `apikey ${key}`, Accept: "application/json, application/octet-stream" }, cache: "no-store", signal: controller.signal });
  } finally { clearTimeout(timer); }
}

export async function tfnswJson(path: string, params: Record<string, string>, timeoutMs?: number): Promise<any> {
  const url = new URL(`${API}${path}`);
  Object.entries(params).forEach(([key, value]) => url.searchParams.set(key, value));
  const response = await upstream(url, timeoutMs);
  if (!response.ok) throw new Error(`upstream_${response.status}`);
  return response.json();
}

function stopFrom(value: any): Stop | null {
  if (!value?.id && !value?.name) return null;
  const stop: Stop = {
    id: String(value.id ?? value.name),
    name: String(value.properties?.STOP_NAME_WITH_PLACE ?? value.properties?.STOP_NAME ?? (value.disassembledName && !String(value.disassembledName).startsWith("undefined") ? value.disassembledName : undefined) ?? value.name ?? value.id),
  };
  if (Array.isArray(value.coord) && value.coord.length >= 2) {
    const lat = Number(value.coord[0]), lon = Number(value.coord[1]);
    if (Number.isFinite(lat) && Number.isFinite(lon)) { stop.lat = lat; stop.lon = lon; }
  }
  return stop;
}
const cleanTime = (value: unknown): string | undefined => typeof value === "string" && value ? value : undefined;

function boardingPlatform(location: any): string | undefined {
  const name = String(location?.name ?? "");
  const label = name.match(/\b(?:platform|stand)\s+([^,]+)(?:,|$)/i)?.[1]?.trim();
  const value = location?.properties?.platform ?? location?.disassembledName;
  return label || (value ? String(value).replace(/^(?:platform|stand)\s+/i, "") : undefined);
}

function isNightRideRoute(transportation: any): boolean {
  const candidates = [
    transportation?.number,
    transportation?.disassembledName,
    transportation?.name,
  ];
  return candidates.some((c) => typeof c === "string" && /^n\d+/i.test(c.trim()));
}

function isWithinLiveWindow(timeIso: string | undefined): boolean {
  if (!timeIso) return false;
  const ms = Date.parse(timeIso);
  if (!Number.isFinite(ms)) return false;
  return ms - Date.now() <= LIVE_WINDOW_MS;
}

function haversineKm(lat1: number, lon1: number, lat2: number, lon2: number): number {
  const earthRadiusKm = 6371;
  const toRad = (deg: number) => (deg * Math.PI) / 180;
  const dLat = toRad(lat2 - lat1);
  const dLon = toRad(lon2 - lon1);
  const a =
    Math.sin(dLat / 2) ** 2 +
    Math.cos(toRad(lat1)) * Math.cos(toRad(lat2)) * Math.sin(dLon / 2) ** 2;
  return 2 * earthRadiusKm * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
}

function journeyDistanceKm(calls: Call[]): number {
  const coords = calls
    .map((c) => c.stop)
    .filter(
      (s): s is Stop & { lat: number; lon: number } =>
        typeof s.lat === "number" && Number.isFinite(s.lat) &&
        typeof s.lon === "number" && Number.isFinite(s.lon),
    );
  if (coords.length < 2) return 15;
  let total = 0;
  for (let i = 1; i < coords.length; i++) {
    total += haversineKm(coords[i - 1].lat, coords[i - 1].lon, coords[i].lat, coords[i].lon);
  }
  return total > 0 ? total : 15;
}

function sydneyWallClockDate(date: Date): Date {
  const parts = new Intl.DateTimeFormat("en-CA", {
    timeZone: "Australia/Sydney",
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hour12: false,
  }).formatToParts(date);
  const v = (type: string) => Number(parts.find((x) => x.type === type)?.value ?? 0);
  const hour = v("hour") === 24 ? 0 : v("hour");
  return new Date(v("year"), v("month") - 1, v("day"), hour, v("minute"), v("second"));
}

export function normalizeTripJourney(journey: any, source: "sydneytrains" | "buses" | undefined): MobileJourney | null {
  const legs = Array.isArray(journey?.legs) ? journey.legs : [];
  const classify = (item: any): TransitMode | "walk" | "other" => {
    if (!item?.transportation || item?.transportation?.product?.class === 99) return "walk";
    if (isNightRideRoute(item.transportation)) return "bus";
    const cls = Number(item?.transportation?.product?.class);
    const text = `${item?.transportation?.product?.name ?? ""} ${item?.transportation?.name ?? ""} ${item?.transportation?.disassembledName ?? ""}`.toLowerCase();
    if (cls === 5 || cls === 6 || /bus|coach|nightride/.test(text)) return "bus";
    if (/metro/.test(text) || cls === 7) return "metro";
    if (/light.?rail|tram/.test(text) || cls === 4) return "lightRail";
    if (/ferry/.test(text) || cls === 9) return "ferry";
    if ([1, 2].includes(cls) || /train|rail/.test(text)) return "train";
    return "other";
  };
  const transit = legs.filter((item: any) => classify(item) !== "walk");
  if (!transit.length) return null;
  const leg = transit[0];
  const primaryClass = classify(leg);
  const mode: TransitMode =
    primaryClass === "walk" || primaryClass === "other" ? "train" : primaryClass;

  const mapCalls: Call[] = [];
  const addCall = (
    stop: Stop | null,
    time: unknown,
    line: string,
    opts: { platform?: string; arrivalPlatform?: string; departurePlatform?: string; isTransfer?: boolean; transferToLine?: string } = {},
  ) => {
    if (!stop) return;
    const t = cleanTime(time);
    const prev = mapCalls.at(-1);
    const sameStop = prev && (
      prev.stop.id === stop.id ||
      prev.stop.name.split(",")[0].trim().toLowerCase() === stop.name.split(",")[0].trim().toLowerCase()
    );
    if (sameStop && prev) {
      if (opts.isTransfer) prev.isTransfer = true;
      if (opts.arrivalPlatform) prev.arrivalPlatform = opts.arrivalPlatform;
      if (opts.departurePlatform) {
        prev.departurePlatform = opts.departurePlatform;
        prev.platform = opts.departurePlatform;
      }
      if (opts.transferToLine) prev.transferToLine = opts.transferToLine;
      if (!prev.platform && opts.platform) prev.platform = opts.platform;
      if (!prev.time && t) prev.time = t;
      return;
    }
    mapCalls.push({
      stop,
      ...(t ? { time: t } : {}),
      line,
      ...(opts.platform ? { platform: opts.platform } : {}),
      ...(opts.arrivalPlatform ? { arrivalPlatform: opts.arrivalPlatform } : {}),
      ...(opts.departurePlatform ? { departurePlatform: opts.departurePlatform } : {}),
      ...(opts.isTransfer ? { isTransfer: true } : {}),
      ...(opts.transferToLine ? { transferToLine: opts.transferToLine } : {}),
    });
  };

  for (let i = 0; i < transit.length; i++) {
    const currentLeg = transit[i];
    const ct = currentLeg.transportation ?? {};
    const legLine = String(ct.number ?? ct.disassembledName ?? ct.name ?? "Transit");
    const nextLeg = transit[i + 1];
    const nextLine = nextLeg
      ? String(nextLeg.transportation?.number ?? nextLeg.transportation?.disassembledName ?? nextLeg.transportation?.name ?? "Transit")
      : undefined;
    const isInterchangeStart = i > 0;
    const isInterchangeEnd = i < transit.length - 1;
    const origPlat = boardingPlatform(currentLeg.origin);
    const destPlat = boardingPlatform(currentLeg.destination);

    addCall(
      stopFrom(currentLeg.origin),
      currentLeg.origin?.departureTimeEstimated ?? currentLeg.origin?.departureTimePlanned,
      legLine,
      {
        platform: origPlat,
        departurePlatform: isInterchangeStart ? origPlat : undefined,
        isTransfer: isInterchangeStart,
        transferToLine: isInterchangeStart ? legLine : undefined,
      },
    );
    for (const point of currentLeg.stopSequence ?? []) {
      addCall(
        stopFrom(point),
        point.departureTimeEstimated ?? point.arrivalTimeEstimated ?? point.departureTimePlanned ?? point.arrivalTimePlanned,
        legLine,
        { platform: boardingPlatform(point) },
      );
    }
    addCall(
      stopFrom(currentLeg.destination),
      currentLeg.destination?.arrivalTimeEstimated ?? currentLeg.destination?.arrivalTimePlanned,
      legLine,
      {
        platform: destPlat,
        arrivalPlatform: isInterchangeEnd ? destPlat : undefined,
        isTransfer: isInterchangeEnd,
        transferToLine: nextLine,
      },
    );
  }

  const first = leg.origin ?? {};
  const t = leg.transportation ?? {};
  const realtimeId = t.properties?.RealtimeTripId;
  const destination = String(legs.at(-1)?.destination?.name ?? t.destination?.name ?? "Unknown destination");
  const arrivalInfo = legs.at(-1)?.destination ?? {};
  const arrival = cleanTime(arrivalInfo.arrivalTimeEstimated ?? arrivalInfo.arrivalTimePlanned);
  const expected = cleanTime(first.departureTimeEstimated);
  const departure = cleanTime(first.departureTimePlanned ?? first.departureTimeEstimated);
  const hasRealtimeSignal =
    Boolean(expected) || (leg.realtimeStatus ?? []).some((s: string) => /real|delay/i.test(s));
  const status = (leg.realtimeStatus ?? []).some((s: string) => /cancel/i.test(s))
    ? "Cancelled"
    : hasRealtimeSignal && isWithinLiveWindow(expected ?? departure)
      ? "Live"
      : "Scheduled";
  const planned = first.departureTimePlanned ? new Date(first.departureTimePlanned) : null;
  const serviceDate = planned && !Number.isNaN(planned.getTime())
    ? nowSydneyParts(planned).date.replace(/^(\d{4})(\d{2})(\d{2})$/, "$1-$2-$3")
    : undefined;
  const resolvedSource: "sydneytrains" | "buses" = source ?? (mode === "bus" ? "buses" : "sydneytrains");
  const lineLabel = String(t.number ?? t.name ?? t.disassembledName ?? "Transit");
  const rawTapOn = expected ?? departure ? new Date(expected ?? departure!) : new Date();
  const tapOnTime = sydneyWallClockDate(Number.isNaN(rawTapOn.getTime()) ? new Date() : rawTapOn);
  const fareMode = mode === "metro" ? "train" : mode;
  const opalFare = calculateOpalFare({
    mode: fareMode,
    distanceKm: journeyDistanceKm(mapCalls),
    origin: mapCalls[0]?.stop.name ?? String(first.name ?? ""),
    destination: mapCalls.at(-1)?.stop.name ?? destination,
    tapOnTime,
    cardType: "adult",
    lineName: lineLabel,
  });
  const result: MobileJourney = {
    id: String(realtimeId ?? `${t.id ?? t.number ?? t.name ?? "service"}-${departure ?? "unknown"}`),
    line: lineLabel, destination, mode,
    calls: mapCalls, status, ...(departure ? { departure } : {}), ...(expected ? { expected } : {}),
    ...(arrival ? { arrival } : {}),
    ...(Number.isFinite(Date.parse(departure ?? "")) && Number.isFinite(Date.parse(arrival ?? "")) ? { durationMinutes: Math.max(0, Math.round((Date.parse(arrival!) - Date.parse(departure!)) / 60_000)) } : {}),
    fare: Math.round(opalFare.totalFare * 100) / 100,
    isPeak: opalFare.details.peakPeriod,
    legs: legs.map((item: any) => ({
      mode: classify(item),
      line: String(item.transportation?.number ?? item.transportation?.name ?? item.transportation?.disassembledName ?? classify(item)),
      ...(item.origin?.name ? { from: String(item.origin.name) } : {}),
      ...(item.destination?.name ? { to: String(item.destination.name) } : {}),
      ...(cleanTime(item.origin?.departureTimeEstimated ?? item.origin?.departureTimePlanned) ? { departure: cleanTime(item.origin?.departureTimeEstimated ?? item.origin?.departureTimePlanned) } : {}),
      ...(cleanTime(item.destination?.arrivalTimeEstimated ?? item.destination?.arrivalTimePlanned) ? { arrival: cleanTime(item.destination?.arrivalTimeEstimated ?? item.destination?.arrivalTimePlanned) } : {}),
      ...(boardingPlatform(item.origin) ? { platform: boardingPlatform(item.origin) } : {}),
      ...(boardingPlatform(item.destination) ? { arrivalPlatform: boardingPlatform(item.destination) } : {}),
    })),
    ...(serviceDate ? { serviceDate } : {}),
    source: resolvedSource,
  };
  const platform = boardingPlatform(first);
  if (platform) result.platform = platform;
  return result;
}

function nowSydneyParts(date: Date) {
  const p = new Intl.DateTimeFormat("en-CA", { timeZone: "Australia/Sydney", year: "numeric", month: "2-digit", day: "2-digit", hour: "2-digit", minute: "2-digit", hour12: false }).formatToParts(date);
  const v = (type: string) => p.find(x => x.type === type)?.value ?? "00";
  return { date: `${v("year")}${v("month")}${v("day")}`, time: `${v("hour") === "24" ? "00" : v("hour")}${v("minute")}` };
}
export function asTfDate(value: string): string | null {
  const validCalendarDate = (year: number, month: number, day: number) => {
    const date = new Date(Date.UTC(year, month - 1, day));
    return date.getUTCFullYear() === year && date.getUTCMonth() === month - 1 && date.getUTCDate() === day;
  };
  const isoDate = /^(\d{4})-(\d{2})-(\d{2})$/;
  const compactDate = /^(\d{4})(\d{2})(\d{2})$/;
  const isoMatch = value.match(isoDate);
  if (isoMatch) return validCalendarDate(Number(isoMatch[1]), Number(isoMatch[2]), Number(isoMatch[3])) ? value.replaceAll("-", "") : null;
  const compactMatch = value.match(compactDate);
  if (compactMatch) return validCalendarDate(Number(compactMatch[1]), Number(compactMatch[2]), Number(compactMatch[3])) ? value : null;
  // Date.parse normalizes some impossible ISO dates (for example, February 30).
  // Reject those before parsing timestamps or other supported date inputs.
  const isoPrefix = value.match(/^(\d{4})-(\d{2})-(\d{2})(?:$|T)/);
  if (isoPrefix && !validCalendarDate(Number(isoPrefix[1]), Number(isoPrefix[2]), Number(isoPrefix[3]))) return null;
  const parsed = new Date(value);
  return Number.isNaN(parsed.getTime()) ? null : nowSydneyParts(parsed).date;
}

export async function tripJourneys(from: string, to: string, date?: string, time?: string, arriveBy = false, count = 8) {
  const now = new Date();
  const nowMs = now.getTime();
  const when = time ? new Date(time) : now;
  const part = Number.isNaN(when.getTime()) ? nowSydneyParts(now) : nowSydneyParts(when);
  const dateParam = date ? asTfDate(date) : part.date;
  if (!dateParam) throw new Error("invalid_date");
  const timeParam = /^\d{2}:\d{2}$/.test(time ?? "") ? (time as string).replace(":", "") : part.time;
  const data = await tfnswJson("/v1/tp/trip", {
    outputFormat: "rapidJSON", coordOutputFormat: "EPSG:4326", version: "10.2.1.42",
    type_origin: "any", name_origin: from, type_destination: "any", name_destination: to,
    calcNumberOfTrips: String(Math.max(1, Math.min(12, count))), excludedModes: "11",
    depArrMacro: arriveBy ? "arr" : "dep", itdDate: dateParam, itdTime: timeParam,
  });
  const normalized = (data.journeys ?? []).map((j: any) => normalizeTripJourney(j, undefined)).filter(Boolean) as MobileJourney[];

  // Determine whether the caller explicitly asked for a past date/time
  const todaySydney = nowSydneyParts(now).date;
  const explicitPastTime = Boolean(
    (date && dateParam < todaySydney) ||
    (time && !/^\d{2}:\d{2}$/.test(time) && Number.isFinite(Date.parse(time)) && Date.parse(time) < nowMs - PAST_DEPARTURE_GRACE_MS) ||
    (time && /^\d{2}:\d{2}$/.test(time) && dateParam === todaySydney && timeParam < nowSydneyParts(new Date(nowMs - PAST_DEPARTURE_GRACE_MS)).time),
  );

  const unique = new Map<string, MobileJourney>();
  for (const item of normalized) {
    if (!arriveBy && !explicitPastTime) {
      const depMs = Date.parse(item.expected ?? item.departure ?? "");
      if (Number.isFinite(depMs) && depMs < nowMs - PAST_DEPARTURE_GRACE_MS) continue;
    }
    const key = [item.source, item.id, item.serviceDate, item.departure, item.arrival, item.legs?.map(part => `${part.mode}:${part.line}`).join(">")].join("|");
    if (!unique.has(key)) unique.set(key, item);
  }
  return [...unique.values()].sort((a, b) => {
    if (arriveBy) {
      const aTime = Date.parse(a.departure ?? ""), bTime = Date.parse(b.departure ?? "");
      return (Number.isFinite(bTime) ? bTime : -Infinity) - (Number.isFinite(aTime) ? aTime : -Infinity);
    }
    const aTime = Date.parse(a.arrival ?? a.departure ?? ""), bTime = Date.parse(b.arrival ?? b.departure ?? "");
    return (Number.isFinite(aTime) ? aTime : Infinity) - (Number.isFinite(bTime) ? bTime : Infinity);
  });
}

export async function departuresAt(station: string, date?: string, time?: string, limit = 30) {
  const now = new Date();
  const part = nowSydneyParts(now);
  const dateParam = date ? asTfDate(date) : part.date;
  if (!dateParam) throw new Error("invalid_date");
  const timeParam = /^\d{2}:\d{2}$/.test(time ?? "") ? (time as string).replace(":", "") : part.time;
  const data = await tfnswJson("/v1/tp/departure_mon", {
    outputFormat: "rapidJSON", coordOutputFormat: "EPSG:4326", version: "10.2.1.42",
    mode: "direct", type_dm: "stop", name_dm: station, depArrMacro: "dep",
    itdDate: dateParam, itdTime: timeParam, limit: String(Math.max(1, Math.min(150, limit))), TfNSWDM: "true",
  });
  const journeys = (data.stopEvents ?? []).map((event: any) => {
    const stop = stopFrom(event.location ?? event.stopLocation ?? { id: station, name: station });
    const dest = event.transportation?.destination?.name ?? event.destination?.name ?? "Unknown destination";
    const row = { legs: [{ origin: { ...stop, name: event.location?.name ?? event.stopLocation?.name ?? stop?.name, departureTimePlanned: event.departureTimePlanned, departureTimeEstimated: event.departureTimeEstimated, disassembledName: event.platformName }, destination: { name: dest }, transportation: event.transportation, realtimeStatus: event.realtimeStatus }] };
    return normalizeTripJourney(row, undefined);
  }).filter(Boolean) as MobileJourney[];
  return { station: stopFrom(data.locations?.[0]) ?? { id: station, name: station }, journeys };
}

function isStationOrHub(stop: Stop): boolean {
  const n = stop.name.toLowerCase();
  const isStreetBusStop = /\b(opp|near|at|before|after)\b/.test(n) || /^g\d+/i.test(stop.id);
  if (isStreetBusStop) return false;
  return /\b(station|wharf|interchange|light rail)\b/.test(n) || /^(2\d{5}|1010\d+)$/.test(stop.id);
}

function haversineMeters(lat1: number, lon1: number, lat2: number, lon2: number): number {
  const R = 6_371_000;
  const toRad = (deg: number) => (deg * Math.PI) / 180;
  const dLat = toRad(lat2 - lat1);
  const dLon = toRad(lon2 - lon1);
  const a =
    Math.sin(dLat / 2) * Math.sin(dLat / 2) +
    Math.cos(toRad(lat1)) * Math.cos(toRad(lat2)) * Math.sin(dLon / 2) * Math.sin(dLon / 2);
  return 2 * R * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
}

export async function nearbyStops(lat: number, lon: number, radiusMeters = 2500, limit = 80): Promise<Stop[]> {
  const data = await tfnswJson("/v1/tp/coord", {
    outputFormat: "rapidJSON", coordOutputFormat: "EPSG:4326",
    coord: `${lon}:${lat}:EPSG:4326`, inclFilter: "1", type_1: "STOP",
    radius_1: String(radiusMeters), max: String(limit),
  });
  const stops = (data.locations ?? [])
    .map(stopFrom)
    .filter((stop: Stop | null): stop is Stop => Boolean(stop?.lat !== undefined && stop.lon !== undefined));
  const seen = new Set<string>();
  const unique = stops.filter((stop: Stop) => {
    if (seen.has(stop.id)) return false;
    seen.add(stop.id);
    return true;
  });
  const byDistance = (a: Stop, b: Stop) =>
    haversineMeters(lat, lon, a.lat!, a.lon!) - haversineMeters(lat, lon, b.lat!, b.lon!);
  const stations = unique.filter(isStationOrHub).sort(byDistance).slice(0, 4);
  const buses = unique.filter((s: Stop) => !isStationOrHub(s)).sort(byDistance).slice(0, 2);
  return stations.length > 0 ? [...stations, ...buses] : unique.sort(byDistance).slice(0, 5);
}

async function feedSnapshot(feed: FeedName, type: "vehiclepos" | "realtime") {
  const cacheKey = `${feed}:${type}`;
  const cached = vehicleCache.get(cacheKey);
  if (cached && cached.expires > Date.now()) return cached.value as any;
  const active = pending.get(cacheKey);
  if (active) return active as Promise<any>;
  const task = (async () => {
    const version = feed === "buses" ? "v1" : "v2";
    const url = new URL(`${API}/${version}/gtfs/${type}/${feed}`);
    const response = await upstream(url, 8000);
    if (!response.ok) throw new Error(`upstream_${response.status}`);
    const bytes = Buffer.from(await response.arrayBuffer());
    const decoded = GtfsRealtimeBindings.transit_realtime.FeedMessage.decode(bytes);
    const entities = decoded.entity ?? [];
    const fetchedAt = Date.now();
    const result = { entities, fetchedAt };
    vehicleCache.set(cacheKey, { value: result, expires: fetchedAt + 15_000 });
    return result;
  })();
  pending.set(cacheKey, task);
  try { return await task; } finally { pending.delete(cacheKey); }
}

function cleanTrainRoute(raw?: string): string | undefined {
  if (!raw) return undefined;
  const trimmed = raw.trim().toUpperCase();
  if (!trimmed || trimmed.startsWith("RTTA_")) return undefined;
  const prefix = trimmed.split("_")[0];
  return TRAIN_ROUTE_PREFIXES[prefix];
}

function cleanRouteName(rawRouteId: string, feed: FeedName): string | undefined {
  if (feed === "sydneytrains") return cleanTrainRoute(rawRouteId);
  if (feed === "buses" && rawRouteId.includes("_")) {
    const after = rawRouteId.split("_").slice(1).join("_").trim();
    if (after) return after;
  }
  return rawRouteId;
}

export async function liveVehicles(mode?: "train" | "bus", requestedTripId?: string) {
  const requestedFeeds = mode === "bus" ? ["buses"] as const : mode === "train" ? ["sydneytrains"] as const : feeds;
  const snapshots = await Promise.allSettled(requestedFeeds.map(feed => feedSnapshot(feed, "vehiclepos")));
  const vehicles: MobileVehicle[] = [];
  const errors: string[] = [];
  snapshots.forEach((result, index) => {
    if (result.status === "rejected") { errors.push(requestedFeeds[index]); return; }
    const feed = requestedFeeds[index];
    for (const entity of result.value.entities) {
      const v = entity.vehicle;
      const pos = v?.position;
      if (!v || !pos || !Number.isFinite(pos.latitude) || !Number.isFinite(pos.longitude)) continue;
      const tripId = v.trip?.tripId;
      if (!tripId) continue;
      const vehicle: MobileVehicle = {
        id: String(v.vehicle?.id ?? entity.id ?? tripId), tripId: String(tripId),
        mode: feed === "buses" ? "bus" : "train", lat: Number(pos.latitude), lon: Number(pos.longitude), source: feed,
      };
      const timestamp = v.timestamp?.toNumber?.() ?? Number(v.timestamp);
      if (Number.isFinite(timestamp) && timestamp > 0) vehicle.observedAt = timestamp * 1000;
      if (v.stopId) vehicle.stopId = String(v.stopId);
      if (Number.isInteger(v.currentStopSequence)) vehicle.stopSequence = Number(v.currentStopSequence);
      const stopStatus = ["INCOMING_AT", "STOPPED_AT", "IN_TRANSIT_TO"][Number(v.currentStatus)];
      if (Object.hasOwn(v, "currentStatus") && stopStatus) vehicle.currentStatus = stopStatus;
      if (v.trip?.startDate && /^\d{8}$/.test(v.trip.startDate)) vehicle.serviceDate = `${v.trip.startDate.slice(0, 4)}-${v.trip.startDate.slice(4, 6)}-${v.trip.startDate.slice(6)}`;

      // Occupancy status (GTFS-Realtime OccupancyStatus enum 0..6)
      if (v.occupancyStatus !== undefined && v.occupancyStatus !== null) {
        const occNum = Number(v.occupancyStatus);
        const mapped = OCCUPANCY_MAP[occNum];
        if (mapped) {
          vehicle.occupancyStatus = mapped.status;
          vehicle.occupancy = mapped.summary;
        }
      }

      // Route ID and cleaned route display name
      const rawRouteId = typeof v.trip?.routeId === "string" ? v.trip.routeId.trim() : "";
      if (rawRouteId && !/^RTTA_/i.test(rawRouteId)) {
        vehicle.routeId = rawRouteId;
        const cleanedRoute = cleanRouteName(rawRouteId, feed);
        if (cleanedRoute) vehicle.route = cleanedRoute;
      }

      // Vehicle label (e.g. fleet/set label if non-empty)
      const rawLabel = typeof v.vehicle?.label === "string" ? v.vehicle.label.trim() : "";
      if (rawLabel) vehicle.label = rawLabel;

      if (!requestedTripId || vehicle.tripId === requestedTripId) vehicles.push(vehicle);
    }
  });
  if (errors.length === requestedFeeds.length) throw new Error("vehicle_feeds_unavailable");
  const nowMs = Date.now();
  const trainVehicles = vehicles.filter((v) => v.source === "sydneytrains");
  const freshTrains = trainVehicles.filter(
    (v) => typeof v.observedAt === "number" && nowMs - v.observedAt <= STALE_VEHICLE_MS,
  );
  const nonTrainVehicles = vehicles.filter((v) => v.source !== "sydneytrains");
  const sortedVehicles = (
    freshTrains.length > 0 ? [...freshTrains, ...nonTrainVehicles] : [...trainVehicles, ...nonTrainVehicles]
  ).sort((a, b) => (b.observedAt ?? 0) - (a.observedAt ?? 0));
  return { vehicles: sortedVehicles, fetchedAt: nowMs, ...(errors.length ? { unavailableFeeds: errors } : {}) };
}

export async function exactTripUpdates(feed: FeedName, tripIds: string[]) {
  if (!tripIds.length) return new Map<string, any>();
  const snapshot = await feedSnapshot(feed, "realtime");
  const wanted = new Set(tripIds);
  const found = new Map<string, any>();
  for (const entity of snapshot.entities) {
    const update = entity.tripUpdate;
    const id = update?.trip?.tripId;
    if (id && wanted.has(id)) found.set(id, update);
  }
  return found;
}

export async function applyExactTripUpdates(journeys: MobileJourney[]) {
  const feedGroups = new Map<FeedName, MobileJourney[]>();
  for (const journey of journeys) {
    const feed = journey.source ?? (journey.mode === "bus" ? "buses" : "sydneytrains");
    feedGroups.set(feed, [...(feedGroups.get(feed) ?? []), journey]);
  }
  const outcomes = await Promise.allSettled([...feedGroups].map(async ([feed, group]) => ({
    feed, updates: await exactTripUpdates(feed, group.map(item => item.id)),
  })));
  const byFeedAndId = new Map<string, any>();
  outcomes.forEach(result => {
    if (result.status === "fulfilled") result.value.updates.forEach((update, id) => byFeedAndId.set(`${result.value.feed}\u0000${id}`, update));
  });
  return journeys.map(journey => {
    const feed = journey.source ?? (journey.mode === "bus" ? "buses" : "sydneytrains");
    const update = byFeedAndId.get(`${feed}\u0000${journey.id}`);
    if (!update) return journey;
    const relationship = String(update.trip?.scheduleRelationship ?? "").toUpperCase();
    const isCancelled = relationship.includes("CANCEL");
    const next: MobileJourney = {
      ...journey,
      status: isCancelled
        ? "Cancelled"
        : isWithinLiveWindow(journey.expected ?? journey.departure)
          ? "Live"
          : journey.status,
    };
    if (isCancelled) return next;
    const stopTimes = update.stopTimeUpdate ?? [];
    next.calls = journey.calls.map(call => {
      const exactStop = stopTimes.find((value: any) => value.stopId && value.stopId === call.stop.id);
      if (!exactStop) return call;
      const event = exactStop.departure ?? exactStop.arrival;
      const stamp = event?.time?.toNumber?.() ?? Number(event?.time);
      if (Number.isFinite(stamp) && stamp > 0) return { ...call, time: new Date(stamp * 1000).toISOString() };
      const delay = event?.delay;
      const planned = call.time ? Date.parse(call.time) : NaN;
      if (Number.isFinite(delay) && Number.isFinite(planned)) return { ...call, time: new Date(planned + Number(delay) * 1000).toISOString() };
      return call;
    });
    next.expected = next.calls[0]?.time ?? journey.expected;
    if (isWithinLiveWindow(next.expected ?? next.departure)) next.status = "Live";
    return next;
  });
}

function stripHtml(value: unknown): string | undefined {
  if (typeof value !== "string") return undefined;
  const cleaned = value
    .replace(/<br\s*\/?>/gi, "\n")
    .replace(/<[^>]+>/g, " ")
    .replace(/&nbsp;/gi, " ")
    .replace(/&amp;/gi, "&")
    .replace(/&lt;/gi, "<")
    .replace(/&gt;/gi, ">")
    .replace(/&quot;/gi, '"')
    .replace(/&#39;/gi, "'")
    .replace(/[ \t]+/g, " ")
    .replace(/\n{3,}/g, "\n\n")
    .trim();
  return cleaned || undefined;
}

function normalizeAlertSeverity(priority: unknown): ServiceAlert["severity"] {
  const p = String(priority ?? "").toLowerCase();
  if (/very.?high|high|critical|severe/.test(p)) return "high";
  if (/normal|medium|moderate/.test(p)) return "medium";
  if (/low/.test(p)) return "low";
  return "info";
}

function isValidAlertLineToken(label: string): boolean {
  if (!label || label === "0") return false;
  if (label.includes("/")) return false;
  if (/\d{7,}/.test(label)) return false;
  return true;
}

function extractAlertLines(info: any): string[] {
  const affectedLines = Array.isArray(info?.affected?.lines) ? info.affected.lines : [];
  const seen = new Set<string>();
  const lines: string[] = [];
  for (const item of affectedLines) {
    const label = String(item?.number ?? item?.disassembledName ?? item?.name ?? "").trim();
    if (!isValidAlertLineToken(label) || seen.has(label.toUpperCase())) continue;
    seen.add(label.toUpperCase());
    lines.push(label);
  }
  return lines;
}

function alertPriorityTier(alert: ServiceAlert): number {
  if (alert.lines.some((l) => PRIORITY_ALERT_LINE_RE.test(l))) return 0;
  if (alert.severity === "high") return 1;
  return 2;
}

export async function serviceAlerts(lineFilter?: string): Promise<ServiceAlert[]> {
  let alerts: ServiceAlert[];
  if (alertsCache && alertsCache.expires > Date.now()) {
    alerts = alertsCache.value;
  } else {
    try {
      const data = await tfnswJson(
        "/v1/tp/add_info",
        {
          outputFormat: "rapidJSON",
          version: "10.2.1.42",
          filterPublicationStatus: "current",
        },
        7000,
      );
      const rawItems = Array.isArray(data?.infos?.current) ? data.infos.current : [];
      const nowMs = Date.now();
      const seenIds = new Set<string>();
      const seenContent = new Set<string>();
      const cleaned: ServiceAlert[] = [];

      for (let index = 0; index < rawItems.length; index++) {
        const info = rawItems[index];
        const updated =
          cleanTime(info?.timestamps?.lastModification) ??
          cleanTime(info?.timestamps?.creation);
        if (updated) {
          const updatedMs = Date.parse(updated);
          if (Number.isFinite(updatedMs) && nowMs - updatedMs > STALE_ALERT_MS) continue;
        }
        const title =
          stripHtml(info?.title) ??
          stripHtml(info?.subtitle) ??
          "Service Alert";
        const subtitle = stripHtml(info?.subtitle);
        const content = stripHtml(info?.content);
        const id = String(info?.id ?? info?.url ?? `alert-${index}`);
        const contentKey = `${title.toLowerCase()}|${(subtitle ?? "").toLowerCase()}`;
        if (seenIds.has(id) || seenContent.has(contentKey)) continue;
        seenIds.add(id);
        seenContent.add(contentKey);

        cleaned.push({
          id,
          title,
          ...(subtitle && subtitle !== title ? { subtitle } : {}),
          ...(content ? { content } : {}),
          severity: normalizeAlertSeverity(info?.priority),
          lines: extractAlertLines(info),
          ...(updated ? { updated } : {}),
        });
      }

      cleaned.sort((a, b) => {
        const tierDiff = alertPriorityTier(a) - alertPriorityTier(b);
        if (tierDiff !== 0) return tierDiff;
        const sevDiff = SEVERITY_RANK[a.severity] - SEVERITY_RANK[b.severity];
        if (sevDiff !== 0) return sevDiff;
        const aTime = a.updated ? Date.parse(a.updated) : 0;
        const bTime = b.updated ? Date.parse(b.updated) : 0;
        return (Number.isFinite(bTime) ? bTime : 0) - (Number.isFinite(aTime) ? aTime : 0);
      });

      alerts = cleaned;
      alertsCache = { value: alerts, expires: Date.now() + 60_000 };
    } catch {
      return [];
    }
  }

  const trimmed = lineFilter?.trim();
  if (!trimmed) return alerts.slice(0, MAX_ALERTS);
  const target = trimmed.toUpperCase();
  return alerts
    .filter((alert) => {
      if (alert.lines.some((l) => l.toUpperCase() === target)) return true;
      const text = `${alert.title} ${alert.subtitle ?? ""}`.toUpperCase();
      return new RegExp(`\\b${target.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}\\b`).test(text);
    })
    .slice(0, MAX_ALERTS);
}
