import GtfsRealtimeBindings from "gtfs-realtime-bindings";
import { calculateOpalFare } from "../../../utils/fareCalculator";

export type TransitMode = "train" | "metro" | "bus" | "lightRail" | "ferry";
export type Stop = {
  id: string;
  name: string;
  lat?: number;
  lon?: number;
  mode?: TransitMode;
  modes?: TransitMode[];
  distanceMeters?: number;
  isHub?: boolean;
};
export type Call = {
  stop: Stop;
  time?: string;
  line?: string;
  mode?: TransitMode;
  platform?: string;
  arrivalPlatform?: string;
  departurePlatform?: string;
  isTransfer?: boolean;
  transferToLine?: string;
};
export type MobileJourney = {
  id: string; line: string; destination: string; mode: TransitMode;
  calls: Call[]; platform?: string; status: string; departure?: string;
  expected?: string; serviceDate?: string; source?: string;
  destinationStopId?: string;
  arrival?: string; durationMinutes?: number;
  fare?: number;
  isPeak?: boolean;
  path?: Array<[number, number]>;
  legs?: Array<{
    mode: TransitMode | "walk" | "other";
    line: string;
    from?: string;
    to?: string;
    departure?: string;
    arrival?: string;
    platform?: string;
    arrivalPlatform?: string;
    tripId?: string;
    source?: string;
    serviceDate?: string;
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
  id: string; tripId: string; mode: TransitMode; lat: number; lon: number;
  observedAt?: number; stopId?: string; stopSequence?: number;
  currentStatus?: string; serviceDate?: string; source?: string;
  occupancyStatus?: OccupancyStatus;
  occupancy?: OccupancySummary;
  routeId?: string;
  route?: string;
  label?: string;
  locationLabel?: string;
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
export type VehicleBbox = {
  minLat: number;
  maxLat: number;
  minLon: number;
  maxLon: number;
};

interface TfnswStopProperties {
  STOP_NAME_WITH_PLACE?: string;
  STOP_NAME?: string;
  platformName?: string;
  plannedPlatformName?: string;
  platform?: string;
  [key: string]: unknown;
}

interface TfnswParent {
  id?: string;
  name?: string;
  type?: string;
  disassembledName?: string;
}

interface TfnswLocation {
  id?: string;
  name?: string;
  disassembledName?: string;
  type?: string;
  coord?: unknown[];
  modes?: unknown[];
  productClasses?: unknown[];
  assignedStops?: TfnswLocation[];
  properties?: TfnswStopProperties;
  parent?: TfnswParent;
  departureTimePlanned?: string;
  departureTimeEstimated?: string;
  arrivalTimePlanned?: string;
  arrivalTimeEstimated?: string;
}

interface TfnswTransportation {
  id?: string;
  name?: string;
  disassembledName?: string;
  number?: string;
  product?: {
    id?: number;
    class?: number;
    name?: string;
  };
  destination?: {
    id?: string;
    name?: string;
  };
  properties?: {
    RealtimeTripId?: string;
    [key: string]: unknown;
  };
}

interface TfnswTripLeg {
  origin?: TfnswLocation;
  destination?: TfnswLocation;
  transportation?: TfnswTransportation;
  stopSequence?: TfnswLocation[];
  coords?: unknown[];
  realtimeStatus?: string[];
}

interface TfnswTripJourney {
  legs?: TfnswTripLeg[];
}

interface TfnswStopEvent {
  location?: TfnswLocation;
  stopLocation?: TfnswLocation;
  departureTimePlanned?: string;
  departureTimeEstimated?: string;
  platformName?: string;
  transportation?: TfnswTransportation;
  realtimeStatus?: string[];
}

interface TfnswAddInfoItem {
  id?: string;
  url?: string;
  title?: string;
  subtitle?: string;
  content?: string;
  priority?: string;
  timestamps?: {
    lastModification?: string;
    creation?: string;
  };
  affected?: {
    lines?: Array<{
      number?: string;
      disassembledName?: string;
      name?: string;
    }>;
  };
}

interface TfnswSystemMessage {
  type?: string;
  module?: string;
  code?: number | string;
  text?: string;
}

interface TfnswApiResponse {
  locations?: TfnswLocation[];
  journeys?: TfnswTripJourney[];
  stopEvents?: TfnswStopEvent[];
  systemMessages?: TfnswSystemMessage[];
  infos?: {
    current?: TfnswAddInfoItem[];
  };
}

interface FeedSnapshot {
  entities: GtfsRealtimeBindings.transit_realtime.IFeedEntity[];
  fetchedAt: number;
}

const API = "https://api.transport.nsw.gov.au";
type FeedName = "sydneytrains" | "buses";

type GtfsFeedSpec = {
  key: string;
  version: "v1" | "v2";
  path: string;
  mode: TransitMode;
};

const ALL_VEHICLE_FEEDS: readonly GtfsFeedSpec[] = [
  { key: "sydneytrains", version: "v2", path: "sydneytrains", mode: "train" },
  { key: "metro", version: "v2", path: "metro", mode: "metro" },
  { key: "ferries", version: "v1", path: "ferries/sydneyferries", mode: "ferry" },
  { key: "lightrail_iw", version: "v1", path: "lightrail/innerwest", mode: "lightRail" },
  { key: "lightrail_cbd", version: "v1", path: "lightrail/cbdandsoutheast", mode: "lightRail" },
  { key: "lightrail_parra", version: "v1", path: "lightrail/parramatta", mode: "lightRail" },
  { key: "buses", version: "v1", path: "buses", mode: "bus" },
] as const;
type CacheEntry = { value: FeedSnapshot; expires: number };
const vehicleCache = new Map<string, CacheEntry>();
const pending = new Map<string, Promise<FeedSnapshot>>();
let alertsCache: { value: ServiceAlert[]; expires: number } | null = null;

const LIVE_WINDOW_MS = 3 * 60 * 60 * 1000;
const PAST_DEPARTURE_GRACE_MS = 2 * 60 * 1000;
const STALE_VEHICLE_MS = 30 * 60 * 1000;
const STALE_ALERT_MS = 180 * 24 * 60 * 60 * 1000;
const MAX_ALERTS = 100;

const MODE_PRIORITY: TransitMode[] = ["train", "metro", "lightRail", "ferry", "bus"];

const TRAIN_ROUTE_PREFIXES: Record<string, string> = {
  WST: "T1",
  NSN: "T1",
  IWL: "T2",
  BNK: "T3",
  ESI: "T4",
  CMB: "T5",
  LDB: "T6",
  BKL: "T6",
  OLP: "T7",
  APS: "T8",
  NTH: "T9",
  BMT: "BMT",
  CCN: "CCN",
  SCO: "SCO",
  HUN: "HUN",
  SHL: "SHL",
};

const PRIORITY_ALERT_LINE_RE = /^(?:T[1-9]|M\d+|L[1-4]|F(?:10|[1-9])|BMT|CCN|SCO|HUN|SHL|MFF|B1)$/i;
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

const RAW_INTERNAL_TOKEN_RE = /(?:^|\s|,)(?:unit\s+\d+[^\s,]*|tripid\b[^\s,]*|\.es\d+[^\s,]*|\b(?:loc|sdgs|dist)\b|nsw:\d+[^\s,]*|sj2-[^\s,]*)/i;
const RAW_PLATFORM_CODE_RE = /^(?:X\d+|LRA\d+|SD\d+|[A-Z]{2,}\d+[A-Z0-9/-]*)$/i;

const HTML_NAMED_ENTITIES: Record<string, string> = {
  nbsp: " ",
  amp: "&",
  lt: "<",
  gt: ">",
  quot: '"',
  apos: "'",
  rsquo: "\u2019",
  lsquo: "\u2018",
  rdquo: "\u201D",
  ldquo: "\u201C",
  ndash: "\u2013",
  mdash: "\u2014",
  hellip: "\u2026",
  bull: "\u2022",
  middot: "\u00B7",
  copy: "\u00A9",
  reg: "\u00AE",
  trade: "\u2122",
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
    return await fetch(url, {
      headers: { Authorization: `apikey ${key}`, Accept: "application/json, application/octet-stream" },
      cache: "no-store",
      signal: controller.signal,
    });
  } finally {
    clearTimeout(timer);
  }
}

export async function tfnswJson(path: string, params: Record<string, string>, timeoutMs?: number): Promise<TfnswApiResponse> {
  const url = new URL(`${API}${path}`);
  Object.entries(params).forEach(([key, value]) => url.searchParams.set(key, value));
  const response = await upstream(url, timeoutMs);
  if (!response.ok) throw new Error(`upstream_${response.status}`);
  return (await response.json()) as TfnswApiResponse;
}

export function isRawInternalText(value: string): boolean {
  const trimmed = value.trim();
  if (!trimmed) return false;
  if (/^\.[A-Z0-9._/-]+/i.test(trimmed)) return true;
  if (/^(?:nsw:\d+|sj2-|unit\s+\d+|tripid\b)/i.test(trimmed)) return true;
  return RAW_INTERNAL_TOKEN_RE.test(trimmed);
}

export function sanitizeRiderText(value: unknown): string | undefined {
  if (typeof value !== "string") return undefined;
  let cleaned = value
    .replace(/\bUnit\s+\d+[^\s,]*/gi, " ")
    .replace(/\btripId\b[:=]?\s*[^\s,]*/gi, " ")
    .replace(/\.ES\d+[^\s,]*/gi, " ")
    .replace(/\bnsw:\d+[^\s,]*/gi, " ")
    .replace(/\bsj2-[^\s,]*/gi, " ")
    .replace(/\b(?:Loc|Sdgs|DIST)\b/gi, " ")
    .replace(/\s*,\s*(?=,|$)/g, "")
    .replace(/\s{2,}/g, " ")
    .replace(/^[\s,.\-]+|[\s,\-]+$/g, "")
    .trim();
  if (!cleaned || /^(?:undefined|null)$/i.test(cleaned)) return undefined;
  if (isRawInternalText(cleaned)) return undefined;
  cleaned = cleaned.replace(/^undefined\b[\s,]*/i, "").trim();
  return cleaned || undefined;
}

function mapTfnswModeClass(cls: number): TransitMode | null {
  if (cls === 1 || cls === 3) return "train";
  if (cls === 2) return "metro";
  if (cls === 4) return "lightRail";
  if (cls === 5 || cls === 6 || cls === 7 || cls === 11) return "bus";
  if (cls === 9) return "ferry";
  return null;
}

function extractLocationModes(value: TfnswLocation): TransitMode[] {
  const rawCodes: unknown[] = [
    ...(Array.isArray(value.modes) ? value.modes : []),
    ...(Array.isArray(value.productClasses) ? value.productClasses : []),
    ...(Array.isArray(value.assignedStops)
      ? value.assignedStops.flatMap((s) => [
          ...(Array.isArray(s.modes) ? s.modes : []),
          ...(Array.isArray(s.productClasses) ? s.productClasses : []),
        ])
      : []),
  ];
  const found = new Set<TransitMode>();
  for (const code of rawCodes) {
    const num = Number(code);
    if (!Number.isFinite(num)) continue;
    const mapped = mapTfnswModeClass(num);
    if (mapped) found.add(mapped);
  }
  if (found.size === 0) {
    const text = `${value.name ?? ""} ${value.disassembledName ?? ""}`.toLowerCase();
    if (/\bmetro\b/.test(text)) found.add("metro");
    if (/\bwharf\b/.test(text)) found.add("ferry");
    if (/\blight\s*rail\b/.test(text)) found.add("lightRail");
    if (/\bstation\b/.test(text) && !/\b(?:opp|near|at|before|after)\b/.test(text)) found.add("train");
    if (/\b(?:opp|near|at|before|after|stand|interchange|bus)\b/.test(text)) found.add("bus");
  }
  return MODE_PRIORITY.filter((m) => found.has(m));
}

function isHubLocation(name: string, id: string, modes: TransitMode[]): boolean {
  const lower = name.toLowerCase();
  const isStreetBusStop = /\b(opp|near|at|before|after)\b/.test(lower) || /^g\d+/i.test(id);
  if (isStreetBusStop) return false;
  if (modes.some((m) => m === "train" || m === "metro" || m === "lightRail" || m === "ferry")) {
    return true;
  }
  return /\b(station|wharf|interchange|light\s*rail|metro)\b/.test(lower) || /^1010\d+$/.test(id);
}

function stopFrom(value: TfnswLocation | undefined): Stop | null {
  if (!value?.id && !value?.name) return null;
  const id = String(value.id ?? value.name);
  const barePlatformOnly = (candidate: unknown): boolean =>
    typeof candidate === "string" &&
    /^(?:platform|stand|wharf|bay|gate)\s+[A-Z0-9-]+$/i.test(candidate.trim());
  const rawDisassembled =
    value.disassembledName && !String(value.disassembledName).startsWith("undefined")
      ? String(value.disassembledName)
      : undefined;
  // Sanitize BEFORE checking barePlatformOnly so strings like "undefined, Platform 1" or "Platform 2,"
  // don't slip past the check and collapse to just "Platform 1" / "Platform 2".
  const cleanedCandidates = [
    value.properties?.STOP_NAME_WITH_PLACE,
    value.properties?.STOP_NAME,
    rawDisassembled,
    value.name,
    value.parent?.disassembledName,
    value.parent?.name,
  ]
    .map((c) => sanitizeRiderText(c))
    .filter((c): c is string => Boolean(c));
  const name =
    cleanedCandidates.find((c) => !barePlatformOnly(c)) ??
    cleanedCandidates[0] ??
    "Transit Stop";
  const modes = extractLocationModes(value);
  const primaryMode = modes[0];
  const isHub = isHubLocation(name, id, modes);
  const stop: Stop = {
    id,
    name,
    ...(primaryMode ? { mode: primaryMode } : {}),
    ...(modes.length ? { modes } : {}),
    isHub,
  };
  if (Array.isArray(value.coord) && value.coord.length >= 2) {
    const rawLat = value.coord[0];
    const rawLon = value.coord[1];
    const hasLat = typeof rawLat === "number" || (typeof rawLat === "string" && rawLat.trim() !== "");
    const hasLon = typeof rawLon === "number" || (typeof rawLon === "string" && rawLon.trim() !== "");
    if (hasLat && hasLon) {
      const lat = Number(rawLat);
      const lon = Number(rawLon);
      if (Number.isFinite(lat) && Number.isFinite(lon) && Math.abs(lat) <= 90 && Math.abs(lon) <= 180) {
        stop.lat = lat;
        stop.lon = lon;
      }
    }
  }
  return stop;
}

const cleanTime = (value: unknown): string | undefined => (typeof value === "string" && value ? value : undefined);

const PLATFORM_KEYWORD_RE = /\b(?:platform|stand|wharf|bay|gate)\s+(\d{1,3}[A-Z]?(?:\s*[/-]\s*\d{1,3}[A-Z]?)?|[A-Z]\d{0,2}|East|West|North|South)\b(?:\s*,|\s*$)/i;
const BARE_PLATFORM_ID_RE = /^(?:\d{1,3}[A-Z]?(?:\/\d{1,3}[A-Z]?)?|[A-Z]\d{0,2})$/i;
const NON_PLATFORM_STREET_RE = /[,.]|\b(?:opp|at|near|before|after|st|rd|ave|pde|pl|dr|ln|ct|hwy|blvd|stop|station|wharf|interchange|light\s*rail)\b/i;

export function boardingPlatform(location: TfnswLocation | undefined): string | undefined {
  if (!location) return undefined;
  const extractLabel = (raw: string, allowBare: boolean): string | undefined => {
    const matched = raw.match(PLATFORM_KEYWORD_RE)?.[1]?.replace(/\s+/g, "").trim();
    if (matched && !RAW_PLATFORM_CODE_RE.test(matched) && !isRawInternalText(matched)) {
      return matched;
    }
    if (!allowBare) return undefined;
    const bare = raw.replace(/^(?:platform|stand|wharf|bay|gate)\s+/i, "").trim();
    if (
      bare &&
      BARE_PLATFORM_ID_RE.test(bare) &&
      !NON_PLATFORM_STREET_RE.test(bare) &&
      !RAW_PLATFORM_CODE_RE.test(bare) &&
      !isRawInternalText(bare)
    ) {
      return bare;
    }
    return undefined;
  };

  const explicit =
    sanitizeRiderText(location.properties?.platformName) ??
    sanitizeRiderText(location.properties?.plannedPlatformName);
  if (explicit) {
    const candidate = extractLabel(explicit, true);
    if (candidate) return candidate;
  }

  const name = String(location.name ?? "");
  const nameLabel = extractLabel(name, false);
  if (nameLabel) return nameLabel;

  const fallbackRaw = location.properties?.platform ?? location.disassembledName;
  if (typeof fallbackRaw === "string") {
    const sanitized = sanitizeRiderText(fallbackRaw);
    const cleaned = sanitized ? extractLabel(sanitized, true) : undefined;
    if (cleaned) return cleaned;
  }
  return undefined;
}

function isNightRideRoute(transportation: TfnswTransportation | undefined): boolean {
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

export class StopNotFoundError extends Error {
  readonly code = "stop_not_found";
  constructor(message = "Stop could not be found.") {
    super(message);
    this.name = "StopNotFoundError";
  }
}

function hasStopNotFoundSystemMessage(messages: TfnswSystemMessage[] | undefined): boolean {
  if (!Array.isArray(messages) || messages.length === 0) return false;
  return messages.some((msg) => {
    const type = String(msg?.type ?? "").toLowerCase();
    if (type === "error") return true;
    if (typeof msg?.code === "number" && msg.code < 0) return true;
    if (typeof msg?.code === "string" && /^-\d+$/.test(msg.code.trim())) return true;
    const text = String(msg?.text ?? "");
    return /\b(?:not\s*found|invalid\s*(?:stop|origin|destination|location)|unknown\s*(?:stop|location)|no\s*location)\b/i.test(text);
  });
}

function validLatLon(coord: unknown[] | undefined): [number, number] | null {
  if (!Array.isArray(coord) || coord.length < 2) return null;
  const rawLat = coord[0];
  const rawLon = coord[1];
  const hasLat = typeof rawLat === "number" || (typeof rawLat === "string" && rawLat.trim() !== "");
  const hasLon = typeof rawLon === "number" || (typeof rawLon === "string" && rawLon.trim() !== "");
  if (!hasLat || !hasLon) return null;
  const lat = Number(rawLat);
  const lon = Number(rawLon);
  if (!Number.isFinite(lat) || !Number.isFinite(lon) || Math.abs(lat) > 90 || Math.abs(lon) > 180) return null;
  return [lat, lon];
}

function coordsDistanceKm(coords: Array<[number, number]>): number {
  if (coords.length < 2) return 15;
  let total = 0;
  for (let i = 1; i < coords.length; i++) {
    total += haversineKm(coords[i - 1][0], coords[i - 1][1], coords[i][0], coords[i][1]);
  }
  return total > 0 ? total : 15;
}

function isAirportStop(loc: TfnswLocation | undefined): boolean {
  if (!loc) return false;
  const id = String(loc.id ?? "").trim();
  const parentId = String(loc.parent?.id ?? "").trim();
  if (id === "202010" || id === "202020" || parentId === "202010" || parentId === "202020") {
    return true;
  }
  const text = `${loc.properties?.STOP_NAME_WITH_PLACE ?? ""} ${loc.properties?.STOP_NAME ?? ""} ${loc.disassembledName ?? ""} ${loc.name ?? ""}`;
  return /\b(?:Domestic|International)\s+Airport\b/i.test(text);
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

function sourceForMode(mode: TransitMode | "walk" | "other", fallback?: "sydneytrains" | "buses"): string | undefined {
  if (mode === "walk") return undefined;
  if (mode === "bus") return "buses";
  if (mode === "metro") return "metro";
  if (mode === "ferry") return "ferries";
  if (mode === "lightRail") return "lightrail";
  if (mode === "train") return fallback ?? "sydneytrains";
  return fallback;
}

function sydneyServiceDateFromIso(iso: string | undefined): string | undefined {
  if (!iso) return undefined;
  const parsed = new Date(iso);
  if (Number.isNaN(parsed.getTime())) return undefined;
  return nowSydneyParts(parsed).date.replace(/^(\d{4})(\d{2})(\d{2})$/, "$1-$2-$3");
}

export function normalizeTripJourney(
  journey: TfnswTripJourney,
  source: "sydneytrains" | "buses" | undefined,
): MobileJourney | null {
  const legs = Array.isArray(journey?.legs) ? journey.legs : [];
  const classify = (item: TfnswTripLeg): TransitMode | "walk" | "other" => {
    const cls = Number(item?.transportation?.product?.class);
    const text = `${item?.transportation?.product?.name ?? ""} ${item?.transportation?.name ?? ""} ${item?.transportation?.disassembledName ?? ""}`.toLowerCase();
    if (!item?.transportation || cls === 99 || cls === 100 || /footpath|\bwalk(?:ing)?\b/.test(text)) return "walk";
    if (isNightRideRoute(item.transportation)) return "bus";
    if (cls === 5 || cls === 6 || /bus|coach|nightride/.test(text)) return "bus";
    if (/metro/.test(text) || cls === 2 || cls === 7) return "metro";
    if (/light.?rail|tram/.test(text) || cls === 4) return "lightRail";
    if (/ferry/.test(text) || cls === 9) return "ferry";
    if (cls === 1 || cls === 3 || /train|rail/.test(text)) return "train";
    return "other";
  };
  const transit = legs.filter((item) => classify(item) !== "walk");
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
    opts: {
      mode?: TransitMode;
      platform?: string;
      arrivalPlatform?: string;
      departurePlatform?: string;
      isTransfer?: boolean;
      transferToLine?: string;
    } = {},
  ) => {
    if (!stop) return;
    const t = cleanTime(time);
    const prev = mapCalls.at(-1);
    const sameStop =
      prev &&
      (prev.stop.id === stop.id ||
        prev.stop.name.split(",")[0].trim().toLowerCase() === stop.name.split(",")[0].trim().toLowerCase());
    if (sameStop && prev) {
      const barePlatformRe = /^(?:platform|stand|wharf|bay|gate)\s+[A-Z0-9-]+$/i;
      if (barePlatformRe.test(prev.stop.name.trim()) && !barePlatformRe.test(stop.name.trim())) {
        prev.stop = { ...prev.stop, name: stop.name };
      }
      if (opts.isTransfer) prev.isTransfer = true;
      if (opts.arrivalPlatform) prev.arrivalPlatform = opts.arrivalPlatform;
      if (opts.departurePlatform) {
        prev.departurePlatform = opts.departurePlatform;
        prev.platform = opts.departurePlatform;
      }
      if (opts.transferToLine) prev.transferToLine = opts.transferToLine;
      if (!prev.mode && opts.mode) prev.mode = opts.mode;
      if (!prev.platform && opts.platform) prev.platform = opts.platform;
      if (!prev.time && t) prev.time = t;
      return;
    }
    mapCalls.push({
      stop,
      ...(t ? { time: t } : {}),
      line,
      ...(opts.mode ? { mode: opts.mode } : {}),
      ...(opts.platform ? { platform: opts.platform } : {}),
      ...(opts.arrivalPlatform ? { arrivalPlatform: opts.arrivalPlatform } : {}),
      ...(opts.departurePlatform ? { departurePlatform: opts.departurePlatform } : {}),
      ...(opts.isTransfer ? { isTransfer: true } : {}),
      ...(opts.transferToLine ? { transferToLine: opts.transferToLine } : {}),
    });
  };

  const legFallbackCoords: Array<Array<[number, number]>> = [];
  for (let i = 0; i < transit.length; i++) {
    const currentLeg = transit[i];
    const ct = currentLeg.transportation ?? {};
    const legClass = classify(currentLeg);
    const legMode: TransitMode | undefined =
      legClass === "walk" || legClass === "other" ? undefined : legClass;
    const legLine =
      sanitizeRiderText(ct.number ?? ct.disassembledName ?? ct.name) ?? "Transit";
    const nextLeg = transit[i + 1];
    const nextLine = nextLeg
      ? sanitizeRiderText(
          nextLeg.transportation?.number ??
            nextLeg.transportation?.disassembledName ??
            nextLeg.transportation?.name,
        ) ?? "Transit"
      : undefined;
    const isInterchangeStart = i > 0;
    const isInterchangeEnd = i < transit.length - 1;
    const origPlat = boardingPlatform(currentLeg.origin);
    const destPlat = boardingPlatform(currentLeg.destination);

    const fallbackPts: Array<[number, number]> = [];
    const pushCoord = (coord: unknown[] | undefined) => {
      const pt = validLatLon(coord);
      if (pt) fallbackPts.push(pt);
    };
    pushCoord(currentLeg.origin?.coord);

    addCall(
      stopFrom(currentLeg.origin),
      currentLeg.origin?.departureTimeEstimated ?? currentLeg.origin?.departureTimePlanned,
      legLine,
      {
        mode: legMode,
        platform: origPlat,
        departurePlatform: isInterchangeStart ? origPlat : undefined,
        isTransfer: isInterchangeStart,
        transferToLine: isInterchangeStart ? legLine : undefined,
      },
    );
    for (const point of currentLeg.stopSequence ?? []) {
      pushCoord(point.coord);
      const stopSeqTime = cleanTime(
        point.departureTimeEstimated ??
          point.arrivalTimeEstimated ??
          point.departureTimePlanned ??
          point.arrivalTimePlanned,
      );
      if (!stopSeqTime) continue;
      addCall(stopFrom(point), stopSeqTime, legLine, {
        mode: legMode,
        platform: boardingPlatform(point),
      });
    }
    pushCoord(currentLeg.destination?.coord);
    legFallbackCoords.push(fallbackPts);

    addCall(
      stopFrom(currentLeg.destination),
      currentLeg.destination?.arrivalTimeEstimated ?? currentLeg.destination?.arrivalTimePlanned,
      legLine,
      {
        mode: legMode,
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
  const destination =
    sanitizeRiderText(legs.at(-1)?.destination?.name ?? t.destination?.name) ??
    "Unknown destination";
  const arrivalInfo = legs.at(-1)?.destination ?? {};
  const arrival = cleanTime(arrivalInfo.arrivalTimeEstimated ?? arrivalInfo.arrivalTimePlanned);
  const expected = cleanTime(first.departureTimeEstimated);
  const departure = cleanTime(first.departureTimePlanned ?? first.departureTimeEstimated);
  const hasRealtimeSignal =
    Boolean(expected) || (leg.realtimeStatus ?? []).some((s) => /real|delay/i.test(s));
  const status = (leg.realtimeStatus ?? []).some((s) => /cancel/i.test(s))
    ? "Cancelled"
    : hasRealtimeSignal && isWithinLiveWindow(expected ?? departure)
      ? "Live"
      : "Scheduled";
  const serviceDate = sydneyServiceDateFromIso(first.departureTimePlanned ?? departure);
  const resolvedSource: string =
    sourceForMode(mode, source) ?? "sydneytrains";
  const rawPath: Array<[number, number]> = [];
  for (let i = 0; i < transit.length; i++) {
    const item = transit[i];
    const pts =
      Array.isArray(item.coords) && item.coords.length > 0
        ? item.coords
        : (legFallbackCoords[i] ?? []);
    for (const pt of pts) {
      if (!Array.isArray(pt) || pt.length < 2) continue;
      const lat = Number(pt[0]);
      const lon = Number(pt[1]);
      if (!Number.isFinite(lat) || !Number.isFinite(lon)) continue;
      if (lat < -90 || lat > 90 || lon < -180 || lon > 180) continue;
      const prev = rawPath.at(-1);
      if (prev && Math.abs(prev[0] - lat) < 0.00003 && Math.abs(prev[1] - lon) < 0.00003) continue;
      rawPath.push([Math.round(lat * 100000) / 100000, Math.round(lon * 100000) / 100000]);
    }
  }
  const MAX_PATH_POINTS = 180;
  const path: Array<[number, number]> =
    rawPath.length <= MAX_PATH_POINTS
      ? rawPath
      : Array.from({ length: MAX_PATH_POINTS }, (_, idx) => {
          const i = Math.round((idx * (rawPath.length - 1)) / (MAX_PATH_POINTS - 1));
          return rawPath[i];
        });
  const lineLabel = sanitizeRiderText(t.number ?? t.name ?? t.disassembledName) ?? "Transit";

  // Opal fare calculation across consecutive transit leg groups of the same Opal fare mode
  const hasUnpricedLeg = transit.some((item) => classify(item) === "other");
  let computedFare: number | undefined;
  let computedIsPeak: boolean | undefined;
  if (!hasUnpricedLeg) {
    type FareGroup = {
      fareMode: "train" | "bus" | "lightRail" | "ferry";
      legs: Array<{ leg: TfnswTripLeg; index: number }>;
    };
    const toFareMode = (m: TransitMode): "train" | "bus" | "lightRail" | "ferry" =>
      m === "metro" ? "train" : m;
    const fareGroups: FareGroup[] = [];
    for (let i = 0; i < transit.length; i++) {
      const item = transit[i];
      const cls = classify(item) as TransitMode;
      const fm = toFareMode(cls);
      const prevGroup = fareGroups.at(-1);
      if (prevGroup && prevGroup.fareMode === fm) {
        prevGroup.legs.push({ leg: item, index: i });
      } else {
        fareGroups.push({ fareMode: fm, legs: [{ leg: item, index: i }] });
      }
    }

    let accumulatedDailyFare = 0;
    let totalFare = 0;
    let anyPeak = false;
    for (let k = 0; k < fareGroups.length; k++) {
      const group = fareGroups[k];
      const groupCoords: Array<[number, number]> = [];
      for (const entry of group.legs) {
        const pts = legFallbackCoords[entry.index] ?? [];
        for (const pt of pts) {
          const prev = groupCoords.at(-1);
          if (prev && Math.abs(prev[0] - pt[0]) < 0.00001 && Math.abs(prev[1] - pt[1]) < 0.00001) continue;
          groupCoords.push(pt);
        }
      }
      const firstGroupLeg = group.legs[0].leg;
      const lastGroupLeg = group.legs[group.legs.length - 1].leg;
      const groupOrigin =
        stopFrom(firstGroupLeg.origin)?.name ?? String(firstGroupLeg.origin?.name ?? "");
      const groupDest =
        stopFrom(lastGroupLeg.destination)?.name ??
        sanitizeRiderText(lastGroupLeg.transportation?.destination?.name) ??
        destination;
      const groupTapOnIso =
        cleanTime(firstGroupLeg.origin?.departureTimeEstimated) ??
        cleanTime(firstGroupLeg.origin?.departureTimePlanned) ??
        expected ??
        departure;
      const rawTapOn = groupTapOnIso ? new Date(groupTapOnIso) : new Date();
      const tapOnTime = sydneyWallClockDate(Number.isNaN(rawTapOn.getTime()) ? new Date() : rawTapOn);
      const groupLineNames = group.legs
        .map(({ leg: gl }) =>
          sanitizeRiderText(
            gl.transportation?.number ?? gl.transportation?.name ?? gl.transportation?.disassembledName,
          ) ?? "",
        )
        .filter(Boolean)
        .join(" ");
      const isAirportJourney =
        group.fareMode === "train" &&
        group.legs.some(({ leg: gl }) => isAirportStop(gl.origin) || isAirportStop(gl.destination));

      const opalFare = calculateOpalFare({
        mode: group.fareMode,
        distanceKm: coordsDistanceKm(groupCoords),
        origin: groupOrigin,
        destination: groupDest,
        tapOnTime,
        cardType: "adult",
        lineName: groupLineNames || lineLabel,
        isAirportJourney,
        transfer: k > 0 ? { isIntermodal: true, withinTimeWindow: true } : null,
        accumulatedDailyFare,
      });
      accumulatedDailyFare += opalFare.chargeableFare;
      totalFare += opalFare.totalFare;
      if (opalFare.details.peakPeriod) anyPeak = true;
    }
    computedFare = Math.round(totalFare * 100) / 100;
    computedIsPeak = anyPeak;
  }

  const result: MobileJourney = {
    id: String(realtimeId ?? `${t.id ?? t.number ?? t.name ?? "service"}-${departure ?? "unknown"}`),
    line: lineLabel,
    destination,
    mode,
    calls: mapCalls,
    status,
    ...(departure ? { departure } : {}),
    ...(expected ? { expected } : {}),
    ...(arrival ? { arrival } : {}),
    ...(Number.isFinite(Date.parse(departure ?? "")) && Number.isFinite(Date.parse(arrival ?? ""))
      ? { durationMinutes: Math.max(0, Math.round((Date.parse(arrival!) - Date.parse(departure!)) / 60_000)) }
      : {}),
    ...(computedFare !== undefined ? { fare: computedFare } : {}),
    ...(computedIsPeak !== undefined ? { isPeak: computedIsPeak } : {}),
    ...(path.length >= 2 ? { path } : {}),
    legs: legs.map((item) => {
      const legClass = classify(item);
      const legDep = cleanTime(item.origin?.departureTimeEstimated ?? item.origin?.departureTimePlanned);
      const legPlannedDep = cleanTime(item.origin?.departureTimePlanned ?? legDep);
      const legRtId = item.transportation?.properties?.RealtimeTripId;
      const legTripId =
        legClass === "walk"
          ? undefined
          : String(
              legRtId ??
                `${item.transportation?.id ?? item.transportation?.number ?? item.transportation?.name ?? "service"}-${legDep ?? "unknown"}`,
            );
      const legSource = sourceForMode(legClass, source);
      const legServiceDate = legClass === "walk" ? undefined : sydneyServiceDateFromIso(legPlannedDep);
      return {
        mode: legClass,
        line:
          sanitizeRiderText(
            item.transportation?.number ?? item.transportation?.name ?? item.transportation?.disassembledName,
          ) ?? String(legClass),
        ...(item.origin?.name ? { from: sanitizeRiderText(item.origin.name) ?? String(item.origin.name) } : {}),
        ...(item.destination?.name
          ? { to: sanitizeRiderText(item.destination.name) ?? String(item.destination.name) }
          : {}),
        ...(legDep ? { departure: legDep } : {}),
        ...(cleanTime(item.destination?.arrivalTimeEstimated ?? item.destination?.arrivalTimePlanned)
          ? { arrival: cleanTime(item.destination?.arrivalTimeEstimated ?? item.destination?.arrivalTimePlanned) }
          : {}),
        ...(boardingPlatform(item.origin) ? { platform: boardingPlatform(item.origin) } : {}),
        ...(boardingPlatform(item.destination) ? { arrivalPlatform: boardingPlatform(item.destination) } : {}),
        ...(legTripId ? { tripId: legTripId } : {}),
        ...(legSource ? { source: legSource } : {}),
        ...(legServiceDate ? { serviceDate: legServiceDate } : {}),
      };
    }),
    ...(serviceDate ? { serviceDate } : {}),
    source: resolvedSource,
  };
  const platform = boardingPlatform(first);
  if (platform) result.platform = platform;
  return result;
}

export function sydneyDateAndTimeFromIso(iso: string | undefined): { date: string; time: string } | null {
  if (!iso) return null;
  const parsed = new Date(iso);
  if (Number.isNaN(parsed.getTime())) return null;
  const p = nowSydneyParts(parsed);
  return {
    date: `${p.date.slice(0, 4)}-${p.date.slice(4, 6)}-${p.date.slice(6)}`,
    time: `${p.time.slice(0, 2)}:${p.time.slice(2, 4)}`,
  };
}

function nowSydneyParts(date: Date) {
  const p = new Intl.DateTimeFormat("en-CA", {
    timeZone: "Australia/Sydney",
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
    hour12: false,
  }).formatToParts(date);
  const v = (type: string) => p.find((x) => x.type === type)?.value ?? "00";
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
  const isoPrefix = value.match(/^(\d{4})-(\d{2})-(\d{2})(?:$|T)/);
  if (isoPrefix && !validCalendarDate(Number(isoPrefix[1]), Number(isoPrefix[2]), Number(isoPrefix[3]))) return null;
  const parsed = new Date(value);
  return Number.isNaN(parsed.getTime()) ? null : nowSydneyParts(parsed).date;
}

function buildExcludedMotParams(onlyMode?: TransitMode): Record<string, string> {
  const allMotIds = ["1", "2", "4", "5", "7", "9", "11"];
  const allowedMotByMode: Record<TransitMode, string[]> = {
    train: ["1"],
    metro: ["2"],
    lightRail: ["4"],
    bus: ["5", "7"],
    ferry: ["9"],
  };
  const excludedMotParams: Record<string, string> = {
    excludedMeans: "checkbox",
    exclMOT_11: "1",
  };
  if (onlyMode && allowedMotByMode[onlyMode]) {
    const allowed = new Set(allowedMotByMode[onlyMode]);
    for (const mot of allMotIds) {
      if (!allowed.has(mot)) excludedMotParams[`exclMOT_${mot}`] = "1";
    }
  }
  return excludedMotParams;
}

export async function tripJourneys(from: string, to: string, date?: string, time?: string, arriveBy = false, count = 8, onlyMode?: TransitMode) {
  const now = new Date();
  const nowMs = now.getTime();
  const when = time ? new Date(time) : now;
  const part = Number.isNaN(when.getTime()) ? nowSydneyParts(now) : nowSydneyParts(when);
  const dateParam = date ? asTfDate(date) : part.date;
  if (!dateParam) throw new Error("invalid_date");
  const timeParam = /^\d{2}:\d{2}$/.test(time ?? "") ? (time as string).replace(":", "") : part.time;
  const excludedMotParams = buildExcludedMotParams(onlyMode);
  const data = await tfnswJson("/v1/tp/trip", {
    outputFormat: "rapidJSON",
    coordOutputFormat: "EPSG:4326",
    version: "10.2.1.42",
    type_origin: "any",
    name_origin: from,
    type_destination: "any",
    name_destination: to,
    calcNumberOfTrips: String(Math.max(1, Math.min(12, count))),
    ...excludedMotParams,
    depArrMacro: arriveBy ? "arr" : "dep",
    itdDate: dateParam,
    itdTime: timeParam,
  });
  const rawJourneys = data.journeys ?? [];
  if (rawJourneys.length === 0 && hasStopNotFoundSystemMessage(data.systemMessages)) {
    throw new StopNotFoundError("Origin or destination stop could not be found.");
  }
  const normalized = rawJourneys
    .map((j) => normalizeTripJourney(j, undefined))
    .filter((j): j is MobileJourney => Boolean(j));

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
    const key = [
      item.source,
      item.id,
      item.serviceDate,
      item.departure,
      item.arrival,
      item.legs?.map((p) => `${p.mode}:${p.line}`).join(">"),
    ].join("|");
    if (!unique.has(key)) unique.set(key, item);
  }
  return [...unique.values()].sort((a, b) => {
    if (arriveBy) {
      const aTime = Date.parse(a.departure ?? "");
      const bTime = Date.parse(b.departure ?? "");
      return (Number.isFinite(bTime) ? bTime : -Infinity) - (Number.isFinite(aTime) ? aTime : -Infinity);
    }
    const aTime = Date.parse(a.arrival ?? a.departure ?? "");
    const bTime = Date.parse(b.arrival ?? b.departure ?? "");
    return (Number.isFinite(aTime) ? aTime : Infinity) - (Number.isFinite(bTime) ? bTime : Infinity);
  });
}

export async function departuresAt(
  station: string,
  date?: string,
  time?: string,
  limit = 30,
  onlyMode?: TransitMode,
) {
  const now = new Date();
  const part = nowSydneyParts(now);
  const dateParam = date ? asTfDate(date) : part.date;
  if (!dateParam) throw new Error("invalid_date");
  const timeParam = /^\d{2}:\d{2}$/.test(time ?? "") ? (time as string).replace(":", "") : part.time;
  const modeParams = onlyMode ? buildExcludedMotParams(onlyMode) : {};
  const data = await tfnswJson("/v1/tp/departure_mon", {
    outputFormat: "rapidJSON",
    coordOutputFormat: "EPSG:4326",
    version: "10.2.1.42",
    mode: "direct",
    type_dm: "stop",
    name_dm: station,
    depArrMacro: "dep",
    itdDate: dateParam,
    itdTime: timeParam,
    limit: String(Math.max(1, Math.min(150, limit))),
    TfNSWDM: "true",
    ...modeParams,
  });
  const rawStopEvents = data.stopEvents ?? [];
  const rawLocations = data.locations ?? [];
  if (
    rawStopEvents.length === 0 &&
    (rawLocations.length === 0 || hasStopNotFoundSystemMessage(data.systemMessages))
  ) {
    throw new StopNotFoundError("Stop could not be found.");
  }
  const journeys = rawStopEvents
    .map((event) => {
      const stop = stopFrom(event.location ?? event.stopLocation ?? { id: station, name: station });
      const dest =
        sanitizeRiderText(event.transportation?.destination?.name) ?? "Unknown destination";
      const rawDestId = event.transportation?.destination?.id?.trim();
      const destinationStopId =
        rawDestId && !/^(?:suburbID|localityID|streetID|poiID):/i.test(rawDestId)
          ? rawDestId
          : undefined;
      const rtId =
        (event as { properties?: { RealtimeTripId?: string } }).properties?.RealtimeTripId ??
        event.transportation?.properties?.RealtimeTripId;
      const transportWithRt =
        rtId && event.transportation
          ? {
              ...event.transportation,
              properties: {
                ...(event.transportation.properties ?? {}),
                RealtimeTripId: rtId,
              },
            }
          : event.transportation;
      const row: TfnswTripJourney = {
        legs: [
          {
            origin: {
              ...(event.location ?? event.stopLocation ?? {}),
              id: stop?.id ?? station,
              name: event.location?.name ?? event.stopLocation?.name ?? stop?.name,
              coord: stop?.lat !== undefined && stop?.lon !== undefined ? [stop.lat, stop.lon] : undefined,
              departureTimePlanned: event.departureTimePlanned,
              departureTimeEstimated: event.departureTimeEstimated,
              disassembledName: event.platformName,
              properties: {
                ...(event.location?.properties ?? event.stopLocation?.properties ?? {}),
                ...(event.platformName ? { platformName: event.platformName } : {}),
              },
            },
            destination: {
              ...(destinationStopId ? { id: destinationStopId } : {}),
              name: dest,
            },
            transportation: transportWithRt,
            realtimeStatus: event.realtimeStatus,
          },
        ],
      };
      const normalized = normalizeTripJourney(row, undefined);
      if (!normalized) return null;
      return destinationStopId ? { ...normalized, destinationStopId } : normalized;
    })
    .filter((j): j is MobileJourney => Boolean(j));
  const resolvedStation = stopFrom(rawLocations[0]) ?? { id: station, name: station };
  const preservedStation: Stop =
    /^\d+$/.test(station) && resolvedStation.id !== station
      ? { ...resolvedStation, id: station }
      : resolvedStation;
  const lastRawEvent = rawStopEvents.at(-1);
  const lastRawDeparture = cleanTime(
    lastRawEvent?.departureTimePlanned ?? lastRawEvent?.departureTimeEstimated,
  );
  return {
    station: preservedStation,
    journeys,
    rawStopEventCount: rawStopEvents.length,
    lastRawDeparture,
  };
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

function normalizedStationBaseName(name: string): string {
  const cleaned = name
    .toLowerCase()
    .replace(/,?\s*\b(?:platform|stand|wharf|bay|gate|coach\s+bay|light\s+rail\s+stop)\s+[a-z0-9/-]+.*$/i, "")
    .replace(/,?\s*(?:sydney|nsw)$/i, "")
    .replace(/\s+/g, " ")
    .trim();
  const base = cleaned.split(",")[0]?.trim() ?? cleaned;
  if (/\b(station|wharf|interchange|light\s*rail|metro)\b/i.test(base)) {
    return base;
  }
  return cleaned;
}

function isChildPlatformStop(name: string): boolean {
  return /\b(?:platform|stand|wharf|bay|gate)\s+[a-z0-9/-]+/i.test(name);
}

export async function nearbyStops(lat: number, lon: number, radiusMeters = 2500, limit = 200): Promise<Stop[]> {
  const data = await tfnswJson("/v1/tp/coord", {
    outputFormat: "rapidJSON",
    coordOutputFormat: "EPSG:4326",
    coord: `${lon}:${lat}:EPSG:4326`,
    inclFilter: "1",
    type_1: "STOP",
    radius_1: String(radiusMeters),
    max: String(limit),
  });

  type Candidate = {
    stop: Stop;
    distanceMeters: number;
    parentId?: string;
    isParentEntry: boolean;
  };

  const candidates: Candidate[] = [];
  for (const rawLoc of data.locations ?? []) {
    const stop = stopFrom(rawLoc);
    if (!stop || stop.lat === undefined || stop.lon === undefined) continue;
    const distanceMeters = Math.round(haversineMeters(lat, lon, stop.lat, stop.lon));
    const rawParentId = rawLoc.parent?.id?.trim();
    const usableParentId =
      rawParentId && !/^(?:suburbID|localityID|streetID|poiID):/i.test(rawParentId)
        ? rawParentId
        : undefined;
    candidates.push({
      stop: { ...stop, distanceMeters },
      distanceMeters,
      parentId: usableParentId,
      isParentEntry: !usableParentId && !isChildPlatformStop(stop.name),
    });
  }

  const knownParentIds = new Set<string>(
    candidates.map((c) => c.parentId).filter((id): id is string => Boolean(id)),
  );

  const mergeCandidate = (existing: Candidate, cand: Candidate): Candidate => {
    const combinedModeSet = new Set<TransitMode>([
      ...(existing.stop.modes ?? (existing.stop.mode ? [existing.stop.mode] : [])),
      ...(cand.stop.modes ?? (cand.stop.mode ? [cand.stop.mode] : [])),
    ]);
    const combinedModes = MODE_PRIORITY.filter((m) => combinedModeSet.has(m));
    const minDist = Math.min(existing.distanceMeters, cand.distanceMeters);
    const preferCand =
      (cand.isParentEntry && !existing.isParentEntry) ||
      (cand.isParentEntry === existing.isParentEntry && cand.distanceMeters < existing.distanceMeters);

    const winner = preferCand ? cand : existing;
    const mergedHub = Boolean(existing.stop.isHub || cand.stop.isHub);
    return {
      ...winner,
      distanceMeters: minDist,
      stop: {
        ...winner.stop,
        distanceMeters: minDist,
        ...(combinedModes.length ? { mode: combinedModes[0], modes: combinedModes } : {}),
        isHub: mergedHub,
      },
    };
  };

  const dedupedByParent = new Map<string, Candidate>();
  for (const cand of candidates) {
    const key = cand.parentId
      ? `parent:${cand.parentId}`
      : knownParentIds.has(cand.stop.id)
        ? `parent:${cand.stop.id}`
        : cand.stop.isHub
          ? `hub:${normalizedStationBaseName(cand.stop.name)}`
          : `stop:${cand.stop.id}`;

    const existing = dedupedByParent.get(key);
    dedupedByParent.set(key, existing ? mergeCandidate(existing, cand) : cand);
  }

  // Second pass: collapse any remaining hub entries sharing the same normalized base station name
  const dedupedByKey = new Map<string, Candidate>();
  for (const cand of dedupedByParent.values()) {
    const key = cand.stop.isHub
      ? `hub:${normalizedStationBaseName(cand.stop.name)}`
      : `stop:${cand.stop.id}`;
    const existing = dedupedByKey.get(key);
    dedupedByKey.set(key, existing ? mergeCandidate(existing, cand) : cand);
  }

  // Also collapse exact same-id entries if one came through parent key and another through stop key
  const uniqueById = new Map<string, Stop>();
  for (const item of dedupedByKey.values()) {
    const prev = uniqueById.get(item.stop.id);
    if (!prev || (item.stop.distanceMeters ?? Infinity) < (prev.distanceMeters ?? Infinity)) {
      uniqueById.set(item.stop.id, item.stop);
    }
  }

  const unique = [...uniqueById.values()];
  const byDistance = (a: Stop, b: Stop) =>
    (a.distanceMeters ?? haversineMeters(lat, lon, a.lat!, a.lon!)) -
    (b.distanceMeters ?? haversineMeters(lat, lon, b.lat!, b.lon!));

  const hubs = unique.filter((s) => Boolean(s.isHub)).sort(byDistance).slice(0, 4);
  const buses = unique.filter((s) => !s.isHub).sort(byDistance).slice(0, 2);
  return hubs.length > 0 ? [...hubs, ...buses] : unique.sort(byDistance).slice(0, 5);
}

async function feedSnapshotByPath(key: string, version: "v1" | "v2", path: string, type: "vehiclepos" | "realtime"): Promise<FeedSnapshot> {
  const cacheKey = `${key}:${type}`;
  const cached = vehicleCache.get(cacheKey);
  if (cached && cached.expires > Date.now()) return cached.value;
  const active = pending.get(cacheKey);
  if (active) return active;
  const task = (async () => {
    try {
      const url = new URL(`${API}/${version}/gtfs/${type}/${path}`);
      let response = await upstream(url, 4000);
      if (!response.ok && key === "lightrail_iw" && version === "v1" && response.status === 404) {
        const v2Url = new URL(`${API}/v2/gtfs/${type}/${path}`);
        const v2Response = await upstream(v2Url, 4000);
        if (v2Response.ok) {
          response = v2Response;
        } else {
          console.warn(
            `[gtfs] feed ${key} (${version}/gtfs/${type}/${path}) failed: ${response.status} (v2 fallback: ${v2Response.status})`,
          );
          throw new Error(`upstream_${v2Response.status}`);
        }
      } else if (!response.ok) {
        console.warn(`[gtfs] feed ${key} (${version}/gtfs/${type}/${path}) failed: ${response.status}`);
        throw new Error(`upstream_${response.status}`);
      }
      const bytes = Buffer.from(await response.arrayBuffer());
      const decoded = GtfsRealtimeBindings.transit_realtime.FeedMessage.decode(bytes);
      const entities = decoded.entity ?? [];
      const fetchedAt = Date.now();
      const result: FeedSnapshot = { entities, fetchedAt };
      vehicleCache.set(cacheKey, { value: result, expires: fetchedAt + 15_000 });
      return result;
    } catch (err) {
      if (!(err instanceof Error && err.message.startsWith("upstream_"))) {
        console.warn(
          `[gtfs] feed ${key} (${version}/gtfs/${type}/${path}) error:`,
          err instanceof Error ? err.message : String(err),
        );
      }
      throw err;
    }
  })();
  pending.set(cacheKey, task);
  try {
    return await task;
  } finally {
    pending.delete(cacheKey);
  }
}

async function feedSnapshot(feed: FeedName, type: "vehiclepos" | "realtime"): Promise<FeedSnapshot> {
  const version = feed === "buses" ? "v1" : "v2";
  return feedSnapshotByPath(feed, version, feed, type);
}

function cleanTrainRoute(raw?: string): string | undefined {
  if (!raw) return undefined;
  const trimmed = raw.trim().toUpperCase();
  if (!trimmed || trimmed.startsWith("RTTA_")) return undefined;
  const prefix = trimmed.split("_")[0];
  return TRAIN_ROUTE_PREFIXES[prefix];
}

function cleanRouteName(rawRouteId: string, feedKey: string): string | undefined {
  if (feedKey === "sydneytrains") return cleanTrainRoute(rawRouteId);
  if (feedKey === "metro") return "M1";
  if (feedKey === "lightrail_iw") return "L1";
  if (feedKey === "lightrail_cbd") {
    if (/L3/i.test(rawRouteId)) return "L3";
    if (/L2/i.test(rawRouteId)) return "L2";
    return "L2/L3";
  }
  if (feedKey === "lightrail_parra") return "L4";
  if (feedKey === "ferries") {
    const m = rawRouteId.match(/\b(F\d{1,2})\b/i);
    if (m) return m[1].toUpperCase();
  }
  if (feedKey === "buses" && rawRouteId.includes("_")) {
    const after = rawRouteId.split("_").slice(1).join("_").trim();
    if (after) return after;
  }
  return rawRouteId;
}

export function deriveVehicleLocationLabel(stopId?: string): string | undefined {
  if (!stopId) return undefined;
  const raw = stopId.trim();
  if (!raw || /^\d+$/.test(raw)) return undefined;
  if (raw.startsWith(".")) return undefined;
  if (raw.includes(".")) {
    const prefix = raw.substring(0, raw.indexOf(".")).trim();
    if (!prefix || /^\d+$/.test(prefix) || isRawInternalText(prefix)) return undefined;
    const lower = prefix.toLowerCase();
    if (lower === "mountains") return "Blue Mountains";
    if (lower === "metronet") return "Metro network";
    if (lower === "southcoast") return "South Coast";
    if (lower === "illawarra") return "Illawarra";
    if (lower === "northcoast") return "North Coast";
    const spaced = sanitizeRiderText(prefix.replace(/([a-z])([A-Z])/g, "$1 $2"));
    if (spaced && /[a-z]/i.test(spaced) && !RAW_PLATFORM_CODE_RE.test(spaced)) {
      return `Near ${spaced}`;
    }
    return undefined;
  }
  const cleaned = sanitizeRiderText(raw);
  if (cleaned && /[a-z]/i.test(cleaned) && !RAW_PLATFORM_CODE_RE.test(cleaned)) {
    return `Near ${cleaned}`;
  }
  return undefined;
}

function spatialRoundRobin(items: MobileVehicle[], count: number): MobileVehicle[] {
  if (items.length <= count) return items;
  if (count <= 0) return [];
  if (count === 1) return [items[0]];

  const CELL_DEG = 0.04;
  const cells = new Map<string, MobileVehicle[]>();
  for (const v of items) {
    const key = `${Math.floor(v.lat / CELL_DEG)}:${Math.floor(v.lon / CELL_DEG)}`;
    const list = cells.get(key);
    if (list) {
      list.push(v);
    } else {
      cells.set(key, [v]);
    }
  }

  const buckets = [...cells.values()];
  const selected: MobileVehicle[] = [];
  let round = 0;
  while (selected.length < count) {
    let addedInRound = false;
    for (const bucket of buckets) {
      if (round < bucket.length) {
        selected.push(bucket[round]);
        addedInRound = true;
        if (selected.length >= count) break;
      }
    }
    if (!addedInRound) break;
    round++;
  }
  return selected;
}

function selectBalancedAllModeVehicles(scoped: MobileVehicle[], clampedLimit: number): MobileVehicle[] {
  if (scoped.length <= clampedLimit) return scoped;
  if (clampedLimit === 1) return [scoped[0]];

  const byMode: Record<TransitMode, MobileVehicle[]> = {
    train: [],
    metro: [],
    lightRail: [],
    ferry: [],
    bus: [],
  };
  for (const v of scoped) {
    byMode[v.mode].push(v);
  }

  const targets: Record<TransitMode, number> = {
    train: Math.floor(clampedLimit * 0.35),
    metro: Math.floor(clampedLimit * 0.15),
    lightRail: Math.floor(clampedLimit * 0.15),
    ferry: Math.floor(clampedLimit * 0.15),
    bus: 0,
  };
  if (clampedLimit >= 5) {
    for (const m of ["train", "metro", "lightRail", "ferry"] as const) {
      if (targets[m] === 0) targets[m] = 1;
    }
  }
  targets.bus = Math.max(
    0,
    clampedLimit - (targets.train + targets.metro + targets.lightRail + targets.ferry),
  );

  const allocated: Record<TransitMode, number> = {
    train: Math.min(byMode.train.length, targets.train),
    metro: Math.min(byMode.metro.length, targets.metro),
    lightRail: Math.min(byMode.lightRail.length, targets.lightRail),
    ferry: Math.min(byMode.ferry.length, targets.ferry),
    bus: Math.min(byMode.bus.length, targets.bus),
  };

  let remaining =
    clampedLimit -
    (allocated.train + allocated.metro + allocated.lightRail + allocated.ferry + allocated.bus);

  const redistributionOrder: TransitMode[] = ["train", "bus", "metro", "lightRail", "ferry"];
  for (const m of redistributionOrder) {
    if (remaining <= 0) break;
    const spare = byMode[m].length - allocated[m];
    if (spare > 0) {
      const add = Math.min(remaining, spare);
      allocated[m] += add;
      remaining -= add;
    }
  }

  const selected: MobileVehicle[] = [];
  for (const m of MODE_PRIORITY) {
    const quota = allocated[m];
    if (quota > 0) {
      selected.push(...spatialRoundRobin(byMode[m], quota));
    }
  }
  return selected.sort((a, b) => (b.observedAt ?? 0) - (a.observedAt ?? 0));
}

export async function liveVehicles(
  mode?: TransitMode,
  requestedTripId?: string,
  options?: { bbox?: VehicleBbox; limit?: number },
) {
  const requestedFeeds = mode
    ? ALL_VEHICLE_FEEDS.filter((spec) => spec.mode === mode)
    : ALL_VEHICLE_FEEDS;
  const snapshots = await Promise.allSettled(
    requestedFeeds.map((spec) => feedSnapshotByPath(spec.key, spec.version, spec.path, "vehiclepos")),
  );
  const vehicles: MobileVehicle[] = [];
  const errors: string[] = [];
  snapshots.forEach((result, index) => {
    const spec = requestedFeeds[index];
    if (result.status === "rejected") {
      errors.push(spec.key);
      return;
    }
    for (const entity of result.value.entities) {
      const v = entity.vehicle;
      const pos = v?.position;
      if (!v || !pos || !Number.isFinite(pos.latitude) || !Number.isFinite(pos.longitude)) continue;
      const tripId = v.trip?.tripId;
      if (!tripId) continue;
      const vehicle: MobileVehicle = {
        id: String(v.vehicle?.id ?? entity.id ?? tripId),
        tripId: String(tripId),
        mode: spec.mode,
        lat: Number(pos.latitude),
        lon: Number(pos.longitude),
        source: spec.key,
      };
      const timestamp =
        typeof v.timestamp === "number"
          ? v.timestamp
          : v.timestamp && typeof v.timestamp === "object" && "toNumber" in v.timestamp
            ? v.timestamp.toNumber()
            : Number(v.timestamp);
      if (Number.isFinite(timestamp) && timestamp > 0) vehicle.observedAt = timestamp * 1000;
      if (v.stopId) {
        vehicle.stopId = String(v.stopId);
        const locationLabel = deriveVehicleLocationLabel(vehicle.stopId);
        if (locationLabel) vehicle.locationLabel = locationLabel;
      }
      if (Number.isInteger(v.currentStopSequence)) vehicle.stopSequence = Number(v.currentStopSequence);
      const stopStatus = ["INCOMING_AT", "STOPPED_AT", "IN_TRANSIT_TO"][Number(v.currentStatus)];
      if (Object.hasOwn(v, "currentStatus") && stopStatus) vehicle.currentStatus = stopStatus;
      if (v.trip?.startDate && /^\d{8}$/.test(v.trip.startDate)) {
        vehicle.serviceDate = `${v.trip.startDate.slice(0, 4)}-${v.trip.startDate.slice(4, 6)}-${v.trip.startDate.slice(6)}`;
      }

      if (v.occupancyStatus !== undefined && v.occupancyStatus !== null) {
        const occNum = Number(v.occupancyStatus);
        const mapped = OCCUPANCY_MAP[occNum];
        if (mapped) {
          vehicle.occupancyStatus = mapped.status;
          vehicle.occupancy = mapped.summary;
        }
      }

      const rawRouteId = typeof v.trip?.routeId === "string" ? v.trip.routeId.trim() : "";
      if (rawRouteId && !/^RTTA_/i.test(rawRouteId)) {
        vehicle.routeId = rawRouteId;
        const cleanedRoute = cleanRouteName(rawRouteId, spec.key);
        if (cleanedRoute) vehicle.route = cleanedRoute;
      }

      const rawLabel = typeof v.vehicle?.label === "string" ? sanitizeRiderText(v.vehicle.label) : undefined;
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

  if (requestedTripId) {
    return {
      vehicles: sortedVehicles,
      totalInView: sortedVehicles.length,
      fetchedAt: nowMs,
      ...(errors.length ? { unavailableFeeds: errors } : {}),
    };
  }

  const bbox = options?.bbox;
  const scoped = bbox
    ? sortedVehicles.filter(
        (v) => v.lat >= bbox.minLat && v.lat <= bbox.maxLat && v.lon >= bbox.minLon && v.lon <= bbox.maxLon,
      )
    : sortedVehicles;
  const rawLimit = options?.limit ?? 120;
  const clampedLimit = Math.max(1, Math.min(200, Math.trunc(rawLimit)));

  const selectedVehicles = !mode
    ? selectBalancedAllModeVehicles(scoped, clampedLimit)
    : bbox
      ? spatialRoundRobin(scoped, clampedLimit)
      : scoped.slice(0, clampedLimit);

  return {
    vehicles: selectedVehicles,
    totalInView: scoped.length,
    fetchedAt: nowMs,
    ...(errors.length ? { unavailableFeeds: errors } : {}),
  };
}

export async function exactTripUpdates(feed: FeedName, tripIds: string[]) {
  if (!tripIds.length) return new Map<string, GtfsRealtimeBindings.transit_realtime.ITripUpdate>();
  const snapshot = await feedSnapshot(feed, "realtime");
  const wanted = new Set(tripIds);
  const found = new Map<string, GtfsRealtimeBindings.transit_realtime.ITripUpdate>();
  for (const entity of snapshot.entities) {
    const update = entity.tripUpdate;
    const id = update?.trip?.tripId;
    if (id && wanted.has(id)) found.set(id, update);
  }
  return found;
}

function resolveGtfsFeed(source?: string, mode?: string): FeedName | null {
  if (source === "buses" || mode === "bus") return "buses";
  if (source === "sydneytrains" || mode === "train") return "sydneytrains";
  return null;
}

function isTripUpdateCancelled(update: GtfsRealtimeBindings.transit_realtime.ITripUpdate): boolean {
  const rel = update.trip?.scheduleRelationship;
  const relNum = typeof rel === "number" ? rel : Number.NaN;
  if (relNum === 3 || relNum === 4 || relNum === 7) return true;
  const relStr = String(rel ?? "").toUpperCase();
  return (
    relStr === "CANCELED" ||
    relStr === "CANCELLED" ||
    relStr === "DELETED" ||
    relStr.includes("CANCEL")
  );
}

function isStopTimeUpdateSkipped(
  stu: GtfsRealtimeBindings.transit_realtime.TripUpdate.IStopTimeUpdate,
): boolean {
  const rel = stu.scheduleRelationship;
  return rel === 1 || String(rel ?? "").toUpperCase() === "SKIPPED";
}

function parseGtfsStartDate(startDate?: string | null): string | undefined {
  if (typeof startDate === "string" && /^\d{8}$/.test(startDate)) {
    return `${startDate.slice(0, 4)}-${startDate.slice(4, 6)}-${startDate.slice(6)}`;
  }
  return undefined;
}

export async function applyExactTripUpdates(journeys: MobileJourney[]) {
  const feedTripIds = new Map<FeedName, Set<string>>();
  const addTripRequest = (feed: FeedName | null, tripId?: string) => {
    if (!feed || !tripId) return;
    let set = feedTripIds.get(feed);
    if (!set) {
      set = new Set<string>();
      feedTripIds.set(feed, set);
    }
    set.add(tripId);
  };

  for (const journey of journeys) {
    addTripRequest(resolveGtfsFeed(journey.source, journey.mode), journey.id);
    for (const leg of journey.legs ?? []) {
      if (leg.mode === "walk") continue;
      addTripRequest(resolveGtfsFeed(leg.source, leg.mode), leg.tripId);
    }
  }

  const outcomes = await Promise.allSettled(
    [...feedTripIds].map(async ([feed, ids]) => ({
      feed,
      updates: await exactTripUpdates(feed, [...ids]),
    })),
  );
  const byFeedAndId = new Map<string, GtfsRealtimeBindings.transit_realtime.ITripUpdate>();
  outcomes.forEach((result) => {
    if (result.status === "fulfilled") {
      result.value.updates.forEach((update, id) =>
        byFeedAndId.set(`${result.value.feed}\u0000${id}`, update),
      );
    }
  });

  return journeys.map((journey) => {
    const primaryFeed = resolveGtfsFeed(journey.source, journey.mode);
    const primaryUpdate = primaryFeed
      ? byFeedAndId.get(`${primaryFeed}\u0000${journey.id}`)
      : undefined;

    const legUpdatePairs = (journey.legs ?? []).map((leg) => {
      const feed = leg.mode === "walk" ? null : resolveGtfsFeed(leg.source, leg.mode);
      const update = feed && leg.tripId ? byFeedAndId.get(`${feed}\u0000${leg.tripId}`) : undefined;
      return { leg, update };
    });

    const allMatchedUpdates: GtfsRealtimeBindings.transit_realtime.ITripUpdate[] = [
      ...(primaryUpdate ? [primaryUpdate] : []),
      ...legUpdatePairs.flatMap((p) => (p.update ? [p.update] : [])),
    ];

    const alreadyCancelled = journey.status === "Cancelled";
    if (allMatchedUpdates.length === 0) {
      return journey;
    }

    const anyCancelled =
      alreadyCancelled || allMatchedUpdates.some((u) => isTripUpdateCancelled(u));

    const updatedServiceDate =
      parseGtfsStartDate(primaryUpdate?.trip?.startDate) ?? journey.serviceDate;

    const updatedLegs = journey.legs?.map((leg, idx) => {
      const matched = legUpdatePairs[idx]?.update;
      const legStartDate = matched ? parseGtfsStartDate(matched.trip?.startDate) : undefined;
      return legStartDate ? { ...leg, serviceDate: legStartDate } : leg;
    });

    if (anyCancelled) {
      return {
        ...journey,
        status: "Cancelled",
        ...(updatedServiceDate ? { serviceDate: updatedServiceDate } : {}),
        ...(updatedLegs ? { legs: updatedLegs } : {}),
      };
    }

    let boardingSkipped = false;
    const updatedCalls: Call[] = [];
    for (let idx = 0; idx < journey.calls.length; idx++) {
      const call = journey.calls[idx];
      const legMatch =
        legUpdatePairs.find(
          (p) => p.update && (!call.line || p.leg.line === call.line),
        )?.update ?? primaryUpdate ?? allMatchedUpdates[0];

      const stopTimes = [
        ...(legMatch?.stopTimeUpdate ?? []),
        ...allMatchedUpdates.flatMap((u) => (u === legMatch ? [] : (u.stopTimeUpdate ?? []))),
      ];
      const exactStop = stopTimes.find((value) => value.stopId && value.stopId === call.stop.id);
      if (!exactStop) {
        updatedCalls.push(call);
        continue;
      }

      if (isStopTimeUpdateSkipped(exactStop)) {
        if (idx === 0) {
          boardingSkipped = true;
        }
        continue;
      }

      const event = exactStop.departure ?? exactStop.arrival;
      const stamp =
        typeof event?.time === "number"
          ? event.time
          : event?.time && typeof event.time === "object" && "toNumber" in event.time
            ? event.time.toNumber()
            : Number(event?.time);
      if (Number.isFinite(stamp) && stamp > 0) {
        updatedCalls.push({ ...call, time: new Date(stamp * 1000).toISOString() });
        continue;
      }
      const delay = event?.delay;
      const planned = call.time ? Date.parse(call.time) : NaN;
      if (typeof delay === "number" && Number.isFinite(delay) && Number.isFinite(planned)) {
        updatedCalls.push({ ...call, time: new Date(planned + delay * 1000).toISOString() });
        continue;
      }
      updatedCalls.push(call);
    }

    const allSkipped = updatedCalls.length === 0;
    const nextExpected = updatedCalls[0]?.time ?? journey.expected;
    const nextStatus =
      boardingSkipped || allSkipped
        ? "Cancelled"
        : isWithinLiveWindow(nextExpected ?? journey.departure)
          ? "Live"
          : journey.status;

    return {
      ...journey,
      calls: updatedCalls,
      status: nextStatus,
      ...(nextExpected ? { expected: nextExpected } : {}),
      ...(updatedServiceDate ? { serviceDate: updatedServiceDate } : {}),
      ...(updatedLegs ? { legs: updatedLegs } : {}),
    };
  });
}

export function stripHtml(value: unknown): string | undefined {
  if (typeof value !== "string") return undefined;
  const decoded = value
    .replace(/<br\s*\/?>/gi, "\n")
    .replace(/<\/(?:p|div|li|h[1-6])>/gi, "\n")
    .replace(/<[^>]+>/g, " ")
    .replace(/&#x([0-9a-f]+);/gi, (_, hex: string) => {
      const cp = Number.parseInt(hex, 16);
      return Number.isFinite(cp) && cp > 0 && cp <= 0x10ffff ? String.fromCodePoint(cp) : "";
    })
    .replace(/&#(\d+);/g, (_, dec: string) => {
      const cp = Number.parseInt(dec, 10);
      return Number.isFinite(cp) && cp > 0 && cp <= 0x10ffff ? String.fromCodePoint(cp) : "";
    })
    .replace(/&([a-z]+);/gi, (full, name: string) => HTML_NAMED_ENTITIES[name.toLowerCase()] ?? full);

  const cleaned = decoded
    .replace(/[ \t]+/g, " ")
    .replace(/ *\n */g, "\n")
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

function extractAlertLines(info: TfnswAddInfoItem): string[] {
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

function canonicalAlertLineCode(raw: string): string | null {
  const trimmed = raw.trim();
  if (!trimmed) return null;
  const leading = trimmed.match(/^(T[1-9]|M\d+|L[1-4]|F(?:10|[1-9])|BMT|CCN|SCO|HUN|SHL|MFF|B1)\b/i);
  if (leading) return leading[1].toUpperCase();
  if (/\bBlue\s+Mountains\b/i.test(trimmed)) return "BMT";
  if (/\bCentral\s+Coast(?:\s*&\s*Newcastle)?\b/i.test(trimmed)) return "CCN";
  if (/\bSouth\s+Coast\b/i.test(trimmed)) return "SCO";
  if (/\bHunter\b/i.test(trimmed)) return "HUN";
  if (/\bSouthern\s+Highlands\b/i.test(trimmed)) return "SHL";
  if (/\bSydney\s+Metro\b/i.test(trimmed)) return "M1";
  return null;
}

function alertPriorityTier(alert: ServiceAlert): number {
  const hasPriorityLine = alert.lines.some((l) => {
    const code = canonicalAlertLineCode(l);
    return code !== null && PRIORITY_ALERT_LINE_RE.test(code);
  });
  if (hasPriorityLine) return 0;
  if (alert.severity === "high") return 1;
  return 2;
}

export function resetMobileCachesForTests() {
  vehicleCache.clear();
  pending.clear();
  alertsCache = null;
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
    } catch (err) {
      if (alertsCache) {
        alerts = alertsCache.value;
      } else {
        throw err instanceof Error ? err : new Error("alerts_unavailable");
      }
    }
  }

  const trimmed = lineFilter?.trim();
  if (!trimmed) return alerts.slice(0, MAX_ALERTS);
  const target = trimmed.toUpperCase();
  const targetCanonical = canonicalAlertLineCode(trimmed);
  return alerts
    .filter((alert) => {
      if (
        alert.lines.some(
          (l) =>
            l.toUpperCase() === target ||
            (targetCanonical !== null && canonicalAlertLineCode(l) === targetCanonical),
        )
      ) {
        return true;
      }
      const text = `${alert.title} ${alert.subtitle ?? ""}`.toUpperCase();
      if (new RegExp(`\\b${target.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}\\b`).test(text)) {
        return true;
      }
      if (targetCanonical && targetCanonical !== target) {
        return new RegExp(`\\b${targetCanonical.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}\\b`).test(text);
      }
      return false;
    })
    .slice(0, MAX_ALERTS);
}
